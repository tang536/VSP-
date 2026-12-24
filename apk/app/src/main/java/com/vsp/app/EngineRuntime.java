package com.vsp.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import java.io.File;

/**
 * 进程级 Python 引擎初始化入口。
 *
 * 界面启动、下载前台服务和定时唤醒 Receiver 都可能成为进程里的第一个调用方，
 * Chaquopy 启动、私有目录设置、restore_tasks() 都必须每进程只做一次，
 * 因此统一收口到这里并用进程内锁串行化，避免重复恢复任务表覆盖正在进行的下载。
 */
final class EngineRuntime {
    private static final Object LOCK = new Object();
    private static volatile boolean ready;
    private static volatile String saveDir = "";
    private static volatile String initError = "";

    private EngineRuntime() {
    }

    static boolean isReady() {
        return ready;
    }

    static String getSaveDir() {
        return saveDir == null ? "" : saveDir;
    }

    static String getInitError() {
        return initError == null ? "" : initError;
    }

    /**
     * 确保 Python 引擎已启动且完成下载目录 / 网络参数 / 任务表恢复初始化。
     * 已初始化时直接返回 true；失败时返回 false，原因通过 {@link #getInitError()} 获取。
     */
    static boolean ensureStarted(Context context) {
        if (ready) return true;
        if (context == null) return false;
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        synchronized (LOCK) {
            if (ready) return true;
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(app));
                }
                Python py = Python.getInstance();
                SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
                File external = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                File base = external != null ? external : app.getFilesDir();
                File privateDir = new File(base, "VSP解析");
                if (!privateDir.exists()) privateDir.mkdirs();
                // 下载直接落到公共 Download/VSP解析（相册直接可见，只有一份文件）；
                // 只有目录可写时才启用，老系统没授权时回落到私有目录。
                File publicDir = GalleryExporter.publicDownloadDir();
                boolean legacyStorageOk = Build.VERSION.SDK_INT >= 29
                        || app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
                boolean publicReady = legacyStorageOk && GalleryExporter.ensureWritable(publicDir);
                if (publicReady && !prefs.getBoolean("gallery_direct_migrated", false)) {
                    // 旧版私有下载 + 旧相册副本合并到公共下载目录，去重后只留一份
                    if (GalleryExporter.migrateLegacy(app, privateDir, publicDir)) {
                        prefs.edit().putBoolean("gallery_direct_migrated", true).apply();
                    }
                }
                PyObject vsp = py.getModule("vsp");
                // 注入 Application Context：无 ffmpeg 时裁剪/章节拆分与 AI 音频提取回退都要用
                vsp.callAttr("set_android_context", app);
                vsp.callAttr("set_private_dir", privateDir.getAbsolutePath());
                vsp.callAttr("set_state_dir", privateDir.getAbsolutePath());
                if (publicReady) vsp.callAttr("set_download_dir", publicDir.getAbsolutePath());
                vsp.callAttr("set_parse_ttl", prefs.getInt("parse_ttl", 600));
                String proxy = SecretPrefs.loadProxy(prefs, app);
                String cookie = prefs.getString("parse_cookie", "");
                vsp.callAttr("set_network_options",
                        proxy == null ? "" : proxy,
                        cookie == null ? "" : cookie);
                String dir = vsp.callAttr("get_save_dir").toString();
                // 恢复上次任务表：每进程只做一次，之后后台下载 / 轮询直接读内存任务表。
                vsp.callAttr("restore_tasks");
                // 队列设置开启「启动自动恢复」时，把上次异常退出的下载 / 录制重新入队。
                try {
                    vsp.callAttr("resume_interrupted_tasks");
                } catch (Throwable ignored) {
                }
                saveDir = dir == null ? "" : dir;
                ready = true;
                initError = "";
                return true;
            } catch (Throwable t) {
                String msg = t.getMessage();
                if (msg == null || msg.trim().isEmpty()) msg = t.toString();
                initError = msg;
                ready = false;
                return false;
            }
        }
    }
}
