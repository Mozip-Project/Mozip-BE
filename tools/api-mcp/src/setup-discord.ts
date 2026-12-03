import { readFile, writeFile } from 'node:fs/promises';

import { REST, Routes } from 'discord.js';

import { ConfigError, required } from './config.js';
import { inferDiscordSettings, updateEnvFile, type DiscordApplication } from './discord-setup.js';

async function setup() {
	const rest = new REST({ version: '10', timeout: 15000, retries: 0 }).setToken(required(process.env, 'DISCORD_BOT_TOKEN'));
	const application = await rest.get(Routes.oauth2CurrentApplication()) as DiscordApplication;
	const guilds = await rest.get(Routes.userGuilds(), { query: new URLSearchParams({ limit: '200' }) }) as { id: string; name: string }[];
	const result = inferDiscordSettings(application, guilds, process.env);
	const contents = await readFile('.env', 'utf8');
	await writeFile('.env', updateEnvFile(contents, result.updates), 'utf8');
	console.error(`.env에 ${Object.keys(result.updates).join(', ')} 설정을 저장했습니다.`);
	if (!result.installed) {
		console.error(`테스트 서버에 봇을 설치한 뒤 다시 실행하세요: ${result.installUrl}`);
		process.exitCode = 2;
	} else {
		console.error('설정 완료. npm run discord:register 후 npm run discord로 실행하세요.');
	}
}

setup().catch(error => {
	console.error(error instanceof ConfigError ? error.message : 'Discord 자동 설정 실패: 봇 토큰, 서버 설치 및 .env 파일을 확인하세요.');
	process.exitCode = 1;
});
