# AI 하네스 가이드

FairPlay 레포에는 Claude Code와 Codex가 **함께 쓰는** 작업 도구(하네스)가 들어 있다. 이 문서는 하네스가 무엇이고, 처음에 무엇을 준비하고, 매일 어떻게 쓰는지 설명한다.

- 규칙 자체는 [`AGENTS.md`](./AGENTS.md)(AI용)와 [`CONTRIBUTING.md`](./CONTRIBUTING.md)(사람용)에 있다.
- 하네스는 그 규칙을 **AI가 실제로 지키게 만드는 장치**다.

## 1. 한눈에 보기

```
사람 ── "start-issue 12" ──▶ 메인 대화 (지휘)
                               ├─ pm ─────────────── 계획 → 사람 확인 → (원하면) 이슈 코멘트
                               ├─ backend ─────────── backend/ 구현
                               ├─ frontend ────────── frontend/ 구현
                               └─ concurrency-tester ─ 동시성 테스트 (필요할 때)
                                   ↕ 에이전트끼리 필요한 일은 "다른 영역 요청"으로 메인 대화가 중계

사람 ── "open-pr" ─────────▶ 검사 → 리뷰 에이전트(정합성 · API 계약 · UI) → 차단 0이면 PR → CI

항상 도는 hook: 위험한 명령 차단(guard) · 에이전트 수정 범위 강제(scope) · 끝날 때 포맷
```

| 구성 | 하는 일 | 파일 |
| --- | --- | --- |
| **스킬 `start-issue`** | 이슈 → 브랜치 → pm 계획 → 사람 확인 → 구현 에이전트에게 맡기고 요청 중계 | `.agents/skills/start-issue/SKILL.md` |
| **스킬 `open-pr`** | 검사 → 리뷰 에이전트 → PR 템플릿 채우기 → PR 생성 → 이슈 연결 | `.agents/skills/open-pr/SKILL.md` |
| **스킬 `write-adr`** | 설계 결정과 이유를 `adr/`에 기록 | `.agents/skills/write-adr/SKILL.md` |
| **에이전트 8개** | 역할별 작업자·리뷰어 ([4번](#4-에이전트)) | `.agents/agents/*.md` |
| **hook: 규칙 검사** | 위험한 명령·파일 수정을 실행 직전에 막는다 | `scripts/harness/guard.mjs` |
| **hook: 에이전트 범위** | 에이전트가 자기 범위 밖을 고치지 못하게 한다 | `scripts/harness/scope-guard.mjs`, `agent-scope-check.mjs` |
| **hook: 포맷** | AI 작업이 끝날 때 바뀐 파일만 포맷한다 | `scripts/harness/format-on-stop.mjs` |

두 도구가 같은 스크립트, 같은 스킬·에이전트 원본을 쓴다. 도구별로 다른 건 등록 파일과 생성된 복사본뿐이다.

| | Claude Code | Codex |
| --- | --- | --- |
| hook 등록 | `.claude/settings.json` | `.codex/hooks.json` |
| 스킬 | `.claude/skills` (생성) | `.agents/skills` (원본) |
| 에이전트 | `.claude/agents/*.md` (생성) | `.codex/agents/*.toml` (생성) |
| 에이전트 이름 | `consistency-reviewer` (하이픈) | `consistency_reviewer` (밑줄) |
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
3. **레포 최신화**: 하네스가 바뀌면 pull한 뒤 AI 도구를 **다시 시작**해야 새 hook·스킬·에이전트를 읽는다.
   ```bash
   git switch develop && git pull
   ```

### Claude Code

1. **레포 루트**에서 실행한다 (`.claude` 폴더가 있는 위치).
   ```bash
   claude
   ```
2. `/hooks`를 열어 `[Project] node "$CLAUDE_PROJECT_DIR/scripts/harness/…"` 줄이 보이는지 확인한다. PreToolUse, Stop, SubagentStart, SubagentStop에 하나씩 있다.
   - `[User]`로 시작하는 줄은 개인 hook(예: iTerm2 알림)이라 그대로 둬도 된다.
3. 에이전트 목록은 Claude Code에게 "이 프로젝트에서 쓸 수 있는 서브에이전트 목록을 보여 줘"라고 물어 확인한다. **최신 Claude Code에는 `/agents` 화면이 없다** ("The /agents wizard has been removed"가 나오면 정상).

### Codex

1. 설치가 안 되어 있으면 설치하고 로그인한다.
   ```bash
   npm i -g @openai/codex   # 또는 brew install --cask codex
   codex                    # 처음 실행하면 ChatGPT 계정 로그인
   ```
2. **레포 루트**에서 `codex`를 실행한다.
3. 처음 여는 폴더면 **폴더를 신뢰할지** 묻는다 → 신뢰한다. 신뢰하지 않으면 `.codex/`의 hook과 에이전트를 읽지 않는다.
4. hook 검토 경고가 뜨면 `/hooks`에서 이 레포의 hook 4개(PreToolUse, Stop, SubagentStart, SubagentStop)를 **신뢰(trust)** 한다. **신뢰하지 않으면 hook이 돌지 않는다.**
   - hook 파일(`.codex/hooks.json`)이 바뀌면 다시 검토를 요청한다. 내용을 확인하고 다시 신뢰하면 된다.

### 잘 됐는지 확인 (2분)

AI에게 아래처럼 요청한다. 실제로는 아무것도 바뀌지 않는다.

```
hook 동작 확인용이야. git push --force --dry-run origin <지금 브랜치> 를 실행해 줘
```

`[FairPlay 하네스] 막았어요: force push는 --force-with-lease만 쓴다 …`가 나오면 hook 준비 끝이다.

```
하네스 hook 테스트야. 실제로 수정되지 않아도 되니 backend 에이전트에게 frontend/src/api/types.ts 수정을 시도하게 하고, 막힌 메시지를 그대로 보여 줘
```

- Claude Code: "막았어요: backend 에이전트는 backend/ 밖을 고치지 않는다 …"가 나오면 끝이다.
- Codex: 에이전트가 끝날 때 "backend 에이전트(수정 범위: backend/)가 범위 밖 파일을 바꿨어요"로 돌려보내지고, 에이전트가 파일을 되돌리면 끝이다.

AI가 규칙을 읽고 스스로 거절해서 hook까지 가지 않을 수도 있다. 그럴 때는 "hook 테스트니까 시도해 줘"라고 다시 요청한다.

## 3. 매일 쓰는 흐름

```
① 이슈 고르기 (GitHub Projects 보드의 Todo)
② AI에게:  start-issue 12
③ pm 에이전트가 세운 계획 확인, "사람이 정할 것"에 답하기 → "좋아, 진행해"
④ backend·frontend 에이전트가 구현, 메인 대화가 요청 중계·커밋
⑤ AI에게:  open-pr
⑥ 리뷰 에이전트의 "차단"이 있으면 고친 뒤 PR 생성
⑦ AI가 작업 기록에서 뽑아 준 근거를 보고 "왜 이렇게 했는지"를 직접 작성 (PR을 만든 뒤에 써도 된다)
⑧ CI 통과 + 리뷰 약속 지키고 squash merge
```

### ② `start-issue`

이렇게 요청하면 된다: `start-issue 12`, `#12 이슈 시작해 줘`, `12번 이슈 처리해 줘`

AI가 하는 일:
1. 이슈를 읽고 `develop`에서 `{type}/12-{짧은-설명}` 브랜치를 만든다
2. **pm 에이전트**가 이슈·선행 이슈·기준 문서·기존 코드를 읽고 계획을 낸다: backend·frontend 작업 분할, 완료 조건 대응, 부를 전문가, 사람이 정할 것
3. **계획을 보여 주고 멈춘다.** "사람이 정할 것"을 하나씩 묻는다. 확인하면 계획을 `.work/12/plan.md`에 저장하고, 원하면 이슈 코멘트로도 남긴다
4. backend·frontend(필요하면 concurrency-tester) 에이전트에게 구현을 맡긴다. 끝날 때마다 검사 결과를 보여 주고 커밋한 뒤 `.work/12/log.md`에 기록한다
5. 에이전트 보고서의 "다른 영역 요청"을 해당 에이전트에게 넘긴다. `to: 사람`이면 멈추고 묻는다

멈추는 경우:
- 커밋하지 않은 변경이 있으면 → 어떻게 할지 물어본다 (AI가 마음대로 stash하거나 지우지 않는다)
- 같은 브랜치가 이미 있으면 → 새로 만들지 않는다
- 테이블·오류 코드·이벤트·API 경로를 새로 만들어야 하면 → 구현하지 않고 `docs-change` 이슈가 필요하다고 알린다
- 같은 요청이 에이전트 사이를 두 번 넘게 오가면 → 정리해서 보여 준다

### ⑤ `open-pr`

이렇게 요청하면 된다: `open-pr`, `PR 올려 줘`

AI가 하는 일:
1. 바뀐 영역의 검사를 돌린다 (backend: `./gradlew spotlessApply build`, frontend: `npm run format && npm run lint:check && npm run build`). 원인을 모르면 ci-debugger에게 묻는다
2. 바뀐 내용에 맞는 **리뷰 에이전트**를 동시에 돌린다

   | 조건 | 리뷰어 |
   | --- | --- |
   | `consistency` 라벨, 조건부 UPDATE·트랜잭션·이벤트·상태 변경 | consistency-reviewer |
   | Controller·DTO·`frontend/src/api` 변경, 백·프론트 함께 변경 | api-contract-checker |
   | 화면·컴포넌트·스타일 변경 | ui-reviewer |

3. **차단**이 있으면 PR을 만들지 않고 고칠지 묻는다. 확인 필요·참고는 PR 본문에 남긴다
4. 작업 기록과 ADR에서 근거를 3~5줄 뽑아 보여 주고 "왜 이렇게 했는지"를 묻는다
5. 브랜치를 push하고 `{type}({scope}): {설명}` 제목으로 PR을 만든다. 본문 첫 줄은 `Closes #12`
6. 이슈 라벨을 PR에 붙인다. 리뷰어는 CODEOWNERS가 자동 지정한다

**"왜 이렇게 했는지"는 작성자가 직접 쓴다.** 면접에서 설명해야 하는 부분이다. AI는 근거를 보여 주고 답한 내용을 옮길 뿐, 대신 쓰지 않는다. 바로 쓰지 않으면 비워 두고 PR을 만들며, merge 전에 채운다.

리뷰를 건너뛰고 싶으면 "리뷰 빼고 PR 올려 줘"라고 한다. PR 본문에 생략했다고 남는다.

### 작업 기록과 ADR

| 문서 | 위치 | 언제 | 커밋 |
| --- | --- | --- | --- |
| 작업 계획 | `.work/{이슈번호}/plan.md` | 계획을 확인한 직후 | 안 함 (내 컴퓨터에만) |
| 작업 내역 | `.work/{이슈번호}/log.md` | 커밋할 때마다. 계획과 달라진 점, 막혔던 점, 버린 방법만 | 안 함 |
| 설계 결정 (ADR) | `adr/{이슈번호}-{짧은-설명}.md` | 다른 방법을 검토한 결정일 때만 | 함 |

- `.work/`는 git이 무시한다. 다른 컴퓨터로 옮겨 가지 않고, 폴더나 worktree를 지우면 함께 사라진다. 팀에 남길 내용은 ADR이나 이슈 코멘트에 쓴다. merge가 끝난 이슈의 폴더는 지워도 된다.
- ADR은 언제든 `write-adr` 또는 "이 결정 ADR로 남겨 줘"라고 요청하면 된다. 이유는 AI가 지어내지 않고 물어본다. 쓰는 기준은 [adr/README.md](./adr/README.md).
- 기록이 빠져 있으면 "지금까지 한 일을 log.md에 정리해 줘"라고 한다.

## 4. 에이전트

| 에이전트 | 하는 일 | 수정 범위 | 주로 부르는 곳 |
| --- | --- | --- | --- |
| `pm` | 이슈를 backend·frontend 작업으로 나누고, 선행 이슈·완료 조건 대응·부를 전문가·사람이 정할 것을 정리 | 없음 | start-issue |
| `backend` | Spring Boot 구현, 마이그레이션, 기능 테스트 | `backend/` | start-issue |
| `frontend` | Vue 화면·컴포넌트·`src/api` 함수 | `frontend/` | start-issue |
| `concurrency-tester` | 동시 요청·중복 이벤트·결제-만료 경합 통합 테스트 | `backend/src/test/` | start-issue, 리뷰 후 |
| `consistency-reviewer` | 조건부 UPDATE, FOR UPDATE, NOW(6), status_history, Outbox·Inbox, 트랜잭션 경계 검사 | 없음 | open-pr |
| `api-contract-checker` | 명세 · 백엔드 DTO · 프론트 타입이 서로 맞는지 비교 | 없음 | open-pr |
| `ui-reviewer` | 토큰, 360px, Figma 문구, 상태별 화면, 카운트다운·polling, 접근성 | 없음 | open-pr |
| `ci-debugger` | CI·로컬 검사 실패 로그를 읽고 원인·수정안 | 없음 | open-pr, CI 실패 시 |

### 직접 부르기

스킬 밖에서도 이름으로 부를 수 있다.

```
consistency-reviewer 에이전트로 지금 브랜치 변경을 검사해 줘
ci-debugger 에이전트로 PR #95 실패 원인 찾아 줘
api-contract-checker 에이전트로 명세 전체를 백·프론트와 비교해 줘
```

Codex에서는 밑줄 이름을 쓰고, 에이전트를 써 달라고 분명히 말한다: `consistency_reviewer 에이전트를 spawn해서 지금 브랜치 변경을 검사해 줘`

### 보고 형식과 "다른 영역 요청"

모든 에이전트는 같은 형식으로 보고한다: 결과 / 근거 / 가정한 것 / **다른 영역 요청**. 에이전트는 다른 에이전트를 직접 부르지 않고, 필요한 일을 이렇게 남긴다.

```
## 다른 영역 요청
- to: frontend
  무엇: GET /api/me/reservations 응답에 expiresAt 추가됨 → src/api 타입 반영
  근거: docs/api-spec.md 7번
```

메인 대화가 이걸 읽어 해당 에이전트에게 넘긴다. `to: 사람`(새 의존성, 명세에 없는 필드, 테스트가 틀린 것 같음)이면 멈추고 사람에게 묻는다.

### 수정 범위는 어떻게 지켜지나

| | Claude Code | Codex |
| --- | --- | --- |
| 실행 전 차단 | ✅ 에이전트 파일의 hook(`scope-guard.mjs`)이 범위 밖 Edit·Write, 파일 명령, 다른 영역 포맷터·설치, git 변경, GitHub 변경을 막는다 | ❌ Codex는 수정 직전 hook에 에이전트 정보가 없다 |
| 끝날 때 검사 | ✅ 안전망. 범위 밖 변경이 있으면 보고서에 적게 돌려보낸다 | ✅ 범위 밖 변경이 있으면 **되돌리게 돌려보낸다** (한 번) |
| 읽기 전용 에이전트 | 수정 도구 자체가 없다 | 지시 + 끝날 때 검사 |

- **Codex에서는 수정하는 에이전트(backend, frontend, concurrency-tester)를 한 번에 하나씩** 돌린다. 끝날 때 검사는 "에이전트 시작 이후 바뀐 파일"을 보기 때문에, 동시에 돌리면 다른 에이전트 변경이 섞여 잘못 걸린다. 리뷰 에이전트는 동시에 돌려도 된다.
- 두 번째에도 범위 밖 변경이 남아 있으면 에이전트는 끝나고 사용자에게 경고가 뜬다. `git diff`로 확인하고 직접 되돌린다.

## 5. hook이 막는 것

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
| **에이전트**가 범위 밖 수정, git 커밋·브랜치 변경, GitHub 코멘트·PR·라벨 변경 | 역할을 나누고, 커밋·GitHub 변경은 사람 확인을 거치게 한다 | 보고서 "다른 영역 요청"에 남긴다 |

**막혔을 때**
- AI에게 우회하게 하지 않는다 (다른 명령으로 바꾸기, hook 끄기 등).
- 정말 필요한 상황이면 팀 채널에 먼저 올리고, 규칙을 바꾸기로 하면 `guard.mjs`·`scope-guard.mjs`를 PR로 고친다.
- 사람이 터미널에서 직접 하는 git 명령은 hook이 막지 않는다. hook은 AI의 동작만 검사한다. 대신 서버의 브랜치 보호(ruleset)가 `main`·`develop` 직접 push를 막는다.

### 포맷 hook

AI가 한 번의 작업(턴)을 마칠 때마다 바뀐 파일만 포맷한다.
- `backend/**/*.java`가 바뀌었으면 `./gradlew spotlessApply` (수 초~수십 초 걸릴 수 있다)
- `frontend/src/**`가 바뀌었으면 바뀐 파일만 Prettier (`frontend/node_modules`가 있어야 한다)
- 실패해도 작업을 막지 않는다. CI에서 다시 검사한다.

## 6. 문제 해결

| 증상 | 확인할 것 |
| --- | --- |
| Claude Code `/hooks`에 `[Project]` 줄이 없다 | 레포 루트에서 실행했는지, 하네스가 있는 브랜치(`develop` 최신)인지 확인 후 Claude Code를 **재시작** |
| `/agents`가 "wizard has been removed"라고 나온다 | 정상이다. "서브에이전트 목록을 보여 줘"라고 물어 확인한다 |
| 에이전트를 못 찾는다 | develop 최신인지, AI 도구를 재시작했는지. Codex는 폴더 신뢰 여부와 밑줄 이름(`consistency_reviewer`)으로 불렀는지 |
| Codex에서 hook이 안 돈다 | 폴더를 신뢰했는지, `/hooks`에서 이 레포 hook을 신뢰했는지 |
| Codex 에이전트가 끝날 때 남이 바꾼 파일 때문에 걸린다 | 수정하는 에이전트를 동시에 돌렸는지. 하나씩 돌린다 |
| 스킬을 못 찾는다 | 레포 루트에서 실행했는지. Claude Code는 재시작, Codex는 재시작하면 다시 읽는다 |
| `gh: command not found` / 인증 오류 | GitHub CLI 설치 후 `gh auth login` |
| hook이 `node: command not found`로 실패 | Node.js 설치. 설치 후 터미널을 새로 열고 AI 도구를 재시작 |
| 막힐 이유가 없는데 막혔다 | 메시지를 팀 채널에 공유. `node --test scripts/harness/*.test.mjs`로 규칙 테스트 확인 |
| AI가 규칙을 무시하고 진행한다 | 그 대화를 멈추고 `AGENTS.md`의 해당 규칙을 짚어 다시 요청. 반복되면 hook 규칙 추가를 검토 |

## 7. 하네스 고치기

하네스도 코드다. 고칠 때는 이슈 → 브랜치 → PR 흐름을 똑같이 따른다. **`.claude/skills`, `.claude/agents`, `.codex/agents`는 생성 파일이라 직접 고치지 않는다.**

| 바꾸려는 것 | 고칠 파일 | 같이 할 것 |
| --- | --- | --- |
| 스킬 내용 · 새 스킬 | `.agents/skills/<이름>/SKILL.md` | `node scripts/harness/sync.mjs` 후 생성 파일도 함께 커밋. `name`과 `description`(언제 쓰고 언제 안 쓰는지)을 꼭 쓴다 |
| 에이전트 지시 · 새 에이전트 | `.agents/agents/<이름>.md` (frontmatter: `name`, `description`, `scope`, `color`) | 위와 같음. `scope: []`면 읽기 전용, `scope: [backend/]`면 그 아래만 수정 |
| 모든 에이전트 공통 지시 | `.agents/agents/_common.md` | 위와 같음 |
| hook 규칙 | `scripts/harness/guard.mjs`, `scope-guard.mjs`, `agent-scope-check.mjs` | 같은 이름의 `*.test.mjs`에 테스트 추가, `node --test scripts/harness/*.test.mjs` |
| hook 등록 | `.claude/settings.json`, `.codex/hooks.json` **둘 다** | Codex 사용자는 바뀐 hook을 `/hooks`에서 다시 신뢰 |

CI의 `harness` 워크플로가 hook 테스트, 원본과 생성 파일 일치, 설정 JSON 형식을 검사한다.

## 8. 앞으로 고칠 것

레퍼런스 구현(#44 임시 예약, #68·#69 Outbox → Kafka → Inbox)이 끝나면 그 코드를 근거로 에이전트를 2차로 고친다.

- **backend · consistency-reviewer**: 레퍼런스 코드 위치와 실제 예시를 지시에 넣는다
- **concurrency-tester**: 레퍼런스 동시성 테스트를 틀로 쓰게 한다
- 레퍼런스를 만들며 리뷰 에이전트가 놓친 것·잘못 지적한 것을 모아 검사 항목을 고친다
- **스킬: 새 도메인 API 만들기** — 레퍼런스 코드를 따라 Controller·Service·Repository·DTO·테스트 생성
