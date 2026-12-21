<script setup lang="ts">
import StatusBadge from '@/components/common/StatusBadge.vue'
</script>

<template>
  <main class="p-(--fp-space-16)">
    <h1 class="type-title-m text-(--fp-brand-primary)">FairPlay</h1>
    <p class="type-body-s mt-(--fp-space-8) text-(--fp-text-secondary)">
      스캐폴드 화면이에요. 실제 홈 화면은 이슈로 구현해요.
    </p>
    <div class="mt-(--fp-space-16) flex gap-(--fp-space-8)">
      <StatusBadge status="HELD" />
      <StatusBadge status="CONFIRMED" />
      <StatusBadge status="CANCELLED" />
      <StatusBadge status="EXPIRED" />
    </div>
  </main>
</template>
