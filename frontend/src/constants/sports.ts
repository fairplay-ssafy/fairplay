/**
 * 종목 칩 (Figma Design HOME b). label은 화면 문구, sport는 검색 쿼리 값(`space.sport`, docs/api-spec.md 4번).
 * "전체"는 종목으로 거르지 않으므로 sport가 없다.
 */
export interface SportChip {
  label: string
  sport?: string
}

export const SPORT_CHIPS: readonly SportChip[] = [
  { label: '전체' },
  { label: '테니스', sport: '테니스장' },
  { label: '풋살', sport: '풋살장' },
  { label: '배드민턴', sport: '배드민턴장' },
  { label: '수영', sport: '수영장' },
]
