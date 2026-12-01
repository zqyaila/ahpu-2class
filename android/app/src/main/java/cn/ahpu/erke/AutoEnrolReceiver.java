package cn.ahpu.erke;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 闹钟到点后在这里真正提交报名。
 *
 * 请求头与网页层 client.ts 保持一致（UA / Referer / Origin / Cookie）：
 * 学校接口会看 Referer，缺了会被当成非法来源。
 */
public class AutoEnrolReceiver extends BroadcastReceiver {

    private static final String TAG = "AutoEnrol";
    private static final String HOST = "http://2ndc.ahpu.edu.cn";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String CHANNEL = "auto_enrol";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();

        // 重启后闹钟全丢，需要按存储里的任务重新排一遍
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            rescheduleAll(context);
            return;
        }
        if (action == null) return;

        final String acid = intent.getStringExtra("acid");
        if (acid == null || acid.isEmpty()) return;
        final int slot = intent.getIntExtra("slot", AutoEnrolPlugin.SLOT_FIRST);
        final boolean warm = AutoEnrolPlugin.ACTION_WARM.equals(action);
        if (!warm && !AutoEnrolPlugin.ACTION_RUN.equals(action)) return;

        // 网络请求不能在 onReceive 里同步做，否则超过 10 秒会被系统判超时
        final PendingResult pending = goAsync();
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                if (warm) {
                    runWarm(app, acid);
                } else {
                    run(app, acid, slot);
                }
            } catch (Throwable t) {
                Log.w(TAG, "auto enrol crashed", t);
            } finally {
                pending.finish();
            }
        }, warm ? "auto-enrol-warm" : "auto-enrol").start();
    }

    /* ---------------- 开抢前：会话续期探测 ---------------- */

    /**
     * 开抢前 3 分钟摸一次接口。
     * 一是把服务端会话续上（学校 session 空闲超时会作废，这是后台自动报名最常见的失败原因）；
     * 二是提前探明 cookie 是否已经失效——失效就立刻通知，用户还有时间手动救场。
     */
    private void runWarm(Context ctx, String acid) {
        SharedPreferences sp = AutoEnrolPlugin.prefs(ctx);
        String raw = sp.getString(AutoEnrolPlugin.JOB_PREFIX + acid, null);
        if (raw == null) return; // 已被取消

        String uid;
        String cookie;
        String name;
        try {
            JSONObject job = new JSONObject(raw);
            uid = job.optString("uid");
            cookie = job.optString("cookie");
            name = job.optString("name");
        } catch (Exception e) {
            return;
        }
        if (uid.isEmpty() || cookie.isEmpty()) return;

        String body;
        try {
            body = post(HOST + "/userService/getMem", "userId=" + enc(uid), cookie);
        } catch (Exception e) {
            return; // 网络问题不打扰用户，真正的考验在开抢那一刻
        }
        if (body == null) return;

        String t = body.trim();
        boolean expired = t.startsWith("<");
        if (!expired) {
            try {
                JSONObject o = new JSONObject(t);
                // code 非 200 多半也是会话问题；但接口改版也会走到这里，只提示不吓人
                expired = o.optInt("code", 200) == 401;
            } catch (Exception ignored) {
                // 解析不了就当作正常，别误报
            }
        }
        if (!expired) return;

        notifyRaw(
            ctx,
            acid,
            "登录已过期，自动报名将失败",
            (name == null || name.isEmpty() ? acid : name) + "：请打开 App 重新登录一次，还来得及手动报名"
        );
    }

    /* ---------------- 开抢那一刻：提交报名 ---------------- */

    private void run(Context ctx, String acid, int slot) {
        SharedPreferences sp = AutoEnrolPlugin.prefs(ctx);
        String raw = sp.getString(AutoEnrolPlugin.JOB_PREFIX + acid, null);
        if (raw == null) return; // 已被取消

        String uid;
        String cookie;
        String name;
        int attempts;
        try {
            JSONObject job = new JSONObject(raw);
            uid = job.optString("uid");
            cookie = job.optString("cookie");
            name = job.optString("name");
            attempts = job.optInt("attempts", 0);
        } catch (Exception e) {
            sp.edit().remove(AutoEnrolPlugin.JOB_PREFIX + acid).apply();
            return;
        }

        // 前一个闹钟已经报成功（或前台轮询已经报上），后续补发点直接收工
        String prev = sp.getString(AutoEnrolPlugin.RESULT_PREFIX + acid, null);
        if (prev != null) {
            try {
                JSONObject p = new JSONObject(prev);
                boolean recent = p.optLong("at", 0) > System.currentTimeMillis() - 30 * 60 * 1000L;
                if (p.optBoolean("ok", false) && recent) {
                    sp.edit().remove(AutoEnrolPlugin.JOB_PREFIX + acid).apply();
                    return;
                }
            } catch (Exception ignored) {
                // 脏数据当作没结果
            }
        }

        attempts += 1;
        boolean ok = false;
        String msg;

        try {
            String form = "userno=" + enc(uid) + "&relativeID=" + enc(acid);
            String body = post(HOST + "/wxController/forEnrolAc", form, cookie);

            if (body == null) {
                msg = "网络不可用，自动报名未完成";
            } else {
                String t = body.trim();
                if (t.startsWith("<")) {
                    // 返回 HTML 基本就是登录页：会话已失效
                    msg = "登录已过期，需手动报名";
                } else {
                    JSONObject o = new JSONObject(t);
                    int code = o.optInt("code", -1);
                    String m = o.optString("msg", "");
                    if (code == 200) {
                        ok = true;
                        msg = o.optString("data", "报名成功");
                    } else {
                        msg = m.isEmpty() ? ("报名失败 (" + code + ")") : m;
                    }
                }
            }
        } catch (Exception e) {
            msg = "自动报名失败：" + (e.getMessage() == null ? "未知错误" : e.getMessage());
        }

        // 还有补发点就只记次数、不写结果——避免用户先看到一次"失败"又被成功覆盖
        boolean finalSlot = slot >= AutoEnrolPlugin.SLOT_RETRY;
        boolean publish = ok || finalSlot || "登录已过期，需手动报名".equals(msg);

        try {
            SharedPreferences.Editor ed = sp.edit();
            JSONObject job = new JSONObject(raw);
            job.put("attempts", attempts);
            if (publish) {
                JSONObject res = new JSONObject();
                res.put("acid", acid);
                res.put("at", System.currentTimeMillis());
                res.put("ok", ok);
                res.put("msg", msg);
                res.put("attempts", attempts);
                res.put("kind", "enrol");
                ed.putString(AutoEnrolPlugin.RESULT_PREFIX + acid, res.toString());
            }
            if (ok || finalSlot) {
                // 任务结束：成功的没必要再补发，最后一个点也打完了
                ed.remove(AutoEnrolPlugin.JOB_PREFIX + acid);
            } else {
                ed.putString(AutoEnrolPlugin.JOB_PREFIX + acid, job.toString());
            }
            ed.apply();
        } catch (Exception ignored) {
            // 写不进去也不影响通知
        }

        // 成功一定通知；失败只在最后一个补发点通知，中间那次安静重试
        if (ok || finalSlot) {
            notifyRaw(ctx, acid, ok ? "自动报名成功" : "自动报名未完成",
                (name == null || name.isEmpty() ? acid : name) + "：" + msg);
        }
    }

    private void notifyRaw(Context ctx, String acid, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "自动报名", NotificationManager.IMPORTANCE_HIGH
                );
                ch.setDescription("开抢自动报名的结果通知");
                nm.createNotificationChannel(ch);
            }

            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            open.putExtra("acid", acid);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, acid.hashCode(), open, piFlags);

            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi);

            nm.notify(acid.hashCode(), b.build());
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
    }

    /** 开机后把所有还没到点的任务重新排上 */
    private void rescheduleAll(Context ctx) {
        // 开机后前台服务也没了，用户开过守护就顺手拉起来
        try {
            if (KeepAliveService.prefs(ctx).getBoolean(KeepAliveService.KEY_ON, false)) {
                Intent svc = new Intent(ctx, KeepAliveService.class);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(svc);
                } else {
                    ctx.startService(svc);
                }
            }
        } catch (Exception ignored) {
            // 部分 ROM 不允许开机自启前台服务，闹钟那条路仍然有效
        }

        SharedPreferences sp = AutoEnrolPlugin.prefs(ctx);
        long now = System.currentTimeMillis();
        for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
            if (!e.getKey().startsWith(AutoEnrolPlugin.JOB_PREFIX)) continue;
            try {
                JSONObject job = new JSONObject(String.valueOf(e.getValue()));
                String acid = job.optString("acid");
                long at = job.optLong("at", 0);
                long warmAt = job.optLong("warmAt", 0);
                if (acid.isEmpty()) continue;
                if (at + 60_000 < now) continue; // 已经彻底错过，不再重排
                AutoEnrolPlugin.reschedule(ctx, acid, at, warmAt);
            } catch (Exception ignored) {
                // 单条坏了不影响其它任务
            }
        }
    }

    /* ---------------- HTTP ---------------- */

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String post(String url, String form, String cookie) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Referer", HOST + "/yb/");
            c.setRequestProperty("Origin", HOST);
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);

            try (OutputStream os = c.getOutputStream()) {
                os.write(form.getBytes(StandardCharsets.UTF_8));
            }

            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;

            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            Log.w(TAG, "post failed", e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
