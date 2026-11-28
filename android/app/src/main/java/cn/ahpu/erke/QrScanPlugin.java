package cn.ahpu.erke;

import android.app.Activity;
import android.content.Intent;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.zxing.client.android.Intents;

/**
 * 扫码入口。相册识别已经合并进 QrScanActivity 界面内，这里只负责起界面并回传结果。
 */
@CapacitorPlugin(name = "QrScan")
public class QrScanPlugin extends Plugin {

    @PluginMethod
    public void scan(PluginCall call) {
        Intent intent = new Intent(getContext(), QrScanActivity.class);
        startActivityForResult(call, intent, "scanResult");
    }

    @ActivityCallback
    private void scanResult(PluginCall call, ActivityResult result) {
        if (call == null) return;

        if (result.getResultCode() != Activity.RESULT_OK) {
            call.reject("cancelled");
            return;
        }
        Intent data = result.getData();
        String text = data == null ? null : data.getStringExtra(Intents.Scan.RESULT);
        if (text == null || text.isEmpty()) {
            call.reject("没有识别到二维码");
            return;
        }
        JSObject ret = new JSObject();
        ret.put("text", text);
        call.resolve(ret);
    }
}
