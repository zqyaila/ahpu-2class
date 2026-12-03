<script setup lang="ts">
import { useRouter } from 'vue-router'
import { goBack } from '@/nav'
import { accountState, currentAccount, switchAccount, removeAccount } from '@/store/account'
import { allFavorites } from '@/store/favorite'
import { coEnrol } from '@/store/coEnrol'
import { cancelNativeSchedule } from '@/autoEnrol'

const router = useRouter()

function isCurrent(id: string) {
  return currentAccount.value?.id === id
}

function choose(id: string) {
  if (isCurrent(id)) return
  switchAccount(id)
  router.replace('/home')
}

function del(id: string, name?: string) {
  if (
    !confirm(
      `删除账号「${name || '未命名'}」？\n本地登录信息、收藏、筛选设置都会一起清除，` +
        `该账号排着的自动报名也会撤掉。`
    )
  ) {
    return
  }
  // 先把这个人排着的后台报名全部撤销，别删了账号还在拿旧会话替人抢
  for (const f of allFavorites(id)) cancelNativeSchedule(f.acid, id)
  // 共同报名的排除名单里也别留着他的 uid（同名重新登录时会被莫名跳过）
  const i = coEnrol.skip.indexOf(id)
  if (i >= 0) coEnrol.skip.splice(i, 1)
  removeAccount(id)
  if (!accountState.accounts.length) router.replace('/login')
}

function add() {
  // add=1 告诉路由守卫：这是"再加一个账号"，不要因为已登录而弹回首页
  router.push({ path: '/login', query: { add: '1' } })
}

function fmt(ts: number) {
  const d = new Date(ts)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getMonth() + 1}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
</script>

<template>
  <div class="page-plain acc">
    <header class="hd">
      <button class="back" @click="goBack()">
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="m14.5 5-7 7 7 7"/></svg>
      </button>
      <h1>账号管理</h1>
    </header>

    <div class="wrap">
      <div
        v-for="a in accountState.accounts"
        :key="a.id"
        class="acc-item card"
        :class="{ on: isCurrent(a.id) }"
        @click="choose(a.id)"
      >
        <div class="ava">
          <img v-if="a.avatar" :src="a.avatar" alt="" />
          <span v-else>{{ (a.name || '同').slice(-1) }}</span>
        </div>
        <div class="info">
          <div class="nm">
            {{ a.name || '未命名账号' }}
            <span v-if="isCurrent(a.id)" class="badge">当前</span>
          </div>
          <div class="sub">{{ a.xh || a.uid.slice(0, 10) + '…' }}</div>
          <div class="time">最近使用 {{ fmt(a.lastActive) }}</div>
        </div>
        <button class="del" @click.stop="del(a.id, a.name)">删除</button>
      </div>

      <div v-if="!accountState.accounts.length" class="empty">
        <span class="emoji">👥</span>
        <p>还没有添加账号</p>
      </div>

      <button class="btn add" @click="add">+ 添加账号</button>

      <p class="tip">
        每个账号的收藏、筛选条件、提醒和自动报名都是独立的，切换后互不影响；
        已经排好的后台报名任务会继续按各自的账号跑，不用停留在那个账号上。
      </p>

      <p class="tip">
        要注意：学校认证中心在一台设备上只保留一份会话，谁最后登录就是谁。
        非当前账号的登录过期后，要切过去在「我的收藏」点一次「刷新登录」重新登
        （可能会要密码），它的后台报名才会继续。
      </p>
    </div>
  </div>
</template>

<style scoped>
.acc {
  padding-bottom: 30px;
}

.hd {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: calc(var(--safe-top) + 12px) 14px 10px;
}

.back {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  background: var(--md-surface);
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--shadow-1);
}

.hd h1 {
  margin: 0;
  font-size: 19px;
  font-weight: 800;
}

.wrap {
  padding: 0 14px;
}

.acc-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px;
  margin-bottom: 10px;
  border: 1.5px solid transparent;
}

.acc-item.on {
  border-color: var(--md-primary);
}

.ava {
  width: 46px;
  height: 46px;
  border-radius: 15px;
  overflow: hidden;
  flex: none;
  background: linear-gradient(135deg, var(--md-primary), var(--md-tertiary));
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 800;
}

.ava img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.info {
  flex: 1;
  min-width: 0;
}

.nm {
  font-size: 14.5px;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 6px;
}

.badge {
  font-size: 10px;
  font-weight: 700;
  padding: 1px 7px;
  border-radius: var(--radius-full);
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
}

.sub {
  font-size: 12px;
  color: var(--md-on-surface-2);
  margin-top: 2px;
}

.time {
  font-size: 10.5px;
  color: var(--md-on-surface-3);
  margin-top: 3px;
}

.del {
  font-size: 12px;
  color: var(--md-error);
  padding: 6px 10px;
  border-radius: var(--radius-full);
  background: var(--md-error-container);
}

.add {
  width: 100%;
  margin-top: 4px;
}

.tip {
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--md-on-surface-3);
  margin: 16px 4px 0;
}
</style>
