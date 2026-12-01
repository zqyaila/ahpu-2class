<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { App as CapApp } from '@capacitor/app'
import TabBar from '@/components/TabBar.vue'
import KeepAlivePrompt from '@/components/KeepAlivePrompt.vue'
import { fetchLatestRelease, compareVersion } from '@/api/update'
import { startAutoEnrolWatcher, syncBackgroundResults } from '@/autoEnrol'
import { lastCrash } from '@/keepalive'
import { isLoggedIn } from '@/store/account'
import { LAST_ROUTE_KEY } from '@/router'
import { canGoBack, isTopLevel } from '@/nav'
import pkg from '../package.json'

const route = useRoute()
const router = useRouter()
const AppUpdate = registerPlugin<any>('AppUpdate')

const CHECK_KEY = 'erke.update.checkedAt'
const CHECK_INTERVAL = 12 * 3600 * 1000 // 12 小时内不重复检查

/** 上次异常退出已经被提示过的时刻，避免同一件事反复弹 */
const CRASH_SHOWN_KEY = 'erke.crash.shownAt'

/** 崩溃恢复后的轻提示 */
const reviveTip = ref('')

/**
 * 不值得还原的页面：设置类页面本身就是二级页，一打开就停在设置里、
 * 返回还退不出去，比回到首页更让人困惑。
 */
const RESTORE_SKIP = ['/login', '/settings', '/keepalive', '/accounts', '/orgs']

/**
 * 还原到退出前那一页。
 *
 * 这里不能用 replace 一把梭：replace 会把首页从历史里顶掉，目标页就成了栈底，
 * 左上角返回箭头没反应、物理返回键直接退出 App（v3.13.1 之前的实际表现）。
 * 顶层页本来就该是栈底，可以 replace；二级页先确保首页在栈底，再 push。
 */
async function restoreRoute(target: string) {
  if (isTopLevel(target)) {
    await router.replace(target).catch(() => {})
    return
  }
  if (route.path !== '/home') {
    await router.replace('/home').catch(() => {})
  }
  router.push(target).catch(() => {})
}

/**
 * 上次是不是被崩溃/清理带走的？
 *
 * 原生层在崩溃时记了时间、在下次冷启动时补记了「被系统结束」，这里只负责
 * 把刚发生的那次告诉用户，并试着回到崩溃前那一页——否则用户看到的就是
 * 打开以后回到首页、刚才填到一半的东西全没了。
 */
async function checkRevive() {
  if (!Capacitor.isNativePlatform()) return
  const c = await lastCrash()
  if (!c) return
  // 只对刚刚发生的那次提示：几天前的旧记录不打扰
  if (Date.now() - c.at > 3 * 60 * 1000) return
  if (localStorage.getItem(CRASH_SHOWN_KEY) === String(c.at)) return
  localStorage.setItem(CRASH_SHOWN_KEY, String(c.at))

  const back = localStorage.getItem(LAST_ROUTE_KEY)
  const target = back ? back.split('?')[0] : ''
  if (back && back !== route.fullPath && isLoggedIn.value && !RESTORE_SKIP.includes(target)) {
    await restoreRoute(back)
  }

  reviveTip.value = c.kind === 'crash' ? '上次异常退出，已自动恢复' : '上次被系统清理，已自动恢复'
  window.setTimeout(() => (reviveTip.value = ''), 4200)
}

/**
 * 物理返回键兜底。
 *
 * 原生默认是「能后退就后退，不能后退就退出 App」。可自动恢复之后历史里可能只剩
 * 当前这一页（尤其是设置、保活这类二级页），一按返回就直接把 App 关了。
 * 这里改成：退不了就回首页，只有站在顶层 tab 页时才真的退出。
 */
function watchBackButton() {
  CapApp.addListener('backButton', () => {
    if (canGoBack()) {
      router.back()
      return
    }
    if (isTopLevel(route.path)) {
      CapApp.exitApp()
      return
    }
    router.replace('/home').catch(() => {})
  })
}

/**
 * 自动报名的两条路径在这里汇合：
 * - 前台轮询到点直接提交（App 开着的情况）
 * - 后台闹钟已经把结果写进原生存储，启动/回前台时拉回来合并
 */
function bootAutoEnrol() {
  syncBackgroundResults()
  startAutoEnrolWatcher()
  CapApp.addListener('appStateChange', ({ isActive }) => {
    if (isActive) syncBackgroundResults()
  })
}

/** 启动时静默检查更新，只在发现新版本时打扰用户 */
onMounted(async () => {
  bootAutoEnrol()
  checkRevive()

  if (!Capacitor.isNativePlatform()) return

  watchBackButton()

  try {
    const last = Number(localStorage.getItem(CHECK_KEY) || 0)
    if (Date.now() - last < CHECK_INTERVAL) return
    localStorage.setItem(CHECK_KEY, String(Date.now()))

    const r = await fetchLatestRelease()
    if (!r) return
    if (compareVersion(r.version, pkg.version) <= 0) return

    const notes = r.notes ? `\n\n${r.notes.slice(0, 300)}` : ''
    const go = confirm(
      `发现新版本 v${r.version}（当前 v${pkg.version}）${notes}\n\n是否前往下载？`
    )
    if (go) await AppUpdate.openUrl({ url: r.apkUrl })
  } catch {
    /* 检查失败不影响使用 */
  }
})
</script>

<template>
  <div class="app-root">
    <router-view v-slot="{ Component }">
      <transition name="fade" mode="out-in">
        <component :is="Component" />
      </transition>
    </router-view>
    <TabBar v-if="route.meta.tab" :active="String(route.meta.tab)" />
    <!-- 崩溃恢复提示 -->
    <div v-if="reviveTip" class="revive-tip">{{ reviveTip }}</div>
    <!-- 开启自动报名时的保活引导，全局只挂一次 -->
    <KeepAlivePrompt />
  </div>
</template>

<style>
.app-root {
  height: 100%;
  position: relative;
  max-width: 640px;
  margin: 0 auto;
  background: var(--md-surface-1);
}

.revive-tip {
  position: fixed;
  left: 50%;
  top: calc(var(--safe-top) + 14px);
  transform: translateX(-50%);
  z-index: 60;
  padding: 9px 16px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--md-on-surface) 92%, transparent);
  color: var(--md-surface-1);
  font-size: 12.5px;
  font-weight: 600;
  box-shadow: var(--shadow-2);
  animation: revive-in 0.24s ease-out;
}

@keyframes revive-in {
  from {
    opacity: 0;
    transform: translate(-50%, -8px);
  }
  to {
    opacity: 1;
    transform: translate(-50%, 0);
  }
}
</style>
