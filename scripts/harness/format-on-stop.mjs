#!/usr/bin/env node
// Stop hook — 작업(턴)이 끝날 때 바뀐 파일만 포맷한다. Claude Code와 Codex 공용.
//   - backend/**/*.java 가 바뀌었으면: ./gradlew spotlessApply
//   - frontend/src/** 가 바뀌었으면:   바뀐 파일만 prettier --write
// 실패해도 작업을 막지 않는다. Codex는 Stop hook이 exit 0일 때 stdout JSON을 요구하므로 항상 {}를 출력한다.

import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import path from 'node:path';

function done(message) {
  if (message) process.stderr.write(`[FairPlay 하네스] ${message}\n`);
  process.stdout.write('{}\n');
  process.exit(0);
}

let root = '';
try {
  root = execFileSync('git', ['rev-parse', '--show-toplevel'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim();
} catch {
  done();
}

let changed = [];
try {
  const out = execFileSync('git', ['status', '--porcelain', '--untracked-files=all'], { cwd: root, encoding: 'utf8' });
  changed = out
    .split('\n')
    .filter(Boolean)
    .filter((l) => !l.startsWith('D ') && !l.startsWith(' D'))
    .map((l) => l.slice(3).split(' -> ').pop().replace(/^"|"$/g, ''));
} catch {
  done();
}

const isWin = process.platform === 'win32';
const messages = [];

const javaChanged = changed.some((f) => f.startsWith('backend/') && f.endsWith('.java'));
if (javaChanged) {
  const gradlew = path.join(root, 'backend', isWin ? 'gradlew.bat' : 'gradlew');
  const r = spawnSync(gradlew, ['-q', 'spotlessApply'], { cwd: path.join(root, 'backend'), stdio: 'ignore', shell: isWin, timeout: 120_000 });
  messages.push(r.status === 0 ? 'backend 포맷(spotlessApply) 적용' : 'backend 포맷 실패 — ./gradlew spotlessApply를 직접 실행해 확인');
}

const feFiles = changed
  .filter((f) => f.startsWith('frontend/src/') && /\.(ts|vue|css|js|json)$/.test(f))
  .map((f) => f.slice('frontend/'.length));
if (feFiles.length > 0) {
  const prettier = path.join(root, 'frontend', 'node_modules', '.bin', isWin ? 'prettier.cmd' : 'prettier');
  if (existsSync(prettier)) {
    const r = spawnSync(prettier, ['--write', ...feFiles], { cwd: path.join(root, 'frontend'), stdio: 'ignore', shell: isWin, timeout: 60_000 });
    messages.push(r.status === 0 ? `frontend 포맷(prettier) ${feFiles.length}개 적용` : 'frontend 포맷 실패 — npm run format으로 확인');
  } else {
    messages.push('frontend/node_modules가 없어 포맷을 건너뜀 — frontend에서 npm ci 실행');
  }
}

done(messages.join(', '));
