// guard.mjs 규칙 테스트. 실행: node --test scripts/harness/guard.test.mjs
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { evaluate } from './guard.mjs';

const onFeature = { repoRoot: '/repo', currentBranch: 'feat/12-reservation-hold' };
const onDevelop = { repoRoot: '/repo', currentBranch: 'develop' };
const bash = (command) => ({ tool_name: 'Bash', tool_input: { command } });

test('보호 브랜치로 직접 push하면 막는다', () => {
  assert.ok(evaluate(bash('git push origin develop'), onFeature));
  assert.ok(evaluate(bash('git push origin HEAD:main'), onFeature));
  assert.ok(evaluate(bash('git push origin feat/1-x:refs/heads/develop'), onFeature));
  assert.ok(evaluate(bash('git push'), onDevelop));
  assert.ok(evaluate(bash('git push --all'), onFeature));
});

test('작업 브랜치 push는 통과한다', () => {
  assert.equal(evaluate(bash('git push -u origin feat/12-reservation-hold'), onFeature), null);
  assert.equal(evaluate(bash('git push'), onFeature), null);
  assert.equal(evaluate(bash('git push --force-with-lease'), onFeature), null);
});

test('--force push는 막는다', () => {
  assert.ok(evaluate(bash('git push --force origin feat/12-x'), onFeature));
  assert.ok(evaluate(bash('git push -f'), onFeature));
  assert.ok(evaluate(bash('git push -uf origin feat/12-x'), onFeature));
});

test('보호 브랜치에서 커밋하면 막는다', () => {
  assert.ok(evaluate(bash('git add -A && git commit -m "x"'), onDevelop));
  assert.equal(evaluate(bash('git commit -m "x"'), onFeature), null);
});

test('git 전역 옵션이 앞에 와도 막는다', () => {
  assert.ok(evaluate(bash('git -C /repo push origin develop'), onFeature));
  assert.ok(evaluate(bash('git -c push.default=current push origin develop'), onFeature));
  assert.ok(evaluate(bash('git --no-pager push origin develop'), onFeature));
  assert.ok(evaluate(bash('git --git-dir=/repo/.git push origin develop'), onFeature));
  assert.ok(evaluate(bash('git -C /repo push --force origin feat/12-x'), onFeature));
  assert.ok(evaluate(bash('git -C /repo commit -m "x"'), onDevelop));
  assert.equal(evaluate(bash('git -C /repo push -u origin feat/12-x'), onFeature), null);
});

test('여러 줄 명령은 줄마다 검사한다', () => {
  assert.ok(evaluate(bash('git status\ngit push origin develop'), onFeature));
  assert.ok(evaluate(bash('git push \\\n  origin develop'), onFeature));
  assert.equal(evaluate(bash('git push -u origin feat/12-x\ngh pr create --base develop'), onFeature), null);
});

test('따옴표나 heredoc 안의 글은 명령으로 보지 않는다', () => {
  const heredoc = (first, body, rest = '') => `${first} <<'EOF'\n${body}\nEOF\n${rest}`;
  assert.equal(evaluate(bash('gh pr create --body "예:\ngit push origin develop\n"'), onFeature), null);
  assert.equal(evaluate(bash(heredoc('cat > body.md', 'git push origin develop')), onFeature), null);
  // 본문의 짝이 안 맞는 따옴표가 뒤의 진짜 명령을 가리지 않는다
  assert.ok(evaluate(bash(heredoc('cat > body.md', "it's", "git push origin develop\necho 'x'")), onFeature));
  assert.ok(evaluate(bash(heredoc('cat > body.md', 'x', 'git push origin develop')), onFeature));
  assert.ok(evaluate(bash("cat <<EOF && git push origin develop\nx\nEOF"), onFeature));
});

test('셸이 실행하는 문자열은 검사한다', () => {
  assert.ok(evaluate(bash('bash -c "cd x && git push origin develop"'), onFeature));
  assert.ok(evaluate(bash("bash <<'EOF'\ngit push origin develop\nEOF"), onFeature));
  assert.equal(evaluate(bash('bash -c "git push origin feat/12-x"'), onFeature), null);
});

test('테스트 파일 삭제를 막는다', () => {
  assert.ok(evaluate(bash('rm backend/src/test/java/com/fairplay/FooTest.java'), onFeature));
  assert.ok(evaluate(bash('git rm -r backend/src/test'), onFeature));
  assert.ok(evaluate(bash('rm frontend/src/api/client.spec.ts'), onFeature));
  assert.equal(evaluate(bash('rm -rf backend/build'), onFeature), null);
});

test('.env 쓰기를 막는다', () => {
  assert.ok(evaluate(bash('echo DB_PASSWORD=x > .env'), onFeature));
  assert.ok(evaluate({ tool_name: 'Write', tool_input: { file_path: '/repo/.env', content: 'A=1' } }, onFeature));
  assert.equal(evaluate({ tool_name: 'Write', tool_input: { file_path: '/repo/.env.example', content: 'A=' } }, onFeature), null);
});

test('Claude Edit/Write로 테스트에 @Disabled를 넣으면 막는다', () => {
  const file = '/repo/backend/src/test/java/com/fairplay/FooTest.java';
  assert.ok(evaluate({ tool_name: 'Edit', tool_input: { file_path: file, old_string: '@Test', new_string: '@Disabled\n  @Test' } }, onFeature));
  assert.ok(evaluate({ tool_name: 'MultiEdit', tool_input: { file_path: file, edits: [{ old_string: 'a', new_string: '@Disabled("flaky")' }] } }, onFeature));
  assert.equal(evaluate({ tool_name: 'Edit', tool_input: { file_path: file, old_string: 'a', new_string: 'b' } }, onFeature), null);
});

test('프론트 테스트 skip을 막는다', () => {
  assert.ok(evaluate({ tool_name: 'Edit', tool_input: { file_path: '/repo/frontend/src/api/client.spec.ts', old_string: 'it(', new_string: 'it.skip(' } }, onFeature));
});

test('Codex apply_patch: 테스트 삭제·@Disabled·마이그레이션 수정을 막는다', () => {
  const del = '*** Begin Patch\n*** Delete File: backend/src/test/java/com/fairplay/FooTest.java\n*** End Patch';
  assert.ok(evaluate({ tool_name: 'apply_patch', tool_input: { command: del } }, onFeature));

  const disable = '*** Begin Patch\n*** Update File: backend/src/test/java/com/fairplay/FooTest.java\n@@\n-  @Test\n+  @Disabled\n+  @Test\n*** End Patch';
  assert.ok(evaluate({ tool_name: 'apply_patch', tool_input: { command: disable } }, onFeature));

  const migration = '*** Begin Patch\n*** Update File: backend/src/main/resources/db/migration/V1__init.sql\n@@\n-a\n+b\n*** End Patch';
  assert.ok(evaluate({ tool_name: 'apply_patch', tool_input: { command: migration } }, onFeature));

  const newMigration = '*** Begin Patch\n*** Add File: backend/src/main/resources/db/migration/V2__add_index.sql\n+CREATE INDEX x ON y (z);\n*** End Patch';
  assert.equal(evaluate({ tool_name: 'apply_patch', tool_input: { command: newMigration } }, onFeature), null);

  const normal = '*** Begin Patch\n*** Update File: backend/src/main/java/com/fairplay/Foo.java\n@@\n-a\n+b\n*** End Patch';
  assert.equal(evaluate({ tool_name: 'apply_patch', tool_input: { command: normal } }, onFeature), null);
});

test('하네스 자체 테스트 파일은 예시 문자열이 있어도 고칠 수 있다', () => {
  assert.equal(evaluate({ tool_name: 'Edit', tool_input: { file_path: '/repo/scripts/harness/guard.test.mjs', old_string: 'a', new_string: "it.skip(" } }, onFeature), null);
});

test('관계없는 도구는 통과한다', () => {
  assert.equal(evaluate({ tool_name: 'Read', tool_input: { file_path: '/repo/.env' } }, onFeature), null);
  assert.equal(evaluate(bash('./gradlew build'), onDevelop), null);
});
