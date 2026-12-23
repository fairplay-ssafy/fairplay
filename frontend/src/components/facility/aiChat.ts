import type { AiChatResponse, AiChatSearch, AiChatTurn } from '@/api/types'
import type { AiExchange } from '@/stores/useAiChatStore'
import { formatDateChip } from '@/utils/format'

/** 서버에 함께 보내는 직전 대화 수 (질문·답 3쌍 = 6줄, docs/api-spec.md) */
const HISTORY_EXCHANGES = 3
const HISTORY_CONTENT_MAX = 500

/** 검색 조건을 보여 주는 낱말들 */
export function searchLabels(search: AiChatSearch): string[] {
  const time =
    search.timeFrom || search.timeTo ? `${search.timeFrom ?? ''}~${search.timeTo ?? ''}` : null
  return [formatDateChip(search.date), search.place, search.sport, time].filter(
    (label): label is string => Boolean(label),
  )
}

/** 다음 질문이 조건을 이어받도록, 답에 검색 조건을 붙여 보낸다 */
function replyText(response: AiChatResponse): string {
  if (response.type === 'RULE' || !response.search) return response.message
  const { date, place, sport, timeFrom, timeTo } = response.search
  const conditions = [
    `날짜 ${date}`,
    place && `지역 ${place}`,
    sport && `종목 ${sport}`,
    timeFrom && `${timeFrom}부터`,
    timeTo && `${timeTo}까지`,
  ].filter(Boolean)
  return `${response.message} (검색 조건: ${conditions.join(', ')})`
}

export function toHistory(exchanges: readonly AiExchange[]): AiChatTurn[] {
  return exchanges
    .flatMap((exchange) =>
      exchange.response ? [{ question: exchange.question, response: exchange.response }] : [],
    )
    .slice(-HISTORY_EXCHANGES)
    .flatMap(({ question, response }): AiChatTurn[] => [
      { role: 'user', content: question },
      { role: 'assistant', content: replyText(response).slice(0, HISTORY_CONTENT_MAX) },
    ])
}
