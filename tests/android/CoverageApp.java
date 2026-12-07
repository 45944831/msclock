package com.wb.msclock;

import android.app.Application;

/** 仅插桩构建使用：在任何被插桩类加载前把 JaCoCo 输出改到可写的外部目录。 */
public class CoverageApp extends Application {
    @Override
    public void onCreate() {
        String path = new java.io.File(getExternalFilesDir(null), "jacoco-runtime.exec").getAbsolutePath();
        System.setProperty("jacoco-agent.destfile", path);
        System.setProperty("jacoco-agent.output", "file");
        super.onCreate();
    }
}
