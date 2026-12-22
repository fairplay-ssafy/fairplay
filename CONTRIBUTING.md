# 기여 가이드

사람용 작업 흐름이다. AI 도구용 규칙은 [`AGENTS.md`](./AGENTS.md)에 있고, 전체 컨벤션은 Notion 「개발 컨벤션 (Git · 코드 · AI)」에 있다.

## 1. 로컬 실행

필요한 것: JDK 21, Node 22.18 이상(또는 24), Docker.

```bash
cp .env.example .env
docker compose up -d                 # MySQL 8 (3306) · Kafka (9092)

cd backend && ./gradlew bootRun      # http://localhost:8080, Swagger: /swagger-ui.html
cd frontend && npm ci && npm run dev # http://localhost:5173
```

시연 데이터는 `demo` profile로 넣는다: `./gradlew bootRun --args='--spring.profiles.active=local,demo'` (`backend/`에서 실행). 시연 계정은 `minsu@demo.fairplay` 등이고, 비밀번호·공휴일은 `FAIRPLAY_DEMO_PASSWORD`·`FAIRPLAY_DEMO_HOLIDAYS`로 바꾼다. 시설 사진은 커밋하지 않으며 `cd frontend && npm run images:facility`로 받는다.

DB 스키마는 앱이 뜰 때 Flyway가 만든다 (`backend/src/main/resources/db/migration`).

Kafka 이미지가 바뀌면 `docker compose pull && docker compose up -d`로 다시 받는다. 예전 `.env`에 `KAFKA_JAVA_TOOL_OPTIONS` 줄이 있으면 지워도 된다 (Apple Silicon SIGILL 우회였고, 3.9.2부터 필요 없다).

## 2. 작업 흐름

```
이슈 만들기 → develop에서 브랜치 → 작업 → PR (base: develop) → 리뷰 요청 + CI 통과 → squash merge
```

1. **이슈**: 이슈 템플릿을 골라 만든다. 완료 조건을 체크리스트로 적는다. 이슈 1개 = PR 1개, 변경은 약 400줄 이내.
2. **브랜치**: `develop`에서 `{type}/{이슈번호}-{짧은-설명}`
   ```bash
   git switch develop && git pull
   git switch -c feat/12-reservation-hold
   ```
3. **커밋**: 브랜치 안 커밋은 자유롭게. 최종 기록은 PR 제목이다.
4. **PR**: 제목은 `{type}({scope}): {한국어 설명}`, 본문 첫 줄 `Closes #12`. 템플릿의 "왜 이렇게 했는지"는 작업 기록(`.work/{이슈번호}/`)과 ADR을 보고 직접 쓴다.
5. **merge**: CI 통과 후 작성자가 squash merge. 브랜치는 자동 삭제된다. 승인은 필수 설정이 아니지만 아래 [리뷰 약속](#4-리뷰-약속과-기준)을 지킨다.

| type | 쓰는 때 |
| --- | --- |
| `feat` | 새 기능 |
| `fix` | 버그 수정 |
| `refactor` | 동작 변화 없는 구조 개선 |
| `test` | 테스트 추가·수정 |
| `docs` | 문서 (`docs/`를 바꾸면 3명 모두 확인) |
| `chore` | 빌드·설정·의존성·CI |
| `release` | `develop` → `main` 릴리스 PR에서만 |

scope: `reservation` `waitlist` `payment` `slot` `facility` `user` `notification` `favorite` `outbox` `metric` `global`(공통 코드) `landing` `fe` `infra` `docs` `ci`(CI·하네스)

## 3. 브랜치와 릴리스

| 브랜치 | 역할 | 보호 |
| --- | --- | --- |
| `main` | 배포·시연용. 릴리스 PR로만 바뀜 | 직접 push·force push·삭제 금지, PR 필수, CI 통과 필수 |
| `develop` | 기본 브랜치. 모든 작업 PR의 대상 | 직접 push·force push·삭제 금지, PR 필수, CI 통과 필수 |

- 작업 → `develop`: **squash merge**
- `develop` → `main`: **merge commit** (squash하면 두 브랜치 이력이 갈라져 다음 릴리스에서 충돌이 난다)
- 릴리스 PR은 `release` 템플릿으로 만든다: PR을 만들 때 URL 끝에 `?template=release.md`를 붙이거나, 브랜치 비교 화면에서 `develop` → `main`을 고르고 템플릿 내용을 붙여 넣는다.
- 태그: D5 중간 점검 `v0.1.0`, D10 최종 시연 전 `v1.0.0`
- 긴급 수정은 hotfix 브랜치 없이 `develop`에서 고친 뒤 다시 릴리스 PR

## 4. 리뷰 약속과 기준

GitHub 설정상 승인 없이도 merge할 수 있다 (리뷰가 늦어져도 작업이 멈추지 않게). 대신 아래를 팀 약속으로 지킨다.

- PR을 올리면 팀원에게 리뷰를 요청한다. **반나절 안에 응답이 없으면 셀프 merge해도 된다.**
- 아래 두 경우는 셀프 merge하지 않고 **리뷰 1명 이상을 받은 뒤** merge한다.
  - `consistency` 라벨이 붙은 PR (조건부 UPDATE, 승계, 결제-만료 같은 정합성 코드)
  - `docs/`를 바꾸는 PR (3명 모두 확인)
- 셀프 merge한 PR도 팀원이 나중에 읽어 보고, 문제가 있으면 코멘트나 이슈로 남긴다.
- 릴리스 PR(`develop` → `main`)은 3명이 함께 확인한 뒤 merge한다.

리뷰어는 아래를 본다. 정합성 항목은 하나라도 어기면 merge하지 않고 수정을 요청한다.

- [ ] 완료 조건을 모두 만족하는가
- [ ] 정원·상태 변경이 조건부 UPDATE인가 (읽기-수정-쓰기 없음)
- [ ] 기한 판정이 DB `NOW(6)`인가
- [ ] 상태 변경과 `status_history`, `outbox`, 알림이 같은 트랜잭션인가
- [ ] 트랜잭션 안에서 Kafka·HTTP를 직접 호출하지 않는가
- [ ] 응답이 `ApiResponse`이고 오류 코드가 명세에 있는 것인가
- [ ] 정합성 코드에 Testcontainers 통합 테스트가 있는가
- [ ] 작성자가 "왜 이렇게 했는지"를 설명할 수 있는가

## 5. AI를 쓸 때

- AI에게 이슈 번호를 주고 시작한다. 예: "#12 이슈 처리해 줘". "예약 기능 만들어 줘"처럼 넓은 요청은 피한다.
- AI가 테이블·오류 코드·이벤트·API 경로를 새로 만들자고 하면 혼자 정하지 말고 팀 채널에 올린다. 결정되면 `docs/`부터 고친다.
- 코드 관련 설계 결정은 레포 [`adr/`](./adr/README.md)에 남긴다 (`write-adr`). 이쪽이 원본이고 Notion 기술 기록에 따로 옮기지 않는다. 2026-12-21 이전 결정과 코드가 아닌 결정은 Notion에 있다.
- PR의 "왜 이렇게 했는지"는 AI 답을 붙여 넣지 말고 직접 쓴다. 면접에서 설명해야 하는 부분이다. AI가 작업하며 남긴 계획·작업 내역은 참고 자료로 쓴다.
- AI가 테스트를 지우거나 끄려고 하면 멈추게 한다.

### 하네스 (Claude Code · Codex 공용)

레포에 AI 도구용 hook, 스킬, 역할별 에이전트가 들어 있다. **처음 준비, 쓰는 법, 막히는 것, 문제 해결은 [HARNESS.md](./HARNESS.md)에 있다.**

- 작업 시작: `start-issue 12` (pm 에이전트가 계획 → 확인 → backend·frontend 에이전트가 구현) → PR: `open-pr` (리뷰 에이전트 검사 후 PR)
- hook이 `main`·`develop` 직접 push, 테스트 삭제·비활성화, 기존 마이그레이션 수정, `.env` 작성, 에이전트의 범위 밖 수정을 막는다
- Codex는 처음 한 번 `/hooks`에서 이 레포의 hook을 신뢰해야 동작한다. 수정하는 에이전트는 한 번에 하나씩 돌린다

## 6. 비밀값

`.env`, 키 파일, DB 접속 정보는 커밋하지 않는다. 이 레포는 public이고, 한 번 커밋하면 지워도 이력에 남는다. 실수로 커밋했다면 바로 팀에 알리고 그 값을 폐기·교체한다.
