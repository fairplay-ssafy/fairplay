<script setup lang="ts">
import { onUnmounted, ref } from 'vue'

import { getServerTimeOffsetMs } from '@/api/client'
import type { ReservationStatus } from '@/api/types'
import AppButton from '@/components/common/AppButton.vue'
import NavHeader from '@/components/common/NavHeader.vue'
import QueueBadge from '@/components/common/QueueBadge.vue'
import StatusBadge from '@/components/common/StatusBadge.vue'
import TimerChip from '@/components/common/TimerChip.vue'
import { useCountdown } from '@/composables/useCountdown'

const timerSamples = [582_000, 48_000, 0]
const statuses: ReservationStatus[] = ['HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED']
const variants = ['primary', 'secondary', 'ghost'] as const
const sizes = ['large', 'medium'] as const

// 1분 경계와 만료를 이어서 볼 수 있게 65초로 시작한다
function after65Seconds(): string {
  return new Date(Date.now() + getServerTimeOffsetMs() + 65_000).toISOString()
}
const expiresAt = ref<string | null>(after65Seconds())
const { remainingMs, label } = useCountdown(expiresAt)

const clickCount = ref(0)
const isSubmitting = ref(false)
let submitTimer: ReturnType<typeof setTimeout> | undefined

function submit(): void {
  clickCount.value += 1
  isSubmitting.value = true
  submitTimer = setTimeout(() => {
    isSubmitting.value = false
  }, 1500)
}
onUnmounted(() => clearTimeout(submitTimer))
</script>

<template>
  <NavHeader title="공통 컴포넌트" />
  <main class="flex flex-col gap-(--fp-space-12) py-(--fp-space-12)">
    <section class="preview-section">
      <h2 class="type-title-s">TimerChip</h2>
      <div v-for="ms in timerSamples" :key="ms" class="preview-row">
        <TimerChip :remaining-ms="ms" />
        <TimerChip :remaining-ms="ms" compact />
      </div>
      <h3 class="type-caption-strong">실시간 (65초)</h3>
      <p class="type-display-timer" data-testid="live-label">
        <span class="tabular-nums">{{ label }}</span>
      </p>
      <div class="preview-row" data-testid="live-chips">
        <TimerChip :remaining-ms="remainingMs" />
        <TimerChip :remaining-ms="remainingMs" compact />
      </div>
      <AppButton variant="ghost" size="medium" @click="expiresAt = after65Seconds()">
        다시 시작
      </AppButton>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">QueueBadge</h2>
      <QueueBadge status="WAITING" :rank="1" :ahead="0" />
      <QueueBadge status="WAITING" :rank="2" :ahead="1" />
      <QueueBadge status="WAITING" :rank="12" :ahead="11" />
      <QueueBadge status="OFFERED" />
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">StatusBadge</h2>
      <div class="preview-row">
        <StatusBadge v-for="status in statuses" :key="status" :status="status" />
      </div>
    </section>

    <section class="preview-section">
      <h2 class="type-title-s">AppButton</h2>
      <template v-for="size in sizes" :key="size">
        <template v-for="variant in variants" :key="variant">
          <h3 class="type-caption-strong">{{ variant }} · {{ size }}</h3>
          <div class="preview-row" :data-testid="`${variant}-${size}`">
            <AppButton :variant="variant" :size="size">기본</AppButton>
            <AppButton :variant="variant" :size="size" disabled>기본</AppButton>
            <AppButton :variant="variant" :size="size" loading>기본</AppButton>
          </div>
        </template>
      </template>

      <h3 class="type-caption-strong">누르면 1.5초 로딩</h3>
      <AppButton class="w-full" :loading="isSubmitting" data-testid="submit" @click="submit">
        결제하기
      </AppButton>
      <p class="type-body-s">
        클릭 횟수 <span data-testid="click-count">{{ clickCount }}</span>
      </p>

      <h3 class="type-caption-strong">링크 · 비활성 링크</h3>
      <div class="preview-row">
        <AppButton size="medium" :to="{ name: 'search' }" data-testid="link">시설 찾기</AppButton>
        <AppButton size="medium" :to="{ name: 'search' }" disabled data-testid="link-disabled">
          시설 찾기
        </AppButton>
        <AppButton size="medium" :to="{ name: 'search' }" loading data-testid="link-loading">
          시설 찾기
        </AppButton>
      </div>

      <h3 class="type-caption-strong">긴 글자</h3>
      <AppButton class="w-full">
        올림픽공원 실내 배드민턴장 3번 코트 대기 신청하고 순번 확인하기
      </AppButton>

      <h3 class="type-caption-strong">나란히 두 개</h3>
      <div class="flex w-full gap-(--fp-space-8)" data-testid="pair">
        <AppButton class="flex-1" variant="ghost">취소</AppButton>
        <AppButton class="flex-1">결제하기</AppButton>
      </div>
    </section>
  </main>
</template>

<style scoped>
.preview-section {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--fp-space-12);
  padding: var(--fp-space-20);
  background: var(--fp-bg-default);
}

.preview-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--fp-space-8);
}
</style>
