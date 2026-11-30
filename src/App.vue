<script setup lang="ts">
import { onMounted } from 'vue'
import { useRoute } from 'vue-router'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { App as CapApp } from '@capacitor/app'
import TabBar from '@/components/TabBar.vue'
import KeepAlivePrompt from '@/components/KeepAlivePrompt.vue'
import { fetchLatestRelease, compareVersion } from '@/api/update'
import { startAutoEnrolWatcher, syncBackgroundResults } from '@/autoEnrol'
import pkg from '../package.json'

const route = useRoute()
const AppUpdate = registerPlugin<any>('AppUpdate')

const CHECK_KEY = 'erke.update.checkedAt'
const CHECK_INTERVAL = 12 * 3600 * 1000 // 12 小时内不重复检查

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
</style>
