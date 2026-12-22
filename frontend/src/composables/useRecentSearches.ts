import { readonly, ref } from 'vue'

/** 최근 검색어는 서버에 두지 않고 브라우저에만 둔다 (docs/api-spec.md 4번) */
const STORAGE_KEY = 'fairplay.recentSearches'
const MAX_COUNT = 10

/** 저장소를 못 쓰거나 값이 문자열 배열이 아니면 빈 목록이다 */
function read(): string[] {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '[]')
    if (!Array.isArray(value) || !value.every((item) => typeof item === 'string')) return []
    return value.slice(0, MAX_COUNT)
  } catch {
    return []
  }
}

// 검색창과 검색 첫 화면이 함께 쓴다
const terms = ref(read())

function save(next: string[]): void {
  terms.value = next
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(next))
  } catch {
    // 저장하지 못해도 검색은 계속한다. 목록은 새로고침 전까지만 남는다
  }
}

/** 최신이 앞이다. 앞뒤 공백을 빼고, 같은 검색어는 하나만 두며, 최대 10개다 */
function add(term: string): void {
  const value = term.trim()
  if (!value) return
  save([value, ...terms.value.filter((item) => item !== value)].slice(0, MAX_COUNT))
}

function clear(): void {
  save([])
}

export function useRecentSearches() {
  return { terms: readonly(terms), add, clear }
}
