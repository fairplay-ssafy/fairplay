<script setup lang="ts">
import StatusBadge from '@/components/common/StatusBadge.vue'
</script>

<template>
  <main class="p-4">
    <h1 class="text-xl font-bold" :style="{ color: 'var(--fp-brand-primary)' }">FairPlay</h1>
    <p class="mt-2 text-sm" :style="{ color: 'var(--fp-text-secondary)' }">
      스캐폴드 화면이에요. 실제 홈 화면은 이슈로 구현해요.
    </p>
    <div class="mt-4 flex gap-2">
      <StatusBadge status="HELD" />
      <StatusBadge status="CONFIRMED" />
      <StatusBadge status="CANCELLED" />
      <StatusBadge status="EXPIRED" />
    </div>
  </main>
</template>
