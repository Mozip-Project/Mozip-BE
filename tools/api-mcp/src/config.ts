export type Env = Record<string, string | undefined>;

export class ConfigError extends Error {}

export function required(env: Env, name: string): string {
	const value = env[name]?.trim();
	if (!value) throw new ConfigError(`${name} 설정이 필요합니다.`);
	return value;
}

export function apiConfig(env: Env = process.env) {
	const baseUrl = new URL(env.MOZIP_API_BASE_URL || 'http://localhost:8080');
	if (!['http:', 'https:'].includes(baseUrl.protocol) || baseUrl.username || baseUrl.password
		|| baseUrl.search || baseUrl.hash || baseUrl.pathname !== '/') {
		throw new Error('MOZIP_API_BASE_URL은 경로와 인증 정보가 없는 HTTP(S) origin이어야 합니다.');
	}
	const accessToken = env.MOZIP_ACCESS_TOKEN?.trim();
	if (accessToken && /[\s;,]/.test(accessToken)) throw new Error('MOZIP_ACCESS_TOKEN은 쿠키 값만 지정하세요.');
	return {
		baseUrl: baseUrl.origin,
		openapiPath: env.MOZIP_OPENAPI_PATH || '/v3/api-docs',
		graphqlPath: env.MOZIP_GRAPHQL_PATH || '/graphql',
		schemaDir: env.MOZIP_GRAPHQL_SCHEMA_DIR?.trim() || undefined,
		accessToken,
	};
}

export type ApiConfig = ReturnType<typeof apiConfig>;

function ids(value: string | undefined): string[] {
	const result = value?.split(',').map(id => id.trim()).filter(Boolean) ?? [];
	if (result.some(id => !/^\d{17,20}$/.test(id))) throw new Error('Discord ID는 17~20자리 숫자여야 합니다.');
	return result;
}

export function discordConfig(env: Env = process.env) {
	const guildId = required(env, 'DISCORD_GUILD_ID');
	const applicationId = required(env, 'DISCORD_APPLICATION_ID');
	if (ids(guildId).length !== 1 || ids(applicationId).length !== 1) throw new ConfigError('서버 ID와 앱 ID는 각각 하나만 지정하세요.');
	const allowedUsers = ids(required(env, 'DISCORD_ALLOWED_USER_IDS'));
	if (!allowedUsers.length) throw new Error('허용 사용자를 한 명 이상 지정하세요.');
	return {
		guildId, applicationId, allowedUsers,
		allowedChannels: ids(env.DISCORD_ALLOWED_CHANNEL_IDS),
		token: required(env, 'DISCORD_BOT_TOKEN'),
	};
}

export function redact(text: string, secrets: (string | undefined)[] = []): string {
	let result = text;
	for (const secret of secrets.filter((value): value is string => Boolean(value))) {
		result = result.split(secret).join('[REDACTED]');
	}
	return result.replace(/("(?:access_?Token|refresh_?Token|password|authorization|cookie|secret|api_?Key)"\s*:\s*)"(?:\\.|[^"\\])*"/gi, '$1"[REDACTED]"');
}
