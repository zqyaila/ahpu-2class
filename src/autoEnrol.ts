/**
 * 自动报名。
 *
 * 两条路并行，谁先到点谁执行，靠 store 里的 result 去重：
 *   1. App 前台：自适应定时器轮询
 *        - 开抢后前 60 秒：每 300ms 提交一次
 *        - 之后：每 1 秒一次
 *        - 直到成功、名额满、明确失败，或整个 5 分钟窗口结束
 *   2. App 后台/未打开：原生 AlarmManager 精确闹钟唤醒 Receiver，由原生发同一个请求
 *        （原生侧是同样的节奏：一轮密集爆发 + 链式补发，详见 AutoEnrolReceiver）
 *
 * 关于失败：学校服务器在开抢瞬间经常回「服务器繁忙」「系统异常」，这些都必须重试，
 * 不能当成最终失败。只有「名额已满」「报名已结束」「参数不正确」这类才停。
 * 所以结果分了四种 kind（enrol / retry / fatal / warm），界面据此显示"正在重试"还是"失败"。
 *
 * 关于掉登录：学校会话是空闲超时制，收藏后放一夜再抢必然失效。
 * 因此开抢前 1 小时内每 20 分钟做一次静默重登（把会话续成新鲜的），
 * 开抢前 3 分钟再探一次底；后台那一路只能探活 + 通知用户手动登录。
 */
import { Capacitor, registerPlugin } from '@capacitor/core'
import { enrol } from '@/api'
import { SessionExpiredError } from '@/api/client'
import { silentRelogin } from '@/session'
import { currentUid, currentCookie } from '@/store/account'
import { allFavorites, enrolStartOf, setResult } from '@/store/favorite'

const AutoEnrol = registerPlugin<any>('AutoEnrol')

export const NATIVE = Capacitor.isNativePlatform()

/** 开抢后多久内还值得尝试。超过这个窗口说明早开始了，再抢也没名额 */
const WINDOW_MS = 5 * 60 * 1000
/** 开抢后的密集阶段：这 60 秒里每 300ms 打一次 */
const FAST_PHASE_MS = 60_000
const FAST_MS = 300
/** 密集阶段之后：每秒一次，直到成功或满员 */
const SLOW_MS = 1_000
/** 平时多久扫一次（也决定"开抢前 1 小时预热"的检查频率） */
const IDLE_MS = 10_000
/** 距开抢不到 60 秒时也要提到每秒一次，别错过开抢那一刻 */
const NEAR_WINDOW_MS = 60_000
/**
 * 单次报名的超时。
 * 服务器卡住时请求可能挂二三十秒，不放超时会把轮询堵在 inFlight 上，
 * 看起来就是"卡了一下就再也没动静"。
 */
const REQ_TIMEOUT_MS = 8_000

/** 开抢前 1 小时开始预热会话 */
const PREWARM_LEAD_MS = 60 * 60 * 1000
/** 预热刷新间隔：学校会话空闲 30 分钟就废，20 分钟续一次刚好接得住 */
const PREWARM_GAP_MS = 20 * 60 * 1000
/** 开抢前 3 分钟（原生那路会探活，这里给前台的兜底节奏） */
const PREFLIGHT_LEAD_MS = 3 * 60 * 1000

/** 可重试：服务器繁忙、超时、网关错误，都是"等会儿再来" */
const RETRY_MSG =
  /繁忙|忙碌|busy|服务器|系统(?:异常|错误|忙|升级)|稍后|稍候|请(?:重|再)试|重试|超时|网络|timeout|too\s*many|bad\s*gateway/i
/** 终结失败：再试也没用 */
const FATAL_MSG =
  /名额|已满|人数|报名(?:已|已经)?结束|活动(?:已)?结束|已过|不在.*(?:时间|范围)|无权限|不符合|不可报名|已达上限|不存在|参数/
/** 服务端说"你已经在名单里了"——这就是成功 */
const DONE_MSG = /已报名|重复报名|已报过|已在名单/

let timer: ReturnType<typeof setTimeout> | null = null
let running = false
/** 正在进行中的活动，防止并发重复提交 */
const inFlight = new Set<string>()
/** 每次尝试的序号：请求超时后原来那次才返回时，不能让它覆盖新结果 */
const seq = new Map<string, number>()
/** 预热进行中（静默登录要十几秒，别被 10 秒一次的 tick 重复触发） */
let prewarming = false

type Verdict = 'ok' | 'retry' | 'fatal'

/**
 * 服务端返回到底算哪一种。
 *
 * 默认走 retry：学校接口错误码没统一，未知错误多半是临时故障，
 * 而重试有 5 分钟上限兜着，代价可控。反过来把"服务器繁忙"当最终失败，
 * 才是真正会让人错过报名的错。
 */
function classify(msg: string, code?: number): Verdict {
  const m = (msg || '').trim()
  if (DONE_MSG.test(m)) return 'ok'
  if (FATAL_MSG.test(m)) return 'fatal'
  if (code != null) {
    if (code === 400 || code === 403 || code === 404) return 'fatal'
    if (code >= 500 || code === 408 || code === 429) return 'retry'
  }
  if (RETRY_MSG.test(m)) return 'retry'
  return 'retry'
}

class EnrolTimeout extends Error {
  constructor() {
    super('请求超时')
    this.name = 'EnrolTimeout'
  }
}

function withTimeout<T>(p: Promise<T>, ms: number): Promise<T> {
  let t: any
  const killer = new Promise<T>((_, rej) => {
    t = setTimeout(() => rej(new EnrolTimeout()), ms)
  })
  return Promise.race([p, killer]).finally(() => clearTimeout(t))
}

/**
 * 是否还该为这次开抢尝试报名。
 * 成功过、已判定终结失败、已经报过名、或超出窗口都跳过。
 * 注意 retry 类型的失败要继续（那正是"服务器繁忙"的情况）。
 */
function shouldTry(f: any, start: number, now: number): boolean {
  if (!f.autoEnrol) return false
  if (now < start || now > start + WINDOW_MS) return false
  const r = f.result
  if (!r || r.kind === 'warm') return true
  if (r.at < start) return true // 上次结果是更早一轮的，这次仍要试
  if (r.ok) return false
  if (r.kind === 'fatal') return false
  if (r.kind === 'enrol' && /已报名|重复报名/.test(r.msg)) return false
  // retry 或旧的失败记录：继续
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
      if (!shouldTry(f, start, now)) continue
      // 开抢后 1 分钟内 300ms 一次，之后放慢到 1 秒
      const gap = now - start < FAST_PHASE_MS ? FAST_MS : SLOW_MS
      delay = Math.min(delay, gap)
      continue
    }
    if (start > now && start - now <= NEAR_WINDOW_MS) {
      delay = Math.min(delay, SLOW_MS)
    }
  }
  return delay
}

async function tryEnrol(acid: string) {
  if (inFlight.has(acid)) return
  const f = allFavorites().find((x) => x.acid === acid)
  if (!f) return

  inFlight.add(acid)
  const my = (seq.get(acid) || 0) + 1
  seq.set(acid, my)

  const start = enrolStartOf(f) || 0
  const prev = f.result
  const sameRound = prev && prev.kind !== 'warm' && prev.at >= start
  const attempts = (sameRound ? prev!.attempts ?? 0 : 0) + 1

  try {
    const r = await withTimeout(enrol(acid), REQ_TIMEOUT_MS)
    if (seq.get(acid) !== my) return // 有更新的结果了，这次作废

    if (r.ok) {
      setResult(acid, { at: Date.now(), ok: true, msg: r.status, attempts, kind: 'enrol' })
      await cancelNativeSchedule(acid)
      return
    }

    const verdict = classify(r.status, r.code)
    if (verdict === 'ok') {
      // 服务端说"已报名"，对用户来说就是报上了
      setResult(acid, { at: Date.now(), ok: true, msg: r.status, attempts, kind: 'enrol' })
      await cancelNativeSchedule(acid)
      return
    }
    if (verdict === 'fatal') {
      setResult(acid, { at: Date.now(), ok: false, msg: r.status, attempts, kind: 'fatal' })
      await cancelNativeSchedule(acid)
      return
    }
    // 可重试：不写"失败"，否则界面会闪一下失败再变成成功
    setResult(acid, {
      at: Date.now(),
      ok: false,
      msg: `${r.status}，正在重试…`,
      attempts,
      kind: 'retry'
    })
  } catch (e: any) {
    if (seq.get(acid) !== my) return
    if (e instanceof SessionExpiredError) {
      // 请求层已经试过一次静默重登了，到这里说明认证中心的会话也没了
      setResult(acid, {
        at: Date.now(),
        ok: false,
        msg: '登录已失效，需要手动登录后重报',
        attempts,
        kind: 'fatal'
      })
      return
    }
    const msg = e?.name === 'EnrolTimeout' ? '请求超时' : e?.message || '网络异常'
    setResult(acid, {
      at: Date.now(),
      ok: false,
      msg: `${msg}，正在重试…`,
      attempts,
      kind: 'retry'
    })
  } finally {
    inFlight.delete(acid)
  }
}

/* ---------------- 开抢前：会话预热 ---------------- */

interface PrewarmRec {
  at: number
  tries: number
  ok: boolean
}

const PREWARM_KEY = 'erke.prewarm.v1'

function prewarmKey(acid: string, start: number): string {
  return `${acid}@${start}`
}

function readPrewarm(acid: string, start: number): PrewarmRec | null {
  try {
    const all = JSON.parse(localStorage.getItem(PREWARM_KEY) || '{}') || {}
    const r = all[prewarmKey(acid, start)]
    if (!r || typeof r.at !== 'number') return null
    return { at: r.at, tries: Number(r.tries) || 0, ok: !!r.ok }
  } catch {
    return null
  }
}

function writePrewarm(acid: string, start: number, rec: PrewarmRec) {
  try {
    const all = JSON.parse(localStorage.getItem(PREWARM_KEY) || '{}') || {}
    const now = Date.now()
    // 顺手清理上一轮（同一活动更早的开抢）的过期记录，别让 localStorage 越攒越大
    for (const k of Object.keys(all)) {
      if (now - (Number(all[k]?.at) || 0) > 3 * 24 * 3600 * 1000) delete all[k]
    }
    all[prewarmKey(acid, start)] = rec
    localStorage.setItem(PREWARM_KEY, JSON.stringify(all))
  } catch {
    /* 记不上最多多刷一次会话 */
  }
}

/**
 * 开抢前 1 小时内，每 20 分钟把会话换成新鲜的。
 *
 * 用户原话是"开抢前一小时退出登录重新登录"。真去退登会把认证中心的
 * 单点登录票也清掉，反而要重新输密码；而且 1 小时前换的会话，到开抢时
 * 早被空闲超时废了（学校 session 大约 30 分钟不作废）。所以做成
 * 「提前 1 小时开始，每 20 分钟静默重登一次，直到开抢前 3 分钟」——
 * 效果是开抢那一刻手里的 cookie 一定是活跃的，而且全程不用输密码。
 */
async function prewarmIfDue(now: number): Promise<void> {
  if (!NATIVE) return
  if (prewarming) return
  // 后台不放静默登录窗口：系统本来就拦，失败也会被记成"登录失效"，误报
  if (typeof document !== 'undefined' && document.visibilityState !== 'visible') return

  const due = allFavorites().filter((f) => {
    if (!f.autoEnrol) return false
    const s = enrolStartOf(f)
    if (s === null) return false
    const lead = s - now
    // 只在这一段做：开抢前 1 小时 ~ 3 分钟
    return lead <= PREWARM_LEAD_MS && lead > PREFLIGHT_LEAD_MS
  })
  if (!due.length) return

  prewarming = true
  try {
    for (const f of due) {
      const start = enrolStartOf(f)!
      const rec = readPrewarm(f.acid, start)
      if (rec?.ok && now - rec.at < PREWARM_GAP_MS) continue
      if (rec && !rec.ok && now - rec.at < PREWARM_GAP_MS) continue
      const ok = await silentRelogin(true)
      writePrewarm(f.acid, start, { at: Date.now(), tries: (rec?.tries || 0) + 1, ok })
      if (!ok) {
        // 提前一小时就告诉用户，比开抢那一刻静默失败强
        setResult(f.acid, {
          at: Date.now(),
          ok: false,
          msg: '登录已失效，趁现在重新登录一次，否则开抢会失败',
          kind: 'warm'
        })
      }
    }
  } finally {
    prewarming = false
  }
}

async function tick() {
  const now = Date.now()
  // 预热要十几秒，不能阻塞轮询节奏，也不该让下一轮等它
  prewarmIfDue(now).catch(() => {})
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

  const now = Date.now()
  // 开抢前 1 小时：后台探活（App 在前台时这一时刻也会触发真正的静默重登）
  const prewarmAt = start - PREWARM_LEAD_MS > now + 5000 ? start - PREWARM_LEAD_MS : 0
  // 开抢前 3 分钟：再探一次，过期就立刻通知用户救场
  const warmAt = start - PREFLIGHT_LEAD_MS > now + 5000 ? start - PREFLIGHT_LEAD_MS : 0

  try {
    await AutoEnrol.schedule({
      acid: f.acid,
      at: start,
      warmAt,
      prewarmAt,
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
 * 预热/续期的结果只用来提示用户，不进报名状态判断。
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
    const kind = it.kind === 'retry' ? 'retry' : it.kind === 'fatal' ? 'fatal' : 'enrol'
    setResult(it.acid, {
      at: it.at,
      ok: !!it.ok,
      msg: it.msg || (it.ok ? '自动报名成功' : '自动报名失败'),
      background: true,
      attempts: it.attempts || 1,
      kind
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
