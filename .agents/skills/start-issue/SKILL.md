---
name: start-issue
description: FairPlay 레포에서 GitHub 이슈 작업을 시작할 때 쓴다. "#12 시작", "12번 이슈 처리해 줘", "start-issue 12"처럼 이슈 번호와 함께 작업 시작을 요청받으면 사용한다. 이슈를 읽고, develop에서 컨벤션에 맞는 브랜치를 만들고, 관련 기준 문서를 요약한 뒤 구현 계획을 사용자에게 확인받는다. 이미 작업 브랜치에서 구현 중이거나 PR을 만들 때는 쓰지 않는다 (PR은 open-pr).
---

# start-issue — 이슈 작업 시작

이슈 번호를 받아 **구현 전 준비까지만** 한다. 코드는 사용자가 계획을 확인한 뒤에 쓴다.

## 0. 확인

- 이슈 번호가 없으면 물어본다.
- `gh auth status`가 실패하면 멈추고 "`gh auth login`이 필요해요"라고 알린다.
- `git status --porcelain`에 커밋하지 않은 변경이 있으면 멈추고 어떻게 할지(커밋, stash, 버리기) 사용자에게 묻는다. 직접 stash하거나 버리지 않는다.

## 1. 이슈 읽기

```bash
gh issue view <번호> --comments
```

다음을 뽑아 둔다.
- 제목의 `{type}({scope})` — 브랜치 type을 정하는 데 쓴다
- 라벨 (`feature` `bug` `task` `refactor` `test` `docs-change` / `backend` `frontend` / `Must` `Should` / `consistency`)
- **완료 조건** 체크리스트
- 관련 요구사항 ID, API 경로, 테이블, "이번에 하지 않는 것"

이슈가 닫혀 있거나, 완료 조건이 비어 있으면 멈추고 사용자에게 알린다.

## 2. 브랜치 만들기

```bash
git fetch origin develop
git switch -c {type}/{번호}-{짧은-설명} origin/develop
```

- `type`: 이슈 제목의 type (`feat` `fix` `refactor` `test` `docs` `chore`). 없으면 라벨로 정한다 (`feature`→feat, `bug`→fix, `task`→chore, `refactor`→refactor, `test`→test, `docs-change`→docs).
- `짧은-설명`: 영어 소문자와 하이픈 2~4단어 (예: `reservation-hold`, `offer-expire-race`).
- 같은 이름의 브랜치가 이미 있으면 새로 만들지 않고 사용자에게 알린다.

## 3. 기준 문서 읽기

이슈에 필요한 부분만 읽는다. 문서 전체를 요약하지 않는다.

| 이슈에 이것이 있으면 | 읽을 곳 |
| --- | --- |
| API 경로 | `docs/api-spec.md`의 해당 API, `10. 오류 코드` |
| 테이블·상태값 | `docs/schema.sql`의 해당 테이블, `docs/erd.md`의 상태 흐름·쿼리 패턴 |
| 이벤트·Outbox·Inbox | `docs/events.md` |
| 정책값(기한, 한도) | `docs/requirements.md` 3. 정책값 |
| `backend` 라벨 | `backend/AGENTS.md` |
| `frontend` 라벨 | `frontend/AGENTS.md` |
| `consistency` 라벨 | 루트 `AGENTS.md` "반드시 지킬 것", `docs/erd.md` 정합성 검사 쿼리 |

비슷한 기존 코드가 있으면 찾아서 경로를 적어 둔다 (같은 모양으로 만들기 위해).

## 4. 계획을 보여 주고 확인받기

아래 형식으로 짧게 정리해 사용자에게 보여 주고, **확인을 받은 뒤에** 구현을 시작한다.

```
브랜치: feat/12-reservation-hold (develop에서 생성)

완료 조건
- [ ] ...

만들거나 고칠 파일
- backend/.../ReservationService.java — ...

따를 규칙 (기준 문서)
- 조건부 UPDATE: docs/erd.md 주요 쿼리 패턴
- 오류 코드: SLOT_FULL, DAILY_LIMIT_EXCEEDED (docs/api-spec.md 10)

테스트 계획
- ...

문서에 없어서 정해야 할 것
- ... (없으면 "없음")
```

"문서에 없어서 정해야 할 것"에 테이블·컬럼·오류 코드·이벤트·API 경로를 새로 만드는 내용이 있으면 구현하지 말고 `docs-change` 이슈가 필요하다고 알린다.

## 끝낼 때

구현이 끝나면 사용자에게 `open-pr` 스킬로 PR을 만들 수 있다고 알린다.
