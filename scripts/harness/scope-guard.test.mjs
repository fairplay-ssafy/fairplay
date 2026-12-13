// node --test scripts/harness/scope-guard.test.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { evaluateScope, parseArgs } from './scope-guard.mjs';

const ROOT = '/repo';
const backend = { agent: 'backend', scope: ['backend/'], repoRoot: ROOT };
const frontend = { agent: 'frontend', scope: ['frontend/'], repoRoot: ROOT };
const tester = { agent: 'concurrency-tester', scope: ['backend/src/test/'], repoRoot: ROOT };
const reviewer = { agent: 'consistency-reviewer', scope: [], repoRoot: ROOT };

const bash = (command, cwd = ROOT) => ({ tool_name: 'Bash', tool_input: { command }, cwd });
const edit = (file_path, tool_name = 'Edit') => ({ tool_name, tool_input: { file_path }, cwd: ROOT });
const blocked = (input, opts) => assert.ok(evaluateScope(input, opts), `막혀야 함: ${JSON.stringify(input.tool_input)}`);
const allowed = (input, opts) => assert.equal(evaluateScope(input, opts), null, `허용돼야 함: ${JSON.stringify(input.tool_input)}`);

test('인자 파싱', () => {
  assert.deepEqual(parseArgs(['--agent', 'backend', '--write', 'backend/']), { agent: 'backend', scope: ['backend/'] });
  assert.deepEqual(parseArgs(['--agent', 'pm']), { agent: 'pm', scope: [] });
});

test('Edit·Write: 범위 안은 허용, 밖은 막음', () => {
  allowed(edit('/repo/backend/src/main/java/A.java'), backend);
  allowed(edit('backend/build.gradle', 'Write'), backend);
  blocked(edit('/repo/frontend/src/api/types.ts'), backend);
  blocked(edit('/repo/docs/api-spec.md', 'Write'), backend);
  blocked(edit('/repo/backend-old/x.txt'), backend); // 접두사만 같은 다른 폴더
  allowed(edit('/repo/frontend/src/views/HomeView.vue', 'MultiEdit'), frontend);
  blocked(edit('/repo/backend/src/main/java/A.java'), frontend);
});

test('concurrency-tester: 테스트 폴더만', () => {
  allowed(edit('/repo/backend/src/test/java/com/fairplay/X.java', 'Write'), tester);
  blocked(edit('/repo/backend/src/main/java/com/fairplay/X.java'), tester);
});

test('읽기 전용 에이전트는 레포 안 수정을 모두 막음, 레포 밖은 허용', () => {
  blocked(edit('/repo/backend/src/main/java/A.java'), reviewer);
  blocked(edit('README.md', 'Write'), reviewer);
  allowed(edit('/tmp/notes.md', 'Write'), reviewer);
});

test('Codex apply_patch 형식도 검사', () => {
  const patch = '*** Begin Patch\n*** Update File: frontend/src/api/types.ts\n@@\n-a\n+b\n*** End Patch';
  blocked({ tool_name: 'apply_patch', tool_input: { command: patch }, cwd: ROOT }, backend);
  allowed({ tool_name: 'apply_patch', tool_input: { command: patch }, cwd: ROOT }, frontend);
  const move = '*** Begin Patch\n*** Update File: frontend/a.ts\n*** Move to: backend/a.ts\n*** End Patch';
  blocked({ tool_name: 'apply_patch', tool_input: { command: move }, cwd: ROOT }, frontend);
});

test('git: 읽기는 허용, 작업 트리·이력 변경은 모든 에이전트에서 막음', () => {
  for (const c of ['git status --short', 'git diff origin/develop...HEAD', 'git log --oneline -5', 'git show HEAD:docs/erd.md', 'git branch --show-current', 'git branch -a', 'git fetch origin', 'git config --get user.name', 'git -C backend diff', 'git stash list', 'git tag -l']) {
    allowed(bash(c), reviewer);
  }
  for (const c of ['git add .', 'git commit -m x', 'git push', 'git checkout -- a', 'git switch -c x', 'git reset --hard', 'git restore a', 'git stash', 'git branch new-branch', 'git branch -D x', 'git rebase develop', 'git clean -fd', 'git -C backend commit -m x', 'git tag v1', 'git config user.name x']) {
    blocked(bash(c), backend);
    blocked(bash(c), reviewer);
  }
});

test('gh: 조회는 허용, GitHub 변경은 막음', () => {
  for (const c of ['gh issue view 44 --json body', 'gh pr checks 12', 'gh run view 1 --log-failed', 'gh api repos/o/r/issues/1', 'gh api -X GET repos/o/r/pulls', 'gh pr diff 12']) {
    allowed(bash(c), reviewer);
  }
  for (const c of ['gh issue comment 44 -b x', 'gh issue edit 44 --add-label x', 'gh pr create -t x', 'gh pr merge 12', 'gh api -X PATCH repos/o/r/issues/1', 'gh api repos/o/r/issues -f title=x', 'gh label create x', 'gh run rerun 1']) {
    blocked(bash(c), reviewer);
  }
});

test('파일 명령·리다이렉트: 범위로 판정', () => {
  allowed(bash('rm backend/src/main/java/Old.java'), backend);
  blocked(bash('rm frontend/src/a.ts'), backend);
  blocked(bash('cd frontend && rm src/a.ts'), backend);
  blocked(bash('cp backend/a.txt frontend/a.txt'), backend);
  allowed(bash('cp frontend/a.txt backend/a.txt'), backend);
  blocked(bash('echo x > frontend/src/a.ts'), backend);
  blocked(bash('cat a >> docs/erd.md'), backend);
  allowed(bash('./gradlew test > /tmp/out.log 2>&1', '/repo/backend'), backend);
  allowed(bash('git diff 2>/dev/null | head'), reviewer);
  blocked(bash("sed -i 's/a/b/' frontend/src/a.ts"), backend);
  allowed(bash("sed -i 's/a/b/' backend/src/a.java"), backend);
  allowed(bash("sed 's/a/b/' frontend/src/a.ts"), backend); // -i 없으면 읽기
  blocked(bash('touch README.md'), reviewer);
  blocked(bash('mkdir backend/src/main/java/x'), reviewer);
  allowed(bash('mkdir -p /tmp/x && echo hi > /tmp/x/a'), reviewer);
});

test('sed -i: BSD·GNU 형식은 스크립트가 아니라 실제 파일로 판정 (#94)', () => {
  const inTest = 'src/test/java/com/fairplay/X.java';
  // BSD(macOS) `-i ''`와 GNU `-i`: 범위 안 파일은 허용
  allowed(bash(`cd backend && sed -i '' 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i "" 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i '' -e 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i -e 's/a/b/' -e 's/c/d/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i.bak 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -E -i '' 's/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed --in-place=.bak --expression='s/a/b/' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i -- 's/a/b/' ${inTest}`), tester);
  // 같은 형식이라도 범위 밖 파일은 계속 막음
  blocked(bash("cd backend && sed -i '' 's/a/b/' src/main/java/com/fairplay/X.java"), tester);
  blocked(bash("cd backend && sed -i 's/a/b/' src/main/java/com/fairplay/X.java"), tester);
  blocked(bash("cd backend && sed -i '' 's/a/b/' ../frontend/x.ts"), tester);
  blocked(bash("cd backend && sed -i -e 's/a/b/' ../frontend/x.ts"), tester);
  blocked(bash(`cd backend && sed -i '' 's/a/b/' ${inTest} src/main/A.java`), tester); // 파일 여러 개 중 하나라도 밖이면 막음
  // 읽기 전용 에이전트: 레포 밖은 허용, 레포 안은 막음
  allowed(bash("sed -i '' 's/a/b/' /tmp/x"), reviewer);
  blocked(bash("sed -i '' 's/a/b/' README.md"), reviewer);
  // BSD `-i <확장자>`는 GNU 형식과 구분할 수 없어 막는 쪽으로 둔다
  blocked(bash(`cd backend && sed -i bak 's/a/b/' ${inTest}`), tester);
});

test('명령 분리: 따옴표 안의 | ; && 는 구분자가 아니다 (#94)', () => {
  const inTest = 'src/test/java/com/fairplay/X.java';
  allowed(bash(`cd backend && sed -i '' 's|a|b|' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i 's;a;b;' ${inTest}`), tester);
  allowed(bash(`cd backend && sed -i "s/a && b/c/" ${inTest}`), tester);
  blocked(bash("cd backend && sed -i '' 's|a|b|' src/main/java/com/fairplay/X.java"), tester);
  // 따옴표 밖의 구분자는 그대로 나눈다
  blocked(bash("echo 'a|b' && rm frontend/src/a.ts"), backend);
  blocked(bash("echo 'x;y'; echo z > docs/erd.md"), backend);
  blocked(bash("cat a | tee x > frontend/a.ts"), backend);
  // 따옴표가 닫히지 않으면 예전처럼 모든 구분자에서 나눠 뒤 명령도 검사한다
  blocked(bash("echo it's && rm frontend/src/a.ts"), backend);
});

test('perl -i: 묶인 형식도 in-place 대상 파일로 판정 (#97)', () => {
  const inTest = 'src/test/java/com/fairplay/X.java';
  const outMain = 'src/main/java/com/fairplay/X.java';
  const forms = [
    "-pi -e 's/a/b/'",
    "-i -pe 's/a/b/'",
    "-i.bak -pe 's/a/b/'",
    "-pi.bak -e 's/a/b/'",
    "-lpi -e 's/a/b/'",
    "-l0pi -e 's/a/b/'",
    "-0777pi -e 's/a/b/'",
    "-wpi -e 's/a/b/'",
    "-pes/a/b/ -i",
    "-pi -es/a/b/",
    "-pi -E 's/a/b/'",
    "-I lib -pi -e 's/a/b/'",
    "-Mstrict -pi -e 's/a/b/'",
    "-pi -e 's|a|b|'",
  ];
  for (const f of forms) {
    allowed(bash(`cd backend && perl ${f} ${inTest}`), tester);
    blocked(bash(`cd backend && perl ${f} ${outMain}`), tester);
    blocked(bash(`cd backend && perl ${f} ../frontend/x.ts`), tester);
  }
  // -pie: i 뒤의 나머지(e)는 백업 확장자다. 첫 인자는 스크립트 파일, 그 뒤가 대상 파일
  allowed(bash(`cd backend && perl -pie script.pl ${inTest}`), tester);
  blocked(bash(`cd backend && perl -pie script.pl ${outMain}`), tester);
  // 코드가 여러 개여도 파일로 보지 않는다. 코드 문자열이 경로 모양이어도 마찬가지
  allowed(bash(`cd backend && perl -i -pe 's/a/b/' -e 's/c/d/' ${inTest}`), tester);
  allowed(bash(`cd backend && perl -pi -e '../frontend/x' ${inTest}`), tester);
  // 첫 파일 뒤의 인자는 -로 시작해도 대상 파일이다
  allowed(bash("cd backend/src/test && perl -pi -e 's/a/b/' java/X.java -g"), tester); // backend/src/test/-g
  blocked(bash(`cd backend && perl -pi -e 's/a/b/' ${inTest} -g`), tester); // backend/-g는 범위 밖
  blocked(bash(`cd backend && perl -pi -e 's/a/b/' ${inTest} ../frontend/x.ts`), tester);
  blocked(bash("perl -pi -e 's/a/b/' /tmp/x -../README.md"), reviewer);
  // in-place가 아니면 읽기다
  allowed(bash("perl -ne 'print' README.md"), reviewer);
  allowed(bash("perl -Mstrict -ne 'print' README.md"), reviewer);
  allowed(bash("perl -Ipi -pe 's/a/b/' README.md"), reviewer); // I의 값
  allowed(bash("perl -I pi -pe 's/a/b/' README.md"), reviewer);
  allowed(bash("perl -pe 's/a/b/' README.md -i"), reviewer); // 첫 파일 뒤의 -i는 옵션이 아니다
  allowed(bash("perl -e 'print 1' -- -i"), reviewer);
  // 읽기 전용 에이전트: 레포 밖은 허용, 레포 안은 막음
  allowed(bash("perl -pi -e 's/a/b/' /tmp/x"), reviewer);
  blocked(bash("perl -pi -e 's/a/b/' README.md"), reviewer);
});

test('포맷터·설치: 영향 영역으로 판정', () => {
  allowed(bash('cd backend && ./gradlew spotlessApply build'), backend);
  allowed(bash('./gradlew spotlessApply test --tests X', '/repo/backend'), tester);
  blocked(bash('cd backend && ./gradlew spotlessApply'), frontend);
  blocked(bash('cd backend && ./gradlew spotlessApply'), reviewer);
  allowed(bash('cd backend && ./gradlew build'), reviewer); // 검사만
  allowed(bash('cd frontend && npm run format && npm run lint:check && npm run build'), frontend);
  blocked(bash('cd frontend && npm run format'), backend);
  blocked(bash('npm --prefix frontend install axios'), backend);
  blocked(bash('npm install dayjs', '/repo/frontend'), reviewer);
  allowed(bash('npm run lint:check && npm run format:check && npm run build', '/repo/frontend'), reviewer);
  blocked(bash('npx prettier --write src/', '/repo/frontend'), backend);
  allowed(bash('npx prettier --check src/', '/repo/frontend'), reviewer);
  blocked(bash('npx eslint . --fix', '/repo/frontend'), reviewer);
});

test('관련 없는 도구는 통과', () => {
  allowed({ tool_name: 'Read', tool_input: { file_path: '/repo/frontend/a.ts' }, cwd: ROOT }, backend);
  allowed({ tool_name: 'Grep', tool_input: { pattern: 'x' }, cwd: ROOT }, reviewer);
});

test('막는 메시지에 에이전트 이름과 대안이 들어간다', () => {
  const r = evaluateScope(edit('/repo/frontend/src/api/types.ts'), backend);
  assert.match(r, /backend 에이전트/);
  assert.match(r, /`backend\/`/);
  assert.match(r, /다른 영역 요청/);
});
