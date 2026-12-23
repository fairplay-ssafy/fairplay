/** 서버가 앱 정책 문구를 답 끝에 붙일 때 쓰는 첫 문장 (backend RuleService의 cancelPolicyNotice) */
const POLICY_PREFIX = '위 내용은 시설 안내문 기준이에요.'

/** 목록 없이 이보다 긴 한 줄은 결론으로 키우지 않는다 */
const HEADLINE_MAX_LENGTH = 60

export interface RuleAnswerParts {
  headline: string
  bullets: string[]
  /** 결론·목록 모양이 아닌 답. 있으면 그대로 보여 준다 */
  plain: string | null
  policy: string | null
}

export function splitRuleAnswer(answer: string): RuleAnswerParts {
  const at = answer.lastIndexOf(POLICY_PREFIX)
  const body = (at < 0 ? answer : answer.slice(0, at)).trim()
  const policy = at < 0 ? null : answer.slice(at + POLICY_PREFIX.length).trim() || null

  const [first = '', ...rest] = body
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
  // 모델이 모양을 지키지 않아도 내용이 빠지지 않게 원문 그대로 보여 준다
  const isStructured =
    !first.startsWith('- ') &&
    rest.every((line) => line.startsWith('- ')) &&
    (rest.length > 0 || first.length <= HEADLINE_MAX_LENGTH)
  if (!isStructured) {
    return { headline: '', bullets: [], plain: body, policy }
  }
  return { headline: first, bullets: rest.map((line) => line.slice(2).trim()), plain: null, policy }
}
