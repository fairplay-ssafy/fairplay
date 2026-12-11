// node --test scripts/harness/agent-scope-check.test.mjs
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { changedPaths, decideStop, findViolations, inScope, normalizeAgentName } from './agent-scope-check.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, '..', '..');

test('에이전트 이름: Codex 밑줄 → 하이픈', () => {
  assert.equal(normalizeAgentName('consistency_reviewer'), 'consistency-reviewer');
  assert.equal(normalizeAgentName('backend'), 'backend');
});

test('범위 판정', () => {
  assert.ok(inScope('backend/src/A.java', ['backend/']));
  assert.ok(!inScope('backend-old/A.java', ['backend/']));
  assert.ok(!inScope('frontend/a.ts', ['backend/']));
  assert.ok(inScope('backend/src/test/X.java', ['backend/src/test/']));
  assert.ok(!inScope('backend/src/main/X.java', ['backend/src/test/']));
  assert.ok(!inScope('README.md', []));
});

test('시작 이후 바뀐 파일만 본다 (시작 전부터 있던 변경은 제외)', () => {
  const before = { 'frontend/a.ts': 'h1', 'docs/x.md': 'h2' };
  const after = { 'frontend/a.ts': 'h1', 'docs/x.md': 'h2', 'backend/B.java': 'h3', 'frontend/b.ts': 'h4' };
  assert.deepEqual(changedPaths(before, after), ['backend/B.java', 'frontend/b.ts']);
  assert.deepEqual(findViolations(before, after, ['backend/']), ['frontend/b.ts']);
  // 시작 전 변경을 되돌린 것도 변경이다
  assert.deepEqual(findViolations({ 'docs/x.md': 'h2' }, {}, ['backend/']), ['docs/x.md']);
});

test('종료 판정: 위반 없으면 통과, 있으면 한 번만 돌려보냄', () => {
  const base = { agent: 'backend', scope: ['backend/'] };
  assert.deepEqual(decideStop({ ...base, tool: 'codex', violations: [], stopHookActive: false }), { output: {}, done: true });

  const codex = decideStop({ ...base, tool: 'codex', violations: ['frontend/a.ts'], stopHookActive: false });
  assert.equal(codex.output.decision, 'block');
  assert.match(codex.output.reason, /되돌린 뒤/);
  assert.match(codex.output.reason, /frontend\/a\.ts/);
  assert.equal(codex.done, false);

  const claude = decideStop({ ...base, tool: 'claude', violations: ['frontend/a.ts'], stopHookActive: false });
  assert.equal(claude.output.decision, 'block');
  assert.match(claude.output.reason, /메인 대화가 확인하고 되돌린다/);

  const second = decideStop({ ...base, tool: 'codex', violations: ['frontend/a.ts'], stopHookActive: true });
  assert.equal(second.output.decision, undefined);
  assert.match(second.output.systemMessage, /직접 확인하고 되돌려/);
  assert.equal(second.done, true);
});

test('실제 git 레포에서 start → 수정 → stop', () => {
  const dir = mkdtempSync(path.join(tmpdir(), 'fp-scope-'));
  try {
    const run = (...args) => execFileSync('git', args, { cwd: dir, stdio: 'ignore' });
    run('init', '-q');
    run('config', 'user.email', 't@t');
    run('config', 'user.name', 't');
    cpSync(path.join(repoRoot, '.agents', 'agents'), path.join(dir, '.agents', 'agents'), { recursive: true });
    mkdirSync(path.join(dir, 'backend'));
    mkdirSync(path.join(dir, 'frontend'));
    writeFileSync(path.join(dir, 'backend', 'A.java'), 'a');
    writeFileSync(path.join(dir, 'frontend', 'a.ts'), 'a');
    writeFileSync(path.join(dir, 'frontend', 'already.ts'), 'a');
    run('add', '.');
    run('commit', '-qm', 'init');
    writeFileSync(path.join(dir, 'frontend', 'already.ts'), 'changed before agent'); // 시작 전 변경

    const script = path.join(here, 'agent-scope-check.mjs');
    const hook = (mode, payload) =>
      spawnSync('node', [script, mode, '--tool', 'codex'], { input: JSON.stringify({ cwd: dir, agent_id: 'a1', ...payload }), encoding: 'utf8' });

    const start = hook('start', { agent_type: 'backend' });
    assert.equal(start.status, 0);
    assert.match(start.stdout, /backend\/ 아래 파일만/);

    writeFileSync(path.join(dir, 'backend', 'A.java'), 'b'); // 범위 안
    writeFileSync(path.join(dir, 'frontend', 'a.ts'), 'b'); // 범위 밖
    writeFileSync(path.join(dir, 'frontend', 'new.ts'), 'n'); // 범위 밖 새 파일

    const first = JSON.parse(hook('stop', { agent_type: 'backend', stop_hook_active: false }).stdout);
    assert.equal(first.decision, 'block');
    assert.match(first.reason, /frontend\/a\.ts/);
    assert.match(first.reason, /frontend\/new\.ts/);
    assert.doesNotMatch(first.reason, /already\.ts/);
    assert.doesNotMatch(first.reason, /A\.java/);

    // 에이전트가 되돌림
    writeFileSync(path.join(dir, 'frontend', 'a.ts'), 'a');
    rmSync(path.join(dir, 'frontend', 'new.ts'));
    const second = JSON.parse(hook('stop', { agent_type: 'backend', stop_hook_active: true }).stdout);
    assert.deepEqual(second, {});

    // FairPlay 에이전트가 아니면 통과
    assert.deepEqual(JSON.parse(hook('stop', { agent_type: 'explorer' }).stdout), {});
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
