/**
 * 会话自愈。
 *
 * 学校业务会话是空闲超时制（JSESSIONID 没有 Max-Age），放着不管就会失效；
 * 但认证中心的 CASTGC 往往还在。这时用静默 WebView 重新走一遍登录入口，
 * CAS 会直接 302 放行，换一张新的 JSESSIONID——用户不用输密码，甚至看不见过程。
 *
 * 三条硬约束：
 *   1. 并发合并：一屏内多个请求同时失效时只发起一次静默登录，否则会连开好几个 Activity
 *   2. 账号校验：认证中心里可能还留着别人的会话（多账号场景），uid 对不上宁可失败，
 *      也绝不能把当前账号的 cookie 换成别人的
 *   3. 失败退避：认证中心也没会话时别反复尝试，30 秒内不再试，交给页面跳登录
 */
import { Capacitor, registerPlugin } from '@capacitor/core'
import { currentAccount, upsertAccount } from '@/store/account'

const CasLogin = registerPlugin<any>('CasLogin')
/** 静默重登拿到新 cookie 后，要把原生闹钟任务里的旧凭据一起换掉 */
const AutoEnrol = registerPlugin<any>('AutoEnrol')

const NATIVE = Capacitor.isNativePlatform()
/** 认证中心也没会话时，这么久内不再尝试（只挡自动重试，用户主动重登不受限） */
const FAIL_COOLDOWN_MS = 30_000
/** 最近一次失败原因，供「保活设置」页展示，方便判断是会话过期还是别的问题 */
const DIAG_KEY = 'erke.session.diag'

let inflight: Promise<boolean> | null = null
let lastFailAt = 0
/** 供界面展示"已自动续上登录"，不需要的话可以忽略 */
let lastSuccessAt = 0

export function silentReloginSucceeded(): boolean {
  return Date.now() - lastSuccessAt < 3000
}

export interface SessionFailure {
  at: number
  reason: string
}

export function lastSessionFailure(): SessionFailure | null {
  try {
    const raw = localStorage.getItem(DIAG_KEY)
    if (!raw) return null
    const o = JSON.parse(raw)
    if (!o || typeof o.at !== 'number') return null
    return { at: o.at, reason: String(o.reason || '') }
  } catch {
    return null
  }
}

function fail(reason: string): false {
  lastFailAt = Date.now()
  try {
    localStorage.setItem(DIAG_KEY, JSON.stringify({ at: Date.now(), reason }))
  } catch {
    /* 记不上就只是少一条诊断信息 */
  }
  return false
}

function succeed(uid: string, cookie: string): boolean {
  upsertAccount({ uid, cookie })
  try {
    localStorage.removeItem(DIAG_KEY)
  } catch {
    /* 忽略 */
  }
  lastSuccessAt = Date.now()
  lastFailAt = 0
  return true
}

/**
 * 尝试静默重新登录。
 * 成功返回 true（账号 cookie 已更新），失败返回 false（调用方应引导用户手动登录）。
 *
 * @param force 跳过失败冷却。登录页上再试一次时用——那一次是用户明确在等结果，
 *              而且页面跳转期间 WebView 往往已经就绪，成功率比请求层那次更高。
 */
export async function silentRelogin(force = false): Promise<boolean> {
  if (!NATIVE) return false
  const acc = currentAccount.value
  if (!acc?.uid) return false
  // 后台不弹窗口：系统本来就拦后台启动界面，而且这时也没人在看
  if (typeof document !== 'undefined' && document.visibilityState !== 'visible') return false
  if (inflight) return inflight
  if (!force && Date.now() - lastFailAt < FAIL_COOLDOWN_MS) return false

  inflight = (async () => {
    try {
      const r = await CasLogin.silent()
      const uid = r?.uid ? String(r.uid) : ''
      const cookie = r?.cookie ? String(r.cookie) : ''
      if (!uid || !cookie) return fail('静默登录没有返回新的会话')
      if (uid !== String(acc.uid)) {
        // 认证中心里是另一个账号：绝不能悄悄换掉当前账号的登录态。
        // 多账号时这很常见——一台设备的 CASTGC 只有一份，谁最后登录就是谁。
        return fail(
          '认证中心里是另一个账号（' +
            uid +
            '）的会话，无法给当前账号静默续期，需要重新登录一次'
        )
      }
      const ok = succeed(uid, cookie)
      // 后台闹钟任务里存的是排闹钟那一刻的 cookie，不同步的话
      // 「前台刚自动续上了登录，到点后台报名照样用旧会话失败」
      try {
        await AutoEnrol.updateCookie({ uid, cookie })
      } catch {
        /* 同步失败不影响本次请求重放 */
      }
      return ok
    } catch (e: any) {
      return fail(e?.message ? String(e.message) : '静默登录失败')
    } finally {
      inflight = null
    }
  })()

  return inflight
}
