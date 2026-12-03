import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, mkdir, realpath, rm, writeFile } from 'node:fs/promises';
import { basename, dirname, join } from 'node:path';
import { tmpdir } from 'node:os';
import { pathToFileURL } from 'node:url';
import { after, before, test } from 'node:test';

import { Repository } from '../src/repository.js';

let root: string;
let repository: Repository;
let initial: string;
let modified: string;
const oldPath = 'api/src/main/java/com/mozip/Original.java';
const path = 'api/src/main/java/com/mozip/Example.java';
const busyPath = 'api/src/main/java/com/mozip/Busy.java';
const source = 'class Example {\n  int login() {\n    return 1;\n  }\n  int logout() {\n    return 10;\n  }\n}\n';

function git(...args: string[]) {
	return execFileSync('git', ['-c', 'user.name=Committer', '-c', 'user.email=committer@example.invalid', '-c', 'commit.gpgsign=false', '-c', 'core.autocrlf=false', '-c', `core.hooksPath=${join(root, 'empty-hooks')}`, ...args], { cwd: root, encoding: 'utf8', windowsHide: true });
}

function commit(author: string, subject: string, ...options: string[]) {
	git('commit', '--quiet', `--author=${author} <fixture@example.invalid>`, '-m', subject, ...options);
	return git('rev-parse', 'HEAD').trim();
}

before(async () => {
	root = await mkdtemp(join(await realpath(tmpdir()), 'mozip-authorship-test-'));
	git('init', '--quiet');
	git('remote', 'add', 'origin', 'https://github.com/Mozip-Project/Mozip-BE.git');
	await mkdir(dirname(join(root, oldPath)), { recursive: true });
	await writeFile(join(root, oldPath), source);
	git('add', '.');
	initial = commit('Alice', 'Introduce APIs\n\nCo-authored-by: Charlie <charlie@example.invalid>', '--date=2025-02-01T00:00:00Z');
	git('mv', oldPath, path);
	commit('Renamer', 'Move controller');
	await writeFile(join(root, path), source.replace('return 1;', 'return 2;'));
	git('add', path);
	modified = commit('Bob', 'Change login', '--date=2024-01-01T00:00:00Z');
	await writeFile(join(root, path), source.replace('return 1;', 'return 2;').replace('return 10;', 'return 20;'));
	git('add', path);
	commit('Carol', 'Change other API');
	for (let index = 0; index < 32; index++) {
		await writeFile(join(root, busyPath), `class Busy { int value = ${index}; }\n`);
		git('add', busyPath);
		commit('Editor', `Change ${index}`);
	}
	await writeFile(join(root, path), 'uncommitted-private-marker');
	repository = new Repository(root);
});

after(async () => {
	if (!root) return;
	assert.equal(await realpath(root), root);
	assert.ok(basename(root).startsWith('mozip-authorship-test-'));
	await rm(root, { recursive: true, force: true });
});

test('메서드 범위와 이름 변경을 추적하고 다른 API 작성자·커미터·이메일을 섞지 않는다', async () => {
	const result = await repository.authorship(path, 2, 3);
	assert.deepEqual(result.contributors, ['Bob', 'Alice', 'Charlie']);
	assert.equal(result.latestChange?.commit, modified);
	assert.equal(result.latestChange?.author, 'Bob');
	assert.equal(result.earliestTrackedChange?.commit, initial);
	assert.equal(result.earliestTrackedChange?.url, `https://github.com/Mozip-Project/Mozip-BE/commit/${initial}`);
	assert.equal(result.endLine, 4);
	assert.equal(result.historyTruncated, false);
	assert.equal(result.shallow, false);
	assert.doesNotMatch(JSON.stringify(result), /Carol|Renamer|Committer|@example|uncommitted-private-marker/);
});

test('변경 이력이 조회 한도를 넘으면 최초 구현자를 추측하지 않는다', async () => {
	const result = await repository.authorship(busyPath, 1, 1);
	assert.equal(result.historyTruncated, true);
	assert.equal(result.changesRead, 30);
	assert.equal(result.earliestTrackedChange, null);
	assert.equal(result.latestChange?.subject, 'Change 31');
});

test('shallow 경계 커밋의 작성자를 코드 구현자로 오인하지 않는다', async () => {
	const clone = join(root, 'shallow');
	git('clone', '--quiet', '--depth=1', '--no-checkout', pathToFileURL(root).href, clone);
	const result = await new Repository(clone).authorship(path, 2, 3);
	assert.equal(result.shallow, true);
	assert.equal(result.earliestTrackedChange, null);
	assert.equal(result.latestChange, null);
	assert.deepEqual(result.contributors, []);
	assert.equal(result.unattributedBoundaryChanges, 1);
});

test('이력 조회에도 저장소 파일과 줄 범위 제한을 적용한다', async () => {
	for (const blocked of ['.env', 'api/src/main/resources/application-dev.yml', '../README.md', 'local/notes.md', 'api/src/main/java/Absent.java']) {
		await assert.rejects(repository.authorship(blocked, 1, 5));
	}
	await assert.rejects(repository.authorship(path, 0, 3));
	await assert.rejects(repository.authorship(path, 1, 121));
	await assert.rejects(repository.authorship(path, 100, 1));
});
