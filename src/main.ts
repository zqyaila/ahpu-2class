import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { settings } from './store/settings'
import { ensureChannel } from './notify'
import './styles/tokens.css'
import './styles/global.css'

function applyTheme() {
  const t = settings.theme
  const dark =
    t === 'dark' || (t === 'auto' && window.matchMedia('(prefers-color-scheme: dark)').matches)
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) meta.setAttribute('content', dark ? '#0f172a' : '#2563EB')
}

applyTheme()

// 预创建通知渠道（Android 8+），失败不影响主流程
ensureChannel().catch(() => {})

createApp(App).use(router).mount('#app')
