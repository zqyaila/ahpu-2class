package cn.ahpu.erke;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * 扫码取景遮罩：半透明蒙层挖出方框 + 四角高亮 + 一条蓝色扫描线上下往复。
 * 全部自绘，避免依赖 zxing 自带的 ViewfinderView（样式不可控）。
 */
public class ScanOverlay extends View {

    private static final int BLUE = 0xFF2563EB;

    private final Paint maskPaint = new Paint();
    private final Paint clearPaint = new Paint();
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF frame = new RectF();
    private float progress = 0f;
    private ValueAnimator animator;

    public ScanOverlay(Context context, AttributeSet attrs) {
        super(context, attrs);

        // CLEAR 混合模式需要软件图层
        setLayerType(LAYER_TYPE_SOFTWARE, null);

        maskPaint.setColor(0xB3000000);

        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));

        cornerPaint.setColor(BLUE);
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(dp(3.5f));
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);

        linePaint.setColor(BLUE);
        linePaint.setStrokeWidth(dp(2.5f));
        linePaint.setShadowLayer(dp(9f), 0, 0, 0xAA2563EB);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(2000);
        animator.setRepeatMode(ValueAnimator.RESTART);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;

        float size = Math.min(w, h) * 0.68f;
        float left = (w - size) / 2f;
        float top = (h - size) / 2f;
        frame.set(left, top, left + size, top + size);

        // 蒙层 + 挖洞
        canvas.drawRect(0, 0, w, h, maskPaint);
        canvas.drawRoundRect(frame, dp(18), dp(18), clearPaint);

        drawCorners(canvas);
        drawScanLine(canvas);
    }

    private void drawCorners(Canvas c) {
        float len = dp(24);
        float l = frame.left;
        float t = frame.top;
        float r = frame.right;
        float b = frame.bottom;
        float inset = dp(1.5f);

        // 左上
        c.drawLine(l + inset, t, l + len, t, cornerPaint);
        c.drawLine(l, t + inset, l, t + len, cornerPaint);
        // 右上
        c.drawLine(r - len, t, r - inset, t, cornerPaint);
        c.drawLine(r, t + inset, r, t + len, cornerPaint);
        // 左下
        c.drawLine(l, b - len, l, b - inset, cornerPaint);
        c.drawLine(l + inset, b, l + len, b, cornerPaint);
        // 右下
        c.drawLine(r, b - len, r, b - inset, cornerPaint);
        c.drawLine(r - len, b, r - inset, b, cornerPaint);
    }

    private void drawScanLine(Canvas c) {
        float y = frame.top + frame.height() * progress;
        float pad = dp(8);
        float trailH = dp(56);

        // 扫描线上方拖一条渐隐光带
        trailPaint.setShader(
            new LinearGradient(0, y - trailH, 0, y, 0x002563EB, 0xFF2563EB, Shader.TileMode.CLAMP)
        );
        c.drawRect(frame.left + pad, y - trailH, frame.right - pad, y, trailPaint);

        // 主线
        c.drawLine(frame.left + pad, y, frame.right - pad, y, linePaint);
    }
}
