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
  const parts = splitCommands(command);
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
  let inPlaceFiles = [];
  if (cmd === 'sed' && args.some((a) => a === '-i' || a.startsWith('-i') || a === '--in-place' || a.startsWith('--in-place='))) {
    inPlaceFiles = sedTargets(args);
  } else if (cmd === 'perl') {
    const perl = perlTargets(args);
    if (perl.inPlace) inPlaceFiles = perl.files;
  }
  for (const p of inPlaceFiles) {
    const reason = checkWrite(p, cwd, ctx, `${cmd} -i`);
    if (reason) return reason;
  }
  return null;
}

// perl -i가 고치는 파일 목록 (#97). perl은 옵션 묶음을 앞에서부터 한 글자씩 읽는다 (perl 5.34로 확인).
// - i: 묶음의 나머지가 백업 확장자다 (-pi.bak, -pie는 확장자 "e"). in-place를 켠다
// - e, E: 나머지가 있으면 코드, 없으면 다음 인자가 코드다
// - I: 나머지가 있으면 디렉터리, 없으면 다음 인자가 디렉터리다
// - M m x F C D d V: 나머지를 값으로 가져간다 (다음 인자는 가져가지 않는다)
// - l, 0: 뒤따르는 숫자만 가져가고 묶음을 계속 읽는다 (-lpi, -0777pi)
// - 그 밖의 글자는 값 없는 플래그다 (-wpi)
// `--`나 첫 비옵션 인자에서 옵션이 끝난다. 그 뒤는 -로 시작해도 전부 피연산자다 (perl은 `f -g`의 -g도 고친다).
// 코드(-e)가 없으면 첫 피연산자는 스크립트 파일이고, 나머지가 대상 파일이다.
// 판정이 애매하면 파일 쪽으로 본다 (막는 쪽)
function perlTargets(args) {
  let inPlace = false;
  let hasCode = false;
  let i = 0;
  for (; i < args.length; i++) {
    const a = stripQuotes(args[i]);
    if (a === '--') {
      i++;
      break;
    }
    if (a === '-' || !a.startsWith('-')) break;
    const s = a.slice(1);
    let j = 0;
    while (j < s.length) {
      const c = s[j++];
      if (c === 'i') {
        inPlace = true;
        break;
      }
      if (c === 'e' || c === 'E') {
        hasCode = true;
        if (j === s.length) i++;
        break;
      }
      if (c === 'I') {
        if (j === s.length) i++;
        break;
      }
      if ('MmxFCDdV'.includes(c)) break;
      if (c === 'l' || c === '0') {
        const digits = c === '0' && s[j] === 'x' ? /[0-9a-fA-F]/ : /[0-7]/;
        if (c === '0' && s[j] === 'x') j++;
        while (j < s.length && digits.test(s[j])) j++;
      }
    }
  }
  const operands = args.slice(i).map(stripQuotes);
  return { inPlace, files: hasCode ? operands : operands.slice(1) };
}

// sed -i가 고치는 파일 목록. 인자를 순서대로 읽어 스크립트와 옵션 값을 빼고 남은 것을 파일로 본다.
// - BSD(macOS) `-i ''`: -i 바로 뒤의 빈 인자는 백업 확장자다
// - GNU `-i`, `-i<확장자>`, `--in-place[=확장자]`: 값을 따로 받지 않는다
// - `-e X`, `-f X`, `--expression[=]X`, `--file[=]X`: 스크립트가 옵션으로 주어진다
// - 그 밖에는 첫 번째 비옵션 인자가 스크립트다
// 판정이 애매하면 파일 쪽으로 본다 (막는 쪽). 예: BSD `-i bak`은 GNU 형식으로 읽혀 스크립트가 파일로 검사된다
function sedTargets(args) {
  const operands = [];
  let scriptOption = false;
  let endOfOptions = false;
  for (let i = 0; i < args.length; i++) {
    const a = stripQuotes(args[i]);
    if (endOfOptions || a === '-' || !a.startsWith('-')) {
      operands.push(a);
    } else if (a === '--') {
      endOfOptions = true;
    } else if (a === '-i') {
      if (args[i + 1] === '') i++; // BSD 빈 확장자
    } else if (a.startsWith('-i') || a.startsWith('--in-place')) {
      // 확장자가 붙어 있다
    } else if (a === '-e' || a === '-f' || a === '--expression' || a === '--file') {
      scriptOption = true;
      i++;
    } else if (a.startsWith('--expression=') || a.startsWith('--file=')) {
      scriptOption = true;
    } else if (!a.startsWith('--')) {
      // 묶인 짧은 옵션 (-nE, -ne 's/…/' 등): e·f 뒤의 글자나 다음 인자가 스크립트다
      const k = a.slice(1).search(/[ef]/);
      if (k >= 0) {
        scriptOption = true;
        if (k === a.length - 2) i++;
      }
    }
  }
  return scriptOption ? operands : operands.slice(1);
}

// 따옴표 밖의 &&, ||, ;, |, 줄바꿈에서만 명령을 나눈다 (sed 's|a|b|' 같은 스크립트를 자르지 않게).
// 따옴표가 닫히지 않으면 판정이 애매하므로, 예전처럼 모든 구분자에서 나눈다 (막는 쪽)
export function splitCommands(command) {
  const parts = [];
  let cur = '';
  let quote = null;
  for (let i = 0; i < command.length; i++) {
    const ch = command[i];
    if (quote) {
      if (ch === quote) quote = null;
      cur += ch;
    } else if (ch === '"' || ch === "'") {
      quote = ch;
      cur += ch;
    } else if (ch === '\n' || ch === ';' || ch === '|' || (ch === '&' && command[i + 1] === '&')) {
      parts.push(cur);
      cur = '';
      if ((ch === '|' || ch === '&') && command[i + 1] === ch) i++;
    } else {
      cur += ch;
    }
  }
  if (quote) return command.split(/&&|\|\||;|\||\n/).map((s) => s.trim()).filter(Boolean);
  parts.push(cur);
  return parts.map((s) => s.trim()).filter(Boolean);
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
export function tokenize(s) {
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
