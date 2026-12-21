# FairPlay — AI 작업 가이드

취소된 자리가 대기자에게 순번대로, 정확히 한 번 넘어가는 공공 체육시설 예약 서비스.
핵심은 정합성이다: **초과 예약 0건, 중복 배정 0건, 누락 배정 0건, 늦은 결제 이중 확정 0건.**

이 파일은 Claude Code(`CLAUDE.md`가 불러옴)와 Codex가 읽는다. 하위 폴더의 `backend/AGENTS.md`, `frontend/AGENTS.md`에 영역별 규칙이 더 있다.

## 기준 문서 (코드보다 우선)

1. `docs/api-spec.md` — 경로, 요청·응답, 오류 코드
2. `docs/erd.md`, `docs/schema.sql` — 테이블, 상태값, 제약, 정합성 검사 쿼리
3. `docs/events.md` — 이벤트 타입, 토픽, payload
4. `docs/requirements.md` — 범위, 정책값, 기능 목록 (상세 동작은 이슈 본문)

문서와 코드가 다르면 문서를 따르고, 다른 점을 사용자에게 알린다.

코드 설계 결정과 이유는 `adr/`에 있다. 구현 전에 파일 이름을 훑어 관련 ADR을 읽고 따른다. 따르기 어려우면 멈추고 사용자에게 묻는다. ADR과 `docs/`가 다르면 `docs/`를 따른다.

## 구조

```
backend/   Spring Boot 3.5 · Java 21 · JPA · Kafka · Flyway (앱 1개, 스키마 1개)
frontend/  Vue 3 · TypeScript · Vite · Pinia · Tailwind
docs/      기준 문서
adr/       설계 결정 기록 (ADR)
.work/     이슈별 작업 기록 (로컬 전용, 커밋하지 않음)
docker-compose.yml  로컬 MySQL 8 · Kafka(KRaft)
```

## 명령어

```bash
cp .env.example .env && docker compose up -d          # 로컬 MySQL·Kafka
cd backend && ./gradlew spotlessApply build            # 포맷 + 빌드 + 테스트 (Docker 필요: Testcontainers)
cd frontend && npm ci && npm run lint:check && npm run format:check && npm run build
```

## 작업 순서

1. 이슈의 **완료 조건**과 관련 기준 문서를 먼저 읽는다. 이슈 작업을 시작할 때는 `start-issue` 스킬을, PR을 만들 때는 `open-pr` 스킬을 쓴다 (`.agents/skills`). 스킬은 역할별 에이전트(`.agents/agents`: pm, backend, frontend, 리뷰어)에게 일을 나눈다. 사용법은 `HARNESS.md`.
2. 비슷한 기존 코드를 찾아 같은 모양으로 만든다. 정합성 코드는 아래 레퍼런스를 따른다.
   - 조건부 UPDATE + 동시성 테스트: `backend/.../reservation/` (레퍼런스 구현 PR에서 추가)
   - Outbox → Kafka → Inbox: `backend/.../event/` (레퍼런스 구현 PR에서 추가)
   - 응답·오류 형식: `backend/.../global/response/ApiResponse.java`, `global/error/`
3. 변경은 이슈 범위 안에서만 한다. 관련 없는 리팩터링, 이름 변경, 포맷 변경을 하지 않는다.
4. 위 명령어가 모두 통과해야 완료다.

## 반드시 지킬 것

- 정원(`remaining`, `pending_assignment`)과 상태 전이는 **조건부 UPDATE**(`@Modifying @Query`)로만 바꾼다. 바뀐 행이 0이면 명세의 오류 코드를 던진다. 엔티티를 읽고 값을 바꿔 저장하는 방식(읽기-수정-쓰기)은 쓰지 않는다.
- 1인 한도·대기 3건 검사는 `users` 행을 `SELECT … FOR UPDATE`로 잠근 뒤 한다.
- 기한·만료 판정은 DB `NOW(6)`. Java `LocalDateTime.now()`로 기한을 비교하지 않는다.
- 상태를 바꾸면 같은 트랜잭션에서 `status_history`에 1행을 남긴다.
- 이벤트는 상태 변경과 같은 트랜잭션에서 `outbox`에 저장만 한다. `KafkaTemplate`은 `OutboxPoller`만 쓴다.
- Consumer는 처리 전에 `inbox`에 insert하고, 중복 키면 처리 없이 커밋한다.
- 응답은 컨트롤러에서 `return ApiResponse.ok(dto)`로 감싼다. DTO는 `record`, 엔티티는 반환하지 않는다.
- 오류는 `throw new BusinessException(ErrorCode.X)`. 새 오류 코드를 만들지 않는다.
- 프론트: API는 `src/api` 함수로만 부르고, `any`를 쓰지 않고, 오류 문구는 서버 `message`를 그대로 쓰고, 색은 `var(--fp-*)` 토큰만 쓴다.

## 작업 기록

작성자가 PR의 "왜 이렇게 했는지"를 직접 쓸 때 보는 자료다. 스킬 없이 이어서 작업할 때도 남긴다. 메인 대화만 쓰고, 에이전트는 보고서로 알린다.

- `.work/{이슈번호}/plan.md`: 사용자가 확인한 계획. `start-issue`가 저장한다. 나중에 계획이 바뀌어도 고치지 않고 `log.md`에 적는다.
- `.work/{이슈번호}/log.md`: 작업 브랜치에서 커밋할 때마다 끝에 추가한다. 이슈 번호는 브랜치 이름에서 읽는다. 해당하는 줄만 쓰고, 없으면 제목만 남긴다. diff로 알 수 있는 내용은 쓰지 않는다.
  ```markdown
  ## {커밋 제목}
  - 계획과 달라진 점: 무엇이, 왜
  - 막혔던 점 / 버린 방법: 무엇을, 왜
  ```
- 다른 방법을 검토한 끝에 내린, 나중에 이유를 물을 만한 결정이 나오면 ADR로 남길지 사용자에게 묻고 `write-adr` 스킬로 쓴다. 기준은 `adr/README.md`.
- 이유를 모르면 지어내지 않고 "이유 확인 필요"라고 쓴다. 비밀값은 쓰지 않는다.

## 멈추고 사용자에게 물어볼 것

- 테이블·컬럼·상태값, 오류 코드, 이벤트 타입, API 경로를 새로 만들거나 바꿔야 할 때 (기준 문서부터 바뀌어야 함)
- 새 의존성이 필요할 때 (이유와 함께 제안만 한다)
- 이슈의 완료 조건이 기준 문서와 맞지 않을 때

기준 문서를 바꿔야 하면 사용자에게 확인받고 `docs-change` 이슈를 등록한다. `.github/ISSUE_TEMPLATE/6-docs-change.yml`의 항목을 모두 채우고, 등록 전에 같은 내용의 이슈가 있는지와 `docs/`의 다른 곳에도 같은 내용이 있는지 확인한다.

## 하지 말 것

아래 중 일부는 hook(`scripts/harness/guard.mjs`)이 막는다. 막히면 우회하지 말고 이유를 사용자에게 알린다.


- 실패하는 테스트를 지우거나 `@Disabled`로 끄기, 린트·포맷 규칙 끄기
- 이미 merge된 Flyway 마이그레이션 파일 수정 (새 `V{n}__설명.sql`을 추가한다)
- `.env`, 키, 비밀번호 커밋
- `main`·`develop`에 직접 push, force push

## 끝낼 때 보고할 것

- 바꾼 파일과 이유, 따른 기준 문서의 규칙
- 문서에 없어서 가정한 것 (PR 본문 "가정한 것"에 옮길 수 있게)
- 실행한 테스트와 결과

## Git

- 브랜치: `develop`에서 `{type}/{이슈번호}-{짧은-설명}` (예: `feat/12-reservation-hold`). type = feat · fix · refactor · test · docs · chore
- PR 제목·커밋: `{type}({scope}): {한국어 설명}` (예: `feat(reservation): 조건부 UPDATE로 임시 예약 생성`)
- PR base는 `develop`, 본문 첫 줄 `Closes #12`, `.github/pull_request_template.md`를 채운다.
