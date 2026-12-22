<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink, type RouteLocationRaw } from 'vue-router'

/**
 * to: 있으면 링크로 그린다. disabled·loading이면 이동하지 않게 비활성 button으로 바꾼다.
 * href: 앱 밖 주소(지도, tel: 등)면 <a>로 그린다. target·rel 같은 속성은 쓰는 쪽이 붙인다. to와 함께 주지 않는다.
 * 폭은 쓰는 쪽이 class로 준다 (w-full, flex-1)
 */
const {
  variant = 'primary',
  size = 'large',
  type = 'button',
  disabled = false,
  loading = false,
  to,
  href,
} = defineProps<{
  variant?: 'primary' | 'secondary' | 'ghost' | 'danger'
  size?: 'large' | 'medium'
  type?: 'button' | 'submit'
  disabled?: boolean
  loading?: boolean
  to?: RouteLocationRaw
  href?: string
}>()

const isInactive = computed(() => disabled || loading)

const sizeClass = computed(() =>
  size === 'large'
    ? 'type-body-l-strong min-h-[52px] px-(--fp-space-20)'
    : 'type-body-s-strong min-h-[40px] px-(--fp-space-16)',
)

const toneClass = computed(() => {
  // 로딩 중에는 disabled가 함께 와도 원래 색을 유지한다
  if (disabled && !loading) return 'bg-(--fp-bg-muted) text-(--fp-text-secondary)'
  if (variant === 'secondary') return 'bg-(--fp-brand-subtle) text-(--fp-brand-on-subtle)'
  // 누름 색 토큰이 없어 기본 색 그대로 둔다. feedback-danger는 흰 글자와 대비가 낮아 쓰지 않는다
  if (variant === 'danger') return 'bg-(--fp-text-danger) text-(--fp-text-inverse)'
  // 테두리를 안쪽 그림자로 그려 비활성(테두리 없음)과 크기가 같다
  if (variant === 'ghost')
    return 'bg-(--fp-bg-default) text-(--fp-text-primary) inset-ring inset-ring-(--fp-border-strong)'
  return loading
    ? 'bg-(--fp-brand-primary) text-(--fp-text-inverse)'
    : 'bg-(--fp-brand-primary) text-(--fp-text-inverse) active:bg-(--fp-brand-pressed)'
})

/** 로딩 중 클릭과 폼 제출(Enter 포함)을 막는다. capture라서 쓰는 쪽의 @click보다 먼저 실행된다 */
function blockWhileLoading(event: MouseEvent): void {
  if (!loading) return
  event.preventDefault()
  event.stopImmediatePropagation()
}
</script>

<template>
  <RouterLink v-if="to && !isInactive" :to="to" class="app-button" :class="[sizeClass, toneClass]">
    <slot />
  </RouterLink>
  <a
    v-else-if="href && !isInactive"
    :href="href"
    class="app-button"
    :class="[sizeClass, toneClass]"
  >
    <slot />
  </a>
  <!-- 로딩 중에 disabled를 걸면 키보드 포커스가 사라져서 aria-disabled로 알리고 클릭만 막는다 -->
  <button
    v-else
    :type="type"
    class="app-button"
    :class="[sizeClass, toneClass]"
    :disabled="disabled && !loading"
    :aria-disabled="loading || undefined"
    :aria-busy="loading || undefined"
    @click.capture="blockWhileLoading"
  >
    <!-- 로딩 중에도 글자를 자리에 두어 폭과 버튼 이름을 유지한다 -->
    <span :class="{ 'opacity-0': loading }"><slot /></span>
    <span
      v-if="loading"
      class="absolute inset-0 flex items-center justify-center"
      aria-hidden="true"
    >
      <span
        class="animate-spin rounded-(--fp-radius-full) border-2 border-current border-t-transparent motion-reduce:animate-none"
        :class="size === 'large' ? 'size-[20px]' : 'size-[16px]'"
      ></span>
    </span>
  </button>
</template>

<style scoped>
/* 글자가 길면 자르지 않고 줄을 바꾼다. 한 줄이면 높이는 min-height 그대로다 */
.app-button {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding-block: var(--fp-space-4);
  border-radius: var(--fp-radius-md);
  text-align: center;
  word-break: keep-all;
  overflow-wrap: break-word;
  cursor: pointer;
}

.app-button:disabled,
.app-button[aria-disabled='true'] {
  cursor: default;
}
</style>
