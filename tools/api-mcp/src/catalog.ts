import { readdir, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import {
	buildClientSchema, buildSchema, getIntrospectionQuery, Kind, parse, printType, validate,
	type FragmentDefinitionNode, type GraphQLSchema, type IntrospectionQuery, type SelectionSetNode,
} from 'graphql';

import type { ApiConfig } from './config.js';
import { ApiHttp } from './http.js';

function object(value: unknown): Record<string, unknown> {
	if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('명세 객체 형식이 올바르지 않습니다.');
	return value as Record<string, unknown>;
}

const METHODS = ['get', 'post', 'put', 'patch', 'delete', 'head', 'options', 'trace'];

export class ApiCatalog {
	private openapi?: Promise<Record<string, unknown>>;
	private schema?: Promise<GraphQLSchema>;
	readonly source: string;

	constructor(readonly config: ApiConfig, private readonly http = new ApiHttp(config)) {
		this.source = config.schemaDir ? 'repository SDL (배포 서버와 버전이 다를 수 있음)' : 'live introspection';
	}

	refresh() {
		this.openapi = undefined;
		this.schema = undefined;
		return { message: '명세 캐시를 비웠습니다. 다음 조회에서 다시 읽습니다.' };
	}

	private async spec() {
		this.openapi ??= this.http.request(this.config.openapiPath).then(result => {
			if (!result.ok) throw new Error(`OpenAPI 명세 조회 실패 (HTTP ${result.status})`);
			const spec = object(result.data);
			if (typeof spec.openapi !== 'string' || !spec.openapi.startsWith('3.')) throw new Error('OpenAPI 3 명세가 필요합니다.');
			object(spec.paths);
			return spec;
		}).catch(error => { this.openapi = undefined; throw error; });
		return this.openapi;
	}

	async graphqlSchema() {
		this.schema ??= (async () => {
			if (this.config.schemaDir) {
				const files = (await readdir(this.config.schemaDir)).filter(name => name.endsWith('.graphqls')).sort();
				if (!files.length) throw new Error('지정한 폴더에 .graphqls 파일이 없습니다.');
				const contents = await Promise.all(files.map(name => readFile(join(this.config.schemaDir!, name), 'utf8')));
				return buildSchema(contents.join('\n'));
			}
			const result = await this.http.request(this.config.graphqlPath, { query: getIntrospectionQuery() });
			const response = object(result.data);
			if (!result.ok || response.errors || !response.data) {
				throw new Error(`GraphQL introspection 실패 (HTTP ${result.status}). 인증/서버 설정을 확인하거나 MOZIP_GRAPHQL_SCHEMA_DIR을 지정하세요.`);
			}
			return buildClientSchema(response.data as unknown as IntrospectionQuery);
		})().catch(error => { this.schema = undefined; throw error; });
		return this.schema;
	}

	async restOperations(search = '', offset = 0) {
		const spec = await this.spec();
		const operations = Object.entries(object(spec.paths)).flatMap(([path, value]) => {
			const item = object(value);
			return METHODS.filter(method => item[method]).map(method => {
				const operation = object(item[method]);
				return { method: method.toUpperCase(), path, operationId: operation.operationId, summary: operation.summary, description: operation.description };
			});
		}).filter(operation => JSON.stringify(operation).toLowerCase().includes(search.toLowerCase()));
		return { total: operations.length, offset, operations: operations.slice(offset, offset + 30) };
	}

	async restOperation(method: string, path: string) {
		const spec = await this.spec();
		const paths = object(spec.paths);
		if (!Object.hasOwn(paths, path)) throw new Error('명세에 없는 REST 경로입니다.');
		const item = object(paths[path]);
		const key = method.toLowerCase();
		if (!METHODS.includes(key) || !Object.hasOwn(item, key)) throw new Error('명세에 없는 REST 작업입니다.');
		return { method: key.toUpperCase(), path, parameters: item.parameters, security: spec.security, operation: object(item[key]) };
	}

	async openapiReference(reference: string) {
		if (!reference.startsWith('#/components/')) throw new Error('명세 내부 #/components/ 참조만 조회할 수 있습니다.');
		let value: unknown = await this.spec();
		for (const part of reference.slice(2).split('/').map(part => part.replace(/~1/g, '/').replace(/~0/g, '~'))) {
			const parent = object(value);
			if (!Object.hasOwn(parent, part)) throw new Error('명세에 없는 참조입니다.');
			value = parent[part];
		}
		return { reference, definition: value };
	}

	async graphqlFields(operation: 'query' | 'mutation', search = '', offset = 0) {
		const schema = await this.graphqlSchema();
		const root = operation === 'query' ? schema.getQueryType() : schema.getMutationType();
		const fields = Object.values(root?.getFields() ?? {}).map(field => ({
			name: field.name, description: field.description, type: String(field.type),
			args: field.args.map(arg => ({ name: arg.name, type: String(arg.type), description: arg.description, defaultValue: arg.defaultValue })),
		})).filter(field => JSON.stringify(field).toLowerCase().includes(search.toLowerCase()));
		return { source: this.source, operation, total: fields.length, offset, fields: fields.slice(offset, offset + 20) };
	}

	async graphqlType(name: string) {
		const type = (await this.graphqlSchema()).getType(name);
		if (!type) throw new Error('스키마에 없는 GraphQL 타입입니다.');
		return { source: this.source, definition: printType(type) };
	}

	async executeGraphql(query: string, variables: Record<string, unknown> = {}, operationName?: string) {
		const document = parse(query, { maxTokens: 4000 });
		const operations = document.definitions.filter(definition => definition.kind === Kind.OPERATION_DEFINITION);
		if (operations.length !== 1 || operations[0]!.operation !== 'query') {
			throw new Error('읽기 전용 query 하나만 실행할 수 있습니다. mutation/subscription은 지원하지 않습니다.');
		}
		if (operationName && operations[0]!.name?.value !== operationName) throw new Error('operationName이 query 이름과 다릅니다.');
		if (JSON.stringify(variables).length > 16000) throw new Error('variables가 16000자를 초과했습니다.');
		const errors = validate(await this.graphqlSchema(), document, undefined, { maxErrors: 10 });
		if (errors.length) throw new Error(errors.map(error => error.message).join('\n'));
		const fragments = new Map(document.definitions.filter((node): node is FragmentDefinitionNode => node.kind === Kind.FRAGMENT_DEFINITION).map(node => [node.name.value, node]));
		let fieldCount = 0;
		const checkSize = (selection: SelectionSetNode, depth: number) => {
			if (depth > 12) throw new Error('GraphQL 선택 깊이가 12를 초과했습니다.');
			for (const node of selection.selections) {
				if (++fieldCount > 300) throw new Error('GraphQL 선택 수가 300을 초과했습니다.');
				if (node.directives?.some(directive => ['defer', 'stream'].includes(directive.name.value))) throw new Error('점진적 GraphQL 응답은 지원하지 않습니다.');
				if (node.kind === Kind.FRAGMENT_SPREAD) checkSize(fragments.get(node.name.value)!.selectionSet, depth + 1);
				else if (node.selectionSet) checkSize(node.selectionSet, depth + 1);
			}
		};
		checkSize(operations[0]!.selectionSet, 0);
		return this.http.request(this.config.graphqlPath, { query, variables, operationName });
	}

	async executeRestGet(path: string, pathParameters: Record<string, string>, query: Record<string, string>) {
		const { operation } = await this.restOperation('get', path);
		const responses = object(operation.responses);
		if (Object.values(responses).some(value => {
			const response = object(value);
			return response.content && Object.hasOwn(object(response.content), 'text/event-stream');
		})) throw new Error('SSE 스트림은 이 도구에서 실행할 수 없습니다.');
		const resolvedPath = path.replace(/\{([^}]+)\}/g, (_match, name: string) => {
			if (!Object.hasOwn(pathParameters, name) || !pathParameters[name]) throw new Error(`경로 인자 ${name}이 필요합니다.`);
			return encodeURIComponent(pathParameters[name]);
		});
		return this.http.request(resolvedPath, undefined, query);
	}
}
