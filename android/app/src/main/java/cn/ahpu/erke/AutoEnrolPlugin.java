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
 * 每个活动排三个闹钟：
 *   slot 0  开抢 +0.8s  首次提交
 *   slot 1  开抢 +21s   首次失败时补一次（ROM 延迟、瞬时网络抖动都能兜住）
 *   slot 2  开抢 -3min  会话续期探测，过期就提前通知用户
 *
 * 存储用 SharedPreferences 而不是传 Intent extra：
 * 闹钟触发时进程可能是冷的，额外的序列化数据不如落地存储可靠。
 */
@CapacitorPlugin(name = "AutoEnrol")
public class AutoEnrolPlugin extends Plugin {

    static final String PREFS = "erke_auto_enrol";
    static final String ACTION_RUN = "cn.ahpu.erke.AUTO_ENROL";
    static final String ACTION_WARM = "cn.ahpu.erke.AUTO_ENROL_WARM";
    static final String JOB_PREFIX = "job_";
    static final String RESULT_PREFIX = "res_";

    static final int SLOT_FIRST = 0;
    static final int SLOT_RETRY = 1;
    static final int SLOT_WARM = 2;
    /** 首次提交的偏移：给服务器一点容差 */
    static final long OFFSET_FIRST = 800;
    /** 补发偏移：够用户还没来得及手动操作，也够一次网络重试 */
    static final long OFFSET_RETRY = 21_000;

    @PluginMethod
    public void schedule(PluginCall call) {
        String acid = call.getString("acid");
        Double atD = call.getDouble("at");
        Double warmD = call.getDouble("warmAt");
        String uid = call.getString("uid");
        String cookie = call.getString("cookie");
        String name = call.getString("name", "");

        if (acid == null || acid.isEmpty() || atD == null || uid == null || cookie == null) {
            call.reject("缺少参数");
            return;
        }

        long at = atD.longValue();
        long warmAt = warmD == null ? 0 : warmD.longValue();
        Context ctx = getContext();

        try {
            JSONObject job = new JSONObject();
            job.put("acid", acid);
            job.put("at", at);
            job.put("warmAt", warmAt);
            job.put("uid", uid);
            job.put("cookie", cookie);
            job.put("name", name == null ? "" : name);
            job.put("attempts", 0);
            prefs(ctx).edit().putString(JOB_PREFIX + acid, job.toString()).apply();
        } catch (Exception e) {
            call.reject("保存失败: " + e.getMessage());
            return;
        }

        scheduleAll(ctx, acid, at, warmAt);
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
        if (am != null) {
            for (int slot = 0; slot <= SLOT_WARM; slot++) {
                am.cancel(pendingIntent(ctx, acid, slot));
            }
        }
        call.resolve();
    }

    /**
     * 静默重登之后换掉所有待办任务里的凭据。
     *
     * 排闹钟时把 cookie 一起存进了 prefs，服务端会话换了之后旧凭据就废了。
     * 不同步的话会出现「前台刚自动续上登录、到点后台报名却用旧会话失败」。
     */
    @PluginMethod
    public void updateCookie(PluginCall call) {
        String uid = call.getString("uid");
        String cookie = call.getString("cookie");
        if (uid == null || uid.isEmpty() || cookie == null || cookie.isEmpty()) {
            call.reject("缺少参数");
            return;
        }
        SharedPreferences sp = prefs(getContext());
        SharedPreferences.Editor ed = sp.edit();
        int n = 0;
        // getAll 返回的是快照，边遍历边写不会并发修改
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (!e.getKey().startsWith(JOB_PREFIX)) continue;
            try {
                JSONObject job = new JSONObject(String.valueOf(e.getValue()));
                job.put("cookie", cookie);
                job.put("uid", uid);
                ed.putString(e.getKey(), job.toString());
                n++;
            } catch (Exception ignored) {
                // 单条坏了跳过
            }
        }
        ed.apply();
        JSObject ret = new JSObject();
        ret.put("updated", n);
        call.resolve(ret);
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

    static PendingIntent pendingIntent(Context ctx, String acid, int slot) {
        Intent i = new Intent(ctx, AutoEnrolReceiver.class);
        i.setAction(slot == SLOT_WARM ? ACTION_WARM : ACTION_RUN);
        i.putExtra("acid", acid);
        i.putExtra("slot", slot);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags |= PendingIntent.FLAG_IMMUTABLE;
        // 每个活动、每个时刻独立的 requestCode，否则不同闹钟会互相覆盖
        return PendingIntent.getBroadcast(ctx, acid.hashCode() * 10 + slot, i, flags);
    }

    /** 三个闹钟一起排：首次、补发、会话续期 */
    static void scheduleAll(Context ctx, String acid, long start, long warmAt) {
        long now = System.currentTimeMillis();
        alarmAt(ctx, acid, SLOT_FIRST, start + OFFSET_FIRST);
        alarmAt(ctx, acid, SLOT_RETRY, start + OFFSET_RETRY);
        if (warmAt > now + 3000) {
            alarmAt(ctx, acid, SLOT_WARM, warmAt);
        }
    }

    static void alarmAt(Context ctx, String acid, int slot, long at) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        if (at <= System.currentTimeMillis() - 60_000) return; // 太旧的时刻不必再排
        PendingIntent pi = pendingIntent(ctx, acid, slot);

        boolean exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
        if (exact) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } else {
            // 没授权精确闹钟就退化成容忍空闲的普通闹钟：可能延迟几分钟，但不会完全不响
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    /** 开机后按存储里的任务重新排一遍（三个 slot 一起） */
    static void reschedule(Context ctx, String acid, long start, long warmAt) {
        scheduleAll(ctx, acid, start, warmAt);
    }
}
