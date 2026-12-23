const SDK_URL = 'https://dapi.kakao.com/v2/maps/sdk.js'
/** 이 시간 안에 준비되지 않으면 지도를 쓰지 않는다 */
const LOAD_TIMEOUT_MS = 10_000

export type KakaoMaps = typeof kakao.maps

let loading: Promise<KakaoMaps | null> | null = null

export function hasKakaoMapKey(): boolean {
  return Boolean(import.meta.env.VITE_KAKAO_MAP_KEY)
}

function load(key: string): Promise<KakaoMaps | null> {
  return new Promise((resolve) => {
    let script: HTMLScriptElement | null = null
    const timer = window.setTimeout(fail, LOAD_TIMEOUT_MS)

    function fail(): void {
      window.clearTimeout(timer)
      script?.remove()
      resolve(null)
    }

    function initialize(): void {
      const maps = window.kakao?.maps
      if (!maps) return fail()
      maps.load(() => {
        window.clearTimeout(timer)
        resolve(maps)
      })
    }

    if (window.kakao?.maps) return initialize()
    script = document.createElement('script')
    script.src = `${SDK_URL}?appkey=${encodeURIComponent(key)}&autoload=false`
    script.async = true
    script.onload = initialize
    script.onerror = fail
    document.head.append(script)
  })
}

/** SDK를 한 번만 불러온다. 키가 없거나 실패하면 null이고, 실패한 뒤에 다시 부르면 다시 시도한다 */
export function loadKakaoMaps(): Promise<KakaoMaps | null> {
  const key = import.meta.env.VITE_KAKAO_MAP_KEY
  if (!key) return Promise.resolve(null)
  loading ??= load(key).then((maps) => {
    if (!maps) loading = null
    return maps
  })
  return loading
}
