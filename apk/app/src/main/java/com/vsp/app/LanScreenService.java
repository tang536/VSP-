package com.vsp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

 
                       
                                                                  
                                                         
                                                                                            
                                                                
                                                                    
 
@android.annotation.SuppressLint("AccessibilityServiceUsage")
public final class LanScreenService extends Service {

    private static final String CHANNEL_ID = "vsp_lan_screen";
    private static final int NOTI_ID = 0x5A17;
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";

    private static final String TAG = "LanScreenService";

                                             
    public static final class Frame {
        public final byte[] data;
        public final int length;
        public final long seq;

        Frame(byte[] data, int length, long seq) {
            this.data = data;
            this.length = length;
            this.seq = seq;
        }
    }

    private static final Object frameLock = new Object();
    private static final Object encoderLock = new Object();
                                                                      
    private static final Object surfaceSwitchLock = new Object();
    private static volatile LanScreenService instance;
                                       
    private static volatile LanH264Encoder activeEncoder;
    private static Frame latestFrame;
                                               
    private static boolean frameInUse;
    private static final byte[][] frameSlots = new byte[2][];
    private static int nextSlot;
    private static long frameSeq;
                                                  
    private static volatile String quality = LanCore.QUALITY_MEDIUM;
                              
    private static volatile int targetFps = LanCore.FPS_60;
                                                          
    private static final java.util.concurrent.atomic.AtomicInteger streamClients =
            new java.util.concurrent.atomic.AtomicInteger();
                                       
    public static volatile Runnable onStopped;
                                                 
    public static volatile java.util.function.Consumer<String> onError;

     
                                                                
                                          
     
    public static Frame acquireFrame() {
        synchronized (frameLock) {
            if (latestFrame == null || frameInUse) return null;
            frameInUse = true;
            return latestFrame;
        }
    }

                                  
    public static void releaseFrame() {
        synchronized (frameLock) { frameInUse = false; }
    }

    public static boolean isProjecting() {
        LanScreenService s = instance;
        return s != null && s.projection != null && s.virtualDisplay != null;
    }

                                                 
    public static void beginStream() { streamClients.incrementAndGet(); }

    public static void endStream() {
        if (streamClients.decrementAndGet() <= 0) {
            streamClients.set(0);
            if (targetFps > LanCore.FPS_30) targetFps = LanCore.FPS_30;
        }
    }

     
                                         
                                                          
                                            
     
    public static void setProfile(String q, int fps) {
        String normalizedQuality = LanCore.normalizeQuality(q);
        int normalizedFps = LanCore.normalizeFps(fps);
        int newSide = effectiveMaxSide(normalizedQuality, normalizedFps);
        quality = normalizedQuality;
        targetFps = normalizedFps;
        LanScreenService s = instance;
        if (s != null && s.projection != null && newSide != s.displayMaxSide)
            s.main.post(s::applyQuality);
    }

    public static void setQuality(String q) { setProfile(q, targetFps); }

    public static void setFps(int fps) { setProfile(quality, fps); }

                                           
    private static int effectiveMaxSide(String q, int fps) {
        int side = LanCore.maxSideForQuality(q);
        if (fps >= LanCore.FPS_120 && LanCore.QUALITY_2K.equals(LanCore.normalizeQuality(q))) {
            side = Math.min(side, 1920);
        }
        return side;
    }

                                              
    private static int jpegQuality() {
        String q = quality;
        int base;
        if (LanCore.QUALITY_LOW.equals(q)) base = 62;
        else if (LanCore.QUALITY_2K.equals(q)) base = 66;
        else if (LanCore.QUALITY_HIGH.equals(q)) base = 70;
        else base = 74;
        if (targetFps >= LanCore.FPS_120) return Math.min(base, 58);
        if (targetFps >= LanCore.FPS_90) return Math.min(base, 64);
        return base;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
                                                            
    private HandlerThread captureThread;
    private Handler captureHandler;
                                                     
    private volatile long lastFrameAt;
                                                            
    private Bitmap captureBitmap;
    private JpegBuffer jpegBuffer;
    private byte[] compactRgba;
                                      
    private volatile int displayMaxSide;

    private static final class JpegBuffer extends ByteArrayOutputStream {
        JpegBuffer(int size) { super(size); }
        byte[] raw() { return buf; }
    }
                                                    
    private volatile int sessionGen;
    private volatile MediaProjection projection;
    private volatile ImageReader imageReader;
    private volatile VirtualDisplay virtualDisplay;
                                         
    private volatile boolean stoppedNotified;
                                           
    private volatile boolean projectionReady;

    @Override
    @SuppressWarnings("deprecation")
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        
        try {
            if (!startForegroundCompat()) {
                stopPrepareService();
                reportError("无法启动屏幕共享前台服务，请检查通知权限");
                stopSelf();
                return START_NOT_STICKY;
            }
            
            
            stopPrepareService();
            if (intent == null) { stopSelf(); return START_NOT_STICKY; } 
            int code = intent.getIntExtra(EXTRA_CODE, 0);
            Intent data;
            if (Build.VERSION.SDK_INT >= 33) data = intent.getParcelableExtra(EXTRA_DATA, Intent.class);
            else data = intent.getParcelableExtra(EXTRA_DATA);
            if (data == null) {
                reportError("屏幕共享授权数据已失效，请重新授权");
                stopSelf();
                return START_NOT_STICKY;
            }
            setupProjection(code, data);
        } catch (Throwable t) {
            Log.e(TAG, "onStartCommand failed", t);
            stopPrepareService();
            reportError(t.getMessage() == null ? "屏幕共享启动失败" : t.getMessage());
            release();
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

                                                           
    private boolean startForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "局域网屏幕共享",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("全能工具箱局域网远控正在共享屏幕");
                if (nm != null) nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int piFlags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_stat_vsp)
                    .setContentTitle("全能工具箱")
                    .setContentText("正在共享屏幕给局域网设备 · 点此返回")
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else
                startForeground(NOTI_ID, n);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "startForeground failed", t);
            return false;
        }
    }

    private static void reportError(String message) {
        java.util.function.Consumer<String> cb = onError;
        if (cb == null) return;
        try { cb.accept(message); } catch (Throwable ignored) { }
    }

    private void stopPrepareService() {
        try { stopService(new Intent(this, LanPrepareService.class)); } catch (Throwable ignored) { }
    }

                                                          
    private void notifyStopped() {
        if (stoppedNotified) return;
        stoppedNotified = true;
        Runnable cb = onStopped;
        if (cb != null) {
            try { cb.run(); } catch (Throwable ignored) { }
        }
    }

                        
    private Handler captureHandler() {
        if (captureHandler == null) {
            captureThread = new HandlerThread("vsp-screen-capture");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());
        }
        return captureHandler;
    }

    private void setupProjection(int code, Intent data) {
        try {
            
            if (projection != null) release();
            stoppedNotified = false;
            final int gen = ++sessionGen;
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) throw new IllegalStateException("系统不支持屏幕共享");
            MediaProjection granted = mpm.getMediaProjection(code, data);
            
            if (granted == null) throw new IllegalStateException("屏幕共享授权已失效，请重新授权");
            projection = granted;
            
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() {
                    main.post(() -> {
                        
                        if (gen != sessionGen) return;
                        notifyStopped();
                        release();
                        stopSelf();
                    });
                }
            }, main);

            createDisplay(false);
            projectionReady = true;
        } catch (Throwable t) {
            Log.e(TAG, "setupProjection failed", t);
            reportError(t.getMessage() == null ? "屏幕共享开启失败" : t.getMessage());
            release();
            stopSelf();
        }
    }

                                   
    private void applyQuality() {
        if (projection == null) return;
        try {
            createDisplay(true);
        } catch (Throwable t) {
            Log.e(TAG, "applyQuality failed", t);
            reportError(t.getMessage() == null ? "屏幕共享切换画质失败" : t.getMessage());
            release();
            stopSelf();
        }
    }

                                                               
    private void attachReader(ImageReader reader, int frameW, int frameH) {
        reader.setOnImageAvailableListener(r -> {
            
            if (r != imageReader) return;
            try (Image img = r.acquireLatestImage()) {
                if (img == null) return;
                long now = SystemClock.elapsedRealtime();
                int minInterval = Math.max(4, 1000 / Math.max(1, targetFps));
                if (now - lastFrameAt < minInterval) return; 

                
                
                synchronized (frameLock) {
                    if (frameInUse) return;
                }

                Image.Plane plane = img.getPlanes()[0];
                ByteBuffer src = plane.getBuffer();
                int pixelStride = plane.getPixelStride();
                int rowStride = plane.getRowStride();
                if (pixelStride != 4) return;

                Bitmap bmp = captureBitmap;
                if (bmp == null || bmp.getWidth() != frameW || bmp.getHeight() != frameH) {
                    captureBitmap = bmp = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888);
                    jpegBuffer = null;
                    compactRgba = null;
                }

                int rowBytes = frameW * 4;
                src.rewind();
                if (rowStride == rowBytes) {
                    bmp.copyPixelsFromBuffer(src);
                } else {
                    byte[] compact = compactRgba;
                    if (compact == null || compact.length != rowBytes * frameH)
                        compactRgba = compact = new byte[rowBytes * frameH];
                    for (int y = 0; y < frameH; y++) {
                        src.position(y * rowStride);
                        src.get(compact, y * rowBytes, rowBytes);
                    }
                    bmp.copyPixelsFromBuffer(ByteBuffer.wrap(compact));
                }

                JpegBuffer jpeg = jpegBuffer;
                if (jpeg == null) {
                    jpeg = new JpegBuffer(256 * 1024);
                    jpegBuffer = jpeg;
                } else {
                    jpeg.reset();
                }
                if (!bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality(), jpeg)) return;

                
                
                int n = jpeg.size();
                synchronized (frameLock) {
                    if (frameInUse) return;
                    int slotIndex = nextSlot;
                    byte[] slot = frameSlots[slotIndex];
                    if (slot == null || slot.length < n) {
                        slot = new byte[Math.max(n + (n >> 2), 256 * 1024)];
                        frameSlots[slotIndex] = slot;
                    }
                    System.arraycopy(jpeg.raw(), 0, slot, 0, n);
                    latestFrame = new Frame(slot, n, ++frameSeq);
                    nextSlot = 1 - slotIndex;
                }
                lastFrameAt = now;
            } catch (Throwable ignored) { }
        }, captureHandler());
    }

     
                                                   
                                     
     
    public static LanH264Encoder startH264(String q, int fps) {
        synchronized (surfaceSwitchLock) {
            return startH264Locked(q, fps);
        }
    }

    private static LanH264Encoder startH264Locked(String q, int fps) {
        LanScreenService s = instance;
        if (s == null) return null;
        
        
        String normalizedQuality = LanCore.normalizeQuality(q);
        int normalizedFps = LanCore.normalizeFps(fps);
        quality = normalizedQuality;
        targetFps = normalizedFps;
        int side = effectiveMaxSide(normalizedQuality, normalizedFps);
        DisplayMetrics dm = new DisplayMetrics();
        LanCore.fillRealDisplayMetrics(s, dm);
        int realW = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        int realH = dm.heightPixels > 0 ? dm.heightPixels : 1920;
        float scale = Math.min(1f, side / (float) Math.max(realW, realH));
        final int w = Math.max(2, Math.round(realW * scale));
        final int h = Math.max(2, Math.round(realH * scale));
        final int streamFps = targetFps;

        LanH264Encoder encoder;
        try {
            encoder = new LanH264Encoder(w, h, streamFps, bitrateFor(w, h, streamFps));
        } catch (Throwable t) {
            Log.w(TAG, "H.264 encoder unavailable", t);
            return null;
        }

        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final boolean[] switched = {false};
        s.main.post(() -> {
            try {
                if (s.projection == null) return;
                
                if (s.displayMaxSide != side) s.createDisplay(true);
                if (s.virtualDisplay == null) return;
                ImageReader reader = s.imageReader;
                if (reader != null) reader.setOnImageAvailableListener(null, null);
                s.virtualDisplay.setSurface(encoder.surface());
                synchronized (encoderLock) { activeEncoder = encoder; }
                switched[0] = true;
            } catch (Throwable t) {
                Log.w(TAG, "H.264 surface switch failed", t);
            } finally {
                latch.countDown();
            }
        });
        try { latch.await(3, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (!switched[0] || encoder.awaitConfig(2000) == null) {
            stopH264(encoder);
            return null;
        }
        return encoder;
    }

                                                  
    public static void stopH264(LanH264Encoder encoder) {
        if (encoder == null) return;
        synchronized (surfaceSwitchLock) {
            stopH264Locked(encoder);
        }
    }

    private static void stopH264Locked(LanH264Encoder encoder) {
        synchronized (encoderLock) {
            if (activeEncoder == encoder) activeEncoder = null;
        }
        LanScreenService s = instance;
        if (s == null) {
            encoder.release();
            return;
        }
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        s.main.post(() -> {
            try {
                VirtualDisplay display = s.virtualDisplay;
                ImageReader reader = s.imageReader;
                if (display != null && reader != null) {
                    display.setSurface(reader.getSurface());
                    s.attachReader(reader, reader.getWidth(), reader.getHeight());
                }
            } catch (Throwable t) {
                Log.w(TAG, "H.264 surface restore failed", t);
            } finally {
                latch.countDown();
            }
        });
        try { latch.await(1, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        encoder.release();
    }

                                                
    private static int bitrateFor(int w, int h, int fps) {
        long px = (long) w * h;
        long rate = px * Math.max(30, fps) * 3 / 50; 
        return (int) Math.max(1_500_000, Math.min(16_000_000, rate));
    }

                                             
    private void createDisplay(boolean reuseDisplay) {
        MediaProjection active = projection;
        if (active == null) throw new IllegalStateException("屏幕共享授权已失效，请重新授权");

        DisplayMetrics dm = new DisplayMetrics();
        LanCore.fillRealDisplayMetrics(this, dm);
        int realW = dm.widthPixels > 0 ? dm.widthPixels : 1080;
        int realH = dm.heightPixels > 0 ? dm.heightPixels : 1920;
        int dpi = dm.densityDpi > 0 ? dm.densityDpi : 320;

        
        
        final int maxSide = effectiveMaxSide(quality, targetFps);
        float scale = Math.min(1f, maxSide / (float) Math.max(realW, realH));
        int w = Math.max(2, Math.round(realW * scale));
        int h = Math.max(2, Math.round(realH * scale));
        dpi = Math.max(120, Math.round(dpi * scale));

        final int frameW = w;
        final int frameH = h;
        
        
        final ImageReader reader = ImageReader.newInstance(frameW, frameH, PixelFormat.RGBA_8888, 2);
        attachReader(reader, frameW, frameH);

        VirtualDisplay display = virtualDisplay;
        if (display == null || !reuseDisplay) {
            
            
            releaseDisplay();
            imageReader = reader;
            try {
                display = active.createVirtualDisplay("Toolbox-LAN", w, h, dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        reader.getSurface(), null, main);
                if (display == null) throw new IllegalStateException("系统未能建立屏幕捕获");
            } catch (Throwable t) {
                imageReader = null;
                try { reader.close(); } catch (Throwable ignored) { }
                throw t;
            }
            virtualDisplay = display;
        } else {
            
            ImageReader old = imageReader;
            synchronized (frameLock) {
                latestFrame = null;
                frameInUse = false;
            }
            imageReader = reader;
            try {
                display.resize(w, h, dpi);
                display.setSurface(reader.getSurface());
            } catch (Throwable t) {
                imageReader = old;
                try { reader.close(); } catch (Throwable ignored) { }
                throw t;
            }
            try { if (old != null) old.close(); } catch (Throwable ignored) { }
        }
        displayMaxSide = maxSide;
    }

    private void releaseDisplay() {
        VirtualDisplay display = virtualDisplay;
        ImageReader reader = imageReader;
        virtualDisplay = null;
        imageReader = null;
        displayMaxSide = 0;
        synchronized (frameLock) {
            latestFrame = null;
            frameInUse = false;
        }
        lastFrameAt = 0;
        
        captureBitmap = null;
        jpegBuffer = null;
        compactRgba = null;
        
        try { if (reader != null) reader.setOnImageAvailableListener(null, null); } catch (Throwable ignored) { }
        try { if (display != null) display.release(); } catch (Throwable ignored) { }
        try { if (reader != null) reader.close(); } catch (Throwable ignored) { }
    }

    private void release() {
        
        LanH264Encoder encoder;
        synchronized (encoderLock) {
            encoder = activeEncoder;
            activeEncoder = null;
        }
        if (encoder != null) {
            try { encoder.release(); } catch (Throwable ignored) { }
        }
        sessionGen++;
        projectionReady = false;
        releaseDisplay();
        MediaProjection old = projection;
        projection = null;
        try { if (old != null) old.stop(); } catch (Throwable ignored) { }
    }

    @Override
    public void onDestroy() {
        if (projectionReady) notifyStopped();
        release();
        if (instance == this) instance = null;
        HandlerThread t = captureThread;
        captureThread = null;
        captureHandler = null;
        if (t != null) {
            try { t.quitSafely(); } catch (Throwable ignored) { }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
