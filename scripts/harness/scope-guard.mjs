#!/usr/bin/env node
// 에이전트 범위 강제 hook — Claude Code 에이전트 파일의 frontmatter hook(PreToolUse)에서 부른다.
// 그 에이전트가 도는 동안에만 적용되므로, 인자로 받은 범위가 곧 그 에이전트의 범위다.
//
//   node scope-guard.mjs --agent backend --write backend/      # backend/ 안에서만 수정
//   node scope-guard.mjs --agent pm                             # 읽기 전용
//
// 모든 에이전트: git으로 작업 트리·이력을 바꾸는 명령, GitHub를 바꾸는 gh 명령을 막는다.
// 범위가 있는 에이전트: 범위 밖 파일 수정(Edit·Write, 파일 명령, 리다이렉트, 포맷터·설치)을 막는다.
// 읽기 전용 에이전트: 레포 안 파일 수정을 모두 막는다.
// 레포 밖 경로(/tmp 등)는 레포에 영향이 없어 막지 않는다.
//
// 규칙을 바꾸면 scripts/harness/scope-guard.test.mjs도 고친다.

import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const GIT_MUTATING = new Set([
  'add', 'commit', 'push', 'pull', 'merge', 'rebase', 'reset', 'restore', 'checkout', 'switch',
  'cherry-pick', 'revert', 'apply', 'am', 'clean', 'rm', 'mv', 'worktree', 'init', 'clone', 'gc', 'prune',
  'update-ref', 'notes', 'submodule',
]);
const GH_READ = {
  issue: ['view', 'list', 'status'],
  pr: ['view', 'list', 'status', 'diff', 'checks'],
  run: ['view', 'list', 'watch'],
  workflow: ['view', 'list'],
  repo: ['view'],
  auth: ['status'],
  search: null, // 모든 하위 명령 허용
  label: ['list'],
  release: ['view', 'list'],
};
const FILE_CMDS_ALL_ARGS = new Set(['rm', 'rmdir', 'unlink', 'touch', 'mkdir', 'truncate', 'chmod', 'chown', 'tee', 'mv']);
const FILE_CMDS_LAST_ARG = new Set(['cp', 'ln', 'install', 'rsync']);
const PKG_MANAGERS = new Set(['npm', 'pnpm', 'yarn']);
const PKG_MUTATING_SUBS = new Set(['install', 'i', 'ci', 'add', 'uninstall', 'remove', 'rm', 'un', 'update', 'up', 'upgrade', 'dedupe', 'prune']);
const PKG_MUTATING_SCRIPTS = new Set(['format', 'lint', 'lint:oxlint', 'lint:eslint']); // --write / --fix 스크립트
const FIXERS = new Set(['prettier', 'eslint', 'oxlint']);

export function evaluateScope(input, opts) {
  const { agent = '에이전트', scope = [] } = opts;
  const repoRoot = toPosix(opts.repoRoot || input.cwd || process.cwd());
  const cwd = toPosix(input.cwd || repoRoot);
  const ctx = { agent, scope: scope.map(normScope), repoRoot };
  const tool = input.tool_name ?? '';
  const ti = input.tool_input ?? {};

  if (tool === 'Edit' || tool === 'MultiEdit' || tool === 'Write' || tool === 'NotebookEdit') {
    const file = String(ti.file_path ?? ti.notebook_path ?? '');
    return file ? checkWrite(file, cwd, ctx, '파일 수정') : null;
  }
  if (tool === 'apply_patch') {
    const patch = String(ti.command ?? ti.patch ?? '');
    for (const m of patch.matchAll(/^\*\*\* (?:Add|Update|Delete) File: (.+)$/gm)) {
      const reason = checkWrite(m[1].trim(), cwd, ctx, '파일 수정');
      if (reason) return reason;
    }
    const moves = [...patch.matchAll(/^\*\*\* Move to: (.+)$/gm)];
    for (const m of moves) {
      const reason = checkWrite(m[1].trim(), cwd, ctx, '파일 이동');
      if (reason) return reason;
    }
    return null;
  }
  if (tool === 'Bash') return checkBash(String(ti.command ?? ''), cwd, ctx);
  return null;
}

// ---------------------------------------------------------------- 경로 판정
function normScope(s) {
  const n = toPosix(s).replace(/^\.\//, '').replace(/\/+$/, '');
  return n === '' ? '' : `${n}/`;
}

function toPosix(p) {
  return String(p).replace(/\\/g, '/');
}

// 레포 기준 상대 경로. 레포 밖이면 null
function repoRelative(file, cwd, repoRoot) {
  const abs = path.posix.resolve(cwd, toPosix(file).replace(/^~(?=\/|$)/, '/__home__'));
  const rel = path.posix.relative(repoRoot, abs);
  if (rel === '') return '';
  if (rel.startsWith('..') || path.posix.isAbsolute(rel)) return null;
  return rel;
}

function inScope(rel, scope) {
  return scope.some((s) => s === '' || `${rel}/`.startsWith(s) || rel.startsWith(s));
}

function scopeText(ctx) {
  return ctx.scope.map((s) => `\`${s}\``).join(', ');
}

function checkWrite(file, cwd, ctx, what) {
  if (file === '/dev/null') return null;
  const rel = repoRelative(file, cwd, ctx.repoRoot);
  if (rel === null) return null;
  if (ctx.scope.length === 0) {
    return `${ctx.agent} 에이전트는 읽기 전용이다 (${what}: ${rel || '.'}). 고칠 일은 보고서 "다른 영역 요청"에 남긴다`;
  }
  if (!inScope(rel, ctx.scope)) {
    return `${ctx.agent} 에이전트는 ${scopeText(ctx)} 밖을 고치지 않는다 (${what}: ${rel || '.'}). 보고서 "다른 영역 요청"에 해당 영역으로 남긴다`;
  }
  return null;
}

// 명령이 영향을 주는 영역(backend/, frontend/)이 범위와 겹치는지
function checkArea(areaRel, ctx, what) {
  if (areaRel === null) return null;
  const area = normScope(areaRel);
  if (ctx.scope.length === 0) {
    return `${ctx.agent} 에이전트는 읽기 전용이다 (${what}). 파일을 바꾸는 명령 대신 수정안을 보고서에 남긴다`;
  }
  const ok = ctx.scope.some((s) => s.startsWith(area) || area.startsWith(s));
  if (!ok) {
    return `${ctx.agent} 에이전트는 ${scopeText(ctx)} 밖을 고치지 않는다 (${what}: ${area || '레포 루트'}). 보고서 "다른 영역 요청"에 남긴다`;
  }
  return null;
}

// ---------------------------------------------------------------- Bash
function checkBash(command, startCwd, ctx) {
  let cwd = startCwd;
  const parts = command.split(/&&|\|\||;|\||\n/).map((s) => s.trim()).filter(Boolean);
  for (const part of parts) {
    // 리다이렉트 대상: `> file`, `>> file`, `2> file` (`2>&1`, `>/dev/null`은 제외)
    for (const m of part.matchAll(/(?:^|\s)\d?(?:>>?|&>)\s*([^\s&|;<>]+)/g)) {
      const target = stripQuotes(m[1]);
      if (target.startsWith('&')) continue;
      const reason = checkWrite(target, cwd, ctx, '리다이렉트');
      if (reason) return reason;
    }

    let tokens = tokenize(part);
    while (tokens.length && /^[A-Za-z_][A-Za-z0-9_]*=/.test(tokens[0])) tokens = tokens.slice(1); // FOO=bar cmd
    if (tokens[0] === 'sudo' || tokens[0] === 'command' || tokens[0] === 'exec') tokens = tokens.slice(1);
    if (tokens.length === 0) continue;

    const cmd = path.posix.basename(tokens[0]);
    const args = tokens.slice(1);

    if (cmd === 'cd' || cmd === 'pushd') {
      if (args[0] && !args[0].startsWith('-')) cwd = path.posix.resolve(cwd, args[0]);
      continue;
    }

    const reason =
      checkGit(cmd, args, cwd, ctx) ??
      checkGh(cmd, args, ctx) ??
      checkFileCommand(cmd, args, cwd, ctx) ??
      checkFormatters(cmd, args, tokens[0], cwd, ctx);
    if (reason) return reason;
  }
  return null;
}

function checkGit(cmd, args, cwd, ctx) {
  if (cmd !== 'git') return null;
  let i = 0;
  while (i < args.length && args[i].startsWith('-')) i += args[i] === '-C' || args[i] === '-c' ? 2 : 1;
  const sub = args[i];
  const rest = args.slice(i + 1);
  const deny = `${ctx.agent} 에이전트는 git으로 작업 트리·이력을 바꾸지 않는다 (git ${sub}). 커밋·브랜치는 메인 대화가 한다`;
  if (GIT_MUTATING.has(sub)) return deny;
  if (sub === 'stash' && !['list', 'show'].includes(rest[0])) return deny;
  const positional = rest.filter((a) => !a.startsWith('-'));
  const has = (...flags) => rest.some((a) => flags.includes(a) || flags.some((f) => f.startsWith('--') && a.startsWith(`${f}=`)));
  if (sub === 'branch') {
    // 목록 보기(git branch, -a, --show-current, --contains …)만 허용. 만들기·지우기·이름 바꾸기는 막는다
    const listMode = has('--list', '-l', '--contains', '--merged', '--no-merged', '--points-at');
    const mutating = has('-d', '-D', '-m', '-M', '-c', '-C', '-u', '-f', '--delete', '--move', '--copy', '--force', '--set-upstream-to', '--unset-upstream', '--edit-description');
    if (mutating || (positional.length > 0 && !listMode)) return deny;
  }
  if (sub === 'tag') {
    const listMode = has('-l', '--list', '--contains', '--points-at');
    if (has('-d', '-a', '-s', '-f', '--delete', '--annotate', '--sign', '--force') || (positional.length > 0 && !listMode)) return deny;
  }
  if (sub === 'config') {
    const readMode = has('--get', '--get-all', '--get-regexp', '--list', '-l');
    if (has('--unset', '--unset-all', '--add', '--replace-all', '--edit', '-e') || (!readMode && positional.length >= 2)) return deny;
  }
  return null;
}

function checkGh(cmd, args, ctx) {
  if (cmd !== 'gh') return null;
  const [group, sub] = args;
  const deny = `${ctx.agent} 에이전트는 GitHub를 바꾸지 않는다 (gh ${[group, sub].filter(Boolean).join(' ')}). 코멘트·라벨·PR은 메인 대화가 사람에게 확인받고 한다`;
  if (group === 'api') {
    const method = valueOf(args, ['-X', '--method']);
    if (method && method.toUpperCase() !== 'GET') return deny;
    if (!method && args.some((a) => ['-f', '-F', '--field', '--raw-field', '--input'].includes(a) || /^-[fF]./.test(a))) return deny;
    return null;
  }
  if (!(group in GH_READ)) return deny;
  const allowed = GH_READ[group];
  if (allowed !== null && !allowed.includes(sub)) return deny;
  return null;
}

function checkFileCommand(cmd, args, cwd, ctx) {
  const paths = args.filter((a) => !a.startsWith('-')).map(stripQuotes);
  if (FILE_CMDS_ALL_ARGS.has(cmd)) {
    const targets = cmd === 'chmod' || cmd === 'chown' ? paths.slice(1) : paths;
    for (const p of targets) {
      const reason = checkWrite(p, cwd, ctx, cmd);
      if (reason) return reason;
    }
  }
  if (FILE_CMDS_LAST_ARG.has(cmd) && paths.length > 0) {
    const reason = checkWrite(paths[paths.length - 1], cwd, ctx, cmd);
    if (reason) return reason;
  }
  if ((cmd === 'sed' || cmd === 'perl') && args.some((a) => a === '-i' || a.startsWith('-i') || a === '--in-place' || a.startsWith('--in-place='))) {
    // 첫 번째 비옵션 인자는 스크립트(-e가 없을 때), 나머지는 파일
    const hasE = args.includes('-e') || args.includes('--expression');
    const files = hasE ? paths : paths.slice(1);
    for (const p of files) {
      const reason = checkWrite(p, cwd, ctx, `${cmd} -i`);
      if (reason) return reason;
    }
  }
  return null;
}

function checkFormatters(cmd, args, rawCmd, cwd, ctx) {
  // Gradle: spotlessApply는 그 Gradle 프로젝트 전체 소스를 고친다
  if (cmd === 'gradlew' || cmd === 'gradle' || cmd === 'gradlew.bat') {
    if (!args.some((a) => /spotlessApply$/.test(a))) return null;
    const projectDir = rawCmd.includes('/') ? path.posix.resolve(cwd, path.posix.dirname(rawCmd)) : cwd;
    const pIdx = args.findIndex((a) => a === '-p' || a === '--project-dir');
    const dir = pIdx >= 0 && args[pIdx + 1] ? path.posix.resolve(cwd, args[pIdx + 1]) : projectDir;
    return checkArea(repoRelative(dir, cwd, ctx.repoRoot), ctx, 'gradlew spotlessApply');
  }

  // npm·pnpm·yarn: 설치·제거, --write/--fix 스크립트
  if (PKG_MANAGERS.has(cmd)) {
    const prefix = valueOf(args, ['--prefix', '-C', '--dir', '--cwd']);
    const dir = prefix ? path.posix.resolve(cwd, prefix) : cwd;
    const positional = args.filter((a) => !a.startsWith('-') && a !== prefix);
    const sub = positional[0];
    const script = sub === 'run' || sub === 'run-script' ? positional[1] : cmd === 'yarn' || cmd === 'pnpm' ? sub : null;
    const execFix = (sub === 'exec' || sub === 'dlx') && args.some(isFixFlag);
    if (PKG_MUTATING_SUBS.has(sub) || PKG_MUTATING_SCRIPTS.has(script) || execFix) {
      return checkArea(repoRelative(dir, cwd, ctx.repoRoot), ctx, `${cmd} ${[sub, script].filter(Boolean).join(' ')}`);
    }
    return null;
  }

  // npx prettier --write, eslint --fix, oxlint --fix
  const tool = cmd === 'npx' ? path.posix.basename(args.find((a) => !a.startsWith('-')) ?? '') : cmd;
  if (FIXERS.has(tool) && args.some(isFixFlag)) {
    return checkArea(repoRelative(cwd, cwd, ctx.repoRoot), ctx, `${tool} ${args.find(isFixFlag)}`);
  }
  return null;
}

function isFixFlag(a) {
  return a === '--write' || a === '-w' || a === '--fix' || a.startsWith('--fix=');
}

function valueOf(args, names) {
  for (let i = 0; i < args.length; i++) {
    for (const n of names) {
      if (args[i] === n) return args[i + 1];
      if (args[i].startsWith(`${n}=`)) return args[i].slice(n.length + 1);
    }
  }
  return undefined;
}

function stripQuotes(s) {
  return s.replace(/^(['"])(.*)\1$/, '$2');
}

// 따옴표를 고려한 단순 토큰 분리
function tokenize(s) {
  const out = [];
  let cur = '';
  let quote = null;
  let has = false;
  for (const ch of s) {
    if (quote) {
      if (ch === quote) quote = null;
      else cur += ch;
    } else if (ch === '"' || ch === "'") {
      quote = ch;
      has = true;
    } else if (/\s/.test(ch)) {
      if (cur || has) out.push(cur);
      cur = '';
      has = false;
    } else {
      cur += ch;
    }
  }
  if (cur || has) out.push(cur);
  return out;
}

// ---------------------------------------------------------------- 실행
export function parseArgs(argv) {
  const opts = { agent: undefined, scope: [] };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '--agent') opts.agent = argv[++i];
    else if (argv[i] === '--write') opts.scope.push(argv[++i]);
  }
  return opts;
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const opts = parseArgs(process.argv.slice(2));
  let input;
  try {
    input = JSON.parse(readFileSync(0, 'utf8'));
  } catch {
    process.exit(0); // 형식을 모르면 막지 않는다
  }
  const cwd = input.cwd || process.cwd();
  let repoRoot = '';
  try {
    repoRoot = execFileSync('git', ['rev-parse', '--show-toplevel'], { cwd, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
  } catch {
    repoRoot = process.env.CLAUDE_PROJECT_DIR || cwd;
  }
  const reason = evaluateScope(input, { ...opts, repoRoot });
  if (reason) {
    process.stderr.write(`[FairPlay 하네스] 막았어요: ${reason}\n`);
    process.exit(2);
  }
  process.exit(0);
}
