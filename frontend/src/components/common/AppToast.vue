<script setup lang="ts">
import { useToastStore } from '@/stores/useToastStore'

/** App.vue에 하나만 둔다. 띄울 때는 useToastStore를 쓴다 */
const store = useToastStore()
</script>

<template>
  <!-- 오버레이가 #app을 inert로 만들어도 읽히도록 body에 그린다. 두 영역은 비어 있어도 항상 둔다 (나중에 만들면 스크린리더가 놓친다) -->
  <Teleport to="body">
    <!-- 탭바(65px)가 있으면 그 위에 띄운다. 버튼을 덮어도 클릭은 통과시킨다 -->
    <div
      class="pointer-events-none fixed inset-x-0 bottom-0 z-10 mx-auto max-w-(--fp-frame-max-width) px-(--fp-space-16)"
      :class="$route.meta.tab ? 'pb-[calc(65px+var(--fp-space-16))]' : 'pb-(--fp-space-16)'"
    >
      <div role="status">
        <p
          v-if="store.toast?.type === 'success'"
          :key="store.toast.id"
          class="toast type-caption-strong bg-(--fp-status-confirmed-fg)"
        >
          {{ store.toast.message }}
        </p>
      </div>
      <div role="alert">
        <p
          v-if="store.toast?.type === 'error'"
          :key="store.toast.id"
          class="toast type-caption-strong bg-(--fp-feedback-toast)"
        >
          {{ store.toast.message }}
        </p>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.toast {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  padding: var(--fp-space-12) var(--fp-space-16);
  border-radius: var(--fp-radius-md);
  color: var(--fp-text-inverse);
  text-align: center;
  word-break: keep-all;
  overflow-wrap: anywhere;
  animation: toast-in 200ms ease-out;
}

@keyframes toast-in {
  from {
    opacity: 0;
  }
}

@media (prefers-reduced-motion: reduce) {
  .toast {
    animation: none;
  }
}
</style>
