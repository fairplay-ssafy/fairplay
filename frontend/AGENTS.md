# frontend — AI 작업 가이드

루트 `AGENTS.md`의 규칙에 더해 아래를 따른다. 화면 문구·배치는 Figma Design이 기준이다 (이슈 본문에 옮겨 적는다). 이슈 본문의 문구가 Design과 다르면 Design을 따르고 다른 점을 알린다. 화면 목록과 예외는 `docs/requirements.md` 7번에 있다.

## 디렉터리

```
src/
├── api/            client.ts(axios 인스턴스 1개), 도메인별 호출 함수(reservation.ts …), types.ts
├── components/
│   ├── common/     Figma 공통 컴포넌트: AppButton, StatusBadge, TimerChip, QueueBadge, SlotCard, NotificationItem, ConfirmModal, BottomSheet, EmptyState, AppToast …
│   └── {domain}/   한 화면군에서만 쓰는 컴포넌트
├── views/          라우트 단위 화면: ReservationDetailView.vue (dev/는 개발 서버에서만 여는 화면)
├── stores/         Pinia: useAuthStore, useNotificationStore, useToastStore
├── composables/    useCountdown, usePolling
├── router/
├── constants/      statusLabels.ts (상태값 → 화면 문구)
├── utils/          format.ts (날짜·금액 표시 함수. 표시만 하고 시각 비교는 하지 않는다)
└── styles/         tokens.css (--fp-* 디자인 토큰), typography.css (type-* 글자 클래스), main.css
```

## 이름

| 대상 | 규칙 | 예 |
| --- | --- | --- |
| 컴포넌트 | PascalCase, 두 단어 이상, Figma 컴포넌트 이름 그대로 (한 단어면 `App`을 붙인다: Button → `AppButton`) | `TimerChip.vue` |
| 화면 | `{이름}View.vue` | `WaitlistView.vue` |
| composable | `use{이름}.ts` | `useCountdown.ts` |
| store | `use{이름}Store` | `useAuthStore` |
| API 함수 | 동사 + 대상 | `createReservation`, `getMyWaitlists` |
| 타입 | PascalCase, 필드는 API 명세 그대로 | `ReservationResponse` |

## 규칙

- 모든 컴포넌트는 `<script setup lang="ts">`. Options API를 쓰지 않는다.
- API 호출은 `src/api`의 함수로만 한다. 컴포넌트·store에서 axios를 직접 import하지 않는다.
- 모든 응답은 `ApiResponse<T>`이고, api 함수는 `unwrap()`으로 `data`를 꺼내 `T`를 반환한다.
- 실패는 `ApiError`로 온다. 화면에는 `error.message`를 그대로 보여 주고, 분기는 `error.code`로만 한다. 프론트에서 오류 문구를 새로 만들지 않는다.
- 라우트는 기본이 로그인 필요다. 로그인 없이 볼 수 있는 화면만 `meta.access: 'public'`, 로그인·회원가입은 `'guest'`로 적는다. 하단 탭바는 `meta.tab`이 있는 화면에만 나오고, 헤더(`AppHeader`·`NavHeader`)는 각 View가 넣는다.
- 공개 화면에서 `/api/me/**`는 `useAuthStore`의 `status`가 `signedIn`일 때만 부른다. 비로그인으로 부르면 401을 받아 로그인 화면으로 이동한다.
- 로그인에 성공하면 `markSignedIn(user)` 후 `router.replace(toSafeRedirect(router, route.query.redirect))`로 이동한다. `redirect` 값을 검사 없이 쓰지 않는다.
- 상태값(`HELD` 등)을 화면 문구로 바꾸는 일은 `constants/statusLabels.ts`에서만 한다.
- 남은 시간은 `useCountdown`(X-Server-Time 보정)으로 보여 준다. 0이 되면 `onExpire`에서 서버 상태를 다시 조회하고, 만료 판단은 서버 응답을 따른다. 0초 뒤에도 `HELD`로 올 수 있으므로 그 뒤의 재조회는 `usePolling`이 맡는다.
- `useCountdown`에는 결제 기한이 살아 있는 항목(예약 `HELD`, 대기 `OFFERED`)만 `expiresAt`을 넘기고 아니면 `null`을 넘긴다. 확정 예약에도 `expiresAt`이 있어 그대로 넘기면 `onExpire`가 불린다. `onExpire`는 시각 보정으로 남은 시간이 다시 늘면 같은 기한에 또 불릴 수 있으므로 여러 번 불려도 되는 조회만 넣는다.
- 예약 하나에 `useCountdown`은 하나만 돌리고, 그 `remainingMs`를 `TimerChip`과 큰 타이머에 함께 넘긴다. `TimerChip`은 예약 정보가 온 뒤에만 그린다 (그 전에는 0이라 "결제 기한 만료"로 보인다).
- 색·간격·모서리는 `var(--fp-*)` 토큰만 쓴다. hex 값을 컴포넌트에 직접 쓰지 않는다. 360px 모바일 기준으로 만든다.
- 글자는 `type-*` 클래스(`type-title-m`, `type-body-s` …), 색·간격·모서리는 변수 축약 문법(`bg-(--fp-bg-default)`, `p-(--fp-space-20)`, `rounded-(--fp-radius-md)`)으로 쓴다. Tailwind 기본 색·간격·모서리·글자 크기 클래스(`bg-gray-100`, `p-4`, `rounded-lg`, `text-sm`)는 쓰지 않는다. `type-*`에 `font-bold`·`leading-*`·`tracking-*`를 덧붙여도 적용되지 않으므로 맞는 `type-*`를 고른다.
- 토큰에 없는 값은 새 토큰을 만들지 않고 가까운 토큰을 쓴다.
- `--fp-text-tertiary`는 대비가 낮으므로(흰 바탕에서 2.26:1) 읽어야 하는 내용에 쓰지 않는다.
- 주기 조회는 `usePolling(fn, intervalMs, { enabled })`으로만 한다. 기본 10초는 `POLLING_INTERVAL_MS`를 쓴다. 첫 조회와 탭 복귀 시 즉시 재조회도 여기서 하므로 `onMounted`나 `visibilitychange`에서 또 부르지 않는다. 탭이 숨겨진 동안에는 멈춘다.
- `enabled`가 거짓인 동안에는 `refresh()`와 탭 복귀에도 조회하지 않고, 마지막 `data`는 지우지 않는다. 처음부터 거짓이면 `data`와 `error`가 모두 `null`이므로 이를 로딩으로 보지 않는다. 다른 사용자의 값이 보이면 안 되는 화면은 `signedIn`일 때만 그리고, 사용자가 바뀌면 `userId`를 `:key`로 써서 새로 만든다.
- `enabled`에서 같은 `usePolling`이 돌려준 `data`를 읽지 않는다(선언 전이라 타입 오류가 나고 실행 중에도 실패한다). 결과에 따라 멈출 때는 `const isPending = ref(true)`를 넘기고 `watch(data, …)`에서 바꾼다.
- 공개 화면과 `AppLayout`에서 `/api/me/**`를 polling하면 `enabled`에 `signedIn` 조건을 넣는다.
- 상태를 바꾸는 요청이 성공하면 `usePolling`의 `refresh()`를 부른다. 라우트 값만 바뀌면 화면이 재사용되므로(`/pay/:reservationId`) 이때도 `refresh()`를 부르거나 `:key`로 새로 만든다. `enabled`가 꺼질 수 있는 화면은 `refresh()`가 조회하지 않으므로 `:key`로 새로 만든다.
- polling 실패로 토스트를 띄우지 않는다. `data`가 없을 때만 `error.message`를 보여 준다.
- `usePolling`은 컴포넌트 `setup`에서만 부른다. store 안에서 부르면 store를 처음 쓴 화면이 사라질 때 멈춘다. 여러 화면이 함께 쓰는 값은 `AppLayout`에서 polling하고 store에 넣는다. `KeepAlive`는 지원하지 않으므로 쓰게 되면 `usePolling`부터 고친다.
- 글자가 있는 동작 버튼(CTA·카드 버튼)은 `AppButton`을 쓴다. 아이콘 버튼·칩·탭은 `<button>`으로 만든다. Primary는 한 화면에 1개, Large는 하단 CTA, Medium은 카드 안에 쓴다. `class`로는 폭과 바깥 여백만 준다 (`w-full`, `flex-1`). 위치 고정은 감싸는 요소에 준다.
- 요청 중에는 버튼을 비활성화한다 (중복 클릭 방지). `AppButton`에 `:loading`을 넘기면 된다. 다른 화면으로 가는 버튼은 클릭 핸들러 대신 `to`를 쓴다.
- 토스트는 `useToastStore()`의 `success(message)`·`error(message)`로 띄운다. 자동으로 뜨지 않으므로 화면이 `error.message`를 넘긴다. `AppToast`는 `App.vue`에만 둔다. 401 `UNAUTHORIZED`는 로그인 화면으로 이동하므로 토스트를 띄우지 않는다.
- 되돌릴 수 없는 동작은 `ConfirmModal`로 확인받는다. 확인을 눌러도 스스로 닫히지 않는다. 요청 중에는 `:loading`을 넘기고, 성공하면 화면이 `open`을 끄고, 실패하면 열어 둔 채 오류 토스트를 띄운다.
- 바텀시트는 `BottomSheet`를 쓴다. 버튼은 `#actions`에 `AppButton class="w-full"`로 넣고, 요청 중에는 시트와 버튼에 모두 `:loading`을 넘긴다. 토스트가 시트 버튼을 가리므로 시트를 닫고 토스트를 띄운다. 다시 시도할 수 있는 오류(500·네트워크·`INVALID_INPUT`)는 시트를 열어 둔 채 버튼 위에 `role="alert"`로 서버 `message`를 보여 주고, 다시 보내도 결과가 같은 오류(409, 403·404)는 시트를 닫고 토스트를 띄운 뒤 다시 조회한다 (예: `PaymentView`의 테스트 결제창).
- 새 모달·시트는 `OverlayBase` 위에 만든다. 배경 `inert`, Esc, 포커스, 스크롤 잠금을 여기서만 다룬다 (`adr/17-custom-overlay.md`). 화면에서 `OverlayBase`를 직접 쓰지 않는다.
- 닫은 뒤 누른 버튼이 사라지면(목록 카드 취소 등) 포커스가 돌아갈 곳이 없으므로 화면이 포커스 위치를 정한다.
- `components/common/`에 컴포넌트를 추가하면 `/dev/components`(`views/dev/ComponentPreviewView.vue`)에도 변형을 넣는다.
- `any` 금지, `// @ts-ignore` 금지.

## 명령어

```bash
npm run dev           # http://localhost:5173 (/api → localhost:8080 프록시)
npm run lint:check    # oxlint + ESLint
npm run format        # Prettier 적용
npm run format:check
npm run build         # vue-tsc 타입 검사 + 빌드
```
