import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';

import { ApiCatalog } from './catalog.js';
import { apiConfig } from './config.js';
import { createMcpServer } from './mcp.js';

try {
	const server = createMcpServer(new ApiCatalog(apiConfig()));
	await server.connect(new StdioServerTransport());
} catch {
	console.error('MCP 서버 시작 실패: Mozip 환경 변수를 확인하세요.');
	process.exitCode = 1;
}
