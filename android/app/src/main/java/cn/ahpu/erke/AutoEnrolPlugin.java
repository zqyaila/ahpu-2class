package cn.ahpu.erke;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONObject;

import java.util.Map;

/**
 * 开抢自动报名：把报名时刻排进系统精确闹钟。
 *
 * 为什么必须走原生：网页层的 setTimeout/setInterval 只在 App 活跃时有效，
 * 而用户往往在开抢那一刻根本没看手机。这里把时刻交给 AlarmManager，
 * 到点由 AutoEnrolReceiver 在后台直接发请求，不依赖 App 是否在前台。
 *
 * 存储用 SharedPreferences 而不是传 Intent extra：
 * 闹钟触发时进程可能是冷的，额外的序列化数据不如落地存储可靠。
 */
@CapacitorPlugin(name = "AutoEnrol")
public class AutoEnrolPlugin extends Plugin {

    static final String PREFS = "erke_auto_enrol";
    static final String ACTION_RUN = "cn.ahpu.erke.AUTO_ENROL";
    static final String JOB_PREFIX = "job_";
    static final String RESULT_PREFIX = "res_";

    @PluginMethod
    public void schedule(PluginCall call) {
        String acid = call.getString("acid");
        Double atD = call.getDouble("at");
        String uid = call.getString("uid");
        String cookie = call.getString("cookie");
        String name = call.getString("name", "");

        if (acid == null || acid.isEmpty() || atD == null || uid == null || cookie == null) {
            call.reject("缺少参数");
            return;
        }

        long at = atD.longValue();
        Context ctx = getContext();

        try {
            JSONObject job = new JSONObject();
            job.put("acid", acid);
            job.put("at", at);
            job.put("uid", uid);
            job.put("cookie", cookie);
            job.put("name", name == null ? "" : name);
            prefs(ctx).edit().putString(JOB_PREFIX + acid, job.toString()).apply();
        } catch (Exception e) {
            call.reject("保存失败: " + e.getMessage());
            return;
        }

        scheduleAlarm(ctx, acid, at);
        call.resolve();
    }

    @PluginMethod
    public void cancel(PluginCall call) {
        String acid = call.getString("acid");
        if (acid == null || acid.isEmpty()) {
            call.reject("缺少 acid");
            return;
        }
        Context ctx = getContext();
        prefs(ctx).edit().remove(JOB_PREFIX + acid).apply();
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pendingIntent(ctx, acid));
        call.resolve();
    }

    /** 取走后台执行结果并清空。前端启动/回前台时拉一次 */
    @PluginMethod
    public void results(PluginCall call) {
        SharedPreferences sp = prefs(getContext());
        JSArray arr = new JSArray();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (!e.getKey().startsWith(RESULT_PREFIX)) continue;
            try {
                arr.put(new JSONObject(String.valueOf(e.getValue())));
            } catch (Exception ignored) {
                // 脏数据直接丢弃
            }
        }
        // 结果是一次性的：读走就清，避免每次启动都重复弹"已报名"
        SharedPreferences.Editor ed = sp.edit();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (e.getKey().startsWith(RESULT_PREFIX)) ed.remove(e.getKey());
        }
        ed.apply();

        JSObject ret = new JSObject();
        ret.put("items", arr);
        call.resolve(ret);
    }

    @PluginMethod
    public void canExact(PluginCall call) {
        boolean ok = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AlarmManager am = (AlarmManager) getContext().getSystemService(Context.ALARM_SERVICE);
            ok = am != null && am.canScheduleExactAlarms();
        }
        JSObject ret = new JSObject();
        ret.put("exact", ok);
        call.resolve(ret);
    }

    /** 跳到系统的「闹钟和提醒」授权页。部分 ROM 没有这个页面，跳失败就让用户自己去设置里找 */
    @PluginMethod
    public void openExactSettings(PluginCall call) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                i.setData(Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {
                // 忽略：有些 ROM 把入口藏在应用详情里
            }
        }
        call.resolve();
    }

    /* ---------------- 内部 ---------------- */

    static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static PendingIntent pendingIntent(Context ctx, String acid) {
        Intent i = new Intent(ctx, AutoEnrolReceiver.class);
        i.setAction(ACTION_RUN);
        i.putExtra("acid", acid);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        // 每个活动独立的 requestCode，否则不同活动的闹钟会互相覆盖
        return PendingIntent.getBroadcast(ctx, acid.hashCode(), i, flags);
    }

    static void scheduleAlarm(Context ctx, String acid, long at) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = pendingIntent(ctx, acid);

        boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
        if (exact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } else {
            // 没授权精确闹钟就退化成容忍空闲的普通闹钟：可能延迟几分钟，但不会完全不响
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }
}
