/** 카카오맵 JavaScript SDK 중 이 앱이 쓰는 것만 선언한다. 런타임 객체는 utils/kakaoMap.ts가 불러온다 */
declare namespace kakao.maps {
  /** autoload=false로 불러온 SDK를 초기화한다 */
  function load(callback: () => void): void

  class LatLng {
    constructor(lat: number, lng: number)
  }

  class LatLngBounds {
    constructor()
    /** 남서(sw)·북동(ne) 꼭짓점으로 범위를 만든다 */
    constructor(sw: LatLng, ne: LatLng)
    extend(position: LatLng): void
  }

  class Map {
    constructor(container: HTMLElement, options: { center: LatLng; level: number })
    getCenter(): LatLng
    setCenter(position: LatLng): void
    panTo(position: LatLng): void
    /** 범위가 여백(px) 안쪽에 다 들어오게 중심과 확대 수준을 바꾼다 */
    setBounds(
      bounds: LatLngBounds,
      paddingTop?: number,
      paddingRight?: number,
      paddingBottom?: number,
      paddingLeft?: number,
    ): void
    getLevel(): number
    /** 작을수록 크게 보인다 */
    setLevel(level: number): void
    /** 지도 영역의 크기가 바뀐 뒤 다시 그린다 */
    relayout(): void
  }

  class CustomOverlay {
    constructor(options: {
      position: LatLng
      content: HTMLElement
      xAnchor?: number
      yAnchor?: number
      zIndex?: number
      clickable?: boolean
    })
    setMap(map: Map | null): void
    setPosition(position: LatLng): void
    setZIndex(zIndex: number): void
  }

  namespace event {
    function addListener(target: Map, type: 'dragstart', handler: () => void): void
    function removeListener(target: Map, type: 'dragstart', handler: () => void): void
  }
}

interface Window {
  /** SDK를 불러오기 전에는 없다 */
  kakao?: { maps: typeof kakao.maps }
}
