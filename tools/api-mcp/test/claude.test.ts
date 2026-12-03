import assert from 'node:assert/strict';
import { test } from 'node:test';

import type { Client } from '@modelcontextprotocol/sdk/client/index.js';
import type { MessageParam, ToolResultBlockParam, ToolUseBlock } from '@anthropic-ai/sdk/resources/messages';

import { answerQuestion, type ModelClient } from '../src/claude.js';
import { replyParts } from '../src/discord-policy.js';

function mcpMock() {
	let calls = 0;
	const mcp: Pick<Client, 'listTools' | 'callTool'> = {
		listTools: async () => ({ tools: [{ name: 'lookup', description: '명세 조회', inputSchema: { type: 'object' } }] }),
		callTool: async () => { calls++; return { content: [{ type: 'text', text: 'ok' }] }; },
	};
	return { mcp, calls: () => calls };
}

function results(messages: MessageParam[]): ToolResultBlockParam[] {
	const content = messages.at(-1)!.content;
	assert.ok(Array.isArray(content));
	const returned: ToolResultBlockParam[] = [];
	for (const block of content) {
		if (block.type === 'tool_result') returned.push(block);
	}
	return returned;
}

function toolUse(id: string, name = 'lookup'): ToolUseBlock {
	return { type: 'tool_use', id, name, input: {}, caller: { type: 'direct' } };
}

test('한 번에 요청한 여러 도구 결과를 모두 대응시키고 실행은 12회로 제한한다', async () => {
	const mock = mcpMock();
	let rounds = 0;
	const api: ModelClient = { create: async params => {
		if (++rounds === 1) return { stop_reason: 'tool_use', content: Array.from({ length: 13 }, (_, i) => toolUse(`tool_${i}`)) };
		const returned = results(params.messages);
		assert.equal(returned.length, 13);
		assert.equal(returned[12]!.tool_use_id, 'tool_12');
		assert.equal(returned[12]!.is_error, true);
		return { stop_reason: 'end_turn', content: [{ type: 'text', text: '완료', citations: null }] };
	} };
	assert.equal(await answerQuestion('조회해 줘', 'test', api, mock.mcp), '완료');
	assert.equal(mock.calls(), 12);
});

test('알 수 없는 도구와 MCP 장애를 Claude에 오류로 반환하고 내부 오류 문구는 감춘다', async () => {
	const mock = mcpMock();
	mock.mcp.callTool = async () => { throw new Error('private token details'); };
	let rounds = 0;
	const api: ModelClient = { create: async params => {
		if (++rounds === 1) return { stop_reason: 'tool_use', content: [
			toolUse('unknown', 'delete'),
			toolUse('failed'),
		] };
		const returned = results(params.messages);
		assert.equal(returned.length, 2);
		assert.ok(returned.every(result => result.is_error));
		assert.doesNotMatch(JSON.stringify(returned), /private token details/);
		return { stop_reason: 'end_turn', content: [{ type: 'text', text: '조회에 실패했습니다.', citations: null }] };
	} };
	await answerQuestion('조회', 'test', api, mock.mcp);
});

test('max_tokens로 잘린 도구 요청은 실행하지 않는다', async () => {
	const mock = mcpMock();
	const api: ModelClient = { create: async () => ({ stop_reason: 'max_tokens', content: [toolUse('partial')] }) };
	assert.match(await answerQuestion('조회', 'test', api, mock.mcp), /길이 제한/);
	assert.equal(mock.calls(), 0);
});

test('max_tokens로 잘린 답변도 비밀값을 가리고 Discord에 나누어 전달한다', async () => {
	const mock = mcpMock();
	const text = `${'API 설명과 코드 근거입니다.\n'.repeat(150)}private-secret`;
	let rounds = 0;
	const api: ModelClient = { create: async params => {
		rounds++;
		assert.equal(params.max_tokens, 4096);
		return { stop_reason: 'max_tokens', content: [{ type: 'text', text, citations: null }] };
	} };
	const answer = await answerQuestion('API를 설명해 줘', 'test', api, mock.mcp, ['private-secret']);
	assert.ok(answer.startsWith(text.replace('private-secret', '[REDACTED]')));
	assert.match(answer, /답변 길이 제한으로 여기까지 전달/);
	assert.doesNotMatch(answer, /private-secret/);
	const parts = replyParts(answer);
	assert.ok(parts.length > 1);
	assert.ok(parts.every(part => part.length <= 1900));
	assert.equal(parts.join(''), answer);
	assert.equal(mock.calls(), 0);
	assert.equal(rounds, 1);
});

test('설명 뒤의 도구 요청이 잘려도 설명을 보존하고 조회 미완료를 알린다', async () => {
	const mock = mcpMock();
	const api: ModelClient = { create: async () => ({ stop_reason: 'max_tokens', content: [
		{ type: 'text', text: '확인한 코드 근거: private-secret', citations: null },
		toolUse('partial'),
	] }) };
	const answer = await answerQuestion('조회', 'test', api, mock.mcp, ['private-secret']);
	assert.match(answer, /확인한 코드 근거: \[REDACTED\]/);
	assert.match(answer, /추가 조회를 완료하지 못했습니다/);
	assert.doesNotMatch(answer, /private-secret/);
	assert.equal(mock.calls(), 0);
});

test('도구 반복은 여섯 라운드에서 종료하고 질문과 최종 답변의 비밀값을 가린다', async () => {
	const mock = mcpMock();
	let rounds = 0;
	const endless: ModelClient = { create: async () => {
		rounds++;
		return { stop_reason: 'tool_use', content: [toolUse(`tool_${rounds}`)] };
	} };
	assert.match(await answerQuestion('조회', 'test', endless, mock.mcp), /반복 한도/);
	assert.equal(rounds, 6);
	const secret: ModelClient = { create: async params => {
		assert.doesNotMatch(JSON.stringify(params.messages), /private-secret/);
		return { stop_reason: 'end_turn', content: [{ type: 'text', text: 'private-secret', citations: null }] };
	} };
	assert.equal(await answerQuestion('private-secret', 'test', secret, mock.mcp, ['private-secret']), '[REDACTED]');
});
