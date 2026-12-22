import { http, unwrap } from './client'
import type { ApiResponse, NotificationListResponse } from './types'

export function getMyNotifications(
  after: number | undefined,
  signal: AbortSignal,
): Promise<NotificationListResponse> {
  return unwrap(
    http.get<ApiResponse<NotificationListResponse>>('/me/notifications', {
      params: { after },
      signal,
    }),
  )
}

/** 읽음 API는 204로 응답한다. */
export async function markNotificationRead(
  notificationId: number,
  signal: AbortSignal,
): Promise<void> {
  await http.patch(`/notifications/${notificationId}/read`, undefined, { signal })
}

export async function markAllNotificationsRead(signal: AbortSignal): Promise<void> {
  await http.patch('/me/notifications/read-all', undefined, { signal })
}
