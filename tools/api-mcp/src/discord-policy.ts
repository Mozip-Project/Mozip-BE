import type { discordConfig } from './config.js';

export function isAllowed(config: ReturnType<typeof discordConfig>, guildId: string | null, channelId: string, userId: string) {
	return guildId === config.guildId && config.allowedUsers.includes(userId)
		&& (!config.allowedChannels.length || config.allowedChannels.includes(channelId));
}

export class RequestGate {
	private readonly active = new Set<string>();
	private readonly lastRequest = new Map<string, number>();

	acquire(userId: string, now = Date.now()) {
		if (this.active.has(userId) || this.active.size >= 3 || now - (this.lastRequest.get(userId) ?? -Infinity) < 15_000) return undefined;
		this.active.add(userId);
		this.lastRequest.set(userId, now);
		return () => { this.active.delete(userId); };
	}
}

export function replyParts(text: string) {
	const limited = text.length > 9000 ? `${text.slice(0, 8900)}\n응답이 길어 일부 생략했습니다. 질문 범위를 좁혀 주세요.` : text;
	const parts: string[] = [];
	for (let index = 0; index < limited.length; index += 1900) parts.push(limited.slice(index, index + 1900));
	return parts.length ? parts : ['답변이 비어 있습니다.'];
}
