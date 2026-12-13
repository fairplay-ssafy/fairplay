# FairPlay

취소된 자리가 대기자에게 **순번대로, 정확히 한 번** 넘어가는 공공 체육시설 예약 서비스.

- 결제 실패 한 번에 자리와 하루 예약 한도를 잃지 않도록 **임시 예약(HOLD)** 으로 자리를 지킨다.
- 확정 예약이 취소되면 **Outbox → Kafka → Inbox** 로 대기 1순위에게 자리를 넘긴다.
- 장애를 주입해도 초과 예약·중복 배정·누락 배정·늦은 결제 이중 확정이 0건임을 테스트와 지표로 보인다.

> SSAFY 16기 팀 프로젝트 (3인 · 2주)

## 기술 스택

| 영역 | 스택 |
| --- | --- |
| Backend | Java 21, Spring Boot 3.5, Spring Data JPA, Spring Kafka, Flyway |
| Data · Messaging | MySQL 8, Apache Kafka (KRaft) |
| Frontend | Vue 3, TypeScript, Vite, Pinia, Tailwind CSS |
| Test · CI | JUnit 5, Testcontainers, GitHub Actions |

## 시작하기

```bash
cp .env.example .env
docker compose up -d
cd backend && ./gradlew bootRun
cd frontend && npm ci && npm run dev
```

자세한 내용은 [CONTRIBUTING.md](./CONTRIBUTING.md). Apple Silicon Mac에서 Kafka가 뜨지 않으면 [CONTRIBUTING 1절](./CONTRIBUTING.md#1-로컬-실행)을 본다.

## 문서

| 문서 | 내용 |
| --- | --- |
| [docs/requirements.md](./docs/requirements.md) | 범위, 정책값, 기능 목록 |
| [docs/api-spec.md](./docs/api-spec.md) | API 명세, 오류 코드 |
| [docs/erd.md](./docs/erd.md) · [docs/schema.sql](./docs/schema.sql) | ERD, 상태 흐름, 정합성 검사 쿼리, DDL |
| [docs/events.md](./docs/events.md) | 이벤트·토픽·payload |
| [AGENTS.md](./AGENTS.md) | AI 도구(Claude Code, Codex) 작업 가이드 |
| [HARNESS.md](./HARNESS.md) | AI 하네스(hook·스킬) 준비와 사용법 |
