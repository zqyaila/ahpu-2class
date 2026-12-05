<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { goBack } from '@/nav'
import { Capacitor } from '@capacitor/core'
import { LocalNotifications } from '@capacitor/local-notifications'
import { settings, resetSettings, humanMinutes } from '@/store/settings'
import { currentAccount, setAccountProfile } from '@/store/account'
import CoEnrolPicker from '@/components/CoEnrolPicker.vue'
import { newPush, checkNow as checkNewNow, channelState, openSystemNotificationSettings } from '@/newPush'
import { extractColleges, knownOrgNames } from '@/data/colleges'
import { ensureChannel, pendingList as fetchPending, type PendingItem } from '@/notify'
import { fetchLatestRelease, compareVersion, formatSize } from '@/api/update'
import { registerPlugin } from '@capacitor/core'
import pkg from '../../package.json'

const router = useRouter()
const APP_VERSION = pkg.version
const AppUpdate = registerPlugin<any>('AppUpdate')

/* ---------- 新活动推送 ---------- */
const checkingNew = ref(false)
const newPushMsg = ref('')
/** 渠道重要性：4/5 才会在顶部弹横幅，3 只进通知栏，2 以下静默 */
const chImportance = ref(-1)
const chEnabled = ref(true)
const isNative = Capacitor.isNativePlatform()

/** 横幅有没有弹，取决于系统里这个渠道的等级和「悬浮通知」开关，读出来直说 */
const chState = computed(() => {
  if (!isNative) return { tone: '', text: '' }
  if (!chEnabled.value) return { tone: 'warn', text: '系统通知被关掉了，点右边去打开' }
  if (chImportance.value >= 4) return { tone: 'ok', text: '通知等级：高（会从顶部弹出）' }
  if (chImportance.value === 3)
    return { tone: 'warn', text: '通知等级被降成「默认」，只会进通知栏，不会弹横幅' }
  if (chImportance.value > 0) return { tone: 'warn', text: '通知被静音了，去系统里调回「高」' }
  return { tone: '', text: '' }
})

async function refreshChannel() {
  const s = await channelState()
  if (!s) return
  chEnabled.value = s.enabled
  chImportance.value = s.importance
}

async function doCheckNew() {
  if (checkingNew.value) return
  checkingNew.value = true
  newPushMsg.value = ''
  try {
    const r = await checkNewNow(true)
    newPushMsg.value = r.ok ? (r.found ? `新 ${r.found} 个` : r.msg || '暂无新的') : r.msg
  } finally {
    checkingNew.value = false
    refreshChannel()
    setTimeout(() => (newPushMsg.value = ''), 5000)
  }
}

/* ---------- 检查更新 ---------- */
const checking = ref(false)

async function doCheckUpdate() {
  if (checking.value) return
  checking.value = true
  try {
    const r = await fetchLatestRelease()
    if (!r) {
      alert('检查失败，请确认网络可用后重试')
      return
    }
    if (compareVersion(r.version, APP_VERSION) <= 0) {
      alert(`已是最新版本 v${APP_VERSION}`)
      return
    }

    const size = formatSize(r.size)
    const notes = r.notes ? `\n\n${r.notes.slice(0, 500)}` : ''
    const go = confirm(
      `发现新版本 v${r.version}${size ? `（${size}）` : ''}${notes}\n\n是否前往下载？`
    )
    if (!go) return

    if (Capacitor.isNativePlatform()) {
      await AppUpdate.openUrl({ url: r.apkUrl })
    } else {
      window.open(r.apkUrl, '_blank')
    }
  } catch (e: any) {
    alert(e?.message || '检查更新失败')
  } finally {
    checking.value = false
  }
}

const XQ_OPTIONS = ['本部', '国际工程师学院']
const MXDX_OPTIONS = ['全体学生', '内部成员', '自定义']

/* ---------- 通知权限 ---------- */
type PermState = 'unknown' | 'granted' | 'denied' | 'prompt' | 'unsupported'
const perm = ref<PermState>('unknown')
const permBusy = ref(false)
const pendings = ref<PendingItem[]>([])
const pendingLoading = ref(false)

function fmtAt(d: Date | null): string {
  if (!d) return '—'
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

async function refreshPending() {
  pendingLoading.value = true
  try {
    pendings.value = await fetchPending()
  } finally {
    pendingLoading.value = false
  }
}

const permText = computed(() => {
  switch (perm.value) {
    case 'granted':
      return '已开启，提醒可以正常送达'
    case 'denied':
      return '已被拒绝，请到系统设置中手动开启'
    case 'prompt':
      return '尚未授权，点右侧按钮申请'
    case 'unsupported':
      return '当前环境不支持（仅 App 内有效）'
    default:
      return '正在检查…'
  }
})

async function refreshPerm() {
  if (!Capacitor.isNativePlatform()) {
    perm.value = 'unsupported'
    return
  }
  try {
    const r = await LocalNotifications.checkPermissions()
    perm.value = (r.display as PermState) || 'prompt'
  } catch {
    perm.value = 'unknown'
  }
  if (perm.value === 'granted') refreshPending()
}

async function askPerm() {
  if (!Capacitor.isNativePlatform() || permBusy.value) return
  permBusy.value = true
  try {
    const r = await LocalNotifications.requestPermissions()
    perm.value = (r.display as PermState) || 'denied'
    if (r.display === 'granted') {
      await ensureChannel()
      await refreshPending()
    }
  } catch {
    /* 忽略 */
  } finally {
    permBusy.value = false
  }
}

onMounted(refreshPerm)
onMounted(refreshChannel)

/* ---------- 学院 ---------- */
const myColleges = computed<string[]>(() => {
  const a = currentAccount.value
  if (!a) return []
  if (a.colleges?.length) return a.colleges
  return a.college ? [a.college] : []
})
const major = computed(() => currentAccount.value?.major || '')
const collegeOptions = computed(() => extractColleges(knownOrgNames()))

function toggleCollege(c: string) {
  const acc = currentAccount.value
  if (!acc) return
  const cur = [...myColleges.value]
  const i = cur.indexOf(c)
  if (i >= 0) cur.splice(i, 1)
  else cur.push(c)
  setAccountProfile(acc.uid, { colleges: cur })
}

function toggle(arr: string[], v: string) {
  const i = arr.indexOf(v)
  if (i >= 0) arr.splice(i, 1)
  else arr.push(v)
}

function applyTheme(t: 'light' | 'dark' | 'auto') {
  settings.theme = t
  const dark = t === 'dark' || (t === 'auto' && matchMedia('(prefers-color-scheme: dark)').matches)
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', dark ? '#0f172a' : '#2563EB')
}

/* 折叠状态：默认收起，避免一屏塞满标签 */
const showFilter = ref(false)
const showPending = ref(false)

const filterDesc = computed(() => {
  const p: string[] = []
  if (myColleges.value.length) p.push(myColleges.value.join('、'))
  if (settings.xq.length) p.push(settings.xq.join('、'))
  if (settings.mxdx.length) p.push(settings.mxdx.join('、'))
  return p.length ? p.join(' · ') : '未设置条件'
})

function doReset() {
  if (confirm('恢复默认设置？筛选条件会被清空。')) resetSettings()
}
</script>

<template>
  <div class="page-plain settings">
    <header class="hd">
      <button class="back" @click="goBack()">
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="m14.5 5-7 7 7 7"/></svg>
      </button>
      <h1>设置</h1>
    </header>

    <div class="wrap">
      <!-- 筛选 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>活动筛选</h2>
          <label class="switch">
            <input v-model="settings.filterEnabled" type="checkbox" />
            <span class="slider" />
          </label>
        </div>
        <p class="sec-desc">{{ filterDesc }}</p>

        <button class="fold-row" @click="showFilter = !showFilter">
          <span class="fold-text">筛选条件</span>
          <span class="fold-val">{{ myColleges.length ? `${myColleges.length} 个学院` : '不限学院' }}</span>
          <svg class="fold-chev" :class="{ open: showFilter }" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="m6 9 6 6 6-6"/></svg>
        </button>

        <div v-show="showFilter" class="fold-body">
        <div class="field">
          <label>我的学院<span class="hint-inline">可多选</span></label>
          <div class="chips chips-scroll">
            <button
              v-for="c in collegeOptions"
              :key="c"
              class="chip-opt"
              :class="{ on: myColleges.includes(c) }"
              @click="toggleCollege(c)"
            >
              {{ c.replace('学院', '') }}
            </button>
          </div>
          <span class="hint" v-if="major">已根据专业「{{ major }}」自动识别，可多选</span>
          <span class="hint" v-else>未识别到专业，请选择所在学院（可多选）</span>
          <span class="hint" v-if="!myColleges.length">当前不限学院，会显示所有活动</span>
        </div>

        <div class="field">
          <label>校区</label>
          <div class="chips">
            <button
              v-for="o in XQ_OPTIONS"
              :key="o"
              class="chip-opt"
              :class="{ on: settings.xq.includes(o) }"
              @click="toggle(settings.xq, o)"
            >
              {{ o }}
            </button>
          </div>
          <span class="hint">不选表示不限校区</span>
        </div>

        <div class="field">
          <label>面向对象</label>
          <div class="chips">
            <button
              v-for="o in MXDX_OPTIONS"
              :key="o"
              class="chip-opt"
              :class="{ on: settings.mxdx.includes(o) }"
              @click="toggle(settings.mxdx, o)"
            >
              {{ o }}
            </button>
          </div>
          <span class="hint">不选表示不限对象</span>
        </div>
        </div>
      </section>

      <!-- 通知 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>通知提醒</h2>
        </div>

        <div class="perm" :class="perm">
          <div class="perm-l">
            <span class="perm-t">
              通知权限
              <span class="perm-badge" :class="perm">
                {{ perm === 'granted' ? '已开启' : perm === 'denied' ? '已拒绝' : perm === 'unsupported' ? '不适用' : '未授权' }}
              </span>
            </span>
            <span class="perm-d">{{ permText }}</span>
          </div>
          <button
            v-if="perm !== 'granted' && perm !== 'unsupported'"
            class="btn btn-tonal btn-sm"
            :disabled="permBusy || perm === 'unknown'"
            @click="askPerm"
          >
            {{ permBusy ? '申请中…' : '去授权' }}
          </button>
        </div>

        <div v-if="perm === 'granted'">
          <button class="fold-row" @click="showPending = !showPending">
            <span class="fold-text">待触发提醒</span>
            <span class="fold-val">{{ pendings.length }} 条</span>
            <svg class="fold-chev" :class="{ open: showPending }" viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="m6 9 6 6 6-6"/></svg>
          </button>

          <div v-show="showPending" class="fold-body">
            <div class="pending-box">
              <div class="pending-hd">
                <span>已排期</span>
                <button class="mini" :disabled="pendingLoading" @click="refreshPending">
                  {{ pendingLoading ? '…' : '刷新' }}
                </button>
              </div>
              <p v-if="!pendings.length" class="pending-empty">
                暂无排期。到活动详情页点右上角铃铛设置提醒。
              </p>
              <div v-else class="pending-items">
                <div v-for="p in pendings.slice(0, 6)" :key="p.id" class="pending-item">
                  <span class="pi-t ellipsis">{{ p.title }}</span>
                  <span class="pi-time">{{ fmtAt(p.at) }}</span>
                </div>
                <p v-if="pendings.length > 6" class="pending-empty">
                  还有 {{ pendings.length - 6 }} 条…
                </p>
              </div>
            </div>
          </div>
        </div>

        <div class="row">
          <div class="row-l">
            <span class="row-t">报名开始提醒</span>
            <span class="row-d">活动开放报名前通知</span>
          </div>
          <label class="switch">
            <input v-model="settings.notifyEnrolStart" type="checkbox" />
            <span class="slider" />
          </label>
        </div>

        <div class="row">
          <div class="row-l">
            <span class="row-t">活动开始提醒</span>
            <span class="row-d">活动开始前通知</span>
          </div>
          <label class="switch">
            <input v-model="settings.notifyActStart" type="checkbox" />
            <span class="slider" />
          </label>
        </div>

        <div class="row">
          <div class="row-l">
            <span class="row-t">默认提前量</span>
            <span class="row-d">单个活动可在详情页单独覆盖</span>
          </div>
        </div>

        <div class="num-row">
          <span>报名前</span>
          <input v-model.number="settings.enrolLeadMinutes" type="number" min="0" />
          <span class="unit">分钟（{{ humanMinutes(settings.enrolLeadMinutes) }}）</span>
        </div>
        <div class="num-row">
          <span>活动前</span>
          <input v-model.number="settings.actLeadMinutes" type="number" min="0" />
          <span class="unit">分钟（{{ humanMinutes(settings.actLeadMinutes) }}）</span>
        </div>
      </section>

      <!-- 新活动推送 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>新活动推送</h2>
          <label class="switch">
            <input v-model="newPush.on" type="checkbox" />
            <span class="slider" />
          </label>
        </div>
        <p class="sec-desc">
          筛选范围内出现「可报名」或「即将可报名」的新活动时推一条通知，带活动名称、级别、时间和学时。
          后台约每 {{ newPush.minutes }} 分钟拿一次最新列表跟上次对比，差异才推；系统省电策略下可能更久。
        </p>

        <div class="num-row">
          <span>检查间隔</span>
          <input v-model.number="newPush.minutes" type="number" min="15" step="15" />
          <span class="unit">分钟</span>
        </div>

        <button class="link-row" :disabled="checkingNew || !newPush.on" @click="doCheckNew">
          <span>{{ checkingNew ? '检查中…' : '立即检查一次' }}</span>
          <span class="arrow">{{ newPushMsg || '›' }}</span>
        </button>

        <button
          v-if="isNative && chState.text"
          class="link-row"
          @click="openSystemNotificationSettings"
        >
          <span :class="{ 'ch-warn': chState.tone === 'warn' }">{{ chState.text }}</span>
          <span class="arrow">去设置 ›</span>
        </button>

        <p class="sec-desc">
          两类都会盯：已经能报名的、以及报名还没开始但已发布的（会告诉你什么时候开抢）。
          第一次开启或改了筛选条件，只把当前活动记成已知，不会一下子推几十条；
          之后只在出现新面孔、或某个活动刚开放报名时才推。
        </p>
        <p class="sec-desc">
          想让它像聊天软件那样从顶部弹出，还需要在系统里把「新活动」这个通知类别设成
          「高」或打开「悬浮通知 / 横幅」。系统里改过的渠道，App 这边没法替你改回去，
          上面那行会如实告诉你当前是什么状态。
        </p>
      </section>

      <!-- 共同报名 -->
      <section class="card sec">
        <CoEnrolPicker
          title="共同报名"
          desc="勾上的账号会在你点「报名」时和你同时提交；自动报名抢上后也会替他们补一次。换活动想临时改，在活动详情页也能直接勾。"
          empty-text="还没有别的账号。在首页点右上角头像 →「＋ 添加」，登录第二个账号后就能一起报名了。"
        />
      </section>

      <!-- 保活 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>后台保活</h2>
        </div>
        <p class="sec-desc">
          开抢自动报名要 App 活到那一刻才有意义。这里管守护服务和几项系统授权。
        </p>
        <button class="link-row" @click="router.push('/keepalive')">
          <span>保活设置</span>
          <span class="arrow">›</span>
        </button>
      </section>

      <!-- 刷新 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>数据刷新</h2>
        </div>
        <div class="num-row">
          <span>前台刷新</span>
          <input v-model.number="settings.refreshForeground" type="number" min="30" step="30" />
          <span class="unit">秒</span>
        </div>
        <div class="num-row">
          <span>后台刷新</span>
          <input v-model.number="settings.refreshBackground" type="number" min="15" step="15" />
          <span class="unit">分钟</span>
        </div>
      </section>

      <!-- 外观 -->
      <section class="card sec">
        <div class="sec-hd">
          <h2>外观</h2>
        </div>
        <div class="chips">
          <button class="chip-opt" :class="{ on: settings.theme === 'light' }" @click="applyTheme('light')">浅色</button>
          <button class="chip-opt" :class="{ on: settings.theme === 'dark' }" @click="applyTheme('dark')">深色</button>
          <button class="chip-opt" :class="{ on: settings.theme === 'auto' }" @click="applyTheme('auto')">跟随系统</button>
        </div>
      </section>

      <!-- 其他 -->
      <section class="card sec">
        <button class="link-row" @click="router.push('/accounts')">
          <span>账号管理</span>
          <span class="arrow">›</span>
        </button>
        <button class="link-row" :disabled="checking" @click="doCheckUpdate">
          <span>检查更新</span>
          <span class="arrow">{{ checking ? '检查中…' : `v${APP_VERSION}` }}</span>
        </button>
        <button class="link-row danger" @click="doReset">
          <span>恢复默认设置</span>
          <span class="arrow">›</span>
        </button>
      </section>

      <p class="about">
        二课助手 v{{ APP_VERSION }}<br />
        非官方客户端，数据来自安徽工程大学第二课堂系统<br />
        登录信息仅存储在本机
      </p>
    </div>
  </div>
</template>

<style scoped>
.settings {
  padding-bottom: 30px;
}

.hd {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: calc(var(--safe-top) + 12px) 14px 10px;
}

.back {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: var(--md-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--shadow-1);
  color: var(--md-on-surface);
}

.hd h1 {
  margin: 0;
  font-size: 19px;
  font-weight: 800;
}

.wrap {
  padding: 0 14px;
}

.sec {
  padding: 16px;
  margin-bottom: 12px;
}

.sec-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sec-hd h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
}

.sec-desc {
  margin: 4px 0 12px;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

/* 折叠行：默认收起，减少一屏的信息量 */
.fold-row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 0 5px;
  font-size: 12.5px;
  color: var(--md-on-surface-2);
  text-align: left;
}

.fold-text {
  flex: none;
  font-weight: 600;
}

.fold-val {
  flex: 1;
  min-width: 0;
  text-align: right;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fold-chev {
  flex: none;
  color: var(--md-on-surface-3);
  transition: transform 0.2s;
}

.fold-chev.open {
  transform: rotate(180deg);
}

.fold-body {
  padding-top: 6px;
  animation: foldIn 0.18s ease;
}

@keyframes foldIn {
  from {
    opacity: 0;
    transform: translateY(-4px);
  }
}

/* 学院标签较多时在内部滚动，不把页面撑长 */
.chips-scroll {
  max-height: 128px;
  overflow-y: auto;
  padding-right: 2px;
}

.field {
  margin-bottom: 14px;
}

.field label {
  display: block;
  font-size: 12.5px;
  color: var(--md-on-surface-2);
  margin-bottom: 7px;
  font-weight: 600;
}

.hint-inline {
  margin-left: 6px;
  font-size: 10.5px;
  font-weight: 400;
  color: var(--md-on-surface-3);
}

.field input {
  width: 100%;
  height: 42px;
  padding: 0 12px;
  border: 1px solid var(--md-outline);
  border-radius: var(--radius-sm);
  background: var(--md-surface-1);
  font-size: 13.5px;
  outline: none;
}

.field input:focus {
  border-color: var(--md-primary);
}

.select-wrap {
  position: relative;
}

.select-wrap select {
  width: 100%;
  height: 42px;
  padding: 0 34px 0 12px;
  border: 1px solid var(--md-outline);
  border-radius: var(--radius-sm);
  background: var(--md-surface-1);
  font-size: 13.5px;
  color: var(--md-on-surface);
  outline: none;
  appearance: none;
  -webkit-appearance: none;
}

.select-wrap select:focus {
  border-color: var(--md-primary);
}

.select-wrap svg {
  position: absolute;
  right: 11px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--md-on-surface-3);
  pointer-events: none;
}

.hint {
  display: block;
  font-size: 11px;
  color: var(--md-on-surface-3);
  margin-top: 5px;
}

.chips {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.chip-opt {
  height: 34px;
  padding: 0 15px;
  border-radius: var(--radius-full);
  background: var(--md-surface-2);
  color: var(--md-on-surface-2);
  font-size: 12.5px;
  font-weight: 600;
  border: 1px solid transparent;
  transition: all 0.15s;
}

.chip-opt.on {
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  border-color: var(--md-primary);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 0;
  border-bottom: 1px solid var(--md-outline);
}

/* 通知权限卡片 */
.perm {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 12px;
  margin-bottom: 6px;
  border-radius: var(--radius-sm);
  background: var(--md-surface-1);
}

.perm.denied {
  background: var(--md-error-container);
}

.perm.granted {
  background: var(--md-success-container);
}

.perm-l {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.perm-t {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 650;
}

.perm-badge {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: var(--radius-full);
  background: var(--md-surface-3);
  color: var(--md-on-surface-2);
}

.perm-badge.granted {
  background: var(--md-success);
  color: #fff;
}

.perm-badge.denied {
  background: var(--md-error);
  color: #fff;
}

.perm-d {
  font-size: 11px;
  color: var(--md-on-surface-3);
  line-height: 1.5;
}

/* 待触发提醒 */
.pending-box {
  margin: 4px 0 10px;
  padding: 11px 12px;
  border-radius: var(--radius-sm);
  background: var(--md-surface-1);
}

.pending-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 650;
  color: var(--md-on-surface-2);
  margin-bottom: 8px;
}

.mini {
  font-size: 11px;
  font-weight: 600;
  color: var(--md-primary);
  padding: 2px 8px;
  border-radius: var(--radius-full);
  background: var(--md-primary-container);
}

.pending-empty {
  font-size: 11px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
  margin: 0;
}

.pending-items {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pending-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
}

.pi-t {
  flex: 1;
  min-width: 0;
  color: var(--md-on-surface-2);
}

.pi-time {
  flex: none;
  font-weight: 700;
  color: var(--md-primary);
  font-variant-numeric: tabular-nums;
}

.row-l {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.row-t {
  font-size: 13.5px;
  font-weight: 600;
}

.row-d {
  font-size: 11px;
  color: var(--md-on-surface-3);
}

.num-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 0;
  font-size: 13px;
  color: var(--md-on-surface-2);
}

.num-row input {
  width: 74px;
  height: 36px;
  text-align: center;
  border: 1px solid var(--md-outline);
  border-radius: var(--radius-sm);
  background: var(--md-surface-1);
  font-weight: 700;
  outline: none;
}

.unit {
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

/* 开关 */
.switch {
  position: relative;
  width: 46px;
  height: 27px;
  flex: none;
}

.switch input {
  opacity: 0;
  width: 0;
  height: 0;
}

.slider {
  position: absolute;
  inset: 0;
  background: var(--md-surface-3);
  border-radius: var(--radius-full);
  transition: 0.2s;
  cursor: pointer;
}

.slider::before {
  content: '';
  position: absolute;
  width: 21px;
  height: 21px;
  left: 3px;
  top: 3px;
  background: #fff;
  border-radius: 50%;
  transition: 0.2s;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.2);
}

.switch input:checked + .slider {
  background: var(--md-primary);
}

.switch input:checked + .slider::before {
  transform: translateX(19px);
}

.link-row {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 13px 0;
  font-size: 14px;
  border-bottom: 1px solid var(--md-outline);
}

.link-row:last-child {
  border-bottom: none;
}

.link-row.danger {
  color: var(--md-error);
}

/* 渠道被系统降级时的提示：比普通说明更显眼，但不至于像报错 */
.ch-warn {
  color: var(--md-error);
}

.arrow {
  color: var(--md-on-surface-3);
}

.about {
  text-align: center;
  font-size: 11px;
  line-height: 1.7;
  color: var(--md-on-surface-3);
  margin: 18px 0 0;
}
</style>
