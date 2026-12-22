import { toValue, type MaybeRefOrGetter } from 'vue'
import { useRouter } from 'vue-router'

import { useAuthStore } from '@/stores/useAuthStore'

/**
 * 뒤로 버튼 동작. 앱 안에 이전 화면이 있으면 뒤로, 없으면(딥링크로 바로 들어옴) fallback으로 바꾼다.
 * NavHeader와 검색창(SearchBar)이 함께 쓴다.
 */
export function useGoBack(fallback: MaybeRefOrGetter<string>): () => void {
  const router = useRouter()
  const auth = useAuthStore()

  return () => {
    // vue-router가 history.state.back에 앱 안의 이전 경로를 적어 둔다
    const back: unknown = window.history.state?.back
    // 로그인한 뒤 로그인·회원가입 화면으로 돌아가면 가드가 이 화면으로 다시 보내 빠져나갈 수 없다
    const isBlocked =
      typeof back === 'string' &&
      auth.status === 'signedIn' &&
      router.resolve(back).meta.access === 'guest'

    if (back && !isBlocked) router.back()
    else void router.replace(toValue(fallback))
  }
}
