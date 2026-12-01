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
/** 认证中心也没会话时，这么久内不再尝试 */
const FAIL_COOLDOWN_MS = 30_000

let inflight: Promise<boolean> | null = null
let lastFailAt = 0
/** 供界面展示"已自动续上登录"，不需要的话可以忽略 */
let lastSuccessAt = 0

export function silentReloginSucceeded(): boolean {
  return Date.now() - lastSuccessAt < 3000
}

/**
 * 尝试静默重新登录。
 * 成功返回 true（账号 cookie 已更新），失败返回 false（调用方应引导用户手动登录）。
 */
export async function silentRelogin(): Promise<boolean> {
  if (!NATIVE) return false
  const acc = currentAccount.value
  if (!acc?.uid) return false
  // 后台不弹窗口：系统本来就拦后台启动界面，而且这时也没人在看
  if (typeof document !== 'undefined' && document.visibilityState !== 'visible') return false
  if (inflight) return inflight
  if (Date.now() - lastFailAt < FAIL_COOLDOWN_MS) return false

  inflight = (async () => {
    try {
      const r = await CasLogin.silent()
      const uid = r?.uid ? String(r.uid) : ''
      const cookie = r?.cookie ? String(r.cookie) : ''
      if (!uid || !cookie) {
        lastFailAt = Date.now()
        return false
      }
      if (uid !== String(acc.uid)) {
        // 认证中心里是另一个账号：绝不能悄悄换掉当前账号的登录态
        lastFailAt = Date.now()
        return false
      }
      upsertAccount({ uid, cookie })
      // 后台闹钟任务里存的是排闹钟那一刻的 cookie，不同步的话
      // 「前台刚自动续上了登录，到点后台报名照样用旧会话失败」
      try {
        await AutoEnrol.updateCookie({ uid, cookie })
      } catch {
        /* 同步失败不影响本次请求重放 */
      }
      lastSuccessAt = Date.now()
      return true
    } catch {
      lastFailAt = Date.now()
      return false
    } finally {
      inflight = null
    }
  })()

  return inflight
}
