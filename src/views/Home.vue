<script setup lang="ts">
import { ref, computed, reactive, onMounted, nextTick } from 'vue'
import { useRouter } from 'vue-router'
import ActivityCard from '@/components/ActivityCard.vue'
import { getActivities, filterActivities, parseTime, type ListType } from '@/api'
import type { Activity } from '@/api/types'
import { settings } from '@/store/settings'
import { currentAccount, setAccountProfile } from '@/store/account'
import { rememberOrgNames, inferCollege } from '@/data/colleges'
import { getUserDetail, activitySignInOut, signContentExpireAt } from '@/api'
import { Capacitor, registerPlugin } from '@capacitor/core'

/** 原生扫码插件（zxing-android-embedded 封装） */
const QrScan = registerPlugin<any>('QrScan')

const router = useRouter()

const tabs: { key: ListType; label: string; hint: string }[] = [
  { key: 3, label: '可报名', hint: '当前可报名，按发布时间排序' },
  { key: 0, label: '全部活动', hint: '全校最新发布' }
]

const activeType = ref<ListType>(3)
const lists = reactive<Record<number, Activity[]>>({ 3: [], 0: [], 5: [] })
const pages = reactive<Record<number, number>>({ 3: 0, 0: 0, 5: 0 })
const states = reactive<Record<number, 'idle' | 'loading' | 'nomore'>>({ 3: 'idle', 0: 'idle', 5: 'idle' })
const errorMsg = ref('')
const sentinel = ref<HTMLElement | null>(null)
let observer: IntersectionObserver | null = null

/** 我关注的学院（支持多选，兼容旧的单选字段） */
const myColleges = computed<string[]>(() => {
  const a = currentAccount.value
  if (!a) return []
  if (a.colleges?.length) return a.colleges
  return a.college ? [a.college] : []
})

/** 临时忽略筛选（只影响当前页面，不改设置） */
const ignoreFilter = ref(false)

const shown = computed(() => {
  const raw = lists[activeType.value] || []
  const filtered = ignoreFilter.value
    ? raw
    : filterActivities(raw, settings, myColleges.value)
  return [...filtered].sort((a, b) => {
    const ta = parseTime(a.pubdatetime)?.getTime() || 0
    const tb = parseTime(b.pubdatetime)?.getTime() || 0
    return tb - ta
  })
})

/** 已从服务端拉取的原始条数（未筛选） */
const rawCount = computed(() => (lists[activeType.value] || []).length)
/** 被筛选条件挡掉的条数 */
const hiddenCount = computed(() => Math.max(0, rawCount.value - shown.value.length))

const loadingFirst = computed(() => states[activeType.value] === 'loading' && !shown.value.length)
const hasMore = computed(() => states[activeType.value] !== 'nomore')

const filterSummary = computed(() => {
  if (!settings.filterEnabled) return '未启用筛选'
  const parts: string[] = []
  const cols = myColleges.value
  if (cols.length) parts.push(cols.map((c) => c.replace('学院', '')).join('/'))
  if (settings.xq.length) parts.push(settings.xq.join('/'))
  if (settings.mxdx.length) parts.push(settings.mxdx.join('/'))
  return parts.length ? parts.join(' · ') : '全部范围'
})

function accountLabel() {
  const n = currentAccount.value?.name
  return n ? n.slice(-2) : '我'
}

async function load(type: ListType, reset = false) {
  if (states[type] === 'loading') return
  if (!reset && states[type] === 'nomore') return
  states[type] = 'loading'
  errorMsg.value = ''
  if (reset) {
    pages[type] = 0
    lists[type] = []
  }
  try {
    const page = pages[type] || 0
    const data = await getActivities(type, page, 10)
    if (!data.length) {
      states[type] = 'nomore'
      return
    }
    lists[type] = page === 0 ? data : [...lists[type], ...data]
    pages[type] = page + 1
    // 后端每页 50 条且不返回总数，只有返回空数组才代表到底
    states[type] = data.length === 0 ? 'nomore' : 'idle'
    // 收集主办方名称，用于补全"学院"下拉选项
    rememberOrgNames(data)
  } catch (e: any) {
    states[type] = 'idle'
    errorMsg.value = e?.message || '加载失败'
    if (e?.name === 'SessionExpiredError') {
      router.replace({ path: '/login', query: { auto: '1', redirect: '/home' } })
    }
  }
}

function switchTab(t: ListType) {
  if (activeType.value === t) return
  activeType.value = t
  // 切换 Tab 时恢复筛选，避免"查看全部"状态带到其它 Tab 造成误解
  ignoreFilter.value = false
  if (!lists[t].length && states[t] !== 'nomore') load(t, true)
}

function open(a: Activity) {
  router.push(`/detail/${a.acid}`)
}

function goSettings() {
  router.push('/settings')
}

function refresh() {
  load(activeType.value, true)
}

/* ---------- 扫码签到 ---------- */
const scanning = ref(false)

/** 从扫码结果里同时取出 content 与 acid（签到码的 URL 里两者都有） */
function parseScan(text: string): { content: string; acid: string } {
  const t = text.trim()
  const cm = t.match(/[?&#]content=([^&#]+)/)
  const am = t.match(/[?&#]acid=([^&#]+)/)

  let content = ''
  if (cm) content = decodeURIComponent(cm[1])
  else if (/^\s*content=/i.test(t)) content = decodeURIComponent(t.replace(/^\s*content=/i, ''))
  else if (/^[0-9a-zA-Z]{32,}$/.test(t)) content = t

  return { content, acid: am ? decodeURIComponent(am[1]) : '' }
}

/** 相机与相册共用的后续处理 */
async function handleScannedText(text: string) {
  if (!text) return
  const { content, acid } = parseScan(text)

  if (!content) {
    alert('这不是签到二维码')
    return
  }

  // 与学校前端同一套过期判断，过期就不浪费一次请求
  const exp = signContentExpireAt(content)
  if (exp && exp.getTime() < Date.now()) {
    const p = (n: number) => String(n).padStart(2, '0')
    alert(
      `二维码已过期（有效期至 ${exp.getFullYear()}-${p(exp.getMonth() + 1)}-${p(exp.getDate())} ${p(exp.getHours())}:${p(exp.getMinutes())}）`
    )
    return
  }

  const r = await activitySignInOut(content)
  alert(r.msg)

  // 签到成功后进入对应活动详情
  if (r.ok && acid) {
    router.push(`/detail/${acid}`)
  }
}

async function doScan() {
  if (!Capacitor.isNativePlatform()) {
    alert('扫码签到仅在 App 内可用')
    return
  }
  if (scanning.value) return

  scanning.value = true
  try {
    // 相机与相册都在同一个扫码界面里，用户自行切换
    const res = await QrScan.scan()
    await handleScannedText(String(res?.text || ''))
  } catch (e: any) {
    const msg = String(e?.message || '')
    if (!/cancel/i.test(msg)) {
      alert(msg || '扫码失败')
    }
  } finally {
    scanning.value = false
  }
}

onMounted(async () => {
  // 老账号可能还没识别学院（旧版本只存了单数 college），进来补一次
  const acc = currentAccount.value
  if (acc && !acc.colleges?.length && !acc.college) {
    getUserDetail()
      .then((u) => {
        if (u?.zy) {
          const c = inferCollege(u.zy)
          setAccountProfile(acc.uid, { major: u.zy, colleges: c ? [c] : [] })
        }
      })
      .catch(() => {})
  }

  await load(activeType.value, true)
  await nextTick()
  if (sentinel.value) {
    observer = new IntersectionObserver(
      (entries) => {
        if (entries[0].isIntersecting && hasMore.value && states[activeType.value] === 'idle') {
          load(activeType.value)
        }
      },
      { rootMargin: '240px' }
    )
    observer.observe(sentinel.value)
  }
})

// 从设置页返回时，筛选条件变化会通过 computed 自动生效
</script>

<template>
  <div class="page home">
    <header class="hd">
      <div class="hd-left">
        <h1>第二课堂</h1>
        <p>{{ tabs.find((t) => t.key === activeType)?.hint }}</p>
      </div>
      <div class="hd-right">
        <button class="icon-btn" aria-label="刷新" @click="refresh">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M20 11a8 8 0 1 0-2.3 5.7"/><path d="M20 5v6h-6"/></svg>
        </button>
        <button class="avatar" @click="router.push('/mine')">
          <img v-if="currentAccount?.avatar" :src="currentAccount.avatar" alt="" />
          <span v-else>{{ accountLabel() }}</span>
        </button>
      </div>
    </header>

    <div class="search-row">
      <button class="search-entry" @click="router.push('/search')">
        <svg viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4.5 4.5"/></svg>
        <span>搜索活动名称</span>
      </button>
      <button class="scan-btn" :disabled="scanning" aria-label="扫码签到" @click="doScan">
        <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 8.5V5.5A1.5 1.5 0 0 1 5.5 4h3M15.5 4h3A1.5 1.5 0 0 1 20 5.5v3M20 15.5v3a1.5 1.5 0 0 1-1.5 1.5h-3M8.5 20h-3A1.5 1.5 0 0 1 4 18.5v-3"/>
          <path d="M4 12h16"/>
        </svg>
      </button>
    </div>

    <div class="seg">
      <button
        v-for="t in tabs"
        :key="t.key"
        class="seg-item"
        :class="{ on: activeType === t.key }"
        @click="switchTab(t.key)"
      >
        {{ t.label }}
      </button>
    </div>

    <div class="filter-line">
      <button class="filter-chip" @click="goSettings">
        <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M4 6h16M7 12h10M10 18h4"/></svg>
        <span class="ellipsis">
          {{ ignoreFilter ? '筛选已临时关闭' : settings.filterEnabled ? filterSummary : '未启用筛选' }}
        </span>
        <span v-if="hiddenCount > 0 && !ignoreFilter" class="minus">-{{ hiddenCount }}</span>
      </button>
      <span class="count" v-if="rawCount">
        <template v-if="hiddenCount > 0 && !ignoreFilter">{{ shown.length }} / {{ rawCount }} 个</template>
        <template v-else>{{ shown.length }} 个</template>
      </span>
    </div>

    <button
      v-if="hiddenCount > 0 || ignoreFilter"
      class="showall"
      @click="ignoreFilter = !ignoreFilter"
    >
      {{ ignoreFilter ? '恢复筛选' : `有 ${hiddenCount} 个被筛选隐藏，点此查看全部` }}
    </button>

    <div v-if="loadingFirst" class="list">
      <div v-for="i in 4" :key="i" class="sk-card">
        <div class="skeleton sk-img" />
        <div class="sk-body">
          <div class="skeleton sk-t1" />
          <div class="skeleton sk-t2" />
          <div class="skeleton sk-t3" />
        </div>
      </div>
    </div>

    <div v-else-if="errorMsg && !shown.length" class="empty">
      <span class="emoji">😕</span>
      <p>{{ errorMsg }}</p>
      <button class="btn btn-tonal btn-sm" @click="refresh">重试</button>
    </div>

    <div v-else-if="!shown.length" class="empty">
      <span class="emoji">🗂️</span>
      <p>暂时没有符合条件的活动</p>
      <button class="btn btn-ghost btn-sm" @click="goSettings">调整筛选</button>
    </div>

    <div v-else class="list">
      <ActivityCard v-for="a in shown" :key="a.acid" :a="a" @open="open" />
      <div ref="sentinel" class="sentinel">
        <span v-if="states[activeType] === 'loading'">加载中…</span>
        <span v-else-if="!hasMore">— 已加载全部 {{ rawCount }} 条 —</span>
        <button v-else class="btn btn-ghost btn-sm" @click="load(activeType)">加载更多</button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.home {
  padding: calc(var(--safe-top) + 14px) 14px 0;
}

.hd {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.hd-left h1 {
  margin: 0;
  font-size: 22px;
  font-weight: 800;
  letter-spacing: 0.3px;
}

.hd-left p {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--md-on-surface-3);
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.hd-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.icon-btn {
  width: 38px;
  height: 38px;
  border-radius: var(--radius-full);
  background: var(--md-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--md-on-surface-2);
  box-shadow: var(--shadow-1);
}

.avatar {
  width: 38px;
  height: 38px;
  border-radius: var(--radius-full);
  overflow: hidden;
  flex: none;
  background: var(--md-surface-2);
  color: var(--md-on-surface-2);
  font-size: 13px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--md-outline);
}

.avatar img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.seg {
  display: flex;
  gap: 6px;
  padding: 4px;
  background: var(--md-surface-2);
  border-radius: var(--radius-full);
  margin-bottom: 10px;
}

.search-row {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.search-entry {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 44px;
  padding: 0 14px;
  background: var(--md-surface);
  border-radius: var(--radius-full);
  box-shadow: var(--shadow-1);
  color: var(--md-on-surface-3);
  font-size: 13.5px;
  min-width: 0;
}

.scan-btn {
  flex: none;
  width: 44px;
  height: 44px;
  border-radius: var(--radius-full);
  background: var(--md-primary);
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--shadow-1);
}

.scan-btn:disabled {
  opacity: 0.6;
}

.scan-btn:active {
  transform: scale(0.94);
}

/* 扫码方式选择 */
.scan-mask {
  position: fixed;
  inset: 0;
  background: rgba(15, 23, 42, 0.45);
  display: flex;
  align-items: flex-end;
  justify-content: center;
  z-index: 120;
}

.scan-sheet {
  width: 100%;
  max-width: 640px;
  background: var(--md-surface);
  border-radius: var(--radius-xl) var(--radius-xl) 0 0;
  padding: 18px 18px calc(18px + var(--safe-bottom));
  animation: up 0.22s ease;
}

@keyframes up {
  from {
    transform: translateY(40px);
    opacity: 0.7;
  }
}

.scan-sheet h3 {
  margin: 0 0 14px;
  font-size: 16px;
  font-weight: 700;
}

.scan-opt {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px;
  margin-bottom: 9px;
  border-radius: var(--radius-md);
  background: var(--md-surface-1);
  text-align: left;
}

.scan-opt:active {
  background: var(--md-surface-2);
}

.so-ico {
  flex: none;
  width: 40px;
  height: 40px;
  border-radius: var(--radius-sm);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  display: flex;
  align-items: center;
  justify-content: center;
}

.so-txt {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.so-txt strong {
  font-size: 13.5px;
  font-weight: 650;
}

.so-txt em {
  font-style: normal;
  font-size: 11px;
  color: var(--md-on-surface-3);
}

.seg-item {
  flex: 1;
  height: 36px;
  border-radius: var(--radius-full);
  font-size: 13.5px;
  font-weight: 600;
  color: var(--md-on-surface-2);
  transition: all 0.18s ease;
}

.seg-item.on {
  background: var(--md-surface);
  color: var(--md-primary);
  box-shadow: var(--shadow-1);
}

.filter-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  padding: 0 2px;
}

.filter-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  max-width: 68%;
  padding: 0 11px;
  border-radius: var(--radius-full);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  font-size: 12px;
  font-weight: 600;
}

.filter-chip svg {
  flex: none;
}

.minus {
  flex: none;
  font-size: 10.5px;
  font-weight: 800;
  padding: 0 5px;
  border-radius: var(--radius-full);
  background: color-mix(in srgb, var(--md-primary) 20%, transparent);
}

.count {
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.showall {
  width: 100%;
  padding: 9px 12px;
  margin-bottom: 10px;
  border-radius: var(--radius-sm);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  font-size: 12px;
  font-weight: 600;
  text-align: center;
}

.list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sentinel {
  padding: 16px 0 6px;
  text-align: center;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.sk-card {
  display: flex;
  gap: 12px;
  padding: 12px;
  background: var(--md-surface);
  border-radius: var(--radius-lg);
}

.sk-img {
  width: 92px;
  height: 92px;
  flex: none;
  border-radius: var(--radius-md);
}

.sk-body {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-top: 4px;
}

.sk-t1 {
  height: 15px;
  width: 82%;
}
.sk-t2 {
  height: 12px;
  width: 55%;
}
.sk-t3 {
  height: 12px;
  width: 40%;
  margin-top: auto;
}
</style>
