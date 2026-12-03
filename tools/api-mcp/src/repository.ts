import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

const execute = promisify(execFile);
const DEFAULT_ROOT = fileURLToPath(new URL('../../../', import.meta.url));
const MAX_FILE_BYTES = 256_000;
const PAGE_SIZE = 20;
const HISTORY_LIMIT = 30;

function allowedPath(path: string) {
	if (!path || /[\\:\x00-\x1f%]/.test(path) || path.split('/').some(part => !part || part === '.' || part === '..')) return false;
	return /^(api|common|worker)\/src\/(main|test)\/java\/.+\.java$/.test(path)
		|| /^common\/src\/main\/resources\/graphql\/[^/]+\.graphqls$/.test(path)
		|| /^docs\/agent\/(rules|references|decisions)\/.+\.md$/.test(path)
		|| /^db\/ddl\/[^/]+\.sql$/.test(path)
		|| ['README.md', 'db/README.md', 'build.gradle', 'settings.gradle', 'api/build.gradle', 'common/build.gradle', 'worker/build.gradle'].includes(path);
}

function prefixMatches(path: string, prefix: string) {
	return !prefix || path === prefix || path.startsWith(`${prefix.replace(/\/$/, '')}/`);
}

export class Repository {
	constructor(private readonly root = process.env.MOZIP_REPOSITORY_ROOT || DEFAULT_ROOT) {}

	private async git(args: string[], emptyOnOne = false) {
		try {
			const { stdout } = await execute('git', ['--no-pager', '--literal-pathspecs', '-c', 'core.quotepath=false', ...args], {
				cwd: this.root, encoding: 'utf8', timeout: 10_000, maxBuffer: 8_000_000,
				windowsHide: true, env: { ...process.env, GIT_TERMINAL_PROMPT: '0' },
			});
			return stdout;
		} catch (error) {
			if (emptyOnOne && (error as { code?: number }).code === 1) return '';
			throw new Error('저장소 조회에 실패했습니다. Git 설치, MOZIP_REPOSITORY_ROOT와 검색 범위를 확인하세요.');
		}
	}

	private async snapshot() {
		const revision = (await this.git(['rev-parse', '--verify', 'HEAD'])).trim();
		if (!/^[a-f0-9]{40,64}$/.test(revision)) throw new Error('저장소 커밋을 확인할 수 없습니다.');
		const [tree, branch, remote] = await Promise.all([
			this.git(['ls-tree', '-r', '-l', '-z', revision]),
			this.git(['symbolic-ref', '--quiet', '--short', 'HEAD'], true),
			this.git(['remote', 'get-url', 'origin']).catch(() => ''),
		]);
		const files = tree.split('\0').flatMap(entry => {
			const match = /^(100644|100755) blob [a-f0-9]+\s+(\d+)\t(.+)$/.exec(entry);
			return match && Number(match[2]) <= MAX_FILE_BYTES && allowedPath(match[3]!) ? [match[3]!] : [];
		}).sort();
		const github = /^(?:https:\/\/github\.com\/|git@github\.com:)([\w.-]+\/[\w.-]+?)(?:\.git)?$/.exec(remote.trim());
		return {
			source: '로컬 Git HEAD 커밋 (미커밋 변경 제외, 배포 버전과 다를 수 있음)',
			revision, branch: branch.trim() || 'detached HEAD',
			repositoryUrl: github ? `https://github.com/${github[1]}` : undefined,
			files,
		};
	}

	private source(snapshot: Awaited<ReturnType<Repository['snapshot']>>) {
		const { files: _files, ...source } = snapshot;
		return source;
	}

	private url(snapshot: Awaited<ReturnType<Repository['snapshot']>>, path: string, line?: number) {
		return snapshot.repositoryUrl
			? `${snapshot.repositoryUrl}/blob/${snapshot.revision}/${path.split('/').map(encodeURIComponent).join('/')}${line ? `#L${line}` : ''}`
			: undefined;
	}

	async info() {
		const snapshot = await this.snapshot();
		return {
			...this.source(snapshot), fileCount: snapshot.files.length,
			searchable: ['api/common/worker Java 코드와 테스트', 'GraphQL SDL', 'docs/agent 규칙, 참고자료, 결정 기록', 'DDL, DB 설명, Gradle 빌드 설정'],
		};
	}

	async search(query: string, target: 'content' | 'files' = 'content', pathPrefix = '', offset = 0) {
		if (!query.trim() || query.length > 200 || /[\r\n\0]/.test(query)) throw new Error('검색어는 줄바꿈 없는 1~200자 문자열이어야 합니다.');
		if (!Number.isInteger(offset) || offset < 0 || offset > 1000) throw new Error('offset은 0~1000이어야 합니다.');
		const snapshot = await this.snapshot();
		const files = snapshot.files.filter(path => prefixMatches(path, pathPrefix));
		if (target === 'files') {
			const matches = files.filter(path => path.toLowerCase().includes(query.toLowerCase()));
			return {
				...this.source(snapshot), offset, hasMore: matches.length > offset + PAGE_SIZE,
				files: matches.slice(offset, offset + PAGE_SIZE).map(path => ({ path, url: this.url(snapshot, path) })),
			};
		}
		const matches: { path: string; line: number; text: string; url?: string }[] = [];
		// 허용한 커밋의 파일만 고정 문자열로 검색하고 작업 트리나 임의 명령은 실행하지 않음
		for (let start = 0; start < files.length && matches.length <= offset + PAGE_SIZE; start += 20) {
			const batch = files.slice(start, start + 20);
			const output = await this.git(['grep', '--no-color', '--line-number', '--fixed-strings', '--ignore-case', '-I', '-e', query, snapshot.revision, '--', ...batch], true);
			for (const record of output.split('\n')) {
				const match = /^[a-f0-9]+:([^:]+):(\d+):(.*)$/.exec(record);
				if (!match || !batch.includes(match[1]!)) continue;
				const path = match[1]!;
				const line = Number(match[2]);
				const text = match[3]!;
				matches.push({ path, line, text: text.length > 300 ? `${text.slice(0, 300)} [줄 생략: read_repository_file로 확인]` : text, url: this.url(snapshot, path, line) });
				if (matches.length > offset + PAGE_SIZE) break;
			}
		}
		return { ...this.source(snapshot), offset, hasMore: matches.length > offset + PAGE_SIZE, matches: matches.slice(offset, offset + PAGE_SIZE) };
	}

	private async fileRange(path: string, startLine: number, lineCount: number) {
		if (!allowedPath(path)) throw new Error('허용된 저장소 코드/문서 경로만 읽을 수 있습니다.');
		if (!Number.isInteger(startLine) || startLine < 1 || !Number.isInteger(lineCount) || lineCount < 1 || lineCount > 120) {
			throw new Error('시작 줄은 1 이상, 줄 수는 1~120이어야 합니다.');
		}
		const snapshot = await this.snapshot();
		if (!snapshot.files.includes(path)) throw new Error('해당 커밋에 읽을 수 있는 파일이 없습니다. 링크 파일과 256KB 초과 파일은 제외됩니다.');
		// Git blob을 읽어 심볼릭 링크, junction, 작업 트리의 비밀 파일로 이어지는 경로를 따라가지 않음
		const text = await this.git(['show', `${snapshot.revision}:${path}`]);
		const allLines = text.replace(/\r\n/g, '\n').split('\n');
		if (allLines.at(-1) === '') allLines.pop();
		if (startLine > allLines.length && allLines.length) throw new Error(`시작 줄이 파일의 ${allLines.length}줄을 초과했습니다.`);
		return { snapshot, allLines, endLine: Math.min(allLines.length, startLine - 1 + lineCount) };
	}

	async authorship(path: string, startLine: number, lineCount: number) {
		const { snapshot, allLines, endLine } = await this.fileRange(path, startLine, lineCount);
		if (!allLines.length) throw new Error('빈 파일에는 추적할 코드 줄이 없습니다.');
		const [output, shallow] = await Promise.all([
			// 현재 메서드의 줄 이력만 추적. 패치, 이메일, 과거 파일 내용은 반환하지 않음
			this.git(['log', '--no-patch', '--no-ext-diff', '--no-textconv', '--topo-order', `--max-count=${HISTORY_LIMIT + 1}`,
				'--format=%H%x00%an%x00%aI%x00%s%x00%(trailers:key=Co-authored-by,valueonly,separator=%x1f)%x00',
				`-L${startLine},${endLine}:${path}`, snapshot.revision]),
			this.git(['rev-parse', '--is-shallow-repository']),
		]);
		const fields = output.split('\0');
		const changes = [];
		for (let index = 0; index + 5 <= fields.length; index += 5) {
			const commit = fields[index]!.trim();
			if (!/^[a-f0-9]{40,64}$/.test(commit)) throw new Error('Git 변경 이력을 해석할 수 없습니다.');
			changes.push({
				commit, author: fields[index + 1]!.trim().slice(0, 200), authoredAt: fields[index + 2]!.trim(),
				subject: fields[index + 3]!.trim().slice(0, 300),
				coAuthors: fields[index + 4]!.split('\x1f').flatMap(value => {
					const name = /^\s*([^<>\r\n]+?)\s*<[^<>\r\n]+>\s*$/.exec(value)?.[1]?.trim();
					return name ? [name.slice(0, 200)] : [];
				}).slice(0, 10),
				url: snapshot.repositoryUrl ? `${snapshot.repositoryUrl}/commit/${commit}` : undefined,
			});
		}
		const historyTruncated = changes.length > HISTORY_LIMIT;
		const isShallow = shallow.trim() !== 'false';
		// 얕은 복제의 경계 커밋은 전체 파일이 추가된 것처럼 보이므로 구현 기여자로 오인하지 않음
		const boundary = isShallow ? new Set((await this.git(['rev-list', '--max-parents=0', snapshot.revision])).trim().split('\n')) : new Set<string>();
		const scanned = changes.slice(0, HISTORY_LIMIT);
		const history = scanned.filter(change => !boundary.has(change.commit));
		const contributors = [...new Set(history.flatMap(change => [change.author, ...change.coAuthors]))];
		return {
			...this.source(snapshot), path, startLine, endLine, url: this.url(snapshot, path, startLine),
			basis: '선택한 코드 줄의 Git log -L 이력. Git author와 Co-authored-by 이름이며 현재 담당자를 의미하지 않음.',
			contributors: contributors.slice(0, 30), contributorsTruncated: contributors.length > 30,
			latestChange: history[0] ?? null,
			earliestTrackedChange: historyTruncated || isShallow ? null : history.at(-1) ?? null,
			recentChanges: history.slice(0, 5), changesRead: scanned.length, historyTruncated, shallow: isShallow,
			unattributedBoundaryChanges: scanned.length - history.length,
			limitations: '최초 추적 변경은 최초 구현자 확정이 아님. squash/병합, 코드 이동·재작성으로 기여자가 누락될 수 있음. 이력 제한 또는 shallow clone이면 최초 추적 변경도 제공하지 않음. shallow 경계의 작성자는 구현 기여자에서 제외.',
		};
	}

	async read(path: string, startLine = 1, lineCount = 80) {
		const { snapshot, allLines } = await this.fileRange(path, startLine, lineCount);
		let remaining = 12000;
		const lines: { number: number; text: string }[] = [];
		let truncated = false;
		for (let index = startLine - 1; index < Math.min(allLines.length, startLine - 1 + lineCount); index++) {
			const line = allLines[index]!;
			if (line.length > remaining) {
				if (!lines.length) lines.push({ number: index + 1, text: `${line.slice(0, remaining)} [줄 생략]` });
				truncated = true;
				break;
			}
			lines.push({ number: index + 1, text: line });
			remaining -= line.length;
		}
		const endLine = lines.at(-1)?.number ?? 0;
		return {
			...this.source(snapshot), path, url: this.url(snapshot, path, startLine), totalLines: allLines.length,
			lines, truncated, nextLine: endLine < allLines.length ? endLine + 1 : null,
		};
	}
}
