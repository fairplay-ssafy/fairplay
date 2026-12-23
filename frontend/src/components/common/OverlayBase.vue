<script lang="ts">
interface OverlayEntry {
  root: HTMLElement
  panel: HTMLElement
  /** 닫힐 때 포커스를 돌려줄 요소 (열기 직전에 포커스가 있던 곳) */
  returnFocusTo: Element | null
  requestClose: () => void
}

// 열린 오버레이 전체가 함께 쓴다. 마지막이 맨 위다.
// 인스턴스마다 inert·스크롤을 켜고 끄면 겹치거나 바로 바뀔 때 먼저 닫힌 쪽이 남은 쪽의 잠금을 푼다
const stack: OverlayEntry[] = []

/** 나타나고 사라지는 시간. 아래 style의 200ms와 같게 둔다 */
const TRANSITION_MS = 200

function syncPage(): void {
  const isAnyOpen = stack.length > 0
  const app = document.getElementById('app')
  if (app) app.inert = isAnyOpen
  document.documentElement.style.overflow = isAnyOpen ? 'hidden' : ''

  // body에 붙은 순서가 아니라 열린 순서로 쌓는다
  stack.forEach(({ root }, index) => {
    root.inert = index < stack.length - 1
    root.style.zIndex = String(index)
  })

  if (isAnyOpen) document.addEventListener('keydown', closeTopOnEscape)
  else document.removeEventListener('keydown', closeTopOnEscape)
}

function closeTopOnEscape(event: KeyboardEvent): void {
  // 한글 조합을 취소하는 Esc는 닫기가 아니다. 누르고 있을 때(repeat) 겹친 창이 함께 닫히지 않게 한다
  if (event.key !== 'Escape' || event.isComposing || event.repeat) return
  stack.at(-1)?.requestClose()
}

function addToStack(entry: OverlayEntry): void {
  stack.push(entry)
  syncPage()
}

function removeFromStack(entry: OverlayEntry): void {
  const index = stack.indexOf(entry)
  if (index === -1) return
  stack.splice(index, 1)
  // 사라지는 동안 버튼은 다시 눌리지 않고, 스크림은 남아 더블클릭의 두 번째 클릭이 화면으로 새지 않게 받는다
  entry.root.inert = false
  entry.panel.inert = true
  syncPage()

  const above = stack[index]
  if (above) {
    // 아래쪽이 먼저 닫혔다 (시트 → 모달). 위쪽이 돌아갈 곳이 함께 사라지므로 넘겨준다
    if (entry.root.contains(above.returnFocusTo)) above.returnFocusTo = entry.returnFocusTo
    return
  }
  const target = entry.returnFocusTo
  if (target instanceof HTMLElement && target.isConnected) target.focus({ preventScroll: true })
}
</script>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'

/**
 * ConfirmModal·BottomSheet의 바탕. 화면에서 직접 쓰지 않는다 (adr/17-custom-overlay.md).
 * loading: 요청 중. Esc와 바깥 클릭으로 닫히지 않는다
 */
const {
  placement,
  labelledby,
  describedby,
  loading = false,
} = defineProps<{
  placement: 'center' | 'bottom'
  labelledby: string
  describedby?: string
  loading?: boolean
}>()
const open = defineModel<boolean>('open', { required: true })

const root = useTemplateRef('root')
const panel = useTemplateRef('panel')
let entry: OverlayEntry | null = null
let openedAt = 0
let isOpeningClickOver = false

/**
 * 여는 버튼을 더블클릭하면 두 번째 클릭이 스크림이나 실행 버튼에 떨어진다. 열린 직후의 클릭과,
 * 열기 전에 시작된 연속 클릭(detail 2 이상)을 막는다. detail 0은 키보드로 누른 것이라 통과시킨다
 */
function blockOpeningClick(event: MouseEvent): void {
  if (isOpeningClickOver || event.detail === 0) return
  if (event.detail === 1 && performance.now() - openedAt >= TRANSITION_MS) {
    isOpeningClickOver = true
    return
  }
  event.preventDefault()
  event.stopPropagation()
}

function requestClose(): void {
  if (!loading) open.value = false
}

function activate(): void {
  if (entry || !root.value || !panel.value) return
  entry = {
    root: root.value,
    panel: panel.value,
    returnFocusTo: document.activeElement,
    requestClose,
  }
  openedAt = performance.now()
  isOpeningClickOver = false
  addToStack(entry)
  // 버튼에 두면 Enter로 바로 실행될 수 있어 패널에 둔다
  panel.value.focus({ preventScroll: true })
}

function deactivate(): void {
  if (!entry) return
  removeFromStack(entry)
  entry = null
}

onMounted(() => {
  if (open.value) activate()
})
watch(open, (isOpen) => (isOpen ? activate() : deactivate()), { flush: 'post' })
// 열린 채 화면을 옮겨도 inert와 스크롤 잠금이 남지 않게 한다
onBeforeUnmount(deactivate)
</script>

<template>
  <Teleport to="body">
    <Transition name="overlay">
      <div v-if="open" ref="root" class="fixed inset-0" @click.capture="blockOpeningClick">
        <!-- mousedown을 막아 스크림을 눌러도 포커스가 창이나 돌아간 버튼에서 떠나지 않게 한다 -->
        <div
          class="absolute inset-0 bg-(--fp-bg-scrim)"
          @mousedown.prevent
          @click="requestClose"
        ></div>
        <div
          class="pointer-events-none relative mx-auto flex h-full max-w-(--fp-frame-max-width) justify-center"
          :class="
            placement === 'center'
              ? 'items-center p-(--fp-space-24)'
              : 'items-end pt-(--fp-space-40)'
          "
        >
          <!-- aria-modal은 붙이지 않는다. 배경은 inert로 막고, aria-modal이 있으면 밖에 있는 토스트를 읽지 않는 스크린리더가 있다 -->
          <div
            ref="panel"
            role="dialog"
            tabindex="-1"
            class="panel"
            :class="placement === 'center' ? 'rounded-(--fp-radius-xl)' : 'panel-bottom'"
            :aria-labelledby="labelledby"
            :aria-describedby="describedby"
          >
            <slot />
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.panel {
  width: 100%;
  max-height: 100%;
  overflow-y: auto;
  overscroll-behavior: contain;
  background: var(--fp-bg-default);
  color: var(--fp-text-primary);
  word-break: keep-all;
  overflow-wrap: break-word;
  outline: none;
  pointer-events: auto;
}

.panel-bottom {
  border-radius: 32px 32px 0 0;
}

/* Transition은 바깥 요소가 끝나는 때를 기준으로 지우므로 두 시간을 같게 둔다 */
.overlay-enter-active,
.overlay-leave-active {
  transition: opacity 200ms ease-out;
}

.overlay-enter-active .panel-bottom,
.overlay-leave-active .panel-bottom {
  transition: transform 200ms ease-out;
}

.overlay-enter-from,
.overlay-leave-to {
  opacity: 0;
}

.overlay-enter-from .panel-bottom,
.overlay-leave-to .panel-bottom {
  transform: translateY(100%);
}

@media (prefers-reduced-motion: reduce) {
  .overlay-enter-active,
  .overlay-enter-active .panel-bottom,
  .overlay-leave-active .panel-bottom {
    transition: none;
  }

  /* 바로 투명해지지만 클릭을 받을 수 있게 같은 시간 동안 남겨 둔다 */
  .overlay-leave-active {
    transition-timing-function: step-start;
  }
}
</style>
