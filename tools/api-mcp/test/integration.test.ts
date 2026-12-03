import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import { readFile } from 'node:fs/promises';
import { after, before, test } from 'node:test';

import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { getDefaultEnvironment, StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js';
import Anthropic from '@anthropic-ai/sdk';
import { buildSchema, graphqlSync } from 'graphql';

import { ApiCatalog } from '../src/catalog.js';
import { answerQuestion } from '../src/claude.js';
import { apiConfig } from '../src/config.js';

const schema = buildSchema(`
	type Query { health: Health!, fail: String, echo(id: ID!): String, node: Node }
	type Health { status: String! }
	type Node { child: Node, value: String }
	type Mutation { deleteEverything: Boolean }
	type Subscription { updates: String }
`);
const spec = {
	openapi: '3.1.0', info: { title: 'Mozip fixture', version: '1' },
	paths: {
		'/api/health': { get: { summary: '서버 상태 조회', responses: { '200': { content: { 'application/json': { schema: { $ref: '#/components/schemas/Health' } } } } } } },
		'/items/{id}': { get: { responses: { '200': {} } } },
		'/auth/login': { post: { responses: { '200': {} } } },
		'/stream': { get: { responses: { '200': { content: { 'text/event-stream': {} } } } } },
	},
	components: { schemas: { Health: { type: 'object', properties: { status: { type: 'string' } } } } },
};
const requests: { path: string; cookie?: string; body: Record<string, unknown> }[] = [];
let modelCalls = 0;
const server = createServer(async (request, response) => {
	let raw = '';
	for await (const chunk of request) raw += chunk;
	const body = raw ? JSON.parse(raw) as Record<string, unknown> : {};
	requests.push({ path: request.url!, cookie: request.headers.cookie, body });
	response.setHeader('Content-Type', 'application/json');
	if (request.url === '/v3/api-docs') return void response.end(JSON.stringify(spec));
	if (request.url === '/graphql') {
		const query = String(body.query);
		if (query.includes('fail')) return void response.end(JSON.stringify({ data: { fail: null }, errors: [{ message: '인증이 필요합니다.', extensions: { code: 'COMMON_401', reason: 'LOGIN_REQUIRED', traceId: 'trace-test' } }] }));
		return void response.end(JSON.stringify(graphqlSync({ schema, source: query, rootValue: { health: () => ({ status: 'UP' }), echo: ({ id }: { id: string }) => id }, variableValues: body.variables as Record<string, unknown>, operationName: body.operationName as string })));
	}
	if (request.url === '/v1/messages') {
		modelCalls++;
		const messages = body.messages as { role: string; content: { type: string; tool_use_id?: string; content?: string }[] }[];
		assert.equal(body.model, 'fixture-model');
		assert.ok(Array.isArray(body.tools));
		const isFirst = messages.length === 1;
		if (!isFirst) {
			assert.equal(messages[1]!.role, 'assistant');
			assert.equal(messages[2]!.content[0]!.tool_use_id, 'tool_health');
			assert.match(messages[2]!.content[0]!.content!, /UP/);
		}
		return void response.end(JSON.stringify({
			id: 'msg_test', type: 'message', role: 'assistant', model: 'fixture-model',
			content: isFirst
				? [{ type: 'tool_use', id: 'tool_health', name: 'execute_graphql_query', input: { query: '{ health { status } }' } }]
				: [{ type: 'text', text: '서버 상태는 UP입니다.' }],
			stop_reason: isFirst ? 'tool_use' : 'end_turn', stop_sequence: null,
			usage: { input_tokens: 1, output_tokens: 1 },
		}));
	}
	if (request.url?.startsWith('/items/')) return void response.end(JSON.stringify({ path: request.url }));
	if (request.url === '/api/health') return void response.end(JSON.stringify({ status: 'UP', accessToken: 'server-token', password: 'hidden', echo: 'fixture-cookie' }));
	response.statusCode = 404;
	response.end(JSON.stringify({ message: 'not found' }));
});
let baseUrl: string;
let catalog: ApiCatalog;
const mcp = new Client({ name: 'integration-test', version: '1' });

before(async () => {
	server.listen(0, '127.0.0.1');
	await once(server, 'listening');
	const address = server.address();
	assert.ok(address && typeof address !== 'string');
	baseUrl = `http://127.0.0.1:${address.port}`;
	catalog = new ApiCatalog(apiConfig({ MOZIP_API_BASE_URL: baseUrl }));
	await mcp.connect(new StdioClientTransport({
		command: process.execPath, args: [fileURLToPath(new URL('../dist/server.js', import.meta.url))],
		env: { ...getDefaultEnvironment(), MOZIP_API_BASE_URL: baseUrl, MOZIP_ACCESS_TOKEN: 'fixture-cookie' }, stderr: 'pipe',
	}));
});

after(async () => {
	await mcp.close();
	server.closeAllConnections();
	await new Promise<void>(resolve => server.close(() => resolve()));
});

test('실제 stdio MCP 연결에서 API와 저장소 도구를 제공한다', async () => {
	const result = await mcp.listTools();
	assert.ok(['search_repository', 'read_repository_file', 'get_repository_info', 'get_repository_authorship', 'execute_graphql_query'].every(name => result.tools.some(tool => tool.name === name)));
	assert.ok(result.tools.every(tool => tool.annotations?.readOnlyHint));
});

test('실제 stdio MCP에서 저장소 코드와 줄 번호를 읽고 비밀 설정은 차단한다', async () => {
	const result = await mcp.callTool({ name: 'read_repository_file', arguments: { path: 'api/src/main/java/com/mozip/global/security/cookie/AuthCookieManager.java', lineCount: 45 } });
	assert.equal(result.isError, false);
	assert.match(JSON.stringify(result.content), /ACCESS_TOKEN_COOKIE/);
	assert.match(JSON.stringify(result.content), /github.com/);
	const blocked = await mcp.callTool({ name: 'read_repository_file', arguments: { path: 'api/src/main/resources/application-dev.yml' } });
	assert.equal(blocked.isError, true);
});

test('Swagger 작업과 내부 참조를 조회하고 POST 실행 도구는 제공하지 않는다', async () => {
	assert.equal((await catalog.restOperations('상태')).operations[0]?.path, '/api/health');
	assert.equal((await catalog.restOperation('POST', '/auth/login')).method, 'POST');
	assert.deepEqual((await catalog.openapiReference('#/components/schemas/Health')).definition, spec.components.schemas.Health);
	await assert.rejects(catalog.openapiReference('https://other.test/schema'), /내부/);
	await assert.rejects(catalog.openapiReference('#/components/__proto__'), /없는/);
	await assert.rejects(catalog.executeRestGet('/auth/login', {}, {}), /없는/);
	await assert.rejects(catalog.executeRestGet('/unknown', {}, {}), /없는/);
	await assert.rejects(catalog.executeRestGet('/stream', {}, {}), /SSE/);
});

test('GraphQL introspection으로 타입/필드 명세와 mutation 설명을 읽는다', async () => {
	assert.equal((await catalog.graphqlFields('query', 'health')).fields[0]?.name, 'health');
	assert.equal((await catalog.graphqlFields('mutation')).fields[0]?.name, 'deleteEverything');
	assert.match((await catalog.graphqlType('Health')).definition, /status: String!/);
	assert.equal((await catalog.graphqlFields('query')).source, 'live introspection');
});

test('query 변수와 operationName을 전달한다', async () => {
	const result = await catalog.executeGraphql('query Echo($id: ID!) { echo(id: $id) }', { id: '123' }, 'Echo');
	assert.deepEqual(result.data, { data: { echo: '123' } });
});

test('mutation, subscription, 다중 작업과 잘못된 필드는 실행 전에 차단한다', async () => {
	const count = requests.length;
	for (const query of ['mutation { deleteEverything }', 'subscription { updates }', 'query A { health { status } } mutation B { deleteEverything }', 'query A { health { status } } query B { health { status } }']) {
		await assert.rejects(catalog.executeGraphql(query), /query 하나/);
	}
	await assert.rejects(catalog.executeGraphql('{ absent }'), /Cannot query/);
	await assert.rejects(catalog.executeGraphql('query A { health { status } }', {}, 'B'), /operationName/);
	await assert.rejects(catalog.executeGraphql('query { node { ...Cycle } } fragment Cycle on Node { child { ...Cycle } }'), /within itself/);
	assert.equal(requests.length, count);
});

test('fragment 확장과 깊이 제한으로 과도한 query를 실행하지 않는다', async () => {
	await assert.rejects(catalog.executeGraphql(`{ node { ${'child { '.repeat(13)}value ${'}'.repeat(13)} } }`), /깊이/);
	await assert.rejects(catalog.executeGraphql(`{ ${Array.from({ length: 301 }, (_, i) => `a${i}: health { status }`).join(' ')} }`), /선택 수/);
});

test('GraphQL HTTP 200 오류의 code/reason/traceId를 MCP 오류로 전달한다', async () => {
	const result = await mcp.callTool({ name: 'execute_graphql_query', arguments: { query: '{ fail }' } });
	assert.equal(result.isError, true);
	assert.match(JSON.stringify(result.content), /COMMON_401/);
	assert.match(JSON.stringify(result.content), /LOGIN_REQUIRED/);
	assert.match(JSON.stringify(result.content), /trace-test/);
});

test('REST GET은 쿠키로 인증하고 응답의 토큰과 비밀번호를 가린다', async () => {
	const result = await mcp.callTool({ name: 'execute_rest_get', arguments: { path: '/api/health' } });
	assert.equal(result.isError, false);
	const text = JSON.stringify(result.content);
	assert.match(text, /UP/);
	assert.doesNotMatch(text, /server-token|hidden|fixture-cookie/);
	const source = await readFile(new URL('../../../api/src/main/java/com/mozip/global/security/cookie/AuthCookieManager.java', import.meta.url), 'utf8');
	const cookieName = /ACCESS_TOKEN_COOKIE = "([^"]+)"/.exec(source)?.[1];
	assert.ok(cookieName);
	assert.equal(requests.at(-1)?.cookie, `${cookieName}=fixture-cookie`);
});

test('경로 인자는 인코딩하고 쿼리 문자열은 URLSearchParams로 전달한다', async () => {
	const result = await catalog.executeRestGet('/items/{id}', { id: '한글' }, { q: 'a&b' });
	assert.equal((result.data as { path: string }).path, '/items/%ED%95%9C%EA%B8%80?q=a%26b');
	await assert.rejects(catalog.executeRestGet('/items/{id}', { id: '../auth' }, {}), /경로/);
});

test('실제 Anthropic SDK → MCP stdio → API → tool_result 흐름이 최종 답변까지 이어진다', async () => {
	const anthropic = new Anthropic({ apiKey: 'fixture-key', baseURL: baseUrl, maxRetries: 0 });
	const answer = await answerQuestion('서버 상태를 조회해 줘', 'fixture-model',
		{ create: (params, options) => anthropic.messages.create(params, options) }, mcp);
	assert.equal(answer, '서버 상태는 UP입니다.');
	assert.equal(modelCalls, 2);
});

test('실제 저장소 SDL 전체를 읽고 배포 서버와 다른 출처임을 표시한다', async () => {
	const local = new ApiCatalog(apiConfig({ MOZIP_GRAPHQL_SCHEMA_DIR: fileURLToPath(new URL('../../../common/src/main/resources/graphql/', import.meta.url)) }));
	const result = await local.graphqlFields('query', 'health');
	assert.equal(result.fields[0]?.name, 'health');
	assert.match(result.source, /repository SDL/);
});
