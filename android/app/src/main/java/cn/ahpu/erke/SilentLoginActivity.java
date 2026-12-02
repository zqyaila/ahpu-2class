package cn.ahpu.erke;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 静默重新登录。
 *
 * 业务会话（JSESSIONID）空闲超时会失效，但认证中心的 CASTGC 通常还在——
 * 只要把登录入口重新走一遍，CAS 会 302 直接放行，用户不用输密码。
 *
 * 这个 Activity 做成全透明、WebView alpha=0、无动画：成功时用户完全无感，
 * 失败（CASTGC 也没了）时几秒内自己退出，再由 JS 侧把用户引到正常的登录页。
 *
 * 判定点只有一个：URL 里出现 yb_uid。跳转链是
 * /login_ahpu.jsp → /loginService/casLogin → 302 http://2ndc.ahpu.edu.cn/yb/#/?yb_uid=xxx
 * 最后那一步是 hash 路由，可能只触发 doUpdateVisitedHistory 而不触发 onPageFinished，
 * 所以三种回调都要接，onPageFinished 里还要问一次 location.href。
 */
public class SilentLoginActivity extends Activity {

    private static final String TAG = "SilentLogin";
    private static final String ENTRY = "http://2ndc.ahpu.edu.cn/login_ahpu.jsp";
    /** 超过这个时间还没拿到 yb_uid，就当认证中心也没有会话了 */
    private static final long TIMEOUT_MS = 12000;
    /** 诊断信息：失败时能看到最后停在哪一步 */
    private static final String DIAG = "erke_silent";

    private WebView web;
    private boolean done;
    private String lastUrl = "";
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Runnable timeout = () -> failWith("静默登录超时（最后停在 " + shortUrl(lastUrl) + "）");
    private final Runnable pauseFail = () -> {
        if (!done) failWith("静默登录被打断");
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 全透明、不抢焦点、不做转场动画，避免用户看到闪屏
        getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        getWindow().setDimAmount(0f);

        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setAlpha(0f);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(
                "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                note(url);
                checkUrl(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                note(url);
                if (checkUrl(url)) return;
                // SPA 是 hash 路由，onPageFinished 拿到的 URL 可能还没带上 yb_uid，
                // 直接从页面里问一次当前地址（这是最后那道网）
                try {
                    view.evaluateJavascript(
                        "(function(){try{return location.href}catch(e){return ''}})()",
                        value -> {
                            String href = unquote(value);
                            if (!href.isEmpty()) checkUrl(href);
                        });
                } catch (Throwable ignored) {
                    // JS 被禁用等极端情况，靠超时收尾
                }
            }

            /** hash 变化只走这里，不接就等于漏掉最常见的成功信号 */
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                note(url);
                checkUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (checkUrl(request.getUrl().toString())) return true;
                return false;
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (checkUrl(url)) return true;
                return false;
            }
        });

        handler.postDelayed(timeout, TIMEOUT_MS);
        web.loadUrl(ENTRY);
    }

    private boolean checkUrl(String url) {
        if (done || url == null) return false;
        if (!url.contains("yb_uid=")) return false;
        String uid = query(url, "yb_uid");
        if (uid == null) return false;
        String cookie = collectCookie();
        if (cookie == null) {
            // 已经进到业务页但还没摸到会话票，稍后重试（Cookie 是异步落盘的）
            handler.postDelayed(() -> {
                if (done) return;
                String again = collectCookie();
                if (again != null) finishWith(uid, again, null);
            }, 250);
            return false;
        }
        finishWith(uid, cookie, null);
        return true;
    }

    private void finishWith(String uid, String cookie, String error) {
        if (done) return;
        done = true;
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(pauseFail);
        if (error != null) recordFail(error);
        // 先把结果交回去再退出，避免 Activity 销毁时回调已被清空
        CasLoginPlugin.deliver(uid, cookie, error);
        finish();
        overridePendingTransition(0, 0);
    }

    private void failWith(String reason) {
        finishWith(null, null, reason);
    }

    /**
     * 只回传 JSESSIONID，与 CasLoginActivity 保持一致。
     *
     * 取**最后一个**：Cookie 里可能同时存在多个同名 Cookie（不同 path 的历史遗留），
     * 新登录写进去的那个通常排在后面，取第一个很可能拿到已经作废的旧票。
     */
    private String collectCookie() {
        String raw = CookieManager.getInstance().getCookie("http://2ndc.ahpu.edu.cn");
        if (raw == null) return null;
        String hit = null;
        for (String part : raw.split(";")) {
            String kv = part.trim();
            if (kv.startsWith("JSESSIONID=") && kv.length() > "JSESSIONID=".length()) hit = kv;
        }
        return hit;
    }

    private String query(String url, String key) {
        int i = url.indexOf(key + "=");
        if (i < 0) return null;
        int start = i + key.length() + 1;
        int end = url.length();
        for (int k = start; k < url.length(); k++) {
            char c = url.charAt(k);
            if (c == '&' || c == '#' || c == '?' || c == '/') {
                end = k;
                break;
            }
        }
        String v = url.substring(start, end);
        return v.isEmpty() ? null : v;
    }

    private static String unquote(String jsValue) {
        if (jsValue == null) return "";
        String v = jsValue.trim();
        if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
            v = v.substring(1, v.length() - 1);
        }
        if ("null".equals(v)) return "";
        return v.replace("\\/", "/");
    }

    /* ---------------- 诊断：失败时能说清卡在哪 ---------------- */

    private void note(String url) {
        if (url == null) return;
        lastUrl = url;
        try {
            getSharedPreferences(DIAG, MODE_PRIVATE).edit()
                .putString("lastUrl", shortUrl(url))
                .putLong("at", System.currentTimeMillis())
                .apply();
        } catch (Throwable ignored) {
            // 记不上不影响功能
        }
    }

    private void recordFail(String reason) {
        try {
            getSharedPreferences(DIAG, MODE_PRIVATE).edit()
                .putString("reason", reason)
                .putString("lastUrl", shortUrl(lastUrl))
                .putLong("at", System.currentTimeMillis())
                .apply();
        } catch (Throwable t) {
            Log.w(TAG, "record fail", t);
        }
    }

    private static String shortUrl(String url) {
        if (url == null || url.isEmpty()) return "（空）";
        String u = url;
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h > 0) u = u.substring(0, h);
        return u.length() > 90 ? u.substring(0, 90) + "…" : u;
    }

    @Override
    public void onBackPressed() {
        failWith("静默登录被取消");
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 透明窗口被短暂压到后台是正常的（转场动画、系统弹窗），给一点宽限再判失败
        if (!done) handler.postDelayed(pauseFail, 1500);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(pauseFail);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timeout);
        handler.removeCallbacks(pauseFail);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
