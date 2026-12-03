/**
 * 筛选与提醒参数 —— 按账号各存一份。
 *
 * 帮朋友抢的时候，两个人的学院、学期、活动类型偏好通常不一样；
 * 共用一份设置会导致"帮 A 抢的按 B 的口味筛"。所以除主题（全局外观）外，
 * 其余都跟着账号走，切换账号时重载。
 */
import { reactive, watch } from 'vue'
import type { AppSettings } from '@/api/types'
import { onAccountSwitch } from './account'
import { readScoped, writeScoped } from './ns'

const KEY = 'erke.settings.v1'
/** 主题是设备级偏好，不随账号切 */
const THEME_KEY = 'erke.theme.v1'

export const DEFAULT_SETTINGS: AppSettings = {
  college: '',
  xq: [],
  mxdx: [],
  refreshForeground: 300,
  refreshBackground: 60,
  notifyEnrolStart: true,
  notifyActStart: true,
  enrolLeadMinutes: 10,
  actLeadMinutes: 60,
  filterEnabled: true,
  theme: 'light'
}

function load(): AppSettings {
  let out: AppSettings = { ...DEFAULT_SETTINGS }
  try {
    const raw = readScoped(KEY)
    if (raw) out = { ...out, ...JSON.parse(raw) }
  } catch {
    /* 坏数据按默认值来 */
  }
  const t = localStorage.getItem(THEME_KEY)
  if (t === 'dark' || t === 'light') out.theme = t
  return out
}

export const settings = reactive<AppSettings>(load())

watch(
  settings,
  () => {
    const { theme, ...rest } = settings
    writeScoped(KEY, JSON.stringify(rest))
    localStorage.setItem(THEME_KEY, theme)
  },
  { deep: true }
)

/** 切账号：把这份设置直接换成新账号的 */
onAccountSwitch(() => {
  Object.assign(settings, load())
})

export function resetSettings() {
  Object.assign(settings, DEFAULT_SETTINGS)
}

/** 把"分钟"格式化成人类可读文本 */
export function humanMinutes(m: number): string {
  if (m <= 0) return '开始时'
  if (m < 60) return `${m} 分钟`
  if (m < 1440) {
    const h = m / 60
    return `${Number.isInteger(h) ? h : h.toFixed(1)} 小时`
  }
  const d = m / 1440
  return `${Number.isInteger(d) ? d : d.toFixed(1)} 天`
}
