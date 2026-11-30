package cn.ahpu.erke;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

/**
 * 开抢守护：一个常驻通知，把进程保持在"前台服务"优先级。
 *
 * 需要说清楚它治什么：国产 ROM 的省电策略会在 App 切后台一段时间后冻结进程，
 * 冻结之后网页层那个 10 秒轮询就停了。挂上前台服务能明显降低被冻结、被清理的概率，
 * 但**不保证 CPU 不休眠**——真正准点触发的还是 AlarmManager，两者互补，缺一不可。
 */
public class KeepAliveService extends Service {

    private static final String CHANNEL = "keep_alive";
    private static final int NID = 0x2C01;

    /** 与插件共用同一份偏好文件，避免"开关状态"两处各存一份 */
    public static final String PREFS = "erke_keep_alive";
    public static final String KEY_ON = "guard_on";

    private static volatile boolean running = false;

    public static boolean isRunning() {
        return running;
    }

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForeground(NID, build(this));
            running = true;
            prefs(this).edit().putBoolean(KEY_ON, true).apply();
        } catch (Exception e) {
            // 系统限制后台启动前台服务时可能抛异常，别让它把进程带崩
            running = false;
        }
        // 被清理后尽量自己回来
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    static void createChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(
            CHANNEL, "开抢守护", NotificationManager.IMPORTANCE_MIN);
        ch.setDescription("保持后台运行，收藏的活动到点自动报名");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    static Notification build(Context ctx) {
        createChannel(ctx);
        Intent open = new Intent(ctx, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(
            ctx, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        return new NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("开抢守护中")
            .setContentText("收藏的活动到点会自动报名")
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build();
    }
}
