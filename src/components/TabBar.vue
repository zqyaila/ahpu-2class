<script setup lang="ts">
import { useRouter } from 'vue-router'

defineProps<{ active: string }>()
const router = useRouter()

const icons: Record<string, string> = {
  home: `<svg viewBox="0 0 24 24" width="23" height="23" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="M3 10.5 12 3l9 7.5"/><path d="M5.5 9.5V20h13V9.5"/><path d="M9.5 20v-6h5v6"/></svg>`,
  search: `<svg viewBox="0 0 24 24" width="23" height="23" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4.5 4.5"/></svg>`,
  calendar: `<svg viewBox="0 0 24 24" width="23" height="23" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="3.5" y="5" width="17" height="15.5" rx="3"/><path d="M3.5 9.5h17M8 3v3.5M16 3v3.5"/></svg>`,
  mine: `<svg viewBox="0 0 24 24" width="23" height="23" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="8" r="3.8"/><path d="M4.5 20.5c.8-4 3.8-6 7.5-6s6.7 2 7.5 6"/></svg>`
}

const items = [
  { key: 'home', label: '活动', to: '/home' },
  { key: 'calendar', label: '日历', to: '/calendar' },
  { key: 'mine', label: '我的', to: '/mine' }
]

function go(to: string) {
  router.push(to)
}
</script>

<template>
  <nav class="tabbar">
    <button
      v-for="it in items"
      :key="it.key"
      class="tab"
      :class="{ on: active === it.key }"
      @click="go(it.to)"
    >
      <span class="ico" v-html="icons[it.key]" />
      <span class="lbl">{{ it.label }}</span>
    </button>
  </nav>
</template>

<style scoped>
.tabbar {
  position: fixed;
  left: 50%;
  transform: translateX(-50%);
  bottom: 0;
  width: 100%;
  max-width: 640px;
  height: calc(var(--tabbar-h) + var(--safe-bottom));
  padding-bottom: var(--safe-bottom);
  display: flex;
  align-items: stretch;
  background: color-mix(in srgb, var(--md-surface) 88%, transparent);
  backdrop-filter: saturate(180%) blur(18px);
  -webkit-backdrop-filter: saturate(180%) blur(18px);
  border-top: 1px solid var(--md-outline);
  z-index: 50;
}

.tab {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  color: var(--md-on-surface-3);
  transition: color 0.15s ease;
}

.tab.on {
  color: var(--md-primary);
}

.ico {
  display: flex;
  line-height: 0;
}

.lbl {
  font-size: 11px;
  font-weight: 500;
  letter-spacing: 0.2px;
}

.tab.on .lbl {
  font-weight: 700;
}
</style>
