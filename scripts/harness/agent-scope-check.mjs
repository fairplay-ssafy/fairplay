#!/usr/bin/env node
// 에이전트 종료 시 범위 검사 — SubagentStart / SubagentStop hook. Claude Code와 Codex 공용.
//
//   node agent-scope-check.mjs start --tool codex   # 에이전트 시작: 작업 트리 상태 저장 (+ Codex에는 범위 안내)
//   node agent-scope-check.mjs stop  --tool codex   # 에이전트 종료: 그 사이 바뀐 파일 중 범위 밖이 있으면 돌려보낸다
//
// Codex는 파일 수정 직전 hook에 에이전트 정보가 없어 scope-guard.mjs로 막을 수 없다. 그래서 끝날 때 검사한다.
// Claude Code는 scope-guard.mjs가 실행 전에 막고, 이 검사는 Bash로 빠져나간 변경을 잡는 안전망이다.
//
// - 범위는 .agents/agents/<이름>.md의 scope를 그대로 쓴다. FairPlay 에이전트가 아니면 아무것도 하지 않는다.
// - 시작 시점 대비 내용이 바뀐 파일만 본다. 시작 전부터 있던 변경은 그 에이전트 탓으로 보지 않는다.
// - 에이전트를 동시에 돌리면 다른 에이전트의 변경도 섞인다. Codex에서는 구현 에이전트를 하나씩 돌린다 (HARNESS.md).
// - 돌려보내기는 한 번만 한다 (무한 반복 방지). 두 번째에도 남아 있으면 끝내게 두고 사용자에게 경고한다.
//
// 상태 파일은 .git/fairplay-harness/<agent_id>.json (커밋되지 않는다).

import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseAgent } from './sync.mjs';

// ---------------------------------------------------------------- 순수 함수 (테스트 대상)
export function normalizeAgentName(agentType) {
  return String(agentType ?? '').trim().replace(/_/g, '-');
}

export function inScope(rel, scope) {
  return scope.some((s) => {
    const p = s.replace(/^\.\//, '').replace(/\/*$/, '/');
    return p === '/' || `${rel}/`.startsWith(p) || rel.startsWith(p);
  });
}

// before·after: { 경로: 내용 해시 | 'deleted' } (작업 트리에서 HEAD와 다른 파일만)
export function changedPaths(before, after) {
  const all = new Set([...Object.keys(before), ...Object.keys(after)]);
  return [...all].filter((p) => before[p] !== after[p]).sort();
}

export function findViolations(before, after, scope) {
  return changedPaths(before, after).filter((p) => !inScope(p, scope));
}

export function decideStop({ tool, agent, scope, violations, stopHookActive }) {
  if (violations.length === 0) return { output: {}, done: true };
  const list = violations.slice(0, 20).map((p) => `- ${p}`).join('\n') + (violations.length > 20 ? `\n- … 외 ${violations.length - 20}개` : '');
  const scopeText = scope.length === 0 ? '읽기 전용' : scope.map((s) => `\`${s}\``).join(', ');
  const header = `[FairPlay 하네스] ${agent} 에이전트(수정 범위: ${scopeText})가 범위 밖 파일을 바꿨어요.\n${list}`;

  if (stopHookActive) {
    return {
      output: { systemMessage: `${header}\n에이전트를 한 번 돌려보냈지만 남아 있어요. 위 파일을 직접 확인하고 되돌려 주세요 (git diff로 확인).` },
      done: true,
    };
  }
  const how =
    tool === 'codex'
      ? '위 파일을 이 에이전트가 시작하기 전 상태로 되돌린 뒤(새로 만든 파일은 삭제) 끝내라. 필요했던 변경은 보고서 "다른 영역 요청"에 남긴다.'
      : '이 에이전트는 범위 밖 파일을 직접 되돌릴 수 없다. 보고서 "다른 영역 요청"에 어떤 파일을 왜 바꿨는지 적고 끝내라. 메인 대화가 확인하고 되돌린다.';
  const note = '다른 에이전트나 사람이 동시에 바꾼 파일이라면 되돌리지 말고 그렇다고 보고한다.';
  return { output: { decision: 'block', reason: `${header}\n${how}\n${note}` }, done: false };
}

// ---------------------------------------------------------------- git·파일
function git(args, cwd, input) {
  return execFileSync('git', args, { cwd, encoding: 'utf8', input, stdio: [input === undefined ? 'ignore' : 'pipe', 'pipe', 'ignore'], maxBuffer: 64 * 1024 * 1024 });
}

export function snapshot(repoRoot) {
  const raw = git(['status', '--porcelain=v1', '-z', '-uall'], repoRoot);
  const entries = raw.split('\0').filter(Boolean);
  const paths = [];
  for (let i = 0; i < entries.length; i++) {
    const e = entries[i];
    const xy = e.slice(0, 2);
    paths.push(e.slice(3));
    if (xy[0] === 'R' || xy[0] === 'C') {
      paths.push(entries[i + 1]); // 이름 바꾸기의 원래 경로
      i++;
    }
  }
  const result = {};
  const existing = [];
  for (const p of paths) {
    const full = path.join(repoRoot, p);
    if (existsSync(full) && statSync(full).isFile()) existing.push(p);
    else result[p] = 'deleted';
  }
  if (existing.length > 0) {
    const hashes = git(['hash-object', '--stdin-paths'], repoRoot, `${existing.join('\n')}\n`).trim().split('\n');
    existing.forEach((p, i) => (result[p] = hashes[i]));
  }
  return result;
}

function loadScopes(repoRoot) {
  const dir = path.join(repoRoot, '.agents', 'agents');
  const scopes = {};
  if (!existsSync(dir)) return scopes;
  for (const f of readdirSync(dir).filter((x) => x.endsWith('.md') && !x.startsWith('_'))) {
    const a = parseAgent(readFileSync(path.join(dir, f), 'utf8').replace(/\r\n/g, '\n'), f);
    scopes[a.name] = a.scope;
  }
  return scopes;
}

function stateFile(repoRoot, agentId) {
  const gitDir = git(['rev-parse', '--absolute-git-dir'], repoRoot).trim();
  const dir = path.join(gitDir, 'fairplay-harness');
  mkdirSync(dir, { recursive: true });
  // 하루 지난 상태 파일 정리 (비정상 종료로 남은 것)
  for (const f of readdirSync(dir)) {
    const full = path.join(dir, f);
    if (Date.now() - statSync(full).mtimeMs > 24 * 60 * 60 * 1000) rmSync(full, { force: true });
  }
  return path.join(dir, `${String(agentId || 'unknown').replace(/[^A-Za-z0-9_.-]/g, '_')}.json`);
}

// ---------------------------------------------------------------- 실행
const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const mode = process.argv[2];
  const toolIdx = process.argv.indexOf('--tool');
  const tool = toolIdx > 0 ? process.argv[toolIdx + 1] : 'claude';
  const pass = () => {
    if (mode === 'stop') process.stdout.write('{}\n'); // Codex는 종료 hook에 JSON 출력이 필요하다
    process.exit(0);
  };

  let input;
  try {
    input = JSON.parse(readFileSync(0, 'utf8'));
  } catch {
    pass();
  }

  try {
    const cwd = input.cwd || process.cwd();
    const repoRoot = git(['rev-parse', '--show-toplevel'], cwd).trim();
    const agent = normalizeAgentName(input.agent_type);
    const scopes = loadScopes(repoRoot);
    if (!(agent in scopes)) pass();
    const scope = scopes[agent];
    const file = stateFile(repoRoot, input.agent_id);

    if (mode === 'start') {
      writeFileSync(file, JSON.stringify({ agent, startedAt: new Date().toISOString(), files: snapshot(repoRoot) }));
      if (tool === 'codex') {
        // Codex는 시작 hook의 stdout을 에이전트에게 추가 지시로 준다
        const text = scope.length === 0 ? '읽기 전용이다. 레포 안 파일을 만들거나 고치지 않는다.' : `${scope.join(', ')} 아래 파일만 고친다.`;
        process.stdout.write(`[FairPlay 하네스] ${agent} 에이전트의 수정 범위: ${text} 끝날 때 범위 밖 변경을 검사한다.\n`);
      }
      process.exit(0);
    }

    if (mode === 'stop') {
      if (!existsSync(file)) pass(); // 시작 상태가 없으면 판단하지 않는다
      const before = JSON.parse(readFileSync(file, 'utf8')).files;
      const violations = findViolations(before, snapshot(repoRoot), scope);
      const { output, done } = decideStop({ tool, agent, scope, violations, stopHookActive: Boolean(input.stop_hook_active) });
      if (done) rmSync(file, { force: true });
      process.stdout.write(`${JSON.stringify(output)}\n`);
      process.exit(0);
    }
  } catch {
    // hook 오류로 작업이 멈추지 않게 한다
  }
  pass();
}
