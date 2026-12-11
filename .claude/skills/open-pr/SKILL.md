---
name: open-pr
description: FairPlay 레포에서 작업 브랜치의 변경을 PR로 올릴 때 쓴다. "PR 올려 줘", "open-pr", "작업 끝났어 PR 만들어"처럼 요청받으면 사용한다. 변경 영역의 검사(빌드·테스트·린트)를 돌리고, 컨벤션에 맞는 PR 제목과 템플릿 본문을 채워 develop으로 PR을 만들고 이슈와 연결한다. main·develop 브랜치에서 호출되면 PR을 만들지 않고 멈춘다.
---

# open-pr — PR 만들기

## 0. 확인 (하나라도 걸리면 멈추고 알린다)

- 현재 브랜치: `git branch --show-current`. `main`·`develop`이면 멈춘다.
- 브랜치 이름이 `{type}/{번호}-{설명}` 형식이 아니면 이슈 번호를 사용자에게 묻는다.
- `gh auth status`가 실패하면 "`gh auth login`이 필요해요"라고 알린다.
- 이미 이 브랜치의 PR이 있으면 (`gh pr view --json url`) 새로 만들지 않고 링크를 알려 준다.

## 1. 검사 돌리기

`git diff --name-only origin/develop...HEAD`와 아직 커밋하지 않은 변경으로 바뀐 영역을 정하고, 해당하는 것만 돌린다.

| 바뀐 곳 | 명령 |
| --- | --- |
| `backend/` | `cd backend && ./gradlew spotlessApply build` (Docker 필요: Testcontainers) |
| `frontend/` | `cd frontend && npm run format && npm run lint:check && npm run build` |
| `scripts/harness/`, `.agents/skills/` | `node --test scripts/harness/guard.test.mjs`, `node scripts/harness/sync.mjs --check` |

- 실패하면 PR을 만들지 않는다. 원인을 고치고 다시 돌린다. **테스트를 지우거나 끄거나 린트 규칙을 바꿔서 통과시키지 않는다.**
- Docker가 없어 backend 테스트를 못 돌리면 그 사실을 PR 본문 "테스트"에 적고, CI 결과로 확인한다고 쓴다.

## 2. 커밋과 push

- 아직 커밋하지 않은 변경이 있으면 사용자에게 보여 주고 커밋한다. 메시지는 PR 제목 형식을 따른다.
- `.env`, 키, 빌드 결과물(`build/`, `dist/`, `node_modules/`)이 들어가 있으면 멈추고 알린다.
- push: `git push -u origin <브랜치>`

## 3. PR 제목과 본문

- **제목**: `{type}({scope}): {한국어 설명}` — 보통 이슈 제목과 같다. scope는 `reservation` `waitlist` `payment` `slot` `facility` `user` `notification` `favorite` `outbox` `metric` `fe` `infra` `docs` `ci` 중 하나. CI(`pr-title`)가 이 형식을 검사한다.
- **본문**: `.github/pull_request_template.md`를 그대로 채운다.
  - 첫 줄 `Closes #<번호>`
  - **변경 요약**: 무엇을 바꿨는지 2~4줄
  - **왜 이렇게 했는지**: 비워 두고 `<!-- 작성자가 직접 써 주세요 -->`만 남긴다. AI가 대신 쓰지 않는다 (CONTRIBUTING.md 5번). 사용자가 내용을 불러 주면 그대로 옮긴다.
  - **테스트**: 1단계에서 실제로 돌린 명령과 결과
  - **정합성 체크**: 해당하는 항목만 체크하고, 근거가 된 코드 위치를 한 줄씩
  - **기준 문서**: `docs/`를 바꿨는지
  - **가정한 것**: 이슈·문서에 없어서 정한 것
  - **AI 사용 범위**: 이번 작업에서 AI가 한 일과 사람이 직접 한 일

## 4. PR 만들기

```bash
gh pr create --base develop --title "<제목>" --body-file <본문 파일>
```

- 이슈의 라벨을 PR에도 붙인다: `gh pr edit <번호> --add-label <라벨>`
- 리뷰어는 CODEOWNERS로 자동 지정되니 따로 지정하지 않는다.
- `consistency` 라벨이 있거나 `docs/`를 바꿨으면 "이 PR은 리뷰를 받은 뒤 merge해야 해요 (셀프 merge 예외)"라고 알린다.

## 끝낼 때

PR 링크, 돌린 검사, "왜 이렇게 했는지"를 작성자가 채워야 한다는 점을 알려 준다. merge는 하지 않는다.
