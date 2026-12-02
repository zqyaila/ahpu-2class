package cn.ahpu.erke;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * 原生登录桥：打开 CasLoginActivity，等待其回传 yb_uid 与 JSESSIONID。
 * JS 侧：registerPlugin('CasLogin').login()
 */
@CapacitorPlugin(name = "CasLogin")
public class CasLoginPlugin extends Plugin {

    /** 静默登录最多等这么久；Activity 的自身超时是 12 秒，这里留出余量 */
    private static final long SILENT_TIMEOUT_MS = 15000;

    private static volatile PluginCall pending;

    @PluginMethod
    public void login(PluginCall call) {
        if (pending != null) {
            // 已有窗口在进行中：只拒绝这一次，不能把 pending 覆盖掉，
            // 否则原来那个 Promise 永远等不到结果
            call.reject("已有登录窗口在进行中");
            return;
        }
        pending = call;
        try {
            Intent i = new Intent(getContext(), CasLoginActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
        } catch (Exception e) {
            pending = null;
            call.reject("无法打开登录窗口：" + (e.getMessage() == null ? "未知原因" : e.getMessage()));
        }
    }

    /**
     * 静默重新登录：地址栏都不出现，靠认证中心的 CASTGC 直接换一张新会话票。
     *
     * 只在业务会话失效（JSESSIONID 过期）时用。认证中心若也没了会话，
     * SilentLoginActivity 会自己退出并 reject，由 JS 决定要不要引导用户手动登录。
     */
    @PluginMethod
    public void silent(PluginCall call) {
        if (pending != null) {
            call.reject("已有登录窗口在进行中");
            return;
        }
        pending = call;
        try {
            Intent i = new Intent(getContext(), SilentLoginActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            getContext().startActivity(i);
        } catch (Exception e) {
            pending = null;
            call.reject("无法启动静默登录：" + (e.getMessage() == null ? "未知原因" : e.getMessage()));
            return;
        }
        // 系统可能静默拦掉后台启动 Activity——不抛异常，但窗口根本没创建，
        // 那样 deliver 永远等不到，JS 侧 await 会一直挂着（界面就卡在加载中）。
        // 兜一层超时，比让调用方无限等待好。
        final PluginCall once = call;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (pending == once) {
                pending = null;
                once.reject("静默登录没有响应");
            }
        }, SILENT_TIMEOUT_MS);
    }

    /**
     * 清掉 WebView 里的登录会话。
     *
     * CAS 是单点登录：只要认证中心（ids.ahpu.edu.cn）的 CASTGC 还在，
     * 再打开登录页会被直接放行成上一个人，用户没有机会换账号。
     * 添加账号前必须先抹掉这份会话。
     */
    @PluginMethod
    public void clearSession(PluginCall call) {
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
            // 认证中心可能把状态存在 WebStorage / localStorage
            WebStorage.getInstance().deleteAllData();
            call.resolve();
        } catch (Exception e) {
            call.reject("清理登录状态失败：" + e.getMessage());
        }
    }

    /** 由 CasLoginActivity 调用，把结果交回 JS Promise */
    public static void deliver(String uid, String cookie, String error) {
        PluginCall call = pending;
        pending = null;
        if (call == null) return;
        if (error != null || uid == null || cookie == null) {
            call.reject(error == null ? "登录未完成" : error);
            return;
        }
        JSObject ret = new JSObject();
        ret.put("uid", uid);
        ret.put("cookie", cookie);
        call.resolve(ret);
    }

    @Override
    protected void handleOnDestroy() {
        // Activity 销毁时若仍有未完成的调用，避免 Promise 永久挂起
        if (pending != null) {
            PluginCall call = pending;
            pending = null;
            call.reject("登录窗口已关闭");
        }
        super.handleOnDestroy();
    }
}
