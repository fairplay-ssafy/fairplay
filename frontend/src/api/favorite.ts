import { http, unwrap } from './client'
import type { ApiResponse, FacilityListResponse } from './types'

/** PUT /api/me/favorites/{facilityId} — 즐겨찾기 등록. 이미 등록돼 있어도 204라 꺼낼 data가 없다 */
export async function addFavorite(facilityId: number): Promise<void> {
  await http.put(`/me/favorites/${facilityId}`)
}

/** DELETE /api/me/favorites/{facilityId} — 즐겨찾기 해제. 이미 해제돼 있어도 204라 꺼낼 data가 없다 */
export async function removeFavorite(facilityId: number): Promise<void> {
  await http.delete(`/me/favorites/${facilityId}`)
}

/**
 * GET /api/facilities?favorite=true — 내 즐겨찾기 시설 (로그인 필요).
 * 공개 화면인 홈이 쓰므로 401이어도 로그인 화면으로 보내지 않는다 (adr/62)
 */
export function getFavoriteFacilities(): Promise<FacilityListResponse> {
  return unwrap(
    http.get<ApiResponse<FacilityListResponse>>('/facilities', {
      params: { favorite: true },
      skipUnauthorizedHandler: true,
    }),
  )
}
