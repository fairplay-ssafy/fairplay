<script setup lang="ts">
import { computed } from 'vue'

import type { FacilitySlot } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import BottomSheet from '@/components/common/BottomSheet.vue'
import { formatSlotPeriod } from '@/utils/format'

/**
 * 선착순에 밀렸을 때 여는 시트 (Figma Design FACILITY-d).
 * item: 사용자가 누른 슬롯. waitingCount: 409 SLOT_FULL의 data.waitingCount.
 * description: 서버 오류 message 그대로. 제목만 Design 문구를 쓴다.
 * [대기 등록하기]는 register를 알리기만 하고, 닫기와 요청은 쓰는 쪽이 한다. [다른 시간 보기]는 시트만 닫는다
 */
const { item, waitingCount, description } = defineProps<{
  item: FacilitySlot
  waitingCount: number
  description: string
}>()
const open = defineModel<boolean>('open', { required: true })

const emit = defineEmits<{ register: [slot: FacilitySlot] }>()

const period = computed(() => formatSlotPeriod(item.startAt, item.endAt))
</script>

<template>
  <BottomSheet v-model:open="open" title="한발 늦었어요" :description="description">
    <dl
      class="type-body-s grid grid-cols-[auto_1fr] gap-x-(--fp-space-12) gap-y-(--fp-space-8) rounded-(--fp-radius-lg) border border-(--fp-border-default) p-(--fp-space-20)"
    >
      <dt class="text-(--fp-text-secondary)">시간</dt>
      <dd class="text-right text-(--fp-text-primary)">{{ period }}</dd>
      <dt class="text-(--fp-text-secondary)">지금 대기</dt>
      <dd class="text-right text-(--fp-text-primary)">
        {{ waitingCount }}명 → 등록하면 {{ waitingCount + 1 }}번
      </dd>
    </dl>
    <template #actions>
      <AppButton class="w-full" @click="emit('register', item)">대기 등록하기</AppButton>
      <AppButton class="w-full" variant="ghost" @click="open = false">다른 시간 보기</AppButton>
    </template>
  </BottomSheet>
</template>
