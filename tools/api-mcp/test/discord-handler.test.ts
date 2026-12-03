import assert from 'node:assert/strict';
import { test } from 'node:test';
import { MessageFlags } from 'discord.js';

import { discordConfig } from '../src/config.js';
import { handleQuestion, type QuestionInteraction } from '../src/discord-handler.js';
import { RequestGate } from '../src/discord-policy.js';

const config = discordConfig({ DISCORD_BOT_TOKEN: 'test-token', DISCORD_APPLICATION_ID: '123456789012345678',
	DISCORD_GUILD_ID: '456456789012345678', DISCORD_ALLOWED_USER_IDS: '789456789012345678' });

function fixture() {
	const sent: Array<{ method: string; content?: string; flags?: number; allowedMentions?: { parse: never[] } }> = [];
	const interaction: QuestionInteraction = {
		guildId: config.guildId, channelId: '111456789012345678', user: { id: config.allowedUsers[0]! }, deferred: false,
		options: { getString: () => 'API 구현자는 누구인가요?' },
		reply: async options => { sent.push({ method: 'reply', ...options }); },
		deferReply: async options => { interaction.deferred = true; sent.push({ method: 'defer', ...options }); },
		editReply: async options => { sent.push({ method: 'edit', ...options }); },
		followUp: async options => { sent.push({ method: 'follow', ...options }); },
	};
	return { interaction, sent };
}

test('long answers reach the requester in private chunks with mentions disabled', async () => {
	const { interaction, sent } = fixture();
	const answer = '@everyone ' + '답변'.repeat(2400);
	await handleQuestion(interaction, config, new RequestGate(), async () => answer);
	assert.equal(sent[0]?.flags, MessageFlags.Ephemeral);
	assert.equal(sent.filter(x => x.content).map(x => x.content).join(''), answer);
	assert.equal(sent.filter(x => x.method === 'edit').length, 1);
	for (const part of sent.slice(1)) {
		assert.ok(part.content!.length <= 1900);
		assert.deepEqual(part.allowedMentions, { parse: [] });
		if (part.method === 'follow') assert.equal(part.flags, MessageFlags.Ephemeral);
	}
});

test('unauthorized requests and concurrent requests never call Claude', async () => {
	const { interaction, sent } = fixture();
	const answer = async () => { throw new Error('must not call'); };
	interaction.guildId = null;
	await handleQuestion(interaction, config, new RequestGate(), answer);
	assert.equal(sent[0]?.method, 'reply');
	assert.equal(sent[0]?.flags, MessageFlags.Ephemeral);
	interaction.guildId = config.guildId;
	const gate = new RequestGate();
	gate.acquire(interaction.user.id);
	await handleQuestion(interaction, config, gate, answer);
	assert.equal(sent.length, 2);
	assert.equal(sent[1]?.method, 'reply');
});

test('failed follow-up preserves the delivered answer and releases the request slot', async () => {
	const { interaction, sent } = fixture();
	interaction.followUp = async () => { throw new Error('private transport detail'); };
	const logs: string[] = [];
	const gate = new RequestGate();
	await handleQuestion(interaction, config, gate, async () => 'a'.repeat(3000), message => logs.push(message));
	assert.equal(sent.filter(x => x.method === 'edit').length, 1);
	assert.equal(sent[1]?.content, 'a'.repeat(1900));
	assert.ok(gate.acquire(interaction.user.id, Date.now() + 16_000));
	assert.ok(logs.every(x => !x.includes('private transport detail')));
});

test('Claude errors return a generic private reply and release the request slot', async () => {
	const { interaction, sent } = fixture();
	const gate = new RequestGate();
	await handleQuestion(interaction, config, gate, async () => { throw new Error('secret'); }, () => {});
	assert.match(sent[1]?.content ?? '', /요청을 처리하지 못했습니다/);
	assert.ok(!sent[1]?.content?.includes('secret'));
	assert.ok(gate.acquire(interaction.user.id, Date.now() + 16_000));
});
