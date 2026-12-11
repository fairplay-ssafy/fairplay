#!/usr/bin/env node
// 스킬 원본(.agents/skills)을 Claude Code용 위치(.claude/skills)로 복사한다.
// Codex는 .agents/skills를 바로 읽고, Claude Code는 .claude/skills를 읽는다.
// 심볼릭 링크는 Windows에서 깨질 수 있어 복사본을 커밋한다.
//
//   node scripts/harness/sync.mjs          # 복사
//   node scripts/harness/sync.mjs --check  # 원본과 복사본이 다르면 실패 (CI)

import { cpSync, existsSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const SRC = path.join(root, '.agents', 'skills');
const DEST = path.join(root, '.claude', 'skills');
const check = process.argv.includes('--check');

function listFiles(dir, base = dir) {
  if (!existsSync(dir)) return [];
  return readdirSync(dir).flatMap((name) => {
    const full = path.join(dir, name);
    return statSync(full).isDirectory() ? listFiles(full, base) : [path.relative(base, full).split(path.sep).join('/')];
  });
}

if (check) {
  const a = listFiles(SRC).sort();
  const b = listFiles(DEST).sort();
  const diff = [
    ...a.filter((f) => !b.includes(f)).map((f) => `복사본에 없음: .claude/skills/${f}`),
    ...b.filter((f) => !a.includes(f)).map((f) => `원본에 없음: .claude/skills/${f}`),
    ...a
      .filter((f) => b.includes(f))
      .filter((f) => !readFileSync(path.join(SRC, f)).equals(readFileSync(path.join(DEST, f))))
      .map((f) => `내용이 다름: ${f}`),
  ];
  if (diff.length > 0) {
    console.error('스킬 원본과 Claude Code용 복사본이 다릅니다. `node scripts/harness/sync.mjs`를 실행하고 커밋하세요.');
    for (const d of diff) console.error(`  - ${d}`);
    process.exit(1);
  }
  console.log(`스킬 동기화 확인: ${a.length}개 파일 일치`);
  process.exit(0);
}

rmSync(DEST, { recursive: true, force: true });
cpSync(SRC, DEST, { recursive: true });
console.log(`.agents/skills → .claude/skills 복사 완료 (${listFiles(DEST).length}개 파일)`);
