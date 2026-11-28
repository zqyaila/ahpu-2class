/**
 * 应用内更新检查。
 *
 * 走 GitHub Releases：发版时把 APK 挂到 Release 的 assets 上，
 * 应用启动或手动点击时拉 /releases/latest 比对版本号。
 * 仓库是公开的，不需要 token；未认证请求限额 60 次/小时，够用。
 */

const OWNER = 'zqyaila'
const REPO = 'ahpu-2class'

export interface ReleaseInfo {
  /** 去掉 v 前缀的版本号，如 3.7.0 */
  version: string
  /** Release 正文（更新说明） */
  notes: string
  /** APK 直链 */
  apkUrl: string
  /** Release 页面 */
  pageUrl: string
  publishedAt: string
  /** 字节数 */
  size: number
}

export async function fetchLatestRelease(): Promise<ReleaseInfo | null> {
  try {
    const r = await fetch(`https://api.github.com/repos/${OWNER}/${REPO}/releases/latest`, {
      headers: { Accept: 'application/vnd.github+json' },
      cache: 'no-store'
    })
    if (!r.ok) return null

    const d: any = await r.json()
    const apk = (d.assets || []).find((a: any) => /\.apk$/i.test(String(a.name || '')))
    if (!apk) return null

    return {
      version: String(d.tag_name || '').replace(/^v/i, ''),
      notes: String(d.body || '').trim(),
      apkUrl: apk.browser_download_url,
      pageUrl: d.html_url || '',
      publishedAt: d.published_at || '',
      size: Number(apk.size || 0)
    }
  } catch {
    return null
  }
}

/** 语义化版本比较：a > b 返回正数 */
export function compareVersion(a: string, b: string): number {
  const pa = String(a)
    .split('.')
    .map((x) => parseInt(x, 10) || 0)
  const pb = String(b)
    .split('.')
    .map((x) => parseInt(x, 10) || 0)
  const n = Math.max(pa.length, pb.length)
  for (let i = 0; i < n; i++) {
    const x = pa[i] || 0
    const y = pb[i] || 0
    if (x !== y) return x - y
  }
  return 0
}

export function formatSize(bytes: number): string {
  if (!bytes) return ''
  const mb = bytes / 1024 / 1024
  return mb >= 1 ? `${mb.toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`
}
