const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const assert = require('node:assert/strict');

const workflow = readFileSync(join(__dirname, '../workflows/pr-metadata.yml'), 'utf8').replace(/\r\n/g, '\n');
const source = workflow.split('          script: |\n')[1].replace(/^ {12}/gm, '');
const execute = new (Object.getPrototypeOf(async function () {}).constructor)('github', 'context', source);

function fixture(overrides = {}) {
  const pr = {
    number: 10, state: 'open', title: 'feat: add feature', labels: [], assignees: [],
    user: { login: 'author', type: 'User' },
    head: { repo: { id: 20 }, ref: 'feat/topic', sha: 'abc' },
    base: { repo: { full_name: 'org/repo' } }, ...overrides,
  };
  const run = {
    event: 'pull_request', conclusion: 'success', path: '.github/workflows/pr-metadata-request.yml',
    repository: { full_name: 'org/repo' },
    head_repository: { id: 20, owner: { login: 'fork-owner' } }, head_branch: 'feat/topic', head_sha: 'abc',
  };
  const context = { repo: { owner: 'org', repo: 'repo' }, eventName: 'workflow_run', payload: { workflow_run: { id: 42 } } };
  const calls = [];
  const issues = Object.fromEntries(['addLabels', 'removeLabel', 'addAssignees'].map(name => [name, async args => {
    calls.push([name, args]);
    if (name === 'addLabels') pr.labels.push(...args.labels.map(name => ({ name })));
    if (name === 'removeLabel') pr.labels = pr.labels.filter(label => label.name !== args.name);
    if (name === 'addAssignees') pr.assignees.push(...args.assignees.map(login => ({ login })));
  }]));
  issues.checkUserCanBeAssigned = async () => ({});
  const github = {
    rest: { actions: { getWorkflowRun: async () => ({ data: run }) },
      pulls: { list: Symbol('list'), get: async () => ({ data: pr }) }, issues },
    paginate: async (method, args) => {
      assert.equal(method, github.rest.pulls.list);
      assert.equal(args.head, 'fork-owner:feat/topic');
      assert.equal(args.state, 'open');
      return [pr];
    },
  };
  return { pr, run, context, calls, github, exec: () => execute(github, context) };
}

test('supported titles replace only managed labels and preserve existing assignees', async () => {
  for (const title of ['fix: bug', 'fix(api): bug', 'fix!: bug', '[FIX] bug']) {
    const f = fixture({ title, labels: [{ name: '✨ feat' }, { name: 'urgent' }], assignees: [{ login: 'owner' }] });
    await f.exec();
    assert.deepEqual(f.pr.labels.map(x => x.name).sort(), ['urgent', '🐛 fix'].sort());
    assert.deepEqual(f.calls.map(x => x[0]), ['addLabels', 'removeLabel']);
  }
});

test('fork PR without payload pull_requests is reconciled, and repeat runs are idempotent', async () => {
  const f = fixture();
  await f.exec();
  await f.exec();
  assert.deepEqual(f.calls.map(x => x[0]), ['addLabels', 'addAssignees']);
  for (const [, args] of f.calls) {
    assert.equal(args.owner, 'org');
    assert.equal(args.repo, 'repo');
    assert.equal(args.issue_number, 10);
  }
});

test('wrong workflow, event, outcome or repository cannot trigger mutations', async () => {
  for (const change of [{ event: 'push' }, { conclusion: 'failure' }, { path: '.github/workflows/evil.yml' },
    { repository: { full_name: 'attacker/repo' } }, { head_repository: null }]) {
    const f = fixture();
    Object.assign(f.run, change);
    await assert.rejects(f.exec(), /Unexpected/);
    assert.deepEqual(f.calls, []);
  }
});

test('source repository, branch and SHA must match both list and refreshed PR', async () => {
  for (const change of [{ head: { repo: { id: 999 }, ref: 'feat/topic', sha: 'abc' } },
    { head: { repo: { id: 20 }, ref: 'other', sha: 'abc' } },
    { head: { repo: { id: 20 }, ref: 'feat/topic', sha: 'old' } },
    { base: { repo: { full_name: 'attacker/repo' } } }]) {
    for (const refreshed of [false, true]) {
      const f = fixture(refreshed ? {} : change);
      if (refreshed) f.github.rest.pulls.get = async () => ({ data: { ...f.pr, ...change } });
      await f.exec();
      assert.deepEqual(f.calls, []);
    }
  }
});

test('closed PRs are ignored, bots and unavailable users are not assigned', async () => {
  const closed = fixture({ state: 'closed' });
  await closed.exec();
  assert.deepEqual(closed.calls, []);
  const bot = fixture({ user: { login: 'bot', type: 'Bot' } });
  await bot.exec();
  assert.deepEqual(bot.calls.map(x => x[0]), ['addLabels']);
  const unavailable = fixture();
  unavailable.github.rest.issues.checkUserCanBeAssigned = async () => { throw { status: 404 }; };
  await unavailable.exec();
  assert.deepEqual(unavailable.calls.map(x => x[0]), ['addLabels']);
  const denied = fixture();
  denied.github.rest.issues.checkUserCanBeAssigned = async () => { throw { status: 403 }; };
  await assert.rejects(denied.exec(), error => error.status === 403);
});

test('manual recovery validates number and treats title as data', async () => {
  for (const input of ['0', '-1', '1;exit', '9007199254740993', '']) {
    const f = fixture();
    f.context.eventName = 'workflow_dispatch';
    f.context.payload = { inputs: { pull_number: input } };
    await assert.rejects(f.exec(), /positive integer/);
    assert.deepEqual(f.calls, []);
  }
  const f = fixture({ title: '${throw new Error("executed")} `echo unsafe`', assignees: [{ login: 'owner' }] });
  f.context.eventName = 'workflow_dispatch';
  f.context.payload = { inputs: { pull_number: '10' } };
  await f.exec();
  assert.deepEqual(f.calls, []);
});

test('privileged workflow never loads PR code or artifacts', () => {
  const permissions = workflow.match(/^permissions:\n((?: {2}[^\n]+\n)+)/m)?.[1];
  assert.ok(permissions, 'privileged workflow must declare explicit permissions');
  assert.match(permissions, /^  pull-requests: write$/m,
    'PR labels and assignees require write access to pull requests');
  assert.doesNotMatch(permissions, /^  contents: write$/m);
  assert.doesNotMatch(workflow, /actions\/(?:checkout|download-artifact)|pull_request_target|\$\{\{[^}]*\.title/);
  const request = readFileSync(join(__dirname, '../workflows/pr-metadata-request.yml'), 'utf8');
  assert.match(request, /permissions: \{\}/);
  assert.doesNotMatch(request, /uses:/);
});
