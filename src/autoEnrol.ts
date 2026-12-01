/**
 * 自动报名。
 *
 * 两条路并行，谁先到点谁执行，靠 store 里的 result 去重：
 *   1. App 前台：自适应定时器轮询，越接近开抢越密（详见 nextDelay）
 *   2. App 后台/未打开：原生 AlarmManager 精确闹钟唤醒 Receiver，由原生发同一个请求
 *
 * 开抢前 3 分钟还会排一个"续期"闹钟：先摸一次接口把服务端会话续上，
 * 顺便探明 cookie 是否已经过期——过期就立刻通知用户手动登录，比等到开抢时静默失败强。
 */
import { Capacitor, registerPlugin } from '@capacitor/core'
import { enrol } from '@/api'
import { currentUid, currentCookie } from '@/store/account'
import {
  allFavorites,
  enrolStartOf,
  setResult
} from '@/store/favorite'

const AutoEnrol = registerPlugin<any>('AutoEnrol')

export const NATIVE = Capacitor.isNativePlatform()

/** 开抢后多久内还值得尝试（分钟）。超过这个窗口说明早开始了，没必要再抢 */
const WINDOW_MS = 5 * 60 * 1000
/** 网络类失败最多试几次 */
const MAX_ATTEMPTS = 5

/** 平时多久扫一次 */
const IDLE_MS = 10_000
/** 距开抢不到 60 秒时改成每秒一次 */
const NEAR_MS = 1_000
const NEAR_WINDOW_MS = 60_000
/** 已经进入开抢窗口、还没报上时用 300ms 抢 */
const FAST_MS = 300

/** 开抢前多久做会话续期（也是给用户留的救场时间） */
const PREFLIGHT_LEAD_MS = 3 * 60 * 1000

let timer: ReturnType<typeof setTimeout> | null = null
let running = false
/** 正在进行中的活动，防止并发重复提交 */
const inFlight = new Set<string>()

/**
 * 是否还该为这次开抢尝试报名。
 * 已经成功过、或已经试满次数、或已经报过（同一次开抢里处理过）都跳过。
 */
function shouldTry(f: any, start: number, now: number): boolean {
  if (!f.autoEnrol) return false
  if (now < start || now > start + WINDOW_MS) return false
  const r = f.result
  if (!r || r.kind === 'warm') return true
  if (r.at < start) return true // 上次结果是更早一轮的，这次仍要试
  if (r.ok) return false
  if ((r.attempts ?? 1) >= MAX_ATTEMPTS) return false
  // 已经报过名了就不用再提交
  if (/已报名|重复报名/.test(r.msg)) return false
  return true
}

/**
 * 距下一次"需要动手"还有多久。
 * 只盯最近的一个动作，所以不会因为收藏了一堆远期活动而空转。
 */
function nextDelay(now: number): number {
  let delay = IDLE_MS
  for (const f of allFavorites()) {
    if (!f.autoEnrol) continue
    const start = enrolStartOf(f)
    if (start === null) continue
    if (now >= start && now <= start + WINDOW_MS) {
      // 窗口内还有没报上的，直接进快车道
      if (shouldTry(f, start, now)) return FAST_MS
      continue
    }
    if (start > now && start - now <= NEAR_WINDOW_MS) {
      delay = Math.min(delay, NEAR_MS)
    }
  }
  return delay
}

async function tryEnrol(acid: string) {
  if (inFlight.has(acid)) return
  inFlight.add(acid)
  const f = allFavorites().find((x) => x.acid === acid)
  const prev = f?.result
  const sameRound = prev && prev.kind !== 'warm' && prev.at >= (enrolStartOf(f!) || 0)
  const attempts = (sameRound ? prev!.attempts ?? 0 : 0) + 1
  try {
    const r = await enrol(acid)
    setResult(acid, { at: Date.now(), ok: r.ok, msg: r.status, attempts, kind: 'enrol' })
    await cancelNativeSchedule(acid)
  } catch (e: any) {
    setResult(acid, {
      at: Date.now(),
      ok: false,
      msg: e?.message || '自动报名失败',
      attempts,
      kind: 'enrol'
    })
  } finally {
    inFlight.delete(acid)
  }
}

async function tick() {
  const now = Date.now()
  const due = allFavorites().filter((f) => {
    const s = enrolStartOf(f)
    return s !== null && shouldTry(f, s, now)
  })
  // 多个活动同时开抢时并发提交，不要串行排队
  await Promise.all(due.map((f) => tryEnrol(f.acid)))
}

function scheduleNext() {
  if (!running) return
  if (timer) clearTimeout(timer)
  timer = setTimeout(async () => {
    try {
      await tick()
    } catch {
      /* 单次异常不能停掉轮询 */
    } finally {
      scheduleNext()
    }
  }, nextDelay(Date.now()))
}

/** App 内启动轮询。重复调用无副作用 */
export function startAutoEnrolWatcher() {
  if (running) return
  running = true
  tick().finally(scheduleNext)
}

export function stopAutoEnrolWatcher() {
  running = false
  if (timer) {
    clearTimeout(timer)
    timer = null
  }
}

/* ---------------- 原生后台闹钟 ---------------- */

/** 把一次开抢排进系统闹钟。没有报名时间或已过时间就取消 */
export async function scheduleNative(f: any) {
  if (!NATIVE) return
  const start = enrolStartOf(f)
  if (!f.autoEnrol || start === null || start + WINDOW_MS <= Date.now()) {
    await cancelNativeSchedule(f.acid)
    return
  }
  const uid = currentUid.value
  const cookie = currentCookie.value
  if (!uid || !cookie) return

  // 离得还远才排续期；马上要开抢就没必要了（cookie 肯定还活着）
  const now = Date.now()
  const warmAt = start - PREFLIGHT_LEAD_MS > now + 5000 ? start - PREFLIGHT_LEAD_MS : 0

  try {
    await AutoEnrol.schedule({
      acid: f.acid,
      at: start,
      warmAt,
      uid,
      cookie,
      name: f.name || ''
    })
  } catch {
    // 排闹钟失败不影响前台路径，忽略
  }
}

export async function cancelNativeSchedule(acid: string) {
  if (!NATIVE) return
  try {
    await AutoEnrol.cancel({ acid })
  } catch {
    /* 无闹钟可取消 */
  }
}

/**
 * 把后台执行结果合并回 store，并清掉已经处理过的闹钟记录。
 * App 启动、回到前台时都要调一次——否则后台报成功了，界面还显示"等待报名"。
 * 续期闹钟的结果只用来通知用户，不进 store（不干扰报名状态的判断）。
 */
export async function syncBackgroundResults() {
  if (!NATIVE) return
  let items: any[] = []
  try {
    const r = await AutoEnrol.results()
    items = r?.items || []
  } catch {
    return
  }
  for (const it of items) {
    if (!it?.acid) continue
    if (it.kind === 'warm') continue
    const f = allFavorites().find((x) => x.acid === it.acid)
    if (!f) continue
    // 同一时间点不要被后端的旧结果覆盖掉新结果
    if (f.result && f.result.at >= it.at) continue
    setResult(it.acid, {
      at: it.at,
      ok: !!it.ok,
      msg: it.msg || (it.ok ? '自动报名成功' : '自动报名失败'),
      background: true,
      attempts: it.attempts || 1,
      kind: 'enrol'
    })
  }
  // 拉取过的结果原生侧会清空，这里不需要额外确认
}

/** 原生能否排精确闹钟（Android 12+ 需要用户授权） */
export async function canScheduleExact(): Promise<boolean> {
  if (!NATIVE) return false
  try {
    const r = await AutoEnrol.canExact()
    return !!r?.exact
  } catch {
    return false
  }
}

export async function openExactAlarmSettings() {
  if (!NATIVE) return
  try {
    await AutoEnrol.openExactSettings()
  } catch {
    /* 部分机型没有该设置页 */
  }
}
