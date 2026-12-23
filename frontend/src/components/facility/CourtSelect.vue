<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, useId, useTemplateRef, watch } from 'vue'

import AppIcon from '@/components/common/AppIcon.vue'

/**
 * 코트 선택. 글자처럼 보이는 버튼을 누르면 둥근 목록이 열린다.
 * 방향키·Home·End로 옮기고 Enter로 고르며, Esc·Tab·바깥 누르기로 닫는다
 */
const { spaces, selectedId } = defineProps<{
  spaces: readonly { spaceId: number; name: string }[]
  selectedId: number
}>()
const emit = defineEmits<{ select: [spaceId: number] }>()

const listId = useId()
const root = useTemplateRef('root')
const trigger = useTemplateRef('trigger')
const list = useTemplateRef('list')
const open = ref(false)

const selectedName = computed(
  () => spaces.find((space) => space.spaceId === selectedId)?.name ?? '',
)

const options = (): HTMLElement[] => [
  ...(list.value?.querySelectorAll<HTMLElement>('[role="option"]') ?? []),
]

async function show(): Promise<void> {
  open.value = true
  await nextTick()
  const index = spaces.findIndex((space) => space.spaceId === selectedId)
  options()[Math.max(index, 0)]?.focus()
}

function close(restoreFocus: boolean): void {
  open.value = false
  if (restoreFocus) trigger.value?.focus()
}

function pick(spaceId: number): void {
  close(true)
  if (spaceId !== selectedId) emit('select', spaceId)
}

function onListKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape') {
    event.preventDefault()
    close(true)
    return
  }
  if (event.key === 'Tab') {
    close(true)
    return
  }
  const items = options()
  const index = items.findIndex((item) => item === document.activeElement)
  const next: Record<string, number> = {
    ArrowDown: (index + 1) % items.length,
    ArrowUp: (index - 1 + items.length) % items.length,
    Home: 0,
    End: items.length - 1,
  }
  const target = next[event.key]
  if (target === undefined) return
  event.preventDefault()
  items[target]?.focus()
}

function onOutsidePointer(event: PointerEvent): void {
  if (event.target instanceof Node && !root.value?.contains(event.target)) close(false)
}

watch(open, (value) => {
  if (value) document.addEventListener('pointerdown', onOutsidePointer)
  else document.removeEventListener('pointerdown', onOutsidePointer)
})
onUnmounted(() => document.removeEventListener('pointerdown', onOutsidePointer))
</script>

<template>
  <div ref="root" class="relative flex max-w-1/2 min-w-0">
    <!-- 긴 코트 이름은 줄인다. 전체 이름은 열리는 목록에 보인다 -->
    <button
      ref="trigger"
      type="button"
      class="type-caption-strong flex min-h-[44px] min-w-0 cursor-pointer items-center rounded-(--fp-radius-sm) text-(--fp-text-brand) focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--fp-border-brand)"
      aria-haspopup="listbox"
      :aria-expanded="open"
      :aria-controls="open ? listId : undefined"
      :aria-label="`코트 ${selectedName}`"
      @click="open ? close(false) : show()"
    >
      <span class="truncate">{{ selectedName }}</span>
      <span class="shrink-0" aria-hidden="true">&nbsp;▾</span>
    </button>
    <ul
      v-if="open"
      :id="listId"
      ref="list"
      role="listbox"
      aria-label="코트"
      class="court-list absolute top-full right-0 z-10 max-h-[264px] w-max max-w-[280px] min-w-[180px] overflow-y-auto border border-(--fp-border-default) bg-(--fp-bg-default) p-(--fp-space-8)"
      @keydown="onListKeydown"
    >
      <li
        v-for="space in spaces"
        :key="space.spaceId"
        role="option"
        tabindex="-1"
        :aria-selected="space.spaceId === selectedId"
        class="type-body-s flex min-h-[44px] cursor-pointer items-center justify-between gap-(--fp-space-12) rounded-(--fp-radius-md) px-(--fp-space-12) wrap-anywhere focus-visible:outline-2 focus-visible:outline-(--fp-border-brand)"
        :class="
          space.spaceId === selectedId
            ? 'bg-(--fp-brand-subtle) font-bold text-(--fp-brand-on-subtle)'
            : 'text-(--fp-text-primary) hover:bg-(--fp-bg-muted)'
        "
        @click="pick(space.spaceId)"
        @keydown.enter.prevent="pick(space.spaceId)"
        @keydown.space.prevent="pick(space.spaceId)"
      >
        {{ space.name }}
        <AppIcon v-if="space.spaceId === selectedId" class="shrink-0" name="check" :size="16" />
      </li>
    </ul>
  </div>
</template>

<style scoped>
.court-list {
  border-radius: var(--fp-radius-xl);
  box-shadow: 0 8px 28px rgb(17 24 39 / 18%);
}
</style>
