<script setup lang="ts">
import { computed } from 'vue'
import type { Activity } from '@/api/types'
import { activityPhase, fmtTime, parseTime } from '@/api'

const props = defineProps<{ a: Activity }>()

const phase = computed(() => activityPhase(props.a))
const cover = computed(() => props.a.hb || props.a.logo || '')
const quota = computed(() => {
  const used = props.a.bmcount ?? 0
  const total = props.a.bmrs ?? 0
  return total > 0 ? `${used}/${total}` : `${used}`
})
const nearlyFull = computed(() => {
  const used = props.a.bmcount ?? 0
  const total = props.a.bmrs ?? 0
  return total > 0 && used / total >= 0.85
})
const enrolText = computed(() => {
  const s = parseTime(props.a.enrolstartdatetime)
  const e = parseTime(props.a.enrolenddatetime)
  if (!s || !e) return ''
  return `${fmtTime(props.a.enrolstartdatetime)} 起`
})
</script>

<template>
  <article class="card-item" @click="$emit('open', a)">
    <div class="cover">
      <img v-if="cover" :src="cover" loading="lazy" alt="" @error="($event.target as HTMLImageElement).style.display='none'" />
      <div v-else class="cover-ph">{{ (a.name || '活')[0] }}</div>
      <span class="badge" :class="phase.key">{{ phase.label }}</span>
    </div>

    <div class="body">
      <h3 class="title clamp-2">{{ a.name }}</h3>

      <div class="meta">
        <span class="ekey" v-if="a.ekey">{{ a.ekey }}</span>
        <span class="lvl" v-if="a.hdjbmc">{{ a.hdjbmc }}</span>
      </div>

      <div class="line">
        <svg viewBox="0 0 24 24" width="13" height="13" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="12" cy="12" r="8.5"/><path d="M12 7.5V12l3 2"/></svg>
        <span>{{ fmtTime(a.startdatetime) }}</span>
      </div>

      <div class="line">
        <svg viewBox="0 0 24 24" width="13" height="13" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 21s6.5-5.6 6.5-10.2A6.5 6.5 0 0 0 5.5 10.8C5.5 15.4 12 21 12 21Z"/><circle cx="12" cy="10.5" r="2.2"/></svg>
        <span class="ellipsis">{{ a.location || '未填写' }}</span>
      </div>

      <div class="foot">
        <span class="org ellipsis">{{ a.zzmc || '' }}</span>
        <span class="quota" :class="{ hot: nearlyFull }">{{ quota }} 人</span>
      </div>
    </div>
  </article>
</template>

<style scoped>
.card-item {
  display: flex;
  gap: 12px;
  padding: 12px;
  background: var(--md-surface);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-1);
  transition: transform 0.15s ease, box-shadow 0.2s;
}

.card-item:active {
  transform: scale(0.985);
  box-shadow: var(--shadow-2);
}

.cover {
  position: relative;
  width: 92px;
  height: 92px;
  flex: none;
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--md-surface-2);
}

.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.cover-ph {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 30px;
  font-weight: 800;
  color: var(--md-on-surface-3);
  background: linear-gradient(135deg, var(--md-primary-container), var(--md-surface-2));
}

.badge {
  position: absolute;
  left: 5px;
  top: 5px;
  padding: 2px 6px;
  border-radius: var(--radius-full);
  font-size: 10px;
  font-weight: 700;
  background: rgba(15, 23, 42, 0.68);
  color: #fff;
  backdrop-filter: blur(4px);
}

.badge.enrolling {
  background: color-mix(in srgb, var(--md-success) 88%, transparent);
}

.badge.upcoming {
  background: color-mix(in srgb, var(--md-primary) 88%, transparent);
}

.body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.title {
  margin: 0;
  font-size: 14.5px;
  font-weight: 650;
  line-height: 1.35;
  color: var(--md-on-surface);
}

.meta {
  display: flex;
  gap: 5px;
  flex-wrap: wrap;
}

.ekey,
.lvl {
  font-size: 10.5px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: var(--radius-full);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
}

.lvl {
  background: var(--md-surface-2);
  color: var(--md-on-surface-2);
}

.line {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  color: var(--md-on-surface-2);
  min-width: 0;
}

.line svg {
  flex: none;
  opacity: 0.75;
}

.foot {
  margin-top: auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.org {
  max-width: 60%;
}

.quota {
  font-weight: 650;
  color: var(--md-on-surface-2);
}

.quota.hot {
  color: var(--md-error);
}
</style>
