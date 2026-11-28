<script setup lang="ts">
import { useRoute } from 'vue-router'
import TabBar from '@/components/TabBar.vue'

const route = useRoute()
</script>

<template>
  <div class="app-root">
    <router-view v-slot="{ Component }">
      <transition name="fade" mode="out-in">
        <component :is="Component" />
      </transition>
    </router-view>
    <TabBar v-if="route.meta.tab" :active="String(route.meta.tab)" />
  </div>
</template>

<style>
.app-root {
  height: 100%;
  position: relative;
  max-width: 640px;
  margin: 0 auto;
  background: var(--md-surface-1);
}
</style>
