<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getOrgDetail, getOrgMembers, getOrgScores } from '@/api'

const route = useRoute()
const router = useRouter()
const zzbh = String(route.params.zzbh || '')

const info = ref<any>(null)
const members = ref<any[]>([])
const scores = ref<any[]>([])
const loading = ref(true)
const tab = ref<'mem' | 'score'>('mem')
const scoreLoading = ref(false)
const scoreError = ref('')

/** 能否看全班成绩单完全由服务端的 isAdmin 决定，客户端不做判断只做展示控制 */
const isAdmin = computed(() => !!info.value?.isAdmin)

/** 成员排序：辅导员 → 班长/团支书 → 其他职务 → 学生 */
const sortedMembers = computed(() => {
  const rank = (r: string) => {
    const s = String(r || '')
    if (!s || s === '学生') return 99
    if (s.includes('辅导员')) return 0
    if (s.includes('班长') || s.includes('团支书')) return 1
    return 2
  }
  return [...members.value].sort((a, b) => rank(a.JSMC) - rank(b.JSMC))
})

/**
 * 成绩单：接口本身没有名次，按总学时降序后自己编号。
 * ALLXS 总学时 / SUMXS 基础 / SUMFZXS 发展
 */
const ranked = computed(() =>
  [...scores.value]
    .sort((a, b) => (Number(b.ALLXS) || 0) - (Number(a.ALLXS) || 0))
    .map((s, i) => ({ ...s, rank: i + 1 }))
)

function isLead(role: string) {
  const s = String(role || '')
  return s.includes('辅导员') || s.includes('班长') || s.includes('团支书')
}

/**
 * getOrgCj 每页 20 条，只取第 0 页会漏人（班级常有 30+ 人）。
 * 循环翻页直到返回空或不足一页；上限 20 页防死循环。
 */
async function loadAllScores() {
  const all: any[] = []
  for (let p = 0; p < 20; p++) {
    const page = await getOrgScores(zzbh, p)
    if (!page.length) break
    all.push(...page)
    if (page.length < 20) break
  }
  scores.value = all
}

/** 成员同理，orgMem 也是分页的 */
async function loadAllMembers() {
  const all: any[] = []
  for (let p = 0; p < 20; p++) {
    const r = await getOrgMembers(zzbh, p)
    if (!r.mem.length) break
    all.push(...r.mem)
    if (r.mem.length < 20) break
  }
  members.value = all
}

async function loadScores() {
  if (scoreLoading.value) return
  scoreLoading.value = true
  scoreError.value = ''
  try {
    await loadAllScores()
  } catch (e: any) {
    if (e?.name === 'SessionExpiredError') {
      router.replace({ path: '/login', query: { auto: '1', redirect: route.fullPath } })
      return
    }
    scoreError.value = e?.message || '成绩单加载失败'
  } finally {
    scoreLoading.value = false
  }
}

async function load() {
  loading.value = true
  try {
    const [d, m] = await Promise.all([
      getOrgDetail(zzbh).catch(() => null),
      loadAllMembers().catch(() => {
        members.value = []
      })
    ])
    info.value = d
    if (d?.isAdmin) loadScores()
  } catch (e: any) {
    if (e?.name === 'SessionExpiredError') {
      router.replace({ path: '/login', query: { auto: '1', redirect: route.fullPath } })
    }
  } finally {
    loading.value = false
  }
}

function switchTab(t: 'mem' | 'score') {
  tab.value = t
}

onMounted(load)
</script>

<template>
  <div class="page-plain orgd">
    <header class="hd">
      <button class="back" @click="router.back()">
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="m14.5 5-7 7 7 7"/></svg>
      </button>
      <h1>{{ info?.ZZMC || '组织' }}</h1>
    </header>

    <div class="wrap">
      <div v-if="loading" class="tip-line">加载中…</div>

      <template v-else>
        <!-- 组织信息 -->
        <div class="org-head">
          <img v-if="info?.ZZLOGO" :src="info.ZZLOGO" class="head-logo" alt="" />
          <span v-else class="head-logo ph">{{ (info?.ZZMC || '?').slice(-2) }}</span>
          <div class="head-main">
            <h2>{{ info?.ZZMC || '—' }}</h2>
            <p>{{ info?.PMC || '' }}</p>
            <p class="head-meta">
              {{ info?.cys || members.length }} 位成员
              <span v-if="isAdmin" class="badge-admin">管理员</span>
            </p>
          </div>
        </div>

        <!-- 切换 -->
        <div class="seg">
          <button class="seg-item" :class="{ on: tab === 'mem' }" @click="switchTab('mem')">
            成员 {{ members.length }}
          </button>
          <button class="seg-item" :class="{ on: tab === 'score' }" @click="switchTab('score')">
            班级成绩单
          </button>
        </div>

        <!-- 成员 -->
        <div v-if="tab === 'mem'" class="mem-list">
          <div v-for="(m, i) in sortedMembers" :key="m.XM + i" class="mem-row">
            <img v-if="m.IMG && !m.IMG.endsWith('.cn')" :src="m.IMG" class="mem-av" alt="" />
            <span v-else class="mem-av ph">{{ (m.XM || '?').slice(0, 1) }}</span>
            <span class="mem-name">{{ m.XM }}</span>
            <span class="mem-role" :class="{ lead: isLead(m.JSMC) }">{{ m.JSMC || '成员' }}</span>
          </div>
          <p v-if="!sortedMembers.length" class="tip-line">暂无成员数据</p>
        </div>

        <!-- 成绩单 -->
        <div v-else>
          <div v-if="!isAdmin" class="locked">
            <span class="lock-ico">🔒</span>
            <p>全班成绩单仅对组织管理员开放</p>
            <span class="lock-sub">通常由班长、团支书或辅导员查看</span>
          </div>

          <div v-else-if="scoreLoading" class="tip-line">加载中…</div>

          <div v-else-if="scoreError" class="tip-line">{{ scoreError }}</div>

          <div v-else-if="!ranked.length" class="tip-line">暂无成绩数据</div>

          <div v-else class="score-list">
            <div class="score-hd">
              <span class="col-rk">名次</span>
              <span class="col-who">学生</span>
              <span class="col-num">总学时</span>
            </div>
            <div
              v-for="s in ranked"
              :key="s.XH"
              class="score-row"
              :class="{ top: s.rank <= 3 }"
            >
              <span class="rk" :class="`r${s.rank}`">{{ s.rank }}</span>
              <div class="who">
                <strong>{{ s.XM }}</strong>
                <span>{{ s.XH }}</span>
              </div>
              <div class="nums">
                <strong>{{ s.ALLXS }}</strong>
                <span>基 {{ s.SUMXS }} · 发 {{ s.SUMFZXS }}</span>
              </div>
            </div>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.orgd {
  padding-bottom: 30px;
}

.hd {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 16px 10px;
}

.hd h1 {
  font-size: 19px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.back {
  flex: none;
  width: 34px;
  height: 34px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-full);
  color: var(--md-on-surface-2);
}

.wrap {
  padding: 4px 16px;
}

.tip-line {
  padding: 24px 0;
  text-align: center;
  font-size: 12.5px;
  color: var(--md-on-surface-3);
}

/* 组织头部 */
.org-head {
  display: flex;
  gap: 12px;
  align-items: center;
  padding: 14px;
  margin-bottom: 12px;
  border-radius: var(--radius-md);
  background: var(--md-surface);
  box-shadow: var(--shadow-1);
}

.head-logo {
  flex: none;
  width: 52px;
  height: 52px;
  border-radius: var(--radius-sm);
  object-fit: cover;
  background: var(--md-surface-2);
}

.head-logo.ph {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 14px;
  font-weight: 700;
  color: var(--md-on-surface-3);
}

.head-main {
  min-width: 0;
}

.head-main h2 {
  font-size: 16px;
  font-weight: 700;
}

.head-main p {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.head-meta {
  display: flex;
  align-items: center;
  gap: 6px;
}

.badge-admin {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: var(--radius-full);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
}

/* 切换 */
.seg {
  display: flex;
  gap: 6px;
  margin-bottom: 12px;
  padding: 4px;
  background: var(--md-surface-2);
  border-radius: var(--radius-full);
}

.seg-item {
  flex: 1;
  height: 34px;
  border-radius: var(--radius-full);
  font-size: 13px;
  font-weight: 600;
  color: var(--md-on-surface-2);
}

.seg-item.on {
  background: var(--md-surface);
  color: var(--md-primary);
  box-shadow: var(--shadow-1);
}

/* 成员 */
.mem-list {
  display: flex;
  flex-direction: column;
  gap: 1px;
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--md-surface);
  box-shadow: var(--shadow-1);
}

.mem-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 13px;
  background: var(--md-surface);
}

.mem-av {
  flex: none;
  width: 32px;
  height: 32px;
  border-radius: 50%;
  object-fit: cover;
  background: var(--md-surface-2);
}

.mem-av.ph {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
  color: var(--md-on-surface-3);
}

.mem-name {
  flex: 1;
  font-size: 13.5px;
  font-weight: 550;
}

.mem-role {
  flex: none;
  font-size: 10.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: var(--radius-full);
  background: var(--md-surface-2);
  color: var(--md-on-surface-3);
}

.mem-role.lead {
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
}

/* 成绩单 */
.locked {
  padding: 40px 20px;
  text-align: center;
  border-radius: var(--radius-md);
  background: var(--md-surface);
  box-shadow: var(--shadow-1);
}

.lock-ico {
  font-size: 26px;
}

.locked p {
  margin: 10px 0 4px;
  font-size: 13.5px;
  font-weight: 600;
}

.lock-sub {
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.score-list {
  border-radius: var(--radius-md);
  overflow: hidden;
  background: var(--md-surface);
  box-shadow: var(--shadow-1);
}

.score-hd {
  display: flex;
  align-items: center;
  padding: 9px 13px;
  font-size: 10.5px;
  font-weight: 700;
  color: var(--md-on-surface-3);
  background: var(--md-surface-1);
  letter-spacing: 0.3px;
}

.col-rk {
  width: 34px;
}

.col-who {
  flex: 1;
}

.col-num {
  text-align: right;
}

.score-row {
  display: flex;
  align-items: center;
  padding: 10px 13px;
  border-top: 1px solid var(--md-outline);
}

.score-row.top {
  background: color-mix(in srgb, var(--md-primary) 4%, transparent);
}

.rk {
  flex: none;
  width: 34px;
  font-size: 13px;
  font-weight: 800;
  color: var(--md-on-surface-3);
  font-variant-numeric: tabular-nums;
}

.rk.r1 {
  color: #d97706;
}

.rk.r2 {
  color: #64748b;
}

.rk.r3 {
  color: #b45309;
}

.who {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.who strong {
  font-size: 13.5px;
  font-weight: 600;
}

.who span {
  font-size: 10.5px;
  color: var(--md-on-surface-3);
  font-variant-numeric: tabular-nums;
}

.nums {
  flex: none;
  text-align: right;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.nums strong {
  font-size: 15px;
  font-weight: 800;
  color: var(--md-primary);
  font-variant-numeric: tabular-nums;
}

.nums span {
  font-size: 10px;
  color: var(--md-on-surface-3);
  font-variant-numeric: tabular-nums;
}
</style>
