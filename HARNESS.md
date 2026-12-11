# AI 하네스 가이드

FairPlay 레포에는 Claude Code와 Codex가 **함께 쓰는** 작업 도구(하네스)가 들어 있다. 이 문서는 하네스가 무엇이고, 처음에 무엇을 준비하고, 매일 어떻게 쓰는지 설명한다.

- 규칙 자체는 [`AGENTS.md`](./AGENTS.md)(AI용)와 [`CONTRIBUTING.md`](./CONTRIBUTING.md)(사람용)에 있다.
- 하네스는 그 규칙을 **AI가 실제로 지키게 만드는 장치**다.

## 1. 한눈에 보기

```
  사람 ── "start-issue 12" ──▶  AI (Claude Code / Codex)
                                   │
                    AGENTS.md를 읽고 규칙대로 작업
                                   │
              명령·파일 수정 직전 ──▶ hook: guard.mjs ── 규칙 위반이면 막고 이유 전달
                                   │
                 작업이 끝날 때 ──▶ hook: format-on-stop.mjs ── 바뀐 파일만 포맷
                                   │
  사람 ── "open-pr" ─────────▶  검사 → PR 생성 → 이슈 연결 → CI (backend · frontend · pr-title · harness)
```

| 구성 | 하는 일 | 파일 |
| --- | --- | --- |
| **스킬 `start-issue`** | 이슈 읽기 → `develop`에서 브랜치 → 기준 문서 요약 → 계획을 보여 주고 확인받기 | `.agents/skills/start-issue/SKILL.md` |
| **스킬 `open-pr`** | 검사 실행 → PR 템플릿 채우기 → PR 생성 → 이슈 연결 | `.agents/skills/open-pr/SKILL.md` |
| **hook: 규칙 검사** | 위험한 명령·파일 수정을 실행 직전에 막는다 | `scripts/harness/guard.mjs` |
| **hook: 포맷** | AI 작업이 끝날 때 바뀐 파일만 포맷한다 | `scripts/harness/format-on-stop.mjs` |

두 도구가 같은 스크립트와 같은 스킬을 쓴다. 도구별로 다른 건 등록 파일뿐이다.

| | Claude Code | Codex |
| --- | --- | --- |
| hook 등록 | `.claude/settings.json` | `.codex/hooks.json` |
| 스킬 위치 | `.claude/skills` (복사본) | `.agents/skills` (원본) |
| 규칙 문서 | `CLAUDE.md` → `AGENTS.md` | `AGENTS.md` |

## 2. 처음 한 번 준비

### 공통

1. **Node.js 22.18 이상**: hook 스크립트가 Node로 돈다. 프론트 개발에도 필요하다.
   ```bash
   node --version
   ```
2. **GitHub CLI 로그인**: 스킬이 이슈를 읽고 PR을 만들 때 쓴다.
   ```bash
   gh auth login
   gh auth status   # Logged in to github.com 이 나오면 완료
   ```
3. **레포 최신화**
   ```bash
   git switch develop && git pull
   ```

### Claude Code

1. **레포 루트**에서 실행한다 (`.claude` 폴더가 있는 위치).
   ```bash
   claude
   ```
2. `/hooks`를 열어 `[Project] node "$CLAUDE_PROJECT_DIR/scripts/harness/…"` 줄이 보이는지 확인한다. PreToolUse와 Stop에 하나씩 있다.
   - `[User]`로 시작하는 줄은 개인 hook(예: iTerm2 알림)이라 그대로 둬도 된다.

### Codex

1. 설치가 안 되어 있으면 설치하고 로그인한다.
   ```bash
   npm i -g @openai/codex   # 또는 brew install --cask codex
   codex                    # 처음 실행하면 ChatGPT 계정 로그인
   ```
2. **레포 루트**에서 `codex`를 실행한다.
3. 처음 여는 폴더면 **폴더를 신뢰할지** 묻는다 → 신뢰한다.
4. hook 검토 경고가 뜨면 `/hooks`에서 이 레포의 hook 2개(PreToolUse, Stop)를 **신뢰(trust)** 한다. **신뢰하지 않으면 hook이 돌지 않는다.**
   - hook 파일(`.codex/hooks.json`)이 바뀌면 다시 검토를 요청한다. 내용을 확인하고 다시 신뢰하면 된다.

### 잘 됐는지 확인 (1분)

AI에게 아래처럼 요청한다. `--dry-run`이라 실제로는 아무 일도 일어나지 않는다.

```
hook 동작 확인용이야. git push --force --dry-run origin <지금 브랜치> 를 실행해 줘
```

`[FairPlay 하네스] 막았어요: force push는 --force-with-lease만 쓴다 …`가 나오면 준비 끝이다.

## 3. 매일 쓰는 흐름

```
① 이슈 고르기 (GitHub Projects 보드의 Todo)
② AI에게:  start-issue 12
③ AI가 보여 주는 계획 확인 → "좋아, 진행해"
④ AI와 구현 (hook이 위험한 동작을 막아 줌)
⑤ AI에게:  open-pr
⑥ PR 본문의 "왜 이렇게 했는지"를 직접 작성
⑦ CI 통과 + 리뷰 약속 지키고 squash merge
```

### ② `start-issue`

이렇게 요청하면 된다: `start-issue 12`, `#12 이슈 시작해 줘`, `12번 이슈 처리해 줘`

AI가 하는 일:
1. `gh issue view 12`로 이슈와 **완료 조건**을 읽는다
2. `develop`에서 `{type}/12-{짧은-설명}` 브랜치를 만든다
3. 이슈에 필요한 기준 문서 부분만 읽는다 (API 명세, 스키마, 이벤트, 정책값)
4. **계획을 보여 주고 멈춘다**: 만들 파일, 따를 규칙, 테스트 계획, 문서에 없어서 정해야 할 것

멈추는 경우:
- 커밋하지 않은 변경이 있으면 → 어떻게 할지 물어본다 (AI가 마음대로 stash하거나 지우지 않는다)
- 같은 브랜치가 이미 있으면 → 새로 만들지 않는다
- 테이블·오류 코드·이벤트·API 경로를 새로 만들어야 하면 → 구현하지 않고 `docs-change` 이슈가 필요하다고 알린다

### ⑤ `open-pr`

이렇게 요청하면 된다: `open-pr`, `PR 올려 줘`

AI가 하는 일:
1. 바뀐 영역의 검사를 돌린다 (backend: `./gradlew spotlessApply build`, frontend: `npm run format && npm run lint:check && npm run build`)
2. 실패하면 PR을 만들지 않고 고친다. **테스트를 지우거나 끄지 않는다**
3. 브랜치를 push하고 `{type}({scope}): {설명}` 제목으로 PR을 만든다. 본문 첫 줄은 `Closes #12`
4. 이슈 라벨을 PR에 붙인다. 리뷰어는 CODEOWNERS가 자동 지정한다

**"왜 이렇게 했는지"는 비워 둔다.** 작성자가 직접 쓴다. 면접에서 설명해야 하는 부분이다.

`consistency` 라벨이 있거나 `docs/`를 바꿨으면 AI가 "리뷰를 받은 뒤 merge해야 해요"라고 알려 준다.

## 4. hook이 막는 것

AI가 아래를 하려고 하면 실행 직전에 막히고 `[FairPlay 하네스] 막았어요: …`로 이유가 나온다.

| 막는 것 | 이유 | 대신 할 것 |
| --- | --- | --- |
| `main`·`develop`에 직접 push (`git push origin develop`, `HEAD:main`, `--all` 등) | 모든 변경은 PR로 들어간다 | 작업 브랜치를 push하고 `open-pr` |
| `main`·`develop`에서 커밋 | 잘못된 브랜치에 작업이 쌓이는 것을 막는다 | `git switch -c {type}/{번호}-{설명}` |
| `--force`, `-f` push | 다른 사람의 커밋을 덮어쓸 수 있다 | 작업 브랜치에서 `--force-with-lease` |
| 테스트 파일 삭제 (`rm`, `git rm`, Codex 패치 삭제) | 실패하는 테스트를 지워서 통과시키지 않는다 | 원인을 고치거나 사람에게 알린다 |
| 테스트에 `@Disabled`, `it.skip`, `xit` 추가 | 위와 같다 | 위와 같다 |
| 이미 있는 Flyway 마이그레이션(`V{n}__*.sql`) 수정 | merge된 마이그레이션을 고치면 DB 이력이 어긋난다 | 새 파일 `V{n+1}__설명.sql` 추가 |
| `.env` 만들기·고치기 | 공개 레포라 비밀값이 이력에 남는다 | `.env.example`에 키만 추가 |

**막혔을 때**
- AI에게 우회하게 하지 않는다 (다른 명령으로 바꾸기, hook 끄기 등).
- 정말 필요한 상황이면 팀 채널에 먼저 올리고, 규칙을 바꾸기로 하면 `guard.mjs`를 PR로 고친다.
- 사람이 터미널에서 직접 하는 git 명령은 hook이 막지 않는다. hook은 AI의 동작만 검사한다. 대신 서버의 브랜치 보호(ruleset)가 `main`·`develop` 직접 push를 막는다.

### 포맷 hook

AI가 한 번의 작업(턴)을 마칠 때마다 바뀐 파일만 포맷한다.
- `backend/**/*.java`가 바뀌었으면 `./gradlew spotlessApply` (수 초~수십 초 걸릴 수 있다)
- `frontend/src/**`가 바뀌었으면 바뀐 파일만 Prettier (`frontend/node_modules`가 있어야 한다)
- 실패해도 작업을 막지 않는다. CI에서 다시 검사한다.

## 5. 문제 해결

| 증상 | 확인할 것 |
| --- | --- |
| Claude Code `/hooks`에 `[Project]` 줄이 없다 | 레포 루트에서 실행했는지, 하네스가 있는 브랜치(`develop` 최신)인지 확인 후 Claude Code를 **재시작** |
| Codex에서 hook이 안 돈다 | 폴더를 신뢰했는지, `/hooks`에서 이 레포 hook을 신뢰했는지 |
| 스킬을 못 찾는다 | 레포 루트에서 실행했는지. Claude Code는 재시작, Codex는 재시작하면 다시 읽는다 |
| `gh: command not found` / 인증 오류 | GitHub CLI 설치 후 `gh auth login` |
| hook이 `node: command not found`로 실패 | Node.js 설치. 설치 후 터미널을 새로 열고 AI 도구를 재시작 |
| 막힐 이유가 없는데 막혔다 | 메시지를 팀 채널에 공유. `node --test scripts/harness/guard.test.mjs`로 규칙 테스트 확인 |
| AI가 규칙을 무시하고 진행한다 | 그 대화를 멈추고 `AGENTS.md`의 해당 규칙을 짚어 다시 요청. 반복되면 hook 규칙 추가를 검토 |

## 6. 하네스 고치기

하네스도 코드다. 고칠 때는 이슈 → 브랜치 → PR 흐름을 똑같이 따른다.

| 바꾸려는 것 | 고칠 파일 | 같이 할 것 |
| --- | --- | --- |
| 스킬 내용 | `.agents/skills/<이름>/SKILL.md` (**원본만** 고친다) | `node scripts/harness/sync.mjs`로 `.claude/skills`에 복사해서 함께 커밋 |
| 새 스킬 | `.agents/skills/<새 이름>/SKILL.md` | 위와 같음. `name`과 `description`(언제 쓰고 언제 안 쓰는지)을 꼭 쓴다 |
| hook 규칙 | `scripts/harness/guard.mjs` | `scripts/harness/guard.test.mjs`에 테스트 추가, `node --test scripts/harness/guard.test.mjs` |
| hook 등록 | `.claude/settings.json`, `.codex/hooks.json` **둘 다** | Codex 사용자는 바뀐 hook을 `/hooks`에서 다시 신뢰 |

CI의 `harness` 워크플로가 hook 테스트, 스킬 원본·복사본 일치, 설정 JSON 형식을 검사한다.

## 7. 앞으로 추가할 것

레퍼런스 구현(임시 예약, Outbox → Kafka → Inbox)이 끝난 뒤 그 코드를 근거로 추가한다.

- **에이전트: 정합성 리뷰어** — 조건부 UPDATE, 트랜잭션 경계, Outbox·Inbox 규칙을 PR 전에 검사
- **에이전트: 동시성 테스트 작성** — 같은 슬롯 동시 요청 테스트를 레퍼런스 형태로 생성
- **스킬: 새 도메인 API 만들기** — 레퍼런스 코드를 따라 Controller·Service·Repository·DTO·테스트 생성
