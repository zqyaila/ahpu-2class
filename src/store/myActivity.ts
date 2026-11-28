export interface MyAct {
  acid: string
  name: string
  xs: number
  hd: string
  start: string
  status: string
  at: number
}

const KEY = 'erke.myacts.v1'

export function allMyActivities(): MyAct[] {
  try {
    const arr = JSON.parse(localStorage.getItem(KEY) || '[]')
    return Array.isArray(arr) ? arr : []
  } catch {
    return []
  }
}

export function recordMyActivity(a: Omit<MyAct, 'at'>) {
  const arr = allMyActivities().filter((x) => x.acid !== a.acid)
  arr.unshift({ ...a, at: Date.now() })
  localStorage.setItem(KEY, JSON.stringify(arr.slice(0, 300)))
}

export function removeMyActivity(acid: string) {
  const arr = allMyActivities().filter((x) => x.acid !== acid)
  localStorage.setItem(KEY, JSON.stringify(arr))
}

/** 五育归类：正德 / 学智 / 壮体 / 乐美 / 勤劳 / 和其他 */
export function wuyuOf(ekey?: string, hdlx?: string): string {
  const s = `${ekey || ''}${hdlx || ''}`
  if (s.includes('正') || s.includes('德')) return '德'
  if (s.includes('学') || s.includes('智')) return '智'
  if (s.includes('壮') || s.includes('体')) return '体'
  if (s.includes('乐') || s.includes('美')) return '美'
  if (s.includes('勤') || s.includes('劳')) return '劳'
  return '和'
}

export interface HdStat {
  hd: string
  count: number
  xs: number
}

export function statsByHd(): HdStat[] {
  const map: Record<string, HdStat> = {}
  for (const a of allMyActivities()) {
    const k = a.hd || '和'
    if (!map[k]) map[k] = { hd: k, count: 0, xs: 0 }
    map[k].count += 1
    map[k].xs += a.xs || 0
  }
  const order = ['德', '智', '体', '美', '劳', '和']
  return order.filter((k) => map[k]).map((k) => map[k])
}
