/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 카카오맵 JavaScript 키. 없으면 검색 화면은 지도 없이 목록을 보여 준다 */
  readonly VITE_KAKAO_MAP_KEY?: string
}
