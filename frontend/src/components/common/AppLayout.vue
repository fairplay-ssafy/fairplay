<script setup lang="ts">
import { RouterView } from 'vue-router'

import TabBar from './TabBar.vue'
</script>

<template>
  <div class="app-frame">
    <div class="app-body">
      <RouterView />
    </div>
    <TabBar v-if="$route.meta.tab" :active="$route.meta.tab" />
  </div>
</template>

<style scoped>
/* 좁은 화면은 꽉 채우고, 넓은 화면(발표)에서는 모바일 폭으로 가운데 정렬. 본문 여백은 각 View가 정한다 */
.app-frame {
  display: flex;
  flex-direction: column;
  max-width: var(--fp-frame-max-width);
  min-height: 100dvh;
  margin: 0 auto;
  background: var(--fp-bg-subtle);
}

.app-body {
  display: flex;
  flex: 1;
  flex-direction: column;
}

@media (min-width: 480px) {
  .app-frame {
    /* 옆선이 본문 폭(360px)을 줄이지 않게 한다 */
    box-sizing: content-box;
    border-inline: 1px solid var(--fp-border-default);
  }
}
</style>
