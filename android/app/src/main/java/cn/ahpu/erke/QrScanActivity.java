package cn.ahpu.erke;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.ResultPoint;
import com.google.zxing.client.android.Intents;
import com.google.zxing.common.HybridBinarizer;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.BarcodeView;
import com.journeyapps.barcodescanner.DefaultDecoderFactory;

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

    private BarcodeView barcodeView;
    private boolean handled = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_qr_scan);

        barcodeView = findViewById(R.id.barcode_view);
        barcodeView.setDecoderFactory(
            new DefaultDecoderFactory(Collections.singletonList(BarcodeFormat.QR_CODE))
        );

        findViewById(R.id.btn_close).setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        findViewById(R.id.btn_album).setOnClickListener(v -> pickImage());

        if (!hasCamera()) {
            ActivityCompat.requestPermissions(this, new String[] { Manifest.permission.CAMERA }, REQ_PERM);
        }
    }

    private boolean hasCamera() {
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
            if (barcodeView != null) barcodeView.resume();
            startDecode();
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

        Uri uri = data.getData();
        try {
            Bitmap bmp = MediaStore.Images.Media.getBitmap(getContentResolver(), uri);
            String text = decodeQr(bmp);
            if (text == null || text.isEmpty()) {
                Toast.makeText(this, "图片里没有识别到二维码", Toast.LENGTH_SHORT).show();
                return;
            }
            finishWith(text);
        } catch (Exception e) {
            Toast.makeText(this, "读取图片失败", Toast.LENGTH_SHORT).show();
        }
    }

    private String decodeQr(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] pixels = new int[w * h];
        bmp.getPixels(pixels, 0, w, 0, 0, w, h);

        RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);

        try {
            return new MultiFormatReader().decode(bitmap, hints).getText();
        } catch (Exception e) {
            return null;
        }
    }

    /* ---------------- 生命周期 ---------------- */

    @Override
    protected void onResume() {
        super.onResume();
        if (barcodeView != null && hasCamera()) {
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
