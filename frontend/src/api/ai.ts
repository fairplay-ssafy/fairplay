import { http, unwrap } from './client'
import type { AiChatRequest, AiChatResponse, ApiResponse } from './types'

/** 서버가 LLM(15초)·지역 검색을 차례로 부를 수 있어 공통 timeout(10초)보다 늘린다 */
const AI_CHAT_TIMEOUT_MS = 45_000

/** POST /api/ai/chat — 대화로 시설 찾기·이용 규정 확인. 로그인 필요, message는 앞뒤 공백을 뺀 1~200자 */
export function chatWithAi(request: AiChatRequest): Promise<AiChatResponse> {
  return unwrap(
    http.post<ApiResponse<AiChatResponse>>('/ai/chat', request, { timeout: AI_CHAT_TIMEOUT_MS }),
  )
}
