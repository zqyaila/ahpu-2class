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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 新活动推送的执行者：拉一次「可报名」列表 → 按筛选条件过滤 → 和上次见过的比对 →
 * 有新增就发通知（名称 / 级别 / 时间 / 学时）。
 *
 * 判定逻辑必须和前端 `filterActivities()` 一致，否则会出现"列表里看不到的活动却推给我"
 * 或者"明明在筛选范围里却不推"。所以这里严格照抄：
 * 校区 → 面向对象 → 学院（主办方里出现的学院名 vs 我的学院）。
 *
 * 首次运行只建立基线、不推送：装好 App 第一次打开不该被几十条历史活动轰炸。
 * 筛选条件一改也重建基线，否则"放开条件"会瞬间冒出一堆"新"活动。
 */
public class NewActReceiver extends BroadcastReceiver {

    private static final String TAG = "NewAct";
    private static final String HOST = "http://2ndc.ahpu.edu.cn";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String CHANNEL = "new_activity";
    /** 一次最多发几条独立通知，剩下的合成一条提示，避免刷屏 */
    private static final int MAX_NOTICES = 3;
    /** 已见集合的上限：只留最近的这么多条，免得 SP 越长越大 */
    private static final int SEEN_LIMIT = 800;
    /** 第一页取多少条：新活动都在最新一页，20 条足够覆盖 */
    private static final int PAGE_SIZE = 20;

    private static final Pattern COLLEGE = Pattern.compile("[\u4e00-\u9fa5]{2,10}学院");

    public static final class Result {
        public int found;
        public String msg = "";
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        final Context app = context.getApplicationContext();

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            NewActPlugin.rescheduleIfOn(app);
            return;
        }
        if (!NewActPlugin.ACTION_CHECK.equals(action)) return;

        final PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                runCheck(app);
            } catch (Exception e) {
                Log.w(TAG, "check failed", e);
            } finally {
                // 无论成功失败都把下一次排上，否则一次网络抖动就永久停摆
                try {
                    JSONObject cfg = NewActPlugin.loadConfig(app);
                    if (cfg != null && cfg.optBoolean("on", false)) {
                        NewActPlugin.scheduleNext(app, cfg.optInt("minutes", 30));
                    }
                } catch (Exception ignored) {
                    // 排不上就等下次打开 App（前台会重新 configure）
                }
                pending.finish();
            }
        }).start();
    }

    /* ---------------- 主流程 ---------------- */

    /** 拉一次并比对；返回这次新发现的活动数 */
    static Result runCheck(Context ctx) {
        Result res = new Result();
        JSONObject cfg = NewActPlugin.loadConfig(ctx);
        if (cfg == null) {
            res.msg = "还没配置";
            return res;
        }
        String uid = cfg.optString("uid", "");
        String cookie = cfg.optString("cookie", "");
        if (!cfg.optBoolean("on", false) || uid.isEmpty() || cookie.isEmpty()) {
            res.msg = "推送未开启";
            return res;
        }

        String body = getList(uid, cookie);
        if (body == null) {
            res.msg = "网络不可用";
            return res;
        }
        String t = body.trim();
        if (t.startsWith("<")) {
            // 返回 HTML＝被重定向到登录页，会话没了。后台换不了会话，只能等用户下次打开 App
            res.msg = "登录已失效";
            saveState(ctx, cfg, 0, res.msg);
            return res;
        }

        List<JSONObject> all = parse(t);
        if (all.isEmpty()) {
            res.msg = "没有可报名活动";
            saveState(ctx, cfg, 0, res.msg);
            return res;
        }

        List<JSONObject> hits = new ArrayList<>();
        for (JSONObject a : all) {
            if (matched(a, cfg)) hits.add(a);
        }

        String uidKey = "seen_" + uid;
        String fkKey = "fk_" + uid;
        SharedPreferences sp = NewActPlugin.prefs(ctx);
        String fk = fingerprint(uid, cfg);

        Set<String> seen = readSeen(sp, uidKey);
        boolean firstTime = !sp.contains(uidKey) || !fk.equals(sp.getString(fkKey, ""));

        List<JSONObject> fresh = new ArrayList<>();
        for (JSONObject a : hits) {
            String acid = a.optString("acid", "");
            if (acid.isEmpty()) continue;
            if (firstTime || !seen.contains(acid)) fresh.add(a);
        }

        // 更新已见集合：用当前整页重建（比只追加更能清理掉已下架的活动）
        Set<String> next = new LinkedHashSet<>();
        for (JSONObject a : all) {
            String acid = a.optString("acid", "");
            if (!acid.isEmpty()) next.add(acid);
        }
        writeSeen(sp, uidKey, fkKey, fk, next);

        if (firstTime) {
            // 基线：不推送，只记下来"这些已经知道了"
            res.msg = "已记下当前 " + next.size() + " 个活动";
            saveState(ctx, cfg, 0, res.msg);
            return res;
        }

        if (fresh.isEmpty()) {
            res.msg = "没有新活动";
            saveState(ctx, cfg, 0, res.msg);
            return res;
        }

        notifyAll(ctx, fresh);
        res.found = fresh.size();
        res.msg = "发现 " + fresh.size() + " 个新活动";
        saveState(ctx, cfg, fresh.size(), res.msg);
        return res;
    }

    /* ---------------- 筛选（与前端 filterActivities 对齐） ---------------- */

    private static boolean matched(JSONObject a, JSONObject cfg) {
        if (!cfg.optBoolean("filterOn", true)) return true;

        // 校区
        List<String> xq = listOf(cfg, "xq");
        if (!xq.isEmpty()) {
            String v = a.optString("xq", "全部");
            if (!"全部".equals(v) && !xq.contains(v)) return false;
        }

        // 面向对象
        List<String> mxdx = listOf(cfg, "mxdx");
        String mx = a.optString("mxdx", "");
        if (!mxdx.isEmpty() && !mx.isEmpty() && !mxdx.contains(mx)) return false;

        // 学院：全体学生不限；其余按主办方里出现的学院名判定
        List<String> colleges = listOf(cfg, "colleges");
        if (colleges.isEmpty()) return true;
        if ("全体学生".equals(mx)) return true;

        String org = a.optString("zzmc", "");
        Matcher m = COLLEGE.matcher(org);
        if (m.find()) {
            String orgCollege = m.group();
            for (String c : colleges) {
                if (!c.isEmpty() && orgCollege.contains(c)) return true;
            }
            return false; // 别的学院办的，我报不了
        }
        // 主办方不是学院（班级 / 部门 / 社团）：内部成员与我无关，其余保留
        return !"内部成员".equals(mx);
    }

    /* ---------------- 通知 ---------------- */

    private static void notifyAll(Context ctx, List<JSONObject> fresh) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL, "新活动", NotificationManager.IMPORTANCE_HIGH
                );
                ch.setDescription("筛选范围内出现了新的可报名活动");
                nm.createNotificationChannel(ch);
            }

            int n = Math.min(fresh.size(), MAX_NOTICES);
            for (int i = 0; i < n; i++) {
                JSONObject a = fresh.get(i);
                String acid = a.optString("acid", "");
                String name = a.optString("name", "未命名活动");
                String level = a.optString("hdjbmc", "");
                String when = fmtTime(a.optString("startdatetime", ""));
                String xs = numText(a, "hdxs");

                StringBuilder sb = new StringBuilder(name);
                if (!when.isEmpty() || !xs.isEmpty()) {
                    sb.append('\n');
                    sb.append(when);
                    if (!when.isEmpty() && !xs.isEmpty()) sb.append(" · ");
                    if (!xs.isEmpty()) sb.append(xs).append(" 学时");
                }

                post(nm, ctx, acid, "新活动 · " + (level.isEmpty() ? "校级" : level), sb.toString());
            }

            if (fresh.size() > n) {
                // 多出来的不逐条推，但至少留个入口，别让人以为只有这几条。
                // id 用固定串，避免和上面某条活动的通知互相覆盖
                postRaw(nm, ctx, "more", "还有 " + (fresh.size() - n) + " 个新活动",
                    "打开 App 就能看到完整的可报名列表");
            }
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
    }

    private static void post(NotificationManager nm, Context ctx, String acid,
                             String title, String text) {
        postRaw(nm, ctx, acid, title, text);
    }

    private static void postRaw(NotificationManager nm, Context ctx, String tag,
                                String title, String text) {
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("acid", tag);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(ctx, tag.hashCode(), open, piFlags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_erke)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi);

        nm.notify(tag.hashCode(), b.build());
    }

    /* ---------------- 存储 ---------------- */

    private static String fingerprint(String uid, JSONObject cfg) {
        return uid + "|" + (cfg.optBoolean("filterOn", true) ? 1 : 0)
            + "|" + join(listOf(cfg, "xq"))
            + "|" + join(listOf(cfg, "mxdx"))
            + "|" + join(listOf(cfg, "colleges"));
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }

    private static Set<String> readSeen(SharedPreferences sp, String key) {
        Set<String> out = new LinkedHashSet<>();
        try {
            String raw = sp.getString(key, null);
            if (raw == null) return out;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {
            // 脏数据当作没见过，最多多推一次
        }
        return out;
    }

    private static void writeSeen(SharedPreferences sp, String seenKey, String fkKey,
                                  String fk, Set<String> seen) {
        try {
            JSONArray arr = new JSONArray();
            int i = 0;
            for (String s : seen) {
                if (i++ >= SEEN_LIMIT) break;
                arr.put(s);
            }
            sp.edit().putString(seenKey, arr.toString()).putString(fkKey, fk).apply();
        } catch (Exception ignored) {
            // 写不进去下次会重复推，不影响功能
        }
    }

    private static void saveState(Context ctx, JSONObject cfg, int found, String msg) {
        try {
            cfg.put("lastAt", System.currentTimeMillis());
            cfg.put("lastFound", found);
            cfg.put("lastMsg", msg == null ? "" : msg);
            NewActPlugin.prefs(ctx).edit().putString(NewActPlugin.CFG, cfg.toString()).apply();
        } catch (Exception ignored) {
            // 只是诊断信息
        }
    }

    /* ---------------- 拉列表 / 解析 ---------------- */

    private static String getList(String uid, String cookie) {
        try {
            String q = "/wxController/ActivityForStu?edt=&hdxs=" + PAGE_SIZE
                + "&type=3&pageIndex=0&userId=" + URLEncoder.encode(uid, "UTF-8");
            return get(HOST + q, cookie);
        } catch (Exception e) {
            return null;
        }
    }

    private static String get(String url, String cookie) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Referer", HOST + "/yb/");
            c.setRequestProperty("Origin", HOST);
            if (cookie != null && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);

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
            Log.w(TAG, "get failed", e);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static List<JSONObject> parse(String body) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONObject json = new JSONObject(body);
            if (json.optInt("code", -1) != 200) return out;
            JSONArray data = json.optJSONArray("data");
            if (data == null) return out;
            for (int i = 0; i < data.length(); i++) {
                JSONObject a = data.optJSONObject(i);
                if (a != null && !a.optString("acid", "").isEmpty()) out.add(a);
            }
        } catch (Exception e) {
            Log.w(TAG, "parse failed", e);
        }
        return out;
    }

    /** "2026-06-05 14:00:00" → "6月5日 14:00" */
    private static String fmtTime(String s) {
        if (s == null || s.length() < 16) return "";
        try {
            int mo = Integer.parseInt(s.substring(5, 7));
            int d = Integer.parseInt(s.substring(8, 10));
            String hm = s.substring(11, 16);
            return mo + "月" + d + "日 " + hm;
        } catch (Exception e) {
            return s;
        }
    }

    /** hdxs 可能是 2 / 2.0 / "2"，统一成 "2" */
    private static String numText(JSONObject a, String key) {
        double d = a.optDouble(key, -1);
        if (d < 0) return "";
        if (d == Math.floor(d)) return String.valueOf((long) d);
        return String.valueOf(d);
    }

    private static List<String> listOf(JSONObject cfg, String key) {
        List<String> out = new ArrayList<>();
        JSONArray arr = cfg.optJSONArray(key);
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "");
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
