import { reactive, computed, watch } from 'vue'
import type { Account } from '@/api/types'

const K_ACCOUNTS = 'erke.accounts.v1'
const K_CURRENT = 'erke.current.v1'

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

function persist() {
  localStorage.setItem(K_ACCOUNTS, JSON.stringify(state.accounts))
  localStorage.setItem(K_CURRENT, state.currentId)
  // 供原生登录插件与调试读取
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
  if (idx >= 0) {
    state.accounts[idx] = { ...state.accounts[idx], ...patch, lastActive: Date.now() }
  } else {
    state.accounts.push({ ...base, ...patch, lastActive: Date.now() })
  }
  state.currentId = patch.uid
}

export function switchAccount(id: string) {
  if (state.accounts.some((a) => a.id === id)) {
    state.currentId = id
    persist()
  }
}

export function removeAccount(id: string) {
  const idx = state.accounts.findIndex((a) => a.id === id)
  if (idx < 0) return
  state.accounts.splice(idx, 1)
  if (state.currentId === id) {
    state.currentId = state.accounts[0]?.id || ''
  }
  persist()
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
