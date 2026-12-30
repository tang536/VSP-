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

     
                                                
                                                                  
     
    static boolean ensureStarted(Context context) {
        if (ready) return true;
        if (context == null) return false;
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        synchronized (LOCK) {
            if (ready) return true;
            try {
                SharedPreferences prefs = app.getSharedPreferences("vsp_prefs", Context.MODE_PRIVATE);
                File external = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                File base = external != null ? external : app.getFilesDir();
                File privateDir = new File(base, "VSP解析");
                if (!privateDir.exists()) privateDir.mkdirs();
                File publicDir = GalleryExporter.publicDownloadDir();
                boolean legacyStorageOk = Build.VERSION.SDK_INT >= 29
                        || app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
                boolean publicReady = legacyStorageOk && GalleryExporter.ensureWritable(publicDir);
                saveDir = (publicReady ? publicDir : privateDir).getAbsolutePath();
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(app));
                }
                Python py = Python.getInstance();
                if (publicReady && !prefs.getBoolean("gallery_direct_migrated", false)) {
                    
                    if (GalleryExporter.migrateLegacy(app, privateDir, publicDir)) {
                        prefs.edit().putBoolean("gallery_direct_migrated", true).apply();
                    }
                }
                PyObject vsp = py.getModule("vsp");
                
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
                
                vsp.callAttr("restore_tasks");
                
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
