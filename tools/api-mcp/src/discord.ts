import { fileURLToPath } from 'node:url';

import Anthropic from '@anthropic-ai/sdk';
import { Client as McpClient } from '@modelcontextprotocol/sdk/client/index.js';
import { getDefaultEnvironment, StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js';
import { Client, Events, GatewayIntentBits } from 'discord.js';

import { answerQuestion } from './claude.js';
import { apiConfig, discordConfig, required } from './config.js';
import { RequestGate } from './discord-policy.js';
import { handleQuestion } from './discord-handler.js';

async function main() {
	const config = discordConfig();
	const mozip = apiConfig();
	const apiKey = required(process.env, 'ANTHROPIC_API_KEY');
	const model = required(process.env, 'ANTHROPIC_MODEL');
	const anthropic = new Anthropic({ apiKey, maxRetries: 0, timeout: 120_000 });
	const mcp = new McpClient({ name: 'mozip-discord', version: '0.1.0' });
	// MCP 자식 프로세스에는 Mozip 설정만 전달하고 Discord/Claude 자격 증명은 전달하지 않음
	const env = { ...getDefaultEnvironment() };
	for (const key of ['MOZIP_API_BASE_URL', 'MOZIP_OPENAPI_PATH', 'MOZIP_GRAPHQL_PATH', 'MOZIP_GRAPHQL_SCHEMA_DIR', 'MOZIP_ACCESS_TOKEN', 'MOZIP_REPOSITORY_ROOT']) {
		if (process.env[key]) env[key] = process.env[key]!;
	}
	const transport = new StdioClientTransport({ command: process.execPath, args: [fileURLToPath(new URL('./server.js', import.meta.url))], env, stderr: 'inherit' });
	const discord = new Client({ intents: [GatewayIntentBits.Guilds], allowedMentions: { parse: [] } });
	const gate = new RequestGate();
	const stop = async () => {
		discord.destroy();
		await mcp.close();
	};
	process.once('SIGINT', () => { void stop(); });
	process.once('SIGTERM', () => { void stop(); });
	discord.on(Events.Error, () => { console.error('Discord 연결 오류가 발생했습니다.'); });
	discord.once(Events.ClientReady, () => { console.error('Mozip 개발용 봇 준비 완료: /mozip'); });
	discord.on(Events.InteractionCreate, interaction => {
		if (!interaction.isChatInputCommand() || interaction.commandName !== 'mozip') return;
		void handleQuestion(interaction, config, gate, question => answerQuestion(question, model,
			{ create: (params, options) => anthropic.messages.create(params, options) }, mcp,
			[apiKey, config.token, mozip.accessToken]))
			.catch(() => { console.error('Discord 응답 전송에 실패했습니다.'); });
	});
	try {
		await mcp.connect(transport);
		await discord.login(config.token);
	} catch (error) {
		await stop();
		throw error;
	}
}

main().catch(() => {
	console.error('봇 시작 실패: .env의 필수 설정과 Discord 앱 설정을 확인하세요.');
	process.exitCode = 1;
});
