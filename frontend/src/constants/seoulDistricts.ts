/**
 * 서울 25개 자치구와 지도에 구 전체를 보여 줄 표시 범위 (docs/api-spec.md 4번 "검색 지도 포커스").
 *
 * 출처: 국토지리정보원 연속수치지형도 행정경계(시군구).
 * V-World 공간정보 다운로드 데이터셋 "행정경계(시군구)" 파일 N3A_G0100000 (V-World 갱신일 2026-09-21).
 * 이용 조건: CC BY (출처 표시).
 * 산출 방법: BJCD가 11로 시작하는 25개 구 다각형의 모든 꼭짓점을 EPSG:5179 → EPSG:4326(WGS84)로 변환해
 * 위도·경도의 최소·최대를 소수 5자리로 반올림했다 (2026-12-23 산출). 경계선 자체는 넣지 않는다.
 */

/** [위도, 경도] */
export type LatLngTuple = readonly [lat: number, lng: number]

/** 남서(sw)·북동(ne) 꼭짓점으로 나타낸 표시 범위 */
export interface DistrictBounds {
  sw: LatLngTuple
  ne: LatLngTuple
}

export interface SeoulDistrict {
  /** 정식 이름 (`강남구`) */
  name: string
  bounds: DistrictBounds
}

export const SEOUL_DISTRICTS: readonly SeoulDistrict[] = [
  { name: '종로구', bounds: { sw: [37.56549, 126.94416], ne: [37.6388, 127.02342] } },
  { name: '중구', bounds: { sw: [37.53998, 126.96154], ne: [37.57202, 127.0268] } },
  { name: '용산구', bounds: { sw: [37.50459, 126.94458], ne: [37.55566, 127.01726] } },
  { name: '성동구', bounds: { sw: [37.52833, 127.00815], ne: [37.57302, 127.07374] } },
  { name: '광진구', bounds: { sw: [37.52251, 127.05622], ne: [37.57376, 127.11532] } },
  { name: '동대문구', bounds: { sw: [37.55996, 127.02314], ne: [37.61034, 127.0782] } },
  { name: '중랑구', bounds: { sw: [37.5697, 127.06942], ne: [37.62105, 127.11848] } },
  { name: '성북구', bounds: { sw: [37.57752, 126.97468], ne: [37.63828, 127.07171] } },
  { name: '강북구', bounds: { sw: [37.60898, 126.97957], ne: [37.68509, 127.04974] } },
  { name: '도봉구', bounds: { sw: [37.63047, 127.00762], ne: [37.70568, 127.05593] } },
  { name: '노원구', bounds: { sw: [37.61427, 127.04166], ne: [37.69953, 127.11255] } },
  { name: '은평구', bounds: { sw: [37.57599, 126.8819], ne: [37.65922, 126.96333] } },
  { name: '서대문구', bounds: { sw: [37.5551, 126.90183], ne: [37.61061, 126.96946] } },
  { name: '마포구', bounds: { sw: [37.53377, 126.84174], ne: [37.59079, 126.96389] } },
  { name: '양천구', bounds: { sw: [37.50282, 126.8216], ne: [37.55124, 126.89073] } },
  { name: '강서구', bounds: { sw: [37.52649, 126.76448], ne: [37.61738, 126.88079] } },
  { name: '구로구', bounds: { sw: [37.47319, 126.81297], ne: [37.51816, 126.9032] } },
  { name: '금천구', bounds: { sw: [37.43348, 126.87176], ne: [37.48665, 126.9287] } },
  { name: '영등포구', bounds: { sw: [37.485, 126.87793], ne: [37.55626, 126.94989] } },
  { name: '동작구', bounds: { sw: [37.47346, 126.9032], ne: [37.51761, 126.98539] } },
  { name: '관악구', bounds: { sw: [37.4357, 126.89894], ne: [37.49507, 126.99264] } },
  { name: '서초구', bounds: { sw: [37.4283, 126.97985], ne: [37.52559, 127.09578] } },
  { name: '강남구', bounds: { sw: [37.45612, 127.00859], ne: [37.53583, 127.12421] } },
  { name: '송파구', bounds: { sw: [37.46652, 127.06752], ne: [37.54317, 127.16149] } },
  { name: '강동구', bounds: { sw: [37.51689, 127.10924], ne: [37.5812, 127.18379] } },
]

/** 한 글자 약칭(`중`)은 인식하지 않는다 */
const MIN_SHORT_NAME_LENGTH = 2

/** 정식 이름과 `구`를 뺀 약칭 → 자치구. 백엔드 SeoulDistricts.normalize와 같은 규칙이다 */
const DISTRICT_BY_WORD: ReadonlyMap<string, SeoulDistrict> = new Map(
  SEOUL_DISTRICTS.flatMap((district) => {
    const shortName = district.name.slice(0, -1)
    const entries: [string, SeoulDistrict][] = [[district.name, district]]
    if (shortName.length >= MIN_SHORT_NAME_LENGTH) entries.push([shortName, district])
    return entries
  }),
)

/**
 * 검색어에서 지도에 보여 줄 자치구를 찾는다. 앞뒤 공백을 지우고 공백으로 나눈 단어 전체가
 * 정식 이름이거나 두 글자 이상 약칭일 때만 그 구로 본다 (`강서체육센터`·`강남구청`은 아니다).
 * 서로 다른 구가 정확히 하나일 때만 돌려주고, 없거나 둘 이상이면 null이다.
 */
export function findFocusDistrict(q: string): SeoulDistrict | null {
  const found = new Set<SeoulDistrict>()
  for (const word of q.trim().split(/\s+/u)) {
    const district = DISTRICT_BY_WORD.get(word)
    if (district) found.add(district)
  }
  if (found.size !== 1) return null
  const [district] = found
  return district ?? null
}
