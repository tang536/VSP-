package com.vsp.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/**
 * 后台音频 / 视频播放前台服务：锁屏与通知栏媒体控制、音频焦点、耳机 / 蓝牙按键。
 *
 * 播放器仍由 MainActivity 持有（ExoPlayer / MediaPlayer / VideoView）；本服务只作为
 * 系统媒体入口与焦点协调者，通过 {@link Controller} 把系统级按钮回到主线程执行。
 * 这样不引入 Media3 Session 依赖，也避免把播放状态复制两份导致不同步。
 */
public class PlaybackService extends Service {

    public interface Controller {
        void onMediaPlay();
        void onMediaPause();
        void onMediaToggle();
        void onMediaPrevious();
        void onMediaNext();
        void onMediaSeek(long positionMs);
        void onMediaSeekRelative(long deltaMs);
        void onMediaStop();
        void onAudioFocusDuck(boolean duck);
        void onAudioFocusPause();
        void onAudioFocusResume();
        void onSleepTimerExpired();
    }

    private static final String CHANNEL = "vsp_playback";
    private static final int NOTI_ID = 0x1301;
    private static final int REQ_CONTENT = 0x1310;
    private static final int REQ_TOGGLE = 0x1311;
    private static final int REQ_PREV = 0x1312;
    private static final int REQ_NEXT = 0x1313;
    private static final int REQ_STOP = 0x1314;
    private static final int REQ_REW = 0x1315;
    private static final int REQ_FWD = 0x1316;

    private static final String ACTION_UPDATE = "com.vsp.app.action.PLAYBACK_UPDATE";
    private static final String ACTION_TOGGLE = "com.vsp.app.action.PLAYBACK_TOGGLE";
    private static final String ACTION_PREV = "com.vsp.app.action.PLAYBACK_PREV";
    private static final String ACTION_NEXT = "com.vsp.app.action.PLAYBACK_NEXT";
    private static final String ACTION_STOP = "com.vsp.app.action.PLAYBACK_STOP";
    private static final String ACTION_REWIND = "com.vsp.app.action.PLAYBACK_REWIND";
    private static final String ACTION_FORWARD = "com.vsp.app.action.PLAYBACK_FORWARD";

    private static final String EXTRA_TITLE = "title";
    private static final String EXTRA_SUB = "sub";
    private static final String EXTRA_PLAYING = "playing";
    private static final String EXTRA_CAN_PREV = "can_prev";
    private static final String EXTRA_CAN_NEXT = "can_next";
    private static final String EXTRA_POS = "pos";
    private static final String EXTRA_DUR = "dur";
    private static final String EXTRA_SPEED = "speed";

    private static volatile PlaybackService instance;
    private static volatile Controller controller;
    /** 是否有界面请求过媒体通知；用于在服务尚未 onCreate 时也能可靠收尾 */
    private static volatile boolean requested;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private AudioManager.OnAudioFocusChangeListener focusListener;

    private boolean foreground;
    private boolean playing;
    private boolean hasAudioFocus;
    private boolean focusLossPaused;
    private boolean resumeOnFocusGain;
    private boolean ducked;
    private String title = "";
    private String sub = "";
    private float playbackSpeed = 1f;
    private boolean canPrev;
    private boolean canNext;
    private long positionMs;
    private long durationMs;

    private String lastNotiKey = "";

    private final Runnable stopRunnable = new Runnable() {
        @Override
        public void run() {
            PlaybackService s = instance;
            if (s != null && !s.playing) s.finishStop();
        }
    };

    public static void bindController(Controller c) {
        controller = c;
    }

    public static void unbindController(Controller c) {
        if (controller == c) controller = null;
    }

    /** 更新播放状态并确保前台服务存在；真正停止播放时请改用 {@link #stopPlayback}。 */
    public static void update(Context context, String title, String sub, boolean playing,
                              boolean canPrev, boolean canNext, long posMs, long durMs, float speed) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        requested = true;
        Intent i = new Intent(app, PlaybackService.class);
        i.setAction(ACTION_UPDATE);
        i.putExtra(EXTRA_TITLE, title == null ? "" : title);
        i.putExtra(EXTRA_SUB, sub == null ? "" : sub);
        i.putExtra(EXTRA_PLAYING, playing);
        i.putExtra(EXTRA_CAN_PREV, canPrev);
        i.putExtra(EXTRA_CAN_NEXT, canNext);
        i.putExtra(EXTRA_POS, Math.max(0L, posMs));
        i.putExtra(EXTRA_DUR, Math.max(0L, durMs));
        i.putExtra(EXTRA_SPEED, speed <= 0f ? 1f : speed);
        try {
            PlaybackService s = instance;
            if (s != null) {
                final Intent copy = i;
                s.runOnMain(() -> s.applyUpdate(copy));
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable ignored) {
            // 系统限制后台启动前台服务时播放本身仍继续，只是通知栏不出现。
        }
    }

    /** 仅刷新进度 / 锁屏进度条，不重建通知，避免高频轮询造成通知闪烁。 */
    public static void updateProgress(long posMs, long durMs) {
        final PlaybackService s = instance;
        if (s == null) return;
        s.runOnMain(() -> {
            s.positionMs = Math.max(0L, posMs);
            s.durationMs = Math.max(0L, durMs);
            s.updateMediaSession();
        });
    }

    /** 停止播放：延迟 450ms 真正退出前台，让连续切歌复用同一个服务与通知。 */
    public static void stopPlayback(Context context) {
        final boolean wasRequested = requested;
        requested = false;
        final PlaybackService s = instance;
        if (s != null) {
            s.runOnMain(() -> {
                s.playing = false;
                s.focusLossPaused = false;
                s.resumeOnFocusGain = false;
                s.ducked = false;
                s.abandonFocus();
                s.updateMediaSession();
                s.main.removeCallbacks(s.stopRunnable);
                s.main.postDelayed(s.stopRunnable, 450);
            });
            return;
        }
        // 服务可能刚被 startForegroundService 拉起、onCreate 还没跑完：
        // 用一次显式 ACTION_STOP 把排队中的更新收尾，避免留下幽灵通知。
        if (wasRequested && context != null) {
            try {
                Intent i = new Intent(context.getApplicationContext(), PlaybackService.class);
                i.setAction(ACTION_STOP);
                context.getApplicationContext().startService(i);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 睡眠定时到点：由 SleepTimerReceiver 在进程内调用；能拿到界面控制器就交给它处理。 */
    public static void handleSleepAlarm(Context context) {
        Controller c = controller;
        if (c != null) {
            new Handler(Looper.getMainLooper()).post(c::onSleepTimerExpired);
            return;
        }
        final PlaybackService s = instance;
        if (s != null) {
            s.runOnMain(() -> {
                s.playing = false;
                s.focusLossPaused = false;
                s.resumeOnFocusGain = false;
                s.abandonFocus();
                s.finishStop();
            });
        } else {
            requested = false;
        }
    }

    private void runOnMain(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onCreate() {
        super.onCreate();
        instance = this;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createChannel();
        setupFocus();
        try {
            session = new MediaSession(this, "VSPPlayback");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setPlaybackToLocal(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            session.setCallback(new MediaSession.Callback() {
                @Override
                public void onPlay() {
                    dispatchPlay();
                }

                @Override
                public void onPause() {
                    dispatchPause();
                }

                @Override
                public void onStop() {
                    dispatchStop();
                }

                @Override
                public void onSkipToNext() {
                    dispatchNext();
                }

                @Override
                public void onSkipToPrevious() {
                    dispatchPrevious();
                }

                @Override
                public void onSeekTo(long pos) {
                    Controller c = controller;
                    if (c == null) return;
                    main.post(() -> c.onMediaSeek(Math.max(0L, pos)));
                }

                @Override
                public void onRewind() {
                    dispatchSeekRelative(-10000L);
                }

                @Override
                public void onFastForward() {
                    dispatchSeekRelative(10000L);
                }
            });
            updateMediaSession();
            session.setActive(true);
        } catch (Throwable ignored) {
            session = null;
        }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "媒体播放",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("正在播放时的锁屏与通知栏控制");
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private void setupFocus() {
        focusListener = change -> runOnMain(() -> handleFocusChange(change));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(focusListener, main)
                    .build();
        }
    }

    @SuppressWarnings("deprecation")
    private boolean requestFocus() {
        if (audioManager == null) return false;
        if (hasAudioFocus) return true;
        int result;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
            result = audioManager.requestAudioFocus(focusRequest);
        } else {
            result = audioManager.requestAudioFocus(focusListener,
                    AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        return hasAudioFocus;
    }

    @SuppressWarnings("deprecation")
    private void abandonFocus() {
        if (audioManager == null || !hasAudioFocus) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(focusListener);
            }
        } catch (Throwable ignored) {
        }
        hasAudioFocus = false;
    }

    private void handleFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (ducked) {
                ducked = false;
                dispatchDuck(false);
            }
            if (focusLossPaused && resumeOnFocusGain) {
                focusLossPaused = false;
                resumeOnFocusGain = false;
                playing = true;
                refreshNotification();
                updateMediaSession();
                dispatchFocusResume();
            }
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (playing) {
                ducked = true;
                dispatchDuck(true);
            }
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            if (playing) {
                playing = false;
                focusLossPaused = true;
                resumeOnFocusGain = true;
                refreshNotification();
                updateMediaSession();
                dispatchFocusPause();
            }
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            focusLossPaused = false;
            resumeOnFocusGain = false;
            hasAudioFocus = false;
            if (playing) {
                playing = false;
                refreshNotification();
                updateMediaSession();
                dispatchFocusPause();
            }
        }
    }

    private void dispatchDuck(boolean d) {
        Controller c = controller;
        if (c != null) main.post(() -> c.onAudioFocusDuck(d));
    }

    private void dispatchFocusPause() {
        Controller c = controller;
        if (c != null) main.post(c::onAudioFocusPause);
    }

    private void dispatchFocusResume() {
        Controller c = controller;
        if (c != null) main.post(c::onAudioFocusResume);
    }

    private void dispatchPlay() {
        Controller c = controller;
        if (c == null) return;
        main.post(() -> {
            focusLossPaused = false;
            resumeOnFocusGain = false;
            requestFocus();
            c.onMediaPlay();
        });
    }

    private void dispatchPause() {
        Controller c = controller;
        if (c != null) main.post(c::onMediaPause);
    }

    private void dispatchStop() {
        Controller c = controller;
        main.post(() -> {
            if (c != null) {
                c.onMediaStop();
            } else {
                playing = false;
                finishStop();
            }
        });
    }

    private void dispatchNext() {
        Controller c = controller;
        if (c != null) main.post(c::onMediaNext);
    }

    private void dispatchPrevious() {
        Controller c = controller;
        if (c != null) main.post(c::onMediaPrevious);
    }

    private void dispatchSeekRelative(long deltaMs) {
        Controller c = controller;
        if (c != null) main.post(() -> c.onMediaSeekRelative(deltaMs));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (ACTION_UPDATE.equals(action)) {
            applyUpdate(intent);
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) {
            Controller c = controller;
            if (c != null) main.post(c::onMediaToggle);
            else {
                playing = false;
                finishStop();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_PREV.equals(action)) {
            dispatchPrevious();
            return START_NOT_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            dispatchNext();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(action)) {
            dispatchStop();
            return START_NOT_STICKY;
        }
        if (ACTION_REWIND.equals(action)) {
            dispatchSeekRelative(-10000L);
            return START_NOT_STICKY;
        }
        if (ACTION_FORWARD.equals(action)) {
            dispatchSeekRelative(10000L);
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private void applyUpdate(Intent intent) {
        main.removeCallbacks(stopRunnable);
        title = intent.getStringExtra(EXTRA_TITLE);
        if (title == null) title = "";
        sub = intent.getStringExtra(EXTRA_SUB);
        if (sub == null) sub = "";
        boolean wasPlaying = playing;
        playing = intent.getBooleanExtra(EXTRA_PLAYING, false);
        canPrev = intent.getBooleanExtra(EXTRA_CAN_PREV, false);
        canNext = intent.getBooleanExtra(EXTRA_CAN_NEXT, false);
        positionMs = Math.max(0L, intent.getLongExtra(EXTRA_POS, 0L));
        durationMs = Math.max(0L, intent.getLongExtra(EXTRA_DUR, 0L));
        float speed = intent.getFloatExtra(EXTRA_SPEED, 1f);
        playbackSpeed = speed <= 0f ? 1f : speed;

        if (playing) {
            focusLossPaused = false;
            resumeOnFocusGain = false;
            if (!wasPlaying && ducked) {
                ducked = false;
                dispatchDuck(false);
            }
            requestFocus();
        } else if (!focusLossPaused) {
            abandonFocus();
            if (ducked) {
                ducked = false;
                dispatchDuck(false);
            }
        }

        if (!foreground) {
            Notification n = buildNotification();
            if (!startForegroundCompat(n)) {
                playing = false;
                requested = false;
                main.removeCallbacks(stopRunnable);
                try {
                    stopSelf();
                } catch (Throwable ignored) {
                }
                return;
            }
        } else {
            refreshNotification();
        }
        updateMediaSession();
    }

    private boolean notificationKeyChanged() {
        return !notificationKey().equals(lastNotiKey);
    }

    private void refreshNotification() {
        if (!foreground) return;
        if (!notificationKeyChanged()) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTI_ID, buildNotification());
        } catch (Throwable ignored) {
        }
    }

    private String notificationKey() {
        return title + "\u0001" + sub + "\u0001" + playing
                + "\u0001" + canPrev + "\u0001" + canNext;
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder newNotificationBuilder(String channel) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) return new Notification.Builder(this, channel);
        return new Notification.Builder(this);
    }

    private Notification buildNotification() {
        boolean hasSession = session != null;
        Notification.Builder b = newNotificationBuilder(CHANNEL);
        String text = sub == null || sub.isEmpty() ? "VSP解析" : sub;
        b.setSmallIcon(R.drawable.ic_stat_vsp)
                .setContentTitle(title == null || title.isEmpty() ? "正在播放" : title)
                .setContentText(text)
                .setContentIntent(contentIntent())
                .setDeleteIntent(serviceIntent(ACTION_STOP, REQ_STOP))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT);
        java.util.List<Integer> compactList = new java.util.ArrayList<>();
        int actionIndex = 0;
        if (canPrev) {
            b.addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_prev),
                    "上一条", serviceIntent(ACTION_PREV, REQ_PREV)).build());
            compactList.add(actionIndex++);
        }
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this,
                        playing ? R.drawable.ic_pause : R.drawable.ic_play),
                playing ? "暂停" : "播放", serviceIntent(ACTION_TOGGLE, REQ_TOGGLE)).build());
        compactList.add(actionIndex++);
        if (canNext) {
            b.addAction(new Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_next),
                    "下一条", serviceIntent(ACTION_NEXT, REQ_NEXT)).build());
            compactList.add(actionIndex++);
        }
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                "后退 10 秒", serviceIntent(ACTION_REWIND, REQ_REW)).build());
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_ff),
                "前进 10 秒", serviceIntent(ACTION_FORWARD, REQ_FWD)).build());
        b.addAction(new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_close),
                "停止", serviceIntent(ACTION_STOP, REQ_STOP)).build());

        if (hasSession) {
            Notification.MediaStyle style = new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken());
            if (!compactList.isEmpty()) {
                int n = Math.min(3, compactList.size());
                int[] compact = new int[n];
                for (int i = 0; i < n; i++) compact[i] = compactList.get(i);
                style.setShowActionsInCompactView(compact);
            }
            b.setStyle(style);
        } else {
            b.setStyle(new Notification.BigTextStyle().bigText(text));
        }
        lastNotiKey = notificationKey();
        return b.build();
    }

    private PendingIntent contentIntent() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = Build.VERSION.SDK_INT >= 31
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(this, REQ_CONTENT, open, flags);
    }

    private PendingIntent serviceIntent(String action, int requestCode) {
        Intent i = new Intent(this, PlaybackService.class);
        i.setAction(action);
        int flags = Build.VERSION.SDK_INT >= 31
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getService(this, requestCode, i, flags);
    }

    private void updateMediaSession() {
        MediaSession s = session;
        if (s == null) return;
        try {
            MediaMetadata.Builder md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,
                            title == null || title.isEmpty() ? "正在播放" : title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,
                            sub == null || sub.isEmpty() ? "VSP解析" : sub);
            if (durationMs > 0) md.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs);
            s.setMetadata(md.build());
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD;
            if (canPrev) actions |= PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            if (canNext) actions |= PlaybackState.ACTION_SKIP_TO_NEXT;
            int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
            PlaybackState.Builder pb = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, Math.max(0L, positionMs), playing ? playbackSpeed : 0f,
                            SystemClock.elapsedRealtime());
            if (durationMs > 0) pb.setBufferedPosition(durationMs);
            s.setPlaybackState(pb.build());
        } catch (Throwable ignored) {
        }
    }

    private boolean startForegroundCompat(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTI_ID, n);
            }
            foreground = true;
            return true;
        } catch (Throwable t) {
            // 个别 ROM 未识别 mediaPlayback 类型时退回普通前台服务。
            try {
                startForeground(NOTI_ID, n);
                foreground = true;
                return true;
            } catch (Throwable t2) {
                foreground = false;
                return false;
            }
        }
    }

    private void finishStop() {
        if (playing) return;
        main.removeCallbacks(stopRunnable);
        focusLossPaused = false;
        resumeOnFocusGain = false;
        ducked = false;
        abandonFocus();
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTI_ID);
        } catch (Throwable ignored) {
        }
        foreground = false;
        lastNotiKey = "";
        requested = false;
        try {
            stopSelf();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        requested = false;
        main.removeCallbacksAndMessages(null);
        abandonFocus();
        try {
            if (session != null) {
                session.setActive(false);
                session.release();
            }
        } catch (Throwable ignored) {
        }
        session = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
