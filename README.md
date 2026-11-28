# 二课助手（cn.ahpu.erke）

安徽工程大学第二课堂（2ndc.ahpu.edu.cn）的非官方客户端。
Vue 3 + Vite 前端，Capacitor 6 打包 Android；同一份代码另带一个 Node 代理版本作网页版。

> 非官方项目，仅用于查询自己的第二课堂信息，不含抢课、批量报名等逻辑。

## 下载

最新 APK 见 **[Releases](https://github.com/zqyaila/ahpu-2class/releases/latest)**。

应用内「设置 → 检查更新」会自动比对版本（启动时静默检查，12 小时内不重复），
发现新版本会展示更新说明并跳转下载。

## 功能

| 模块 | 说明 |
|---|---|
| 登录 | 学校统一身份认证（CAS），含滑块验证；多账号切换，添加账号前会先清掉上一位的 SSO 会话 |
| 活动列表 | 可报名 / 全部活动，滚动加载（每页 50 条） |
| 筛选 | 学院（可多选）、校区、面向对象；「全体学生」不受学院限制，「内部成员 / 自定义」按主办方判定 |
| 扫码签到 | 相机扫码 + 相册识别，自绘蓝色扫描线动效；提交前本地校验二维码有效期 |
| 签到状态 | 活动详情显示已签到次数与本人签到时间 |
| 报名 / 取消 | 报名与取消参数名不同（`userno+relativeID` vs `openid+hdbh`） |
| 通知提醒 | 报名开始 / 活动开始两路提醒，另可写一份系统闹钟兜底 |
| 学时 | 按档位展示（梯度不累加），明细按 id 去重 |
| 活动日历 | 月视图 + 我的日历 |
| 自动更新 | 读取 GitHub Releases 比对版本 |

## 技术要点

- **接口层双模式**：原生走 `CapacitorHttp` + 手动 Cookie；网页走 `/api/*` 反代，绕开 CORS
- **CAS 登录**：原生用 WebView 完成认证并截取 `yb_uid` 与 `JSESSIONID`；
  网页版由 `server.js` 改写 302 跳转（不动 `service` 参数）把用户留在本域
- **扫码**：自绘取景框 `ScanOverlay` + ZXing 解码，不依赖 Google Play 服务
- **会话自愈**：识别服务端「操作受限」等文案，自动重登或引导登录
- **学时梯度**：详情 `credit[]` 是档位集合（取其一），明细 `getGrcjList` 才是实际值（可累加）

## 目录结构

```
src/
  api/          # client（双模式 HTTP）、types、业务封装、update
  store/        # account（多账号）、settings、reminder、myActivity
  views/        # Home / Detail / Search / Calendar / Mine / Settings / Accounts ...
  notify.ts     # 本地通知排期
  data/         # 学院名录与专业映射

android/        # Capacitor 壳
  app/src/main/java/cn/ahpu/erke/
    CasLoginActivity/Plugin      # CAS WebView 登录
    QrScanActivity/Plugin        # 扫码签到
    ScanOverlay                  # 扫描线动画
    SystemAlarmPlugin            # 系统闹钟兜底
    AppUpdatePlugin              # 打开下载链接

deploy/         # 网页版部署素材
release/        # 打包产物
```

## 构建

```bash
npm install
npm run build
npx cap sync android
cd android && ./gradlew assembleDebug
```

网页版：

```bash
cd release/erke-web && node server.js   # 默认 8080
```

> 网页版必须由 Node 提供反代与 CAS 跳转改写，纯静态托管无法登录。
