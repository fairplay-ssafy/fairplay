---
name: open-pr
description: FairPlay 레포에서 작업 브랜치의 변경을 PR로 올릴 때 쓴다. "PR 올려 줘", "open-pr", "작업 끝났어 PR 만들어"처럼 요청받으면 사용한다. 변경 영역의 검사(빌드·테스트·린트)를 돌리고, 변경에 맞는 리뷰 에이전트(정합성·API 계약·UI)를 돌려 차단 사항을 먼저 해결하고, 작업 기록에서 "왜 이렇게 했는지"의 근거를 뽑아 작성자에게 보여 준 뒤, 컨벤션에 맞는 PR 제목과 템플릿 본문을 채워 develop으로 PR을 만들고 이슈와 연결한다. main·develop 브랜치에서 호출되면 PR을 만들지 않고 멈춘다.
---

# open-pr — 검사, 리뷰, PR 만들기

에이전트 이름: Claude Code는 `consistency-reviewer`처럼 하이픈, Codex는 `consistency_reviewer`처럼 밑줄이다. 리뷰 에이전트는 모두 읽기 전용이라 두 도구 모두 동시에 돌려도 된다.

## 0. 확인 (하나라도 걸리면 멈추고 알린다)

- 현재 브랜치: `git branch --show-current`. `main`·`develop`이면 멈춘다.
- 브랜치 이름이 `{type}/{번호}-{설명}` 형식이 아니면 이슈 번호를 사용자에게 묻는다.
- `gh auth status`가 실패하면 "`gh auth login`이 필요해요"라고 알린다.
- 이미 이 브랜치의 PR이 있으면 (`gh pr view --json url`) 새로 만들지 않고 링크를 알려 준다.
- 이슈 라벨을 읽어 둔다: `gh issue view <번호> --json labels,title`

## 1. 검사 돌리기

`git diff --name-only origin/develop...HEAD`와 아직 커밋하지 않은 변경으로 바뀐 영역을 정하고, 해당하는 것만 돌린다.

| 바뀐 곳 | 명령 |
| --- | --- |
| `backend/` | `cd backend && ./gradlew spotlessApply build` (Docker 필요: Testcontainers) |
| `frontend/` | `cd frontend && npm run format && npm run lint:check && npm run build` |
| `scripts/harness/`, `.agents/` | `node --test scripts/harness/*.test.mjs`, `node scripts/harness/sync.mjs --check` |

- 실패하면 원인을 모르겠을 때 `ci-debugger` 에이전트에 실패 로그를 넘겨 원인과 수정안을 받는다. 수정은 해당 영역 에이전트(`backend`·`frontend`)에게 맡기거나 메인 대화가 한다.
- **테스트를 지우거나 끄거나 린트 규칙을 바꿔서 통과시키지 않는다.**
- Docker가 없어 backend 테스트를 못 돌리면 그 사실을 PR 본문 "테스트"에 적고, CI 결과로 확인한다고 쓴다.

## 2. 리뷰 에이전트 돌리기

바뀐 내용에 맞는 리뷰어만 고른다. 고른 리뷰어와 이유를 사용자에게 한 줄로 알리고 동시에 돌린다. 넘길 것: 이슈 번호, "`origin/develop...HEAD`와 커밋하지 않은 변경을 검사해 줘".

| 조건 | 리뷰어 |
| --- | --- |
| `consistency` 라벨, 또는 `backend/`에서 `@Modifying`·`@Query`·`@Transactional`·`event/`·`status`가 바뀜 | `consistency-reviewer` |
| Controller·DTO(`dto/`)·`frontend/src/api/`가 바뀜, 또는 backend와 frontend가 함께 바뀜 | `api-contract-checker` |
| `frontend/src/views/`·`components/`·`styles/`가 바뀜 | `ui-reviewer` |

해당하는 리뷰어가 없으면 이 단계를 건너뛰고 그렇다고 알린다. 사용자가 "리뷰 빼고 올려 줘"라고 하면 건너뛰고 PR 본문에 "리뷰 에이전트: 생략 (사용자 요청)"이라고 쓴다.

결과 처리
- **차단**이 하나라도 있으면 PR을 만들지 않는다. 차단 내용을 사용자에게 보여 주고, 리뷰어의 "다른 영역 요청"대로 `backend`·`frontend`·`concurrency-tester`에게 수정을 맡길지 묻는다. 고친 뒤 1단계 검사와 **그 리뷰어만** 다시 돌린다.
- **확인 필요·참고**는 PR을 막지 않는다. 사용자에게 보여 주고 PR 본문에 요약해 남긴다.
- 리뷰어 판단이 틀렸다고 사용자가 말하면 따르고, 이유를 PR 본문에 남긴다.

## 3. 커밋과 push

- 아직 커밋하지 않은 변경이 있으면 사용자에게 보여 주고 커밋한다. 메시지는 PR 제목 형식을 따르고, `.work/<번호>/log.md`에도 기록을 추가한다 (형식은 `AGENTS.md` "작업 기록").
- `.env`, 키, 빌드 결과물(`build/`, `dist/`, `node_modules/`)이 들어가 있으면 멈추고 알린다.
- push: `git push -u origin <브랜치>`

## 4. 작업 기록 보여 주고 "왜 이렇게 했는지" 묻기

1. `.work/<번호>/plan.md`, `.work/<번호>/log.md`, 이 브랜치에서 추가한 `adr/` 파일을 읽는다. 없는 파일은 없다고 알리고 있는 것만 쓴다. 기록이 하나도 없으면 2번의 근거 목록은 건너뛰고 질문만 한다. 기억이나 diff로 이유를 추측해 채우지 않는다.
2. PR을 설명할 때 쓸 **근거를 3~5줄**로 보여 준다. 줄마다 출처를 붙이고, 완성된 답이 아니라 사실만 적는다.
   ```
   - 선택: HOLD 생성은 조건부 UPDATE (adr/44-hold-conditional-update.md)
   - 버린 방법: 비관적 락 — 대기 시간 때문 (log.md)
   - 계획과 달라진 점: 한도 검사를 Service로 옮김 (log.md)
   ```
3. "이걸 보고 왜 이렇게 했는지 직접 써 주세요. 나중에 쓰려면 비워 두고 올릴게요."라고 **한 번만** 묻는다.
   - 사용자가 쓰면 맞춤법과 줄바꿈만 다듬어 옮긴다. 내용을 덧붙이지 않는다.
   - 나중에 쓰겠다고 하거나 답이 없으면 비워 둔다. **PR 생성을 막지 않는다.**
   - 근거 목록이나 AI가 쓴 문장을 그대로 넣어 달라고 하면, 직접 쓰는 칸이라고 알리고 비워 둔다 (CONTRIBUTING.md 5번).

## 5. PR 제목과 본문

- **제목**: `{type}({scope}): {한국어 설명}` — 보통 이슈 제목과 같다. scope는 `reservation` `waitlist` `payment` `slot` `facility` `user` `notification` `favorite` `outbox` `metric` `global` `landing` `fe` `infra` `docs` `ci` 중 하나. CI(`pr-title`)가 이 형식을 검사한다.
- **본문**: `.github/pull_request_template.md`를 그대로 채운다.
  - 첫 줄 `Closes #<번호>`
  - **변경 요약**: 무엇을 바꿨는지 2~4줄
  - **왜 이렇게 했는지**: 4단계에서 사용자가 쓴 내용. 없으면 `<!-- 작성자가 직접 써 주세요 -->`만 남긴다. AI가 대신 쓰지 않는다 (CONTRIBUTING.md 5번).
  - **테스트**: 1단계에서 실제로 돌린 명령과 결과. 마지막 줄에 리뷰 에이전트 결과를 한 줄씩 (예: `consistency-reviewer: 차단 0 · 확인 필요 1 (만료 Scheduler 트랜잭션 경계 — 이유)`)
  - **정합성 체크**: 해당하는 항목만 체크하고, 근거가 된 코드 위치를 한 줄씩
  - **기준 문서**: `docs/`를 바꿨는지, 이 PR에서 추가하거나 따른 ADR
  - **가정한 것**: 이슈·문서에 없어서 정한 것, 에이전트 보고서의 "가정한 것", `log.md`의 "계획과 달라진 점", 미룬 "다른 영역 요청"
  - **AI 사용 범위**: 어떤 에이전트가 무엇을 했는지와 사람이 직접 한 일

## 6. PR 만들기

```bash
gh pr create --base develop --title "<제목>" --body-file <본문 파일>
```

- 이슈의 라벨을 PR에도 붙인다: `gh pr edit <번호> --add-label <라벨>`
- 리뷰어는 CODEOWNERS로 자동 지정되니 따로 지정하지 않는다.
- `consistency` 라벨이 있거나 `docs/`를 바꿨으면 "이 PR은 리뷰를 받은 뒤 merge해야 해요 (셀프 merge 예외)"라고 알린다.

## 끝낼 때

PR 링크, 돌린 검사와 리뷰 결과를 알려 준다. "왜 이렇게 했는지"를 비워 뒀으면 merge 전에 채워야 한다는 점과 볼 파일(`.work/<번호>/`, ADR)도 알려 준다. merge는 하지 않는다. 나중에 CI가 실패하면 `ci-debugger`에 PR 번호를 넘겨 원인을 찾을 수 있다고 알려 준다.

`docs/`를 바꾼 PR이면 merge 뒤에 고칠 곳도 목록으로 알려 준다: 바뀐 내용과 본문이 달라지는 열린 이슈(번호와 바꿀 문장), 반영할 Notion 사본 페이지. 실제 수정은 merge된 뒤 사용자에게 확인받고 한다.
