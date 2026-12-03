import { reactive, computed, watch } from 'vue'
import type { Account } from '@/api/types'

const K_ACCOUNTS = 'erke.accounts.v1'
const K_CURRENT = 'erke.current.v1'

/** 删账号时要一起清掉的按账号隔离数据（key 前缀见各 store 与 ns.ts） */
const SCOPED_KEYS = [
  'erke.favorites.v1',
  'erke.settings.v1',
  'erke.reminders.v1',
  'erke.myacts.v1',
  'erke.signcodes.v1',
  'erke.homecache.v1'
]

function readAccounts(): Account[] {
  try {
    const raw = localStorage.getItem(K_ACCOUNTS)
    if (!raw) return []
    const arr = JSON.parse(raw)
    return Array.isArray(arr) ? arr.filter((a) => a && a.uid && a.cookie) : []
  } catch {
    return []
  }
}

const state = reactive({
  accounts: readAccounts(),
  currentId: localStorage.getItem(K_CURRENT) || ''
})

export const accountState = state

export const currentAccount = computed<Account | null>(() => {
  const hit = state.accounts.find((a) => a.id === state.currentId)
  return hit || null
})

export const isLoggedIn = computed(() => !!currentAccount.value)

export const currentUid = computed(() => currentAccount.value?.uid || '')
export const currentCookie = computed(() => currentAccount.value?.cookie || '')

/* ---------------- 切换通知 ---------------- */

type SwitchHandler = (uid: string, prev: string) => void
const switchHandlers = new Set<SwitchHandler>()

/**
 * 账号切换后要重载自己的数据（设置、收藏视图等）。
 * 各 store 在模块初始化时注册一次；切账号时同步调用，
 * 这样页面上的 computed 立刻按新账号重算，不会先闪一下上一个账号的数据。
 */
export function onAccountSwitch(fn: SwitchHandler) {
  switchHandlers.add(fn)
  return () => switchHandlers.delete(fn)
}

function notifySwitch(prev: string) {
  const uid = state.currentId
  for (const fn of switchHandlers) {
    try {
      fn(uid, prev)
    } catch {
      /* 单个订阅出错不能影响切换本身 */
    }
  }
}

function persist() {
  localStorage.setItem(K_ACCOUNTS, JSON.stringify(state.accounts))
  localStorage.setItem(K_CURRENT, state.currentId)
  // 供原生登录插件与调试读取（原生侧只认当前账号）
  if (currentAccount.value) {
    localStorage.setItem('userId', currentAccount.value.uid)
    localStorage.setItem('xh', currentAccount.value.xh || '')
  }
}

watch(() => state.accounts, persist, { deep: true })
watch(() => state.currentId, persist)

/** 新增或更新账号（同一个 uid 视为同一账号） */
export function upsertAccount(patch: Partial<Account> & { uid: string; cookie: string }) {
  const idx = state.accounts.findIndex((a) => a.uid === patch.uid)
  const base: Account = {
    id: patch.uid,
    uid: patch.uid,
    cookie: patch.cookie,
    name: '',
    xh: '',
    phone: '',
    avatar: '',
    lastActive: Date.now()
  }
  const prev = state.currentId
  if (idx >= 0) {
    state.accounts[idx] = { ...state.accounts[idx], ...patch, lastActive: Date.now() }
  } else {
    state.accounts.push({ ...base, ...patch, lastActive: Date.now() })
  }
  state.currentId = patch.uid
  persist()
  if (prev !== state.currentId) notifySwitch(prev)
}

export function switchAccount(id: string) {
  if (!state.accounts.some((a) => a.id === id)) return
  if (state.currentId === id) return
  const prev = state.currentId
  state.currentId = id
  persist()
  notifySwitch(prev)
}

export function removeAccount(id: string) {
  const idx = state.accounts.findIndex((a) => a.id === id)
  if (idx < 0) return
  state.accounts.splice(idx, 1)
  // 这个人的收藏、设置、提醒跟着一起删，否则同一台设备上换号会被下一个人看到
  for (const base of SCOPED_KEYS) {
    try {
      localStorage.removeItem(`${base}.u.${id}`)
    } catch {
      /* 忽略 */
    }
  }
  const prev = state.currentId
  if (state.currentId === id) {
    state.currentId = state.accounts[0]?.id || ''
  }
  persist()
  if (prev !== state.currentId) notifySwitch(prev)
}

/** 会话可能已失效时更新 cookie */
export function updateCookie(uid: string, cookie: string) {
  const acc = state.accounts.find((a) => a.uid === uid)
  if (acc) {
    acc.cookie = cookie
    acc.lastActive = Date.now()
    persist()
  }
}

/** 更新账号资料（姓名/学号/专业/学院等） */
export function setAccountProfile(uid: string, patch: Partial<Account>) {
  const acc = state.accounts.find((a) => a.uid === uid)
  if (!acc) return
  Object.assign(acc, patch)
  persist()
}

/** 当前账号的学院（无则空串） */
export function collegeOfCurrent(): string {
  return currentAccount.value?.college || ''
}

export function touchCurrent() {
  const acc = currentAccount.value
  if (acc) {
    acc.lastActive = Date.now()
    persist()
  }
}

/** 按 uid 找账号（自动报名要用它取 cookie） */
export function accountOf(uid: string): Account | null {
  return state.accounts.find((a) => a.uid === uid) || null
}
