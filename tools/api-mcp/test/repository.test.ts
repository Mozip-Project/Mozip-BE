import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, mkdir, readFile, realpath, rm, writeFile } from 'node:fs/promises';
import { basename, dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { after, before, test } from 'node:test';

import { Repository } from '../src/repository.js';

let root: string;
let repository: Repository;
let revision: string;
const sourcePath = 'api/src/main/java/com/mozip/Example.java';
const source = 'package com.mozip;\n// cookie lookup\nclass Example {}\n';

function git(...args: string[]) {
	return execFileSync('git', ['-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', '-c', 'commit.gpgsign=false', '-c', 'core.autocrlf=false', '-c', `core.hooksPath=${join(root, 'empty-hooks')}`, ...args], { cwd: root, encoding: 'utf8', windowsHide: true });
}

async function put(path: string, content: string) {
	await mkdir(dirname(join(root, path)), { recursive: true });
	await writeFile(join(root, path), content, 'utf8');
}

before(async () => {
	root = await mkdtemp(join(await realpath(tmpdir()), 'mozip-repo-test-'));
	git('init', '--quiet');
	git('remote', 'add', 'origin', 'https://github.com/Mozip-Project/Mozip-BE.git');
	await put(sourcePath, source);
	await put('docs/agent/references/errors.md', Array.from({ length: 45 }, (_, i) => `COMMON_400 example ${i}`).join('\n'));
	await put('common/src/main/resources/graphql/schema.graphqls', 'type Query { health: String }');
	await put('.env', 'fixture-private-marker');
	await put('api/src/main/resources/application-dev.yml', 'fixture-private-marker');
	await put('local/notes.md', 'fixture-private-marker');
	await put('api/src/main/java/Large.java', 'large-marker\n' + 'x'.repeat(256_000));
	await put('link-target.txt', '../../../../.env');
	git('add', '.');
	const linkBlob = git('hash-object', '-w', 'link-target.txt').trim();
	git('update-index', '--add', '--cacheinfo', `120000,${linkBlob},api/src/main/java/Linked.java`);
	git('commit', '--quiet', '-m', 'fixture');
	revision = git('rev-parse', 'HEAD').trim();
	await put(sourcePath, 'uncommitted-private-marker');
	await put('api/src/main/java/Untracked.java', 'untracked-private-marker');
	repository = new Repository(root);
});

after(async () => {
	if (!root) return;
	assert.equal(await realpath(root), root);
	assert.ok(basename(root).startsWith('mozip-repo-test-'));
	await rm(root, { recursive: true, force: true });
});

test('커밋된 코드와 정확한 줄, 커밋 고정 GitHub 링크를 제공한다', async () => {
	const result = await repository.read(sourcePath, 2, 1);
	assert.equal(result.revision, revision);
	assert.equal(result.totalLines, 3);
	assert.equal(result.nextLine, 3);
	assert.deepEqual(result.lines, [{ number: 2, text: '// cookie lookup' }]);
	assert.equal(result.url, `https://github.com/Mozip-Project/Mozip-BE/blob/${revision}/${sourcePath}#L2`);
	assert.match(result.source, /미커밋 변경 제외/);
	assert.equal(await readFile(join(root, sourcePath), 'utf8'), 'uncommitted-private-marker');
});

test('검색은 고정 문자열, 대소문자 무시, 파일명과 디렉터리 범위를 지원한다', async () => {
	const result = await repository.search('COOKIE');
	assert.deepEqual('matches' in result && result.matches.map(match => [match.path, match.line]), [[sourcePath, 2]]);
	const names = await repository.search('Example.java', 'files');
	assert.equal('files' in names && names.files[0]?.path, sourcePath);
	const outside = await repository.search('cookie', 'content', 'common');
	assert.deepEqual('matches' in outside && outside.matches, []);
	const literal = await repository.search('.*');
	assert.deepEqual('matches' in literal && literal.matches, []);
	await assert.rejects(repository.search('cookie\npassword'), /줄바꿈/);
});

test('동일 파일의 많은 검색 결과도 페이지를 넘겨 읽는다', async () => {
	const first = await repository.search('COMMON_400');
	const second = await repository.search('COMMON_400', 'content', '', 20);
	const last = await repository.search('COMMON_400', 'content', '', 40);
	assert.equal('matches' in first && first.matches.length, 20);
	assert.equal('matches' in second && second.matches[0]?.line, 21);
	assert.equal('matches' in last && last.matches.length, 5);
	assert.equal(first.hasMore, true);
	assert.equal(last.hasMore, false);
});

test('설정, 개인 메모, 경로 우회, 링크 파일, 너무 큰 파일은 읽지 않는다', async () => {
	for (const path of ['.env', 'api/src/main/resources/application-dev.yml', 'local/notes.md', '../README.md', '/README.md', 'C:/secret.java', 'api\\src\\main\\java\\Example.java', 'api/src/main/java/../../../../.env', 'api/src/main/java/Example.java:stream', 'api/src/main/java/private.pem', 'api/src/main/java/private.key', 'api/src/main/java/Linked.java', 'api/src/main/java/Large.java', 'api/src/main/java/Untracked.java']) {
		await assert.rejects(repository.read(path));
	}
	for (const query of ['fixture-private-marker', 'uncommitted-private-marker', 'untracked-private-marker', 'large-marker']) {
		const result = await repository.search(query);
		assert.deepEqual('matches' in result && result.matches, []);
	}
	assert.equal((await repository.info()).fileCount, 3);
});

test('파일 줄 범위와 페이지 입력 제한을 적용한다', async () => {
	await assert.rejects(repository.read(sourcePath, 0), /시작 줄/);
	await assert.rejects(repository.read(sourcePath, 1, 121), /줄 수/);
	await assert.rejects(repository.read(sourcePath, 100), /초과/);
	await assert.rejects(repository.search('test', 'content', '', 1001), /offset/);
});
