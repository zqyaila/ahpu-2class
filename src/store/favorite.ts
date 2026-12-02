/**
 * 活动收藏。
 *
 * 存的是活动快照（整个 Activity），不是只存 acid：
 * 收藏列表要能离线渲染卡片，也要能在不请求接口的情况下判断"还没到报名时间"。
 * 快照会在每次进详情页、以及自动报名成功后刷新。
 */
import type { Activity } from '@/api/types'
import { parseTime } from '@/api'

export interface AutoEnrolResult {
  at: number
  ok: boolean
  msg: string
  /** 由后台闹钟执行（区别于 App 前台定时器执行） */
  background?: boolean
  /** 已尝试次数 */
  attempts?: number
  /**
   * enrol = 终态结果（成功或不再重试的失败）
   * warm = 开抢前会话预热/续期的结果（不参与报名状态判断）
   * retry = 可重试的临时失败，轮询会继续（如「服务器繁忙」），界面显示"正在重试"
   * fatal = 明确失败且重试无用（名额已满、参数错、登录失效），已停止
   */
  kind?: 'enrol' | 'warm' | 'retry' | 'fatal'
}

export interface Favorite {
  acid: string
  name: string
  /** 报名开始/结束时间，原样保存接口字符串 */
  enrolStart?: string
  enrolEnd?: string
  actStart?: string
  /** 活动快照，用于离线渲染卡片 */
  snap: Activity
  /** 开抢时自动报名 */
  autoEnrol: boolean
  createdAt: number
  /** 最近一次自动报名的结果；有值且 at >= 报名开始时间表示已处理过 */
  result?: AutoEnrolResult
}

const KEY = 'erke.favorites.v1'
/** 收藏无上限会撑爆 localStorage（每条含 body 等长字段，先剥掉再存） */
const MAX = 200

type Map_ = Record<string, Favorite>

function readAll(): Map_ {
  try {
    return JSON.parse(localStorage.getItem(KEY) || '{}') || {}
  } catch {
    return {}
  }
}

function writeAll(map: Map_) {
  const list = Object.values(map)
    .sort((a, b) => b.createdAt - a.createdAt)
    .slice(0, MAX)
  const next: Map_ = {}
  for (const f of list) next[f.acid] = f
  localStorage.setItem(KEY, JSON.stringify(next))
}

/**
 * 详情页的 ac 字段很多很长（body 可能是整段 HTML），收藏只需要卡片要用的那些。
 * 不裁剪的话，收藏几十个活动就能把 localStorage 顶到配额。
 */
function slim(a: any): Activity {
  const pick = [
    'acid', 'name', 'zzmc', 'sqdw', 'hdjbmc', 'hdlx', 'ekey', 'hdxs', 'mxdx',
    'xq', 'location', 'logo', 'hb', 'startdatetime', 'enddatetime',
    'enrolstartdatetime', 'enrolenddatetime', 'pubdatetime', 'bmcount', 'bmrs'
  ]
  const out: any = {}
  for (const k of pick) {
    if (a[k] !== undefined && a[k] !== null) out[k] = a[k]
  }
  // 详情页返回的是大写字段，统一转小写键
  for (const k of pick) {
    const up = k.toUpperCase()
    if (a[up] !== undefined && a[up] !== null && out[k] === undefined) out[k] = a[up]
  }
  return out as Activity
}

export function allFavorites(): Favorite[] {
  return Object.values(readAll()).sort((a, b) => b.createdAt - a.createdAt)
}

export function getFavorite(acid: string): Favorite | null {
  return readAll()[acid] || null
}

export function isFavorite(acid: string): boolean {
  return !!readAll()[acid]
}

/** 收藏/取消收藏，返回操作后是否处于收藏状态 */
export function toggleFavorite(a: any, autoEnrol = false): boolean {
  const all = readAll()
  if (all[a.acid]) {
    delete all[a.acid]
    writeAll(all)
    return false
  }
  all[a.acid] = {
    acid: a.acid,
    // 列表接口是小写 name，详情接口是大写 NAME，两个都要认
    name: a.name || a.NAME || '',
    enrolStart: a.enrolstartdatetime || a.ENROLSTARTDATETIME,
    enrolEnd: a.enrolenddatetime || a.ENROLENDDATETIME,
    actStart: a.startdatetime || a.STARTDATETIME,
    snap: slim(a),
    autoEnrol,
    createdAt: Date.now()
  }
  writeAll(all)
  return true
}

/** 用最新的活动数据刷新快照与时间（进详情时调用，避免报名时间改了还按旧的排闹钟） */
export function refreshSnapshot(a: any) {
  const all = readAll()
  const cur = all[a.acid]
  if (!cur) return
  all[a.acid] = {
    ...cur,
    name: a.name || a.NAME || cur.name,
    enrolStart: a.enrolstartdatetime || a.ENROLSTARTDATETIME || cur.enrolStart,
    enrolEnd: a.enrolenddatetime || a.ENROLENDDATETIME || cur.enrolEnd,
    actStart: a.startdatetime || a.STARTDATETIME || cur.actStart,
    snap: slim({ ...cur.snap, ...a })
  }
  writeAll(all)
}

export function removeFavorite(acid: string) {
  const all = readAll()
  delete all[acid]
  writeAll(all)
}

export function setAutoEnrol(acid: string, on: boolean) {
  const all = readAll()
  const cur = all[acid]
  if (!cur) return
  all[acid] = { ...cur, autoEnrol: on }
  writeAll(all)
}

export function setResult(acid: string, r: AutoEnrolResult) {
  const all = readAll()
  const cur = all[acid]
  if (!cur) return
  all[acid] = { ...cur, result: r }
  writeAll(all)
}

/** 报名开始时间（毫秒）；没有或解析不了返回 null */
export function enrolStartOf(f: Favorite): number | null {
  const d = parseTime(f.enrolStart)
  return d ? d.getTime() : null
}

/**
 * 即将报名：报名开始时间还没到、且报名还没结束。
 * 按开始时间升序——最近要抢的排最前。
 */
export function upcomingFavorites(now = Date.now()): Favorite[] {
  return allFavorites()
    .filter((f) => {
      const s = enrolStartOf(f)
      if (s === null || s <= now) return false
      const e = parseTime(f.enrolEnd)
      return !e || e.getTime() > now
    })
    .sort((a, b) => (enrolStartOf(a) || 0) - (enrolStartOf(b) || 0))
}
