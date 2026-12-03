import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { z } from 'zod';

import { ApiCatalog } from './catalog.js';
import { redact } from './config.js';
import { Repository } from './repository.js';

export function toolResult(value: unknown, secrets: (string | undefined)[] = [], isError = false) {
	const serialized = redact(JSON.stringify(value), secrets);
	const text = serialized.length > 20000
		? JSON.stringify({ truncated: true, message: '응답이 잘렸습니다. 검색/페이지/선택 필드를 좁혀 다시 조회하세요.', preview: serialized.slice(0, 19000) })
		: serialized;
	return { content: [{ type: 'text' as const, text }], isError };
}

export function createMcpServer(catalog: ApiCatalog, repository = new Repository()) {
	const server = new McpServer({ name: 'mozip-api', version: '0.1.0' });
	const search = z.string().max(200).optional();
	const offset = z.number().int().min(0).default(0);
	const strings = z.record(z.string().max(100), z.string().max(2000)).default({});
	const annotations = { readOnlyHint: true, destructiveHint: false, openWorldHint: false };
	const result = async (action: () => Promise<unknown> | unknown) => {
		try {
			const value = await action();
			const envelope = value as { ok?: boolean; data?: { errors?: unknown[] } } | undefined;
			return toolResult(value, [catalog.config.accessToken], envelope?.ok === false || Boolean(envelope?.data?.errors?.length));
		} catch (error) {
			return toolResult({ message: error instanceof Error ? error.message : '도구 실행에 실패했습니다.' }, [catalog.config.accessToken], true);
		}
	};
	server.registerTool('list_rest_operations', {
		description: 'Swagger OpenAPI의 REST 작업 검색. 실행하지 않고 모든 HTTP 메서드의 명세를 보여준다. 30개씩 반환한다.',
		inputSchema: { search, offset }, annotations,
	}, args => result(() => catalog.restOperations(args.search, args.offset)));
	server.registerTool('get_rest_operation', {
		description: 'REST 작업의 요청/응답, 인증 및 오류 명세. $ref는 get_openapi_reference로 조회한다.',
		inputSchema: { method: z.string().max(10), path: z.string().max(500) }, annotations,
	}, args => result(() => catalog.restOperation(args.method, args.path)));
	server.registerTool('get_openapi_reference', {
		description: 'OpenAPI 내부 #/components/... 참조의 스키마/응답/인자를 조회한다.',
		inputSchema: { reference: z.string().max(500) }, annotations,
	}, args => result(() => catalog.openapiReference(args.reference)));
	server.registerTool('list_graphql_fields', {
		description: 'GraphiQL 스키마의 query/mutation 필드, 설명, 인자를 검색한다. 20개씩 반환. mutation은 명세만 조회 가능.',
		inputSchema: { operation: z.enum(['query', 'mutation']).default('query'), search, offset }, annotations,
	}, args => result(() => catalog.graphqlFields(args.operation, args.search, args.offset)));
	server.registerTool('get_graphql_type', {
		description: 'GraphQL 타입의 필드, 입력, enum 및 설명을 SDL로 조회한다. query 작성 전에 타입을 확인한다.',
		inputSchema: { name: z.string().max(200) }, annotations,
	}, args => result(() => catalog.graphqlType(args.name)));
	server.registerTool('execute_graphql_query', {
		description: '스키마 검증 후 읽기 전용 query 하나를 실행한다. HTTP 상태와 GraphQL errors/code/reason/traceId를 반환한다. 인증은 호스트가 설정한 개발용 계정이다.',
		inputSchema: { query: z.string().min(1).max(12000), variables: z.record(z.string(), z.unknown()).default({}), operationName: z.string().max(200).optional() }, annotations,
	}, args => result(() => catalog.executeGraphql(args.query, args.variables, args.operationName)));
	server.registerTool('execute_rest_get', {
		description: 'OpenAPI에 명시된 GET을 실행한다. path는 명세의 경로 템플릿이다. SSE와 다른 메서드는 실행할 수 없다.',
		inputSchema: { path: z.string().max(500), pathParameters: strings, query: strings }, annotations,
	}, args => result(() => catalog.executeRestGet(args.path, args.pathParameters, args.query)));
	server.registerTool('refresh_api_specs', {
		description: '배포 또는 스키마 변경 후 명세 캐시를 비운다. 다음 명세 조회에서 다시 읽는다.',
		inputSchema: {}, annotations,
	}, () => result(() => catalog.refresh()));
	server.registerTool('get_repository_info', {
		description: '코드 근거의 저장소, 브랜치, 커밋과 읽을 수 있는 범위를 확인한다. 로컬 HEAD의 커밋된 코드이며 배포 서버나 미커밋 변경과 다를 수 있다.',
		inputSchema: {}, annotations,
	}, () => result(() => repository.info()));
	server.registerTool('search_repository', {
		description: '백엔드 Java/테스트, GraphQL SDL, 규칙/오류/DDL 문서를 고정 문자열로 검색한다. target=files는 파일명 검색. pathPrefix로 디렉터리 범위를 좁히며 20개씩 offset 페이지. 구현 질문은 API 이름부터 검색한다.',
		inputSchema: { query: z.string().min(1).max(200), target: z.enum(['content', 'files']).default('content'), pathPrefix: z.string().max(500).default(''), offset: z.number().int().min(0).max(1000).default(0) }, annotations,
	}, args => result(() => repository.search(args.query, args.target, args.pathPrefix, args.offset)));
	server.registerTool('read_repository_file', {
		description: '검색에서 찾은 코드/문서를 줄 번호와 커밋 기준 GitHub 링크로 읽는다. 검증, 인증, 권한, null 조건, 정렬/페이지 처리와 테스트를 확인할 때 사용. 환경 설정/비밀 파일은 읽을 수 없다.',
		inputSchema: { path: z.string().min(1).max(500), startLine: z.number().int().min(1).default(1), lineCount: z.number().int().min(1).max(120).default(80) }, annotations,
	}, args => result(() => repository.read(args.path, args.startLine, args.lineCount)));
	server.registerTool('get_repository_authorship', {
		description: 'API를 구현한 메서드의 줄 범위로 Git 변경 이력을 추적한다. 구현 기여자, 최근 수정자, 최초 추적 변경과 근거 커밋 링크를 반환. 먼저 코드를 읽어 메서드 범위를 고른다. Git 작성자는 현재 담당자나 확정된 최초 구현자가 아니다. 최대 30개 변경이며 이력이 불완전하면 최초 변경을 단정하지 않는다.',
		inputSchema: { path: z.string().min(1).max(500), startLine: z.number().int().min(1), lineCount: z.number().int().min(1).max(120) }, annotations,
	}, args => result(() => repository.authorship(args.path, args.startLine, args.lineCount)));
	return server;
}
