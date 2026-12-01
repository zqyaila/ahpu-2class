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
 * 不在这里直接打开可见登录页：静默失败往往发生在用户正在干别的事的时候，
 * 该不该弹登录由 JS 决定。
 */
public class SilentLoginActivity extends Activity {

    private static final String TAG = "SilentLogin";
    private static final String ENTRY = "http://2ndc.ahpu.edu.cn/login_ahpu.jsp";
    /** 超过这个时间还没拿到 yb_uid，就当认证中心也没有会话了 */
    private static final long TIMEOUT_MS = 9000;

    private WebView web;
    private boolean done;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finishWith(null, null, "登录已失效，需要手动登录");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 全透明、不抢焦点、不做转场动画，避免用户看到闪屏
        getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        getWindow().setDimAmount(0f);
        overridePendingTransition(0, 0);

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
        String cookie = collectCookie();
        if (uid == null || cookie == null) return false;
        finishWith(uid, cookie, null);
        return true;
    }

    private void finishWith(String uid, String cookie, String error) {
        if (done) return;
        done = true;
        handler.removeCallbacks(timeout);
        // 先把结果交回去再退出，避免 Activity 销毁时回调已被清空
        CasLoginPlugin.deliver(uid, cookie, error);
        finish();
        overridePendingTransition(0, 0);
    }

    /** 只回传 JSESSIONID，与 CasLoginActivity 保持一致 */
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
        finishWith(null, null, "登录已失效，需要手动登录");
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 静默窗口不需要一直活着，用户切走就当失败
        if (!done) finishWith(null, null, "登录已失效，需要手动登录");
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(timeout);
        if (web != null) {
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
