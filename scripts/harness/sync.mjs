#!/usr/bin/env node
// 하네스 원본(.agents/)에서 도구별 파일을 만든다. 원본만 고치고 이 스크립트를 실행해 함께 커밋한다.
//
//   스킬:     .agents/skills/<이름>/        → .claude/skills/<이름>/   (그대로 복사. Codex는 원본을 바로 읽는다)
//   에이전트: .agents/agents/<이름>.md      → .claude/agents/<이름>.md  (Claude Code, 범위 강제 hook 포함)
//                                           → .codex/agents/<이름>.toml (Codex, 이름은 하이픈 대신 밑줄)
//             .agents/agents/_common.md    → 모든 에이전트 지시 끝에 붙는 공통 지시
//
// 심볼릭 링크는 Windows에서 깨질 수 있어 생성 파일을 커밋한다.
//
//   node scripts/harness/sync.mjs          # 생성
//   node scripts/harness/sync.mjs --check  # 원본과 생성 파일이 다르면 실패 (CI)

import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const check = process.argv.includes('--check');

const SKILLS_SRC = '.agents/skills';
const SKILLS_DEST = '.claude/skills';
const AGENTS_SRC = '.agents/agents';
const CLAUDE_AGENTS = '.claude/agents';
const CODEX_AGENTS = '.codex/agents';

const READ_ONLY_TOOLS = 'Edit, MultiEdit, Write, NotebookEdit, Agent';
const WRITER_TOOLS = 'Agent';

// ---------------------------------------------------------------- 에이전트 원본 읽기
export function parseAgent(text, file) {
  const m = text.match(/^---\n([\s\S]*?)\n---\n([\s\S]*)$/);
  if (!m) throw new Error(`${file}: frontmatter(--- … ---)가 없습니다`);
  const meta = {};
  for (const line of m[1].split('\n')) {
    if (!line.trim()) continue;
    const kv = line.match(/^([a-z_]+):\s*(.*)$/);
    if (!kv) throw new Error(`${file}: frontmatter 줄을 읽을 수 없습니다: ${line}`);
    const [, key, raw] = kv;
    meta[key] = raw.startsWith('[')
      ? raw
          .replace(/^\[|\]$/g, '')
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean)
      : raw.trim();
  }
  for (const key of ['name', 'description']) {
    if (!meta[key]) throw new Error(`${file}: \`${key}\`가 필요합니다`);
  }
  if (!/^[a-z][a-z0-9-]*$/.test(meta.name)) throw new Error(`${file}: name은 소문자·숫자·하이픈만 씁니다`);
  if (path.basename(file, '.md') !== meta.name) throw new Error(`${file}: 파일 이름과 name이 같아야 합니다`);
  if (!Array.isArray(meta.scope ?? [])) throw new Error(`${file}: scope는 [backend/] 형식의 목록입니다`);
  return { name: meta.name, description: meta.description, scope: meta.scope ?? [], color: meta.color, body: m[2].trim() };
}

function scopeText(scope) {
  if (scope.length === 0) {
    return [
      '**읽기 전용이다.** 레포 안의 파일을 만들거나 고치지 않는다.',
      '검사에 필요한 명령(빌드·테스트·린트 검사, `git diff`, `gh … view`)은 실행해도 되지만, 파일을 바꾸는 명령(`spotlessApply`, `npm run format`, `npm install`)은 실행하지 않고 수정안으로 보고한다.',
    ].join('\n');
  }
  const list = scope.map((s) => `\`${s}\``).join(', ');
  return [
    `${list} 아래 파일만 만들고 고친다. 그 밖의 파일은 읽기만 한다.`,
    '범위 밖 수정이 필요하면 직접 하지 말고 보고서의 "다른 영역 요청"에 남긴다.',
  ].join('\n');
}

function instructions(agent, common) {
  return `${agent.body}\n\n${common.replace('{{SCOPE}}', scopeText(agent.scope)).trim()}\n`;
}

const yamlString = (s) => JSON.stringify(s); // JSON 문자열은 YAML 큰따옴표 문자열로도 유효하다

export function renderClaude(agent, common) {
  const guardArgs = ['--agent', agent.name, ...agent.scope.flatMap((s) => ['--write', s])].join(' ');
  const lines = [
    '---',
    `name: ${agent.name}`,
    `description: ${yamlString(agent.description)}`,
    'model: inherit',
    ...(agent.color ? [`color: ${agent.color}`] : []),
    `disallowedTools: ${agent.scope.length === 0 ? READ_ONLY_TOOLS : WRITER_TOOLS}`,
    'hooks:',
    '  PreToolUse:',
    '    - matcher: "Bash|Edit|MultiEdit|Write|NotebookEdit"',
    '      hooks:',
    '        - type: command',
    `          command: ${yamlString(`node "$CLAUDE_PROJECT_DIR/scripts/harness/scope-guard.mjs" ${guardArgs}`)}`,
    '          timeout: 15',
    '---',
    `<!-- 생성 파일입니다. ${AGENTS_SRC}/${agent.name}.md를 고치고 \`node scripts/harness/sync.mjs\`를 실행하세요. -->`,
    '',
  ];
  return `${lines.join('\n')}\n${instructions(agent, common)}`;
}

export function codexName(name) {
  return name.replace(/-/g, '_');
}

export function renderCodex(agent, common) {
  const body = instructions(agent, common);
  if (body.includes("'''")) throw new Error(`${agent.name}: 지시문에 ''' 를 쓸 수 없습니다 (TOML 여러 줄 문자열)`);
  const codexNote = [
    '',
    '## Codex에서 실행할 때',
    '',
    `- Codex에서는 이 에이전트의 이름이 \`${codexName(agent.name)}\`다. 다른 에이전트 이름도 하이픈을 밑줄로 바꿔 읽는다 (예: \`concurrency-tester\` → \`concurrency_tester\`).`,
    '- Codex는 에이전트별 수정 범위를 실행 전에 막지 못한다. 위 "수정 범위"를 스스로 지킨다.',
    '',
  ].join('\n');
  return [
    `# 생성 파일입니다. ${AGENTS_SRC}/${agent.name}.md를 고치고 \`node scripts/harness/sync.mjs\`를 실행하세요.`,
    `name = ${JSON.stringify(codexName(agent.name))}`,
    `description = ${JSON.stringify(agent.description)}`,
    `developer_instructions = '''`,
    `${body}${codexNote}'''`,
    '',
  ].join('\n');
}

// ---------------------------------------------------------------- 기대 결과 만들기
function listFiles(dir, base = dir) {
  if (!existsSync(dir)) return [];
  return readdirSync(dir).flatMap((name) => {
    const full = path.join(dir, name);
    return statSync(full).isDirectory() ? listFiles(full, base) : [path.relative(base, full).split(path.sep).join('/')];
  });
}

function expectedOutputs() {
  const out = new Map(); // 레포 기준 경로 → 내용(Buffer|string)

  for (const f of listFiles(path.join(root, SKILLS_SRC))) {
    out.set(`${SKILLS_DEST}/${f}`, readFileSync(path.join(root, SKILLS_SRC, f)));
  }

  const agentDir = path.join(root, AGENTS_SRC);
  const common = readFileSync(path.join(agentDir, '_common.md'), 'utf8');
  if (!common.includes('{{SCOPE}}')) throw new Error(`${AGENTS_SRC}/_common.md에 {{SCOPE}} 자리가 없습니다`);
  const files = readdirSync(agentDir).filter((f) => f.endsWith('.md') && !f.startsWith('_')).sort();
  for (const f of files) {
    const agent = parseAgent(readFileSync(path.join(agentDir, f), 'utf8').replace(/\r\n/g, '\n'), `${AGENTS_SRC}/${f}`);
    out.set(`${CLAUDE_AGENTS}/${agent.name}.md`, renderClaude(agent, common));
    out.set(`${CODEX_AGENTS}/${agent.name}.toml`, renderCodex(agent, common));
  }
  return out;
}

const DEST_DIRS = [SKILLS_DEST, CLAUDE_AGENTS, CODEX_AGENTS];

function actualOutputs() {
  const out = new Map();
  for (const d of DEST_DIRS) {
    for (const f of listFiles(path.join(root, d))) out.set(`${d}/${f}`, readFileSync(path.join(root, d, f)));
  }
  return out;
}

// ---------------------------------------------------------------- 실행
const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const expected = expectedOutputs();

  if (check) {
    const actual = actualOutputs();
    const diff = [];
    for (const [f, content] of expected) {
      if (!actual.has(f)) diff.push(`생성 파일이 없음: ${f}`);
      else if (!Buffer.from(content).equals(actual.get(f))) diff.push(`원본과 다름: ${f}`);
    }
    for (const f of actual.keys()) if (!expected.has(f)) diff.push(`원본이 없는 생성 파일: ${f}`);
    if (diff.length > 0) {
      console.error('하네스 원본(.agents/)과 생성 파일이 다릅니다. `node scripts/harness/sync.mjs`를 실행하고 커밋하세요.');
      for (const d of diff) console.error(`  - ${d}`);
      process.exit(1);
    }
    console.log(`하네스 동기화 확인: ${expected.size}개 파일 일치`);
    process.exit(0);
  }

  for (const d of DEST_DIRS) rmSync(path.join(root, d), { recursive: true, force: true });
  for (const [f, content] of expected) {
    const full = path.join(root, f);
    mkdirSync(path.dirname(full), { recursive: true });
    writeFileSync(full, content);
  }
  console.log(`.agents/ → 스킬·에이전트 생성 완료 (${expected.size}개 파일)`);
}
