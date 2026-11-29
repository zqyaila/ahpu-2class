/**
 * 二课助手 · 网页版服务器
 *
 * 三件事：
 *   1. 托管 dist/ 静态文件
 *   2. 反向代理：业务接口（2ndc）+ 统一身份认证（ids），解决 CORS 与登录态问题
 *   3. 改写 CAS 的 302 跳转，把用户全程留在本域，从而拿到登录会话
 *
 * 为什么必须代理登录：
 *   CAS 的 service 参数写死为 http://2ndc.ahpu.edu.cn/login_ahpu.jsp，
 *   若不改写跳转，用户登录完会被带到源站域名，Cookie 落在源站域，本域读不到。
 *   这里只改响应头里的 Location，不动 service 参数（改了会导致 ticket 校验失败）。
 *
 * 无第三方依赖。
 */

const http = require('http')
const https = require('https')
const fs = require('fs')
const path = require('path')
const { exec } = require('child_process')

const PORT = Number(process.env.PORT || 8080)
const ROOT = path.join(__dirname, 'dist')
const VERBOSE = process.env.QUIET !== '1'

const SITE = { host: '2ndc.ahpu.edu.cn', proto: 'http', port: 80 }
const CAS = { host: 'ids.ahpu.edu.cn', proto: 'https', port: 443 }

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
  '.woff': 'font/woff',
  '.woff2': 'font/woff2',
  '.map': 'application/json; charset=utf-8'
}

/* ---------------- 路由判定 ---------------- */

/**
 * 注意：**必须保留 query string**。
 * 之前在这里只取 pathname，导致 /api/wxController/getActivity?acid=xxx 的
 * acid/openId、以及 /authserver/login?service=xxx 的 service 全部丢失，
 * 表现为接口返回空数据、登录页加载不出来。
 */
function routeOf(rawUrl) {
  const qi = rawUrl.indexOf('?')
  const pathname = qi >= 0 ? rawUrl.slice(0, qi) : rawUrl
  const search = qi >= 0 ? rawUrl.slice(qi) : ''

  // 统一身份认证（HTTPS）
  if (pathname.startsWith('/authserver')) {
    return { up: CAS, path: pathname + search }
  }

  // 业务接口（前端统一走 /api 前缀）
  if (pathname === '/api') return { up: SITE, path: '/' + search }
  if (pathname.startsWith('/api/')) {
    return { up: SITE, path: pathname.slice(4) + search }
  }

  // 登录相关：CAS 回跳、票根校验、票据兑换
  if (
    pathname.startsWith('/login_ahpu.jsp') ||
    pathname.startsWith('/loginService') ||
    pathname.startsWith('/logout') ||
    pathname.startsWith('/xbsoft')
  ) {
    return { up: SITE, path: pathname + search }
  }

  // 源站 H5 应用：登录成功后不需要进入，交给 SPA
  if (pathname === '/yb' || pathname.startsWith('/yb/')) return { yb: true }

  return null
}

/* ---------------- 跳转改写：把用户留在本域 ---------------- */

function rewriteLocation(loc) {
  if (!loc) return loc

  // 登录完成：/yb/#/?yb_uid=xxx → 回 SPA 并带上 uid
  const m = loc.match(/yb_uid=([A-Za-z0-9]+)/)
  if (m) return `/?yb_uid=${m[1]}#/home`

  // CAS → 本域 /authserver/*
  if (/^https?:\/\/ids\.ahpu\.edu\.cn/i.test(loc)) {
    return loc.replace(/^https?:\/\/ids\.ahpu\.edu\.cn/i, '')
  }

  // 业务站 → 本域 /api/*
  if (/^https?:\/\/2ndc\.ahpu\.edu\.cn/i.test(loc)) {
    return '/api' + loc.replace(/^https?:\/\/2ndc\.ahpu\.edu\.cn/i, '')
  }

  return loc
}

/**
 * 修整上游的 Set-Cookie，否则 localhost 下浏览器会整条丢弃：
 * - domain= 与当前域不符 → 丢
 * - Secure 但当前是 http → 丢
 * - SameSite=None 必须搭配 Secure，去掉 Secure 后浏览器会直接拒绝整条
 */
function sanitizeCookie(c) {
  return c
    .replace(/;\s*domain=[^;]*/gi, '')
    .replace(/;\s*secure/gi, '')
    .replace(/;\s*samesite=none/gi, '')
}

/* ---------------- 代理 ---------------- */

function proxy(req, res, target) {
  const isHttps = target.up.proto === 'https'
  const mod = isHttps ? https : http

  const headers = Object.assign({}, req.headers)
  headers.host = target.up.host
  headers.origin = `${target.up.proto}://${target.up.host}`
  // 只把域名换成上游，保留原始路径——整段覆盖会丢掉 CAS 回跳所需的 referer 路径
  if (headers.referer) {
    headers.referer = headers.referer.replace(
      /^https?:\/\/[^/]+/i,
      `${target.up.proto}://${target.up.host}`
    )
  } else {
    headers.referer = `${target.up.proto}://${target.up.host}/`
  }
  // 不向上游要压缩，避免 content-encoding 与改写冲突
  delete headers['accept-encoding']

  const started = Date.now()

  const upReq = mod.request(
    {
      hostname: target.up.host,
      port: target.up.port,
      method: req.method,
      path: target.path,
      headers
    },
    (upRes) => {
      const h = Object.assign({}, upRes.headers)

      if (h.location) h.location = rewriteLocation(h.location)
      if (h['set-cookie']) h['set-cookie'] = h['set-cookie'].map(sanitizeCookie)

      delete h['content-security-policy']
      delete h['content-security-policy-report-only']
      delete h['x-frame-options']
      delete h['content-encoding']
      delete h['transfer-encoding']

      if (VERBOSE) {
        let extra = ''
        // 302 的去向是排查登录问题的关键，打印出来
        if (h.location) extra += `  → ${String(h.location).slice(0, 120)}`
        if (Array.isArray(h['set-cookie']) && h['set-cookie'].length) {
          extra += `  [cookie: ${h['set-cookie'].map((c) => String(c).split('=')[0]).join(',')}]`
        }
        console.log(
          `  ${req.method} ${target.path} -> ${target.up.host} ${upRes.statusCode}${extra} (${Date.now() - started}ms)`
        )
      }

      res.writeHead(upRes.statusCode || 502, h)
      upRes.pipe(res)
    }
  )

  upReq.on('error', (e) => {
    console.error(`  [ERR] ${req.method} ${target.path} -> ${target.up.host} : ${e.message}`)
    res.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8' })
    res.end(
      '上游请求失败：' +
        e.message +
        '\n目标：' +
        target.up.host +
        target.path +
        '\n请确认本机能否访问该域名（校园网或 VPN）'
    )
  })

  req.pipe(upReq)
}

/* ---------------- 静态文件 ---------------- */

function sendFile(res, file) {
  fs.readFile(file, (err, buf) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' })
      res.end('Not Found')
      return
    }
    res.writeHead(200, {
      'Content-Type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream',
      'Cache-Control': file.endsWith('index.html') ? 'no-cache' : 'public, max-age=86400'
    })
    res.end(buf)
  })
}

/* ---------------- 主流程 ---------------- */

const server = http.createServer((req, res) => {
  const r = routeOf(req.url)

  if (r && r.up) {
    proxy(req, res, r)
    return
  }

  // 源站 H5 应用不加载，直接回 SPA
  if (r && r.yb) {
    const q = req.url.includes('yb_uid=') ? req.url.split('yb_uid=')[1].split(/[&#]/)[0] : ''
    if (q) {
      res.writeHead(302, { Location: `/?yb_uid=${q}#/home` })
      res.end()
    } else {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' })
      res.end(
        '<meta charset="utf-8"><p style="font-family:system-ui;padding:24px">请返回 <a href="/">首页</a> 使用。</p>'
      )
    }
    return
  }

  // 静态文件
  let pathname = req.url.split('?')[0]
  try {
    pathname = decodeURIComponent(pathname)
  } catch (e) {
    /* 用原值 */
  }

  let file = path.join(ROOT, pathname === '/' ? 'index.html' : pathname)
  if (!file.startsWith(ROOT)) {
    res.writeHead(403)
    res.end('Forbidden')
    return
  }
  if (!fs.existsSync(file) || (fs.existsSync(file) && fs.statSync(file).isDirectory())) {
    file = path.join(ROOT, 'index.html')
  }
  sendFile(res, file)
})

server.on('error', (e) => {
  if (e.code === 'EADDRINUSE') {
    console.error(`\n端口 ${PORT} 已被占用，请先关闭占用程序，或用 set PORT=8090 换个端口\n`)
  } else {
    console.error(e)
  }
  process.exit(1)
})

server.listen(PORT, () => {
  const url = `http://localhost:${PORT}`
  console.log('')
  console.log('  二课助手 · 网页版')
  console.log('  访问地址：' + url)
  console.log('  代理目标：' + SITE.host + ' / ' + CAS.host)
  console.log('  关闭此窗口即停止服务')
  console.log('')
  if (process.platform === 'win32' && !process.env.NO_OPEN) {
    exec(`start "" "${url}"`)
  }
})
