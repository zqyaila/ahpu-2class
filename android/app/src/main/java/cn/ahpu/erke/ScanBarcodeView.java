package cn.ahpu.erke;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;

import com.journeyapps.barcodescanner.BarcodeView;

/**
 * 只让解码器处理取景框中心区域，而不是整帧画面。
 *
 * 相机预览通常是 1920×1080（约 2MP），而用户真正对准的只有屏幕中间那个框。
 * zxing 会把 getPreviewFramingRect() 的结果作为裁剪区交给解码线程，
 * 默认这个矩形是整帧的 80%，几乎等于全解。这里再向内收一圈，
 * 每帧要处理的像素降到四成左右，帧率上去了，识别自然快。
 *
 * 为什么覆盖这个方法而不是调 setFramingRectSize()：
 * 后者只是存字段，必须等库内部 private 的 calculateFrames() 被调用才生效，
 * 而那时解码线程可能已经用旧的矩形启动了。覆盖 getter 则是每次取用时现算，不会错过时机。
 */
public class ScanBarcodeView extends BarcodeView {

    /** 相对库给出的取景框再向内收的比例，0.75 对应约 56% 面积 */
    private static final float INNER = 0.75f;

    public ScanBarcodeView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    public Rect getPreviewFramingRect() {
        Rect base = super.getPreviewFramingRect();
        if (base == null || base.width() <= 0 || base.height() <= 0) return base;

        int w = Math.round(base.width() * INNER);
        int h = Math.round(base.height() * INNER);
        int cx = base.centerX();
        int cy = base.centerY();
        return new Rect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2);
    }
}
