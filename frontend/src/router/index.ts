import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'

import AppLayout from '@/components/common/AppLayout.vue'
import AccountView from '@/views/AccountView.vue'
import AiChatView from '@/views/AiChatView.vue'
import DemoUserSelectView from '@/views/DemoUserSelectView.vue'
import FacilityDetailView from '@/views/FacilityDetailView.vue'
import HomeView from '@/views/HomeView.vue'
import LoginView from '@/views/LoginView.vue'
import NotificationListView from '@/views/NotificationListView.vue'
import PaymentView from '@/views/PaymentView.vue'
import ReservationDetailView from '@/views/ReservationDetailView.vue'
import ReservationListView from '@/views/ReservationListView.vue'
import SearchView from '@/views/SearchView.vue'
import SignupView from '@/views/SignupView.vue'
import WaitlistView from '@/views/WaitlistView.vue'
import { setupAuthGuard } from './guard'

declare module 'vue-router' {
  interface RouteMeta {
    /** 없으면 로그인 필요. public: 누구나, guest: 로그인하지 않은 사람만 (로그인·회원가입) */
    access?: 'public' | 'guest'
    /** 하단 탭바에서 선택할 탭. 없으면 탭바를 숨긴다 */
    tab?: 'home' | 'ai' | 'reservations' | 'waitlists' | 'notifications'
  }
}

/** 공통 컴포넌트 미리보기. 개발 서버에서만 등록하고 배포 빌드에는 들어가지 않는다 */
const devRoutes: RouteRecordRaw[] = import.meta.env.DEV
  ? [
      {
        path: 'dev/components',
        name: 'dev-components',
        component: () => import('@/views/dev/ComponentPreviewView.vue'),
        meta: { access: 'public' },
      },
    ]
  : []

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  // 뒤로 가면 보던 위치로, 새 화면은 맨 위로. 쿼리만 바뀌면(화면 안의 탭·필터) 그대로 둔다
  scrollBehavior(to, from, savedPosition) {
    if (savedPosition) return savedPosition
    return to.path === from.path ? false : { top: 0 }
  },
  routes: [
    {
      path: '/',
      component: AppLayout,
      children: [
        {
          path: '',
          name: 'home',
          component: HomeView,
          meta: { access: 'public', tab: 'home' },
        },
        {
          path: 'search',
          name: 'search',
          component: SearchView,
          meta: { access: 'public' },
        },
        // 숫자가 아닌 id는 서버에 보내지 않는다(not-found → 홈)
        {
          path: 'facilities/:facilityId(\\d+)',
          name: 'facility-detail',
          component: FacilityDetailView,
          meta: { access: 'public', tab: 'home' },
        },
        // 로그인 필요. meta.tab이 없어 탭바를 숨긴다
        {
          path: 'facilities/:facilityId(\\d+)/rules',
          name: 'facility-rules',
          component: AiChatView,
        },
        // 로그인 필요 (LLM 호출 비용)
        { path: 'ai', name: 'ai', component: AiChatView, meta: { tab: 'ai' } },
        // 숫자가 아닌 id는 서버에 보내지 않는다(not-found → 홈). meta.tab이 없어 탭바를 숨긴다
        { path: 'pay/:reservationId(\\d+)', name: 'payment', component: PaymentView },
        {
          path: 'reservations',
          name: 'reservations',
          component: ReservationListView,
          meta: { tab: 'reservations' },
        },
        // 숫자가 아닌 id는 서버에 보내지 않는다(not-found → 홈). meta.tab이 없어 탭바를 숨긴다
        {
          path: 'reservations/:reservationId(\\d+)',
          name: 'reservation-detail',
          component: ReservationDetailView,
        },
        {
          path: 'waitlists',
          name: 'waitlists',
          component: WaitlistView,
          meta: { tab: 'waitlists' },
        },
        {
          path: 'notifications',
          name: 'notifications',
          component: NotificationListView,
          meta: { tab: 'notifications' },
        },
        { path: 'me', name: 'account', component: AccountView },
        { path: 'login', name: 'login', component: LoginView, meta: { access: 'guest' } },
        { path: 'signup', name: 'signup', component: SignupView, meta: { access: 'guest' } },
        // 로그인한 사람도 계정을 바꿀 수 있게 public이다 (#30). 시연 API가 없는 profile이면 서버 문구를 보여 준다
        {
          path: 'demo',
          name: 'demo-users',
          component: DemoUserSelectView,
          meta: { access: 'public' },
        },
        ...devRoutes,
      ],
    },
    { path: '/:pathMatch(.*)*', name: 'not-found', redirect: '/' },
  ],
})

setupAuthGuard(router)

export default router
