<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { registerPlugin, Capacitor } from '@capacitor/core'
import { upsertAccount } from '@/store/account'
import { silentRelogin } from '@/session'
import { getUserDetail } from '@/api'
import { inferCollege } from '@/data/colleges'

const CasLogin = registerPlugin<any>('CasLogin')

const router = useRouter()
const route = useRoute()
const loading = ref(false)
const clearing = ref(false)
const isNative = Capacitor.isNativePlatform()
const error = ref('')
const manualCookie = ref('')
const showManual = ref(false)
const tapCount = ref(0)

/**
 * 会话失效后自动重登的次数。
 *
 * 必须有上限：静默重登"成功"但服务端其实仍然不认这个会话时，
 * 「跳登录 → 重登成功 → 回页面 → 又失效 → 再跳登录」会变成死循环，
 * 比现在的表现更糟。试两次还不行就停在这里等用户操作。
 */
const AUTO_KEY = 'erke.login.autoTries'

/** 登录成功后的去向：添加账号则回账号列表，否则按 redirect 走 */
function afterLogin() {
  sessionStorage.removeItem(AUTO_KEY)
  if (route.query.add === '1') {
    router.replace('/accounts')
    return
  }
  router.replace(String(route.query.redirect || '/home'))
}

onMounted(async () => {
  // 网页版走代理登录，完成后 server.js 会跳回 /?yb_uid=xxx#/home
  const q = new URLSearchParams(location.search)
  const uid = q.get('yb_uid')
  if (uid) {
    history.replaceState(null, '', location.pathname + location.hash)
    finishWebLogin(uid)
    return
  }

  // 添加账号：先清掉上一位用户留在认证中心的单点登录会话，
  // 否则 WebView 打开登录页会被直接放行成同一个人
  if (route.query.add === '1' && Capacitor.isNativePlatform()) {
    clearing.value = true
    try {
      await CasLogin.clearSession()
    } catch {
      /* 清不掉也继续，用户仍可尝试登录 */
    } finally {
      clearing.value = false
    }
    return
  }

  // 会话过期被踢回来时自动重试一次：
  // 先再试一次静默重登（跳转这一段 WebView 通常已经就绪，成功率比请求层那一次高），
  // 静默拿不到会话再打开可见登录窗口——认证中心的会话若还在，用户会看到它一闪而过。
  if (route.query.auto === '1' && Capacitor.isNativePlatform()) {
    const tries = Number(sessionStorage.getItem(AUTO_KEY) || 0)
    if (tries >= 2) {
      error.value = '自动重新登录没成功，请点下面的按钮手动登录一次'
      return
    }
    sessionStorage.setItem(AUTO_KEY, String(tries + 1))
    setTimeout(async () => {
      if (loading.value || clearing.value) return
      if (await silentRelogin(true)) {
        afterLogin()
        return
      }
      doLogin()
    }, 400)
  }
})

/** 网页版登录收尾：会话已在同源 Cookie 里，这里只需拿 uid 与资料 */
async function finishWebLogin(uid: string) {
  loading.value = true
  upsertAccount({ uid, cookie: 'web' })
  try {
    const u = await getUserDetail()
    const major = u?.zy || ''
    upsertAccount({
      uid,
      cookie: 'web',
      name: u?.xm,
      xh: u?.xh,
      avatar: u?.avatar,
      phone: u?.phone,
      major,
      colleges: inferCollege(major) ? [inferCollege(major)] : []
    })
  } catch (e) {
    /* 会话可能尚未生效，进首页后会再补 */
  } finally {
    loading.value = false
    afterLogin()
  }
}

async function doLogin() {
  if (loading.value) return
  error.value = ''
  if (!Capacitor.isNativePlatform()) {
    // 网页版：整条 CAS 链路经本地代理，登录后回到本域
    location.href = '/api/login_ahpu.jsp'
    return
  }
  loading.value = true
  try {
    const res = await CasLogin.login()
    if (!res || !res.uid || !res.cookie) {
      error.value = '未获取到登录信息，请重试'
      return
    }
    let name = ''
    let xh = ''
    let avatar = ''
    try {
      // 写入临时账号后才能调用户信息接口
      upsertAccount({ uid: res.uid, cookie: res.cookie })
      const u = await getUserDetail()
      name = u?.xm || ''
      xh = u?.xh || ''
      avatar = u?.avatar || ''
      const major = u?.zy || ''
      // 接口不返回学院，靠专业名推断；推断不出时由用户在设置里选
      const college = inferCollege(major)
      upsertAccount({
        uid: res.uid,
        cookie: res.cookie,
        name,
        xh,
        avatar,
        phone: u?.phone || '',
        major,
        colleges: college ? [college] : []
      })
    } catch {
      upsertAccount({ uid: res.uid, cookie: res.cookie })
    }
    afterLogin()
  } catch (e: any) {
    error.value = e?.message || '登录失败'
  } finally {
    loading.value = false
  }
}

function onTitleTap() {
  tapCount.value++
  if (tapCount.value >= 5) {
    showManual.value = true
    tapCount.value = 0
  }
}

function applyManual() {
  const raw = manualCookie.value.trim()
  const m = raw.match(/JSESSIONID=([A-Fa-f0-9]+)/i)
  const uidm = raw.match(/yb_uid=([a-z0-9]+)/i)
  if (!m || !uidm) {
    error.value = '格式不对，需要包含 JSESSIONID 与 yb_uid'
    return
  }
  upsertAccount({ uid: uidm[1], cookie: `JSESSIONID=${m[1]}` })
  getUserDetail()
    .then((u) => {
      const major = u?.zy || ''
      upsertAccount({
        uid: uidm[1],
        cookie: `JSESSIONID=${m[1]}`,
        name: u?.xm,
        xh: u?.xh,
        avatar: u?.avatar,
        major,
        colleges: inferCollege(major) ? [inferCollege(major)] : []
      })
    })
    .catch(() => {})
    .finally(() => afterLogin())
}
</script>

<template>
  <div class="login">
    <div class="hero">
      <div class="logo">二课</div>
      <h1 @click="onTitleTap">二课助手</h1>
      <p>安徽工程大学 · 第二课堂</p>
    </div>

    <div class="panel">
      <div class="tip">
        <span class="dot" />
        <span v-if="clearing">正在退出上一位账号的登录状态…</span>
        <span v-else-if="route.query.add === '1'">
          {{ isNative ? '已退出上一位账号，请使用新学号登录' : '浏览器可能保留上次认证；若自动登录了同一账号，请先在浏览器退出统一认证' }}
        </span>
        <span v-else-if="route.query.auto === '1'">
          登录状态已过期，正在重新登录。认证中心的会话还在时会自动进入；
          需要输密码说明那边的会话也过期了，登录一次即可，不用先退出登录。
        </span>
        <span v-else>使用学校统一身份认证登录，需在跳转页面完成一次滑块验证</span>
      </div>

      <button class="btn primary-btn" :disabled="loading || clearing" @click="doLogin">
        <span v-if="clearing" class="spin">准备中…</span>
        <span v-else-if="!loading">学号密码登录</span>
        <span v-else class="spin">登录中…</span>
      </button>

      <p v-if="error" class="err">{{ error }}</p>

      <div v-if="showManual" class="manual">
        <label>导入登录信息（粘贴含 JSESSIONID 与 yb_uid 的地址）</label>
        <textarea v-model="manualCookie" rows="3" placeholder="http://2ndc.ahpu.edu.cn/yb/#/?yb_uid=xxxx  JSESSIONID=xxxx" />
        <button class="btn btn-ghost btn-sm" @click="applyManual">确认导入</button>
      </div>

      <p class="foot">登录信息仅保存在本机，不会上传任何服务器</p>
    </div>
  </div>
</template>

<style scoped>
.login {
  min-height: 100%;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 0 24px calc(40px + var(--safe-bottom));
  background:
    radial-gradient(120% 60% at 50% 0%, var(--md-primary-container) 0%, transparent 60%),
    var(--md-surface-1);
}

.hero {
  text-align: center;
  margin-bottom: 28px;
}

.logo {
  width: 76px;
  height: 76px;
  margin: 0 auto 16px;
  border-radius: 22px;
  background: linear-gradient(135deg, var(--md-primary), var(--md-tertiary));
  color: #fff;
  font-size: 26px;
  font-weight: 800;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 10px 30px color-mix(in srgb, var(--md-primary) 35%, transparent);
  letter-spacing: 1px;
}

h1 {
  font-size: 24px;
  margin: 0 0 6px;
  font-weight: 800;
  letter-spacing: 0.5px;
}

.hero p {
  margin: 0;
  color: var(--md-on-surface-2);
  font-size: 13px;
}

.panel {
  background: var(--md-surface);
  border-radius: var(--radius-xl);
  padding: 22px 20px;
  box-shadow: var(--shadow-2);
}

.tip {
  display: flex;
  gap: 8px;
  align-items: flex-start;
  font-size: 12.5px;
  color: var(--md-on-surface-2);
  line-height: 1.6;
  margin-bottom: 18px;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--md-primary);
  margin-top: 7px;
  flex: none;
}

.primary-btn {
  width: 100%;
  height: 50px;
  font-size: 16px;
}

.err {
  color: var(--md-error);
  font-size: 13px;
  margin: 12px 0 0;
  text-align: center;
}

.foot {
  text-align: center;
  font-size: 11.5px;
  color: var(--md-on-surface-3);
  margin: 18px 0 0;
}

.manual {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px dashed var(--md-outline);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.manual label {
  font-size: 12px;
  color: var(--md-on-surface-2);
}

.manual textarea {
  width: 100%;
  border: 1px solid var(--md-outline);
  border-radius: var(--radius-sm);
  padding: 10px;
  background: var(--md-surface-1);
  resize: none;
  font-size: 12px;
}

.spin {
  opacity: 0.85;
}
</style>
