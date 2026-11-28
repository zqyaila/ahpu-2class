import { reactive, watch } from 'vue'
import type { AppSettings } from '@/api/types'

const KEY = 'erke.settings.v1'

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
  try {
    const raw = localStorage.getItem(KEY)
    if (!raw) return { ...DEFAULT_SETTINGS }
    return { ...DEFAULT_SETTINGS, ...JSON.parse(raw) }
  } catch {
    return { ...DEFAULT_SETTINGS }
  }
}

export const settings = reactive<AppSettings>(load())

watch(
  settings,
  () => {
    localStorage.setItem(KEY, JSON.stringify(settings))
  },
  { deep: true }
)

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
