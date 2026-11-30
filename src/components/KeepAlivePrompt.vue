<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import {
  promptOpen,
  promptItems,
  dismissKeepAlivePrompt,
  fixItem,
  ITEM_TEXT,
  type KeepAliveKey
} from '@/keepalive'

const router = useRouter()

const items = computed(() => promptItems.value.map((k) => ({ key: k, ...ITEM_TEXT[k] })))

/** 系统页面会把 App 压到后台，这里先收起弹窗，回来后再由保活页看状态 */
async function quickFix(k: KeepAliveKey) {
  await fixItem(k)
}

function goAll() {
  dismissKeepAlivePrompt()
  router.push('/keepalive')
}
</script>

<template>
  <transition name="fade">
    <div v-if="promptOpen" class="mask" @click.self="dismissKeepAlivePrompt()">
      <div class="sheet">
        <h3>让自动报名真能赶上</h3>
        <p class="sub">
          还差 {{ items.length }} 项系统授权。不补也能用，但 App 被系统清掉时大概率赶不上开抢。
        </p>

        <div v-for="it in items" :key="it.key" class="row">
          <div class="l">
            <strong>{{ it.title }}</strong>
            <span>{{ it.desc }}</span>
          </div>
          <button class="mini" @click="quickFix(it.key)">去开启</button>
        </div>

        <div class="acts">
          <button class="btn btn-ghost btn-sm" @click="dismissKeepAlivePrompt()">暂不设置</button>
          <button class="btn btn-tonal btn-sm" @click="goAll">查看全部设置</button>
        </div>
      </div>
    </div>
  </transition>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  z-index: 90;
  background: rgba(0, 0, 0, 0.42);
  display: flex;
  align-items: flex-end;
}

.sheet {
  width: 100%;
  background: var(--md-surface);
  border-radius: 20px 20px 0 0;
  padding: 20px 18px calc(var(--safe-bottom) + 18px);
  animation: up 0.22s ease;
}

@keyframes up {
  from {
    transform: translateY(14px);
    opacity: 0.6;
  }
}

.sheet h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 800;
}

.sub {
  margin: 6px 0 14px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--md-on-surface-3);
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-top: 1px solid var(--md-outline);
}

.l {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.l strong {
  font-size: 13.5px;
  font-weight: 600;
}

.l span {
  font-size: 11px;
  line-height: 1.5;
  color: var(--md-on-surface-3);
}

.mini {
  flex: none;
  padding: 6px 12px;
  border: 0;
  border-radius: 999px;
  background: var(--md-primary-container);
  color: var(--md-on-primary-container);
  font-size: 12px;
  font-weight: 600;
}

.acts {
  display: flex;
  gap: 10px;
  margin-top: 16px;
}

.acts .btn {
  flex: 1;
}
</style>
