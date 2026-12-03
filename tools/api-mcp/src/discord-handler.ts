import { MessageFlags } from 'discord.js';

import type { discordConfig } from './config.js';
import { isAllowed, replyParts, RequestGate } from './discord-policy.js';

type Reply = { content: string; flags?: MessageFlags.Ephemeral; allowedMentions?: { parse: never[] } };

export interface QuestionInteraction {
	guildId: string | null;
	channelId: string;
	user: { id: string };
	options: { getString(name: string, required: true): string };
	deferred: boolean;
	reply(options: Reply): Promise<unknown>;
	deferReply(options: { flags: MessageFlags.Ephemeral }): Promise<unknown>;
	editReply(options: Omit<Reply, 'flags'>): Promise<unknown>;
	followUp(options: Reply): Promise<unknown>;
}

export async function handleQuestion(interaction: QuestionInteraction, config: ReturnType<typeof discordConfig>,
	gate: RequestGate, answer: (question: string) => Promise<string>, log: (message: string) => void = console.error) {
	if (!isAllowed(config, interaction.guildId, interaction.channelId, interaction.user.id)) {
		await interaction.reply({ content: '이 서버/채널 또는 사용자에게 실행 권한이 없습니다.', flags: MessageFlags.Ephemeral });
		return;
	}
	const release = gate.acquire(interaction.user.id);
	if (!release) {
		await interaction.reply({ content: '처리 중인 요청이 있거나 호출 간격이 짧습니다. 잠시 후 다시 요청하세요.', flags: MessageFlags.Ephemeral });
		return;
	}
	let delivered = false;
	try {
		await interaction.deferReply({ flags: MessageFlags.Ephemeral });
		const [first, ...rest] = replyParts(await answer(interaction.options.getString('question', true)));
		await interaction.editReply({ content: first!, allowedMentions: { parse: [] } });
		delivered = true;
		for (const part of rest) await interaction.followUp({ content: part, flags: MessageFlags.Ephemeral, allowedMentions: { parse: [] } });
	} catch {
		log('Mozip 질문 처리 또는 Discord 응답 전송에 실패했습니다.');
		// 후속 메시지 전송 실패로 이미 전달한 답변을 오류 메시지로 덮어쓰지 않음
		if (interaction.deferred && !delivered) {
			await interaction.editReply({ content: '요청을 처리하지 못했습니다. Claude API 키/모델, API 연결 및 제한 시간을 확인하세요.', allowedMentions: { parse: [] } });
		}
	} finally {
		release();
	}
}
