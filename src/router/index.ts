import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import { isLoggedIn } from '@/store/account'
import { savedScroll } from '@/store/homeState'

const routes: RouteRecordRaw[] = [
  { path: '/', redirect: '/home' },
  { path: '/login', component: () => import('@/views/Login.vue'), meta: { public: true, tab: false } },
  { path: '/home', component: () => import('@/views/Home.vue'), meta: { tab: 'home' } },
  { path: '/search', component: () => import('@/views/Search.vue'), meta: { tab: false } },
  { path: '/calendar', component: () => import('@/views/Calendar.vue'), meta: { tab: 'calendar' } },
  { path: '/mine', component: () => import('@/views/Mine.vue'), meta: { tab: 'mine' } },
  { path: '/detail/:acid', component: () => import('@/views/Detail.vue'), meta: { tab: false } },
  { path: '/settings', component: () => import('@/views/Settings.vue'), meta: { tab: false } },
  { path: '/keepalive', component: () => import('@/views/KeepAlive.vue'), meta: { tab: false } },
  { path: '/accounts', component: () => import('@/views/Accounts.vue'), meta: { tab: false } },
  { path: '/orgs', component: () => import('@/views/Orgs.vue'), meta: { tab: false } },
  { path: '/org/:zzbh', component: () => import('@/views/OrgDetail.vue'), meta: { tab: false } },
  { path: '/my', component: () => import('@/views/MyActivities.vue'), meta: { tab: false } },
  { path: '/evaluate/:acid', component: () => import('@/views/Evaluate.vue'), meta: { tab: false } }
]

const router = createRouter({
  history: createWebHashHistory(),
  routes,
  scrollBehavior(to) {
    // 回到首页时恢复到离开时的位置：从活动详情返回不该被弹回列表顶部
    if (to.path === '/home' && savedScroll.value > 0) {
      return { top: savedScroll.value, behavior: 'auto' }
    }
    return { top: 0 }
  }
})

router.beforeEach((to) => {
  // 添加账号场景：已登录也要允许进入登录页（带 add=1 标记）
  const adding = to.query.add === '1'
  /**
   * 会话失效被踢回登录页的标记。
   *
   * 这种情况下账号还留在 store 里（cookie 只是过期了，没被删），如果按
   * 「已登录就不许进登录页」处理，会被弹回首页 → 首页请求又失败 → 又跳登录 →
   * 又被弹回首页，无限循环。用户看到的只是反复出现的「操作受限，请联系管理员」，
   * 唯一的出路是先去设置里退出登录（把账号删掉）才能进登录页。
   * 所以这两个 query 必须放行。
   */
  const expired = to.query.auto === '1' || to.query.expired === '1'

  if (!to.meta.public && !isLoggedIn.value) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.path === '/login' && isLoggedIn.value && !adding && !expired) {
    return { path: '/home' }
  }
  return true
})

/** 崩溃自动恢复时用：记住崩溃前停在哪个页面 */
export const LAST_ROUTE_KEY = 'erke.lastRoute'

router.afterEach((to) => {
  // 登录页和首页不必记：恢复时回到这两处没有意义
  if (to.meta.public || to.path === '/home') {
    localStorage.removeItem(LAST_ROUTE_KEY)
    return
  }
  localStorage.setItem(LAST_ROUTE_KEY, to.fullPath)
})

export default router
