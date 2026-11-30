package cn.ahpu.erke;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        // 必须在 super.onCreate 之前注册自定义插件
        registerPlugin(CasLoginPlugin.class);
        registerPlugin(SystemAlarmPlugin.class);
        registerPlugin(QrScanPlugin.class);
        registerPlugin(AppUpdatePlugin.class);
        registerPlugin(AutoEnrolPlugin.class);
        registerPlugin(KeepAlivePlugin.class);
        super.onCreate(savedInstanceState);
    }
}
