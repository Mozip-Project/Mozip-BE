import { REST, Routes, SlashCommandBuilder } from 'discord.js';

import { ConfigError, discordConfig } from './config.js';

async function register() {
	const config = discordConfig();
	const rest = new REST({ version: '10' }).setToken(config.token);
	const application = await rest.get(Routes.oauth2CurrentApplication()) as { id: string; interactions_endpoint_url?: string | null };
	if (application.id !== config.applicationId) throw new ConfigError('봇 토큰과 DISCORD_APPLICATION_ID가 다릅니다.');
	if (application.interactions_endpoint_url) throw new ConfigError('이 앱은 HTTP Interactions 콜백을 사용 중입니다. 콜백이 없는 별도 개발용 Discord 앱을 사용하세요.');
	const command = new SlashCommandBuilder().setName('mozip').setDescription('Mozip API 명세 설명, 조회 및 오류 디버깅')
		.addStringOption(option => option.setName('question').setDescription('API에 대해 묻거나 조회할 내용').setRequired(true).setMaxLength(2000));
	// 전체 명령을 PUT으로 교체하지 않고 이름이 같은 개발용 명령만 등록/갱신
	await rest.post(Routes.applicationGuildCommands(config.applicationId, config.guildId), { body: command.toJSON() });
	console.error('/mozip 명령을 지정 서버에 등록했습니다.');
}

register().catch(error => {
	console.error(error instanceof ConfigError
		? error.message : '명령 등록 실패: Discord 토큰, 앱 ID, 서버 설치 및 권한을 확인하세요.');
	process.exitCode = 1;
});
