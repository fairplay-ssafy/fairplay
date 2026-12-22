import { readonly, shallowRef } from 'vue'

export interface Coordinates {
  lat: number
  lng: number
}

/** 좌표는 메모리에만 둔다 (저장소·주소에 남기지 않는다). 상세에서 돌아와도 바로 쓰도록 모듈에 둔다 */
const coordinates = shallowRef<Coordinates | null>(null)
let isRequesting = false

/** 위치를 기다리는 최대 시간 */
const TIMEOUT_MS = 10_000
/** 이 시간 안에 브라우저가 구해 둔 위치는 다시 쓴다 */
const MAXIMUM_AGE_MS = 60_000

/** 거부·실패·미지원이면 null로 남는다. 그때 거리 계산의 기본 좌표는 서버가 정한다 */
function requestLocation(): void {
  if (coordinates.value || isRequesting || !('geolocation' in navigator)) return
  isRequesting = true
  navigator.geolocation.getCurrentPosition(
    (position) => {
      isRequesting = false
      coordinates.value = { lat: position.coords.latitude, lng: position.coords.longitude }
    },
    () => {
      isRequesting = false
    },
    { timeout: TIMEOUT_MS, maximumAge: MAXIMUM_AGE_MS },
  )
}

export function useGeolocation() {
  return { coordinates: readonly(coordinates), requestLocation }
}
