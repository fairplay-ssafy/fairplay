import { createRouter, createWebHistory } from 'vue-router'

import AppLayout from '@/components/common/AppLayout.vue'
import HomeView from '@/views/HomeView.vue'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      component: AppLayout,
      children: [{ path: '', name: 'home', component: HomeView }],
    },
  ],
})

export default router
