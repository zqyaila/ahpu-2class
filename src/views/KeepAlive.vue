<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { goBack } from '@/nav'
import { lastSessionFailure, type SessionFailure } from '@/session'
import {
  KEEPALIVE_NATIVE,
  ITEM_TEXT,
  keepAliveStatus,
  fixItem,
  setGuard,
  setRevive,
  lastCrash,
  clearCrash,
  openAppDetails,
  type KeepAliveKey,
  type KeepAliveStatus,
  type CrashInfo
} from '@/keepalive'

const router = useRouter()

const status = ref<KeepAliveStatus | null>(null)
const loading = ref(true)
const busy = ref(false)
const crash = ref<CrashInfo | null>(null)
const showStack = ref(false)
/** 最近一次自动重登失败的原因，用来判断卡在哪一步 */
const sessionFail = ref<SessionFailure | null>(null)

/** 三项可以查状态的授权 */
const rows = computed(() => {
  const s = status.value
  if (!s) return []
  return [
    { key: 'overlay' as KeepAliveKey, ok: s.overlay },
    { key: 'battery' as KeepAliveKey, ok: s.battery },
    { key: 'exact' as KeepAliveKey, ok: s.exact }
  ]
})

const missingCount = computed(() => rows.value.filter((r) => !r.ok).length)

async function load() {
  status.value = await keepAliveStatus()
  loading.value = false
}

async function loadCrash() {
  crash.value = await lastCrash()
}

function onVisible() {
  // 从系统设置页回来时刷新，否则用户明明授权了这里还显示"未开启"
  if (!document.hidden) {
    load()
    sessionFail.value = lastSessionFailure()
  }
}

onMounted(() => {
  load()
  loadCrash()
  sessionFail.value = lastSessionFailure()
  document.addEventListener('visibilitychange', onVisible)
})

onUnmounted(() => document.removeEventListener('visibilitychange', onVisible))

async function go(key: KeepAliveKey) {
  await fixItem(key)
  // 系统页面是把本页压到后台，回来时由 visibilitychange 刷新；这里再兜一次底
  window.setTimeout(load, 1200)
}

async function toggleGuard(e: Event) {
  const on = (e.target as HTMLInputElement).checked
  busy.value = true
  const ok = await setGuard(on)
  busy.value = false
  await load()
  if (on && !ok) {
    alert('没能启动守护服务。可能是系统不允许后台启动服务，闹钟那条路仍然有效。')
  }
}

async function toggleRevive(e: Event) {
  const on = (e.target as HTMLInputElement).checked
  busy.value = true
  const ok = await setRevive(on)
  busy.value = false
  await load()
  if (ok !== on) alert('设置没能保存，稍后再试一次。')
}

async function doClearCrash() {
  await clearCrash()
  crash.value = null
  showStack.value = false
}

function fmtTime(ts: number): string {
  const d = new Date(ts)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getMonth() + 1}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
</script>

<template>
  <div class="page-plain ka">
    <header class="hd">
      <button class="back" @click="goBack()">
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="m14.5 5-7 7 7 7"/></svg>
      </button>
      <h1>保活设置</h1>
    </header>

    <div class="wrap">
      <p class="lead">
        开抢那一刻人往往没在看手机，能不能自动报名取决于 App 能不能活到那个时刻。
        下面这些开关系统不允许 App 自己打开，需要你点一下。
      </p>
      <p class="lead">
        自动报名的节奏：距开抢不到 1 分钟时每秒检查一次，开抢后每 300 毫秒提交一次。
        App 被关掉时靠系统闹钟，开抢前 3 分钟会先检查登录状态，过期会发通知提前告诉你。
      </p>

      <div v-if="!KEEPALIVE_NATIVE" class="card sec">
        <p class="none">当前是网页版，不涉及后台保活。</p>
      </div>

      <template v-else>
        <!-- 前台守护 -->
        <section class="card sec">
          <div class="sec-hd">
            <h2>开抢守护</h2>
            <label class="switch">
              <input
                type="checkbox"
                :checked="status?.guard || false"
                :disabled="busy || loading"
                @change="toggleGuard"
              />
              <span class="slider" />
            </label>
          </div>
          <p class="sec-desc">
            通知栏会常驻一条「开抢守护中」。它把进程保持在前台优先级，降低被省电策略冻结的概率，
            这样 App 在后台时那个定时检查还能继续跑。
          </p>
          <p v-if="status?.guard && !status?.guardRunning" class="warn">
            开关是开的，但服务当前没在运行——开机后可能被系统拦了，重新开关一次即可。
          </p>
        </section>

        <!-- 自恢复 -->
        <section class="card sec">
          <div class="sec-hd">
            <h2>自动恢复</h2>
            <label class="switch">
              <input
                type="checkbox"
                :checked="status?.revive ?? true"
                :disabled="busy || loading"
                @change="toggleRevive"
              />
              <span class="slider" />
            </label>
          </div>
          <p class="sec-desc">
            从最近任务里划掉、被系统清理、或者崩溃之后，自动把自己拉回来：
            能回到界面就直接回到刚才那一页，回不去就发一条通知让你点一下。
            崩溃重开有次数限制（10 分钟内最多 2 次），避免一个必然崩溃的问题让你反复看到闪退。
          </p>
          <p v-if="status?.revive && !status?.overlay" class="warn">
            没开悬浮窗权限时，系统不允许 App 自己从后台弹出界面，只能发通知提醒。
            想让划掉后直接回到界面，把下面「悬浮窗权限」那项开开。
          </p>
        </section>

        <!-- 系统权限 -->
        <section class="card sec">
          <div class="sec-hd">
            <h2>系统权限</h2>
            <span class="badge" :class="{ ok: missingCount === 0 }">
              {{ loading ? '检查中…' : missingCount === 0 ? '已就绪' : `还差 ${missingCount} 项` }}
            </span>
          </div>

          <div v-for="r in rows" :key="r.key" class="row">
            <div class="row-l">
              <span class="row-t">{{ ITEM_TEXT[r.key].title }}</span>
              <span class="row-d">{{ ITEM_TEXT[r.key].desc }}</span>
            </div>
            <span v-if="r.ok" class="ok-chip">已开启</span>
            <button v-else class="btn btn-tonal btn-sm" @click="go(r.key)">去开启</button>
          </div>

          <div class="row last">
            <div class="row-l">
              <span class="row-t">通知权限</span>
              <span class="row-d">自动报名结果、开抢守护的通知都发不出去时，你不会知道结果</span>
            </div>
            <span v-if="status?.notif" class="ok-chip">已开启</span>
            <button v-else class="btn btn-tonal btn-sm" @click="router.push('/settings')">去设置</button>
          </div>
        </section>

        <!-- 厂商自启动 -->
        <section class="card sec">
          <div class="sec-hd">
            <h2>自启动管理</h2>
          </div>
          <p class="sec-desc">
            这一项查不到状态，只能跳到手机的设置页自己看一眼：列表里找到「二课助手」，
            允许自启动 / 关联启动 / 后台活动。{{ status?.oem ? `当前机型：${status.oem}` : '' }}
          </p>
          <button class="btn btn-tonal btn-sm wide" @click="go('autostart')">打开自启动管理</button>
          <button class="link" @click="openAppDetails">找不到入口？打开应用信息</button>
        </section>

        <p class="foot">
          提醒一句：这些设置能显著提高成功率，但没有哪一项能保证 100%。
          真正准点的那一下仍然靠系统精确闹钟，所以「精确闹钟」那项最值得先开。
          另外有些厂商还有自家开关（如小米的「后台弹出界面」「锁屏显示」、华为的「关联启动」），
          没有公开接口可查，需要的话在应用信息里逐项允许。
        </p>

        <!-- 上次自动重登卡在哪一步 -->
        <section v-if="sessionFail" class="card sec crash">
          <div class="sec-hd">
            <h2>上次登录失效</h2>
            <span class="badge">{{ fmtTime(sessionFail.at) }}</span>
          </div>
          <p class="sec-desc">{{ sessionFail.reason }}</p>
          <p class="hint">
            这是自动重新登录失败时留下的原因。如果一直是同一条，说明认证中心那边的会话也过期了，
            需要手动登录一次；如果提示是超时或被打断，则是静默窗口没能走完流程。
          </p>
        </section>

        <!-- 上次异常退出的诊断信息 -->
        <section v-if="crash" class="card sec crash">
          <div class="sec-hd">
            <h2>上次异常退出</h2>
            <span class="badge">{{ crash.kind === 'crash' ? '崩溃' : '被系统清理' }}</span>
          </div>
          <p class="sec-desc">{{ crash.time }} · {{ crash.msg }}</p>
          <p class="meta">{{ crash.device }}</p>

          <pre v-if="showStack && crash.kind === 'crash' && crash.stack" class="stack">{{ crash.stack }}</pre>
          <button v-if="crash.kind === 'crash' && crash.stack" class="link" @click="showStack = !showStack">
            {{ showStack ? '收起堆栈' : '查看堆栈' }}
          </button>

          <p class="hint">
            {{ crash.kind === 'kill'
              ? '这类退出抓不到堆栈——多半是系统省电策略或内存回收把进程结束了。把上面的权限开全、允许自启动，能明显减少。'
              : '把这段堆栈发给开发者，能直接定位是哪一步出的问题。' }}
          </p>
          <button class="btn btn-tonal btn-sm wide" @click="doClearCrash">清除记录</button>
        </section>
      </template>
    </div>
  </div>
</template>

<style scoped>
.ka {
  padding: calc(var(--safe-top) + 14px) 14px calc(var(--safe-bottom) + 24px);
}

.hd {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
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
  font-size: 18px;
  font-weight: 800;
}

.lead {
  margin: 0 2px 14px;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
}

.sec {
  padding: 16px;
  margin-bottom: 12px;
}

.sec-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.sec-hd h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
}

.sec-desc {
  margin: 6px 0 10px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
}

.badge {
  font-size: 11px;
  font-weight: 700;
  padding: 3px 8px;
  border-radius: 999px;
  background: color-mix(in srgb, var(--md-error) 12%, transparent);
  color: var(--md-error);
}

.badge.ok {
  background: color-mix(in srgb, var(--md-primary) 14%, transparent);
  color: var(--md-primary);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 0;
  border-bottom: 1px solid var(--md-outline);
}

.row.last {
  border-bottom: 0;
  padding-bottom: 0;
}

.row-l {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.row-t {
  font-size: 13.5px;
  font-weight: 600;
}

.row-d {
  font-size: 11px;
  line-height: 1.5;
  color: var(--md-on-surface-3);
}

.ok-chip {
  flex: none;
  font-size: 11px;
  font-weight: 700;
  color: var(--md-primary);
}

.warn {
  margin: 8px 0 0;
  font-size: 11.5px;
  color: var(--md-error);
}

.wide {
  width: 100%;
  margin-top: 4px;
}

.link {
  display: block;
  margin: 10px auto 0;
  border: 0;
  background: transparent;
  font-size: 12px;
  color: var(--md-primary);
  text-decoration: underline;
}

.foot {
  margin: 4px 2px 0;
  font-size: 11px;
  line-height: 1.7;
  color: var(--md-on-surface-3);
}

.none {
  margin: 0;
  font-size: 13px;
  color: var(--md-on-surface-3);
}

.meta {
  margin: 0 0 8px;
  font-size: 11px;
  color: var(--md-on-surface-3);
  opacity: 0.8;
}

.hint {
  margin: 10px 0;
  font-size: 11px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
}

.stack {
  margin: 0 0 8px;
  padding: 10px;
  max-height: 220px;
  overflow: auto;
  border-radius: var(--radius-sm);
  background: var(--md-surface-2);
  font-size: 10.5px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--md-on-surface-2);
}

/* 开关与设置页保持同一套观感（那是 scoped 样式，这里得自己再写一遍） */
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
</style>
