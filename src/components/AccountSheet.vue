<script setup lang="ts">
/**
 * 账号快捷切换面板。
 *
 * 以前换账号要「我的 → 账号管理 → 点一个 → 回首页」，帮朋友抢的时候一天要重复好几遍。
 * 这里从首页头像直接拉起，一步切换；每个人的收藏、筛选、提醒都是独立的，
 * 所以切换后首页看到的就是那个人的东西。
 */
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { accountState, currentAccount, switchAccount } from '@/store/account'
import { autoEnrolCount } from '@/store/favorite'

defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'close'): void }>()

const router = useRouter()

/** 最近用过的排前面，正在用的一定在最上 */
const accounts = computed(() =>
  [...accountState.accounts].sort((a, b) => (b.lastActive || 0) - (a.lastActive || 0))
)

function isCurrent(id: string) {
  return currentAccount.value?.id === id
}

function pick(id: string) {
  // switchAccount 会同步通知各 store 重载，首页自己会刷新，这里只管关面板
  if (!isCurrent(id)) switchAccount(id)
  emit('close')
}

function go(path: string) {
  emit('close')
  router.push(path)
}
</script>

<template>
  <teleport to="body">
    <div v-if="open" class="mask" @click.self="emit('close')">
      <div class="sheet">
        <div class="grip" />
        <div class="hd">
          <h3>切换账号</h3>
          <span class="cnt">{{ accounts.length }} 个</span>
        </div>
        <p class="tip">收藏、筛选、提醒按账号各自保存；开着的自动报名会继续在后台跑。</p>

        <div class="list">
          <button
            v-for="a in accounts"
            :key="a.id"
            class="item"
            :class="{ on: isCurrent(a.id) }"
            @click="pick(a.id)"
          >
            <span class="ava">
              <img v-if="a.avatar" :src="a.avatar" alt="" />
              <i v-else>{{ (a.name || '同').slice(-1) }}</i>
            </span>
            <span class="info">
              <span class="nm">
                {{ a.name || '未命名账号' }}
                <em v-if="isCurrent(a.id)" class="badge">当前</em>
              </span>
              <span class="sub">{{ a.xh || a.uid.slice(0, 10) + '…' }}</span>
            </span>
            <span v-if="autoEnrolCount(a.uid) > 0" class="sc">
              抢 {{ autoEnrolCount(a.uid) }} 个
            </span>
            <span v-else-if="isCurrent(a.id)" class="tick">✓</span>
          </button>
        </div>

        <p class="note">
          学校认证中心一台设备只保留一个会话：非当前账号的登录过期后，
          要切过去点一次「刷新登录」重新登（可能会要密码），后台报名才会继续。
        </p>

        <div class="acts">
          <button class="act" @click="go('/login?add=1')">+ 添加账号</button>
          <button class="act ghost" @click="go('/accounts')">管理账号</button>
        </div>
      </div>
    </div>
  </teleport>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: rgba(0, 0, 0, 0.42);
  display: flex;
  align-items: flex-end;
  animation: fade 0.16s ease;
}

.sheet {
  width: 100%;
  max-height: 78vh;
  overflow-y: auto;
  background: var(--md-surface);
  border-radius: 22px 22px 0 0;
  padding: 8px 16px calc(16px + env(safe-area-inset-bottom));
  animation: rise 0.22s cubic-bezier(0.22, 1, 0.36, 1);
}

@keyframes fade {
  from {
    opacity: 0;
  }
}

@keyframes rise {
  from {
    transform: translateY(24px);
  }
}

.grip {
  width: 36px;
  height: 4px;
  border-radius: 2px;
  background: var(--md-outline);
  margin: 4px auto 10px;
}

.hd {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.hd h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 800;
}

.cnt {
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.tip {
  margin: 6px 0 12px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--md-on-surface-3);
}

.list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.item {
  display: flex;
  align-items: center;
  gap: 11px;
  width: 100%;
  padding: 10px 12px;
  border-radius: var(--radius-md);
  background: var(--md-surface-2);
  border: 1.5px solid transparent;
  text-align: left;
}

.item.on {
  border-color: var(--md-primary);
  background: var(--md-primary-container);
}

.ava {
  width: 42px;
  height: 42px;
  border-radius: 14px;
  overflow: hidden;
  flex: none;
  background: linear-gradient(135deg, var(--md-primary), var(--md-tertiary));
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 800;
  font-size: 16px;
}

.ava img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.ava i {
  font-style: normal;
}

.info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.nm {
  font-size: 14px;
  font-weight: 700;
  display: flex;
  align-items: center;
  gap: 6px;
}

.badge {
  font-style: normal;
  font-size: 9.5px;
  font-weight: 700;
  padding: 1px 6px;
  border-radius: var(--radius-full);
  background: var(--md-primary);
  color: #fff;
}

.sub {
  font-size: 11.5px;
  color: var(--md-on-surface-3);
}

.sc {
  flex: none;
  font-size: 10.5px;
  font-weight: 700;
  padding: 3px 8px;
  border-radius: var(--radius-full);
  background: var(--md-success-container);
  color: var(--md-success);
}

.tick {
  flex: none;
  color: var(--md-primary);
  font-weight: 800;
}

.note {
  margin: 12px 0 0;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  background: var(--md-surface-2);
  font-size: 10.5px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
}

.acts {
  display: flex;
  gap: 10px;
  margin-top: 14px;
}

.act {
  flex: 1;
  height: 42px;
  border-radius: var(--radius-full);
  background: var(--md-primary);
  color: #fff;
  font-size: 13px;
  font-weight: 700;
}

.act.ghost {
  background: var(--md-surface-2);
  color: var(--md-on-surface);
}
</style>
