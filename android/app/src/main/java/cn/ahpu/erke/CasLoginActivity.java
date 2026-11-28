package cn.ahpu.erke;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 承载学校统一身份认证（CAS）登录的 WebView 容器。
 *
 * 为什么必须用原生 WebView：
 * CAS 登录（含滑块验证码）依赖完整的浏览器环境与第三方 Cookie，
 * Capacitor 的 WebView 无法在跨域导航后回传结果，所以单独开一个 Activity，
 * 监听跳转到 /yb/ 且带 yb_uid 的那一刻，把 uid 与 JSESSIONID 交回插件。
 */
public class CasLoginActivity extends Activity {

    private static final String ENTRY = "http://2ndc.ahpu.edu.cn/login_ahpu.jsp";
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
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
                checkUrl(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                checkUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (checkUrl(url)) return true;
                return false;
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (checkUrl(url)) return true;
                return false;
            }
        });

        web.loadUrl(ENTRY);
    }

    /** 命中登录成功回调则回传结果并结束；返回 true 表示已拦截 */
    private boolean checkUrl(String url) {
        if (url == null) return false;
        if (url.contains("yb_uid=")) {
            String uid = query(url, "yb_uid");
            String cookie = collectCookie();
            if (uid != null && cookie != null) {
                CasLoginPlugin.deliver(uid, cookie, null);
                finish();
                return true;
            }
        }
        return false;
    }

    /** 只回传 JSESSIONID，避免把无关 Cookie 带到业务请求里 */
    private String collectCookie() {
        String raw = CookieManager.getInstance().getCookie("http://2ndc.ahpu.edu.cn");
        if (raw == null) return null;
        for (String part : raw.split(";")) {
            String kv = part.trim();
            if (kv.startsWith("JSESSIONID=")) return kv;
        }
        return null;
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

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        CasLoginPlugin.deliver(null, null, "已取消登录");
        finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
