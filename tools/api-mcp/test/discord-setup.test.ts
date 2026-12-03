import assert from 'node:assert/strict';
import { test } from 'node:test';

import { inferDiscordSettings, updateEnvFile } from '../src/discord-setup.js';

const application = { id: '111111111111111111', owner: { id: '222222222222222222' } };
const guilds = [{ id: '333333333333333333', name: 'Development' }];
const env = { DISCORD_BOT_TOKEN: 'fixture-token' };

test('토큰의 앱, 단일 설치 서버, 소유자로 설정을 채운다', () => {
	const result = inferDiscordSettings(application, guilds, env);
	assert.deepEqual(result.updates, { DISCORD_APPLICATION_ID: application.id, DISCORD_GUILD_ID: guilds[0]!.id, DISCORD_ALLOWED_USER_IDS: application.owner.id });
	assert.ok(result.installed);
});

test('기존 HTTP 콜백 앱, 다른 앱 ID와 애매한 서버 선택은 거부한다', () => {
	assert.throws(() => inferDiscordSettings({ ...application, interactions_endpoint_url: 'https://example.com/callback' }, guilds, env), /HTTP 콜백/);
	assert.throws(() => inferDiscordSettings(application, guilds, { ...env, DISCORD_APPLICATION_ID: '444444444444444444' }), /앱 ID/);
	assert.throws(() => inferDiscordSettings(application, [...guilds, { id: '444444444444444444', name: 'Second' }], env), /여러 서버/);
	assert.throws(() => inferDiscordSettings(application, guilds, { ...env, DISCORD_GUILD_ID: '444444444444444444' }), /설치되어/);
});

test('기존 사용자 선택을 유지하고 팀 앱은 팀 소유자로 제한한다', () => {
	const teamApplication = { ...application, team: { owner_user_id: '444444444444444444' } };
	assert.equal(inferDiscordSettings(teamApplication, guilds, env).updates.DISCORD_ALLOWED_USER_IDS, '444444444444444444');
	assert.equal(inferDiscordSettings(teamApplication, guilds, { ...env, DISCORD_ALLOWED_USER_IDS: '555555555555555555' }).updates.DISCORD_ALLOWED_USER_IDS, '555555555555555555');
});

test('설치 전에는 설치 URL을 안내하고 기존 비밀값을 바꾸지 않는다', () => {
	const result = inferDiscordSettings(application, [], env);
	assert.equal(result.installed, false);
	assert.equal(new URL(result.installUrl).searchParams.get('client_id'), application.id);
	const original = 'ANTHROPIC_API_KEY=fixture-secret\nDISCORD_BOT_TOKEN=fixture-token\nDISCORD_APPLICATION_ID=\n';
	const updated = updateEnvFile(original, result.updates);
	assert.ok(updated.includes('ANTHROPIC_API_KEY=fixture-secret\nDISCORD_BOT_TOKEN=fixture-token\n'));
	assert.ok(updated.includes(`DISCORD_APPLICATION_ID=${application.id}`));
	assert.equal(updated.split('DISCORD_APPLICATION_ID=').length, 2);
});
