import { ConfigError, discordConfig, type Env } from './config.js';

export interface DiscordApplication {
	id: string;
	interactions_endpoint_url?: string | null;
	owner?: { id: string };
	team?: { owner_user_id: string } | null;
}

export function inferDiscordSettings(application: DiscordApplication, guilds: { id: string; name: string }[], env: Env) {
	if (application.interactions_endpoint_url) throw new ConfigError('기존 HTTP 콜백 앱입니다. 별도 개발용 앱의 봇 토큰을 사용하세요.');
	if (env.DISCORD_APPLICATION_ID?.trim() && env.DISCORD_APPLICATION_ID.trim() !== application.id) {
		throw new ConfigError('설정된 앱 ID가 봇 토큰의 앱과 다릅니다. DISCORD_APPLICATION_ID를 확인하세요.');
	}
	const allowedUsers = env.DISCORD_ALLOWED_USER_IDS?.trim() || application.team?.owner_user_id || application.owner?.id;
	if (!allowedUsers) throw new ConfigError('앱 소유자를 확인할 수 없습니다. DISCORD_ALLOWED_USER_IDS에 본인 ID를 지정하세요.');
	const guildId = env.DISCORD_GUILD_ID?.trim() || (guilds.length === 1 ? guilds[0]!.id : undefined);
	if (guildId && !guilds.some(guild => guild.id === guildId)) throw new ConfigError('설정된 서버에 봇이 설치되어 있지 않습니다.');
	if (!guildId && guilds.length > 1) {
		throw new ConfigError(`봇이 여러 서버에 있습니다. DISCORD_GUILD_ID를 지정하세요: ${guilds.map(guild => `${guild.name} (${guild.id})`).join(', ')}`);
	}
	const updates: Record<string, string> = { DISCORD_APPLICATION_ID: application.id, DISCORD_ALLOWED_USER_IDS: allowedUsers };
	if (guildId) {
		updates.DISCORD_GUILD_ID = guildId;
		discordConfig({ ...env, ...updates });
	}
	const installUrl = new URL('https://discord.com/oauth2/authorize');
	installUrl.search = new URLSearchParams({ client_id: application.id, scope: 'bot applications.commands', permissions: '0' }).toString();
	return { updates, installed: Boolean(guildId), installUrl: installUrl.href };
}

export function updateEnvFile(contents: string, updates: Record<string, string>) {
	let result = contents;
	for (const [name, value] of Object.entries(updates)) {
		if (!/^DISCORD_[A-Z_]+$/.test(name) || !/^[0-9, ]+$/.test(value)) throw new ConfigError('Discord ID 설정 형식이 올바르지 않습니다.');
		const pattern = new RegExp(`^${name}=.*$`, 'gm');
		result = pattern.test(result) ? result.replace(pattern, () => `${name}=${value}`) : `${result.trimEnd()}\n${name}=${value}\n`;
	}
	return result;
}
