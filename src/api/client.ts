import { Capacitor, CapacitorHttp } from '@capacitor/core'
import { silentRelogin } from '@/session'
import { currentCookie } from '@/store/account'

export const HOST = 'http://2ndc.ahpu.edu.cn'
/** 运行在原生壳里：走原生 HTTP 绕开 CORS；网页版：走同源 /api 反代 */
export const NATIVE = Capacitor.isNativePlatform()

const UA =
  'Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36'

export class SessionExpiredError extends Error {
  constructor(msg?: string) {
    super(msg || '登录已失效，请重新登录')
    this.name = 'SessionExpiredError'
  }
}

export interface ReqOptions {
  method?: 'GET' | 'POST'
  params?: Record<string, string | number | undefined | null>
  form?: Record<string, string | number | undefined | null>
  cookie?: string | null
  /** 内部标记：这个请求已经因为会话失效重放过一次，不要再循环 */
  retried?: boolean
}

function qs(obj?: Record<string, any> | null): string {
  if (!obj) return ''
  return Object.entries(obj)
    .filter(([, v]) => v !== undefined && v !== null)
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
    .join('&')
}

function looksLikeHtml(s: unknown): boolean {
  if (typeof s !== 'string') return false
  const t = s.trim().slice(0, 400).toLowerCase()
  return t.startsWith('<!doctype') || t.startsWith('<html') || t.includes('login_ahpu') || t.includes('用户登录')
}

/** 返回的是本站 SPA 外壳（说明 /api 被静态托管兜底了，代理没生效） */
function isSpaShell(s: string): boolean {
  return s.length < 4000 && s.includes('id="app"') && s.includes('<script')
}

function normalize(data: any, status: number): any {
  if (typeof data === 'string') {
    if (isSpaShell(data)) {
      throw new Error(
        '接口未被代理：当前页面是纯静态托管，访问不到学校内网接口。请用 start.bat 启动本地服务器后再打开。'
      )
    }
    if (looksLikeHtml(data)) throw new SessionExpiredError()
    try {
      return JSON.parse(data)
    } catch {
      throw new Error(`响应解析失败 (HTTP ${status})`)
    }
  }
  if (data == null) throw new Error(`空响应 (HTTP ${status})`)

  // 服务端把"会话失效"藏在 200 + msg 里，不统一识别会导致页面卡在无数据的假象
  if (typeof data === 'object') {
    const msg = String((data as any).msg || '')
    if ((data as any).code === 401 || /操作受限|重新登录|账号异常|登录已过期|未登录|请登录/.test(msg)) {
      throw new SessionExpiredError(msg || '登录状态已失效')
    }
  }

  return data
}

/**
 * 统一请求入口。
 * - 原生：CapacitorHttp + 手动 Cookie 头（业务站点无 CORS 头，普通 fetch 会被拦）
 * - 网页：fetch('/api' + path)，Cookie 由浏览器与反代负责
 *
 * 会话失效时先试一次静默重新登录（CASTGC 还在的话用户完全无感），
 * 成功了用新的 cookie 重放这次请求；不行才把 SessionExpiredError 抛给页面。
 */
export async function req<T = any>(path: string, o: ReqOptions = {}): Promise<T> {
  try {
    return await send<T>(path, o)
  } catch (e) {
    if (!(e instanceof SessionExpiredError) || !NATIVE || o.retried) throw e
    const ok = await silentRelogin()
    if (!ok) throw e
    // 调用方传的是旧 cookie 快照，重登后必须换成 store 里的最新值
    return await send<T>(path, { ...o, cookie: currentCookie.value, retried: true })
  }
}

async function send<T = any>(path: string, o: ReqOptions): Promise<T> {
  const method = o.method ?? 'GET'
  const query = qs(o.params)
  const full = query ? `${path}?${query}` : path

  if (NATIVE) {
    const headers: Record<string, string> = {
      'User-Agent': UA,
      Accept: '*/*',
      Referer: `${HOST}/yb/`,
      Origin: HOST
    }
    if (o.cookie) headers.Cookie = o.cookie
    if (method === 'POST') headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8'

    const res = await CapacitorHttp.request({
      url: HOST + full,
      method,
      headers,
      data: method === 'POST' ? qs(o.form) : undefined,
      connectTimeout: 15000,
      readTimeout: 25000
    })
    return normalize(res.data, res.status) as T
  }

  const init: RequestInit = {
    method,
    credentials: 'include',
    headers: {} as Record<string, string>
  }
  if (method === 'POST') {
    ;(init.headers as Record<string, string>)['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8'
    init.body = qs(o.form)
  }
  const r = await fetch('/api' + full, init)
  const text = await r.text()
  return normalize(text, r.status) as T
}

/** 直接取原始文本（用于登录后校验等场景） */
export async function reqText(path: string, cookie?: string | null): Promise<string> {
  if (NATIVE) {
    const res = await CapacitorHttp.request({
      url: HOST + path,
      method: 'GET',
      headers: { 'User-Agent': UA, Referer: `${HOST}/yb/`, Cookie: cookie || '' },
      connectTimeout: 15000,
      readTimeout: 20000
    })
    return typeof res.data === 'string' ? res.data : JSON.stringify(res.data)
  }
  const r = await fetch('/api' + path, { credentials: 'include' })
  return r.text()
}
