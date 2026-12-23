# FairPlay Frontend

Vue 3 + TypeScript + Vite + Pinia + Vue Router + Tailwind CSS.

```bash
npm install
npm run dev          # http://localhost:5173, /api는 localhost:8080으로 프록시
npm run lint:check   # oxlint + ESLint (CI와 같음)
npm run format:check # Prettier (CI와 같음)
npm run build        # vue-tsc 타입 검사 + 빌드
```

## 지도 키

검색 지도는 카카오맵 JavaScript SDK를 쓴다. 키가 없거나 SDK를 불러오지 못하면 지도 없이 목록을 보여 준다.

1. [Kakao Developers](https://developers.kakao.com)에서 애플리케이션을 만들고 카카오맵 사용을 켠다.
2. JavaScript 키의 Web 사이트 도메인에 `http://localhost:5173`을 등록한다. 배포하면 그 주소도 등록한다.
3. `cp .env.example .env.local` 후 `VITE_KAKAO_MAP_KEY`에 JavaScript 키를 넣고 개발 서버를 다시 켠다. 배포 빌드는 빌드할 때의 값이 들어간다.

규칙은 [frontend/AGENTS.md](./AGENTS.md)를 따른다.
