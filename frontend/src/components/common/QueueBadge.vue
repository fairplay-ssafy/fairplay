<script setup lang="ts">
import { waitlistStatusLabels } from '@/constants/statusLabels'

// OFFERED의 rank·ahead는 넘기지 않는다. 적어 두지 않으면 Vue가 런타임에 필수 prop으로 보고 경고한다
const props = defineProps<
  | { status: 'WAITING'; rank: number; ahead: number }
  | { status: 'OFFERED'; rank?: undefined; ahead?: undefined }
>()
</script>

<template>
  <span class="inline-flex shrink-0 items-center gap-(--fp-space-16) whitespace-nowrap">
    <span
      class="type-label inline-flex h-[24px] items-center rounded-(--fp-radius-full) bg-(--fp-brand-subtle) px-(--fp-space-8) py-(--fp-space-4) text-(--fp-text-brand)"
    >
      {{ props.status === 'WAITING' ? `대기 ${props.rank}번` : waitlistStatusLabels.OFFERED }}
    </span>
    <span v-if="props.status === 'WAITING'" class="type-caption text-(--fp-text-secondary)">
      내 앞 {{ props.ahead }}명
    </span>
  </span>
</template>
