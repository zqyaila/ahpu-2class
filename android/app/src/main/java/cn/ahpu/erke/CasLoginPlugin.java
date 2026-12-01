package cn.ahpu.erke;

import android.content.Intent;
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
        Intent i = new Intent(getContext(), CasLoginActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getContext().startActivity(i);
    }

    /**
     * 静默重新登录：地址栏都不出现，靠认证中心的 CASTGC 直接换一张新会话票。
     *
     * 只在业务会话失效（JSESSIONID 过期）时用。认证中心若也没了会话，
     * SilentLoginActivity 会 9 秒内自己退出并 reject，由 JS 决定要不要引导用户手动登录。
     */
    @PluginMethod
    public void silent(PluginCall call) {
        if (pending != null) {
            call.reject("已有登录窗口在进行中");
            return;
        }
        pending = call;
        Intent i = new Intent(getContext(), SilentLoginActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        getContext().startActivity(i);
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
