#!/usr/bin/env node
// PreToolUse hook — Claude Code와 Codex가 함께 쓰는 안전장치.
//
// 두 도구 모두 stdin으로 { tool_name, tool_input, cwd, ... } JSON을 넘기고,
// 종료 코드 2 + stderr 메시지로 도구 실행을 막을 수 있다.
//   - Claude Code: Bash(tool_input.command), Edit·MultiEdit(file_path, new_string/edits), Write(file_path, content)
//   - Codex:       Bash(tool_input.command), apply_patch(tool_input.command = 패치 본문)
//
// 규칙은 AGENTS.md "하지 말 것"과 같다. 규칙을 바꾸면 scripts/harness/guard.test.mjs도 고친다.

import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { splitCommands, tokenize } from './scope-guard.mjs';

const PROTECTED_BRANCHES = ['main', 'develop'];
// 다음 인자를 값으로 받는 git 전역 옵션 (`--git-dir=x`처럼 붙여 쓰면 값이 따로 없다)
const GIT_OPTIONS_WITH_VALUE = ['-C', '-c', '--git-dir', '--work-tree', '--namespace', '--config-env'];

export function evaluate(input, env = {}) {
  const tool = input.tool_name ?? '';
  const ti = input.tool_input ?? {};
  const repoRoot = env.repoRoot ?? '';
  const currentBranch = env.currentBranch ?? '';

  if (tool === 'Bash') return checkBash(String(ti.command ?? ''), currentBranch);
  if (tool === 'apply_patch') return checkPatch(String(ti.command ?? ti.patch ?? ''), repoRoot);
  if (tool === 'Edit' || tool === 'MultiEdit' || tool === 'Write') {
    const file = String(ti.file_path ?? '');
    const added =
      tool === 'Write'
        ? String(ti.content ?? '')
        : tool === 'Edit'
          ? String(ti.new_string ?? '')
          : (ti.edits ?? []).map((e) => String(e.new_string ?? '')).join('\n');
    const removed =
      tool === 'Edit'
        ? String(ti.old_string ?? '')
        : tool === 'MultiEdit'
          ? (ti.edits ?? []).map((e) => String(e.old_string ?? '')).join('\n')
          : '';
    const exists = file ? fileExists(file, repoRoot) : false;
    return checkFileChange({ file, added, removed, kind: exists ? 'update' : 'add' });
  }
  return null;
}

// ---------------------------------------------------------------- Bash
function checkBash(command, currentBranch) {
  // 여러 명령이 &&, ;, |, 줄바꿈으로 이어져도 각각 검사한다. 줄 끝의 \는 한 명령이 이어지는 것이다
  const parts = splitCommands(dropHeredocBodies(command.replace(/\\\n/g, ' ')));
  for (const part of parts) {
    const reason = checkSingleCommand(part, currentBranch);
    if (reason) return reason;
  }
  return null;
}

// heredoc 본문은 명령이 아니라 글이므로 뺀다 (PR 본문의 예시 명령, 짝이 안 맞는 따옴표).
// `bash <<EOF`처럼 셸이 받으면 실행되므로 남긴다
function dropHeredocBodies(command) {
  return command.replace(
    /^(.*<<-?[ \t]*(['"]?)(\w+)\2.*)\n(?:[\s\S]*?\n)??[ \t]*\3[ \t]*$/gm,
    (all, firstLine) => (/(^|[\s/])(ba|z)?sh(\s|$)/.test(firstLine) ? all : firstLine),
  );
}

// `git -C 경로 push`처럼 전역 옵션이 앞에 와도 하위 명령을 찾는다
function gitSubcommandIndex(tokens, gitIdx) {
  let i = gitIdx + 1;
  while (i < tokens.length && tokens[i].startsWith('-')) {
    i += GIT_OPTIONS_WITH_VALUE.includes(tokens[i]) ? 2 : 1;
  }
  return i;
}

function checkSingleCommand(cmd, currentBranch) {
  const tokens = tokenize(cmd);

  // bash -c "…" 안의 명령도 검사한다
  const shellIdx = tokens.findIndex((t) => /^(ba|z)?sh$/.test(path.posix.basename(t)));
  if (shellIdx !== -1) {
    const optionIdx = tokens.findIndex((t, i) => i > shellIdx && /^-[a-z]*c$/.test(t));
    const inner = optionIdx === -1 ? '' : (tokens[optionIdx + 1] ?? '');
    const reason = inner && checkBash(inner, currentBranch);
    if (reason) return reason;
  }

  const gitIdx = tokens.indexOf('git');
  if (gitIdx !== -1) {
    const subIdx = gitSubcommandIndex(tokens, gitIdx);
    const sub = tokens[subIdx];
    const args = tokens.slice(subIdx + 1);

    if (sub === 'push') {
      if (args.some((a) => a === '--force' || a === '-f' || /^-[a-zA-Z]*f[a-zA-Z]*$/.test(a))) {
        return 'force push는 `--force-with-lease`만 쓴다 (작업 브랜치에서만). AGENTS.md "하지 말 것"';
      }
      const refs = args.filter((a) => !a.startsWith('-'));
      // git push [remote] [refspec...]
      const refspecs = refs.slice(1);
      const targets = refspecs.map((r) => (r.includes(':') ? r.split(':').pop() : r)).map((r) => r.replace(/^\+/, '').replace(/^refs\/heads\//, ''));
      if (refspecs.length === 0 && PROTECTED_BRANCHES.includes(currentBranch)) {
        return `지금 브랜치가 \`${currentBranch}\`라서 push하면 보호 브랜치에 직접 들어간다. 작업 브랜치({type}/{이슈번호}-{설명})를 만들어 PR로 올린다`;
      }
      const hit = targets.find((t) => PROTECTED_BRANCHES.includes(t));
      if (hit) return `\`${hit}\`에 직접 push하지 않는다. 작업 브랜치에서 PR로 올린다 (CONTRIBUTING.md 2번)`;
      if (args.includes('--all') || args.includes('--mirror')) return '`--all`·`--mirror` push는 보호 브랜치까지 밀어 넣으므로 쓰지 않는다';
    }

    if (sub === 'commit' && PROTECTED_BRANCHES.includes(currentBranch)) {
      return `\`${currentBranch}\`에서 바로 커밋하지 않는다. 먼저 \`git switch -c {type}/{이슈번호}-{설명}\`으로 작업 브랜치를 만든다`;
    }

    if ((sub === 'rm' || sub === 'mv') && args.some(isTestPath)) {
      return '테스트 파일을 지우거나 옮기지 않는다. 테스트가 틀렸다면 사용자에게 먼저 알린다 (AGENTS.md "하지 말 것")';
    }
  }

  const cmdName = path.basename(tokens[0] ?? '');
  if ((cmdName === 'rm' || cmdName === 'del' || cmdName === 'unlink') && tokens.slice(1).some(isTestPath)) {
    return '테스트 파일을 지우지 않는다. 테스트가 틀렸다면 사용자에게 먼저 알린다 (AGENTS.md "하지 말 것")';
  }
  if (/(^|\s)(>|>>)\s*\S*\.env(\s|$)/.test(cmd)) {
    return '`.env`에 쓰지 않는다. 필요한 값은 `.env.example`에 키만 추가한다';
  }
  return null;
}

// ---------------------------------------------------------------- Codex apply_patch
function checkPatch(patch, repoRoot) {
  // *** Add File: path / *** Update File: path / *** Delete File: path
  const lines = patch.split('\n');
  let current = null;
  const files = [];
  for (const line of lines) {
    const m = line.match(/^\*\*\* (Add|Update|Delete) File: (.+)$/);
    if (m) {
      current = { kind: m[1].toLowerCase(), file: m[2].trim(), added: [], removed: [] };
      files.push(current);
      continue;
    }
    if (!current) continue;
    if (line.startsWith('+')) current.added.push(line.slice(1));
    else if (line.startsWith('-')) current.removed.push(line.slice(1));
  }
  for (const f of files) {
    if (f.kind === 'delete' && isTestPath(f.file)) {
      return `테스트 파일(${f.file})을 지우지 않는다. 테스트가 틀렸다면 사용자에게 먼저 알린다`;
    }
    const reason = checkFileChange({ file: f.file, added: f.added.join('\n'), removed: f.removed.join('\n'), kind: f.kind, repoRoot });
    if (reason) return reason;
  }
  return null;
}

// ---------------------------------------------------------------- 파일 변경 공통 규칙
function checkFileChange({ file, added, removed, kind }) {
  const norm = file.replace(/\\/g, '/');
  const base = path.posix.basename(norm);

  if (base === '.env' || (/^\.env\./.test(base) && base !== '.env.example')) {
    return '`.env`는 만들거나 고치지 않는다 (커밋 금지 파일). 필요한 키는 `.env.example`에 추가한다';
  }

  if (/\/db\/migration\/V\d+__.*\.sql$/.test(norm) && kind !== 'add') {
    return `이미 있는 Flyway 마이그레이션(${base})은 고치지 않는다. 새 파일 \`V{n}__설명.sql\`을 추가한다`;
  }

  // 하네스 자체 테스트는 검사 대상 문자열(@Disabled, it.skip)을 예시로 담고 있어 제외한다
  if (isTestPath(norm) && !/(^|\/)scripts\/harness\//.test(norm)) {
    if (/@Disabled\b/.test(added) && !/@Disabled\b/.test(removed)) {
      return '테스트를 `@Disabled`로 끄지 않는다. 실패 원인을 고치거나 사용자에게 먼저 알린다';
    }
    if (/\b(it|test|describe)\.skip\(|\bxit\(|\bxdescribe\(/.test(added)) {
      return '테스트를 skip하지 않는다. 실패 원인을 고치거나 사용자에게 먼저 알린다';
    }
  }
  return null;
}

function isTestPath(p) {
  const n = String(p).replace(/\\/g, '/');
  return /(^|\/)src\/test(\/|$)/.test(n) || /\.(test|spec)\.(ts|js|mjs)$/.test(n) || /(^|\/)__tests__\//.test(n);
}

function fileExists(file, repoRoot) {
  const full = path.isAbsolute(file) ? file : path.join(repoRoot || process.cwd(), file);
  return existsSync(full);
}

// ---------------------------------------------------------------- 실행
function git(args, cwd) {
  try {
    return execFileSync('git', args, { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch {
    return '';
  }
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  let raw = '';
  try {
    raw = readFileSync(0, 'utf8');
  } catch {
    process.exit(0);
  }
  let input;
  try {
    input = JSON.parse(raw);
  } catch {
    process.exit(0); // 형식을 모르면 막지 않는다 (hook 오류로 작업이 멈추지 않게)
  }
  const cwd = input.cwd || process.cwd();
  const env = {
    repoRoot: git(['rev-parse', '--show-toplevel'], cwd),
    currentBranch: git(['branch', '--show-current'], cwd),
  };
  const reason = evaluate(input, env);
  if (reason) {
    process.stderr.write(`[FairPlay 하네스] 막았어요: ${reason}\n`);
    process.exit(2);
  }
  process.exit(0);
}
