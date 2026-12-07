package com.wb.msclock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 仅用于 JaCoCo offline 插桩构建的覆盖率导出通道。
 * 正常构建不包含此类；由 build_coverage_apk.py 注入并注册受 DUMP 保护的 receiver。
 * 反射调用避免生产代码依赖 JaCoCo runtime。
 */
public class CoverageDumpReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        try {
            Class<?> ac = Class.forName("org.jacoco.agent.rt.internal_4742761.Agent");
            Object agent = ac.getMethod("getInstance").invoke(null);
            byte[] data = (byte[]) ac.getMethod("getExecutionData", boolean.class)
                    .invoke(agent, true);
            File dir = c.getExternalFilesDir(null);
            File out = new File(dir, "coverage.exec");
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write(data);
            } finally {
                fos.close();
            }
            Log.i("MSClock", "[COVERAGE] dumped " + data.length + " bytes to " + out);
        } catch (Throwable t) {
            Log.w("MSClock", "[COVERAGE] dump failed: " + t);
        }
    }
}
