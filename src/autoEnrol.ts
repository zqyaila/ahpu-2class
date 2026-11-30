/**
 * 自动报名。
 *
 * 两条路并行，谁先到点谁执行，靠 store 里的 result 去重：
 *   1. App 前台：定时器每 10 秒扫一次，到点直接调 enrol（最可靠，cookie 现成）
 *   2. App 后台/未打开：原生 AlarmManager 精确闹钟唤醒 Receiver，由原生发同一个请求
 *
 * 为什么要两层：国产 ROM 的省电策略会杀掉闹钟（交接书坑 #16），
 * 而用户最可能的状态恰恰是「开抢那一刻没在看手机」。两层叠加能覆盖大多数情况，
 * 但都不能保证 100%——所以失败也要有明确反馈，不能静默。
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
const MAX_ATTEMPTS = 3

let timer: ReturnType<typeof setInterval> | null = null
let ticking = false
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
  if (!r) return true
  if (r.at < start) return true // 上次结果是更早一轮的，这次仍要试
  if (r.ok) return false
  if ((r.attempts ?? 1) >= MAX_ATTEMPTS) return false
  // 已经报过名了就不用再提交
  if (/已报名|重复报名/.test(r.msg)) return false
  return true
}

async function tryEnrol(acid: string) {
  if (inFlight.has(acid)) return
  inFlight.add(acid)
  const f = allFavorites().find((x) => x.acid === acid)
  const attempts = (f?.result && f.result.at >= (enrolStartOf(f!) || 0) ? f.result.attempts ?? 0 : 0) + 1
  try {
    const r = await enrol(acid)
    setResult(acid, { at: Date.now(), ok: r.ok, msg: r.status, attempts })
    await cancelNativeSchedule(acid)
  } catch (e: any) {
    setResult(acid, {
      at: Date.now(),
      ok: false,
      msg: e?.message || '自动报名失败',
      attempts
    })
  } finally {
    inFlight.delete(acid)
  }
}

async function tick() {
  if (ticking) return
  ticking = true
  try {
    const now = Date.now()
    for (const f of allFavorites()) {
      const start = enrolStartOf(f)
      if (start === null) continue
      if (!shouldTry(f, start, now)) continue
      await tryEnrol(f.acid)
    }
  } finally {
    ticking = false
  }
}

/** App 内启动轮询。重复调用无副作用 */
export function startAutoEnrolWatcher() {
  if (timer !== null) return
  timer = setInterval(tick, 10_000)
  // 冷启动时立刻扫一次：可能刚好在开抢窗口内
  tick()
}

export function stopAutoEnrolWatcher() {
  if (timer !== null) {
    clearInterval(timer)
    timer = null
  }
}

/* ---------------- 原生后台闹钟 ---------------- */

/** 把一次开抢排进系统闹钟。没有报名时间或已过时间就取消 */
export async function scheduleNative(f: any) {
  if (!NATIVE) return
  const start = enrolStartOf(f)
  if (!f.autoEnrol || start === null || start <= Date.now()) {
    await cancelNativeSchedule(f.acid)
    return
  }
  const uid = currentUid.value
  const cookie = currentCookie.value
  if (!uid || !cookie) return

  try {
    // 闹钟在开抢后 1 秒触发，给服务器一点容差
    await AutoEnrol.schedule({
      acid: f.acid,
      at: start + 1000,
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
    const f = allFavorites().find((x) => x.acid === it.acid)
    if (!f) continue
    // 同一时间点不要被后端的旧结果覆盖掉新结果
    if (f.result && f.result.at >= it.at) continue
    setResult(it.acid, {
      at: it.at,
      ok: !!it.ok,
      msg: it.msg || (it.ok ? '自动报名成功' : '自动报名失败'),
      background: true,
      attempts: 1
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
