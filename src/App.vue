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
  if (back && back !== route.fullPath && isLoggedIn.value) {
    router.replace(back).catch(() => {})
  }

  reviveTip.value = c.kind === 'crash' ? '上次异常退出，已自动恢复' : '上次被系统清理，已自动恢复'
  window.setTimeout(() => (reviveTip.value = ''), 4200)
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
