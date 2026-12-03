import assert from 'node:assert/strict';
import { test } from 'node:test';

import { apiConfig, discordConfig, redact } from '../src/config.js';
import { isAllowed, replyParts, RequestGate } from '../src/discord-policy.js';
import { ApiHttp } from '../src/http.js';
import { toolResult } from '../src/mcp.js';

const env = {
	DISCORD_GUILD_ID: '111111111111111111', DISCORD_APPLICATION_ID: '222222222222222222',
	DISCORD_BOT_TOKEN: 'fake-token', DISCORD_ALLOWED_USER_IDS: '333333333333333333',
	DISCORD_ALLOWED_CHANNEL_IDS: '444444444444444444',
};

test('Discord 서버, 사용자, 채널 허용 목록을 모두 확인하고 DM은 거부한다', () => {
	const config = discordConfig(env);
	assert.ok(isAllowed(config, env.DISCORD_GUILD_ID, env.DISCORD_ALLOWED_CHANNEL_IDS, env.DISCORD_ALLOWED_USER_IDS));
	assert.equal(isAllowed(config, null, env.DISCORD_ALLOWED_CHANNEL_IDS, env.DISCORD_ALLOWED_USER_IDS), false);
	assert.equal(isAllowed(config, env.DISCORD_GUILD_ID, 'other', env.DISCORD_ALLOWED_USER_IDS), false);
	assert.equal(isAllowed(config, env.DISCORD_GUILD_ID, env.DISCORD_ALLOWED_CHANNEL_IDS, 'other'), false);
	assert.throws(() => discordConfig({ ...env, DISCORD_ALLOWED_USER_IDS: '' }));
	assert.throws(() => discordConfig({ ...env, DISCORD_ALLOWED_USER_IDS: ',,,' }));
});

test('사용자 중복 요청, 15초 간격과 전체 동시 요청 3개 제한을 적용한다', () => {
	const gate = new RequestGate();
	const release = gate.acquire('a', 0)!;
	assert.ok(release);
	assert.equal(gate.acquire('a', 20000), undefined);
	assert.ok(gate.acquire('b', 0));
	assert.ok(gate.acquire('c', 0));
	assert.equal(gate.acquire('d', 0), undefined);
	release();
	assert.equal(gate.acquire('a', 14999), undefined);
	assert.ok(gate.acquire('a', 15000));
});

test('API origin에 자격 증명, 경로, 쿼리 문자열을 허용하지 않는다', () => {
	for (const url of ['file:///tmp/api', 'https://user:secret@test.com', 'https://test.com/path', 'https://test.com?key=secret']) {
		assert.throws(() => apiConfig({ MOZIP_API_BASE_URL: url }));
	}
	assert.throws(() => apiConfig({ MOZIP_ACCESS_TOKEN: 'token; session=other' }));
});

test('외부 URL, 경로 우회와 리다이렉트로 쿠키를 유출할 수 없다', async () => {
	let calls = 0;
	const http = new ApiHttp(apiConfig({ MOZIP_ACCESS_TOKEN: 'secret' }), async (_url, options) => {
		calls++;
		assert.equal(options?.redirect, 'error');
		assert.ok(options?.signal);
		return Response.json({ status: 'UP' });
	});
	for (const path of ['https://evil.com', '//evil.com', '/\\evil.com', '/../x', '/%2e%2e/x', '/api?query=mutation', '/api#fragment']) {
		await assert.rejects(http.request(path), /경로/);
	}
	assert.equal(calls, 0);
	await http.request('/api/health');
	assert.equal(calls, 1);
});

test('HTML 오류 응답, 네트워크 오류와 2MB 초과 응답을 처리한다', async () => {
	const html = new ApiHttp(apiConfig({}), async () => new Response('<html>secret</html>', { status: 403, headers: { 'content-type': 'text/html' } }));
	const result = await html.request('/health');
	assert.equal(result.status, 403);
	assert.equal(result.ok, false);
	assert.doesNotMatch(JSON.stringify(result), /secret/);
	const broken = new ApiHttp(apiConfig({}), async () => { throw new Error('secret request data'); });
	await assert.rejects(broken.request('/health'), error => error instanceof Error && !error.message.includes('secret'));
	const big = new ApiHttp(apiConfig({}), async () => Response.json({ value: 'x'.repeat(2_000_000) }));
	await assert.rejects(big.request('/health'), /2MB/);
});

test('도구 결과와 Discord 답변 크기를 제한하고 알려진 비밀값을 가린다', () => {
	const result = toolResult({ password: 'my-password', value: 'known-secret' }, ['known-secret']);
	assert.doesNotMatch(result.content[0]!.text, /my-password|known-secret/);
	assert.doesNotMatch(toolResult({ access_token: 'private-token', refresh_token: 'private-refresh' }).content[0]!.text, /private-token|private-refresh/);
	assert.match(redact('prefix abc suffix', ['abc']), /REDACTED/);
	const long = toolResult({ content: 'a'.repeat(40000) });
	assert.ok(JSON.parse(long.content[0]!.text).truncated);
	const parts = replyParts('x'.repeat(20000));
	assert.ok(parts.length <= 5);
	assert.ok(parts.every(part => part.length <= 2000));
});
