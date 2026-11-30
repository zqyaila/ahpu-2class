package cn.ahpu.erke;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ResultPoint;
import com.google.zxing.client.android.Intents;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;
import com.journeyapps.barcodescanner.camera.CameraSettings;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 自定义扫码界面：蓝色扫描线动画 + 相册入口都在这一个页面里。
 *
 * 没有用 zxing 的 CaptureActivity，因为它的取景框和按钮布局都写死在库资源里，
 * 无法改成"扫描线动效 + 内嵌相册按钮"。
 */
public class QrScanActivity extends Activity {

    private static final int REQ_PERM = 1001;
    private static final int REQ_ALBUM = 1002;

    private ScanBarcodeView barcodeView;
    private boolean handled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qr_scan);

        barcodeView = findViewById(R.id.barcode_view);

        // 只认二维码，并开 TRY_HARDER：倾斜、轻微模糊的码也能捞回来。
        // 解码区域已经被 ScanBarcodeView 收窄到取景框，单帧成本降下来了，这点额外尝试换得起。
        Map<DecodeHintType, Object> liveHints = new EnumMap<>(DecodeHintType.class);
        liveHints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        barcodeView.setDecoderFactory(new DefaultDecoderFactory(
            Collections.singletonList(BarcodeFormat.QR_CODE), liveHints, "UTF-8", 0
        ));

        // 连续对焦是近距离扫码的关键：默认的自动对焦在部分 ROM 上只在切后台后对一次，
        // 对着屏幕或纸面时一直停在远景，表现就是"怎么扫都扫不出"。
        CameraSettings cs = barcodeView.getCameraSettings();
        if (cs != null) {
            cs.setContinuousFocusEnabled(true);
            cs.setMeteringEnabled(true);
            // 部分机型开了这个会提升对比度，扫码更稳
            cs.setBarcodeSceneModeEnabled(true);
            barcodeView.setCameraSettings(cs);
        }

        // decodeSingle 只是登记回调并尝试启动解码线程，真正的启动发生在预览就绪的
        // previewStarted() 里。所以必须在这里无条件调用一次：若只在权限回调里调用，
        // 权限已授予时 decodeMode 会一直是 NONE，画面正常但永远不解码。
        startDecode();

        findViewById(R.id.btn_close).setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        findViewById(R.id.btn_album).setOnClickListener(v -> pickImage());

        if (!hasCameraPermission()) {
            ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.CAMERA }, REQ_PERM);
        }
    }

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED;
    }

    private void startDecode() {
        barcodeView.decodeSingle(
            new BarcodeCallback() {
                @Override
                public void barcodeResult(BarcodeResult result) {
                    if (result == null || result.getText() == null) return;
                    finishWith(result.getText());
                }

                @Override
                public void possibleResultPoints(List<ResultPoint> points) {}
            }
        );
    }

    private void finishWith(String text) {
        if (handled) return;
        handled = true;
        Intent data = new Intent();
        data.putExtra(Intents.Scan.RESULT, text);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] grant) {
        super.onRequestPermissionsResult(code, perms, grant);
        if (code != REQ_PERM) return;

        if (grant.length > 0 && grant[0] == PackageManager.PERMISSION_GRANTED) {
            // 相机就绪后 previewStarted() 会用 onCreate 里登记的 callback 拉起解码线程
            if (barcodeView != null) barcodeView.resume();
        } else {
            Toast.makeText(this, "需要相机权限才能扫码", Toast.LENGTH_SHORT).show();
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    /* ---------------- 相册 ---------------- */

    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(i, REQ_ALBUM);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_ALBUM) return;
        if (res != RESULT_OK || data == null || data.getData() == null) return;

        handlePickedImage(data.getData());
    }

    /**
     * 相册图解码放后台线程：2800 长边 + 多次尝试要一两秒，
     * 在主线程做会直接卡住界面，看起来像点不动。
     */
    private void handlePickedImage(final Uri uri) {
        Toast.makeText(this, "正在识别图片…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String text = decodeFromUri(uri);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (text == null || text.isEmpty()) {
                    Toast.makeText(this, "图片里没有识别到二维码，换个角度或裁掉多余背景再试", Toast.LENGTH_LONG).show();
                } else {
                    finishWith(text);
                }
            });
        }, "qr-image-decode").start();
    }

    /**
     * 一张图不一定一次就能解出来，按成本从低到高逐级尝试：
     *   1600 常规 → 1600 反色 → 1600 缩一半（抗摩尔纹/噪点）
     *   → 2800 常规 → 2800 反色（小码靠这一步捞回来）
     * 为什么需要多级：截屏里的码对浅色主题是白底黑码，深色主题就成了黑底白码；
     * 而整张照片里码只占一小块时，降采样到 1600 会让模块糊成一片。
     */
    private String decodeFromUri(Uri uri) {
        final int[] sides = { 1600, 2800 };
        for (int side : sides) {
            Bitmap bmp = null;
            try {
                bmp = loadScaledBitmap(uri, side);
            } catch (Exception | OutOfMemoryError e) {
                // 超大图降采样也可能 OOM，跳过这一级继续试
                continue;
            }
            if (bmp == null) continue;

            try {
                String t = decodeQr(bmp, false);
                if (t == null || t.isEmpty()) t = decodeQr(bmp, true);

                if (t == null || t.isEmpty()) {
                    int hw = Math.max(1, bmp.getWidth() / 2);
                    int hh = Math.max(1, bmp.getHeight() / 2);
                    Bitmap half = Bitmap.createScaledBitmap(bmp, hw, hh, true);
                    try {
                        t = decodeQr(half, false);
                    } finally {
                        if (half != bmp) half.recycle();
                    }
                }

                if (t != null && !t.isEmpty()) return t;
            } finally {
                bmp.recycle();
            }
        }
        return null;
    }

    /**
     * 相册里常是 12MP 起步的原图，整张解成 int[] 要 48MB，低端机直接 OOM。
     * 二维码识别不需要那么大，按需降采样到长边 1600 内即可。
     */
    private Bitmap loadScaledBitmap(Uri uri, int maxSide) throws IOException {
        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, probe);
        }
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;

        int sample = 1;
        int longest = Math.max(probe.outWidth, probe.outHeight);
        while (longest / (sample * 2) >= maxSide) sample *= 2;

        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        // 二维码是黑白的，565 足够，内存直接省一半——2800 长边用 ARGB_8888 要 23MB
        opt.inPreferredConfig = Bitmap.Config.RGB_565;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, opt);
        }
    }

    private String decodeQr(Bitmap bmp, boolean inverted) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return null;

        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        LuminanceSource source = new RGBLuminanceSource(w, h, pixels);
        // 深色主题截图、白码黑底的情况，反色后才认得出
        if (inverted) source = source.invert();

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");

        // 两种二值化各试一次：混合法（默认）擅长安不平的光照，
        // 全局直方图在整体偏暗或对比度低时反而更稳，截图类图片常见这种
        try {
            return new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(source)), hints).getText();
        } catch (Exception ignored) {
            // 换下一种
        }
        try {
            return new MultiFormatReader().decode(new BinaryBitmap(new GlobalHistogramBinarizer(source)), hints).getText();
        } catch (Exception ignored) {
            return null;
        }
    }

    /* ---------------- 生命周期 ---------------- */

    @Override
    protected void onResume() {
        super.onResume();
        // 权限没给时不要 resume，否则相机初始化失败会黑屏且没有任何提示
        if (barcodeView != null && hasCameraPermission()) {
            barcodeView.resume();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (barcodeView != null) {
            barcodeView.pause();
        }
    }
}
