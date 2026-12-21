package com.vsp.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaPlayer;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Rational;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.PopupWindow;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.PlayerView;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@android.annotation.SuppressLint("AccessibilityServiceUsage")
public class MainActivity extends Activity {

    private static final int PAGE_HOME = 0;
    private static final int PAGE_ME = 1;
    private static final int PAGE_QUEUE = 2;
    private static final int PAGE_LOCAL = 3;
    private static final int PAGE_STORAGE = 4;
    private static final int PAGE_FILES = 5;
    private static final int PAGE_VIDEOS = 6;
    private static final int PAGE_SCAN = 7;
    private static final int PAGE_BROWSER = 8;
    private static final int PAGE_LAN = 9;
    private static final int PAGE_LAN_DEVICE = 10;
    private static final int PAGE_SETTINGS = 11;
    private static final int PAGE_AUTOMATION = 12;
    private static final int PAGE_COUNT = 13;

    // 多选归属：首页=批量下载；下载中 / 已完成两段队列各自独立选择
    private static final int SEL_ACTIVE = 10;
    private static final int SEL_FINISHED = 11;

    private static final int TYPE_VIDEO = 0;
    private static final int TYPE_AUDIO = 1;
    private static final int TYPE_IMAGE = 2;

    private static final int LOCAL_GROUP_NONE = 0;
    private static final int LOCAL_GROUP_FOLDER = 1;
    private static final int LOCAL_GROUP_ALBUM = 2;
    private static final int LOCAL_GROUP_ARTIST = 3;

    private static final int REQ_AVATAR = 1001;
    private static final int REQ_SCAN_TREE = 1002;
    private static final int REQ_MEDIA_PERM = 1003;
    private static final int REQ_NOTIF_PERM = 1004;
    private static final int REQ_LAN_PROJECTION = 1005;
    private static final int REQ_LAN_UPLOAD = 1006;
    private static final int REQ_LAN_NETWORK = 1007;
    private static final int REQ_PICK_ICON = 1008;
    private static final int REQ_SUBTITLE = 1010;
    private static final int REQ_COOKIE_FILE = 1009;
    private static final int REQ_GALLERY_PERM = 1011;
    private static final int REQ_CONFIG_EXPORT = 1012;
    private static final int REQ_CONFIG_IMPORT = 1013;
    private static final int REQ_M3U_EXPORT = 1014;
    private static final int REQ_M3U_IMPORT = 1015;
    private static final int SCAN_MAX = 1500;
    private static final int RECENT_MAX = 8;
    private static final String PREF = "vsp_prefs";
    private static final String RECENT_KEY = "vsp_recent";
    private static final String HISTORY_KEY = "vsp_history";
    private static final String SYNC_KEY = "vsp_sync";
    /** 远程声音独立静音，不跟本机「一键静音」联动 */
    private static final String KEY_LAN_AUDIO_MUTED = "lan_audio_muted";
    private static final String KEY_AUTO_SUBTITLE = "auto_subtitle";
    /** 下载完成后把文件复制进系统媒体库（相册 / 视频 / 音乐 App 可见） */
    private static final String KEY_GALLERY_EXPORT = "gallery_export";
    /** 已成功同步过的任务指纹：taskId|文件名|大小，避免每次轮询重复复制 */
    private static final String KEY_GALLERY_EXPORTED = "gallery_exported_keys";
    /** 首次升级提示过的旧任务：用户没点同步时不要被后续轮询自动补导出 */
    private static final String KEY_GALLERY_HANDLED = "gallery_handled_keys";
    /** 升级后第一次运行只提示一次“旧下载是否同步”，避免不声不响占满存储 */
    private static final String KEY_GALLERY_BACKLOG_CHECKED = "gallery_backlog_checked";
    /** 系统分享 / 浏览器打开传进来的 Intent，等 Python 引擎就绪后再处理 */
    private Intent pendingIntent;
    /** 恢复的解析结果已过期，等 Python 就绪后自动重新解析 */
    private boolean pendingReparse;
    /** 解析超时保证：每次解析递增，超时/结束后旧线程的回调一律丢弃，转圈不会永远不消失 */
    private volatile int parseGeneration;
    /** 批量解析状态：解析按钮在批量期间变成「取消」，只停止后续链接，不打断正在跑的那一条 */
    private volatile boolean batchParsing;
    private volatile boolean batchCancel;
    private static final long PARSE_TIMEOUT_MS = 90000L;

    /** 真·检查更新：GitHub + Gitee 双源，取版本更高的那个 */
    private static final String UPDATE_REPO = "tang536/VSP-";
    private static final String GITEE_REPO = "tang-rongqiang/VSP";
    private static final String UPDATE_API =
            "https://api.github.com/repos/" + UPDATE_REPO + "/releases/latest";
    private static final String UPDATE_ATOM =
            "https://github.com/" + UPDATE_REPO + "/releases.atom";
    private static final String GITEE_API =
            "https://gitee.com/api/v5/repos/" + GITEE_REPO + "/releases/latest";
    // /releases/latest 会被桌面端 desktop-v* 标签占用；用列表接口自己挑第一个非桌面版本
    private static final String UPDATE_API_LIST =
            "https://api.github.com/repos/" + UPDATE_REPO + "/releases?per_page=10";
    // Gitee 列表按创建时间升序，取最高版本，per_page 放大一些避免新版被分页切掉
    private static final String GITEE_API_LIST =
            "https://gitee.com/api/v5/repos/" + GITEE_REPO + "/releases?per_page=100";
    /**
     * 手机版版本索引（随源码推到两个仓库，不受 Release 顺序影响）。
     * 桌面端发版用 desktop-v* 标签，会占据 /releases/latest，
     * 因此检查更新必须以这里的 version 为准，release 端点只作为补充。
     */
    private static final String GITHUB_INDEX =
            "https://raw.githubusercontent.com/" + UPDATE_REPO + "/main/apk/dist/latest.json";
    private static final String GITEE_INDEX =
            "https://gitee.com/" + GITEE_REPO + "/raw/main/apk/dist/latest.json";
    private static final String UPDATE_PAGE = "https://github.com/" + UPDATE_REPO + "/releases";
    private static final String GITEE_PAGE = "https://gitee.com/" + GITEE_REPO + "/releases";

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    /** 下载链路用的桌面 UA；网络视频预览也用它，保证和「下载能成」那条路一致 */
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String KIND_HLS = "hls";
    private static final String KIND_DASH = "dash";
    private static final String KIND_PROGRESSIVE = "progressive";

    private Python py;
    private volatile boolean pyReady = false;
    private volatile String lastTasksJson = "";
    private volatile int lastRunningCount;
    private boolean notifPermissionPrompted;
    private String lastFormatTaskSig = "";
    private volatile String downloadDir = "";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private ScheduledExecutorService taskPoller;

    private SharedPreferences prefs, recentPrefs, historyPrefs, syncPrefs;
    /** 历史 / 收藏 / 安全设置 / 同步元数据的进程内锁，跨同步线程与 UI 线程保护一致性。 */
    private final Object syncLock = new Object();
    private String pendingConfigExportJson = "";
    private String parseProxy = "";
    private String parseCookiePath = "";
    private TextView networkValue;
    private boolean darkMode = true;
    private boolean pinkTheme = false;
    /** 桌面图标：amber / pink / graphite，对应 manifest 里三个 activity-alias。 */
    private String appIconKey = "amber";
    /** 自定义图标（用于桌面快捷方式与应用内启动页）与自定义名称 */
    private Bitmap customIconBitmap;
    private String customAppName = "";
    private boolean suppressThemeSwitch = false;
    private int currentPage = PAGE_HOME;
    private Palette P;
    /** 软键盘弹起时隐藏底部标签，避免三个标签被顶到键盘上方。 */
    private boolean keyboardVisible;

    private View root, pageHome, pageMe, pageQueue, pageLocal, pageStorage, pageFiles, pageVideos, pageScan, pageBrowser, pageLan, pageLanDevice, pageSettings, pageAutomation;
    private View topBar, btnHistory, btnMore, btnSettings, btnLanRefresh, btnLanSettings, bottomTab, selectionBar, playerPanel;

    // 局域网互传与远控
    private LanCore lan;
    private LinearLayout lanFileList;
    private View lanFileBar, lanFileEmpty, lanControlPanel, lanDiscovery, lanFooter;
    private LinearLayout lanDeviceList;
    private ProgressBar lanLoading;
    private final Runnable hideLanLoading = () -> {
        if (lanLoading != null) lanLoading.setVisibility(View.GONE);
    };
    private Dialog lanDevicesDialog;
    private LinearLayout lanDialogList;
    private LanCore.Device lanConnecting;
    private android.widget.ProgressBar lanPairingBar, lanTransferBar;
    private TextView lanStatusText, lanBreadcrumbText;
    /** 页面内 5 秒提示条：连接结果不常驻在状态栏里。 */
    private TextView lanToastView;
    private final Runnable hideLanToastRunnable = this::hideLanToast;
    private TextView lanStreamFpsText, lanStreamFpsFullText;
    private TextView lanQualityTrigger, lanQualityTriggerFull;
    private TextView lanFpsTrigger, lanFpsTriggerFull;
    private TextView lanMonitorChip, lanMonitorChipFull;
    private TextView lanZoomChip, lanZoomChipFull;
    private float lanZoomLevel = 1f;
    private int lanMonitorCount = 1;
    private int lanMonitorIndex;
    private java.util.List<String> lanMonitorNames = new java.util.ArrayList<>();
    private PopupWindow lanQualityPopup;
    private PopupWindow lanFpsPopup;
    private ImageButton lanFullscreenButton;
    private ImageButton lanFullscreenExitButton;
    private ImageButton lanScreenshotButton, lanScreenshotButtonFull;
    private ImageButton lanMonitorQuick, lanMonitorFull;
    private ImageButton lanControlsHandle, lanControlsHandleFull;
    private int lanDefaultDisplayModeId = -1;
    private volatile String lanQuality = LanCore.QUALITY_HIGH;
    private volatile int lanFps = LanCore.FPS_120;
    private volatile int lanQualityGeneration;
    private boolean lanLocalDisconnect;
    private boolean lanFullscreenChanging;
    private String lanConnectedName;
    private DeviceGlyphView lanDeviceGlyph;
    private TextView lanDeviceName;
    private android.widget.ScrollView lanFileScroll;
    private android.widget.Button lanControlButton;
    private FrameLayout lanDeviceStage;
    private float lanLegacyDownX, lanLegacyDownY;
    private boolean lanLegacyMoved;
    private boolean lanTransferEnabled, lanRemoteEnabled, lanNotifyAvailable;
    private volatile boolean lanLegacyPeer;
    private final java.util.Set<String> lanKnownDeviceIds = new java.util.HashSet<>();
    private long lanFpsWindowStart;
    private int lanFpsFrames;
    private long lanFpsBytes;
    private RemoteScreenView lanScreen;
    private RemoteScreenView lanScreenFull;
    private FrameLayout lanFullscreenHost;
    private View lanDeviceRoot, lanDeviceHeader, lanControlOverlay, lanFullscreenOverlay;
    private TextView lanControlLoading;
    /** 手机输入法 → 电脑焦点框的桥接条（竖屏 / 全屏各一条） */
    private View lanTextBar, lanTextBarFull;
    private EditText lanTextInput, lanTextInputFull;
    private ImageButton lanKeyboardQuick, lanKeyboardFull;
    /** 远程桌面声音：与视频分开的连接，静音也只作用于这一路 */
    private LanAudioPlayer lanAudioPlayer;
    private boolean lanAudioMuted;
    private ImageButton lanAudioQuick, lanAudioFull;
    private int lanRootPadL, lanRootPadT, lanRootPadR, lanRootPadB;
    private boolean lanRootPaddingSaved;
    private boolean lanRootFitsSaved;
    private boolean lanRootFits;
    private boolean lanWindowPadSaved;
    private int lanWindowPadL, lanWindowPadT, lanWindowPadR, lanWindowPadB;
    private boolean lanTopBarSaved;
    private int lanTopBarVisibility;
    private int lanControlsHideToken;
    private volatile android.graphics.Bitmap lanScreenBitmap;
    private volatile android.graphics.Bitmap lanPreviousScreenBitmap;
    // 1080p 每帧分配 8MB 会触发高频 GC；改用 RGB_565 后约 4MB，仍保留 4 张位图轮换。
    private final java.util.ArrayList<android.graphics.Bitmap> lanDecodePool = new java.util.ArrayList<>();
    private int lanDecodePoolIndex;
    // 非全屏时画面只有几百像素宽，按视图尺寸抽点解码；全屏再回到原始 1080p。
    private int lanDecodeSample = 1;
    private byte[] lanLastFrameBytes;
    private volatile boolean lanFullscreen = false;
    private volatile LanCore.Device lanSelected;
    private final java.util.Stack<String> lanDirStack = new java.util.Stack<>();
    private volatile boolean lanControlling = false;
    private volatile boolean lanControlRequesting = false;
    private volatile int lanControlToken = 0;
    private volatile String lanControlCid;
    private String lanPendingControlCid;
    /** Android 17+ 本地网络权限只自动申请一次，用户点刷新时再重试 */
    private boolean lanNetPermissionAsked;
    private AlertDialog lanControlDialog;
    private boolean lanAwaitingAccessibility;
    private volatile LanCore.ScreenStream lanScreenStream;
    private volatile LanCore.ScreenH264Stream lanH264Stream;
    private volatile LanH264Player lanH264Player;
    private volatile boolean lanH264Mode;
    private volatile boolean lanReceivedFrame;
    private FrameLayout lanVideoHost, lanVideoHostFull;
    private TextureView lanVideo, lanVideoFull;
    private volatile Surface lanVideoSurface, lanVideoSurfaceFull;
    private int lanH264VideoWidth, lanH264VideoHeight;
    private final Object lanH264StatsLock = new Object();
    private long lanH264StatsStart;
    private int lanH264StatsFrames;
    private long lanH264StatsBytes;
    private Thread lanScreenThread;
    /** 远程声音独立线程与连接：视频流断线/切档不影响声音，声音失败也不影响画面 */
    private Thread lanAudioThread;
    private volatile LanCore.AudioStream lanAudioStream;
    // 上一帧还在等 UI 绘制时丢掉新帧，防止解码/位图在消息队列里堆积。
    private volatile boolean lanFramePostPending;
    // 手势事件单独排队：移动只保留最新坐标，点击/抬起按顺序发送，避免请求堆积。
    private final Object lanInputLock = new Object();
    private final java.util.ArrayDeque<JSONObject> lanInputQueue = new java.util.ArrayDeque<>();
    private float lanPendingMoveX, lanPendingMoveY;
    private boolean lanPendingMove;
    private volatile boolean lanInputRunning;
    private Thread lanInputThread;
    private volatile boolean lanInputErrorShown;
    // 首页
    private EditText urlInput;
    private View btnClearInput;
    private Button btnParse;
    private ProgressBar parseProgress;
    private TextView errorText, resultTitle, resultUploader, clipboardHint, parseBatchStatus;
    private TextView tabVideos, tabAudios, tabImages;
    private View resultMeta, tabs, formatHeader;
    private View actionRow;
    private TextView actionAudio, actionPlaylist, actionRecord, actionDanmaku, actionSubtitles;
    private TextView formatHint, formatMore, saveAllImages;
    private ImageView resultThumb;
    private RecyclerView formatList;
    private boolean formatExpanded;
    private String currentUrl = "", currentTab = "videos", currentThumb = "";
    private JSONObject parsedData;
    private List<JSONObject> currentFormats = new ArrayList<>();

    // 我的
    private ImageView avatar;
    private File avatarFile;
    private TextView dirPath, queueSummary, updateVersion, accentValue, appIconValue;
    private ImageView appIconPreview;
    private ProgressBar updateProgress;
    private Switch themeSwitch, silentSwitch, gallerySwitch;
    /** 一键静音：开启后 VSP 内所有播放器音量强制为 0，不受系统音量影响 */
    private boolean silentMode = false;
    private boolean suppressSilentSwitch = false;
    private boolean suppressGallerySwitch = false;
    /** 相册同步：单线程顺序复制，避免同时开多个大文件占满 IO */
    private final Object galleryLock = new Object();
    private final java.util.concurrent.ConcurrentLinkedQueue<String[]> galleryQueue =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Set<String> galleryQueued = Collections.synchronizedSet(new HashSet<>());
    private Thread galleryWorker;
    private boolean galleryPermRequested = false;
    private List<JSONObject> pendingLegacyGallery;
    private volatile boolean checkingUpdate = false;
    private String latestApkUrl = "", latestVersion = "", latestNotes = "", latestDate = "",
            latestSource = "github", latestSha256 = "";
    /** 同版本在 GitHub / Gitee 两端的下载地址，下载前并发测速选最快、失败自动切换 */
    private java.util.List<String> latestMirrors = new java.util.ArrayList<>();
    private long latestSize = 0L;
    private boolean repoEmpty = false;

    // 内置浏览器（沙箱 WebView + 实时资源嗅探）
    private android.webkit.WebView browserView;
    private EditText browserUrl;
    private ProgressBar browserProgress;
    private RecyclerView browserResList;
    private TextView browserResTitle, browserResEmpty, browserResFab;
    private View browserResFloat, browserResHeader, browserResHide, browserResClose;
    /** 当前网页嗅探到的媒体直链，去重保序 */
    private final List<BrowserResource> browserResources = new ArrayList<>();
    private BrowserResAdapter browserResAdapter;
    /** 浮窗是否被用户主动关闭；关闭后嗅探到新资源会重新弹出 */
    private boolean browserResDismissed = false;
    /** 本页已嗅探过的 URL，避免 shouldInterceptRequest 重复刷列表 */
    private final java.util.Set<String> browserSeen = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private volatile long browserNavToken = 0;
    /** 浏览器主页：主页按钮 / 新建窗口都回到这里 */
    private static final String BROWSER_HOME_URL = "https://www.bing.com";
    /** 多窗口：每个窗口一个独立 WebView，只有当前窗口挂在容器上 */
    private android.widget.FrameLayout browserViewHost;
    private android.widget.ImageButton browserNavBack, browserNavForward;
    private final java.util.List<BrowserWindow> browserWindows = new java.util.ArrayList<>();
    private int browserWindowIndex = 0;

    /** 一个浏览器窗口：历史属于 view 自己，title/url 给窗口列表展示 */
    private static final class BrowserWindow {
        final android.webkit.WebView view;
        String title = "";
        String url = "";
        BrowserWindow(android.webkit.WebView v) { view = v; }
    }

    /** 浏览网页时嗅探到的一条可下载媒体资源 */
    private static final class BrowserResource {
        final String url;
        final String name;
        final boolean video;
        BrowserResource(String url, String name, boolean video) {
            this.url = url; this.name = name; this.video = video;
        }
    }

    // 下载队列：同页展示「下载中」与「已完成」两段。
    // Adapter 必须常驻：每次轮询都 setAdapter(new ...) 会让 RecyclerView
    // 丢掉全部 ViewHolder，缩略图先变占位图再异步回来，队列就会一直闪。
    private RecyclerView downloadingList, taskList;
    private TaskAdapter downloadingAdapter, finishedAdapter;
    private TextView dlCount, dlClear, dlSelectAll, queueEmpty, queueActiveTitle, queueDoneTitle;

    // 订阅与定时下载（「我的」下的子页面，复用共享 Python 引擎的自动化状态）
    private View autoSubsPanel, autoSchedsPanel;
    private RecyclerView autoSubList, autoSchedList;
    private TextView autoSubsEmpty, autoSchedsEmpty, autoTabSubs, autoTabSched, autoCheck, autoCount;
    private AutoSubAdapter autoSubAdapter;
    private AutoSchedAdapter autoSchedAdapter;
    private List<Automation.Sub> autoSubs = new ArrayList<>();
    private List<Automation.Sched> autoScheds = new ArrayList<>();
    private int autoTab = 0;
    private boolean autoLoading, autoRefreshPending;
    private int autoPendingJobs = 0;

    // 本地 / 视频 / 扫描 / 文件
    private RecyclerView localGrid, videoGrid, filesList;
    /** 本地媒体搜索 / 分类状态：query 为空、type 为 -1 表示全部 */
    private EditText localSearch;
    private View localFilters;
    private View localGroups;
    private String localQuery = "";
    private int localType = -1;
    private int localGroup = LOCAL_GROUP_NONE;
    private MediaAdapter localAdapter, videoAdapter;
    private FileAdapter fileAdapter;
    private FormatAdapter formatAdapter;
    private View localEmpty;
    private TextView localSummary, localEmptyTitle, localEmptySub, videoEmpty, filesEmpty, filesTotal, filesManage;
    private LinearLayout filesRecent;
    private View filesRecentWrap;
    private TextView filesRecentClear;
    private TextView scanStatus, scanCount, scanScope, btnScanStart;
    private ProgressBar scanProgress, scanBtnProgress;
    private volatile boolean scanning = false;
    private List<MediaItem> localFiles = new ArrayList<>();
    private List<MediaItem> videoFiles = new ArrayList<>();
    private List<File> storageFiles = new ArrayList<>();
    // 存储
    private TextView stCount, stSize, stCache, stTrash, stRules;
    private ProgressBar clearCacheProgress, clearAllProgress;
    private TextView btnClearCache, btnClearAll;
    private String pendingM3uExport = "";

    // 观看层（视频 / 音频 / 图片共用：全屏、进度、倍速、音量）
    private VideoView playerVideo;
    /** 网络视频：ExoPlayer + PlayerView；本地 / content 视频仍走 VideoView */
    private PlayerView playerExo;
    private ExoPlayer exoPlayer;
    private boolean exoActive = false, exoPrepared = false;
    private String exoSource = "", exoKind = KIND_PROGRESSIVE, exoAudioUrl = "";
    private String previewPageUrl = "", previewFormatId = "";
    private boolean exoTriedDropAudio = false, exoTriedRefresh = false;
    private View playerAudio, playerHeader, playerStage, playerOverlay;
    private int playerType = TYPE_IMAGE;
    private ImageView playerImage, playerAudioCover, playerAudioToggle;
    private TextView playerAudioTitle, playerAudioTime, playerTime, playerDuration, btnSpeed,
            playerVolumeVal, playerTitle, playerKind, playerSub;
    /** 覆盖在标题省略号上的点击层（不是文字，避免出现两个「…」） */
    private View playerTitleMore;
    private SeekBar playerAudioSeek, playerVolume;
    // 图片模式的缩略图条与底部操作
    private View playerImgBar, playerSeekWrap, playerImgActions;
    private View playerCtrlRow, playerBottom;
    private ImageView playerOrient, playerDownload;
    private ImageView playerPip;
    /** 手势提示：亮度 / 音量 / 快进快退 */
    private TextView playerGestureHint;
    private static final int GESTURE_NONE = 0;
    private static final int GESTURE_SEEK = 1;
    private static final int GESTURE_BRIGHTNESS = 2;
    private static final int GESTURE_VOLUME = 3;
    private int stageGesture = GESTURE_NONE;
    private float stageGestureStartValue;
    private long stageGestureStartPosition;
    private long stageGestureLastSeekAt;
    private Runnable stageSingleTap;
    private long lastStageTapAt;
    /** 当前观看的是网络直链（浏览器 / 解析预览），可显示下载按钮 */
    private boolean watchCanDownload = false;
    // 视频预览态：时长 / 分辨率 + 全屏播放按钮；音量浮层（竖排）
    private View playerInlineBar, playerVolumePop;
    private TextView playerInlineMeta, playerFullBtn;
    /** 视频是否已进入完整播放器；视频现在一律直接进完整控制条，不再有竖屏预览态 */
    private boolean playerFull = false;
    private LinearLayout playerThumbs;
    /** 缩略图条当前对应的媒体列表：同一批图片/视频来回切换时直接复用，避免重建几十个 View */
    private List<MediaItem> watchThumbsFor;
    private HorizontalScrollView playerThumbsScroll;
    private View playerImgShare, playerImgInfo, playerImgDelete;
    /** 顶部标题栏（返回 + 文件名）当前是否可见，视频播放时跟随控制条一起自动隐藏 */
    private boolean headerShown = true;
    /** 观看层实际让开的状态栏 / 导航栏 / 刘海尺寸 */
    private int watchInsetTop, watchInsetBottom, watchInsetLeft, watchInsetRight;
    /** 当前观看所在的图片列表与下标（缩略图条、左右滑动切换用） */
    private List<MediaItem> watchSiblings;
    private int watchIndex = -1;
    /** 从「我的」头像进来的观看：底部换成更换头像 / 恢复默认 */
    private boolean watchingAvatar = false;
    private String watchSource = "", watchTitle = "";
    private boolean watchLocal = false;
    /** 字幕时间轴：自己解析后叠加显示，本地 VideoView 和网络 ExoPlayer 通用 */
    private List<SubtitleUtil.Cue> watchSubtitles = Collections.emptyList();
    private String watchSubtitleName = "";
    /** 同一路径字幕被用户手动关闭后，本次观看不再自动匹配 */
    private String autoSubtitleOffFor = "";
    private TextView playerSubtitleText;
    private ImageView playerSubtitleBtn;
    private TextView playerChaptersBtn, playerAudioTrackBtn;
    /** 当前视频的章节（[开始秒, 标题]）与可选音轨（[formatId, 标签]） */
    private List<String[]> watchChapters = Collections.emptyList();
    private List<String[]> watchAudioTracks = Collections.emptyList();
    private String watchAudioFormatId = "";
    private JSONObject watchFmtJson;
    /** 记录播放进度：按视频源分别保存“上次看到哪”和最近播放列表 */
    private SharedPreferences playbackPrefs;
    private long lastPlaybackSave = 0;
    /** ExoPlayer 本轮是否已经恢复过进度，避免 READY 回调重复 seek */
    private String exoResumeAppliedFor = "";
    private int pendingPlayerSeek = -1;
    private MediaPlayer audioPlayer, currentMp;
    private boolean audioPrepared = false, audioPlaying = false;
    private float playVolume = 1.0f;
    // 图片缩放（双指缩放 / 双击放大 / 放大后拖动）
    private final Matrix imageMatrix = new Matrix();
    private ScaleGestureDetector imageScaleDetector;
    private android.view.GestureDetector imageGestureDetector;
    private float imageScale = 1f, imageTx = 0f, imageTy = 0f;
    /**
     * 当前正在显示的图片位图。切图时先换上新图再释放旧图，
     * 否则连划十几张大图会一路吃满堆内存直接闪退。
     */
    private Bitmap watchImageBitmap;
    /** 当前主图是否由我们自己解码（可以安全 recycle）；网络图可能来自缓存，不能回收 */
    private boolean watchImageRecyclable;
    /** 切图序号：后台解码回来时若序号已变，说明用户又划走了，结果直接丢弃 */
    private int watchImageToken = 0;
    /** 跟手翻页用的相邻图：和主图并排，拖动时从侧边顶进来 */
    private ImageView watchSwipeImage;
    private Bitmap watchSwipeBitmap;
    private int watchSwipeIndex = -1;
    private int watchSwipeToken = 0;
    /** 相邻图预解码缓存：打开/落定后提前解好，拖动时直接贴图，避免等解码造成卡顿与黑闪 */
    private final android.util.SparseArray<Bitmap> swipeCache = new android.util.SparseArray<>();
    /** 视频/音频划到图片时，先把已经预解码好的那张塞进去，避免中间空一帧 */
    private Bitmap seedImageBitmap;
    private String seedImageSource;
    /**
     * 相邻图解码线程池。以前每次滑动都 new Thread：连划十下就是十个线程同时解 1600px 大图，
     * 峰值内存直接顶穿堆，这就是「划一会儿就闪退」的另一半原因。单线程串行最稳。
     */
    private final java.util.concurrent.ExecutorService swipePool =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "vsp-swipe-image");
                t.setDaemon(true);
                return t;
            });
    /** 已启动落定动画、但 endAction 还没执行的方向（0 = 无）。中途再按下要先把它结掉 */
    private int swipePending = 0;
    private boolean swipeLocked;
    private int swipeDirection = 0;
    private float swipeDownX = 0f, swipeDownY = 0f, swipeDx = 0f;
    /**
     * 本次手势已经判定为「竖向」：之后即使手指又左右晃，也不再翻页。
     * 没有这个闩，手指停在原地抖几像素就会被当成横滑，界面自己往左右挪。
     */
    private boolean swipeRejected;
    /** 松手时相邻图还没解出来：记下要前进的方向，等位图回来自动补这一格 */
    private int pendingAdvance = 0;
    /** 横滑位移的唯一存放处，单位 px；正=整张图向右移 */
    private float swipeOffset = 0f;
    /** 位移动画；只有它会改 swipeOffset，拖动时直接改，二者不会同时写 */
    private ValueAnimator swipeAnim = null;
    /** 手势速度追踪，用来判断甩出去还是弹回 */
    private android.view.VelocityTracker swipeVelocity = null;
    /** 横滑判定阈值（像素）。系统 touchSlop 只有 8dp，太小，手指轻抖就判成横滑 */
    private float swipeSlop = 0f;
    /** 视频 / 音频相册翻页用：整层跟手拖动 */
    private float stageDownX = 0f, stageDownY = 0f;
    private long stageDownTime = 0L;
    private boolean stageSwiping, stageCancel;
    private int stageDir = 0;
    /** 主图当前显示的是哪个文件。跟手翻页落定后用它判断「这张已经显示过了」，避免再解一次图造成闪烁 */
    private String watchImageSource = "";
    private static final float[] SPEEDS = {0.5f, 1.0f, 1.25f, 1.5f, 2.0f};
    private int speedIndex = 1;
    /** 音频焦点临时压低（导航播报等），与一键静音独立叠加 */
    private boolean focusDucked = false;

    // 播放队列（视频 / 音频）：解析合集、频道、播放列表与本地扫描结果共用
    private static final int QUEUE_ORDER = 0, QUEUE_LOOP_ALL = 1, QUEUE_LOOP_ONE = 2;
    private int queueMode = QUEUE_ORDER;

    private static final class PlayQueueItem {
        String source;
        String title;
        String pageUrl;
        String formatId;
        int type;
        boolean local;
        boolean unresolved;
        JSONObject fmt;
        List<MediaItem> siblings;
        int siblingIndex = -1;

        PlayQueueItem(String source, String title, int type, boolean local) {
            this.source = source == null ? "" : source;
            this.title = title == null ? "" : title;
            this.type = type;
            this.local = local;
        }
    }

    private final List<PlayQueueItem> playQueue = new ArrayList<>();
    private int playQueueIndex = -1;
    private int queueResolveToken = 0;
    private boolean keepQueueOnOpen = false;

    // 睡眠定时
    private static final int REQ_SLEEP_ALARM = 2201;
    private boolean sleepTimerActive = false;
    private long sleepTimerEndAt = 0L;
    private boolean sleepStopAfterCurrent = false;
    private ImageButton playerQueueBtn, playerSleepBtn;

    // 字幕延迟 / 样式（持久化到 prefs，后续跨端同步复用同一组 key）
    private int subtitleDelayMs = 0;
    private float subtitleFontScale = 1f;
    private boolean subtitleStroke = true;
    private boolean subtitleBg = true;
    private int subtitleBottomPct = 46;

    // 多选
    private boolean selectionMode = false;
    private int selectionOwner = -1;
    private final Set<String> selectedIds = new HashSet<>();
    private List<JSONObject> activeTasks = new ArrayList<>();
    private List<JSONObject> finishedTasks = new ArrayList<>();
    /** 已完成任务对应文件是否还在；文件被移走后要立刻把条目置灰 */
    private volatile String lastTaskFileSig = "";
    private TextView selCount;

    private final Map<String, Bitmap> thumbCache = new LinkedHashMap<>();
    /** 缩略图长边上限（像素）：46dp 的格子用 360 已经很清，再大纯粹是浪费内存和磁盘 */
    private static final int THUMB_PX = 360;
    /** 写盘计数，每 32 张检查一次缓存总量 */
    private int thumbWriteCount = 0;
    /**
     * 缩略图解码线程池。以前每张缩略图各开一个线程，进一次缩略图条能瞬间起上百个线程，
     * 解码又都是大图，内存和 CPU 一起炸；固定两个线程排队做，稳得多。
     */
    private final java.util.concurrent.ExecutorService thumbPool =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private AlertDialog historyDialog;

    // 全屏
    private FrameLayout fullscreenHost;
    private boolean fullscreen = false;

    // 更新下载
    // 正在下载 / 安装更新：期间不允许重复触发检查更新与下载
    private Dialog updateDialog;
    private int updateDialogMode = -1;
    private TextView updateDialogTitle, updateDialogSubtitle, updateDialogNotes,
            updateDialogPercent, updateDialogLine, updateDialogError, updateDialogBrowser;
    private View updateDialogNotesWrap, updateDialogProgressWrap;
    private LinearLayout updateDialogActionsAvailable, updateDialogActionsProgress,
            updateDialogActionsDone, updateDialogActionsFailed;
    private ProgressBar updateDialogBar;
    private boolean updatePolling = false;
    private boolean updateResumeTried = false;
    private final Runnable updatePollTick = new Runnable() {
        @Override
        public void run() {
            pollUpdateProgress();
        }
    };

    /** 控制条 3 秒无操作自动收起（顶部标题栏与返回键一起收，不挡画面） */
    private final Runnable hideOverlay = () -> hidePlayerOverlay();

    private final Runnable sleepTimerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!sleepTimerActive) return;
            long left = sleepTimerEndAt - System.currentTimeMillis();
            if (left <= 0) {
                onSleepTimerExpired();
            } else {
                ui.postDelayed(this, Math.min(left, 1000L));
            }
        }
    };

    /** 系统媒体入口（通知栏 / 锁屏 / 耳机 / 蓝牙）回到 Activity 主线程执行 */
    private final PlaybackService.Controller playbackController = new PlaybackService.Controller() {
        @Override
        public void onMediaPlay() {
            if (playerPanel == null || playerPanel.getVisibility() != View.VISIBLE
                    || playerType == TYPE_IMAGE) return;
            resumePlaybackFromControl();
        }

        @Override
        public void onMediaPause() {
            if (playerPanel == null || playerType == TYPE_IMAGE) return;
            pausePlaybackForFocus();
        }

        @Override
        public void onMediaToggle() {
            if (playerPanel == null || playerType == TYPE_IMAGE) return;
            togglePlay();
            showPlayerOverlay();
        }

        @Override
        public void onMediaPrevious() {
            stepPlayQueue(-1, true);
        }

        @Override
        public void onMediaNext() {
            stepPlayQueue(1, true);
        }

        @Override
        public void onMediaSeek(long positionMs) {
            seekPlaybackTo(positionMs);
        }

        @Override
        public void onMediaStop() {
            if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
                exitWatch();
            } else {
                stopPlayer();
            }
        }

        @Override
        public void onAudioFocusDuck(boolean duck) {
            setFocusDucked(duck);
        }

        @Override
        public void onAudioFocusPause() {
            pausePlaybackForFocus();
        }

        @Override
        public void onAudioFocusResume() {
            resumePlaybackForFocus();
        }

        @Override
        public void onSleepTimerExpired() {
            MainActivity.this.onSleepTimerExpired();
        }
    };

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            int pos = 0, dur = 0;
            try {
                if (playerType == TYPE_VIDEO && exoActive && exoPlayer != null) {
                    pos = (int) Math.max(0, exoPlayer.getCurrentPosition());
                    long d = exoPlayer.getDuration();
                    dur = (d == C.TIME_UNSET || d < 0) ? 0 : (int) d;
                } else {
                    MediaPlayer mp = currentMp;
                    if (mp == null) return;
                    pos = mp.getCurrentPosition();
                    dur = mp.getDuration();
                }
                if (dur > 0) {
                    playerAudioSeek.setMax(dur);
                    playerAudioSeek.setProgress(pos);
                    playerTime.setText(fmtTime(pos));
                    playerDuration.setText(fmtTime(dur));
                }
            } catch (Throwable ignored) {
            }
            updateSubtitleText(pos);
            if (playerType != TYPE_IMAGE && watchSource != null && !watchSource.isEmpty()) {
                PlaybackService.updateProgress(pos, dur);
                long now = System.currentTimeMillis();
                if (now - lastPlaybackSave >= 5000) {
                    lastPlaybackSave = now;
                    savePlaybackPosition(watchSource, pos, dur, watchTitle, playerType, watchLocal);
                }
            }
            ui.postDelayed(this, 500);
        }
    };

    /** ExoPlayer 18 秒还没 READY 就当失败：部分 CDN 会一直连但不出数据 */
    private final Runnable exoLoadTimeout = () -> {
        if (exoActive && !exoPrepared) {
            handleExoFailure("加载超时（18 秒）");
        }
    };

    private final Player.Listener exoListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (!exoActive || playerExo == null) return;
            if (state == Player.STATE_READY) {
                exoPrepared = true;
                ui.removeCallbacks(exoLoadTimeout);
                applyPlaybackSettings(null);
                if (pendingPlayerSeek >= 0) {
                    try {
                        exoPlayer.seekTo(pendingPlayerSeek);
                    } catch (Throwable ignored) {
                    }
                    pendingPlayerSeek = -1;
                } else if (!exoSource.equals(exoResumeAppliedFor)) {
                    exoResumeAppliedFor = exoSource;
                    try {
                        long d = exoPlayer.getDuration();
                        long saved = loadPlaybackPosition(exoSource);
                        if (saved > 5000 && d > 0 && saved < d - 5000) {
                            exoPlayer.seekTo(saved);
                            Toast.makeText(MainActivity.this,
                                    "已从上次位置继续播放 · " + fmtTime((int) saved),
                                    Toast.LENGTH_SHORT).show();
                        } else if (saved > 0 && d > 0) {
                            playbackPrefs.edit().remove("pos_" + hashKey(exoSource)).apply();
                            removeProgressMetaEntry(exoSource);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                playerAudioToggle.setImageResource(R.drawable.ic_pause);
                updateVideoInlineMeta(null, exoSource, false);
                updateSubtitleText(currentPlaybackPosition());
                ui.removeCallbacks(progressTick);
                ui.post(progressTick);
            } else if (state == Player.STATE_ENDED) {
                playerAudioToggle.setImageResource(R.drawable.ic_resume);
                ui.removeCallbacks(progressTick);
                savePlaybackPosition(exoSource, 0, 0, watchTitle, playerType, watchLocal);
                renderRecentPlayedRow();
                // 不在 Player 回调里直接释放 ExoPlayer，交给主线程队列处理
                final String endedSource = exoSource;
                ui.post(() -> handlePlaybackCompleted(endedSource));
            }
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            if (!exoActive) return;
            playerAudioToggle.setImageResource(isPlaying
                    ? R.drawable.ic_pause : R.drawable.ic_resume);
            syncPlaybackService();
        }

        @Override
        public void onVideoSizeChanged(VideoSize videoSize) {
            if (exoActive && exoPrepared) updateVideoInlineMeta(null, exoSource, false);
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            if (!exoActive) return;
            String code = error == null ? "未知错误"
                    : "ExoPlayer 错误 " + error.errorCode;
            String msg = error == null || error.getMessage() == null
                    ? "" : error.getMessage();
            if (msg.length() > 180) msg = msg.substring(0, 180) + "…";
            handleExoFailure(code + (msg.isEmpty() ? "" : " · " + msg));
        }
    };

    /** 深色 / 浅色两套调色板；布局里的 android:tag 决定控件取哪一档颜色。 */
    static class Palette {
        int bg, card, text, dim, accent, accent2, accentInk, accentLine, onAccent, input, soft, divider, icon, danger, errorBg, errorText;

        static Palette dark() {
            return dark(false);
        }

        static Palette dark(boolean pink) {
            Palette p = new Palette();
            p.bg = Color.parseColor("#131311");
            p.card = Color.parseColor("#1c1c19");
            p.text = Color.parseColor("#f3f1e8");
            p.dim = Color.parseColor("#a09e94");
            p.accent = Color.parseColor("#ffc400");
            p.accent2 = Color.parseColor("#ffc400");
            p.accentInk = Color.parseColor("#ffd54d");
            p.accentLine = Color.parseColor("#4a4222");
            p.onAccent = Color.parseColor("#1d1b13");
            p.input = Color.parseColor("#232320");
            p.soft = Color.parseColor("#2b281f");
            p.divider = Color.parseColor("#2f2e29");
            p.icon = Color.parseColor("#b5b3a8");
            p.danger = Color.parseColor("#ff7b88");
            p.errorBg = Color.parseColor("#33ff6172");
            p.errorText = Color.parseColor("#ffb3bc");
            if (pink) {
                p.accent = Color.parseColor("#ff6fa5");
                p.accent2 = Color.parseColor("#ff6fa5");
                p.accentInk = Color.parseColor("#ffa9c8");
                p.accentLine = Color.parseColor("#5a2c3e");
                p.onAccent = Color.parseColor("#2b0a17");
                p.soft = Color.parseColor("#3a1f2a");
            }
            return p;
        }

        static Palette light() {
            return light(false);
        }

        static Palette light(boolean pink) {
            Palette p = new Palette();
            p.bg = Color.parseColor("#f7f7f8");
            p.card = Color.parseColor("#ffffff");
            p.text = Color.parseColor("#1c1c1a");
            p.dim = Color.parseColor("#75756f");
            p.accent = Color.parseColor("#ffc400");
            p.accent2 = Color.parseColor("#ffc400");
            p.accentInk = Color.parseColor("#7a5600");
            p.accentLine = Color.parseColor("#ecda9b");
            p.onAccent = Color.parseColor("#1d1b13");
            p.input = Color.parseColor("#f1f1ee");
            p.soft = Color.parseColor("#fff3c4");
            p.divider = Color.parseColor("#e6e5e0");
            p.icon = Color.parseColor("#5f5f5b");
            p.danger = Color.parseColor("#d92d45");
            p.errorBg = Color.parseColor("#1ed92d45");
            p.errorText = Color.parseColor("#b42336");
            if (pink) {
                p.accent = Color.parseColor("#ff6fa5");
                p.accent2 = Color.parseColor("#ff6fa5");
                p.accentInk = Color.parseColor("#a81d53");
                p.accentLine = Color.parseColor("#f5c6d8");
                p.onAccent = Color.parseColor("#2b0a17");
                p.soft = Color.parseColor("#ffe7f0");
            }
            return p;
        }
    }

    /** 本地媒体条目：source 可能是文件路径、SAF content:// 或 MediaStore content:// */
    private static class MediaItem {
        final String source;
        final String name;
        final long size;
        final long time;
        final int type;
        final long id;
        final long duration;
        String title = "", artist = "", album = "", folder = "", coverPath = "";
        long albumId = -1;

        MediaItem(String source, String name, long size, long time) {
            this(source, name, size, time, guessType(name), -1, 0);
        }

        MediaItem(String source, String name, long size, long time, int type, long id, long duration) {
            this.source = source;
            this.name = name == null ? "" : name;
            this.size = size;
            this.time = time;
            this.type = type;
            this.id = id;
            this.duration = duration;
            this.folder = folderFromSource(source);
        }

        String displayTitle() {
            String t = title == null ? "" : title.trim();
            if (!t.isEmpty()) return t;
            String n = name == null ? "" : name;
            int dot = n.lastIndexOf('.');
            return dot > 0 ? n.substring(0, dot) : n;
        }

        String metaLine() {
            StringBuilder sb = new StringBuilder();
            if (artist != null && !artist.trim().isEmpty()) sb.append(artist.trim());
            if (album != null && !album.trim().isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(album.trim());
            }
            if (sb.length() == 0 && folder != null && !folder.trim().isEmpty()) {
                sb.append(folderLabel(folder));
            }
            return sb.toString();
        }
    }

    private static String folderFromSource(String source) {
        if (source == null || source.isEmpty()) return "";
        if (source.startsWith("content://")) return "";
        try {
            File parent = new File(source).getParentFile();
            return parent == null ? "" : parent.getAbsolutePath();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String folderLabel(String folder) {
        String s = folder == null ? "" : folder.trim().replace('\\', '/');
        if (s.startsWith("primary:")) s = s.substring("primary:".length());
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.isEmpty()) return "其他";
        int last = s.lastIndexOf('/');
        if (last < 0) return s;
        String tail = s.substring(last + 1);
        int prev = s.lastIndexOf('/', last - 1);
        String parent = prev >= 0 ? s.substring(prev + 1, last) : s.substring(0, last);
        // 常见根目录前缀太长时只保留末两级，避免标题栏被整条路径撑爆
        return parent.isEmpty() ? tail : parent + "/" + tail;
    }

    private static String cleanMetaTag(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.isEmpty() || "<unknown>".equalsIgnoreCase(t) || "unknown".equalsIgnoreCase(t)) return "";
        return t;
    }

    private static String folderFromDocumentId(String docId) {
        String s = docId == null ? "" : docId;
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    @Override
    @androidx.media3.common.util.UnstableApi
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        // Android 13+ 走 OnBackInvoked 通路；targetSdk 37 上 onBackPressed 已不再被调用，
        // 不注册回调的话按返回键会由系统直接结束 Activity（观看层、文件页都退不回去）。
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBackPressed);
        }
        pendingIntent = getIntent();
        try {
            prefs = getSharedPreferences(PREF, MODE_PRIVATE);
            recentPrefs = getSharedPreferences(RECENT_KEY, MODE_PRIVATE);
            historyPrefs = getSharedPreferences(HISTORY_KEY, MODE_PRIVATE);
            syncPrefs = getSharedPreferences(SYNC_KEY, MODE_PRIVATE);
            playbackPrefs = getSharedPreferences("vsp_playback", MODE_PRIVATE);
            migrateHistoryIfNeeded();
            ensureSyncBaselineHash();
            darkMode = prefs.getBoolean("dark_mode", false);
            pinkTheme = "pink".equals(prefs.getString("accent_theme", "amber"));
            appIconKey = prefs.getString("app_icon", "amber");
            customAppName = prefs.getString("custom_app_name", "");
            customIconBitmap = loadCustomIcon();
            installLauncherShortcuts();
            silentMode = prefs.getBoolean("silent_mode", false);
            queueMode = playbackPrefs.getInt("queue_mode", QUEUE_ORDER);
            subtitleDelayMs = clampInt(prefs.getInt("subtitle_delay_ms", 0), -30000, 30000);
            subtitleFontScale = clampFloat(prefs.getFloat("subtitle_font_scale", 1f), 0.7f, 1.8f);
            subtitleStroke = prefs.getBoolean("subtitle_stroke", true);
            subtitleBg = prefs.getBoolean("subtitle_bg", true);
            subtitleBottomPct = clampInt(prefs.getInt("subtitle_bottom_pct", 46), 0, 100);
            parseProxy = SecretPrefs.loadProxy(prefs, this);
            parseCookiePath = prefs.getString("parse_cookie", "");
            P = darkMode ? Palette.dark(pinkTheme) : Palette.light(pinkTheme);
            // 启动时清一次缩略图缓存：旧版本按 1000px 存过一批，堆到几十上百 MB
            new Thread(this::trimThumbDir, "vsp-trim-thumbs").start();
            avatarFile = new File(getFilesDir(), "avatar.png");

            setContentView(R.layout.activity_main);
            root = findViewById(R.id.root);
            setupKeyboardWatcher();
            FrameLayout content = findViewById(R.id.content);
            pageHome = getLayoutInflater().inflate(R.layout.page_home, content, false);
            pageMe = getLayoutInflater().inflate(R.layout.page_me, content, false);
            pageQueue = getLayoutInflater().inflate(R.layout.page_queue, content, false);
            pageLocal = getLayoutInflater().inflate(R.layout.page_local, content, false);
            pageStorage = getLayoutInflater().inflate(R.layout.page_storage, content, false);
            pageFiles = getLayoutInflater().inflate(R.layout.page_files, content, false);
            pageVideos = getLayoutInflater().inflate(R.layout.page_videos, content, false);
            pageScan = getLayoutInflater().inflate(R.layout.page_scan, content, false);
            pageBrowser = getLayoutInflater().inflate(R.layout.page_browser, content, false);
            pageLan = getLayoutInflater().inflate(R.layout.page_lan, content, false);
            pageLanDevice = getLayoutInflater().inflate(R.layout.page_lan_device, content, false);
            pageSettings = getLayoutInflater().inflate(R.layout.page_settings, content, false);
            pageAutomation = getLayoutInflater().inflate(R.layout.page_automation, content, false);
            content.addView(pageHome);
            content.addView(pageMe);
            content.addView(pageQueue);
            content.addView(pageLocal);
            content.addView(pageStorage);
            content.addView(pageFiles);
            content.addView(pageVideos);
            content.addView(pageScan);
            content.addView(pageBrowser);
            content.addView(pageLan);
            content.addView(pageLanDevice);
            content.addView(pageSettings);
            content.addView(pageAutomation);
            topBar = findViewById(R.id.top_bar);
            btnHistory = findViewById(R.id.btn_history);
            btnMore = findViewById(R.id.btn_more);
            btnSettings = findViewById(R.id.btn_settings);
            btnLanRefresh = findViewById(R.id.btn_lan_refresh);
            btnLanSettings = findViewById(R.id.btn_lan_settings);
            bottomTab = findViewById(R.id.bottom_tab);
            selectionBar = findViewById(R.id.selection_bar);

            // 播放器只 inflate 一次，按需挂载到当前页面的 slot
            playerPanel = getLayoutInflater().inflate(R.layout.player_panel, content, false);

            bindHome();
            bindMe();
            bindAutomation();
            bindQueue();
            bindLocal();
            bindVideos();
            bindScan();
            bindFiles();
            bindStorage();
            bindBrowser();
            bindLan();
            bindPlayer();
            bindGlobal();
            PlaybackService.bindController(playbackController);

            applyTheme();
            switchPage(PAGE_HOME);
            loadAvatar();
            refreshStorage();
            // 恢复上次的扫描结果与解析结果，退出重开 / 覆盖升级后不用重新扫、重新解析
            loadScanCache();
            loadLastParse();
            resumePendingUpdate();
            showSplash(savedInstanceState);

            new Thread(() -> {
                try {
                    if (!EngineRuntime.ensureStarted(getApplicationContext())) {
                        String err = EngineRuntime.getInitError();
                        throw new RuntimeException(err.isEmpty() ? "Python 引擎初始化失败" : err);
                    }
                    py = Python.getInstance();
                    // 老版本可能把任务表写进公共下载目录；Python 在分区存储下删不掉，
                    // 这里用 MediaStore 再清一次（只删引擎自己的两个内部文件）。
                    cleanupLegacyEngineFiles();
                    downloadDir = EngineRuntime.getSaveDir();
                    // 后台把预览转发服务先拉起来，别等用户点预览时在 UI 线程里启动
                    try {
                        py.getModule("vsp").callAttr("warm_proxy");
                    } catch (Throwable ignored) {
                    }
                    pyReady = true;
                    syncPostprocessOptions();
                    // 到期任务补跑 + 安排下一次闹钟（与闹钟 / 前台服务共用同一个引擎入口）
                    Automation.onEngineReady(getApplicationContext());
                    startTaskPolling();
                    ui.post(this::refreshStorage);
                    ui.post(this::consumePendingIntent);
                    ui.post(this::refreshAutomation);
                    if (pendingReparse) {
                        pendingReparse = false;
                        ui.post(this::doParse);
                    }
                } catch (Throwable t) {
                    ui.post(() -> Toast.makeText(this, "Python 初始化失败: " + t.getMessage(), Toast.LENGTH_LONG).show());
                }
            }, "vsp-python-init").start();
        } catch (Throwable t) {
            Log.e("VSP", "启动失败", t);
            String msg = t.toString();
            if (t.getCause() != null) msg += "\nCause: " + t.getCause();
            Toast.makeText(this, "启动失败: " + msg, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        pendingIntent = intent;
        if (pyReady) ui.post(this::consumePendingIntent);
    }

    /** 系统分享 / 浏览器打开：链接直接解析，媒体文件复制到下载目录后打开。 */
    private void consumePendingIntent() {
        Intent intent = pendingIntent;
        if (intent == null) return;
        pendingIntent = null;
        String action = intent.getAction();
        // 桌面图标长按快捷方式：解析剪贴板 / 直达下载队列
        if ("com.vsp.app.action.SHORTCUT_CLIPBOARD".equals(action)) {
            parseClipboardShortcut();
            return;
        }
        if ("com.vsp.app.action.SHORTCUT_QUEUE".equals(action)) {
            switchPage(PAGE_QUEUE);
            return;
        }
        // 下载完成通知点按回来：直接落到下载队列，而不是停在解析页。
        if (intent.getBooleanExtra(DownloadService.EXTRA_OPEN_QUEUE, false)) {
            switchPage(PAGE_QUEUE);
            return;
        }
        if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            String type = intent.getType();
            // 文本分享优先：部分应用会把链接塞进 ClipData，EXTRA_TEXT 反而是空的。
            if (type == null || type.startsWith("text/")) {
                if (sharedTextToParse(intent)) return;
            }
            List<Uri> streams = sharedStreamUris(intent);
            if (!streams.isEmpty() && (type == null || "*/*".equals(type) || isMediaMime(type))) {
                importSharedMedia(streams, type);
                return;
            }
            if (type == null || !type.startsWith("text/")) {
                if (sharedTextToParse(intent)) return;
            }
            Toast.makeText(this, "暂不支持的分享内容", Toast.LENGTH_SHORT).show();
        } else if (Intent.ACTION_VIEW.equals(action)) {
            Uri data = intent.getData();
            if (data != null && ("http".equals(data.getScheme()) || "https".equals(data.getScheme()))) {
                switchPage(PAGE_HOME);
                urlInput.setText(data.toString());
                doParse();
            }
        }
    }

    /** 注册桌面图标长按快捷方式（Android 7.1+），不新增界面按钮。 */
    private void installLauncherShortcuts() {
        if (Build.VERSION.SDK_INT < 25) return;
        try {
            ShortcutManager sm = (ShortcutManager) getSystemService(SHORTCUT_SERVICE);
            if (sm == null) return;
            int icon = iconRes(appIconKey);
            Intent clip = new Intent(this, MainActivity.class)
                    .setAction("com.vsp.app.action.SHORTCUT_CLIPBOARD");
            Intent queue = new Intent(this, MainActivity.class)
                    .setAction("com.vsp.app.action.SHORTCUT_QUEUE");
            java.util.List<ShortcutInfo> list = new java.util.ArrayList<>();
            list.add(new ShortcutInfo.Builder(this, "vsp_shortcut_clipboard")
                    .setShortLabel("解析剪贴板")
                    .setLongLabel("解析剪贴板里的视频链接")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, icon))
                    .setIntent(clip)
                    .build());
            list.add(new ShortcutInfo.Builder(this, "vsp_shortcut_queue")
                    .setShortLabel("下载队列")
                    .setLongLabel("打开下载队列")
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, icon))
                    .setIntent(queue)
                    .build());
            sm.setDynamicShortcuts(list);
        } catch (Throwable ignored) {
        }
    }

    /** 读取剪贴板里的所有文本并提取链接，命中后直接进入解析。 */
    private void parseClipboardShortcut() {
        StringBuilder sb = new StringBuilder();
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        CharSequence text = clip.getItemAt(i).coerceToText(this);
                        if (text == null || text.length() == 0) continue;
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(text);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        List<String> urls = collectHttpUrls(sb.toString());
        switchPage(PAGE_HOME);
        if (urls.isEmpty()) {
            if (urlInput != null && urlInput.getText().toString().trim().isEmpty()) checkClipboardLink();
            Toast.makeText(this, "剪贴板里没有可解析的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder input = new StringBuilder();
        for (int i = 0; i < urls.size(); i++) {
            if (i > 0) input.append('\n');
            input.append(urls.get(i));
        }
        urlInput.setText(input.toString());
        doParse();
    }

    /** 从分享文本里提取一条或多条链接并进入解析页；没有链接返回 false。 */
    private boolean sharedTextToParse(Intent intent) {
        String text = sharedText(intent);
        List<String> urls = collectHttpUrls(text);
        if (urls.isEmpty()) return false;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < urls.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(urls.get(i));
        }
        switchPage(PAGE_HOME);
        urlInput.setText(sb.toString());
        doParse();
        return true;
    }

    /**
     * 分享的正文可能只在 EXTRA_TEXT，也可能被放进 ClipData。
     * 这里把两处都收进来，避免「分享到 VSP」偶尔提示不支持。
     */
    private String sharedText(Intent intent) {
        StringBuilder sb = new StringBuilder();
        CharSequence direct = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (direct != null && direct.length() > 0) sb.append(direct);
        // 有的分享面板 EXTRA_TEXT 只放标题/半段正文，真正的链接在 ClipData 里；
        // 两处都收进来，collectHttpUrls 会去重，不会重复解析同一条链接。
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                CharSequence text;
                try {
                    text = clip.getItemAt(i).coerceToText(this);
                } catch (Throwable t) {
                    continue;
                }
                if (text == null || text.length() == 0) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(text);
            }
        }
        return sb.toString();
    }

    /** ACTION_SEND 的单个附件和 ACTION_SEND_MULTIPLE 的多个附件都转成 Uri 列表。 */
    private List<Uri> sharedStreamUris(Intent intent) {
        List<Uri> out = new ArrayList<>();
        boolean multiple = Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction());
        if (multiple) {
            try {
                ArrayList<Uri> list;
                if (Build.VERSION.SDK_INT >= 33)
                    list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
                else
                    list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null) {
                    for (Uri uri : list) if (uri != null && !out.contains(uri)) out.add(uri);
                }
            } catch (Throwable ignored) {
            }
            if (out.isEmpty()) {
                // 少数第三方分享面板把附件塞成 String[] 而不是 Parcelable[]。
                try {
                    String[] strings = intent.getStringArrayExtra(Intent.EXTRA_STREAM);
                    if (strings != null) {
                        for (String s : strings) {
                            Uri uri = s == null ? null : Uri.parse(s);
                            if (uri != null && !out.contains(uri)) out.add(uri);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } else {
            try {
                Uri uri;
                if (Build.VERSION.SDK_INT >= 33)
                    uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
                else
                    uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (uri != null) out.add(uri);
            } catch (Throwable ignored) {
            }
            if (out.isEmpty()) {
                try {
                    String s = intent.getStringExtra(Intent.EXTRA_STREAM);
                    if (s != null) out.add(Uri.parse(s));
                } catch (Throwable ignored) {
                }
            }
        }
        // 有的分享面板 EXTRA_STREAM 只带第一个附件，其余在 ClipData；合并去重。
        try {
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null && !out.contains(uri)) out.add(uri);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private boolean isMediaMime(String mime) {
        return mime != null && (mime.startsWith("image/")
                || mime.startsWith("video/") || mime.startsWith("audio/"));
    }

    private int mediaTypeOf(String mime) {
        if (mime == null) return TYPE_VIDEO;
        if (mime.startsWith("image/")) return TYPE_IMAGE;
        if (mime.startsWith("audio/")) return TYPE_AUDIO;
        return TYPE_VIDEO;
    }

    /** 分享进来的媒体先落到下载目录，再交给播放器；多选同类型时可以直接左右滑。 */
    private void importSharedMedia(List<Uri> uris, String fallbackType) {
        if (uris == null || uris.isEmpty()) return;
        Toast.makeText(this, uris.size() > 1 ? "正在导入 " + uris.size() + " 个文件…" : "正在导入…",
                Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<SharedMedia> imported = new ArrayList<>();
            int failed = 0;
            for (Uri uri : uris) {
                String mime = null;
                try {
                    mime = getContentResolver().getType(uri);
                } catch (Throwable ignored) {
                }
                if (!isMediaMime(mime)) mime = fallbackType;
                if (!isMediaMime(mime)) {
                    failed++;
                    continue;
                }
                File file = copySharedMedia(uri, mime);
                if (file != null) imported.add(new SharedMedia(file, mediaTypeOf(mime)));
                else failed++;
            }
            final int failedCount = failed;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (imported.isEmpty()) {
                    Toast.makeText(this, "导入失败：无法读取分享的文件", Toast.LENGTH_SHORT).show();
                    return;
                }
                SharedMedia first = imported.get(0);
                List<MediaItem> siblings = new ArrayList<>();
                for (SharedMedia item : imported) {
                    if (item.type != first.type) continue;
                    siblings.add(new MediaItem(item.file.getAbsolutePath(), item.file.getName(),
                            item.file.length(), item.file.lastModified(), item.type, -1, 0));
                }
                int index = 0;
                openPlayer(first.file.getAbsolutePath(), first.type, first.file.getName(), true,
                        siblings.size() > 1 ? siblings : null, siblings.size() > 1 ? index : -1);
                String msg = imported.size() == 1
                        ? "已导入：" + first.file.getName()
                        : "已导入 " + imported.size() + " 个文件";
                if (failedCount > 0) msg += "，" + failedCount + " 个失败";
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
            });
        }, "vsp-share-import").start();
    }

    /** 只负责复制文件，不弹 Toast、不打开播放器，方便批量导入和后台线程调用。 */
    private File copySharedMedia(Uri uri, String mime) {
        File dest = null;
        boolean copied = false;
        try {
            String name = null;
            android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
                c.close();
            }
            if (name == null || name.isEmpty()) {
                String ext = mime.startsWith("image/") ? ".jpg"
                        : mime.startsWith("audio/") ? ".m4a" : ".mp4";
                name = "share-" + System.currentTimeMillis() + ext;
            }
            File dir = mediaOutputDir();
            dest = uniqueMediaFile(dir, new File(name).getName());
            try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                 java.io.OutputStream out = new java.io.FileOutputStream(dest)) {
                if (in == null) return null;
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            copied = true;
            return dest;
        } catch (Throwable t) {
            return null;
        } finally {
            // 复制中断（源文件被撤权 / 分享方提前退出）时别留下 0 字节的空壳文件。
            if (!copied && dest != null) {
                try {
                    dest.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 同名文件不覆盖已有下载，自动追加 (2)、(3)… */
    private File uniqueMediaFile(File dir, String name) {
        File dest = new File(dir, name);
        if (!dest.exists()) return dest;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            File f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis() + ext);
    }

    private static final class SharedMedia {
        final File file;
        final int type;

        SharedMedia(File file, int type) {
            this.file = file;
            this.type = type;
        }
    }

    // ---------------- 开场动画 ----------------

    /**
     * 本进程有没有播过开场：只在冷启动第一屏播。
     * 从后台切回来（Activity 只是 onResume）不会重进 onCreate，自然不会重播；
     * 被系统回收后再进来算一次全新冷启动，播一次也符合系统 App 的习惯。
     */
    private static boolean splashDone = false;

    /**
     * 仿系统 App 的开场：图标占 C 位、名称在下面，图标先淡入并轻微放大，
     * 名称稍后跟上，停一拍再整层淡出。全程约 1.5 秒，不阻塞后面的初始化。
     */
    private void showSplash(Bundle savedInstanceState) {
        if (splashDone || savedInstanceState != null) return;
        splashDone = true;
        try {
            final ViewGroup decor = (ViewGroup) findViewById(android.R.id.content);
            if (decor == null) return;
            final View splash = getLayoutInflater().inflate(R.layout.splash_overlay, decor, false);
            decor.addView(splash);
            final View icon = splash.findViewById(R.id.splash_icon);
            final View name = splash.findViewById(R.id.splash_name);
            final View tip = splash.findViewById(R.id.splash_tip);
            // 自定义图标 / 名称在启动页同样生效
            if (customIconBitmap != null && icon instanceof ImageView) {
                ((ImageView) icon).setImageBitmap(customIconBitmap);
            }
            if (customAppName != null && !customAppName.isEmpty() && name instanceof TextView) {
                ((TextView) name).setText(customAppName);
            }
            final TextView skip = splash.findViewById(R.id.splash_skip);
            final boolean[] closed = {false};
            final Runnable dismiss = () -> {
                if (closed[0]) return;
                closed[0] = true;
                splash.animate().alpha(0f).setDuration(280)
                        .withEndAction(() -> {
                            try {
                                decor.removeView(splash);
                            } catch (Throwable ignored) {
                            }
                        }).start();
            };
            skip.setOnClickListener(v -> dismiss.run());
            icon.setAlpha(0f);
            icon.setScaleX(0.82f);
            icon.setScaleY(0.82f);
            name.setAlpha(0f);
            name.setTranslationY(dp(10));
            tip.setAlpha(0f);
            tip.setTranslationY(dp(8));
            android.view.animation.Interpolator ease =
                    new android.view.animation.DecelerateInterpolator();
            icon.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(420).setInterpolator(ease).start();
            name.animate().alpha(1f).translationY(0f)
                    .setStartDelay(200).setDuration(300).setInterpolator(ease).start();
            tip.animate().alpha(1f).translationY(0f)
                    .setStartDelay(320).setDuration(300).start();
            // 右上角显示剩余秒数（3 → 1），点「跳过」立刻收起
            for (int s = 1; s <= 3; s++) {
                final int remain = 3 - s;
                if (remain <= 0) continue;
                splash.postDelayed(() -> {
                    if (!closed[0]) skip.setText("跳过 " + remain + "s");
                }, s * 1000L);
            }
            splash.postDelayed(dismiss, 3000);
        } catch (Throwable t) {
            Log.w("VSP", "开场动画失败", t);
        }
    }

    // ---------------- 绑定 ----------------

    private void bindHome() {
        urlInput = pageHome.findViewById(R.id.url_input);
        btnParse = pageHome.findViewById(R.id.btn_parse);
        parseProgress = pageHome.findViewById(R.id.parse_progress);
        errorText = pageHome.findViewById(R.id.error_text);
        resultTitle = pageHome.findViewById(R.id.result_title);
        resultUploader = pageHome.findViewById(R.id.result_uploader);
        resultMeta = pageHome.findViewById(R.id.result_meta);
        resultThumb = pageHome.findViewById(R.id.result_thumb);
        actionRow = pageHome.findViewById(R.id.action_row);
        actionAudio = pageHome.findViewById(R.id.action_audio);
        actionPlaylist = pageHome.findViewById(R.id.action_playlist);
        actionRecord = pageHome.findViewById(R.id.action_record);
        actionDanmaku = pageHome.findViewById(R.id.action_danmaku);
        actionSubtitles = pageHome.findViewById(R.id.action_subtitles);
        clipboardHint = pageHome.findViewById(R.id.clipboard_hint);
        parseBatchStatus = pageHome.findViewById(R.id.parse_batch_status);
        tabVideos = pageHome.findViewById(R.id.tab_videos);
        tabAudios = pageHome.findViewById(R.id.tab_audios);
        tabImages = pageHome.findViewById(R.id.tab_images);
        tabs = pageHome.findViewById(R.id.tabs);
        formatHeader = pageHome.findViewById(R.id.format_header);
        formatHint = pageHome.findViewById(R.id.format_hint);
        formatMore = pageHome.findViewById(R.id.format_more);
        saveAllImages = pageHome.findViewById(R.id.save_all_images);
        saveAllImages.setOnClickListener(v -> downloadAllImages());
        actionAudio.setOnClickListener(v -> enqueueAudioOnly());
        actionPlaylist.setOnClickListener(v -> showPlaylistActions());
        actionRecord.setOnClickListener(v -> startLiveRecord());
        actionDanmaku.setOnClickListener(v -> downloadDanmaku());
        actionSubtitles.setOnClickListener(v -> downloadSubtitles());
        formatList = pageHome.findViewById(R.id.format_list);
        formatList.setLayoutManager(new LinearLayoutManager(this));
        formatAdapter = new FormatAdapter(new ArrayList<>());
        formatList.setAdapter(formatAdapter);

        btnParse.setOnClickListener(v -> doParse());
        btnClearInput = pageHome.findViewById(R.id.btn_clear_input);
        if (btnClearInput != null) {
            btnClearInput.setOnClickListener(v -> clearParseAll());
        }
        urlInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                if (btnClearInput != null) {
                    btnClearInput.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                }
            }
        });
        urlInput.setOnEditorActionListener((v, actionId, event) -> {
            doParse();
            return true;
        });
        tabVideos.setOnClickListener(v -> switchTab("videos"));
        tabAudios.setOnClickListener(v -> switchTab("audios"));
        tabImages.setOnClickListener(v -> switchTab("images"));
        if (formatMore != null) {
            formatMore.setOnClickListener(v -> {
                formatExpanded = !formatExpanded;
                showFormatsFromCache();
            });
        }
    }

    private void bindMe() {
        avatar = pageMe.findViewById(R.id.avatar);
        queueSummary = pageMe.findViewById(R.id.queue_summary);

        pageMe.findViewById(R.id.row_queue).setOnClickListener(v -> switchPage(PAGE_QUEUE));
        View rowAutomation = pageMe.findViewById(R.id.row_automation);
        if (rowAutomation != null) rowAutomation.setOnClickListener(v -> switchPage(PAGE_AUTOMATION));
        pageMe.findViewById(R.id.row_browser).setOnClickListener(v -> switchPage(PAGE_BROWSER));
        pageMe.findViewById(R.id.row_files).setOnClickListener(v -> switchPage(PAGE_FILES));
        pageMe.findViewById(R.id.row_local).setOnClickListener(v -> switchPage(PAGE_LOCAL));
        avatar.setOnClickListener(v -> showAvatarViewer());
        // 长按头像：更换 / 恢复默认（不在看图界面里摆一个「更多」按钮）
        avatar.setOnLongClickListener(v -> {
            showAvatarActions();
            return true;
        });
        if (btnSettings != null) {
            btnSettings.setOnClickListener(v -> switchPage(PAGE_SETTINGS));
        }
        bindSettings();
    }

    /** 设置页：下载目录、外观（深浅 / 主题色）、静音、下载设置、存储与更新 */
    private void bindSettings() {
        // 长按设置页标题打开诊断信息（不新增可见按钮）：崩溃记录 + 最近一次更新/下载错误。
        View settingsTitle = pageSettings.findViewById(R.id.settings_title);
        if (settingsTitle != null) {
            settingsTitle.setOnLongClickListener(v -> {
                showDiagnosticsDialog();
                return true;
            });
        }
        dirPath = pageSettings.findViewById(R.id.dir_path);
        dirPath.setText("打开 ›");
        updateVersion = pageSettings.findViewById(R.id.update_version);
        updateProgress = pageSettings.findViewById(R.id.update_progress);
        themeSwitch = pageSettings.findViewById(R.id.theme_switch);
        updateVersion.setText("v" + versionName());

        View rowDir = pageSettings.findViewById(R.id.row_dir);
        rowDir.setOnClickListener(v -> openDir());
        rowDir.setOnLongClickListener(v -> {
            Toast.makeText(this, "应用下载目录: " + (downloadDir.isEmpty() ? "未初始化" : downloadDir), Toast.LENGTH_LONG).show();
            return true;
        });
        pageSettings.findViewById(R.id.row_theme).setOnClickListener(v -> setDarkMode(!darkMode));
        accentValue = pageSettings.findViewById(R.id.accent_value);
        updateAccentLabel();
        pageSettings.findViewById(R.id.row_accent).setOnClickListener(v -> pickAccentTheme());
        appIconValue = pageSettings.findViewById(R.id.appicon_value);
        appIconPreview = pageSettings.findViewById(R.id.appicon_preview);
        updateAppIconLabel();
        pageSettings.findViewById(R.id.row_appicon).setOnClickListener(v -> showAppIconDialog());
        themeSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!suppressThemeSwitch) setDarkMode(checked);
        });
        // 一键静音：持久化 + 立即作用到当前播放器
        silentSwitch = pageSettings.findViewById(R.id.silent_switch);
        suppressSilentSwitch = true;
        silentSwitch.setChecked(silentMode);
        suppressSilentSwitch = false;
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                silentSwitch.setThumbTintList(ColorStateList.valueOf(P.accent));
                silentSwitch.setTrackTintList(ColorStateList.valueOf(P.divider));
            } catch (Throwable ignored) {
            }
        }
        pageSettings.findViewById(R.id.row_silent).setOnClickListener(v -> setSilentMode(!silentMode));
        silentSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (!suppressSilentSwitch) setSilentMode(checked);
        });

        // 下载后同步相册：私有下载目录不会被系统媒体库索引，复制一份到公共媒体集合
        gallerySwitch = pageSettings.findViewById(R.id.gallery_switch);
        suppressGallerySwitch = true;
        gallerySwitch.setChecked(prefs == null || prefs.getBoolean(KEY_GALLERY_EXPORT, true));
        suppressGallerySwitch = false;
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                gallerySwitch.setThumbTintList(ColorStateList.valueOf(P.accent));
                gallerySwitch.setTrackTintList(ColorStateList.valueOf(P.divider));
            } catch (Throwable ignored) {
            }
        }
        pageSettings.findViewById(R.id.row_gallery).setOnClickListener(
                v -> gallerySwitch.setChecked(!gallerySwitch.isChecked()));
        gallerySwitch.setOnCheckedChangeListener((b, checked) -> {
            if (suppressGallerySwitch) return;
            if (prefs != null) prefs.edit().putBoolean(KEY_GALLERY_EXPORT, checked).apply();
            if (checked) {
                // 手动重新打开时，把当前已完成但还没同步的文件补一遍
                queueGalleryExports(finishedTasks, true);
            } else {
                Toast.makeText(this, "下载后不再复制到相册", Toast.LENGTH_SHORT).show();
            }
        });

        // 命名模板与解析缓存有效期移到独立弹窗，主界面只保留入口（防止误触）
        pageSettings.findViewById(R.id.row_download_settings).setOnClickListener(v -> showDownloadSettingsDialog());
        networkValue = pageSettings.findViewById(R.id.network_value);
        refreshNetworkSettingText();
        pageSettings.findViewById(R.id.row_network).setOnClickListener(v -> showNetworkSettingsDialog());
        pageSettings.findViewById(R.id.row_backup).setOnClickListener(v -> showConfigBackupDialog());

        pageSettings.findViewById(R.id.row_storage).setOnClickListener(v -> switchPage(PAGE_STORAGE));
        pageSettings.findViewById(R.id.row_update).setOnClickListener(v -> checkUpdate());
        pageSettings.findViewById(R.id.settings_back).setOnClickListener(v -> switchPage(PAGE_ME));
    }

    /** 独立弹窗编辑命名模板与解析缓存，附带占位符和缓存语义说明，避免主界面误触。 */
    private void showDownloadSettingsDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_download_settings, null);
        applyThemeToTree(view);
        EditText tpl = view.findViewById(R.id.name_template_input);
        EditText ttl = view.findViewById(R.id.parse_ttl_input);
        CheckBox wifiOnly = view.findViewById(R.id.download_wifi_only);
        CheckBox chargingOnly = view.findViewById(R.id.download_charging_only);
        CheckBox lowBattery = view.findViewById(R.id.download_pause_low_battery);
        tpl.setText(nameTemplate());
        ttl.setText(String.valueOf(prefs.getInt("parse_ttl", 600)));
        if (wifiOnly != null) wifiOnly.setChecked(DownloadPolicy.wifiOnly(this));
        if (chargingOnly != null) chargingOnly.setChecked(DownloadPolicy.chargingOnly(this));
        if (lowBattery != null) lowBattery.setChecked(DownloadPolicy.pauseLowBattery(this));
        EditText ppArchive = view.findViewById(R.id.pp_archive_dir_input);
        CheckBox ppAudio = view.findViewById(R.id.pp_convert_audio);
        CheckBox ppCover = view.findViewById(R.id.pp_extract_cover);
        CheckBox ppNfo = view.findViewById(R.id.pp_write_nfo);
        CheckBox ppM3u = view.findViewById(R.id.pp_write_m3u);
        CheckBox ppCleanup = view.findViewById(R.id.pp_cleanup_temp);
        EditText ppAge = view.findViewById(R.id.pp_cleanup_age_input);
        if (ppArchive != null) ppArchive.setText(prefs.getString("pp_archive_dir", ""));
        if (ppAudio != null) ppAudio.setChecked(prefs.getBoolean("pp_convert_audio", false));
        if (ppCover != null) ppCover.setChecked(prefs.getBoolean("pp_extract_cover", false));
        if (ppNfo != null) ppNfo.setChecked(prefs.getBoolean("pp_write_nfo", false));
        if (ppM3u != null) ppM3u.setChecked(prefs.getBoolean("pp_write_m3u", false));
        if (ppCleanup != null) ppCleanup.setChecked(prefs.getBoolean("pp_cleanup_temp", false));
        if (ppAge != null) ppAge.setText(String.valueOf(prefs.getInt("pp_cleanup_age_hours", 24)));
        AlertDialog dialog = dialogBuilder()
                .setView(view)
                .setPositiveButton("保存", (d, which) -> applyDownloadSettings(
                        tpl.getText().toString(), ttl.getText().toString(), view))
                .setNeutralButton("恢复默认", (d, which) -> applyDownloadSettings("", "600", null))
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        styleDialogPanel(dialog);
    }

    private void applyDownloadSettings(String template, String ttlText, View policyView) {
        String t = template == null ? "" : template.trim();
        if (t.isEmpty()) t = "{title} [{quality}]";
        int seconds;
        try {
            seconds = Math.max(0, Integer.parseInt(ttlText == null ? "" : ttlText.trim()));
        } catch (Throwable e) {
            seconds = 600;
        }
        seconds = clampInt(seconds, 0, 86400);
        boolean wifi = false, charging = false, low = false;
        if (policyView != null) {
            CheckBox w = policyView.findViewById(R.id.download_wifi_only);
            CheckBox c = policyView.findViewById(R.id.download_charging_only);
            CheckBox l = policyView.findViewById(R.id.download_pause_low_battery);
            wifi = w != null && w.isChecked();
            charging = c != null && c.isChecked();
            low = l != null && l.isChecked();
        }
        String ppArchive = "";
        boolean ppAudio = false, ppCover = false, ppNfo = false, ppM3u = false, ppCleanup = false;
        int ppAge = 24;
        if (policyView != null) {
            EditText a = policyView.findViewById(R.id.pp_archive_dir_input);
            CheckBox ca = policyView.findViewById(R.id.pp_convert_audio);
            CheckBox cc = policyView.findViewById(R.id.pp_extract_cover);
            CheckBox cn = policyView.findViewById(R.id.pp_write_nfo);
            CheckBox cm = policyView.findViewById(R.id.pp_write_m3u);
            CheckBox cl = policyView.findViewById(R.id.pp_cleanup_temp);
            EditText ag = policyView.findViewById(R.id.pp_cleanup_age_input);
            ppArchive = a != null && a.getText() != null ? a.getText().toString().trim() : "";
            if (ppArchive.length() > 300) ppArchive = ppArchive.substring(0, 300);
            ppAudio = ca != null && ca.isChecked();
            ppCover = cc != null && cc.isChecked();
            ppNfo = cn != null && cn.isChecked();
            ppM3u = cm != null && cm.isChecked();
            ppCleanup = cl != null && cl.isChecked();
            try {
                ppAge = ag == null ? 24 : Integer.parseInt(ag.getText().toString().trim());
            } catch (Throwable e) {
                ppAge = 24;
            }
            ppAge = clampInt(ppAge, 0, 720);
        }
        synchronized (syncLock) {
            prefs.edit().putString("name_template", t).putInt("parse_ttl", seconds)
                    .putBoolean(DownloadPolicy.KEY_WIFI_ONLY, wifi)
                    .putBoolean(DownloadPolicy.KEY_CHARGING_ONLY, charging)
                    .putBoolean(DownloadPolicy.KEY_PAUSE_LOW_BATTERY, low)
                    .putString("pp_archive_dir", ppArchive)
                    .putBoolean("pp_convert_audio", ppAudio)
                    .putBoolean("pp_extract_cover", ppCover)
                    .putBoolean("pp_write_nfo", ppNfo)
                    .putBoolean("pp_write_m3u", ppM3u)
                    .putBoolean("pp_cleanup_temp", ppCleanup)
                    .putInt("pp_cleanup_age_hours", ppAge)
                    .apply();
            touchSyncSettingsLocked();
        }
        // 必须立刻同步到 Python 引擎，原来只在启动时设置一次，改了 TTL 要重启才生效。
        if (pyReady) {
            try { py.getModule("vsp").callAttr("set_parse_ttl", seconds); } catch (Throwable ignored) { }
        }
        syncPostprocessOptions();
        DownloadService.recheckConditions();
        Toast.makeText(this, "已保存设置", Toast.LENGTH_SHORT).show();
    }

    /** 把设置页的下载后处理选项同步给 Python 引擎（下载完成后自动归档 / 转音频 / 写 NFO 等）。 */
    private void syncPostprocessOptions() {
        if (!pyReady) return;
        JSONObject opts = new JSONObject();
        try {
            opts.put("archiveDir", prefs.getString("pp_archive_dir", ""));
            opts.put("convertAudio", prefs.getBoolean("pp_convert_audio", false));
            opts.put("extractCover", prefs.getBoolean("pp_extract_cover", false));
            opts.put("writeNfo", prefs.getBoolean("pp_write_nfo", false));
            opts.put("writeM3u", prefs.getBoolean("pp_write_m3u", false));
            opts.put("cleanupTemp", prefs.getBoolean("pp_cleanup_temp", false));
            opts.put("cleanupAgeHours", prefs.getInt("pp_cleanup_age_hours", 24));
            py.getModule("vsp").callAttr("set_postprocess_options", opts.toString());
        } catch (Throwable ignored) { }
    }

    /** 配置备份：与跨端同步快照同格式，不含 Cookie / 代理 / 令牌 / 本机路径。 */
    private void showConfigBackupDialog() {
        dialogBuilder()
                .setTitle("配置备份")
                .setMessage("备份包含主题、字幕、队列、历史、订阅、定时、规则与播放进度；"
                        + "不含 Cookie、代理、令牌和本机路径。")
                .setItems(new CharSequence[]{"导出配置备份", "导入配置备份"}, (d, which) -> {
                    if (which == 0) startConfigExport();
                    else startConfigImport();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startConfigExport() {
        if (!ensureAutomationReady()) return;
        Toast.makeText(this, "正在准备配置备份…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String payload = null;
            try {
                synchronized (syncLock) {
                    payload = buildSyncSnapshotLocked().toString();
                }
            } catch (Throwable ignored) {
            }
            final String data = payload;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (data == null || data.isEmpty()) {
                    Toast.makeText(MainActivity.this, "导出失败：无法生成配置", Toast.LENGTH_LONG).show();
                    return;
                }
                pendingConfigExportJson = data;
                try {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/json");
                    intent.putExtra(Intent.EXTRA_TITLE,
                            "vsp-config-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                                    .format(new java.util.Date()) + ".json");
                    startActivityForResult(intent, REQ_CONFIG_EXPORT);
                } catch (Throwable t) {
                    pendingConfigExportJson = "";
                    Toast.makeText(MainActivity.this, "无法打开文件选择器", Toast.LENGTH_LONG).show();
                }
            });
        }, "config-export").start();
    }

    private void writeConfigBackupUri(final android.net.Uri uri, final String payload) {
        new Thread(() -> {
            boolean ok = false;
            try {
                java.io.OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(uri, "wt");
                } catch (Throwable ignored) {
                }
                if (out == null) out = getContentResolver().openOutputStream(uri, "w");
                if (out != null) {
                    try {
                        out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        out.flush();
                        ok = true;
                    } finally {
                        out.close();
                    }
                }
            } catch (Throwable ignored) {
            }
            final boolean done = ok;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(MainActivity.this, done ? "配置备份已导出" : "导出失败：无法写入文件",
                        Toast.LENGTH_LONG).show();
            });
        }, "config-export-write").start();
    }

    private void startConfigImport() {
        if (!ensureAutomationReady()) return;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"application/json", "text/plain", "application/octet-stream"});
            startActivityForResult(intent, REQ_CONFIG_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_LONG).show();
        }
    }

    private static boolean looksLikeConfigSnapshot(JSONObject o) {
        if (o == null) return false;
        return o.optJSONObject("settings") != null || o.has("history")
                || o.has("subscriptions") || o.has("schedules")
                || o.has("rules") || o.has("progress");
    }

    private void importConfigBackupUri(final android.net.Uri uri) {
        new Thread(() -> {
            JSONObject merged = null;
            String error = "";
            try {
                String text;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new Exception("无法读取文件");
                    text = readStream(in);
                }
                if (text.startsWith("\uFEFF")) text = text.substring(1);
                JSONObject imported = new JSONObject(text.trim());
                if (!looksLikeConfigSnapshot(imported)) throw new Exception("配置文件格式不正确");
                synchronized (syncLock) {
                    JSONObject local = buildSyncSnapshotLocked();
                    merged = mergeSyncSnapshots(local, imported);
                    applySyncDefsToMergedLocked(merged, local, imported);
                    applyMergedSnapshotLocked(merged);
                }
            } catch (Throwable t) {
                error = t instanceof Exception ? friendlyError((Exception) t)
                        : (t.getMessage() == null ? "导入失败" : t.getMessage());
            }
            final JSONObject mergedFinal = merged;
            final String errorFinal = error;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (mergedFinal == null) {
                    Toast.makeText(MainActivity.this, "导入失败：" + errorFinal, Toast.LENGTH_LONG).show();
                    return;
                }
                applyMergedSnapshotUi(mergedFinal);
                JSONArray hist = mergedFinal.optJSONArray("history");
                JSONArray subs = mergedFinal.optJSONArray("subscriptions");
                JSONArray scheds = mergedFinal.optJSONArray("schedules");
                int hc = hist == null ? 0 : hist.length();
                int sc = subs == null ? 0 : subs.length();
                int dc = scheds == null ? 0 : scheds.length();
                Toast.makeText(MainActivity.this,
                        "配置已导入 · 历史 " + hc + " · 订阅 " + sc + " · 定时 " + dc,
                        Toast.LENGTH_LONG).show();
            });
        }, "config-import").start();
    }

    /** 诊断信息弹窗：展示最近一次崩溃 / 更新失败摘要，可复制或分享（已脱敏）。 */
    private void showDiagnosticsDialog() {
        String crash = CrashLog.lastCrashSummary(this);
        if (crash == null || crash.isEmpty()) crash = "暂无崩溃记录";
        String event = CrashLog.latestEventSummary(this);
        StringBuilder sb = new StringBuilder();
        sb.append("VSP ").append(versionName()).append(" · Android ")
                .append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n\n");
        sb.append("【最近崩溃】\n").append(crash).append("\n");
        if (event != null && !event.isEmpty()) {
            sb.append("\n【最近事件】\n").append(event).append("\n");
        }
        sb.append("\n日志仅保存在应用私有目录，已自动脱敏 IP 凭据 / 令牌 / Cookie。");
        final String text = CrashLog.redact(sb.toString());
        dialogBuilder()
                .setTitle("诊断信息")
                .setMessage(text)
                .setPositiveButton("复制", (d, w) -> {
                    try {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("VSP 诊断", text));
                        Toast.makeText(this, "诊断信息已复制", Toast.LENGTH_SHORT).show();
                    } catch (Throwable t) {
                        Toast.makeText(this, "复制失败", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNeutralButton("分享", (d, w) -> {
                    try {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/plain");
                        send.putExtra(Intent.EXTRA_TEXT, text);
                        startActivity(Intent.createChooser(send, "分享诊断信息"));
                    } catch (Throwable t) {
                        Toast.makeText(this, "没有可用的分享方式", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    /** 设置页「解析网络」的副标题：让用户一眼看到当前是否走代理 / Cookie。 */
    private void refreshNetworkSettingText() {
        if (networkValue == null) return;
        String proxy = parseProxy == null || parseProxy.isEmpty() ? "直连" : "已设代理";
        String cookie = parseCookiePath == null || parseCookiePath.isEmpty() ? "无 Cookie" : "Cookie 已启用";
        networkValue.setText(proxy + " · " + cookie);
    }

    /** 把代理 / Cookie 选项同步给 Python 引擎；未就绪时会在初始化线程里再调用一次。 */
    private void applyParseNetworkOptions() {
        refreshNetworkSettingText();
        if (!pyReady || py == null) return;
        try {
            py.getModule("vsp").callAttr("set_network_options",
                    parseProxy == null ? "" : parseProxy,
                    parseCookiePath == null ? "" : parseCookiePath);
        } catch (Throwable ignored) {
        }
    }

    private void showNetworkSettingsDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_network_settings, null);
        applyThemeToTree(view);
        EditText proxyInput = view.findViewById(R.id.proxy_input);
        proxyInput.setText(parseProxy == null ? "" : parseProxy);
        TextView cookieValue = view.findViewById(R.id.cookie_value);
        cookieValue.setText(parseCookiePath == null || parseCookiePath.isEmpty()
                ? "未选择" : new File(parseCookiePath).getName());

        AlertDialog dialog = dialogBuilder()
                .setView(view)
                .setPositiveButton("保存", (d, which) -> {
                    parseProxy = proxyInput.getText().toString().trim();
                    SecretPrefs.saveProxy(prefs, parseProxy);
                    applyParseNetworkOptions();
                    Toast.makeText(this, "解析网络设置已保存", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("关闭", null)
                .setNegativeButton("重置", (d, which) -> {
                    parseProxy = "";
                    parseCookiePath = "";
                    SecretPrefs.clearProxy(prefs);
                    prefs.edit().remove("parse_cookie").apply();
                    applyParseNetworkOptions();
                    Toast.makeText(this, "已恢复直连、清除 Cookie", Toast.LENGTH_SHORT).show();
                })
                .create();

        dialog.setOnShowListener(d -> {
            view.findViewById(R.id.pick_cookie).setOnClickListener(v -> {
                // 先记住当前代理输入，选完 Cookie 回来重新打开弹窗时不会丢。
                parseProxy = proxyInput.getText().toString().trim();
                SecretPrefs.saveProxy(prefs, parseProxy);
                dialog.dismiss();
                pickCookieFile();
            });
            view.findViewById(R.id.clear_cookie).setOnClickListener(v -> {
                parseCookiePath = "";
                prefs.edit().remove("parse_cookie").apply();
                applyParseNetworkOptions();
                cookieValue.setText("未选择");
            });
        });
        dialog.show();
        styleDialogPanel(dialog);
    }

    private void pickCookieFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQ_COOKIE_FILE);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把用户选择的 cookies.txt 复制到应用内部：内容 URI 重启后可能失效，路径才稳定。 */
    private void importCookieFile(Uri uri) {
        if (uri == null) return;
        new Thread(() -> {
            File dest = new File(getFilesDir(), "cookies.txt");
            File tmp = new File(getFilesDir(), "cookies.txt.tmp");
            boolean ok = false;
            java.io.InputStream in = null;
            java.io.FileOutputStream out = null;
            try {
                in = getContentResolver().openInputStream(uri);
                if (in == null) throw new Exception("无法读取文件");
                out = new java.io.FileOutputStream(tmp);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                out.close();
                out = null;
                if (dest.exists() && !dest.delete()) throw new Exception("无法覆盖旧 Cookie");
                if (!tmp.renameTo(dest)) throw new Exception("无法保存 Cookie");
                ok = true;
            } catch (Throwable ignored) {
            } finally {
                try { if (in != null) in.close(); } catch (Throwable ignored) { }
                try { if (out != null) out.close(); } catch (Throwable ignored) { }
                try { if (tmp.exists() && !dest.exists()) tmp.delete(); } catch (Throwable ignored) { }
            }
            final boolean copied = ok;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (copied) {
                    parseCookiePath = dest.getAbsolutePath();
                    prefs.edit().putString("parse_cookie", parseCookiePath).apply();
                    applyParseNetworkOptions();
                    Toast.makeText(this, "Cookie 文件已导入", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "导入 Cookie 失败，请确认文件可读", Toast.LENGTH_LONG).show();
                }
                showNetworkSettingsDialog();
            });
        }, "cookie-import").start();
    }

    private void bindQueue() {
        downloadingList = pageQueue.findViewById(R.id.downloading_list);
        queueEmpty = pageQueue.findViewById(R.id.queue_empty);
        queueActiveTitle = pageQueue.findViewById(R.id.queue_active_title);
        queueDoneTitle = pageQueue.findViewById(R.id.queue_done_title);
        dlCount = pageQueue.findViewById(R.id.dl_count);
        dlClear = pageQueue.findViewById(R.id.dl_clear);
        dlSelectAll = pageQueue.findViewById(R.id.dl_select_all);
        if (dlSelectAll != null) dlSelectAll.setOnClickListener(v -> selectAll());
        taskList = pageQueue.findViewById(R.id.task_list);
        downloadingList.setLayoutManager(new LinearLayoutManager(this));
        taskList.setLayoutManager(new LinearLayoutManager(this));
        downloadingAdapter = new TaskAdapter(new ArrayList<>(), true);
        finishedAdapter = new TaskAdapter(new ArrayList<>(), false);
        downloadingList.setAdapter(downloadingAdapter);
        taskList.setAdapter(finishedAdapter);
        pageQueue.findViewById(R.id.dl_back).setOnClickListener(v -> switchPage(PAGE_ME));
        if (dlClear != null) dlClear.setOnClickListener(v -> confirmClearFinished());
    }

    // ---------------- 订阅与定时下载 ----------------

    private void bindAutomation() {
        if (pageAutomation == null) return;
        autoSubsPanel = pageAutomation.findViewById(R.id.auto_subs_panel);
        autoSchedsPanel = pageAutomation.findViewById(R.id.auto_scheds_panel);
        autoSubsEmpty = pageAutomation.findViewById(R.id.auto_subs_empty);
        autoSchedsEmpty = pageAutomation.findViewById(R.id.auto_scheds_empty);
        autoTabSubs = pageAutomation.findViewById(R.id.auto_tab_subs);
        autoTabSched = pageAutomation.findViewById(R.id.auto_tab_sched);
        autoCheck = pageAutomation.findViewById(R.id.auto_check);
        autoCount = pageAutomation.findViewById(R.id.auto_count);
        autoSubList = pageAutomation.findViewById(R.id.auto_sub_list);
        autoSchedList = pageAutomation.findViewById(R.id.auto_sched_list);
        autoSubList.setLayoutManager(new LinearLayoutManager(this));
        autoSchedList.setLayoutManager(new LinearLayoutManager(this));
        autoSubAdapter = new AutoSubAdapter(new ArrayList<>());
        autoSchedAdapter = new AutoSchedAdapter(new ArrayList<>());
        autoSubList.setAdapter(autoSubAdapter);
        autoSchedList.setAdapter(autoSchedAdapter);
        pageAutomation.findViewById(R.id.auto_back).setOnClickListener(v -> switchPage(PAGE_ME));
        pageAutomation.findViewById(R.id.auto_add_sub).setOnClickListener(v -> showSubscriptionDialog(null));
        pageAutomation.findViewById(R.id.auto_add_sched).setOnClickListener(v -> showScheduleDialog());
        autoTabSubs.setOnClickListener(v -> selectAutoTab(0));
        autoTabSched.setOnClickListener(v -> selectAutoTab(1));
        if (autoCheck != null) autoCheck.setOnClickListener(v -> runAutomationCheck());
        refreshAutoTabColors();
    }

    private void selectAutoTab(int tab) {
        autoTab = tab;
        renderAutomation();
    }

    private void refreshAutoTabColors() {
        if (autoTabSubs == null || autoTabSched == null || P == null) return;
        boolean subs = autoTab == 0;
        autoTabSubs.setTextColor(subs ? P.accentInk : P.dim);
        autoTabSubs.setTypeface(null, subs ? Typeface.BOLD : Typeface.NORMAL);
        autoTabSubs.setBackground(subs ? softPill() : null);
        autoTabSched.setTextColor(subs ? P.dim : P.accentInk);
        autoTabSched.setTypeface(null, subs ? Typeface.NORMAL : Typeface.BOLD);
        autoTabSched.setBackground(subs ? null : softPill());
    }

    private boolean ensureAutomationReady() {
        if (EngineRuntime.isReady()) return true;
        Toast.makeText(this, "Python 引擎正在初始化，请稍候", Toast.LENGTH_SHORT).show();
        return false;
    }

    private void refreshAutomation() {
        if (pageAutomation == null) return;
        if (!EngineRuntime.isReady()) {
            if (autoCount != null) autoCount.setText("");
            return;
        }
        if (autoLoading) {
            autoRefreshPending = true;
            return;
        }
        autoLoading = true;
        final java.util.concurrent.atomic.AtomicReference<List<Automation.Sub>> subsRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<List<Automation.Sched>> schedRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        final int[] pending = {0};
        Automation.run(() -> {
            subsRef.set(Automation.listSubscriptions(this));
            schedRef.set(Automation.listSchedules(this));
            pending[0] = Automation.pendingJobCount(this);
        }, error -> {
            autoLoading = false;
            if (error != null) {
                if (currentPage == PAGE_AUTOMATION) {
                    Toast.makeText(this, "读取订阅失败：" + error, Toast.LENGTH_SHORT).show();
                }
            } else {
                List<Automation.Sub> subs = subsRef.get();
                List<Automation.Sched> scheds = schedRef.get();
                autoSubs = subs == null ? new ArrayList<>() : subs;
                autoScheds = scheds == null ? new ArrayList<>() : scheds;
                autoPendingJobs = pending[0];
                renderAutomation();
            }
            if (autoRefreshPending) {
                autoRefreshPending = false;
                refreshAutomation();
            }
        });
    }

    private void renderAutomation() {
        if (pageAutomation == null || autoSubAdapter == null || autoSchedAdapter == null) return;
        syncList(autoSubAdapter.data, autoSubs);
        syncList(autoSchedAdapter.data, autoScheds);
        autoSubAdapter.notifyDataSetChanged();
        autoSchedAdapter.notifyDataSetChanged();
        boolean subsTab = autoTab == 0;
        if (autoSubsPanel != null) autoSubsPanel.setVisibility(subsTab ? View.VISIBLE : View.GONE);
        if (autoSchedsPanel != null) autoSchedsPanel.setVisibility(subsTab ? View.GONE : View.VISIBLE);
        if (autoSubsEmpty != null) autoSubsEmpty.setVisibility(autoSubs.isEmpty() ? View.VISIBLE : View.GONE);
        if (autoSchedsEmpty != null) autoSchedsEmpty.setVisibility(autoScheds.isEmpty() ? View.VISIBLE : View.GONE);
        if (autoSubList != null) autoSubList.setVisibility(autoSubs.isEmpty() ? View.GONE : View.VISIBLE);
        if (autoSchedList != null) autoSchedList.setVisibility(autoScheds.isEmpty() ? View.GONE : View.VISIBLE);
        if (autoCount != null) {
            String text = autoSubs.size() + " 订阅 · " + autoScheds.size() + " 定时";
            if (autoPendingJobs > 0) text += " · 待处理 " + autoPendingJobs;
            autoCount.setText(text);
        }
        refreshAutoTabColors();
    }

    private void runAutomationCheck() {
        if (!ensureAutomationReady()) return;
        if (autoCheck != null) autoCheck.setEnabled(false);
        Automation.runCheck(this, (summary, error) -> {
            if (autoCheck != null) autoCheck.setEnabled(true);
            if (error != null) {
                Toast.makeText(this, "检查失败：" + error, Toast.LENGTH_SHORT).show();
            } else if (summary != null) {
                StringBuilder sb = new StringBuilder("检查完成");
                if (summary.started > 0) sb.append("，新入队 ").append(summary.started).append(" 个");
                if (summary.deduped > 0) sb.append("，跳过重复 ").append(summary.deduped).append(" 个");
                if (summary.failed > 0) sb.append("，入队失败 ").append(summary.failed).append(" 个");
                if (summary.dueErrors > 0) {
                    sb.append("，").append(summary.dueErrors).append(" 个检查失败");
                    if (!summary.dueError.isEmpty()) sb.append("：").append(summary.dueError);
                }
                if (summary.dueCount == 0 && summary.started == 0
                        && summary.deduped == 0 && summary.failed == 0) {
                    sb.append("，没有到期任务");
                }
                Toast.makeText(this, sb.toString(), Toast.LENGTH_LONG).show();
            }
            refreshAutomation();
        });
    }

    private void runSubscriptionNow(final Automation.Sub sub) {
        if (sub == null || sub.id == null || sub.id.isEmpty()) return;
        if (!ensureAutomationReady()) return;
        Automation.runSubscriptionNow(this, sub.id, (summary, error) -> {
            if (error != null) {
                Toast.makeText(this, "检查失败：" + error, Toast.LENGTH_SHORT).show();
            } else if (summary == null || !summary.forcedFound) {
                Toast.makeText(this, "订阅不存在或已被删除", Toast.LENGTH_SHORT).show();
            } else if ("error".equals(summary.forcedStatus)) {
                Toast.makeText(this, "订阅检查失败："
                        + (summary.forcedError.isEmpty() ? "未知错误" : summary.forcedError), Toast.LENGTH_LONG).show();
            } else {
                StringBuilder sb = new StringBuilder();
                if (summary.forcedAdded > 0) sb.append("发现 ").append(summary.forcedAdded).append(" 条新内容");
                else sb.append("没有发现新内容");
                if (summary.forcedSkipped > 0) sb.append("（跳过 ").append(summary.forcedSkipped).append(" 条）");
                if (summary.failed > 0) sb.append("，入队失败 ").append(summary.failed).append(" 个");
                Toast.makeText(this, sb.toString(), Toast.LENGTH_LONG).show();
            }
            refreshAutomation();
        });
    }

    private void toggleSubscription(final Automation.Sub sub, final boolean enabled, final Switch sw) {
        if (sub == null) return;
        if (!ensureAutomationReady()) {
            if (autoSubAdapter != null) autoSubAdapter.notifyDataSetChanged();
            return;
        }
        if (sw != null) sw.setEnabled(false);
        Automation.run(() -> Automation.setSubscriptionEnabled(this, sub, enabled), error -> {
            if (error != null) {
                Toast.makeText(this, "操作失败：" + error, Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, enabled ? "订阅已启用" : "订阅已停用", Toast.LENGTH_SHORT).show();
                if (enabled) Automation.requestCheck(this);
            }
            refreshAutomation();
        });
    }

    private void confirmRemoveSubscription(final Automation.Sub sub) {
        if (sub == null) return;
        if (!ensureAutomationReady()) return;
        dialogBuilder()
                .setTitle("删除订阅")
                .setMessage("确定删除订阅「" + autoSubTitle(sub) + "」吗？\n" + sub.url
                        + "\n\n已记录的已下载条目也会一并清除，之后再次添加会重新入队。")
                .setPositiveButton("删除", (d, w) -> {
                    if (!ensureAutomationReady()) return;
                    Automation.run(() -> {
                        if (!Automation.removeSubscription(this, sub.id)) {
                            throw new Exception("订阅不存在或已被删除");
                        }
                    }, error -> {
                        if (error != null) {
                            Toast.makeText(this, "删除失败：" + error, Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "订阅已删除", Toast.LENGTH_SHORT).show();
                        }
                        refreshAutomation();
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmRemoveSchedule(final Automation.Sched sched) {
        if (sched == null) return;
        if (!ensureAutomationReady()) return;
        dialogBuilder()
                .setTitle("删除定时任务")
                .setMessage("确定删除定时任务「" + autoSchedTitle(sched) + "」吗？\n" + sched.url
                        + "\n\n删除后不会再按计划下载。")
                .setPositiveButton("删除", (d, w) -> {
                    if (!ensureAutomationReady()) return;
                    Automation.run(() -> {
                        if (!Automation.removeSchedule(this, sched.id)) {
                            throw new Exception("定时任务不存在或已被删除");
                        }
                    }, error -> {
                        if (error != null) {
                            Toast.makeText(this, "删除失败：" + error, Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "定时任务已删除", Toast.LENGTH_SHORT).show();
                        }
                        refreshAutomation();
                    });
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSubscriptionDialog(final Automation.Sub editing) {
        if (!ensureAutomationReady()) return;
        final View view = getLayoutInflater().inflate(R.layout.dialog_automation_sub, null);
        applyThemeToTree(view);
        final EditText urlBox = view.findViewById(R.id.auto_sub_url);
        final EditText titleBox = view.findViewById(R.id.auto_sub_title);
        final EditText intervalBox = view.findViewById(R.id.auto_sub_interval);
        final EditText includeBox = view.findViewById(R.id.auto_sub_include);
        final EditText excludeBox = view.findViewById(R.id.auto_sub_exclude);
        final EditText minDurBox = view.findViewById(R.id.auto_sub_min_dur);
        final EditText maxDurBox = view.findViewById(R.id.auto_sub_max_dur);
        final EditText maxPerRunBox = view.findViewById(R.id.auto_sub_max_per_run);
        final EditText nameTplBox = view.findViewById(R.id.auto_sub_name_template);
        final CheckBox skipShortsBox = view.findViewById(R.id.auto_sub_skip_shorts);
        final CheckBox skipLiveReplayBox = view.findViewById(R.id.auto_sub_skip_live_replay);
        final Switch enabledSw = view.findViewById(R.id.auto_sub_enabled);
        final Switch runNowSw = view.findViewById(R.id.auto_sub_run_now);
        final TextView errText = view.findViewById(R.id.auto_sub_error);
        final TextView dialogTitle = view.findViewById(R.id.auto_sub_dialog_title);
        final TextView kindVideo = view.findViewById(R.id.auto_sub_kind_video);
        final TextView kindAudio = view.findViewById(R.id.auto_sub_kind_audio);
        final TextView[] kindTabs = {kindVideo, kindAudio};
        final int[] kindIdx = {0};
        styleAutoSwitch(enabledSw);
        styleAutoSwitch(runNowSw);
        styleDialogTabs(kindTabs, 0);
        kindVideo.setOnClickListener(v -> {
            kindIdx[0] = 0;
            styleDialogTabs(kindTabs, 0);
        });
        kindAudio.setOnClickListener(v -> {
            kindIdx[0] = 1;
            styleDialogTabs(kindTabs, 1);
        });
        final boolean wasEdit = editing != null;
        if (wasEdit) {
            if (dialogTitle != null) dialogTitle.setText("编辑订阅");
            urlBox.setText(editing.url == null ? "" : editing.url);
            titleBox.setText(editing.title == null ? "" : editing.title);
            intervalBox.setText(String.valueOf(editing.intervalMinutes));
            includeBox.setText(keywordsText(editing.includeKeywords));
            excludeBox.setText(keywordsText(editing.excludeKeywords));
            minDurBox.setText(String.valueOf(Math.max(0, editing.minDurationSec)));
            maxDurBox.setText(String.valueOf(Math.max(0, editing.maxDurationSec)));
            maxPerRunBox.setText(String.valueOf(editing.maxPerRun <= 0 ? 50 : editing.maxPerRun));
            nameTplBox.setText(editing.nameTemplate == null ? "" : editing.nameTemplate);
            skipShortsBox.setChecked(editing.skipShorts);
            skipLiveReplayBox.setChecked(editing.skipLiveReplay);
            enabledSw.setChecked(editing.enabled);
            runNowSw.setChecked(false);
            if ("audio".equalsIgnoreCase(editing.kind)) {
                kindIdx[0] = 1;
                styleDialogTabs(kindTabs, 1);
            }
        } else {
            intervalBox.setText("360");
            minDurBox.setText("0");
            maxDurBox.setText("0");
            maxPerRunBox.setText("50");
            enabledSw.setChecked(true);
            runNowSw.setChecked(false);
        }
        final AlertDialog dialog = dialogBuilder()
                .setView(view)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        styleDialogPanel(dialog);
        Button saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        final boolean[] saving = {false};
        if (saveBtn != null) {
            saveBtn.setOnClickListener(v -> {
                if (saving[0]) return;
                showDialogError(errText, "");
                String url = urlBox.getText().toString().trim();
                if (!isHttpUrl(url)) {
                    showDialogError(errText, "请输入有效的 http(s) 链接");
                    return;
                }
                String intervalText = intervalBox.getText().toString().trim();
                int interval;
                if (intervalText.isEmpty()) {
                    interval = 360;
                } else {
                    try {
                        interval = Integer.parseInt(intervalText);
                    } catch (Throwable t) {
                        interval = -1;
                    }
                }
                if (interval < 15 || interval > 10080) {
                    showDialogError(errText, "检查间隔需在 15–10080 分钟之间");
                    return;
                }
                int minDur, maxDur, maxPer;
                try {
                    String s = minDurBox.getText().toString().trim();
                    minDur = s.isEmpty() ? 0 : Integer.parseInt(s);
                    s = maxDurBox.getText().toString().trim();
                    maxDur = s.isEmpty() ? 0 : Integer.parseInt(s);
                    s = maxPerRunBox.getText().toString().trim();
                    maxPer = s.isEmpty() ? 50 : Integer.parseInt(s);
                } catch (Throwable t) {
                    showDialogError(errText, "时长与每次条数需填写整数");
                    return;
                }
                if (minDur < 0 || maxDur < 0 || minDur > 7 * 86400 || maxDur > 7 * 86400) {
                    showDialogError(errText, "时长限制需在 0–604800 秒之间");
                    return;
                }
                if (minDur > 0 && maxDur > 0 && maxDur < minDur) {
                    showDialogError(errText, "最长时长不能小于最短时长");
                    return;
                }
                if (maxPer < 1 || maxPer > 200) {
                    showDialogError(errText, "每次最多条目需在 1–200 之间");
                    return;
                }
                String nameTpl = nameTplBox.getText().toString().trim();
                if (nameTpl.length() > 200) {
                    showDialogError(errText, "命名模板不能超过 200 个字符");
                    return;
                }
                final String finalUrl = url;
                final String finalTitle = titleBox.getText().toString().trim();
                final String finalKind = kindIdx[0] == 1 ? "audio" : "video";
                final int finalInterval = interval;
                final boolean enabled = enabledSw.isChecked();
                final boolean runNow = runNowSw.isChecked();
                final List<String> finalInclude = parseAutoKeywords(includeBox.getText().toString());
                final List<String> finalExclude = parseAutoKeywords(excludeBox.getText().toString());
                final int finalMinDur = minDur, finalMaxDur = maxDur, finalMaxPer = maxPer;
                final boolean finalSkipShorts = skipShortsBox.isChecked();
                final boolean finalSkipLive = skipLiveReplayBox.isChecked();
                final String finalNameTpl = nameTpl;
                final java.util.concurrent.atomic.AtomicReference<Automation.Sub> savedRef =
                        new java.util.concurrent.atomic.AtomicReference<>();
                saving[0] = true;
                saveBtn.setEnabled(false);
                Automation.run(() -> savedRef.set(Automation.saveSubscription(
                        this, editing, finalUrl, finalTitle, finalKind,
                        editing == null ? "" : editing.saveDir,
                        finalInterval, enabled, runNow, finalInclude, finalExclude,
                        finalMinDur, finalMaxDur, finalSkipShorts, finalSkipLive,
                        finalMaxPer, finalNameTpl)), error -> {
                    saving[0] = false;
                    saveBtn.setEnabled(true);
                    if (error != null) {
                        showDialogError(errText, error);
                        return;
                    }
                    dialog.dismiss();
                    refreshAutomation();
                    Automation.Sub saved = savedRef.get();
                    if (runNow && saved != null) {
                        Toast.makeText(this, "订阅已保存，正在检查…", Toast.LENGTH_SHORT).show();
                        runSubscriptionNow(saved);
                    } else {
                        Toast.makeText(this, wasEdit ? "订阅已保存" : "订阅已添加", Toast.LENGTH_SHORT).show();
                        Automation.requestCheck(this);
                    }
                });
            });
        }
    }

    private void showScheduleDialog() {
        if (!ensureAutomationReady()) return;
        final View view = getLayoutInflater().inflate(R.layout.dialog_automation_schedule, null);
        applyThemeToTree(view);
        final EditText urlBox = view.findViewById(R.id.auto_sched_url);
        final EditText titleBox = view.findViewById(R.id.auto_sched_title);
        final TextView kindVideo = view.findViewById(R.id.auto_sched_kind_video);
        final TextView kindAudio = view.findViewById(R.id.auto_sched_kind_audio);
        final TextView modeOnce = view.findViewById(R.id.auto_sched_mode_once);
        final TextView modeCron = view.findViewById(R.id.auto_sched_mode_cron);
        final View oncePanel = view.findViewById(R.id.auto_sched_once_panel);
        final View cronPanel = view.findViewById(R.id.auto_sched_cron_panel);
        final TextView timeValue = view.findViewById(R.id.auto_sched_time_value);
        final EditText cronBox = view.findViewById(R.id.auto_sched_cron);
        final EditText tzBox = view.findViewById(R.id.auto_sched_timezone);
        final TextView preview = view.findViewById(R.id.auto_sched_cron_preview);
        final TextView errText = view.findViewById(R.id.auto_sched_error);
        final TextView[] kindTabs = {kindVideo, kindAudio};
        final int[] kindIdx = {0};
        final TextView[] modeTabs = {modeOnce, modeCron};
        final int[] modeIdx = {0};
        styleDialogTabs(kindTabs, 0);
        styleDialogTabs(modeTabs, 0);
        kindVideo.setOnClickListener(v -> {
            kindIdx[0] = 0;
            styleDialogTabs(kindTabs, 0);
        });
        kindAudio.setOnClickListener(v -> {
            kindIdx[0] = 1;
            styleDialogTabs(kindTabs, 1);
        });

        final Calendar selected = Calendar.getInstance();
        selected.add(Calendar.HOUR_OF_DAY, 1);
        selected.set(Calendar.SECOND, 0);
        selected.set(Calendar.MILLISECOND, 0);
        timeValue.setText(formatAutoTime(selected.getTimeInMillis()));
        timeValue.setOnClickListener(v -> new android.app.DatePickerDialog(this,
                darkMode ? R.style.VspDialogDark : R.style.VspDialogLight,
                (dp, y, m, d) -> {
                    selected.set(Calendar.YEAR, y);
                    selected.set(Calendar.MONTH, m);
                    selected.set(Calendar.DAY_OF_MONTH, d);
                    new android.app.TimePickerDialog(this,
                            darkMode ? R.style.VspDialogDark : R.style.VspDialogLight,
                            (tp, hh, mm) -> {
                                selected.set(Calendar.HOUR_OF_DAY, hh);
                                selected.set(Calendar.MINUTE, mm);
                                selected.set(Calendar.SECOND, 0);
                                selected.set(Calendar.MILLISECOND, 0);
                                timeValue.setText(formatAutoTime(selected.getTimeInMillis()));
                            }, selected.get(Calendar.HOUR_OF_DAY), selected.get(Calendar.MINUTE), true).show();
                }, selected.get(Calendar.YEAR), selected.get(Calendar.MONTH),
                selected.get(Calendar.DAY_OF_MONTH)).show());

        final int[] previewGen = {0};
        final Runnable[] previewRun = new Runnable[1];
        previewRun[0] = () -> {
            String expr = cronBox.getText().toString().trim();
            String tz = tzBox.getText().toString().trim();
            final int gen = ++previewGen[0];
            if (expr.isEmpty()) {
                preview.setText("输入 cron 后自动预览下次执行时间");
                return;
            }
            if (tz.isEmpty()) tz = "Asia/Shanghai";
            final String finalTz = tz;
            preview.setText("正在校验 cron 表达式…");
            final java.util.concurrent.atomic.AtomicReference<Automation.CronInfo> infoRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            Automation.run(() -> infoRef.set(Automation.cronNext(this, expr, finalTz, 0)), error -> {
                if (gen != previewGen[0]) return;
                if (error != null) {
                    preview.setText("表达式无效：" + error);
                    return;
                }
                Automation.CronInfo info = infoRef.get();
                if (info != null && info.ok && info.nextRunAt > 0) {
                    preview.setText("表达式有效 · 下次执行（本机时间）：" + formatAutoTime(info.nextRunAt));
                } else {
                    String msg = info == null ? "" : info.error;
                    preview.setText("表达式无效：" + (msg == null || msg.isEmpty() ? "未知错误" : msg));
                }
            });
        };
        android.text.TextWatcher cronWatcher = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                previewGen[0]++;
                ui.removeCallbacks(previewRun[0]);
                ui.postDelayed(previewRun[0], 450);
            }
        };
        cronBox.addTextChangedListener(cronWatcher);
        tzBox.addTextChangedListener(cronWatcher);
        final Runnable[] applyMode = new Runnable[1];
        applyMode[0] = () -> {
            boolean cronMode = modeIdx[0] == 1;
            styleDialogTabs(modeTabs, modeIdx[0]);
            oncePanel.setVisibility(cronMode ? View.GONE : View.VISIBLE);
            cronPanel.setVisibility(cronMode ? View.VISIBLE : View.GONE);
            ui.removeCallbacks(previewRun[0]);
            previewGen[0]++;
            if (cronMode) previewRun[0].run();
        };
        modeOnce.setOnClickListener(v -> {
            modeIdx[0] = 0;
            applyMode[0].run();
        });
        modeCron.setOnClickListener(v -> {
            modeIdx[0] = 1;
            applyMode[0].run();
        });
        applyMode[0].run();

        final AlertDialog dialog = dialogBuilder()
                .setView(view)
                .setPositiveButton("添加", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        styleDialogPanel(dialog);
        Button saveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        final boolean[] saving = {false};
        if (saveBtn != null) {
            saveBtn.setOnClickListener(v -> {
                if (saving[0]) return;
                showDialogError(errText, "");
                String url = urlBox.getText().toString().trim();
                if (!isHttpUrl(url)) {
                    showDialogError(errText, "请输入有效的 http(s) 链接");
                    return;
                }
                final boolean cronMode = modeIdx[0] == 1;
                final String cron = cronBox.getText().toString().trim();
                String tz = tzBox.getText().toString().trim();
                if (cronMode && cron.isEmpty()) {
                    showDialogError(errText, "请填写 cron 表达式（分 时 日 月 周）");
                    return;
                }
                if (cronMode && cron.length() > 200) {
                    showDialogError(errText, "cron 表达式过长");
                    return;
                }
                final String finalTz = tz.isEmpty() ? "Asia/Shanghai" : tz;
                final long runAt = selected.getTimeInMillis();
                final long now = System.currentTimeMillis();
                if (!cronMode && runAt > now + 365L * 86400000L) {
                    showDialogError(errText, "定时时间不能超过一年");
                    return;
                }
                final String finalTitle = titleBox.getText().toString().trim();
                final String finalKind = kindIdx[0] == 1 ? "audio" : "video";
                saving[0] = true;
                saveBtn.setEnabled(false);
                Automation.run(() -> {
                    if (cronMode) {
                        Automation.CronInfo info = Automation.cronNext(this, cron, finalTz, now);
                        if (!info.ok) {
                            throw new Exception("cron 表达式无效："
                                    + (info.error == null || info.error.isEmpty() ? "未知错误" : info.error));
                        }
                    }
                    Automation.addSchedule(this, url, finalTitle, finalKind,
                            runAt, cronMode ? cron : "", cronMode ? finalTz : "");
                }, error -> {
                    saving[0] = false;
                    saveBtn.setEnabled(true);
                    if (error != null) {
                        showDialogError(errText, error);
                        return;
                    }
                    dialog.dismiss();
                    refreshAutomation();
                    Toast.makeText(this, cronMode
                            ? "定时任务已添加，将按 cron 计划自动执行"
                            : "定时任务已添加，到期后自动加入下载队列", Toast.LENGTH_SHORT).show();
                    Automation.requestCheck(this);
                });
            });
        }
    }

    private void styleAutoSwitch(Switch sw) {
        if (sw == null) return;
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                sw.setThumbTintList(ColorStateList.valueOf(P.accent));
                sw.setTrackTintList(ColorStateList.valueOf(P.divider));
            } catch (Throwable ignored) {
            }
        }
    }

    private void styleDialogTabs(TextView[] tabs, int selected) {
        if (tabs == null || P == null) return;
        for (int i = 0; i < tabs.length; i++) {
            TextView t = tabs[i];
            if (t == null) continue;
            boolean on = i == selected;
            t.setTextColor(on ? P.accentInk : P.dim);
            t.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            t.setBackground(on ? softPill() : null);
        }
    }

    private void showDialogError(TextView err, String msg) {
        if (err == null) return;
        if (msg == null || msg.trim().isEmpty()) {
            err.setText("");
            err.setVisibility(View.GONE);
            return;
        }
        err.setText(msg);
        err.setVisibility(View.VISIBLE);
    }

    private static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String u = url.trim();
        if (u.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(u);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && host != null && !host.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static String formatAutoTime(long ms) {
        if (ms <= 0) return "—";
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                    .format(new java.util.Date(ms));
        } catch (Throwable t) {
            return "—";
        }
    }

    private static String formatAutoInterval(int minutes) {
        if (minutes <= 0) minutes = 360;
        if (minutes % 1440 == 0) return (minutes / 1440) + " 天";
        if (minutes % 60 == 0) return (minutes / 60) + " 小时";
        if (minutes > 60) return (minutes / 60) + " 小时 " + (minutes % 60) + " 分钟";
        return minutes + " 分钟";
    }

    private static String autoSubTitle(Automation.Sub s) {
        String t = s == null || s.title == null ? "" : s.title.trim();
        return t.isEmpty() ? (s == null || s.url == null ? "" : s.url) : t;
    }

    private static String autoSchedTitle(Automation.Sched s) {
        String t = s == null || s.title == null ? "" : s.title.trim();
        return t.isEmpty() ? "定时下载" : t;
    }

    private static List<String> parseAutoKeywords(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String[] parts = raw.split("[,，;；\\r\\n]+");
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String part : parts) {
            String k = part == null ? "" : part.replaceAll("\\s+", " ").trim();
            if (k.isEmpty()) continue;
            if (k.length() > 60) k = k.substring(0, 60);
            String low = k.toLowerCase(Locale.ROOT);
            if (!seen.add(low)) continue;
            out.add(k);
            if (out.size() >= 50) break;
        }
        return out;
    }

    private static String keywordsText(List<String> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String k : list) {
            if (k == null || k.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(k.trim());
        }
        return sb.toString();
    }

    private static String autoSubMetaText(Automation.Sub s) {
        StringBuilder sb = new StringBuilder();
        sb.append("audio".equalsIgnoreCase(s.kind) ? "仅音频" : "视频")
                .append(" · 每 ").append(formatAutoInterval(s.intervalMinutes));
        if (!s.enabled) sb.append(" · 已停用");
        else if (s.nextRunAt > 0) sb.append(" · 下次 ").append(formatAutoTime(s.nextRunAt));
        List<String> inc = s.includeKeywords == null ? Collections.emptyList() : s.includeKeywords;
        List<String> exc = s.excludeKeywords == null ? Collections.emptyList() : s.excludeKeywords;
        StringBuilder f = new StringBuilder();
        if (!inc.isEmpty()) f.append("包含：").append(keywordsText(inc));
        if (!exc.isEmpty()) {
            if (f.length() > 0) f.append("；");
            f.append("排除：").append(keywordsText(exc));
        }
        if (s.minDurationSec > 0 || s.maxDurationSec > 0) {
            if (f.length() > 0) f.append("；");
            if (s.minDurationSec > 0 && s.maxDurationSec > 0) {
                f.append("时长 ").append(s.minDurationSec).append("–").append(s.maxDurationSec).append(" 秒");
            } else if (s.minDurationSec > 0) {
                f.append("时长 ≥ ").append(s.minDurationSec).append(" 秒");
            } else {
                f.append("时长 ≤ ").append(s.maxDurationSec).append(" 秒");
            }
        }
        if (s.skipShorts) {
            if (f.length() > 0) f.append("；");
            f.append("跳过 Shorts");
        }
        if (s.skipLiveReplay) {
            if (f.length() > 0) f.append("；");
            f.append("跳过直播回放");
        }
        if (s.maxPerRun > 0 && s.maxPerRun != 50) {
            if (f.length() > 0) f.append("；");
            f.append("每次最多 ").append(s.maxPerRun).append(" 条");
        }
        if (f.length() > 0) sb.append("\n筛选：").append(f);
        if (s.nameTemplate != null && !s.nameTemplate.trim().isEmpty()) {
            sb.append("\n命名：").append(s.nameTemplate.trim());
        }
        return sb.toString();
    }

    private static String autoSubStatusText(Automation.Sub s) {
        if (s.lastRunAt <= 0) return "尚未运行";
        String st = s.lastStatus == null ? "" : s.lastStatus.toLowerCase(Locale.ROOT);
        String label;
        switch (st) {
            case "ok": label = "成功"; break;
            case "idle": label = "无更新"; break;
            case "error": label = "失败"; break;
            case "": label = "已运行"; break;
            default: label = s.lastStatus; break;
        }
        StringBuilder sb = new StringBuilder("上次 ").append(formatAutoTime(s.lastRunAt))
                .append(" · ").append(label);
        if (s.lastAdded > 0) sb.append(" · 新增 ").append(s.lastAdded).append(" 条");
        if (s.lastError != null && !s.lastError.trim().isEmpty()) {
            sb.append(" · ").append(s.lastError.trim());
        }
        return sb.toString();
    }

    private static String autoSchedStatusLabel(String status) {
        String st = status == null ? "" : status.toLowerCase(Locale.ROOT);
        switch (st) {
            case "pending": return "待执行";
            case "queued": return "已入队";
            case "done": return "已完成";
            case "error": return "失败";
            case "": return "待执行";
            default: return status;
        }
    }

    private static String autoSchedMetaText(Automation.Sched s) {
        String kind = "audio".equalsIgnoreCase(s.kind) ? "仅音频" : "视频";
        String st = s.status == null ? "" : s.status.toLowerCase(Locale.ROOT);
        String cron = s.cron == null ? "" : s.cron.trim();
        String tz = s.timezone == null || s.timezone.trim().isEmpty()
                ? "Asia/Shanghai" : s.timezone.trim();
        String time;
        if (!cron.isEmpty()) {
            if ("queued".equals(st)) {
                time = "cron " + cron + "（" + tz + "）· 已入队 " + formatAutoTime(s.runAt);
            } else if ("error".equals(st)) {
                time = "cron " + cron + "（" + tz + "）· 上次执行 " + formatAutoTime(s.runAt);
            } else if ("pending".equals(st)) {
                time = "cron " + cron + "（" + tz + "）· 下次 " + formatAutoTime(s.runAt);
            } else {
                time = "cron " + cron + "（" + tz + "）· " + formatAutoTime(s.runAt);
            }
        } else if ("queued".equals(st)) {
            time = "单次 · " + formatAutoTime(s.runAt) + " · 已入队";
        } else if ("done".equals(st)) {
            time = "单次 · " + formatAutoTime(s.runAt) + " · 已完成";
        } else if ("error".equals(st)) {
            time = "单次 · " + formatAutoTime(s.runAt) + " · 执行失败";
        } else {
            time = "单次 · " + formatAutoTime(s.runAt)
                    + (s.runAt > 0 && s.runAt <= System.currentTimeMillis() ? "（即将执行）" : "");
        }
        return kind + " · " + time;
    }

    private static String autoSchedDetail(Automation.Sched s) {
        String st = s.status == null ? "" : s.status.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        if (s.taskId != null && !s.taskId.trim().isEmpty()) {
            sb.append("下载任务：").append(s.taskId.trim());
        }
        String err = s.error == null ? "" : s.error.trim();
        if (!err.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("error".equals(st) ? err : "备注：" + err);
        }
        return sb.toString();
    }

    private void bindLocal() {
        localGrid = pageLocal.findViewById(R.id.local_grid);
        localEmpty = pageLocal.findViewById(R.id.local_empty);
        localSummary = pageLocal.findViewById(R.id.local_summary);
        localEmptyTitle = pageLocal.findViewById(R.id.local_empty_title);
        localEmptySub = pageLocal.findViewById(R.id.local_empty_sub);
        GridLayoutManager localLm = new GridLayoutManager(this, 3);
        localLm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                return localAdapter != null && localAdapter.isHeaderPosition(position) ? 3 : 1;
            }
        });
        localGrid.setLayoutManager(localLm);
        localAdapter = new MediaAdapter(new ArrayList<>(), false);
        localGrid.setAdapter(localAdapter);
        localEmpty.setVisibility(View.VISIBLE);
        pageLocal.findViewById(R.id.local_scan).setOnClickListener(v -> {
            switchPage(PAGE_SCAN);
            startScan();
        });
        pageLocal.findViewById(R.id.local_back).setOnClickListener(v -> switchPage(PAGE_ME));
        pageLocal.findViewById(R.id.local_more).setOnClickListener(v -> showLocalMenu(v));

        localSearch = pageLocal.findViewById(R.id.local_search);
        localFilters = pageLocal.findViewById(R.id.local_filters);
        localGroups = pageLocal.findViewById(R.id.local_groups);
        localGroup = prefs.getInt("local_group_mode", LOCAL_GROUP_NONE);
        if (localGroup < LOCAL_GROUP_NONE || localGroup > LOCAL_GROUP_ARTIST) localGroup = LOCAL_GROUP_NONE;
        View clearSearch = pageLocal.findViewById(R.id.local_search_clear);
        if (localSearch != null) {
            localSearch.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(android.text.Editable s) {
                    localQuery = s.toString().trim().toLowerCase();
                    if (clearSearch != null) {
                        clearSearch.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                    }
                    renderLocal();
                }
            });
        }
        if (clearSearch != null) {
            clearSearch.setOnClickListener(v -> {
                if (localSearch != null) localSearch.setText("");
            });
        }
        int[] tabIds = {R.id.local_tab_all, R.id.local_tab_video, R.id.local_tab_audio, R.id.local_tab_image};
        int[] tabTypes = {-1, TYPE_VIDEO, TYPE_AUDIO, TYPE_IMAGE};
        for (int i = 0; i < tabIds.length; i++) {
            final int type = tabTypes[i];
            View tab = pageLocal.findViewById(tabIds[i]);
            if (tab != null) {
                tab.setOnClickListener(v -> {
                    localType = type;
                    refreshLocalFilterColors();
                    renderLocal();
                });
            }
        }
        int[] groupIds = {R.id.local_group_none, R.id.local_group_folder,
                R.id.local_group_album, R.id.local_group_artist};
        for (int i = 0; i < groupIds.length; i++) {
            final int group = i;
            View tab = pageLocal.findViewById(groupIds[i]);
            if (tab != null) {
                tab.setOnClickListener(v -> {
                    localGroup = group;
                    prefs.edit().putInt("local_group_mode", group).apply();
                    refreshLocalFilterColors();
                    renderLocal();
                });
            }
        }
    }

    private void refreshLocalFilterColors() {
        int[] tabIds = {R.id.local_tab_all, R.id.local_tab_video, R.id.local_tab_audio, R.id.local_tab_image};
        int[] tabTypes = {-1, TYPE_VIDEO, TYPE_AUDIO, TYPE_IMAGE};
        for (int i = 0; i < tabIds.length; i++) {
            TextView tab = pageLocal.findViewById(tabIds[i]);
            if (tab == null) continue;
            boolean on = localType == tabTypes[i];
            tab.setTextColor(on ? P.accentInk : P.dim);
            tab.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tab.setBackground(on ? softPill() : null);
        }
        int[] groupIds = {R.id.local_group_none, R.id.local_group_folder,
                R.id.local_group_album, R.id.local_group_artist};
        for (int i = 0; i < groupIds.length; i++) {
            TextView tab = pageLocal.findViewById(groupIds[i]);
            if (tab == null) continue;
            boolean on = localGroup == i;
            tab.setTextColor(on ? P.accentInk : P.dim);
            tab.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tab.setBackground(on ? softPill() : null);
        }
    }

    private android.graphics.drawable.GradientDrawable softPill() {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(P.card);
        g.setCornerRadius(dp(13));
        return g;
    }

    private void bindVideos() {
        videoGrid = pageVideos.findViewById(R.id.video_grid);
        videoEmpty = pageVideos.findViewById(R.id.video_empty);
        videoGrid.setLayoutManager(new GridLayoutManager(this, 3));
        videoAdapter = new MediaAdapter(new ArrayList<>(), true);
        videoGrid.setAdapter(videoAdapter);
        pageVideos.findViewById(R.id.video_back).setOnClickListener(v -> switchPage(PAGE_LOCAL));
    }

    private void bindScan() {
        scanStatus = pageScan.findViewById(R.id.scan_status);
        scanCount = pageScan.findViewById(R.id.scan_count);
        scanScope = pageScan.findViewById(R.id.scan_scope);
        scanProgress = pageScan.findViewById(R.id.scan_progress);
        scanBtnProgress = pageScan.findViewById(R.id.scan_btn_progress);
        btnScanStart = pageScan.findViewById(R.id.btn_scan_start);
        pageScan.findViewById(R.id.scan_close).setOnClickListener(v -> switchPage(PAGE_LOCAL));
        btnScanStart.setOnClickListener(v -> startScan());
        pageScan.findViewById(R.id.btn_scan_custom).setOnClickListener(v -> showScanDirPicker());
        pageScan.findViewById(R.id.btn_scan_filter).setOnClickListener(v -> showScanFilter());
        updateScanScope();
    }

    private void bindFiles() {
        filesList = pageFiles.findViewById(R.id.files_list);
        filesEmpty = pageFiles.findViewById(R.id.files_empty);
        filesTotal = pageFiles.findViewById(R.id.files_total);
        filesManage = pageFiles.findViewById(R.id.files_manage);
        filesList.setLayoutManager(new LinearLayoutManager(this));
        fileAdapter = new FileAdapter(new ArrayList<>());
        filesList.setAdapter(fileAdapter);
        pageFiles.findViewById(R.id.files_back).setOnClickListener(v -> switchPage(PAGE_ME));
        filesManage.setOnClickListener(v -> {
            // 长按多选时右上角从「管理」切成「全选」，底部只保留删除/取消。
            if (selectionMode && selectionOwner == PAGE_FILES) selectAll();
            else showFileManageMenu();
        });
    }

    private void bindStorage() {
        stCount = pageStorage.findViewById(R.id.st_count);
        stSize = pageStorage.findViewById(R.id.st_size);
        stCache = pageStorage.findViewById(R.id.st_cache);
        pageStorage.findViewById(R.id.storage_back).setOnClickListener(v -> switchPage(PAGE_ME));
        btnClearCache = pageStorage.findViewById(R.id.btn_clear_cache);
        btnClearAll = pageStorage.findViewById(R.id.btn_clear_all);
        clearCacheProgress = pageStorage.findViewById(R.id.clear_cache_progress);
        clearAllProgress = pageStorage.findViewById(R.id.clear_all_progress);
        btnClearCache.setOnClickListener(v -> clearCache());
        btnClearAll.setOnClickListener(v -> clearAllDownloads());
        pageStorage.findViewById(R.id.row_files).setOnClickListener(v -> switchPage(PAGE_FILES));
        stTrash = pageStorage.findViewById(R.id.st_trash);
        stRules = pageStorage.findViewById(R.id.st_rules);
        pageStorage.findViewById(R.id.row_trash).setOnClickListener(v -> showTrashDialog());
        pageStorage.findViewById(R.id.row_stats).setOnClickListener(v -> showStorageStats());
        pageStorage.findViewById(R.id.row_duplicates).setOnClickListener(v -> scanDuplicates());
        pageStorage.findViewById(R.id.row_m3u).setOnClickListener(v -> showM3uDialog());
        pageStorage.findViewById(R.id.row_rules).setOnClickListener(v -> showRulesDialog());
    }

    /**
     * 内置浏览器（沙箱 WebView）。
     *
     * 隔离原则：网页只是「不可信内容」，绝不能借 VSP 触达手机本地。
     * - 禁用 file:// / content:// 访问，禁用 JS 自动开窗，禁用自动下载；
     * - 导航只放行 http(s)，intent/market/tel 等拉起外部 App 的协议一律拦截；
     * - 下载请求不交给系统 DownloadManager，转成我们自己的安全队列；
     * - Cookie / 缓存独立在 app 私有目录，一键可清空；
     * - shouldInterceptRequest 被动嗅探媒体直链（不执行网页 JS 注入，避免双向桥）。
     */
    private void bindBrowser() {
        browserViewHost = pageBrowser.findViewById(R.id.browser_view_host);
        browserNavBack = pageBrowser.findViewById(R.id.browser_back);
        browserNavForward = pageBrowser.findViewById(R.id.browser_forward);
        browserUrl = pageBrowser.findViewById(R.id.browser_url);
        browserProgress = pageBrowser.findViewById(R.id.browser_progress);
        browserResList = pageBrowser.findViewById(R.id.browser_res_list);
        browserResTitle = pageBrowser.findViewById(R.id.browser_res_title);
        browserResEmpty = pageBrowser.findViewById(R.id.browser_res_empty);
        browserResFloat = pageBrowser.findViewById(R.id.browser_res_float);
        browserResHeader = pageBrowser.findViewById(R.id.browser_res_header);
        browserResHide = pageBrowser.findViewById(R.id.browser_res_hide);
        browserResClose = pageBrowser.findViewById(R.id.browser_res_close);
        browserResFab = pageBrowser.findViewById(R.id.browser_res_fab);

        // ---------- 底部导航：按钮只对当前窗口生效 ----------
        browserNavBack.setOnClickListener(v -> { if (browserView != null) browserView.goBack(); });
        browserNavForward.setOnClickListener(v -> { if (browserView != null) browserView.goForward(); });
        pageBrowser.findViewById(R.id.browser_tabs).setOnClickListener(v -> showBrowserWindows());
        pageBrowser.findViewById(R.id.browser_home).setOnClickListener(v -> {
            if (browserView != null) browserView.loadUrl(BROWSER_HOME_URL);
        });

        // ---------- 地址栏：网址直接打开，其它当搜索词走搜索引擎 ----------
        // 不再做逐字符过滤：中文搜索词（如「广西大学」）必须能完整输入。
        // 危险协议由 normalizeBrowserUrl + handleBrowserNavigation 两道闸统一拦截。
        Runnable go = () -> {
            String input = browserUrl.getText().toString().trim();
            if (input.isEmpty()) return;
            String url = normalizeBrowserUrl(input);
            if (url == null) {
                Toast.makeText(this, "请输入网址或搜索词", Toast.LENGTH_SHORT).show();
                return;
            }
            dismissKeyboard();
            if (browserView != null) browserView.loadUrl(url);
        };
        pageBrowser.findViewById(R.id.browser_go).setOnClickListener(v -> go.run());
        browserUrl.setOnEditorActionListener((v, actionId, event) -> {
            go.run();
            return true;
        });
        // 顶部返回栏已移除，返回浏览器页用系统返回键/手势（onBackPressed 里回「我的」）

        // 地址栏左侧的返回：直接回全能工具箱，网页与窗口都留在后台不销毁
        pageBrowser.findViewById(R.id.browser_exit).setOnClickListener(v -> {
            saveBrowserState();
            switchPage(PAGE_ME);
        });

        // ---------- 资源浮窗 ----------
        browserResAdapter = new BrowserResAdapter();
        browserResList.setLayoutManager(new LinearLayoutManager(this));
        browserResList.setAdapter(browserResAdapter);
        // 收起成小圆钮
        browserResHide.setOnClickListener(v -> collapseBrowserRes());
        // 关闭并删除已嗅探资源
        browserResClose.setOnClickListener(v -> {
            browserResDismissed = true;
            clearBrowserResources();
            browserResFloat.setVisibility(View.GONE);
            browserResFab.setVisibility(View.GONE);
        });
        // 小圆钮点一下重新展开
        browserResFab.setOnClickListener(v -> {
            browserResDismissed = false;
            showBrowserRes();
        });
        // 拖动浮窗：只响应标题栏，避免和列表滚动冲突
        makeBrowserResDraggable(browserResHeader, browserResFloat);
        makeBrowserResDraggable(browserResFab, browserResFab);

        // 上次退出时看到的页面：冷启动直接恢复，不留一个空白窗口
        boolean restored = restoreBrowserState();
        if (!restored) openBrowserWindow(BROWSER_HOME_URL);
    }

    /** 当前所有窗口的地址 + 正在看的窗口，退出浏览器或切后台时落盘 */
    private void saveBrowserState() {
        if (prefs == null || browserWindows.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray();
            for (BrowserWindow win : browserWindows) {
                String u = win.url;
                if (u == null || u.isEmpty() || "about:blank".equals(u)) continue;
                arr.put(u);
            }
            if (arr.length() == 0) return;
            prefs.edit()
                    .putString("browser_urls", arr.toString())
                    .putInt("browser_active", Math.max(0, browserWindowIndex))
                    .apply();
        } catch (Throwable ignored) { }
    }

    /** 恢复上次的窗口列表；没有记录时返回 false，由调用方打开首页 */
    private boolean restoreBrowserState() {
        if (prefs == null) return false;
        try {
            String raw = prefs.getString("browser_urls", "");
            if (raw == null || raw.isEmpty()) return false;
            JSONArray arr = new JSONArray(raw);
            java.util.List<String> urls = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length() && urls.size() < 4; i++) {
                String u = arr.optString(i, "");
                if (u.startsWith("http://") || u.startsWith("https://")) urls.add(u);
            }
            if (urls.isEmpty()) return false;
            for (String u : urls) openBrowserWindow(u);
            int active = prefs.getInt("browser_active", 0);
            if (active > 0 && active < browserWindows.size()) {
                // 不能先把 browserView 置空：attachBrowserWindow 靠它把上一个 WebView 从宿主里摘掉，
                // 置空会让多个页面叠在同一个 FrameLayout 里。
                attachBrowserWindow(active);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 创建一个遵循沙箱规则的 WebView，每个窗口各持一个实例、各自独立历史 */
    private android.webkit.WebView createBrowserView() {
        final android.webkit.WebView view = new android.webkit.WebView(this);
        // ---------- WebView 沙箱加固 ----------
        android.webkit.WebSettings ws = view.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setAllowFileAccess(false);                       // 禁止 file://
        ws.setAllowContentAccess(false);                    // 禁止 content://
        ws.setJavaScriptCanOpenWindowsAutomatically(false); // 禁止 window.open 弹窗
        ws.setGeolocationEnabled(false);                    // 不给定位
        ws.setSaveFormData(false);
        // 现代站点（如 Gitee、掘金、知乎）几乎都依赖 localStorage / IndexedDB 才能渲染，
        // 关掉 DOM 存储会表现为「一直白屏或跳到登录页」，因此这里必须开启。
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(true);       // 禁止网页自动播放声音
        // 只做内存缓存：不落盘、不残留，同时避免每次导航都全量重新下载静态资源
        ws.setCacheMode(android.webkit.WebSettings.LOAD_DEFAULT);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setSupportZoom(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                // 部分站点把 http 资源嵌在 https 页面里，默认策略会整段拦掉
                ws.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            } catch (Throwable ignored) { }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { ws.setSafeBrowsingEnabled(true); } catch (Throwable ignored) { }
        }
        // 用系统 WebView 自带的 Chrome UA。之前尾部拼了 "VSPBrowser/1.0 (sandboxed)"，
        // 会被部分站点的风控当成非浏览器直接拒绝（Gitee 就是其中之一）。
        view.setVerticalScrollBarEnabled(true);
        view.setHorizontalScrollBarEnabled(false);

        view.setWebViewClient(new android.webkit.WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(android.webkit.WebView v,
                                                    android.webkit.WebResourceRequest request) {
                return handleBrowserNavigation(request.getUrl().toString());
            }
            @Override
            public boolean shouldOverrideUrlLoading(android.webkit.WebView v, String url) {
                return handleBrowserNavigation(url);
            }
            @Override
            public void onPageStarted(android.webkit.WebView v, String url, android.graphics.Bitmap favicon) {
                BrowserWindow win = windowOf(v);
                if (win != null) win.url = url;
                long token = ++browserNavToken;
                browserSeen.clear();
                ui.post(() -> {
                    if (v != browserView || token != browserNavToken) return;
                    browserResDismissed = false;
                    clearBrowserResources();
                    browserUrl.setText(url);
                    browserProgress.setVisibility(View.VISIBLE);
                    refreshBrowserNav();
                });
            }
            @Override
            public void onPageFinished(android.webkit.WebView v, String url) {
                BrowserWindow win = windowOf(v);
                if (win != null) win.url = url;
                ui.post(() -> {
                    if (v != browserView) return;
                    browserProgress.setVisibility(View.GONE);
                    applyBrowserSilent(); // 静音模式下压住网页视频
                    refreshBrowserNav();
                });
                saveBrowserState(); // 自动记住当前访问的网页
                scanPageHtml(v, url);
            }
            @Override
            public void doUpdateVisitedHistory(android.webkit.WebView v, String url, boolean isReload) {
                ui.post(() -> { if (v == browserView) refreshBrowserNav(); });
            }
            @Override
            public void onReceivedError(android.webkit.WebView v, int code, String desc, String failingUrl) {
                ui.post(() -> { if (v == browserView) browserProgress.setVisibility(View.GONE); });
            }
            /** 被动嗅探：只记录直链，返回 null 表示不拦截、网页照常加载 */
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(android.webkit.WebView v,
                                                                             android.webkit.WebResourceRequest request) {
                try {
                    String url = request.getUrl().toString();
                    String mime = request.getRequestHeaders() != null
                            ? request.getRequestHeaders().get("Accept") : null;
                    BrowserResource res = classifyBrowserResource(url, mime);
                    if (res != null) offerBrowserResource(res);
                } catch (Throwable ignored) { }
                return null;
            }
        });

        view.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public void onProgressChanged(android.webkit.WebView v, int progress) {
                ui.post(() -> {
                    if (v != browserView) return;
                    browserProgress.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
                    browserProgress.setProgress(progress);
                });
            }
            @Override
            public void onReceivedTitle(android.webkit.WebView v, String title) {
                BrowserWindow win = windowOf(v);
                if (win != null && title != null && !title.trim().isEmpty()) win.title = title;
            }
        });

        // 拦截下载：不让网页把 APK / 任意文件塞进公共存储，转成我们自己的安全队列
        view.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) -> {
            BrowserResource res = classifyBrowserResource(url, mimeType);
            if (res == null) {
                ui.post(() -> Toast.makeText(this, "已拦截不安全的下载请求", Toast.LENGTH_SHORT).show());
                return;
            }
            ui.post(() -> downloadBrowserResource(res));
        });
        return view;
    }

    private BrowserWindow windowOf(android.webkit.WebView view) {
        for (BrowserWindow w : browserWindows) if (w.view == view) return w;
        return null;
    }

    /** 新建窗口并立刻切过去 */
    private void openBrowserWindow(String url) {
        String target = (url == null || url.isEmpty()) ? BROWSER_HOME_URL : url;
        android.webkit.WebView view = createBrowserView();
        BrowserWindow win = new BrowserWindow(view);
        win.url = target;
        browserWindows.add(win);
        attachBrowserWindow(browserWindows.size() - 1);
        view.loadUrl(target);
    }

    /** 把某个窗口挂到界面上，并清理只属于上一个窗口的临时状态 */
    private void attachBrowserWindow(int index) {
        BrowserWindow win = browserWindows.get(index);
        if (browserView != null && browserViewHost.indexOfChild(browserView) >= 0) {
            browserViewHost.removeView(browserView);
        }
        browserWindowIndex = index;
        browserView = win.view;
        browserViewHost.addView(win.view, new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        browserUrl.setText(win.url.isEmpty() ? BROWSER_HOME_URL : win.url);
        browserNavToken++;
        browserSeen.clear();
        if (browserResAdapter != null) clearBrowserResources();
        browserResDismissed = false;
        browserResFloat.setVisibility(View.GONE);
        browserResFab.setVisibility(View.GONE);
        browserProgress.setVisibility(View.GONE);
        applyBrowserSilent();
        refreshBrowserNav();
    }

    private void switchBrowserWindow(int index) {
        if (index < 0 || index >= browserWindows.size() || index == browserWindowIndex) return;
        attachBrowserWindow(index);
    }

    /** 窗口列表里的「关闭当前窗口」；至少保留一个窗口 */
    private void closeBrowserWindow(int index) {
        if (index < 0 || index >= browserWindows.size()) return;
        if (browserWindows.size() == 1) {
            Toast.makeText(this, "至少保留一个窗口", Toast.LENGTH_SHORT).show();
            return;
        }
        BrowserWindow win = browserWindows.get(index);
        if (browserViewHost.indexOfChild(win.view) >= 0) browserViewHost.removeView(win.view);
        win.view.setWebViewClient(null);
        win.view.setWebChromeClient(null);
        win.view.destroy();
        browserWindows.remove(index);
        if (index == browserWindowIndex) {
            int next = Math.min(index, browserWindows.size() - 1);
            browserView = null;
            attachBrowserWindow(next);
        } else if (index < browserWindowIndex) {
            browserWindowIndex--;
        }
        saveBrowserState();
        refreshBrowserNav();
    }

    /** 上一级 / 下一级按钮只在对应历史存在时出现 */
    private void refreshBrowserNav() {
        if (browserNavBack == null || browserNavForward == null) return;
        boolean back = browserView != null && browserView.canGoBack();
        boolean forward = browserView != null && browserView.canGoForward();
        browserNavBack.setVisibility(back ? View.VISIBLE : View.GONE);
        browserNavForward.setVisibility(forward ? View.VISIBLE : View.GONE);
        if (P != null) {
            browserNavBack.setColorFilter(back ? P.icon : P.dim);
            browserNavForward.setColorFilter(forward ? P.icon : P.dim);
        }
    }

    /** 窗口切换：每个窗口的真实 WebView 缩放成缩略图，直接看到页面内容而不是文字 */
    private void showBrowserWindows() {
        if (P == null || browserViewHost == null) return;
        final int screenW = getResources().getDisplayMetrics().widthPixels;
        final int screenH = getResources().getDisplayMetrics().heightPixels;
        int hostW = browserViewHost.getWidth();
        int hostH = browserViewHost.getHeight();
        if (hostW <= 0) hostW = screenW;
        if (hostH <= 0) hostH = (int) (screenH * 0.7f);

        final int pad = dp(14);
        final int gap = dp(10);
        // 只有一个窗口时铺满整行：两列布局会留一个空格子，看着像没加载完
        final boolean single = browserWindows.size() <= 1;
        final int columns = single ? 1 : 2;
        int dialogW = single ? Math.min(dp(320), (int) (screenW * 0.76f))
                : Math.min(dp(560), (int) (screenW * 0.92f));
        final int cellW = (dialogW - pad * 2 - gap * (columns - 1)) / columns;
        int ch = (int) (cellW * (columns == 1 ? 1.15f : 1.45f));
        final int cellH = Math.min(ch, (int) (screenH * 0.55f));

        // 先把所有窗口从宿主里摘出来，等会儿按缩略图大小逐个挂进格子
        for (BrowserWindow win : browserWindows) {
            if (win.view.getParent() instanceof ViewGroup) {
                ((ViewGroup) win.view.getParent()).removeView(win.view);
            }
            win.view.setPivotX(0f);
            win.view.setPivotY(0f);
            win.view.setScaleX(1f);
            win.view.setScaleY(1f);
        }

        final android.app.Dialog dialog = new android.app.Dialog(dialogContext());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(updateRoundRect(P.card, dp(18), 1, P.divider));
        box.setClipToOutline(true);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("浏览器窗口 · " + browserWindows.size());
        title.setTextColor(P.text);
        title.setTextSize(16);
        title.setPadding(0, 0, 0, dp(10));
        box.addView(title);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);

        final int[] pending = {-1};
        for (int i = 0; i < browserWindows.size(); i += columns) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = gap;
            row.setLayoutParams(rowLp);
            for (int c = 0; c < columns; c++) {
                int idx = i + c;
                if (idx >= browserWindows.size()) {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(cellW, cellH);
                    if (c == 1) slp.leftMargin = gap;
                    spacer.setLayoutParams(slp);
                    row.addView(spacer);
                    continue;
                }
                BrowserWindow win = browserWindows.get(idx);
                boolean active = idx == browserWindowIndex;

                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        cellW, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (c == 1) ilp.leftMargin = gap;
                item.setLayoutParams(ilp);

                FrameLayout cell = new FrameLayout(this);
                cell.setLayoutParams(new LinearLayout.LayoutParams(cellW, cellH));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(active ? P.soft : P.card);
                bg.setCornerRadius(dp(12));
                bg.setStroke(dp(active ? 2 : 1), active ? P.accent : P.divider);
                cell.setBackground(bg);
                cell.setClipToOutline(true);

                cell.addView(win.view, new FrameLayout.LayoutParams(hostW, hostH));
                win.view.setPivotX(0f);
                win.view.setPivotY(0f);
                win.view.setScaleX((float) cellW / hostW);
                win.view.setScaleY((float) cellH / hostH);
                item.addView(cell);

                String name = (win.title == null || win.title.trim().isEmpty()) ? "新窗口" : win.title;
                TextView caption = new TextView(this);
                caption.setText(name);
                caption.setTextColor(active ? P.accentInk : P.text);
                caption.setTextSize(11);
                caption.setSingleLine(true);
                caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
                caption.setPadding(dp(4), dp(6), dp(4), dp(2));
                item.addView(caption, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                final int target = idx;
                item.setOnClickListener(v -> {
                    pending[0] = target;
                    dialog.dismiss();
                });
                row.addView(item);
            }
            grid.addView(row);
        }
        scroll.addView(grid, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int rows = (browserWindows.size() + columns - 1) / columns;
        int contentH = rows * (cellH + dp(26) + gap);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.min((int) (screenH * 0.62f), contentH)));
        box.addView(scroll);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(10), 0, 0);
        TextView btnNew = browserDialogAction("新建窗口", P.accentInk, v -> {
            openBrowserWindow(BROWSER_HOME_URL);
            dialog.dismiss();
        });
        TextView btnClose = browserDialogAction("关闭当前", P.danger, v -> {
            pending[0] = -2;
            dialog.dismiss();
        });
        TextView btnCancel = browserDialogAction("取消", P.dim, v -> dialog.dismiss());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        btnNew.setLayoutParams(ap);
        btnClose.setLayoutParams(ap);
        btnCancel.setLayoutParams(ap);
        actions.addView(btnNew);
        actions.addView(btnClose);
        actions.addView(btnCancel);
        box.addView(actions);

        dialog.setOnDismissListener(d -> {
            // 关掉缩略图后把视图从格子里摘下来，恢复原始尺寸再挂回网页容器
            for (BrowserWindow win : browserWindows) {
                if (win.view.getParent() instanceof ViewGroup) {
                    ((ViewGroup) win.view.getParent()).removeView(win.view);
                }
                win.view.setPivotX(0f);
                win.view.setPivotY(0f);
                win.view.setScaleX(1f);
                win.view.setScaleY(1f);
            }
            int action = pending[0];
            if (action == -2 && browserWindows.size() > 1) {
                closeBrowserWindow(browserWindowIndex);
                return;
            }
            int target = (action >= 0 && action < browserWindows.size()) ? action : browserWindowIndex;
            browserView = null;
            if (target >= 0 && target < browserWindows.size()) attachBrowserWindow(target);
        });

        dialog.setContentView(box);
        dialog.show();
        try {
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                w.setLayout(dialogW, ViewGroup.LayoutParams.WRAP_CONTENT);
            }
        } catch (Throwable ignored) {
        }
    }

    private TextView browserDialogAction(String text, int color, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(14);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setPadding(dp(6), dp(10), dp(6), dp(10));
        tv.setOnClickListener(click);
        return tv;
    }

    /** 让浮窗（或小圆钮）随触摸拖动，限制在网页区范围内 */
    private void makeBrowserResDraggable(View handle, final View target) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            int startX, startY;
            float originX, originY;
            boolean moved = false;
            @Override public boolean onTouch(View v, android.view.MotionEvent ev) {
                switch (ev.getAction()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        startX = (int) ev.getRawX();
                        startY = (int) ev.getRawY();
                        originX = target.getX();
                        originY = target.getY();
                        moved = false;
                        // 返回 false：不吞掉点击， ImageButton 子控件照常可点
                        return false;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (!moved && Math.abs(ev.getRawX() - startX) < 6
                                && Math.abs(ev.getRawY() - startY) < 6) return false;
                        moved = true;
                        android.view.ViewParent parent = target.getParent();
                        if (!(parent instanceof View)) return true;
                        View p = (View) parent;
                        float nx = originX + (ev.getRawX() - startX);
                        float ny = originY + (ev.getRawY() - startY);
                        nx = Math.max(0, Math.min(nx, p.getWidth() - target.getWidth()));
                        ny = Math.max(0, Math.min(ny, p.getHeight() - target.getHeight()));
                        target.setX(nx);
                        target.setY(ny);
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        return moved; // 拖动过就吞掉抬手，避免误触发点击
                    default:
                        return moved;
                }
            }
        });
    }

    /** 媒体资源 URL / MIME 分类：像视频/音频就返回条目，否则 null。 */
    private static final String[] MEDIA_EXTS = {
            ".mp4", ".mkv", ".webm", ".mov", ".m4v", ".avi", ".flv", ".wmv", ".ts",
            ".m3u8", ".mpd", ".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus"
    };
    private BrowserResource classifyBrowserResource(String url, String hintMime) {
        if (url == null) return null;
        try {
            String low = url.toLowerCase(java.util.Locale.ROOT);
            int q = low.indexOf('?');
            String path = q > 0 ? low.substring(0, q) : low;
            boolean video = false, audio = false;
            for (String ext : MEDIA_EXTS) {
                if (path.endsWith(ext)) {
                    if (ext.equals(".m3u8") || ext.equals(".mpd") || ext.equals(".mp4")
                            || ext.equals(".mkv") || ext.equals(".webm") || ext.equals(".mov")
                            || ext.equals(".m4v") || ext.equals(".avi") || ext.equals(".flv")
                            || ext.equals(".wmv") || ext.equals(".ts")) video = true;
                    else audio = true;
                    break;
                }
            }
            // MIME 兜底（CDN 直链常无扩展名）
            if (!video && !audio && hintMime != null) {
                String m = hintMime.toLowerCase(java.util.Locale.ROOT);
                if (m.startsWith("video/") || m.contains("mpegurl") || m.contains("dash+xml")) video = true;
                else if (m.startsWith("audio/")) audio = true;
            }
            if (!video && !audio) return null;
            // 过滤明显不是媒体的：favicon、logo、小图标
            if (path.contains("favicon") || path.contains("logo") || path.contains("icon")) return null;
            String name = mediaNameFromUrl(url);
            return new BrowserResource(url, name, video);
        } catch (Throwable t) {
            return null;
        }
    }

    private String mediaNameFromUrl(String url) {
        try {
            String p = android.net.Uri.parse(url).getLastPathSegment();
            if (p == null || p.isEmpty()) return "媒体资源";
            return android.net.Uri.decode(p);
        } catch (Throwable t) {
            return "媒体资源";
        }
    }

    /** 从后台线程调用，切回 UI 线程去重入列 */
    private void offerBrowserResource(BrowserResource res) {
        if (res == null || res.url == null) return;
        if (!browserSeen.add(res.url)) return;
        ui.post(() -> {
            // 二次去重（UI 线程），并限制最多 60 条，防止长页面刷爆
            for (BrowserResource b : browserResources) if (b.url.equals(res.url)) return;
            browserResources.add(res);
            if (browserResources.size() > 60) browserResources.remove(0);
            refreshBrowserResUi();
            // 嗅探到资源自动弹出浮窗（用户主动关闭前）
            if (!browserResDismissed) showBrowserRes();
        });
    }

    private void clearBrowserResources() {
        browserResources.clear();
        refreshBrowserResUi();
    }

    private void refreshBrowserResUi() {
        if (browserResTitle == null) return;
        int n = browserResources.size();
        browserResTitle.setText("可下载资源 (" + n + ")");
        browserResFab.setText("资源 " + n);
        boolean empty = n == 0;
        browserResEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        browserResList.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (browserResAdapter != null) browserResAdapter.notifyDataSetChanged();
        if (empty) {
            browserResFloat.setVisibility(View.GONE);
            browserResFab.setVisibility(View.GONE);
        }
    }

    /** 展开资源浮窗并收起小圆钮 */
    private void showBrowserRes() {
        if (browserResFloat == null || browserResources.isEmpty()) return;
        browserResFloat.setVisibility(View.VISIBLE);
        browserResFab.setVisibility(View.GONE);
    }

    /** 收起成小圆钮，资源仍在，可随时点开 */
    private void collapseBrowserRes() {
        browserResFloat.setVisibility(View.GONE);
        if (!browserResources.isEmpty()) browserResFab.setVisibility(View.VISIBLE);
    }

    /** 页面加载完后读取源码里的 <video src>/<source>/<a href>，补充嗅探（纯字符串处理，不注入 JS 桥） */
    private void scanPageHtml(android.webkit.WebView view, String pageUrl) {
        final String tokenUrl = pageUrl;
        new Thread(() -> {
            try {
                if (!pyReady) return;
                String html = py.getModule("vsp").callAttr("fetch_html", tokenUrl).toString();
                if (html == null || html.isEmpty()) return;
                org.json.JSONArray arr = new org.json.JSONArray(
                        py.getModule("vsp").callAttr("scan_media_json", html, tokenUrl).toString());
                for (int i = 0; i < arr.length(); i++) {
                    String u = arr.optString(i, "");
                    if (u.isEmpty()) continue;
                    BrowserResource r = classifyBrowserResource(u, null);
                    if (r != null) offerBrowserResource(r);
                }
            } catch (Throwable ignored) { }
        }, "vsp-browser-scan").start();
    }

    /** 下载浏览器嗅探到的资源：直链走 vsp 的 url: 前缀机制，复用下载队列 */
    /** 下载命名模板，与桌面端共用同一套占位符。 */
    private String nameTemplate() {
        return prefs.getString("name_template", "{title} [{quality}]");
    }

    private void downloadBrowserResource(BrowserResource res) {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                py.getModule("vsp").callAttr("start_download", res.url, "url:" + res.url,
                        res.name, "", false, "", "", "", nameTemplate());
                keepDownloadServiceAlive();
                lastTasksJson = "";
                refreshTasks();
                ui.post(() -> Toast.makeText(this, "已加入下载队列：" + res.name, Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "下载失败：" + friendlyError(e), Toast.LENGTH_SHORT).show());
            }
        }, "vsp-browser-dl").start();
    }

    /** 浏览器资源列表适配器 */
    private class BrowserResAdapter extends RecyclerView.Adapter<BrowserResAdapter.VH> {
        class VH extends RecyclerView.ViewHolder {
            ImageView kind;
            TextView name, url, download;
            VH(View v) {
                super(v);
                kind = v.findViewById(R.id.br_kind);
                name = v.findViewById(R.id.br_name);
                url = v.findViewById(R.id.br_url);
                download = v.findViewById(R.id.br_download);
            }
        }
        @Override public VH onCreateViewHolder(ViewGroup parent, int viewType) {
            return new VH(getLayoutInflater().inflate(R.layout.item_browser_res, parent, false));
        }
        @Override public void onBindViewHolder(VH h, int pos) {
            BrowserResource r = browserResources.get(pos);
            h.kind.setImageResource(r.video ? R.drawable.ic_video : R.drawable.ic_audio);
            h.kind.setColorFilter(P.accentInk);
            h.name.setText(r.name);
            h.url.setText(r.url);
            applyThemeToTree(h.itemView);
            h.itemView.setOnClickListener(v -> {
                // 点击条目：用全屏播放器打开直链（顺带下载）
                previewPageUrl = "https://browser.local/";
                previewFormatId = "";   // 不复用上一次解析的清晰度，下载走 url: 直链
                openPlayer(r.url, r.video ? TYPE_VIDEO : TYPE_AUDIO, r.name, false, null, -1, null);
            });
            h.download.setOnClickListener(v -> downloadBrowserResource(r));
        }
        @Override public int getItemCount() { return browserResources.size(); }
    }

    /**
     * 把用户输入补成可直接导航的 http(s) URL：
     * - http(s) 开头：原样返回；
     * - 形如域名（含点、无空白无冒号）：补 https://；
     * - 其余（含中文的搜索词，如「广西大学」）：拼成 Bing 搜索，最终仍是 https，符合沙箱白名单。
     * 危险协议不会直达 —— 搜索词只被编码进查询参数，不会被当成 URL 执行。
     */
    private String normalizeBrowserUrl(String input) {
        String s = input.trim();
        if (s.isEmpty()) return null;
        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (low.startsWith("http://") || low.startsWith("https://")) return s;
        if (s.contains(".") && !s.contains(" ") && !s.contains(":")) return "https://" + s;
        try {
            return "https://www.bing.com/search?q=" + java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return "https://www.bing.com/search?q=" + s.replace(" ", "%20");
        }
    }

    /** 导航总闸：只放行 http(s)，其余（intent/market/tel/file/javascript/data…）一律拦截 */
    private boolean handleBrowserNavigation(String url) {
        if (url == null) return true;
        String low = url.toLowerCase(java.util.Locale.ROOT).trim();
        if (low.startsWith("http://") || low.startsWith("https://")) {
            browserUrl.setText(url);
            return false; // 由 WebView 自己加载
        }
        // about:blank 允许（起始空白页）
        if (low.equals("about:blank")) return false;
        Toast.makeText(this, "已拦截不安全的跳转：" + low.split(":")[0] + ":", Toast.LENGTH_SHORT).show();
        return true; // 拦截
    }

    // ---------------- 局域网互传与远控 ----------------

    private static final String PREFS_LAN = "vsp_lan";
    private static final String PREF_LAN_TRANSFER = "transfer_enabled";
    private static final String PREF_LAN_CONTROL = "control_enabled";
    private static final String PREF_LAN_NOTIFY = "notify_available";
    private static final String PREF_LAN_QUALITY = "stream_quality";
    private static final String PREF_LAN_FPS = "stream_fps";
    private static final String PREF_LAN_SYNC = "sync_enabled";
    /** 跨设备同步：本机开关（不同步给对端），以及正在进行的同步状态。 */
    private volatile boolean lanSyncEnabled = true;
    private int lanSyncGeneration;
    private boolean lanSyncing;
    private String lanAutoSyncPeerId;

    private void loadLanSettings() {
        android.content.SharedPreferences sp = getSharedPreferences(PREFS_LAN, MODE_PRIVATE);
        lanTransferEnabled = sp.getBoolean(PREF_LAN_TRANSFER, false);
        lanRemoteEnabled = sp.getBoolean(PREF_LAN_CONTROL, false);
        lanNotifyAvailable = sp.getBoolean(PREF_LAN_NOTIFY, false);
        lanQuality = LanCore.normalizeQuality(sp.getString(PREF_LAN_QUALITY, LanCore.QUALITY_HIGH));
        lanFps = LanCore.normalizeFps(sp.getInt(PREF_LAN_FPS, LanCore.FPS_120));
        lanSyncEnabled = sp.getBoolean(PREF_LAN_SYNC, true);
    }

    private void saveLanSettings() {
        getSharedPreferences(PREFS_LAN, MODE_PRIVATE).edit()
                .putBoolean(PREF_LAN_TRANSFER, lanTransferEnabled)
                .putBoolean(PREF_LAN_CONTROL, lanRemoteEnabled)
                .putBoolean(PREF_LAN_NOTIFY, lanNotifyAvailable)
                .putString(PREF_LAN_QUALITY, lanQuality)
                .putInt(PREF_LAN_FPS, lanFps)
                .putBoolean(PREF_LAN_SYNC, lanSyncEnabled)
                .apply();
    }

    private boolean lanAnyEnabled() { return lanTransferEnabled || lanRemoteEnabled; }

    /** Android 17（API 37）起访问局域网需要运行时权限；旧系统没有此限制。 */
    private boolean hasLanNetworkPermission() {
        if (Build.VERSION.SDK_INT < 37) return true;
        return checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void requestLanNetworkPermission() {
        if (lanStatusText != null) {
            lanStatusText.setVisibility(View.VISIBLE);
            lanStatusText.setText("需要「附近的设备」权限才能发现并连接局域网设备");
        }
        if (lanNetPermissionAsked) return;
        lanNetPermissionAsked = true;
        try {
            requestPermissions(new String[]{android.Manifest.permission.ACCESS_LOCAL_NETWORK},
                    REQ_LAN_NETWORK);
        } catch (Throwable ignored) { }
    }

    /** 权限被永久拒绝后系统不再弹窗，只能带用户去应用设置页手动开启。 */
    private void openLanNetworkSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            Toast.makeText(this, "请在「权限」中允许「附近的设备」", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "请到系统设置中允许「附近的设备」权限", Toast.LENGTH_LONG).show();
        }
    }

    private void ensureLan() {
        if (lan != null) return;
        if (!hasLanNetworkPermission()) {
            requestLanNetworkPermission();
            return;
        }
        lan = new LanCore(this, lanDownloadDir(), android.os.Build.MODEL, new LanCore.Callback() {
            @Override public void onDevicesChanged() { ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                renderLanDevices();
            }); }
            @Override public void onStatus(String text) { ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (lanStatusText != null) lanStatusText.setText(text);
                // 前台服务里的授权失败是异步发生的：Toast 让用户知道为什么没共享成功，
                // 而不是只看到远控页停在“等待授权”。
                if (text != null && text.startsWith("屏幕共享失败")) {
                    try { Toast.makeText(MainActivity.this, text, Toast.LENGTH_LONG).show(); }
                    catch (Throwable ignored) { }
                }
            }); }
            @Override public void onPairRequest(LanCore.PairRequest req) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    // 已连接时不再弹申请窗（底层已去重，这里再兜一层）
                    if (lan != null && lan.isConnectedTo(req.id)) return;
                    showPairRequestDialog(req);
                });
            }
            @Override public void onControlRequest(LanCore.ControlRequest req) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showControlRequestDialog(req);
                });
            }
            @Override public void onConnectionChanged() { ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                applyLanConnection();
            }); }
            @Override public void onFileIncoming(String name, long received, long total) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setLanTransfer(true, total > 0 ? (int) (received * 100 / total) : -1,
                            "正在接收：" + name);
                });
            }
            @Override public void onFileReceived(String name, long total) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setLanTransfer(false, 0, null);
                    File got = new File(lanDownloadDir(), new File(name).getName());
                    showLanReceivedNotification(name, total, got);
                    refreshStorage();
                });
            }
            @Override public void onTextReceived(String text) {
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    String shown = text == null ? "" : text.trim();
                    if (shown.length() > 40) shown = shown.substring(0, 40) + "…";
                    setLanTransfer(false, 0, null);
                    Toast.makeText(MainActivity.this,
                            "收到文本，已复制到剪贴板：" + shown, Toast.LENGTH_LONG).show();
                });
            }
            @Override public String onSyncSnapshot(String snapshotJson) {
                return handleIncomingSync(snapshotJson);
            }
        });
        lan.setFeatures(lanTransferEnabled, lanRemoteEnabled);
        ensureNotificationPermission();
        lan.start();
    }

    /** 顶栏刷新：重新发现设备；系统已记住拒绝时直接跳到应用权限设置 */
    private void refreshLanDevices() {
        if (Build.VERSION.SDK_INT >= 37 && !hasLanNetworkPermission()
                && lanNetPermissionAsked
                && !shouldShowRequestPermissionRationale(
                        android.Manifest.permission.ACCESS_LOCAL_NETWORK)) {
            openLanNetworkSettings();
            return;
        }
        lanNetPermissionAsked = false;
        ensureLan();
        renderLanDevices();
        showLanLoading();
    }

    private void bindLan() {
        loadLanSettings();

        // ---------- 列表页 ----------
        lanPairingBar = pageLan.findViewById(R.id.lan_pairing);
        lanTransferBar = pageLan.findViewById(R.id.lan_transfer_progress);
        lanDiscovery = pageLan.findViewById(R.id.lan_discovery);
        lanFooter = pageLan.findViewById(R.id.lan_footer);
        lanDeviceList = pageLan.findViewById(R.id.lan_device_list);
        lanLoading = pageLan.findViewById(R.id.lan_loading);
        tintLanLoading();
        lanStatusText = pageLan.findViewById(R.id.lan_status);
        // 设置与刷新按钮统一收到全局顶栏，互传页里不再各放一套（会互相挤、还被裁）
        if (btnLanRefresh != null) btnLanRefresh.setOnClickListener(v -> refreshLanDevices());
        if (btnLanSettings != null) btnLanSettings.setOnClickListener(v -> showLanSettingsDialog());
        View lanOffSettings = pageLan.findViewById(R.id.lan_off_settings);
        if (lanOffSettings != null) lanOffSettings.setOnClickListener(v -> showLanSettingsDialog());

        // ---------- 已连接设备页 ----------
        lanDeviceName = pageLanDevice.findViewById(R.id.lan_device_name);
        lanDeviceGlyph = pageLanDevice.findViewById(R.id.lan_device_glyph);
        lanDeviceGlyph.setColors(P.accent, Color.parseColor("#9B9B93"), Color.parseColor("#F2F2ED"));
        lanFileScroll = pageLanDevice.findViewById(R.id.lan_file_scroll);
        lanFileBar = pageLanDevice.findViewById(R.id.lan_file_bar);
        lanFileList = (LinearLayout) pageLanDevice.findViewById(R.id.lan_file_list);
        lanFileEmpty = pageLanDevice.findViewById(R.id.lan_file_empty);
        lanControlPanel = pageLanDevice.findViewById(R.id.lan_control_panel);
        lanBreadcrumbText = pageLanDevice.findViewById(R.id.lan_breadcrumb);
        lanScreen = pageLanDevice.findViewById(R.id.lan_screen);
        lanScreenFull = pageLanDevice.findViewById(R.id.lan_screen_full);
        lanFullscreenHost = pageLanDevice.findViewById(R.id.lan_fullscreen_host);
        lanVideoHost = pageLanDevice.findViewById(R.id.lan_video_host);
        lanVideoHostFull = pageLanDevice.findViewById(R.id.lan_video_host_full);
        lanVideo = pageLanDevice.findViewById(R.id.lan_video);
        lanVideoFull = pageLanDevice.findViewById(R.id.lan_video_full);
        if (lanVideo != null) lanVideo.setSurfaceTextureListener(createLanVideoSurfaceListener(false));
        if (lanVideoFull != null) lanVideoFull.setSurfaceTextureListener(createLanVideoSurfaceListener(true));
        View.OnLayoutChangeListener lanH264LayoutListener =
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (lanH264Mode) {
                        layoutLanH264Hosts();
                        updateLanH264Transforms();
                    }
                };
        if (lanScreen != null) lanScreen.addOnLayoutChangeListener(lanH264LayoutListener);
        if (lanScreenFull != null) lanScreenFull.addOnLayoutChangeListener(lanH264LayoutListener);
        // 竖屏内嵌画面四周不要纯黑：跟设备页底板 #141412 同色，只留黄色描边分隔。
        if (lanScreen != null) lanScreen.setSurfaceColor(0xFF141412);
        lanDeviceRoot = pageLanDevice.findViewById(R.id.lan_device_root);
        lanDeviceHeader = pageLanDevice.findViewById(R.id.lan_device_header);
        lanDeviceStage = pageLanDevice.findViewById(R.id.lan_device_stage);
        lanControlOverlay = pageLanDevice.findViewById(R.id.lan_control_overlay);
        lanFullscreenOverlay = pageLanDevice.findViewById(R.id.lan_fullscreen_overlay);
        lanControlLoading = pageLanDevice.findViewById(R.id.lan_control_loading);
        lanStreamFpsText = pageLanDevice.findViewById(R.id.lan_stream_fps);
        lanStreamFpsFullText = pageLanDevice.findViewById(R.id.lan_stream_fps_full);
        lanQualityTrigger = pageLanDevice.findViewById(R.id.lan_quality_trigger);
        lanQualityTriggerFull = pageLanDevice.findViewById(R.id.lan_quality_trigger_full);
        lanFpsTrigger = pageLanDevice.findViewById(R.id.lan_fps_trigger);
        lanFpsTriggerFull = pageLanDevice.findViewById(R.id.lan_fps_trigger_full);
        lanMonitorChip = null;
        lanMonitorChipFull = null;
        lanZoomChip = null;
        lanZoomChipFull = null;
        lanFullscreenButton = pageLanDevice.findViewById(R.id.lan_fullscreen);
        lanFullscreenExitButton = pageLanDevice.findViewById(R.id.lan_fullscreen_exit);
        lanScreenshotButton = pageLanDevice.findViewById(R.id.lan_screenshot_quick);
        lanScreenshotButtonFull = pageLanDevice.findViewById(R.id.lan_screenshot_full);
        lanMonitorQuick = pageLanDevice.findViewById(R.id.lan_monitor_quick);
        lanMonitorFull = pageLanDevice.findViewById(R.id.lan_monitor_full);
        lanControlsHandle = pageLanDevice.findViewById(R.id.lan_controls_handle);
        lanControlsHandleFull = pageLanDevice.findViewById(R.id.lan_controls_handle_full);
        lanControlButton = pageLanDevice.findViewById(R.id.lan_btn_control);

        // 远程控制按钮跟着设备示意图里的屏幕矩形走，而不是浮在整个预览区中间。
        if (lanDeviceStage != null) {
            lanDeviceStage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                    positionLanControlButton());
        }
        if (lanDeviceGlyph != null) {
            lanDeviceGlyph.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                    positionLanControlButton());
        }
        if (lanControlButton != null) lanControlButton.post(this::positionLanControlButton);

        pageLanDevice.findViewById(R.id.lan_device_back).setOnClickListener(v -> {
            if (lanControlling) stopLanControlAndShowDevice();
            else switchPage(PAGE_LAN);
        });
        pageLanDevice.findViewById(R.id.lan_device_more).setOnClickListener(this::showLanDeviceMenu);
        pageLanDevice.findViewById(R.id.lan_dir_up).setOnClickListener(v -> {
            if (!lanDirStack.isEmpty()) { lanDirStack.pop(); refreshLanFiles(); }
        });
        pageLanDevice.findViewById(R.id.lan_btn_upload).setOnClickListener(v -> pickLanUpload());
        View lanTextButton = pageLanDevice.findViewById(R.id.lan_btn_text);
        if (lanTextButton != null) lanTextButton.setOnClickListener(v -> showLanSendTextDialog());
        lanControlButton.setOnClickListener(v -> {
            if (lanControlling) {
                stopLanControlAndShowDevice();
            } else {
                startLanControl();
            }
        });
        lanFullscreenButton.setOnClickListener(v -> setLanFullscreen(true));
        lanFullscreenExitButton.setOnClickListener(v -> setLanFullscreen(false));
        if (lanScreenshotButton != null) lanScreenshotButton.setOnClickListener(v -> saveLanScreenshot());
        if (lanScreenshotButtonFull != null) lanScreenshotButtonFull.setOnClickListener(v -> saveLanScreenshot());
        // 远程键盘：中文 / emoji 由输入法组词后整段注入电脑焦点，回车、退格单独发送
        lanTextBar = pageLanDevice.findViewById(R.id.lan_text_bar);
        lanTextInput = pageLanDevice.findViewById(R.id.lan_text_input);
        lanTextBarFull = pageLanDevice.findViewById(R.id.lan_text_bar_full);
        lanTextInputFull = pageLanDevice.findViewById(R.id.lan_text_input_full);
        lanKeyboardQuick = pageLanDevice.findViewById(R.id.lan_keyboard_quick);
        lanKeyboardFull = pageLanDevice.findViewById(R.id.lan_keyboard_full);
        if (lanKeyboardQuick != null) lanKeyboardQuick.setOnClickListener(v -> toggleLanTextBar());
        if (lanKeyboardFull != null) lanKeyboardFull.setOnClickListener(v -> toggleLanTextBar());
        // 远程声音：只静音电脑传过来的这一路，不影响本机媒体和系统音量
        lanAudioQuick = pageLanDevice.findViewById(R.id.lan_audio_quick);
        lanAudioFull = pageLanDevice.findViewById(R.id.lan_audio_full);
        lanAudioMuted = prefs != null && prefs.getBoolean(KEY_LAN_AUDIO_MUTED, false);
        if (lanAudioQuick != null) lanAudioQuick.setOnClickListener(v -> toggleLanAudioMute());
        if (lanAudioFull != null) lanAudioFull.setOnClickListener(v -> toggleLanAudioMute());
        refreshLanAudioMuteUi();
        bindLanTextBar(lanTextBar, lanTextInput,
                R.id.lan_text_send, R.id.lan_text_back, R.id.lan_text_enter);
        bindLanTextBar(lanTextBarFull, lanTextInputFull,
                R.id.lan_text_send_full, R.id.lan_text_back_full, R.id.lan_text_enter_full);
        if (lanTextBarFull != null) {
            // 全屏是 edge-to-edge，adjustResize 不生效；把输入条顶到输入法上方。
            final int textBarBaseMargin = dp(10);
            ViewCompat.setOnApplyWindowInsetsListener(lanTextBarFull, (v, insets) -> {
                int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
                int want = Math.max(textBarBaseMargin, ime + dp(6));
                if (lp.bottomMargin != want) {
                    lp.bottomMargin = want;
                    v.setLayoutParams(lp);
                }
                return insets;
            });
        }
        if (lanMonitorQuick != null) lanMonitorQuick.setOnClickListener(v -> showLanMonitorPicker());
        if (lanMonitorFull != null) lanMonitorFull.setOnClickListener(v -> showLanMonitorPicker());
        // 退出远控统一走系统返回键；控制画面不再放红色 X，避免压住画面。
        // 画面本身只负责远控输入；唤出/收起浮层统一走右侧常驻手柄。
        lanControlsHandle.setOnClickListener(v -> toggleLanControls());
        lanControlsHandleFull.setOnClickListener(v -> toggleLanControls());
        if (lanQualityTrigger != null) lanQualityTrigger.setOnClickListener(this::showLanQualityPicker);
        if (lanQualityTriggerFull != null) lanQualityTriggerFull.setOnClickListener(this::showLanQualityPicker);
        if (lanFpsTrigger != null) lanFpsTrigger.setOnClickListener(this::showLanFpsPicker);
        if (lanFpsTriggerFull != null) lanFpsTriggerFull.setOnClickListener(this::showLanFpsPicker);
        if (lanMonitorChip != null) lanMonitorChip.setOnClickListener(v -> showLanMonitorPicker());
        if (lanMonitorChipFull != null) lanMonitorChipFull.setOnClickListener(v -> showLanMonitorPicker());
        refreshLanQualityUi();
        refreshLanFpsUi();
        refreshLanMonitorUi();
        refreshLanZoomUi();

        // 触摸手势由 RemoteScreenView 统一处理：本机立即绘制鼠标指针，
        // 新被控端用 down/move/up 实时移动鼠标；旧被控端只认 tap/swipe，抬手时合成。
        RemoteScreenView.Listener lanTouch = new RemoteScreenView.Listener() {
            @Override public void onPointerDown(float x, float y) {
                // 按下时只重置已显示浮层的计时；浮层隐藏时不要提前唤出，
                // 否则抬手切换会先显示再隐藏，看起来像闪了一下。
                pokeLanControlsIfVisible();
                if (lanLegacyPeer) {
                    lanLegacyDownX = x;
                    lanLegacyDownY = y;
                    lanLegacyMoved = false;
                } else {
                    queueLanInput("down", x, y);
                }
            }
            @Override public void onPointerMove(float x, float y) {
                if (lanLegacyPeer) {
                    if (Math.abs(x - lanLegacyDownX) > 0.012f || Math.abs(y - lanLegacyDownY) > 0.012f)
                        lanLegacyMoved = true;
                } else {
                    queueLanMove(x, y);
                }
            }
            @Override public void onPointerUp(float x, float y, boolean moved) {
                // 点画面永远只发送远控输入，不再切换浮层；浮层显隐只由右侧常驻手柄控制。
                pokeLanControlsIfVisible();
                if (lanLegacyPeer) {
                    if (lanLegacyMoved || moved)
                        sendLanLegacySwipe(lanLegacyDownX, lanLegacyDownY, x, y);
                    else
                        sendLanLegacyTap(x, y);
                } else {
                    queueLanInput("up", x, y);
                }
            }
            @Override public void onScroll(float dy) {
                if (lanLegacyPeer) return;
                pokeLanControlsIfVisible();
                queueLanWheel(dy);
            }
            @Override public void onRightClick(float x, float y) {
                if (lanLegacyPeer) return;
                // 长按期间左键已经按下：先松开，再在当前位置点右键。
                queueLanInput("up", x, y);
                queueLanInput("right", x, y);
            }
            @Override public void onTap(float x, float y) {
                if (lanLegacyPeer) {
                    sendLanLegacyTap(x, y);
                } else {
                    queueLanInput("tap", x, y);
                }
            }
            @Override public void onZoomToggleRequest() {
                toggleLanQuickZoom();
            }
            @Override public void onZoomChanged() {
                if (lanH264Mode) updateLanH264Transforms();
            }
        };
        lanScreen.setListener(lanTouch);
        lanScreenFull.setListener(lanTouch);

        applyLanToggleUi();
    }

    private void tintLanSwitch(android.widget.Switch s) {
        if (s == null) return;
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_checked},
                new int[]{}
        };
        s.setThumbTintList(new android.content.res.ColorStateList(states,
                new int[]{P.accent, P.dim}));
        s.setTrackTintList(new android.content.res.ColorStateList(states,
                new int[]{Color.argb(90, Color.red(P.accent), Color.green(P.accent), Color.blue(P.accent)),
                        P.divider}));
    }

    /** 开关状态变化：两个都关时下方完全不展示，只保留顶部开关卡片。 */
    private void applyLanToggleUi() {
        if (lanDiscovery == null) return;
        boolean any = lanAnyEnabled();
        lanDiscovery.setVisibility(any ? View.VISIBLE : View.GONE);
        if (lanFooter != null) lanFooter.setVisibility(any ? View.VISIBLE : View.GONE);
        if (pageLan != null) {
            View off = pageLan.findViewById(R.id.lan_off_hint);
            if (off != null) off.setVisibility(any ? View.GONE : View.VISIBLE);
        }
        if (any) {
            ensureLan();
            renderLanDevices();
        } else if (lanDeviceList != null) {
            lanDeviceList.removeAllViews();
        }
        if (pageLanDevice != null) {
            View upload = pageLanDevice.findViewById(R.id.lan_btn_upload);
            View text = pageLanDevice.findViewById(R.id.lan_btn_text);
            boolean showTransfer = lanTransferEnabled && !lanControlling;
            if (upload != null) upload.setVisibility(showTransfer ? View.VISIBLE : View.GONE);
            if (text != null) text.setVisibility(showTransfer ? View.VISIBLE : View.GONE);
            boolean showControl = lanRemoteEnabled && !lanControlling
                    && lanSelected != null && "pc".equalsIgnoreCase(lanSelected.kind);
            if (lanControlButton != null) {
                lanControlButton.setVisibility(showControl ? View.VISIBLE : View.GONE);
                if (showControl) lanControlButton.post(this::positionLanControlButton);
            }
            if (lanFileScroll != null && !lanControlling)
                lanFileScroll.setVisibility(lanTransferEnabled ? View.VISIBLE : View.GONE);
        }
    }

    /** 远控画质：只影响主控端请求的采集规格，旧版被控端忽略该参数时仍按原画质工作。 */
    private void setLanQuality(String quality) {
        if (isFinishing() || isDestroyed()) return;
        pokeLanControls();
        String normalized = LanCore.normalizeQuality(quality);
        if (normalized.equals(lanQuality)) return;
        lanQuality = normalized;
        lanQualityGeneration++;
        resetLanDecodePool();
        getSharedPreferences(PREFS_LAN, MODE_PRIVATE).edit()
                .putString(PREF_LAN_QUALITY, lanQuality).apply();
        refreshLanQualityUi();
        // 关闭当前长连接，拉流线程会用新画质自动重连；轮询回退则下一帧就生效。
        LanCore.ScreenStream stream = lanScreenStream;
        if (stream != null) stream.close();
        LanCore.ScreenH264Stream h264Stream = lanH264Stream;
        if (h264Stream != null) h264Stream.close();
    }

    private void refreshLanQualityUi() {
        if (P == null) return;
        String label = lanQualityLabel();
        if (lanQualityTrigger != null) {
            lanQualityTrigger.setText(label);
            lanQualityTrigger.setContentDescription("画质：" + label);
        }
        if (lanQualityTriggerFull != null) {
            lanQualityTriggerFull.setText(label);
            lanQualityTriggerFull.setContentDescription("画质：" + label);
        }
        refreshLanControlChrome();
    }

    private String lanQualityLabel() {
        if (LanCore.QUALITY_LOW.equals(lanQuality)) return "480p";
        if (LanCore.QUALITY_MEDIUM.equals(lanQuality)) return "720p";
        if (LanCore.QUALITY_2K.equals(lanQuality)) return "2K";
        return "1080p";
    }

    /** 画质按实际分辨率选择：480p / 720p / 1080p / 2K。 */
    private void showLanQualityPicker(View anchor) {
        if (anchor == null || P == null) return;
        pokeLanControls();
        if (lanQualityPopup != null) {
            lanQualityPopup.dismiss();
            return;
        }
        if (lanFpsPopup != null) lanFpsPopup.dismiss();
        // 选择期间先停掉浮层自动隐藏，避免按钮消失后菜单悬在半空。
        lanControlsHideToken++;

        final String[] values = {LanCore.QUALITY_LOW, LanCore.QUALITY_MEDIUM,
                LanCore.QUALITY_HIGH, LanCore.QUALITY_2K};
        final String[] labels = {"480p", "720p", "1080p", "2K"};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(3);
        box.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(P.card);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), P.divider);
        box.setBackground(bg);
        box.setElevation(dp(8));

        for (int i = 0; i < values.length; i++) {
            final int index = i;
            boolean active = values[i].equals(lanQuality);
            TextView item = new TextView(this);
            item.setText(labels[i]);
            item.setTextSize(11);
            item.setGravity(Gravity.CENTER);
            item.setTextColor(active ? P.accentInk : P.text);
            item.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, dp(26), 1f));
            GradientDrawable rowShape = new GradientDrawable();
            rowShape.setColor(active ? P.soft : Color.TRANSPARENT);
            rowShape.setCornerRadius(dp(7));
            item.setBackground(new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(0x33FFC400), rowShape, null));
            item.setOnClickListener(v -> {
                setLanQuality(values[index]);
                if (lanQualityPopup != null) lanQualityPopup.dismiss();
            });
            box.addView(item);
        }

        // 横向一排胶囊，比竖排菜单矮一半，不再盖住半个远控画面。
        int width = dp(196);
        final PopupWindow popup = new PopupWindow(box, width,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(10));
        popup.setOnDismissListener(() -> {
            if (lanQualityPopup == popup) lanQualityPopup = null;
            if (lanControlling) scheduleLanControlsHide(lanFullscreen);
        });

        box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.UNSPECIFIED);
        int height = box.getMeasuredHeight();
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.max(dp(8), Math.min(loc[0], dm.widthPixels - width - dp(8)));
        int y = loc[1] - height - dp(8);
        if (y < dp(8)) y = loc[1] + anchor.getHeight() + dp(8);
        lanQualityPopup = popup;
        popup.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, y);
    }

    /**
     * 告诉系统窗口目标帧率。很多 120Hz 手机默认把普通应用锁在 60Hz，
     * 只把推流做到 120fps 也显示不出来；这里显式请求 120Hz 固定源。
     */
    private void applyLanWindowFrameRate(int fps) {
        try {
            float wanted = Math.max(30f, Math.min(120f, fps));
            float chosen = wanted;
            int bestId = 0;
            // 先把目标帧率夹到屏幕真正支持的模式：60Hz 屏请求 120 只会被系统忽略，
            // 还可能导致 SurfaceFlinger 反复做帧率覆盖；120Hz 屏则明确选到 120Hz 模式。
            if (Build.VERSION.SDK_INT >= 23) {
                android.view.Display display = Build.VERSION.SDK_INT >= 30
                        ? getDisplay() : getWindowManager().getDefaultDisplay();
                float bestRate = 0f;
                if (display != null) {
                    for (android.view.Display.Mode mode : display.getSupportedModes()) {
                        float r = mode.getRefreshRate();
                        if (r <= wanted + 0.5f && r >= 30f && r > bestRate) {
                            bestRate = r;
                            bestId = mode.getModeId();
                        }
                    }
                }
                if (bestRate > 0f) chosen = bestRate;
            }
            WindowManager.LayoutParams attrs = getWindow().getAttributes();
            boolean changed = false;
            if (Math.abs(attrs.preferredRefreshRate - chosen) > 0.1f) {
                attrs.preferredRefreshRate = chosen;
                changed = true;
            }
            if (bestId != 0 && attrs.preferredDisplayModeId != bestId) {
                attrs.preferredDisplayModeId = bestId;
                changed = true;
            }
            if (changed) getWindow().setAttributes(attrs);
        } catch (Throwable ignored) { }
    }

    /** 帧率与画质一样：只改主控端请求参数，拉流线程自动重连。 */
    private void setLanFps(int fps) {
        if (isFinishing() || isDestroyed()) return;
        pokeLanControls();
        int normalized = LanCore.normalizeFps(fps);
        if (normalized == lanFps) return;
        lanFps = normalized;
        lanQualityGeneration++;
        resetLanDecodePool();
        getSharedPreferences(PREFS_LAN, MODE_PRIVATE).edit()
                .putInt(PREF_LAN_FPS, lanFps).apply();
        refreshLanFpsUi();
        applyLanWindowFrameRate(lanFps);
        LanCore.ScreenStream stream = lanScreenStream;
        if (stream != null) stream.close();
        LanCore.ScreenH264Stream h264Stream = lanH264Stream;
        if (h264Stream != null) h264Stream.close();
    }

    private void refreshLanFpsUi() {
        if (P == null) return;
        String label = lanFps + "帧";
        if (lanFpsTrigger != null) {
            lanFpsTrigger.setText(label);
            lanFpsTrigger.setContentDescription("帧率：" + label);
        }
        if (lanFpsTriggerFull != null) {
            lanFpsTriggerFull.setText(label);
            lanFpsTriggerFull.setContentDescription("帧率：" + label);
        }
    }

    /** 拉取被控端显示器列表；单屏时不显示切换按钮。 */
    private void loadLanMonitors(final LanCore.Device dev) {
        final LanCore core = lan;
        if (core == null || dev == null) return;
        new Thread(() -> {
            String raw = core.screens(dev);
            final java.util.List<String> names = new java.util.ArrayList<>();
            int primary = 0;
            try {
                org.json.JSONArray arr = new org.json.JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    String name = o.optString("Name", "显示器 " + (i + 1));
                    int w = o.optInt("Width", 0);
                    int h = o.optInt("Height", 0);
                    names.add(name + (w > 0 && h > 0 ? " · " + w + "×" + h : ""));
                    if (o.optBoolean("Primary", false)) primary = i;
                }
            } catch (Throwable ignored) { }
            final int primaryIndex = primary;
            ui.post(() -> {
                if (lanSelected != dev) return;
                lanMonitorNames = names;
                lanMonitorCount = Math.max(1, names.size());
                lanMonitorIndex = Math.min(primaryIndex, lanMonitorCount - 1);
                refreshLanMonitorUi();
                if (lanMonitorCount > 1) sendLanMonitor(lanMonitorIndex);
            });
        }, "lan-screens").start();
    }

    private void refreshLanMonitorUi() {
        boolean show = lanMonitorCount > 1;
        String label = "屏幕" + (lanMonitorIndex + 1);
        if (lanMonitorChip != null) {
            lanMonitorChip.setVisibility(show ? View.VISIBLE : View.GONE);
            lanMonitorChip.setText(label);
            lanMonitorChip.setContentDescription("切换被控端显示器，当前" + label);
        }
        if (lanMonitorChipFull != null) {
            lanMonitorChipFull.setVisibility(show ? View.VISIBLE : View.GONE);
            lanMonitorChipFull.setText(label);
            lanMonitorChipFull.setContentDescription("切换被控端显示器，当前" + label);
        }
        if (lanMonitorQuick != null) {
            lanMonitorQuick.setVisibility(show ? View.VISIBLE : View.GONE);
            lanMonitorQuick.setContentDescription("切换被控端显示器，当前" + label);
        }
        if (lanMonitorFull != null) {
            lanMonitorFull.setVisibility(show ? View.VISIBLE : View.GONE);
            lanMonitorFull.setContentDescription("切换被控端显示器，当前" + label);
        }
    }

    private void showLanMonitorPicker() {
        if (lanMonitorCount <= 1) {
            Toast.makeText(this, "对方只有一块屏幕", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(2), 0, dp(2));
        final AlertDialog[] holder = new AlertDialog[1];
        for (int i = 0; i < lanMonitorCount; i++) {
            String name = i < lanMonitorNames.size() ? lanMonitorNames.get(i) : ("显示器 " + (i + 1));
            boolean selected = i == lanMonitorIndex;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(22), dp(11), dp(18), dp(11));
            android.util.TypedValue ripple = new android.util.TypedValue();
            if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                row.setBackgroundResource(ripple.resourceId);
            }

            LinearLayout textBox = new LinearLayout(this);
            textBox.setOrientation(LinearLayout.VERTICAL);
            textBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView title = new TextView(this);
            title.setText("屏幕" + (i + 1));
            title.setTextColor(P.text);
            title.setTextSize(15);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            TextView subtitle = new TextView(this);
            subtitle.setText(name);
            subtitle.setTextColor(P.dim);
            subtitle.setTextSize(11);
            subtitle.setPadding(0, dp(3), 0, 0);
            textBox.addView(title);
            textBox.addView(subtitle);

            ImageView check = new ImageView(this);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(dp(20), dp(20));
            checkLp.setMarginStart(dp(12));
            check.setLayoutParams(checkLp);
            check.setImageResource(R.drawable.ic_check);
            check.setColorFilter(P.accent);
            check.setAlpha(selected ? 1f : 0f);

            row.addView(textBox);
            row.addView(check);
            final int which = i;
            row.setOnClickListener(v -> {
                lanMonitorIndex = which;
                refreshLanMonitorUi();
                sendLanMonitor(which);
                Toast.makeText(this, "已切换到屏幕" + (which + 1), Toast.LENGTH_SHORT).show();
                if (holder[0] != null) holder[0].dismiss();
            });
            list.addView(row);
        }
        holder[0] = dialogBuilder()
                .setTitle("切换显示器")
                .setView(list)
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendLanMonitor(int index) {
        final LanCore core = lan;
        final LanCore.Device dev = lanSelected;
        if (core == null || dev == null) return;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject();
                o.put("a", "monitor");
                o.put("i", index);
                core.input(dev, o);
            } catch (Throwable ignored) { }
        }, "lan-monitor").start();
    }

    /** 缩放胶囊：1x → 2x → 3x → 1x；双指捏合可无级放大到 4x。 */
    private void cycleLanZoom() {
        if (lanZoomLevel < 1.5f) lanZoomLevel = 2f;
        else if (lanZoomLevel < 2.5f) lanZoomLevel = 3f;
        else lanZoomLevel = 1f;
        applyLanZoom();
        Toast.makeText(this, lanZoomLevel <= 1f ? "画面已恢复原始大小"
                : "画面放大 " + (int) lanZoomLevel + "x", Toast.LENGTH_SHORT).show();
    }

    /** 双指双击：1x/2x 快速切换，不再占用工具菜单按钮。 */
    private void toggleLanQuickZoom() {
        lanZoomLevel = lanZoomLevel > 1.5f ? 1f : 2f;
        applyLanZoom();
        Toast.makeText(this, lanZoomLevel <= 1f ? "恢复原始大小" : "放大 2x",
                Toast.LENGTH_SHORT).show();
    }

    private void applyLanZoom() {
        if (lanScreen != null) lanScreen.setZoomLevel(lanZoomLevel);
        if (lanScreenFull != null) lanScreenFull.setZoomLevel(lanZoomLevel);
        refreshLanZoomUi();
    }

    private void refreshLanZoomUi() {
        String label = lanZoomLevel <= 1f ? "1x" : ((int) lanZoomLevel) + "x";
        if (lanZoomChip != null) lanZoomChip.setText(label);
        if (lanZoomChipFull != null) lanZoomChipFull.setText(label);
    }

    private void showLanFpsPicker(View anchor) {
        if (anchor == null || P == null) return;
        pokeLanControls();
        if (lanFpsPopup != null) {
            lanFpsPopup.dismiss();
            return;
        }
        if (lanQualityPopup != null) lanQualityPopup.dismiss();
        lanControlsHideToken++;

        final int[] values = {LanCore.FPS_30, LanCore.FPS_60, LanCore.FPS_90, LanCore.FPS_120};
        final String[] labels = {"30帧", "60帧", "90帧", "120帧"};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(3);
        box.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(P.card);
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), P.divider);
        box.setBackground(bg);
        box.setElevation(dp(8));

        for (int i = 0; i < values.length; i++) {
            final int value = values[i];
            boolean active = value == lanFps;
            TextView item = new TextView(this);
            item.setText(labels[i]);
            item.setTextSize(11);
            item.setGravity(Gravity.CENTER);
            item.setTextColor(active ? P.accentInk : P.text);
            item.setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
            item.setLayoutParams(new LinearLayout.LayoutParams(0, dp(26), 1f));
            GradientDrawable rowShape = new GradientDrawable();
            rowShape.setColor(active ? P.soft : Color.TRANSPARENT);
            rowShape.setCornerRadius(dp(7));
            item.setBackground(new android.graphics.drawable.RippleDrawable(
                    ColorStateList.valueOf(0x33FFC400), rowShape, null));
            item.setOnClickListener(v -> {
                setLanFps(value);
                if (lanFpsPopup != null) lanFpsPopup.dismiss();
            });
            box.addView(item);
        }

        int width = dp(196);
        final PopupWindow popup = new PopupWindow(box, width,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(8));
        popup.setOnDismissListener(() -> {
            if (lanFpsPopup == popup) lanFpsPopup = null;
            if (lanControlling) scheduleLanControlsHide(lanFullscreen);
        });

        box.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.UNSPECIFIED);
        int height = box.getMeasuredHeight();
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.max(dp(8), Math.min(loc[0], dm.widthPixels - width - dp(8)));
        int y = loc[1] - height - dp(8);
        if (y < dp(8)) y = loc[1] + anchor.getHeight() + dp(8);
        lanFpsPopup = popup;
        popup.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, y);
    }

    /** 顶部/侧边按钮与手柄统一使用圆形半透明底，激活档位用主题色。 */
    private void refreshLanControlChrome() {
        if (P == null) return;
        int dark = 0x99000000;
        int edge = 0x33FFFFFF;
        styleLanOrb(lanFullscreenButton, dark, edge, true);
        styleLanOrb(lanFullscreenExitButton, dark, edge, true);
        styleLanOrb(lanScreenshotButton, dark, edge, true);
        styleLanOrb(lanScreenshotButtonFull, dark, edge, true);
        styleLanOrb(lanMonitorQuick, dark, edge, true);
        styleLanOrb(lanMonitorFull, dark, edge, true);
        styleLanOrb(lanControlsHandle, dark, edge, true);
        styleLanOrb(lanControlsHandleFull, dark, edge, true);
    }

    private void styleLanQualityTab(ImageButton tab, boolean active) {
        if (tab == null) return;
        styleLanOrb(tab, active ? P.accent : 0x99000000, 0x33FFFFFF, active);
    }

    private void styleLanOrb(ImageButton b, int fill, int stroke, boolean brightIcon) {
        if (b == null) return;
        b.setBackground(lanOrbBackground(fill, stroke));
        b.setColorFilter(brightIcon ? Color.WHITE : 0xB3FFFFFF);
    }

    private android.graphics.drawable.Drawable lanOrbBackground(int fill, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(fill);
        shape.setStroke(Math.max(1, dp(1)), stroke);
        return new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF), shape, null);
    }

    /** 设置：连接开关、设备提醒与本机 IP。 */
    private void showLanSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(6), pad, dp(2));

        android.widget.Switch transferSwitch = new android.widget.Switch(this);
        transferSwitch.setText("互传文件");
        transferSwitch.setTextColor(P.text);
        transferSwitch.setTextSize(14);
        transferSwitch.setChecked(lanTransferEnabled);
        tintLanSwitch(transferSwitch);
        transferSwitch.setOnCheckedChangeListener((b, checked) -> {
            lanTransferEnabled = checked;
            if (checked) lanNetPermissionAsked = false;
            saveLanSettings();
            if (lan != null) lan.setFeatures(lanTransferEnabled, lanRemoteEnabled);
            applyLanToggleUi();
        });
        box.addView(transferSwitch);

        android.widget.Switch controlSwitch = new android.widget.Switch(this);
        controlSwitch.setText("远程控制");
        controlSwitch.setTextColor(P.text);
        controlSwitch.setTextSize(14);
        controlSwitch.setChecked(lanRemoteEnabled);
        tintLanSwitch(controlSwitch);
        controlSwitch.setOnCheckedChangeListener((b, checked) -> {
            lanRemoteEnabled = checked;
            if (checked) lanNetPermissionAsked = false;
            saveLanSettings();
            if (lan != null) lan.setFeatures(lanTransferEnabled, lanRemoteEnabled);
            applyLanToggleUi();
        });
        box.addView(controlSwitch);

        android.widget.Switch notifySwitch = new android.widget.Switch(this);
        notifySwitch.setText("附近有设备可连接时提示我");
        notifySwitch.setTextColor(P.text);
        notifySwitch.setTextSize(14);
        notifySwitch.setChecked(lanNotifyAvailable);
        tintLanSwitch(notifySwitch);
        notifySwitch.setOnCheckedChangeListener((b, checked) -> {
            lanNotifyAvailable = checked;
            saveLanSettings();
            if (checked) ensureNotificationPermission();
        });
        box.addView(notifySwitch);

        android.widget.Switch syncSwitch = new android.widget.Switch(this);
        syncSwitch.setText("同步收藏、历史与设置");
        syncSwitch.setTextColor(P.text);
        syncSwitch.setTextSize(14);
        syncSwitch.setChecked(lanSyncEnabled);
        tintLanSwitch(syncSwitch);
        syncSwitch.setOnCheckedChangeListener((b, checked) -> {
            lanSyncEnabled = checked;
            saveLanSettings();
        });
        box.addView(syncSwitch);

        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        ipRow.setPadding(0, dp(14), 0, 0);
        TextView ip = new TextView(this);
        ip.setText("本机 IP：" + (lan == null ? LanCore.previewLocalIp() : lan.getLocalIp()));
        ip.setTextColor(P.dim);
        ip.setTextSize(12);
        ipRow.addView(ip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button refresh = new Button(this);
        refresh.setText("刷新");
        refresh.setTextSize(12);
        refresh.setAllCaps(false);
        refresh.setTextColor(P.accentInk);
        refresh.setMinWidth(dp(60));
        refresh.setMinHeight(0);
        refresh.setPadding(dp(12), 0, dp(12), 0);
        refresh.setGravity(android.view.Gravity.CENTER);
        refresh.setBackground(updateRoundRect(P.soft, dp(8), 0, 0));
        refresh.setOnClickListener(v -> {
            if (lanAnyEnabled()) ensureLan();
            ip.setText("本机 IP：" + (lan == null ? LanCore.previewLocalIp() : lan.getLocalIp()));
        });
        ipRow.addView(refresh, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)));
        box.addView(ipRow);

        dialogBuilder()
                .setTitle("连接设置")
                .setView(box)
                .setPositiveButton("完成", null)
                .show();
    }

    private void renderLanDevices() {
        if (lan == null || lanDeviceList == null) return;
        // 开关都关闭时列表不展示，避免界面出现“下面还有内容”的错觉
        if (lanAnyEnabled()) {
            fillDeviceList(lanDeviceList);
            notifyNewLanDevices();
        }
        if (lanDevicesDialog != null && lanDevicesDialog.isShowing()) fillLanDialogList();
    }

    /** 新设备出现且用户打开提醒时发系统通知；首次渲染只记录已有设备，避免开应用就弹。 */
    private boolean lanDevicesSeeded;
    private void notifyNewLanDevices() {
        if (lan == null) return;
        boolean added = false;
        for (LanCore.Device d : lan.getDevices()) {
            if (lanKnownDeviceIds.add(d.id)) added = true;
        }
        if (!lanDevicesSeeded) { lanDevicesSeeded = true; return; }
        if (!added || !lanNotifyAvailable) return;
        if (lan.getConnectedDevice() != null) return;
        showLanAvailableNotification();
    }

    private void showLanAvailableNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channel = "vsp_lan_devices";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(channel, "附近设备提醒",
                        NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("附近有设备可以连接时提醒");
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 1, open, flags);
            androidx.core.app.NotificationCompat.Builder b =
                    new androidx.core.app.NotificationCompat.Builder(this, channel)
                            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                            .setContentTitle("附近有设备可以连接")
                            .setContentText("打开「互传与远控」查看附近设备")
                            .setContentIntent(pi)
                            .setAutoCancel(true);
            nm.notify(0x5A18, b.build());
        } catch (Throwable ignored) { }
    }

    /** 把附近设备填进指定容器，每行点击即发起握手。 */
    private void fillDeviceList(LinearLayout container) {
        container.removeAllViews();
        java.util.List<LanCore.Device> list = lan.getDevices();
        if (container == lanDeviceList && !list.isEmpty()) hideLanLoading();
        if (list.isEmpty()) return;
        for (final LanCore.Device d : list) {
            View row = getLayoutInflater().inflate(R.layout.item_lan_device, container, false);
            ((TextView) row.findViewById(R.id.ld_name)).setText(d.name);
            ((TextView) row.findViewById(R.id.ld_ip)).setText(d.ip
                    + (d.isAndroid() ? " · 手机" : " · 电脑") + (d.connected ? " · 已连接" : ""));
            row.setOnClickListener(v -> connectLanDevice(d));
            container.addView(row);
        }
        applyThemeToTree(container);
    }

    /** 连接状态变化：连接成功跳到设备页，断开后回到列表页。 */
    /** 刷新/进入互传页时，在页面中间显示加载动画；没有设备时 3 秒后自动收起。 */
    private void showLanLoading() {
        if (lanLoading == null) return;
        if (!lanAnyEnabled() || (lan != null && !lan.getDevices().isEmpty())) {
            hideLanLoading();
            return;
        }
        lanLoading.setVisibility(View.VISIBLE);
        lanLoading.removeCallbacks(hideLanLoading);
        lanLoading.postDelayed(hideLanLoading, 3000);
    }

    private void hideLanLoading() {
        if (lanLoading == null) return;
        lanLoading.removeCallbacks(hideLanLoading);
        lanLoading.setVisibility(View.GONE);
    }

    private void tintLanLoading() {
        if (lanLoading == null) return;
        Drawable d = lanLoading.getIndeterminateDrawable();
        if (d != null) d.mutate().setTint(P.accentInk);
    }
    /** 页面底部的短提示：5 秒后自动消失，不把连接结果长期留在状态栏。 */
    private void showLanToast(String text) {
        if (text == null || text.isEmpty()) return;
        if (!(pageLan instanceof ViewGroup)) {
            Toast.makeText(this, text, Toast.LENGTH_LONG).show();
            return;
        }
        ViewGroup host = (ViewGroup) pageLan;
        host.removeCallbacks(hideLanToastRunnable);
        if (lanToastView != null) {
            ViewGroup oldParent = (ViewGroup) lanToastView.getParent();
            if (oldParent != null) oldParent.removeView(lanToastView);
            lanToastView = null;
        }
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12.5f);
        tv.setTextColor(P.card);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), dp(9), dp(16), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor((P.text & 0x00ffffff) | 0xe6000000);
        bg.setCornerRadius(dp(22));
        tv.setBackground(bg);
        tv.setElevation(dp(6));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(24);
        host.addView(tv, lp);
        tv.setAlpha(0f);
        tv.animate().alpha(1f).setDuration(150).start();
        lanToastView = tv;
        host.postDelayed(hideLanToastRunnable, 5000);
    }

    private void hideLanToast() {
        TextView tv = lanToastView;
        lanToastView = null;
        if (tv == null) return;
        tv.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            ViewGroup parent = (ViewGroup) tv.getParent();
            if (parent != null) parent.removeView(tv);
        }).start();
    }

    /** 失败或断开后回到中性状态；不在页面上留下过期错误。 */
    private void resetLanStatus() {
        if (lanStatusText == null) return;
        if (lan != null && lan.getConnectedDevice() != null) return;
        lanStatusText.setText("");
        lanStatusText.setVisibility(View.GONE);
    }

    private void applyLanConnection() {
        if (lan == null || isFinishing() || isDestroyed()) return;
        LanCore.Device peer = lan.getConnectedDevice();
        if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
        if (peer != null) {
            lanLocalDisconnect = false;
            lanConnectedName = peer.name;
            lanConnecting = null;
            lanSelected = peer;
            lanDirStack.clear();
            lanDeviceName.setText(peer.name);
            TextView meta = pageLanDevice.findViewById(R.id.lan_device_meta);
            if (meta != null) {
                meta.setText("在线 · " + peer.ip + " · " + (peer.isAndroid() ? "手机" : "电脑"));
            }
            lanDeviceGlyph.setDevice(peer.isAndroid(), peer.name, peer.isAndroid() ? "手机" : "电脑");
            lanDeviceGlyph.setVisibility(View.VISIBLE);
            if (!lanControlling) {
                lanControlPanel.setVisibility(View.GONE);
                if (lanTransferEnabled) {
                    showLanFiles(true);
                    refreshLanFiles();
                } else {
                    showLanFiles(false);
                }
                if (lanStatusText != null) {
                    lanStatusText.setVisibility(View.VISIBLE);
                    lanStatusText.setText("已连接 " + peer.name);
                }
                applyLanToggleUi();
            } else {
                // 远控中的连接状态回调不能把文件区、发送按钮重新放出来，
                // 也不能覆盖“远控中”的状态，否则画面会被挤出大量空白。
                lanControlPanel.setVisibility(View.VISIBLE);
                setLanPageImmersive(true);
                showLanFiles(false);
            }
            switchPage(PAGE_LAN_DEVICE);
            if (lanControlButton != null) lanControlButton.post(this::positionLanControlButton);
            if (lanSyncEnabled && !peer.id.equals(lanAutoSyncPeerId)) {
                lanAutoSyncPeerId = peer.id;
                syncLanNow(false);
            }
        } else {
            // 本机主动断开与对端断开要分开提示：后者必须让用户知道连接已经没了。
            lanAutoSyncPeerId = null;
            lanSyncGeneration++;
            lanSyncing = false;
            String droppedName = lanSelected != null ? lanSelected.name
                    : (lanConnectedName != null ? lanConnectedName : "对方");
            boolean hadPeer = lanSelected != null || lanConnectedName != null;
            lanConnectedName = null;
            boolean local = lanLocalDisconnect;
            lanLocalDisconnect = false;
            if (lanSelected != null) {
                lanSelected = null;
                lanDirStack.clear();
                stopLanControl(false); // 对端已经通过 /unpair 清理，无需再发停止请求
                lanControlPanel.setVisibility(View.GONE);
                lanDeviceGlyph.setVisibility(View.VISIBLE);
            }
            lanPendingControlCid = null;
            if (lanControlDialog != null) {
                try { lanControlDialog.dismiss(); } catch (Throwable ignored) { }
                lanControlDialog = null;
            }
            showLanFiles(false);
            if (currentPage == PAGE_LAN_DEVICE) switchPage(PAGE_LAN);
            if (lanDiscovery != null) lanDiscovery.setVisibility(lanAnyEnabled() ? View.VISIBLE : View.GONE);
            renderLanDevices();
            if (hadPeer) showLanToast(local ? "已断开连接" : (droppedName + " 已断开连接"));
            resetLanStatus();
        }
        if (formatAdapter != null) formatAdapter.notifyDataSetChanged();
    }

    /** 断开前确认，避免误触后直接丢失连接。 */
    private void confirmDisconnectLan() {
        if (lan == null) return;
        if (lan.getConnectedDevice() == null && lanSelected == null) return;
        String name = lanSelected != null ? lanSelected.name : "当前设备";
        Dialog dialog = createLanDialog(
                "断开连接",
                "确定要断开与 " + name + " 的连接吗？断开后需要重新申请。",
                null,
                "取消", null,
                "断开", this::disconnectLan,
                true);
        dialog.show();
    }

    private void disconnectLan() {
        lanConnecting = null;
        lanLocalDisconnect = true;
        stopLanControl(true);
        if (lan != null) lan.disconnect();
        showLanToast("已断开连接");
        if (lanStatusText != null) {
            lanStatusText.setText("");
            lanStatusText.setVisibility(View.GONE);
        }
        switchPage(PAGE_LAN);
    }

    /** 设备页右上角：附近设备与断开连接收进菜单，底部不再占用一整行。 */
    private void showLanDeviceMenu(View anchor) {
        if (anchor == null || P == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4), dp(4), dp(4), dp(4));
        box.setBackground(updateRoundRect(P.card, dp(12), 1, P.divider));
        box.setElevation(dp(10));

        TextView syncRow = lanternMenuRow(lanSyncing ? "正在同步…" : "同步收藏与设置", P.text);
        TextView nearby = lanternMenuRow("附近设备", P.text);
        TextView disconnect = lanternMenuRow("断开连接", P.danger);

        int width = dp(160);
        PopupWindow popup = new PopupWindow(box, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(10));

        syncRow.setOnClickListener(v -> {
            popup.dismiss();
            syncLanNow(true);
        });
        nearby.setOnClickListener(v -> {
            popup.dismiss();
            showLanDevicesDialog();
        });
        disconnect.setOnClickListener(v -> {
            popup.dismiss();
            confirmDisconnectLan();
        });
        box.addView(syncRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        box.addView(nearby, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        box.addView(disconnect, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));

        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        int x = Math.max(dp(8), loc[0] + anchor.getWidth() - width);
        int y = loc[1] + anchor.getHeight() + dp(4);
        popup.showAtLocation(anchor, Gravity.TOP | Gravity.START, x, y);
    }

    /** 自定义菜单行，避免 PopupMenu 在部分 ROM 上回落到系统默认蓝紫弹窗。 */
    private TextView lanternMenuRow(String text, int color) {
        TextView row = new TextView(this);
        row.setText(text);
        row.setTextSize(13);
        row.setTextColor(color);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), 0, dp(12), 0);
        row.setClickable(true);
        row.setFocusable(true);
        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(0x33FFC400),
                new ColorDrawable(Color.TRANSPARENT), null);
        row.setBackground(ripple);
        return row;
    }

    /** 弹出「附近设备」对话框：只有自动发现的设备列表。 */
    private void showLanDevicesDialog() {
        if (lan == null || P == null) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_lan_devices, null);
        applyThemeToTree(view);
        lanDialogList = view.findViewById(R.id.ldd_list);
        fillLanDialogList();
        final Dialog dialog = createLanDialog(
                "附近设备", null, view,
                "关闭", null,
                null, null,
                false);
        lanDevicesDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (lanDevicesDialog == dialog) lanDevicesDialog = null;
        });
        dialog.show();
    }

    /**
     * 统一的自定义弹窗：标题、正文、内容和底部按钮都用 App 的色板，
     * 不依赖 AlertDialog 在各家 ROM 上的默认样式。
     */
    private Dialog createLanDialog(String title, String message, View content,
                                   String negativeText, Runnable negativeAction,
                                   String positiveText, Runnable positiveAction,
                                   boolean positiveDanger) {
        Dialog dialog = new Dialog(dialogContext());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(14));
        card.setBackground(updateRoundRect(P.card, dp(18), 1, P.divider));
        card.setElevation(dp(8));

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextSize(17);
        titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleView.setTextColor(P.text);
        card.addView(titleView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (message != null && !message.isEmpty()) {
            TextView messageView = new TextView(this);
            messageView.setText(message);
            messageView.setTextSize(13);
            messageView.setTextColor(P.dim);
            messageView.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            card.addView(messageView, lp);
        }

        if (content != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            card.addView(content, lp);
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(16);
        card.addView(actions, actionsLp);

        if (negativeText != null) {
            actions.addView(createLanDialogButton(dialog, negativeText, 0, negativeAction));
        }
        if (positiveText != null) {
            actions.addView(createLanDialogButton(dialog, positiveText,
                    positiveDanger ? 2 : 1, positiveAction));
        }

        dialog.setContentView(card, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.35f);
        }
        dialog.setOnShowListener(ignored -> {
            Window w = dialog.getWindow();
            if (w == null) return;
            int maxWidth = getResources().getDisplayMetrics().widthPixels - dp(40);
            w.setLayout(Math.min(dp(340), maxWidth), ViewGroup.LayoutParams.WRAP_CONTENT);
        });
        return dialog;
    }

    private TextView createLanDialogButton(Dialog dialog, String text, int style, Runnable action) {
        TextView button = new TextView(this);
        button.setText(text);
        button.setTextSize(13);
        button.setGravity(Gravity.CENTER);
        button.setTypeface(Typeface.DEFAULT, style == 0 ? Typeface.NORMAL : Typeface.BOLD);
        button.setPadding(dp(16), 0, dp(16), 0);

        int fill = style == 1 ? P.accent : style == 2 ? P.errorBg : P.soft;
        int ink = style == 1 ? P.onAccent : style == 2 ? P.danger : P.text;
        button.setTextColor(ink);
        GradientDrawable bg = updateRoundRect(fill, dp(12), 0, 0);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x33FFC400), bg, null));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        lp.leftMargin = dp(8);
        button.setLayoutParams(lp);
        button.setOnClickListener(v -> {
            try { dialog.dismiss(); } catch (Throwable ignored) { }
            if (action != null) action.run();
        });
        return button;
    }

    private void fillLanDialogList() {
        if (lan == null || lanDialogList == null) return;
        fillDeviceList(lanDialogList);
    }

    /** 发起握手：请求连接 → 轮询对方是否同意 → 两端同时进入已连接。 */
    private void connectLanDevice(final LanCore.Device d) {
        final LanCore core = lan;
        if (core == null) return;
        if (core.isConnectedTo(d.id)) {
            if (lanStatusText != null) lanStatusText.setText("已连接 " + d.name);
            applyLanConnection();
            return;
        }
        lanConnecting = d; // 切换目标时，旧轮询会自动退出
        if (lanPairingBar != null) lanPairingBar.setVisibility(View.VISIBLE);
        if (lanStatusText != null) {
            lanStatusText.setVisibility(View.VISIBLE);
            lanStatusText.setText("正在请求连接 " + d.name + "，等待对方同意…");
        }
        new Thread(() -> {
            try {
                boolean sent = core.requestPair(d);
                if (!sent) {
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
                        lanConnecting = null;
                        showLanToast("连接申请发送失败，请确认对方在线");
                        resetLanStatus();
                    });
                    return;
                }
                for (int i = 0; i < 120; i++) {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                    if (lanConnecting != d) return;
                    String r = core.pollPair(d);
                    if ("ok".equals(r) || core.isConnectedTo(d.id)) {
                        // LanCore 已设置连接状态并触发 applyLanConnection，两端同步切换界面
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
                            if (lanDevicesDialog != null && lanDevicesDialog.isShowing()) lanDevicesDialog.dismiss();
                        });
                        return;
                    }
                    if ("no".equals(r)) {
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
                            lanConnecting = null;
                            showLanToast("对方拒绝了连接申请");
                            resetLanStatus();
                        });
                        return;
                    }
                }
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (lanConnecting == d) {
                        if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
                        lanConnecting = null;
                        showLanToast("对方未响应，连接超时");
                        resetLanStatus();
                    }
                });
            } catch (Throwable t) {
                // 后台线程异常在 Android 上会直接杀进程，握手失败只提示，不崩溃。
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (lanConnecting == d) {
                        if (lanPairingBar != null) lanPairingBar.setVisibility(View.GONE);
                        lanConnecting = null;
                        showLanToast("连接失败，请检查网络后重试");
                        resetLanStatus();
                    }
                });
            }
        }, "lan-pair").start();
    }

    /** Activity 正在销毁时 show 对话框会抛 BadTokenException，必须先检查。 */
    private boolean canShowLanDialog() {
        return !isFinishing() && !isDestroyed();
    }

    /** 收到对方连接申请：弹窗让用户选择同意/拒绝。 */
    private void showPairRequestDialog(final LanCore.PairRequest req) {
        if (!canShowLanDialog()) {
            if (lan != null) lan.decidePair(req.id, false);
            return;
        }
        String type = "android".equalsIgnoreCase(req.kind) ? "手机" : "电脑";
        try {
            dialogBuilder()
                    .setTitle("收到连接申请")
                    .setMessage(req.name + "（" + type + " · " + req.ip + "）请求连接本设备，是否同意？")
                    .setPositiveButton("同意连接", (dialog, which) -> {
                        if (lan != null) {
                            // 同意后 LanCore 会进入已连接状态并同步两端界面
                            if (lanStatusText != null) {
                                lanStatusText.setVisibility(View.VISIBLE);
                                lanStatusText.setText("正在连接 " + req.name + "…");
                            }
                            lan.decidePair(req.id, true);
                        }
                    })
                    .setNegativeButton("拒绝", (dialog, which) -> {
                        if (lan != null) {
                            lan.decidePair(req.id, false);
                            showLanToast("已拒绝 " + req.name + " 的连接申请");
                            resetLanStatus();
                        }
                    })
                    .setCancelable(false)
                    .show();
        } catch (Throwable t) {
            if (lan != null) lan.decidePair(req.id, false);
        }
    }

    /** 对方申请远控时才弹窗，并由用户决定是否进入系统屏幕共享授权。 */
    private void showControlRequestDialog(final LanCore.ControlRequest req) {
        if (lan == null || !lan.isConnectedTo(req.id)) return;
        if (!canShowLanDialog()) {
            lan.decideControl(req.cid, false);
            return;
        }
        if (lanControlDialog != null && lanControlDialog.isShowing()) {
            // 同一时间只处理一个申请，避免两个系统授权弹窗互相覆盖。
            lan.decideControl(req.cid, false);
            return;
        }
        String type = "android".equalsIgnoreCase(req.kind) ? "手机" : "电脑";
        try {
            lanControlDialog = dialogBuilder()
                    .setTitle("远程控制请求")
                    .setMessage(req.name + "（" + type + " · " + req.ip
                            + "）请求查看并控制本设备。\n\n允许后会弹出系统屏幕共享授权。"
                            + "若要允许对方点击/滑动，请确保已开启「全能工具箱」无障碍服务。")
                    .setPositiveButton("允许并共享屏幕", (dialog, which) -> {
                        if (lan == null || !lan.hasControlRequest(req.cid)) {
                            Toast.makeText(this, "远控请求已失效", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        lanPendingControlCid = req.cid;
                        Toast.makeText(this, "请在系统弹窗中允许屏幕共享", Toast.LENGTH_SHORT).show();
                        requestProjection();
                    })
                    .setNegativeButton("拒绝", (dialog, which) -> {
                        lanPendingControlCid = null;
                        if (lan != null) lan.decideControl(req.cid, false);
                    })
                    .setCancelable(false)
                    .show();
            lanControlDialog.setOnDismissListener(d -> lanControlDialog = null);
        } catch (Throwable t) {
            // Activity 已不可见/正在销毁时系统拒绝添加窗口，拒绝本次申请而不是让进程崩溃。
            lanControlDialog = null;
            if (lan != null) lan.decideControl(req.cid, false);
        }
    }

    /** 屏幕共享已开但无障碍没开时，明确告知只能看、不能操作。 */
    private void showAccessibilityTip() {
        if (LanAccessibilityService.getInstance() != null) return;
        if (!canShowLanDialog()) return;
        try {
            dialogBuilder()
                    .setTitle("目前仅能查看屏幕")
                    .setMessage("屏幕共享已开启。要让对方点击/滑动，请到系统设置开启「全能工具箱」的无障碍服务。")
                    .setPositiveButton("去开启", (dialog, which) -> {
                        lanAwaitingAccessibility = true;
                        try { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                        catch (Throwable t) {
                            lanAwaitingAccessibility = false;
                            Toast.makeText(this, "无法打开无障碍设置", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("仅共享屏幕", null)
                    .show();
        } catch (Throwable ignored) { }
    }

    private void showLanFiles(boolean show) {
        if (lanFileScroll != null) lanFileScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        // 设备预览区始终保留：文件列表显示时上下分栏，远控时列表让位给画面。
    }

    private void refreshLanFiles() {
        if (lan == null || lanSelected == null) return;
        final LanCore.Device dev = lanSelected;
        final String dir = lanDirStack.isEmpty() ? "" : b64(joinLanDir());
        final String crumb = lanDirStack.isEmpty() ? "共享目录" : "共享目录 / " + joinLanDir();
        lanBreadcrumbText.setText(crumb);
        lanFileList.removeAllViews();
        if (lanFileEmpty != null) lanFileEmpty.setVisibility(View.GONE);
        // 网络请求放到后台线程：主线程同步 HTTP 会抛 NetworkOnMainThreadException 并卡死界面。
        swipePool.execute(() -> {
            final java.util.List<LanCore.FileEntry> files = lan.listRemote(dev, dir);
            ui.post(() -> {
                // 用户可能已切换设备/离开页面，避免用过期数据覆盖当前列表
                if (isFinishing() || isDestroyed()) return;
                if (lanSelected != dev || lanFileList == null) return;
                lanFileList.removeAllViews();
                if (files == null) {
                    // 网络/协议失败和空目录必须分开提示，否则用户会误以为对方目录没文件。
                    TextView error = new TextView(this);
                    error.setText("读取失败，请检查连接后重试");
                    error.setTextColor(P.dim);
                    error.setTextSize(12);
                    error.setPadding(0, 12, 0, 12);
                    lanFileList.addView(error);
                    if (lanFileEmpty != null) lanFileEmpty.setVisibility(View.GONE);
                    applyThemeToTree(lanFileList);
                    return;
                }
                for (LanCore.FileEntry f : files) {
                    View row = getLayoutInflater().inflate(R.layout.item_lan_file, lanFileList, false);
                    ((TextView) row.findViewById(R.id.lf_name)).setText(f.name + (f.dir ? "/" : ""));
                    ((TextView) row.findViewById(R.id.lf_size)).setText(f.dir ? "" : formatSize(f.size));
                    final LanCore.FileEntry ref = f;
                    row.setOnClickListener(v -> {
                        if (ref.dir) { lanDirStack.push(ref.name); refreshLanFiles(); }
                        else downloadLanFile(ref);
                    });
                    lanFileList.addView(row);
                }
                if (lanFileEmpty != null)
                    lanFileEmpty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
                applyThemeToTree(lanFileList);
                if (lanFileEmpty != null) applyThemeToTree(lanFileEmpty);
            });
        });
    }

    private void setLanTransfer(boolean active, int percent, String text) {
        if (lanTransferBar != null) {
            lanTransferBar.setVisibility(active ? View.VISIBLE : View.GONE);
            if (percent < 0) lanTransferBar.setIndeterminate(true);
            else {
                lanTransferBar.setIndeterminate(false);
                lanTransferBar.setProgress(Math.max(0, Math.min(100, percent)));
            }
        }
        if (text != null && lanStatusText != null) {
            lanStatusText.setVisibility(View.VISIBLE);
            lanStatusText.setText(text);
        }
    }

    /** 接收目录可能因外部存储未挂载而回退到内部存储，FileProvider 两处都已声明。 */
    private File lanDownloadDir() {
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = new File(getFilesDir(), "Download");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private String lanMimeType(File f) {
        String name = f == null ? "" : f.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
            String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime != null && !mime.isEmpty()) return mime;
        }
        return "application/octet-stream";
    }

    /** 用 FileProvider 把接收到的文件交给系统预览；APK 直接走安装流程。 */
    private void openLanFile(File f) {
        if (f == null || !f.exists() || f.length() < 0) return;
        if (f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".apk")) {
            installApk(f);
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, lanMimeType(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可打开该文件的应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** 接收完成弹系统通知：用户可能停在别的页面，不能只靠页面内的一行文字。 */
    private void showLanReceivedNotification(String name, long size, File file) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channel = "vsp_lan_transfer";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(channel, "局域网文件互传",
                        NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("收到其他设备发来的文件时提醒");
                nm.createNotificationChannel(ch);
            }
            Intent open;
            try {
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
                open = new Intent(Intent.ACTION_VIEW);
                open.setDataAndType(uri, lanMimeType(file));
                open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            } catch (Throwable t) {
                open = new Intent(this, MainActivity.class);
                open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            }
            int flags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, name.hashCode() & 0x7fffffff, open, flags);
            androidx.core.app.NotificationCompat.Builder b =
                    new androidx.core.app.NotificationCompat.Builder(this, channel)
                            .setSmallIcon(android.R.drawable.stat_sys_download_done)
                            .setContentTitle("已收到文件：" + name)
                            .setContentText((size > 0 ? formatSize(size) + " · " : "") + "点击预览")
                            .setContentIntent(pi)
                            .setAutoCancel(true);
            nm.notify(0x5A19, b.build());
        } catch (Throwable ignored) { }
    }

    private void downloadLanFile(LanCore.FileEntry f) {
        if (lan == null || lanSelected == null) return;
        setLanTransfer(true, -1, "正在接收 " + f.name + "…");
        new Thread(() -> {
            File dest = new File(lanDownloadDir(), new File(f.name).getName());
            boolean ok = lan.download(lanSelected, f, dest, p ->
                    ui.post(() -> setLanTransfer(true, (int) (p * 100), "正在接收 " + f.name + " · " + (int) (p * 100) + "%")));
            ui.post(() -> {
                setLanTransfer(false, 0, null);
                Toast.makeText(this, ok ? "已接收，正在打开：" + f.name : "接收失败", Toast.LENGTH_SHORT).show();
                if (ok) {
                    showLanReceivedNotification(f.name, dest.length(), dest);
                    refreshStorage();
                    openLanFile(dest);
                }
            });
        }, "lan-dl").start();
    }

    private void pickLanUpload() {
        if (lan == null || lanSelected == null) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(intent, REQ_LAN_UPLOAD); }
        catch (Throwable t) { Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show(); }
    }

    /** 发送文本 / 剪贴板：对方收到后会自动写入系统剪贴板。 */
    private void showLanSendTextDialog() {
        if (lan == null || lanSelected == null) {
            Toast.makeText(this, "请先连接一台设备", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setTag("input");
        input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        input.setMinLines(3);
        input.setMaxLines(6);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        input.setHint("输入要发送的文本或链接，对方会直接收到");
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (cs != null && cs.length() > 0 && cs.length() <= 20000)
                    input.setText(cs.toString());
            }
        } catch (Throwable ignored) { }
        applyThemeToTree(input);

        AlertDialog dialog = dialogBuilder()
                .setTitle("发送到 " + lanSelected.name)
                .setView(input)
                .setPositiveButton("发送", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = input.getText().toString();
                    if (text.trim().isEmpty()) {
                        Toast.makeText(this, "内容不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    dialog.dismiss();
                    sendLanText(text);
                }));
        dialog.show();
        styleDialogPanel(dialog);
    }

    private void sendLanText(String text) {
        final LanCore core = lan;
        if (core == null) return;
        Toast.makeText(this, "正在发送文本…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = core.sendText(text);
            ui.post(() -> Toast.makeText(this, ok
                    ? "已发送，对方已写入剪贴板"
                    : "发送失败，请确认对方在线", Toast.LENGTH_SHORT).show());
        }, "lan-text").start();
    }

    /** 把当前远控帧保存到系统相册，方便留证或分享。 */
    private void saveLanScreenshot() {
        android.graphics.Bitmap captured = null;
        if (lanH264Mode) {
            // H.264 直接解到 Surface，没有可供保存的 JPEG 位图，改从当前可见的 TextureView 取帧。
            TextureView tv = lanFullscreen ? lanVideoFull : lanVideo;
            if (tv != null) {
                try {
                    int w = lanH264VideoWidth > 0 ? lanH264VideoWidth : tv.getWidth();
                    int h = lanH264VideoHeight > 0 ? lanH264VideoHeight : tv.getHeight();
                    if (w > 0 && h > 0) captured = tv.getBitmap(w, h);
                } catch (Throwable ignored) { }
            }
            if (captured == null) {
                Toast.makeText(this, "还没有收到对方画面", Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            android.graphics.Bitmap src = lanScreenBitmap;
            if (src == null || src.isRecycled()) {
                Toast.makeText(this, "还没有收到对方画面", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                captured = src.copy(android.graphics.Bitmap.Config.ARGB_8888, false);
            } catch (Throwable t) {
                Toast.makeText(this, "截图失败：画面正在刷新", Toast.LENGTH_SHORT).show();
                return;
            }
            if (captured == null) {
                Toast.makeText(this, "截图失败：画面正在刷新", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        final android.graphics.Bitmap copy = captured;
        new Thread(() -> {
            String name = "VSP_remote_" + new java.text.SimpleDateFormat(
                    "yyyyMMdd_HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".png";
            boolean ok = false;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    android.content.ContentValues cv = new android.content.ContentValues();
                    cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                    cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
                    cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                            android.os.Environment.DIRECTORY_PICTURES + "/VSP");
                    android.net.Uri uri = getContentResolver().insert(
                            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        java.io.OutputStream out = getContentResolver().openOutputStream(uri);
                        if (out != null) {
                            ok = copy.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                            out.close();
                        }
                    }
                } else {
                    String saved = android.provider.MediaStore.Images.Media.insertImage(
                            getContentResolver(), copy, name, "VSP 远控截图");
                    ok = saved != null;
                }
            } catch (Throwable ignored) { }
            copy.recycle();
            final boolean saved = ok;
            ui.post(() -> Toast.makeText(this,
                    saved ? "已保存到相册 Pictures/VSP" : "截图保存失败",
                    Toast.LENGTH_SHORT).show());
        }, "lan-screenshot").start();
    }

    /** 远控授权等待态：按钮变灰显示「等待授权…」，设备页保持可见，不提前切黑屏。 */
    private void setLanControlPendingUi(boolean pending) {
        if (lanControlButton != null) {
            lanControlButton.setEnabled(!pending);
            lanControlButton.setAlpha(pending ? 0.62f : 1f);
            lanControlButton.setText(pending ? "等待授权…" : "远程控制");
        }
        android.widget.TextView meta = pageLanDevice == null
                ? null : pageLanDevice.findViewById(R.id.lan_device_meta);
        if (meta != null && lanSelected != null) {
            meta.setText(pending
                    ? "等待对方授权…"
                    : "在线 · " + lanSelected.ip + " · " + (lanSelected.isAndroid() ? "手机" : "电脑"));
        }
    }

    /** 先向对方申请远控，对方弹窗同意并完成系统授权后才开始拉画面。 */
    private void startLanControl() {
        final LanCore core = lan;
        if (core == null || lanSelected == null) return;
        if (lanControlling || lanControlRequesting) return;
        final LanCore.Device dev = lanSelected;
        // 产品规则：手机只能远控电脑，手机对手机不提供远控入口。
        if (!"pc".equalsIgnoreCase(dev.kind)) {
            if (lanStatusText != null) lanStatusText.setText("仅支持手机控制电脑");
            return;
        }
        final int token = ++lanControlToken;
        lanControlRequesting = true;
        // 等待授权期间继续显示设备页：只把主按钮改成「等待授权…」，
        // 不提前铺黑画面，也不进入沉浸模式，避免白屏/空页。
        setLanControlPendingUi(true);
        if (lanStatusText != null) lanStatusText.setText("正在请求 " + dev.name + " 授权远程控制…");
        new Thread(() -> {
            try {
                LanCore.ControlSession session = core.requestControl(dev);
                if (token != lanControlToken || !lanControlRequesting) {
                    if (session != null) core.stopControl(dev, session.cid());
                    return;
                }
                if (session == null) { failLanControl(token, "远控请求发送失败，请确认对方在线"); return; }
                if ("busy".equals(session.result())) { failLanControl(token, dev.name + " 正在被其他设备控制"); return; }
                if (!"ok".equals(session.result()) && !"wait".equals(session.result())) {
                    failLanControl(token, "对方没有允许远程控制");
                    return;
                }
                lanControlCid = session.cid();
                // 对方已经处于授权状态时会直接回 ok，不必再空轮询一秒。
                if ("ok".equals(session.result())) {
                    ui.post(() -> beginLanControl(dev, session.cid(), token));
                    return;
                }
                long deadline = System.currentTimeMillis() + 60000;
                while (token == lanControlToken && lanControlRequesting && System.currentTimeMillis() < deadline) {
                    String r = core.pollControl(dev, session.cid());
                    if (token != lanControlToken) { core.stopControl(dev, session.cid()); return; }
                    if ("ok".equals(r)) { ui.post(() -> beginLanControl(dev, session.cid(), token)); return; }
                    if ("no".equals(r)) { failLanControl(token, "对方拒绝或未完成屏幕共享授权"); return; }
                    if ("busy".equals(r)) { failLanControl(token, "对方正在被其他设备控制"); return; }
                    try { Thread.sleep(700); } catch (InterruptedException e) { return; }
                }
                if (token == lanControlToken) {
                    core.stopControl(dev, session.cid());
                    failLanControl(token, "等待对方授权超时");
                }
            } catch (Throwable t) {
                // 申请期间 Activity 可能被系统回收，字段 lan 会被置空；这里用局部 core，
                // 任何网络/生命周期异常都只结束本次申请，不能让后台线程杀掉进程。
                failLanControl(token, "远控请求失败，请重试");
            }
        }, "lan-control-request").start();
    }

    private void beginLanControl(final LanCore.Device dev, String cid, int token) {
        if (token != lanControlToken || lan == null || lanSelected != dev) return;
        lanControlRequesting = false;
        lanControlling = true;
        lanControlCid = cid;
        setLanControlPendingUi(false);
        // 旧版被控端只认 tap/swipe；等 /screen-stream 握手成功后再切到 down/move/up。
        lanLegacyPeer = true;
        // 先留在竖屏的取景框里，用户点右下角全屏再进横屏；
        // 不再自动旋转，避免每次远控都把手机从手里“甩”成横屏。
        lanControlPanel.setVisibility(View.VISIBLE);
        // 内嵌远控保持设备页的头和共享目录，只把摄像机区域换成实时画面；
        // 不进沉浸模式，用户点右下角全屏再横屏铺满。
        setLanPageImmersive(false);
        if (lanControlButton != null) lanControlButton.setVisibility(View.GONE);
        setLanFullscreen(false);
        if (lanControlLoading != null) lanControlLoading.setVisibility(View.VISIBLE);
        showLanControls(false);
        refreshLanQualityUi();
        applyLanWindowFrameRate(lanFps);
        if (lanDeviceGlyph != null) lanDeviceGlyph.setVisibility(View.GONE);
        if (lanTransferEnabled) {
            showLanFiles(true);
            refreshLanFiles();
        } else {
            showLanFiles(false);
        }
        if (lanStatusText != null) lanStatusText.setText("正在加载 " + dev.name + " 的屏幕…");
        // 没有红色 X 之后，必须让用户知道返回键就是退出远控。
        Toast.makeText(this, "按返回键退出远程控制", Toast.LENGTH_SHORT).show();
        stopLanScreenStream();
        stopLanInputLoop();
        lanLastFrameBytes = null;
        lanReceivedFrame = false;
        lanFramePostPending = false;
        resetLanDecodePool();
        resetLanFps();
        if (lanVideoHost != null) lanVideoHost.setVisibility(View.VISIBLE);
        if (lanVideoHostFull != null) lanVideoHostFull.setVisibility(View.VISIBLE);
        resetLanH264Ui(false);
        if (lanScreen != null) { lanScreen.setCursorVisible(true); lanScreen.resetCursor(); }
        if (lanScreenFull != null) { lanScreenFull.setCursorVisible(true); lanScreenFull.resetCursor(); }
        lanZoomLevel = 1f;
        applyLanZoom();
        startLanInputLoop();
        startLanScreenStream(dev, token);
        startLanAudio(dev, token);
        loadLanMonitors(dev);
        // 电脑端可能已经回了 ok，但采集/推流没有真正起来。不能把用户永久扔在
        // “正在连接对方屏幕…”的黑页里；首帧 8 秒没到就退回设备页并说明原因。
        ui.postDelayed(() -> {
            if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
            if (!lanReceivedFrame) finishLanStream(token, "电脑端未响应，已退出远控");
        }, 8000);
    }

    /**
     * 优先使用长连接推流。旧版被控端没有 /screen-stream 时退回 200ms 单帧轮询，
     * 至少比原来的 700ms 明显跟手。网络抖动断流时短暂重连，对方真的停止共享才退出。
     */
    private void startLanScreenStream(final LanCore.Device dev, final int token) {
        final LanCore core = lan;
        if (core == null) return;
        Thread t = new Thread(() -> {
            // 解码从读流线程拆出来，两路并行；网络读取不再被 1080p JPEG 解码卡住。
            LanFrameDecoder decoder = new LanFrameDecoder(dev, token);
            try {
                boolean usedStream = false;
                boolean h264Allowed = true;
                int failures = 0;
                while (lanControlling && token == lanControlToken && lanSelected == dev) {
                    final int qGen = lanQualityGeneration;
                    // 优先硬件 H.264（解码直接上屏，零 JPEG 拷贝）；旧版被控端或
                    // 解码/显示层不可用时自动回退下面的 MJPEG 长连接与单帧轮询。
                    if (h264Allowed) {
                        LanCore.ScreenH264Stream h264 =
                                core.openScreenH264Stream(dev, lanQuality, lanFps);
                        if (h264 == null) {
                            if (qGen != lanQualityGeneration) continue;
                            if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                            h264Allowed = false;
                            failures = 0;
                        } else {
                            if (!lanControlling || token != lanControlToken || lanSelected != dev) {
                                h264.close();
                                return;
                            }
                            if (qGen != lanQualityGeneration) {
                                h264.close();
                                failures = 0;
                                continue;
                            }
                            lanH264Stream = h264;
                            lanLegacyPeer = false;
                            usedStream = true;
                            final int vw = Math.max(2, h264.width());
                            final int vh = Math.max(2, h264.height());
                            final java.util.concurrent.atomic.AtomicBoolean firstH264Frame =
                                    new java.util.concurrent.atomic.AtomicBoolean();
                            final LanH264Player[] playerHolder = new LanH264Player[1];
                            final LanH264Player player = new LanH264Player(vw, vh, lanFps,
                                    new LanH264Player.Listener() {
                                @Override public void onFrame(int width, int height, int bytes) {
                                    lanReceivedFrame = true;
                                    recordLanH264Frame(bytes);
                                    if (firstH264Frame.compareAndSet(false, true)) {
                                        ui.post(() -> {
                                            if (!lanControlling || token != lanControlToken
                                                    || lanSelected != dev
                                                    || lanH264Player != playerHolder[0]) return;
                                            if (lanControlLoading != null
                                                    && lanControlLoading.getVisibility() == View.VISIBLE)
                                                lanControlLoading.setVisibility(View.GONE);
                                            if (lanStatusText != null)
                                                lanStatusText.setText("远控中 · 手指移动即可移动对方鼠标");
                                        });
                                    }
                                }

                                @Override public void onFormatChanged(final int width, final int height) {
                                    if (width <= 0 || height <= 0) return;
                                    ui.post(() -> {
                                        if (!lanControlling || token != lanControlToken
                                                || lanSelected != dev
                                                || lanH264Player != playerHolder[0]) return;
                                        applyLanH264VideoSize(width, height);
                                    });
                                }
                            });
                            playerHolder[0] = player;
                            lanH264Player = player;
                            // 内嵌 TextureView 在进入远控前就已创建 Surface：网络线程立刻绑定，
                            // 避免主线程还没处理 beginLanH264Ui 时丢掉第一个关键帧。
                            syncLanH264Surface();
                            ui.post(() -> beginLanH264Ui(token, dev, player, vw, vh));
                            boolean decodeFailed = false;
                            boolean gotFrame = false;
                            try {
                                while (lanControlling && token == lanControlToken && lanSelected == dev) {
                                    if (qGen != lanQualityGeneration) break;
                                    LanCore.H264Packet packet = h264.readPacket();
                                    if (packet == null) break;
                                    if (packet.config) {
                                        player.setConfig(packet.data, packet.length);
                                        continue;
                                    }
                                    if (packet.length <= 0) continue;
                                    boolean ok = player.feed(packet.data, packet.length, packet.keyframe);
                                    if (player.hasDecodedFrame()) gotFrame = true;
                                    if (!ok) {
                                        decodeFailed = true;
                                        break;
                                    }
                                }
                            } catch (Throwable e) {
                                decodeFailed = true;
                            }
                            h264.close();
                            if (lanH264Stream == h264) lanH264Stream = null;
                            if (lanH264Player == player) lanH264Player = null;
                            player.release();
                            ui.post(() -> endLanH264Ui(token, dev, player));
                            if (!lanControlling || token != lanControlToken
                                    || lanSelected == null || lanSelected != dev) return;
                            if (qGen != lanQualityGeneration) {
                                failures = 0;
                                h264Allowed = true;
                                continue;
                            }
                            String cid = lanControlCid;
                            String state = cid == null ? "no" : core.pollControl(dev, cid);
                            if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                            if ("no".equals(state) || "busy".equals(state)) {
                                finishLanStream(token);
                                return;
                            }
                            if (decodeFailed || !gotFrame) {
                                // 还没出帧就断开或解码失败：本会话回退 MJPEG，避免反复重试黑屏；
                                // 切画质/帧率后仍会重新尝试 H.264。
                                h264Allowed = false;
                                failures = 0;
                                continue;
                            }
                            if (++failures >= 5) {
                                finishLanStream(token);
                                return;
                            }
                            try { Thread.sleep(400); } catch (InterruptedException e) { return; }
                            continue;
                        }
                    }
                    LanCore.ScreenStream stream = core.openScreenStream(dev, lanQuality, lanFps);
                    if (stream == null) {
                        if (qGen != lanQualityGeneration) {
                            h264Allowed = true;
                            continue;
                        }
                        if (!usedStream) {
                            // 旧版被控端没有 /screen-stream，只认 tap/swipe：切换输入方式。
                            lanLegacyPeer = true;
                            lanScreenPollFallback(dev, token, core);
                            return;
                        }
                        String cid = lanControlCid;
                        String state = cid == null ? "no" : core.pollControl(dev, cid);
                        if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                        if ("no".equals(state) || "busy".equals(state)) {
                            finishLanStream(token);
                            return;
                        }
                        if (++failures >= 5) {
                            finishLanStream(token);
                            return;
                        }
                        try { Thread.sleep(400); } catch (InterruptedException e) { return; }
                        continue;
                    }
                    if (!lanControlling || token != lanControlToken || lanSelected != dev) {
                        stream.close();
                        return;
                    }
                    lanScreenStream = stream;
                    lanLegacyPeer = false;
                    // 打开连接期间用户切了画质：立即关掉旧档位连接重连，避免一直停在旧画质。
                    if (qGen != lanQualityGeneration) {
                        stream.close();
                        if (lanScreenStream == stream) lanScreenStream = null;
                        failures = 0;
                        h264Allowed = true;
                        continue;
                    }
                    boolean gotFrame = false;
                    while (lanControlling && token == lanControlToken && lanSelected == dev) {
                        final byte[] shot = stream.readFrame();
                        if (shot == null) break;
                        gotFrame = true;
                        decoder.submit(shot);
                    }
                    stream.close();
                    if (lanScreenStream == stream) lanScreenStream = null;
                    if (!lanControlling || token != lanControlToken || lanSelected == null || lanSelected != dev) return;
                    // 画质切换导致主动断流：立即用新档位重连，不判成旧版被控端。
                    if (qGen != lanQualityGeneration) {
                        failures = 0;
                        h264Allowed = true;
                        continue;
                    }
                    if (gotFrame) { usedStream = true; failures = 0; }
                    String cid = lanControlCid;
                    String state = cid == null ? "no" : core.pollControl(dev, cid);
                    if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                    if ("no".equals(state) || "busy".equals(state)) {
                        finishLanStream(token);
                        return;
                    }
                    if (!usedStream) {
                        lanScreenPollFallback(dev, token, core);
                        return;
                    }
                    if (++failures >= 5) {
                        finishLanStream(token);
                        return;
                    }
                    try { Thread.sleep(400); } catch (InterruptedException e) { return; }
                }
            } catch (Throwable e) {
                // 解码/网络/Socket 的意外异常只结束本次拉流，不能让后台线程杀进程。
                finishLanStream(token);
            } finally {
                decoder.close();
            }
        }, "lan-screen-stream");
        lanScreenThread = t;
        t.start();
    }

    /** 推流断开且确认无法恢复：收尾并给出明确提示。 */
    private void finishLanStream(final int token) {
        finishLanStream(token, "对方已停止屏幕共享");
    }

    private void finishLanStream(final int token, final String message) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (lanControlling && token == lanControlToken) {
                stopLanControl(false);
                if (lanStatusText != null) lanStatusText.setText(message);
            }
        });
    }

    /** 兼容旧版被控端：没有流式接口时仍能看画面。 */
    private void lanScreenPollFallback(final LanCore.Device dev, final int token, final LanCore core) {
        while (lanControlling && token == lanControlToken && lanSelected == dev) {
            final byte[] shot = core.screen(dev, lanQuality, lanFps);
            if (shot != null && !lanFramePostPending) {
                final android.graphics.Bitmap bmp = decodeLanFrame(shot);
                if (bmp != null) {
                    lanFramePostPending = true;
                    ui.post(() -> {
                        lanFramePostPending = false;
                        if (lanControlling && token == lanControlToken && lanSelected == dev) {
                            lanLastFrameBytes = shot;
                            setLanScreenBitmap(bmp);
                            countLanFrame();
                        } else if (!bmp.isRecycled()) {
                            bmp.recycle();
                        }
                    });
                }
            }
            try { Thread.sleep(200); } catch (InterruptedException e) { return; }
        }
    }

    /** 当前可见远控画面需要多宽：非全屏按内嵌卡宽度，全屏按全屏层宽度。 */
    private int lanDecodeTargetWidth() {
        RemoteScreenView view = lanFullscreen ? lanScreenFull : lanScreen;
        int width = view == null ? 0 : view.getWidth();
        if (width <= 0) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            width = lanFullscreen ? Math.max(dm.widthPixels, dm.heightPixels) : dm.widthPixels;
        }
        return Math.max(1, width);
    }

    /** 只读取 JPEG 头算抽点倍数，避免为了 770px 宽的预览解码整张 1080p。 */
    private int lanSampleForFrame(byte[] shot) {
        try {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(shot, 0, shot.length, bounds);
            int sourceWidth = bounds.outWidth;
            int targetWidth = lanDecodeTargetWidth();
            int sample = 1;
            // 预览卡宽度接近 1080p 时，旧条件会判成 sample=1，手机每帧都要解完整
            // 1920x1080；120fps 下解码线程被拖出抖动。只要 1/2 分辨率仍覆盖 85%
            // 的目标宽度，就直接解 960x540，手机上几乎看不出差别，帧率会稳很多。
            while (sourceWidth > 0 && sourceWidth / (sample * 2) >= targetWidth * 0.85) {
                sample *= 2;
            }
            return sample;
        } catch (Throwable t) {
            return 1;
        }
    }

    /**
     * 按当前视图需要的尺寸解码：预览卡只有 770px 左右宽，抽点后解码像素降到 1/4，
     * 帧率能明显抬起来；进入全屏后自动回到 1920x1080 原始分辨率，清晰度不降。
     * 抽点是 2 的幂，BitmapFactory 直接跳过整块 DCT，不是先解大图再缩放。
     */
    private android.graphics.Bitmap decodeLanFrame(byte[] shot) {
        try {
            int sample = lanSampleForFrame(shot);
            android.graphics.BitmapFactory.Options opt = new android.graphics.BitmapFactory.Options();
            opt.inSampleSize = sample;
            opt.inScaled = false;
            opt.inDither = false;
            opt.inPreferredConfig = android.graphics.Bitmap.Config.RGB_565;
            opt.inMutable = true;
            android.graphics.Bitmap reuse = null;
            synchronized (lanDecodePool) {
                if (sample != lanDecodeSample) {
                    // 预览/全屏切换后位图尺寸变了，旧池子不能当 inBitmap 复用。
                    lanDecodePool.clear();
                    lanDecodePoolIndex = 0;
                    lanDecodeSample = sample;
                }
                if (lanDecodePool.size() >= 6) {
                    for (int i = 0; i < lanDecodePool.size(); i++) {
                        int idx = (lanDecodePoolIndex + i) % lanDecodePool.size();
                        android.graphics.Bitmap b = lanDecodePool.get(idx);
                        if (!b.isRecycled() && b != lanScreenBitmap && b != lanPreviousScreenBitmap) {
                            reuse = b;
                            lanDecodePoolIndex = (idx + 1) % lanDecodePool.size();
                            break;
                        }
                    }
                }
                opt.inBitmap = reuse;
            }
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(shot, 0, shot.length, opt);
            if (bmp == null) return null;
            if (bmp != reuse) {
                synchronized (lanDecodePool) {
                    // 解码期间画质/全屏可能已经切档，旧尺寸的位图不要再塞回池子。
                    if (sample == lanDecodeSample && lanDecodePool.size() < 6) lanDecodePool.add(bmp);
                }
            }
            return bmp;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 画质或设备切换后旧尺寸的位图不再适用，清空池子让下一帧重新按新尺寸建池。 */
    private void resetLanDecodePool() {
        synchronized (lanDecodePool) {
            lanDecodePool.clear();
            lanDecodePoolIndex = 0;
            lanDecodeSample = 1;
        }
    }

    /**
     * 三路并行 JPEG 解码。读流线程只把最新一帧放进单槽队列，解码完成后回主线程显示；
     * 1080p 120fps 下单路解码约 8~12ms，三路并行才能跟上 120fps 的到达速度。
     * UI 还在画上一帧时直接丢新帧，位图留在池里复用，不排队、不堆积。
     */
    private final class LanFrameDecoder {
        private final LanCore.Device dev;
        private final int token;
        private final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(3, r -> {
                    Thread t = new Thread(r, "lan-frame-decode");
                    t.setDaemon(true);
                    return t;
                });
        private final java.util.concurrent.ConcurrentLinkedQueue<PendingFrame> pending =
                new java.util.concurrent.ConcurrentLinkedQueue<>();
        private final java.util.concurrent.atomic.AtomicInteger active =
                new java.util.concurrent.atomic.AtomicInteger();
        private final java.util.concurrent.atomic.AtomicLong nextSeq =
                new java.util.concurrent.atomic.AtomicLong();
        private final java.util.concurrent.atomic.AtomicBoolean firstShown =
                new java.util.concurrent.atomic.AtomicBoolean();
        private long deliveredSeq;
        private volatile boolean closed;

        LanFrameDecoder(LanCore.Device dev, int token) {
            this.dev = dev;
            this.token = token;
        }

        void submit(byte[] shot) {
            if (closed || shot == null) return;
            pending.add(new PendingFrame(nextSeq.incrementAndGet(), shot));
            // 只保留最新 3 帧给 3 个解码线程；再旧的帧即使解出来也会被 deliveredSeq 丢掉。
            while (pending.size() > 3) pending.poll();
            pump();
        }

        private void pump() {
            while (!closed && active.get() < 3) {
                if (pending.isEmpty()) return;
                if (active.incrementAndGet() > 3) {
                    active.decrementAndGet();
                    return;
                }
                try {
                    pool.execute(this::work);
                } catch (Throwable t) {
                    active.decrementAndGet();
                    return;
                }
            }
        }

        private void work() {
            try {
                PendingFrame p = pending.poll();
                if (p == null || closed) return;
                Bitmap bmp = decodeLanFrame(p.data);
                if (bmp == null) return;
                deliver(bmp, p);
            } finally {
                active.decrementAndGet();
                if (!closed) pump();
            }
        }

        private void deliver(Bitmap bmp, PendingFrame p) {
            synchronized (this) {
                if (closed || p.id <= deliveredSeq || lanFramePostPending) return;
                deliveredSeq = p.id;
                lanFramePostPending = true;
            }
            ui.post(() -> {
                lanFramePostPending = false;
                if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                lanLastFrameBytes = p.data;
                setLanScreenBitmap(bmp);
                countLanFrame();
                if (firstShown.compareAndSet(false, true) && lanStatusText != null) {
                    lanStatusText.setText("远控中 · 手指移动即可移动对方鼠标");
                }
            });
        }

        void close() {
            closed = true;
            pending.clear();
            pool.shutdownNow();
        }
    }

    private static final class PendingFrame {
        final long id;
        final byte[] data;

        PendingFrame(long id, byte[] data) {
            this.id = id;
            this.data = data;
        }
    }

    private void failLanControl(int token, String message) {
        ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (token != lanControlToken) return;
            lanControlRequesting = false;
            lanControlling = false;
            lanControlCid = null;
            setLanControlPendingUi(false);
            dismissLanQualityPopup();
            if (lanControlPanel != null) lanControlPanel.setVisibility(View.GONE);
            if (lanDeviceGlyph != null) lanDeviceGlyph.setVisibility(View.VISIBLE);
            setLanPageImmersive(false);
            showLanFiles(lanTransferEnabled);
            positionLanControlButton();
            if (lanStatusText != null) lanStatusText.setText(message);
        });
    }

    /** 停止本机拉流；notifyPeer=true 时同时通知对方关闭屏幕共享。 */
    private void stopLanControl(boolean notifyPeer) {
        lanControlToken++;
        lanControlRequesting = false;
        dismissLanQualityPopup();
        String cid = lanControlCid;
        LanCore.Device dev = lanSelected;
        lanControlCid = null;
        stopLanControlLoop();
        final LanCore core = lan;
        if (notifyPeer && cid != null && dev != null && core != null) {
            final LanCore.Device target = dev;
            final String session = cid;
            new Thread(() -> {
                try { core.stopControl(target, session); } catch (Throwable ignored) { }
            }, "lan-control-stop").start();
        }
    }

    private void stopLanScreenStream() {
        LanCore.ScreenStream stream = lanScreenStream;
        lanScreenStream = null;
        if (stream != null) stream.close();
        LanCore.ScreenH264Stream h264 = lanH264Stream;
        lanH264Stream = null;
        if (h264 != null) h264.close();
        LanH264Player player = lanH264Player;
        lanH264Player = null;
        if (player != null) player.release();
        Thread t = lanScreenThread;
        lanScreenThread = null;
        if (t != null) t.interrupt();
    }

    /** 远程声音：独立连接播放；对方不支持时静默放弃，不影响画面远控。 */
    private void startLanAudio(final LanCore.Device dev, final int token) {
        final LanCore core = lan;
        if (core == null) return;
        Thread t = new Thread(() -> {
            int failures = 0;
            while (lanControlling && token == lanControlToken && lanSelected == dev) {
                LanCore.AudioStream stream = core.openAudioStream(dev);
                if (stream == null) {
                    if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                    // 旧版被控端没有 /audio-stream：重试三次无果就停止尝试。
                    if (++failures >= 3) return;
                    try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
                    continue;
                }
                failures = 0;
                final LanAudioPlayer player = new LanAudioPlayer(stream, lanAudioMuted, null);
                lanAudioStream = stream;
                lanAudioPlayer = player;
                if (!player.start()) {
                    if (lanAudioStream == stream) lanAudioStream = null;
                    if (lanAudioPlayer == player) lanAudioPlayer = null;
                    stream.close();
                    return;
                }
                while (lanControlling && token == lanControlToken && lanSelected == dev
                        && lanAudioPlayer == player && !player.isEnded()) {
                    try { Thread.sleep(150); } catch (InterruptedException e) { return; }
                }
                if (lanAudioPlayer == player) lanAudioPlayer = null;
                if (lanAudioStream == stream) lanAudioStream = null;
                player.stop();
                if (!lanControlling || token != lanControlToken || lanSelected != dev) return;
                // 短断流自动重连，静音状态保持不变。
                try { Thread.sleep(400); } catch (InterruptedException e) { return; }
            }
        }, "lan-audio-stream");
        lanAudioThread = t;
        t.start();
    }

    private void stopLanAudio() {
        LanAudioPlayer player = lanAudioPlayer;
        lanAudioPlayer = null;
        if (player != null) player.stop();
        LanCore.AudioStream stream = lanAudioStream;
        lanAudioStream = null;
        if (stream != null) stream.close();
        Thread t = lanAudioThread;
        lanAudioThread = null;
        if (t != null && t != Thread.currentThread()) t.interrupt();
    }

    private void toggleLanAudioMute() {
        lanAudioMuted = !lanAudioMuted;
        if (prefs != null) prefs.edit().putBoolean(KEY_LAN_AUDIO_MUTED, lanAudioMuted).apply();
        LanAudioPlayer player = lanAudioPlayer;
        if (player != null) player.setMuted(lanAudioMuted);
        refreshLanAudioMuteUi();
        Toast.makeText(this, lanAudioMuted ? "远程声音已静音" : "远程声音已开启",
                Toast.LENGTH_SHORT).show();
    }

    private void refreshLanAudioMuteUi() {
        int icon = lanAudioMuted ? R.drawable.ic_volume_off : R.drawable.ic_volume;
        String desc = lanAudioMuted ? "远程声音：静音" : "远程声音：开启";
        if (lanAudioQuick != null) {
            lanAudioQuick.setImageResource(icon);
            lanAudioQuick.setContentDescription(desc);
        }
        if (lanAudioFull != null) {
            lanAudioFull.setImageResource(icon);
            lanAudioFull.setContentDescription(desc);
        }
    }

    // ---------------- 硬件 H.264 远控画面（TextureView + MediaCodec） ----------------

    private TextureView.SurfaceTextureListener createLanVideoSurfaceListener(final boolean full) {
        return new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int width, int height) {
                if (st == null) return;
                Surface created = new Surface(st);
                Surface old = full ? lanVideoSurfaceFull : lanVideoSurface;
                if (full) lanVideoSurfaceFull = created;
                else lanVideoSurface = created;
                if (old != null && old != created) {
                    LanH264Player p = lanH264Player;
                    if (p != null) p.clearSurface(old);
                    try { old.release(); } catch (Throwable ignored) { }
                }
                if (lanH264Mode) {
                    layoutLanH264Hosts();
                    updateLanH264Transforms();
                    syncLanH264Surface();
                }
            }

            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int width, int height) {
                if (lanH264Mode) {
                    layoutLanH264Hosts();
                    updateLanH264Transforms();
                }
            }

            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                Surface old = full ? lanVideoSurfaceFull : lanVideoSurface;
                if (full) lanVideoSurfaceFull = null;
                else lanVideoSurface = null;
                if (old != null) {
                    LanH264Player p = lanH264Player;
                    if (p != null) p.clearSurface(old);
                    try { old.release(); } catch (Throwable ignored) { }
                }
                return true;
            }

            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) { }
        };
    }

    /** 网络线程打开 H.264 流后切到外置纹理画面：手势层透明，只负责触摸和鼠标指针。 */
    private void beginLanH264Ui(final int token, final LanCore.Device dev,
            final LanH264Player player, int width, int height) {
        if (!lanControlling || token != lanControlToken || lanSelected != dev
                || lanH264Player != player) return;
        lanH264Mode = true;
        lanH264VideoWidth = Math.max(2, width);
        lanH264VideoHeight = Math.max(2, height);
        resetLanH264Stats();
        if (lanVideoHost != null) lanVideoHost.setVisibility(View.VISIBLE);
        if (lanVideoHostFull != null) lanVideoHostFull.setVisibility(View.VISIBLE);
        if (lanScreen != null) {
            lanScreen.setVideoSize(lanH264VideoWidth, lanH264VideoHeight);
            lanScreen.setExternalVideo(true);
        }
        if (lanScreenFull != null) {
            lanScreenFull.setVideoSize(lanH264VideoWidth, lanH264VideoHeight);
            lanScreenFull.setExternalVideo(true);
        }
        layoutLanH264Hosts();
        updateLanH264Transforms();
        syncLanH264Surface();
    }

    /** H.264 流结束（切档重连/解码失败回退）：恢复手势层的位图绘制模式。 */
    private void endLanH264Ui(final int token, final LanCore.Device dev, final LanH264Player player) {
        if (token != lanControlToken || lanSelected != dev) return;
        if (lanH264Player != null && lanH264Player != player) return;
        if (!lanH264Mode) return;
        lanH264Mode = false;
        resetLanH264Stats();
        resetLanH264HostLayout();
        if (lanScreen != null) lanScreen.setExternalVideo(false);
        if (lanScreenFull != null) lanScreenFull.setExternalVideo(false);
    }

    /** 退出远控/开始新远控时重置 H.264 显示状态；退出时同时隐藏纹理层，避免继续合成。 */
    private void resetLanH264Ui(boolean hideHosts) {
        lanH264Mode = false;
        lanH264VideoWidth = 0;
        lanH264VideoHeight = 0;
        resetLanH264Stats();
        resetLanH264HostLayout();
        if (lanScreen != null) {
            lanScreen.setExternalVideo(false);
            lanScreen.setVideoSize(0, 0);
        }
        if (lanScreenFull != null) {
            lanScreenFull.setExternalVideo(false);
            lanScreenFull.setVideoSize(0, 0);
        }
        if (hideHosts) {
            if (lanVideoHost != null) lanVideoHost.setVisibility(View.GONE);
            if (lanVideoHostFull != null) lanVideoHostFull.setVisibility(View.GONE);
        }
    }

    private void resetLanH264HostLayout() {
        resetLanH264HostLayout(lanVideoHost);
        resetLanH264HostLayout(lanVideoHostFull);
    }

    private void resetLanH264HostLayout(FrameLayout host) {
        if (host == null) return;
        ViewGroup.LayoutParams raw = host.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int gravity = Gravity.TOP | Gravity.START;
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.height != ViewGroup.LayoutParams.MATCH_PARENT
                || lp.leftMargin != 0 || lp.topMargin != 0 || lp.gravity != gravity) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.leftMargin = 0;
            lp.topMargin = 0;
            lp.gravity = gravity;
            host.setLayoutParams(lp);
        }
    }

    private void applyLanH264VideoSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        if (width == lanH264VideoWidth && height == lanH264VideoHeight) return;
        lanH264VideoWidth = width;
        lanH264VideoHeight = height;
        if (lanScreen != null) lanScreen.setVideoSize(width, height);
        if (lanScreenFull != null) lanScreenFull.setVideoSize(width, height);
        layoutLanH264Hosts();
        updateLanH264Transforms();
    }

    private void layoutLanH264Hosts() {
        layoutLanH264Host(lanScreen, lanVideoHost);
        layoutLanH264Host(lanScreenFull, lanVideoHostFull);
    }

    private void layoutLanH264Host(RemoteScreenView screen, FrameLayout host) {
        if (screen == null || host == null) return;
        int videoW = lanH264VideoWidth, videoH = lanH264VideoHeight;
        int viewW = screen.getWidth(), viewH = screen.getHeight();
        if (videoW <= 0 || videoH <= 0 || viewW <= 0 || viewH <= 0) return;
        float scale = Math.min(viewW / (float) videoW, viewH / (float) videoH);
        int w = Math.max(1, Math.round(videoW * scale));
        int h = Math.max(1, Math.round(videoH * scale));
        int left = Math.round((viewW - w) / 2f);
        int top = Math.round((viewH - h) / 2f);
        ViewGroup.LayoutParams raw = host.getLayoutParams();
        if (!(raw instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
        int gravity = Gravity.TOP | Gravity.START;
        if (lp.width != w || lp.height != h || lp.leftMargin != left || lp.topMargin != top
                || lp.gravity != gravity) {
            lp.width = w;
            lp.height = h;
            lp.leftMargin = left;
            lp.topMargin = top;
            lp.gravity = gravity;
            host.setLayoutParams(lp);
        }
    }

    private void updateLanH264Transforms() {
        updateLanH264Transform(lanScreen, lanVideo);
        updateLanH264Transform(lanScreenFull, lanVideoFull);
    }

    /** TextureView 本身铺满按原始比例算出的画面框，这里只补手势层当前的缩放矩阵。 */
    private void updateLanH264Transform(RemoteScreenView screen, TextureView tv) {
        if (tv == null) return;
        Matrix matrix = new Matrix();
        if (screen != null) {
            int videoW = lanH264VideoWidth, videoH = lanH264VideoHeight;
            int viewW = screen.getWidth(), viewH = screen.getHeight();
            if (videoW > 0 && videoH > 0 && viewW > 0 && viewH > 0) {
                float scale = Math.min(viewW / (float) videoW, viewH / (float) videoH);
                float w = videoW * scale, h = videoH * scale;
                float left = (viewW - w) / 2f;
                float top = (viewH - h) / 2f;
                float zoom = screen.getZoomLevel();
                if (zoom > 1.001f) {
                    float px = screen.getZoomFocusX() - left;
                    float py = screen.getZoomFocusY() - top;
                    if (px < 0f || px > w) px = w / 2f;
                    if (py < 0f || py > h) py = h / 2f;
                    matrix.setScale(zoom, zoom, px, py);
                }
            }
        }
        tv.setTransform(matrix);
    }

    private void syncLanH264Surface() {
        LanH264Player player = lanH264Player;
        if (player == null) return;
        Surface target = null;
        if (lanFullscreen) {
            if (lanVideoSurfaceFull != null && lanVideoSurfaceFull.isValid()) target = lanVideoSurfaceFull;
            else if (lanVideoSurface != null && lanVideoSurface.isValid()) target = lanVideoSurface;
        } else if (lanVideoSurface != null && lanVideoSurface.isValid()) {
            target = lanVideoSurface;
        }
        if (target != null) player.setSurface(target);
    }

    private void resetLanH264Stats() {
        synchronized (lanH264StatsLock) {
            lanH264StatsStart = 0;
            lanH264StatsFrames = 0;
            lanH264StatsBytes = 0;
        }
    }

    /** 硬件解码回调在网络线程，逐帧计数并每秒回到主线程刷新一次 FPS/Mbps。 */
    private void recordLanH264Frame(int bytes) {
        final int fps;
        final double mbps;
        synchronized (lanH264StatsLock) {
            long now = android.os.SystemClock.elapsedRealtime();
            if (lanH264StatsStart == 0) lanH264StatsStart = now;
            lanH264StatsFrames++;
            if (bytes > 0) lanH264StatsBytes += bytes;
            long elapsed = now - lanH264StatsStart;
            if (elapsed < 1000) return;
            fps = (int) Math.round(lanH264StatsFrames * 1000.0 / elapsed);
            mbps = lanH264StatsBytes * 8.0 / elapsed / 1000.0;
            lanH264StatsStart = now;
            lanH264StatsFrames = 0;
            lanH264StatsBytes = 0;
        }
        ui.post(() -> {
            if (!lanControlling) return;
            String text = fps + " FPS · "
                    + String.format(java.util.Locale.US, "%.1f", mbps) + "Mbps";
            if (lanStreamFpsText != null) lanStreamFpsText.setText(text);
            if (lanStreamFpsFullText != null) lanStreamFpsFullText.setText(text);
        });
    }

    private void stopLanControlLoop() {
        lanControlling = false;
        applyLanWindowFrameRate(60);
        stopLanScreenStream();
        stopLanAudio();
        stopLanInputLoop();
        resetLanH264Ui(true);
        setLanFullscreen(false);
        setLanControlPendingUi(false);
        if (lanScreen != null) lanScreen.setCursorVisible(false);
        if (lanScreenFull != null) lanScreenFull.setCursorVisible(false);
        if (lanControlPanel != null) lanControlPanel.setVisibility(View.GONE);
        setLanTextBarVisible(false);
        if (lanDeviceGlyph != null) lanDeviceGlyph.setVisibility(View.VISIBLE);
        hideLanControlsNow();
        setLanPageImmersive(false);
        // 竖屏内嵌远控也会隐藏系统栏；退出时必须显式恢复，不能依赖 setLanFullscreen(false)
        // 的 early-return（lanFullscreen 本来就是 false）。
        applyImmersive(false);
        if (lanControlLoading != null) lanControlLoading.setVisibility(View.GONE);
        resetLanFps();
        releaseLanScreenBitmap();
        positionLanControlButton();
    }

    /** 退出远控并回到设备页，恢复标题、文件区和设备示意图。 */
    private void stopLanControlAndShowDevice() {
        stopLanControl(true);
        if (lanTransferEnabled) {
            showLanFiles(true);
            refreshLanFiles();
        } else {
            showLanFiles(false);
        }
    }

    /** 远控时隐藏标题、文件区和主操作，并把页面内边距收掉，让画面铺满。 */
    private void setLanPageImmersive(boolean on) {
        // 根布局默认 fitsSystemWindows，横屏沉浸时会把状态栏/挖孔 inset 留成白边；
        // 远控期间临时让内容真正铺到屏幕四角，退出再恢复。
        if (root != null) {
            if (on) {
                if (!lanRootFitsSaved) {
                    lanRootFits = root.getFitsSystemWindows();
                    lanRootFitsSaved = true;
                }
                // fitsSystemWindows 已经把状态栏高度写进 root 的 padding，只改 flag 不会把旧 padding 收回，
                // 横屏后就会在画面上方留下一条白边；远控时连 padding 一起清零并记住原值。
                if (!lanWindowPadSaved) {
                    lanWindowPadL = root.getPaddingLeft();
                    lanWindowPadT = root.getPaddingTop();
                    lanWindowPadR = root.getPaddingRight();
                    lanWindowPadB = root.getPaddingBottom();
                    lanWindowPadSaved = true;
                }
                root.setFitsSystemWindows(false);
                root.setPadding(0, 0, 0, 0);
                root.requestApplyInsets();
            } else {
                root.setFitsSystemWindows(lanRootFitsSaved ? lanRootFits : true);
                if (lanWindowPadSaved) {
                    root.setPadding(lanWindowPadL, lanWindowPadT, lanWindowPadR, lanWindowPadB);
                    lanWindowPadSaved = false;
                }
                root.requestApplyInsets();
            }
        }
        View topBar = findViewById(R.id.top_bar);
        if (topBar != null) {
            if (on) {
                if (!lanTopBarSaved) {
                    lanTopBarVisibility = topBar.getVisibility();
                    lanTopBarSaved = true;
                }
                topBar.setVisibility(View.GONE);
            } else if (lanTopBarSaved) {
                topBar.setVisibility(lanTopBarVisibility);
                lanTopBarSaved = false;
            }
        }
        // 系统栏/挖孔区域露出的底色也要跟远控画面一致，避免横屏后四周出现白边。
        if (pageLanDevice != null) {
            pageLanDevice.setBackgroundColor(on
                    ? Color.BLACK
                    : (P != null ? P.bg : Color.WHITE));
        }
        if (lanDeviceHeader != null)
            lanDeviceHeader.setVisibility(on ? View.GONE : View.VISIBLE);
        if (lanFileScroll != null) {
            boolean files = !on && lanTransferEnabled;
            lanFileScroll.setVisibility(files ? View.VISIBLE : View.GONE);
        }
        if (lanControlButton != null) {
            boolean show = !on && lanRemoteEnabled;
            lanControlButton.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) lanControlButton.post(this::positionLanControlButton);
        }
        View upload = pageLanDevice == null ? null : pageLanDevice.findViewById(R.id.lan_btn_upload);
        if (upload != null)
            upload.setVisibility(!on && lanTransferEnabled ? View.VISIBLE : View.GONE);
        View text = pageLanDevice == null ? null : pageLanDevice.findViewById(R.id.lan_btn_text);
        if (text != null)
            text.setVisibility(!on && lanTransferEnabled ? View.VISIBLE : View.GONE);
        View meta = pageLanDevice == null ? null : pageLanDevice.findViewById(R.id.lan_device_meta);
        if (meta != null) meta.setVisibility(on ? View.GONE : View.VISIBLE);
        if (lanDeviceRoot != null) {
            if (on) {
                if (!lanRootPaddingSaved) {
                    lanRootPadL = lanDeviceRoot.getPaddingLeft();
                    lanRootPadT = lanDeviceRoot.getPaddingTop();
                    lanRootPadR = lanDeviceRoot.getPaddingRight();
                    lanRootPadB = lanDeviceRoot.getPaddingBottom();
                    lanRootPaddingSaved = true;
                }
                lanDeviceRoot.setPadding(0, 0, 0, 0);
            } else if (lanRootPaddingSaved) {
                lanDeviceRoot.setPadding(lanRootPadL, lanRootPadT, lanRootPadR, lanRootPadB);
                lanRootPaddingSaved = false;
            }
        }
        // 系统栏即使隐藏也会保留底色；远控用黑色，退出后跟随主题。
        if (on) {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        } else if (P != null) {
            getWindow().setStatusBarColor(P.bg);
            getWindow().setNavigationBarColor(P.bg);
        }
        applyLanHighRefresh(on);
    }

    /** 主按钮贴着设备示意图里的屏幕矩形居中，不再悬在预览区正中间。 */
    private void positionLanControlButton() {
        if (lanControlButton == null || lanDeviceGlyph == null || lanDeviceStage == null) return;
        if (lanControlling || lanControlButton.getVisibility() != View.VISIBLE) return;
        if (lanDeviceGlyph.getWidth() <= 0 || lanDeviceGlyph.getHeight() <= 0) return;
        RectF screen = new RectF();
        lanDeviceGlyph.getScreenRect(screen);
        if (screen.isEmpty()) return;
        int w = lanControlButton.getWidth();
        int h = lanControlButton.getHeight();
        if (w <= 0 || h <= 0) {
            lanControlButton.post(this::positionLanControlButton);
            return;
        }
        float margin = dp(4);
        float x = screen.centerX() - w / 2f;
        float y = screen.centerY() - h / 2f;
        x = Math.max(screen.left + margin, Math.min(x, screen.right - w - margin));
        y = Math.max(screen.top + margin, Math.min(y, screen.bottom - h - margin));
        lanControlButton.setX(x);
        lanControlButton.setY(y);
    }

    private void dismissLanQualityPopup() {
        PopupWindow popup = lanQualityPopup;
        lanQualityPopup = null;
        if (popup == null) return;
        try { popup.dismiss(); } catch (Throwable ignored) { }
    }

    /**
     * 远控期间请求屏幕支持的最高刷新率（优先 120Hz），退出时恢复进入前的显示模式。
     * 部分机型/模拟器不支持动态切换，失败时静默保持原样，不影响远控本身。
     */
    private void applyLanHighRefresh(boolean on) {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Window window = getWindow();
            WindowManager.LayoutParams lp = window.getAttributes();
            if (on) {
                if (lanDefaultDisplayModeId < 0) lanDefaultDisplayModeId = lp.preferredDisplayModeId;
                android.view.Display display = window.getWindowManager().getDefaultDisplay();
                android.view.Display.Mode best = null;
                for (android.view.Display.Mode mode : display.getSupportedModes()) {
                    float rate = mode.getRefreshRate();
                    if (rate < 90f) continue;
                    if (best == null
                            || rate > best.getRefreshRate() + 0.01f
                            || (Math.abs(rate - best.getRefreshRate()) <= 0.01f
                            && (long) mode.getPhysicalWidth() * mode.getPhysicalHeight()
                            > (long) best.getPhysicalWidth() * best.getPhysicalHeight())) {
                        best = mode;
                    }
                }
                if (best != null && lp.preferredDisplayModeId != best.getModeId()) {
                    lp.preferredDisplayModeId = best.getModeId();
                    window.setAttributes(lp);
                }
            } else if (lanDefaultDisplayModeId >= 0) {
                if (lp.preferredDisplayModeId != lanDefaultDisplayModeId) {
                    lp.preferredDisplayModeId = lanDefaultDisplayModeId;
                    window.setAttributes(lp);
                }
                lanDefaultDisplayModeId = -1;
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 远控浮层：显示后 5 秒无操作自动淡出，点右侧常驻手柄重新唤出。
     * 隐藏后整层 GONE，不会拦截 RemoteScreenView 的触摸。
     */
    private void showLanControls(boolean fullscreen) {
        if (!lanControlling) return;
        View overlay = fullscreen ? lanFullscreenOverlay : lanControlOverlay;
        if (overlay == null) return;
        boolean wasVisible = overlay.getVisibility() == View.VISIBLE;
        overlay.animate().cancel();
        overlay.setVisibility(View.VISIBLE);
        overlay.setAlpha(1f);
        if (!wasVisible) {
            overlay.setAlpha(0f);
            overlay.animate().alpha(1f).setDuration(150).start();
        }
        updateLanHandleIcons();
        scheduleLanControlsHide(fullscreen);
    }

    /** 控件浮层展开时收起右侧手柄，避免画面右边一直挂着一个 X；浮层隐藏后再露出滑杆。 */
    private void updateLanHandleIcons() {
        boolean visible = lanFullscreen
                ? lanFullscreenOverlay != null && lanFullscreenOverlay.getVisibility() == View.VISIBLE
                : lanControlOverlay != null && lanControlOverlay.getVisibility() == View.VISIBLE;
        int visibility = visible ? View.GONE : View.VISIBLE;
        String desc = "显示远控控件";
        if (lanControlsHandle != null) {
            lanControlsHandle.setImageResource(R.drawable.ic_tune);
            lanControlsHandle.setContentDescription(desc);
            lanControlsHandle.setVisibility(visibility);
        }
        if (lanControlsHandleFull != null) {
            lanControlsHandleFull.setImageResource(R.drawable.ic_tune);
            lanControlsHandleFull.setContentDescription(desc);
            lanControlsHandleFull.setVisibility(visibility);
        }
    }

    private void scheduleLanControlsHide(boolean fullscreen) {
        lanControlsHideToken++;
        final int token = lanControlsHideToken;
        ui.postDelayed(() -> {
            if (token != lanControlsHideToken || !lanControlling || fullscreen != lanFullscreen) return;
            View overlay = fullscreen ? lanFullscreenOverlay : lanControlOverlay;
            if (overlay == null || overlay.getVisibility() != View.VISIBLE) return;
            overlay.animate().cancel();
            overlay.animate().alpha(0f).setDuration(200).withEndAction(() -> {
                if (token != lanControlsHideToken || !lanControlling || fullscreen != lanFullscreen) {
                    overlay.setAlpha(1f);
                    return;
                }
                overlay.setVisibility(View.GONE);
                overlay.setAlpha(1f);
                updateLanHandleIcons();
            }).start();
        }, 5000);
    }

    /** 手指碰到画面时唤出控件；已经显示则只重置 5 秒计时。 */
    private void pokeLanControls() {
        if (!lanControlling) return;
        boolean fullscreen = lanFullscreen;
        View overlay = fullscreen ? lanFullscreenOverlay : lanControlOverlay;
        if (overlay == null) return;
        if (overlay.getVisibility() != View.VISIBLE) {
            showLanControls(fullscreen);
            return;
        }
        overlay.animate().cancel();
        overlay.setAlpha(1f);
        scheduleLanControlsHide(fullscreen);
    }

    /** 已显示时重置计时，隐藏时保持隐藏；用于按下/拖动，不改变浮层显隐。 */
    private void pokeLanControlsIfVisible() {
        if (!lanControlling) return;
        View overlay = lanFullscreen ? lanFullscreenOverlay : lanControlOverlay;
        if (overlay != null && overlay.getVisibility() == View.VISIBLE) pokeLanControls();
    }

    /** 右侧手柄切换浮层：显示时立即隐藏，隐藏时唤出。 */
    private void toggleLanControls() {
        if (!lanControlling) return;
        boolean fullscreen = lanFullscreen;
        View overlay = fullscreen ? lanFullscreenOverlay : lanControlOverlay;
        if (overlay == null) return;
        if (overlay.getVisibility() == View.VISIBLE) hideLanControlsNow();
        else showLanControls(fullscreen);
    }

    private void hideLanControlsNow() {
        lanControlsHideToken++;
        if (lanControlOverlay != null) {
            lanControlOverlay.animate().cancel();
            lanControlOverlay.setVisibility(View.GONE);
            lanControlOverlay.setAlpha(1f);
        }
        if (lanFullscreenOverlay != null) {
            lanFullscreenOverlay.animate().cancel();
            lanFullscreenOverlay.setVisibility(View.GONE);
            lanFullscreenOverlay.setAlpha(1f);
        }
        updateLanHandleIcons();
    }

    /** 主控端实际显示帧率：每秒刷新一次；界面卡顿时数字会跟着掉，便于判断真实流畅度。 */
    private void countLanFrame() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (lanFpsWindowStart == 0) lanFpsWindowStart = now;
        lanFpsFrames++;
        if (lanLastFrameBytes != null) lanFpsBytes += lanLastFrameBytes.length;
        long elapsed = now - lanFpsWindowStart;
        if (elapsed < 1000) return;
        int fps = (int) Math.round(lanFpsFrames * 1000.0 / elapsed);
        double mbps = lanFpsBytes * 8.0 / elapsed / 1000.0;
        lanFpsWindowStart = now;
        lanFpsFrames = 0;
        lanFpsBytes = 0;
        String text = fps + " FPS · " + String.format(java.util.Locale.US, "%.1f", mbps) + "Mbps";
        if (lanStreamFpsText != null) lanStreamFpsText.setText(text);
        if (lanStreamFpsFullText != null) lanStreamFpsFullText.setText(text);
    }

    private void resetLanFps() {
        lanFpsWindowStart = 0;
        lanFpsFrames = 0;
        lanFpsBytes = 0;
        resetLanH264Stats();
        if (lanStreamFpsText != null) lanStreamFpsText.setText("0 FPS");
        if (lanStreamFpsFullText != null) lanStreamFpsFullText.setText("0 FPS");
    }

    private void releaseLanScreenBitmap() {
        lanScreenBitmap = null;
        lanPreviousScreenBitmap = null;
        lanLastFrameBytes = null;
        resetLanDecodePool();
        if (lanScreen != null) lanScreen.setFrame(null);
        if (lanScreenFull != null) lanScreenFull.setFrame(null);
        // 不主动 recycle：硬件渲染线程可能仍持有上一帧，交给 GC 回收最安全。
    }

    /**
     * 远控画面同时更新预览和全屏层。
     * 不在这里 recycle 旧帧：View 换了帧并不代表 RenderThread 已经画完上一帧，
     * 立即回收会触发 "Canvas: trying to use a recycled bitmap" 闪退。
     * Bitmap 的 native 内存由 GC 管理，旧的位图在视图和渲染管线都释放后自然回收。
     */
    private void setLanScreenBitmap(android.graphics.Bitmap bmp) {
        lanReceivedFrame = true;
        if (bmp != lanScreenBitmap) lanPreviousScreenBitmap = lanScreenBitmap;
        lanScreenBitmap = bmp;
        if (lanControlLoading != null && lanControlLoading.getVisibility() == View.VISIBLE)
            lanControlLoading.setVisibility(View.GONE);
        // 120fps 时不要同时刷新预览和全屏两层：隐藏层的 invalidate 也会占用 UI 线程。
        if (lanFullscreen) {
            if (lanScreenFull != null) lanScreenFull.setFrame(bmp);
        } else {
            if (lanScreen != null) lanScreen.setFrame(bmp);
        }
    }

    /**
     * 横屏全屏：旋转到传感器横屏 + 隐藏系统栏，手指仍按同一套归一化坐标操作。
     * 退出时恢复系统方向和状态栏，不影响其他页面的播放全屏。
     */
    private void setLanFullscreen(boolean on) {
        if (lanFullscreenHost == null || isFinishing() || isDestroyed()) return;
        // 只有“正在远控且设备页可见”时才允许进入全屏，页面隐藏/停止远控后立即收起。
        if (on && (!lanControlling || currentPage != PAGE_LAN_DEVICE
                || lanControlPanel == null || lanControlPanel.getVisibility() != View.VISIBLE)) {
            return;
        }
        if (on == lanFullscreen) return;
        // 连点“进入全屏”会在旋转尚未完成时再次改方向，部分机型会重建 Activity；
        // 退出全屏必须始终放行，否则停止远控时可能把全屏层留在页面上。
        if (on && lanFullscreenChanging) return;
        // 切换方向前先收起输入条，避免竖屏输入框留在全屏黑底下面
        setLanTextBarVisible(false);
        if (on) {
            lanFullscreenChanging = true;
            ui.postDelayed(() -> lanFullscreenChanging = false, 500);
        }
        lanFullscreen = on;
        lanFullscreenHost.setVisibility(on ? View.VISIBLE : View.GONE);
        try {
            if (on) {
                setLanPageImmersive(true);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                applyImmersive(true);
                applyLanWindowFrameRate(lanFps);
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                // 退出全屏回到设备页内嵌布局：恢复页头/文件区，同时仍保持“控制中”状态。
                setLanPageImmersive(false);
                if (lanControlling && lanControlButton != null) {
                    lanControlButton.setVisibility(View.GONE);
                }
                applyImmersive(false);
                applyLanWindowFrameRate(lanControlling ? lanFps : 60);
                // 全屏期间只刷新全屏层；退出时把最新帧补回预览层，避免看到进全屏前的旧画面。
                if (lanScreen != null && lanScreenBitmap != null && !lanScreenBitmap.isRecycled()) {
                    lanScreen.setFrame(lanScreenBitmap);
                }
            }
        } catch (Throwable ignored) { }
        if (lanH264Mode) {
            layoutLanH264Hosts();
            updateLanH264Transforms();
            syncLanH264Surface();
        }
        if (on) {
            showLanControls(true);
            redecodeLanFullFrame();
            // 横屏旋转完成后系统会把状态栏/任务栏重新挂出来一次，再收一遍，
            // 否则画面上方会留下一条 74px 的白条。
            ui.postDelayed(() -> {
                if (lanFullscreen && lanControlling) applyImmersive(true);
            }, 600);
        } else if (lanControlling) {
            showLanControls(false);
        }
    }

    /** 进入横屏时立刻用更高分辨率重解码最近一帧，不用等下一帧到达。 */
    private void redecodeLanFullFrame() {
        if (lanH264Mode) return;
        final byte[] shot = lanLastFrameBytes;
        if (shot == null) return;
        new Thread(() -> {
            final android.graphics.Bitmap bmp = decodeLanFrame(shot);
            if (bmp == null) return;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()
                        || !lanFullscreen || !lanControlling) {
                    bmp.recycle();
                    return;
                }
                if (lanLastFrameBytes != shot && lanLastFrameBytes != null) { bmp.recycle(); return; }
                setLanScreenBitmap(bmp);
            });
        }, "lan-frame-full").start();
    }

    // ---------------- 远控输入队列 ----------------

    private void startLanInputLoop() {
        if (lanInputRunning) return;
        final LanCore core = lan;
        final LanCore.Device dev = lanSelected;
        if (core == null || dev == null) return;
        lanInputRunning = true;
        lanInputErrorShown = false;
        synchronized (lanInputLock) {
            lanInputQueue.clear();
            lanPendingMove = false;
        }
        lanInputThread = new Thread(() -> {
            try {
                while (lanInputRunning && lanControlling && lanSelected == dev) {
                    JSONObject evt = null;
                    synchronized (lanInputLock) {
                        if (!lanInputQueue.isEmpty()) {
                            evt = lanInputQueue.poll();
                        } else if (lanPendingMove) {
                            try {
                                evt = new JSONObject();
                                evt.put("a", "move");
                                evt.put("x", lanPendingMoveX);
                                evt.put("y", lanPendingMoveY);
                            } catch (Throwable ignored) { }
                            lanPendingMove = false;
                        }
                    }
                    if (evt != null) {
                        boolean ok;
                        try { ok = core.input(dev, evt); }
                        catch (Throwable t) { ok = false; }
                        String a = evt.optString("a");
                        if (!ok && ("down".equals(a) || "up".equals(a)) && !lanInputErrorShown) {
                            lanInputErrorShown = true;
                            ui.post(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                try {
                                    Toast.makeText(MainActivity.this,
                                            "输入发送失败：请确认对方已允许远控，且无障碍服务已开启",
                                            Toast.LENGTH_LONG).show();
                                } catch (Throwable ignored) { }
                            });
                        }
                        if ("move".equals(a)) {
                            try { Thread.sleep(22); } catch (InterruptedException e) { return; }
                        }
                    } else {
                        try { Thread.sleep(6); } catch (InterruptedException e) { return; }
                    }
                }
            } catch (Throwable t) {
                // 输入线程异常不能让 App 闪退；停止本次远控输入即可。
                lanInputRunning = false;
            }
        }, "lan-input-loop");
        lanInputThread.start();
    }

    private void stopLanInputLoop() {
        lanInputRunning = false;
        Thread t = lanInputThread;
        lanInputThread = null;
        if (t != null) t.interrupt();
        synchronized (lanInputLock) {
            lanInputQueue.clear();
            lanPendingMove = false;
        }
    }

    private void queueLanInput(String action, float x, float y) {
        try {
            JSONObject o = new JSONObject();
            o.put("a", action);
            o.put("x", x);
            o.put("y", y);
            synchronized (lanInputLock) {
                // 新手势开始/结束时丢掉上一条待发移动，避免把鼠标甩到旧位置。
                if ("down".equals(action) || "up".equals(action)) lanPendingMove = false;
                lanInputQueue.add(o);
            }
        } catch (Throwable ignored) { }
    }

    private void queueLanMove(float x, float y) {
        synchronized (lanInputLock) {
            lanPendingMoveX = x;
            lanPendingMoveY = y;
            lanPendingMove = true;
        }
    }

    /** 双指上下滑动转成 Windows 滚轮事件；dy 为归一化屏幕高度。 */
    private void queueLanWheel(float dy) {
        try {
            int delta = Math.round(-dy * 2400f);
            if (delta == 0) return;
            delta = Math.max(-360, Math.min(360, delta));
            JSONObject o = new JSONObject();
            o.put("a", "wheel");
            o.put("d", delta);
            synchronized (lanInputLock) {
                lanInputQueue.add(o);
            }
        } catch (Throwable ignored) { }
    }

    // ---------------- 远程键盘 / 输入法桥接 ----------------

    /** 竖屏和全屏各有一条输入条，按当前模式取用，避免全屏时被黑底盖住。 */
    private View activeLanTextBar() {
        return lanFullscreen && lanTextBarFull != null ? lanTextBarFull : lanTextBar;
    }

    private EditText activeLanTextInput() {
        return lanFullscreen && lanTextInputFull != null ? lanTextInputFull : lanTextInput;
    }

    private void bindLanTextBar(View bar, EditText input, int sendId, int backId, int enterId) {
        if (bar == null || input == null) return;
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                sendLanImeText(input);
                return true;
            }
            return false;
        });
        View send = bar.findViewById(sendId);
        if (send != null) send.setOnClickListener(v -> sendLanImeText(input));
        View back = bar.findViewById(backId);
        if (back != null) back.setOnClickListener(v -> {
            queueLanKey("backspace");
            input.requestFocus();
        });
        View enter = bar.findViewById(enterId);
        if (enter != null) enter.setOnClickListener(v -> {
            queueLanKey("enter");
            input.requestFocus();
        });
    }

    /** 控制画面上的键盘按钮：展开/收起输入条，并自动弹出手机输入法。 */
    private void toggleLanTextBar() {
        View bar = activeLanTextBar();
        if (bar == null) return;
        setLanTextBarVisible(bar.getVisibility() != View.VISIBLE);
    }

    private void setLanTextBarVisible(boolean show) {
        if (!show) {
            if (lanTextBar != null) lanTextBar.setVisibility(View.GONE);
            if (lanTextBarFull != null) lanTextBarFull.setVisibility(View.GONE);
            if (lanTextInput != null) {
                lanTextInput.clearFocus();
                lanTextInput.setText("");
            }
            if (lanTextInputFull != null) {
                lanTextInputFull.clearFocus();
                lanTextInputFull.setText("");
            }
            hideLanIme();
            return;
        }
        View bar = activeLanTextBar();
        EditText input = activeLanTextInput();
        if (bar == null || input == null) return;
        // 只显示当前方向对应的那一条，避免隐藏的那条抢焦点或把输入法带出来
        if (lanTextBar != null && lanTextBar != bar) lanTextBar.setVisibility(View.GONE);
        if (lanTextBarFull != null && lanTextBarFull != bar) lanTextBarFull.setVisibility(View.GONE);
        bar.setVisibility(View.VISIBLE);
        input.setHint("先把光标点到电脑上的输入框，再在这里输入");
        input.requestFocus();
        input.postDelayed(() -> {
            try {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                                getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(input,
                        android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable ignored) { }
        }, 120);
        refreshLanTextFocusHint();
    }

    private void hideLanIme() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (imm != null && focus != null)
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        } catch (Throwable ignored) { }
    }

    /** 电脑当前焦点是不是输入框：不是就先提示用户点一下画面里的输入框。 */
    private void refreshLanTextFocusHint() {
        final LanCore core = lan;
        final LanCore.Device dev = lanSelected;
        final View bar = activeLanTextBar();
        final EditText input = activeLanTextInput();
        if (core == null || dev == null || bar == null || input == null) return;
        new Thread(() -> {
            final boolean focused = core.isRemoteTextFocused(dev);
            ui.post(() -> {
                if (input != activeLanTextInput()
                        || bar.getVisibility() != View.VISIBLE) return;
                input.setHint(focused
                        ? "已对准电脑输入框，输入后按发送"
                        : "先把光标点到电脑上的输入框，再在这里输入");
            });
        }, "lan-text-focus").start();
    }

    /** 发送输入条里的整段文字；输入法组词完成后一次注入，中文 / emoji 都不会拆坏。 */
    private void sendLanImeText(EditText input) {
        if (input == null) return;
        if (!lanControlling) {
            Toast.makeText(this, "请先开始远程控制", Toast.LENGTH_SHORT).show();
            return;
        }
        String text = input.getText().toString();
        if (text.trim().isEmpty()) {
            Toast.makeText(this, "输入内容为空", Toast.LENGTH_SHORT).show();
            return;
        }
        queueLanText(text);
        input.setText("");
        // 保持焦点和输入法，聊天窗口可以连续发下一句
        input.requestFocus();
    }

    private void queueLanText(String text) {
        if (text == null || text.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("a", "text");
            o.put("t", text);
            synchronized (lanInputLock) {
                lanInputQueue.add(o);
            }
        } catch (Throwable ignored) { }
    }

    private void queueLanKey(String key) {
        if (key == null || key.isEmpty()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("a", "key");
            o.put("k", key);
            synchronized (lanInputLock) {
                lanInputQueue.add(o);
            }
            // 退格 / 回车后电脑上的输入框仍在焦点，继续让输入法保持展开
            EditText input = activeLanTextInput();
            if (input != null) input.requestFocus();
        } catch (Throwable ignored) { }
    }

    /** 旧版被控端只认 tap/swipe：抬手时合成点击，拖动时合成滑动。 */
    private void sendLanLegacyTap(float x, float y) {
        final LanCore core = lan;
        final LanCore.Device dev = lanSelected;
        if (core == null || dev == null) return;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject();
                o.put("a", "tap"); o.put("x", x); o.put("y", y);
                core.input(dev, o);
            } catch (Throwable ignored) { }
        }, "lan-tap").start();
    }

    private void sendLanLegacySwipe(float x1, float y1, float x2, float y2) {
        final LanCore core = lan;
        final LanCore.Device dev = lanSelected;
        if (core == null || dev == null) return;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject();
                o.put("a", "swipe");
                o.put("x1", x1); o.put("y1", y1); o.put("x2", x2); o.put("y2", y2);
                core.input(dev, o);
            } catch (Throwable ignored) { }
        }, "lan-swipe").start();
    }

    private void requestProjection() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.LOLLIPOP) return;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) throw new IllegalStateException("系统不支持屏幕共享");
            Intent capture;
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                // 远控必须共享整个屏幕：单应用共享会重新拉起被选中的应用，授权返回时本应用状态可能已经丢失。
                capture = mpm.createScreenCaptureIntent(
                        MediaProjectionConfig.createConfigForDefaultDisplay());
            } else {
                capture = mpm.createScreenCaptureIntent();
            }
            // 系统选择界面会把本应用切到后台，先起占位前台服务，避免选共享内容期间进程被清理。
            if (lan != null) lan.startPrepareService();
            startActivityForResult(capture, REQ_LAN_PROJECTION);
        } catch (Throwable t) {
            if (lan != null) lan.stopPrepareService();
            Toast.makeText(this, "无法申请屏幕共享", Toast.LENGTH_SHORT).show();
        }
    }

    private String joinLanDir() {
        StringBuilder s = new StringBuilder();
        for (String p : lanDirStack) { if (s.length() > 0) s.append("/"); s.append(p); }
        return s.toString();
    }

    private static String b64(String s) {
        return Base64.encodeToString(s.getBytes(java.nio.charset.StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private String lanFileName(Uri uri) {
        String name = null;
        try {
            android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
                c.close();
            }
        } catch (Throwable ignored) { }
        if (name == null || name.isEmpty()) name = "file-" + System.currentTimeMillis();
        return name.replace("/", "_").replace("\\", "_");
    }

    private static String formatSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", n / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", n / 1024.0 / 1024.0);
    }

    /** 兼容 minSdk 24 的文件读取（java.nio.file 需要 API 26）。 */
    private static byte[] readFileBytes(File f) throws java.io.IOException {
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    @androidx.media3.common.util.UnstableApi
    private void bindPlayer() {
        playerVideo = playerPanel.findViewById(R.id.player_video);
        playerExo = playerPanel.findViewById(R.id.player_exo);
        try {
            playerExo.setUseController(false);
            playerExo.setResizeMode(androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT);
        } catch (Throwable ignored) {
        }
        playerAudio = playerPanel.findViewById(R.id.player_audio);
        playerImage = playerPanel.findViewById(R.id.player_image);
        playerAudioCover = playerPanel.findViewById(R.id.player_audio_cover);
        playerAudioTitle = playerPanel.findViewById(R.id.player_audio_title);
        playerAudioTime = playerPanel.findViewById(R.id.player_audio_time);
        playerAudioSeek = playerPanel.findViewById(R.id.player_audio_seek);
        playerAudioToggle = playerPanel.findViewById(R.id.player_audio_toggle);
        playerHeader = playerPanel.findViewById(R.id.player_header);
        playerStage = playerPanel.findViewById(R.id.player_stage);
        playerOverlay = playerPanel.findViewById(R.id.player_overlay);
        playerGestureHint = playerPanel.findViewById(R.id.player_gesture_hint);
        playerBottom = playerPanel.findViewById(R.id.player_bottom);
        playerCtrlRow = playerPanel.findViewById(R.id.player_ctrl_row);
        playerOrient = playerPanel.findViewById(R.id.player_orient);
        playerTime = playerPanel.findViewById(R.id.player_time);
        playerDuration = playerPanel.findViewById(R.id.player_duration);
        btnSpeed = playerPanel.findViewById(R.id.btn_speed);
        playerVolume = playerPanel.findViewById(R.id.player_volume);
        playerVolumeVal = playerPanel.findViewById(R.id.player_volume_val);
        playerVolumePop = playerPanel.findViewById(R.id.player_volume_pop);
        playerInlineBar = playerPanel.findViewById(R.id.player_inline_bar);
        playerInlineMeta = playerPanel.findViewById(R.id.player_inline_meta);
        playerFullBtn = playerPanel.findViewById(R.id.player_full_btn);
        playerTitle = playerPanel.findViewById(R.id.player_title);
        playerTitleMore = playerPanel.findViewById(R.id.player_title_more);
        playerTitleMore.setOnClickListener(v -> showFullPlayerTitle());
        // 标题栏显隐、横竖屏切换、字体变化都会改变可用宽度，布局完成后重新判断省略号
        playerTitle.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) updateTitleMoreVisibility();
        });
        playerTitle.post(this::updateTitleMoreVisibility);
        playerKind = playerPanel.findViewById(R.id.player_kind);
        try {
            playerHeader.setBackgroundResource(R.drawable.scrim_top);
            if (playerBottom != null) playerBottom.setBackgroundResource(R.drawable.scrim_bottom);
        } catch (Throwable ignored) {
        }
        // 顶部返回键、底部控制行要避开状态栏 / 导航栏 / 刘海
        setupWatchInsets();
        if (playerOrient != null) playerOrient.setOnClickListener(v -> {
            toggleOrientation();
            showPlayerOverlay();
        });
        playerPip = playerPanel.findViewById(R.id.player_pip);
        if (playerPip != null) playerPip.setOnClickListener(v -> enterWatchPip());

        // 点击画面唤出 / 收起浮层控制条
        View.OnClickListener toggle = v -> toggleWatchChrome();
        playerStage.setOnClickListener(toggle);
        setupStageSwipe(toggle);
        playerVideo.setOnClickListener(toggle);
        if (playerExo != null) {
            playerExo.setOnClickListener(toggle);
            playerExo.setKeepScreenOn(true);
        }
        playerAudio.setOnClickListener(toggle);
        playerImage.setOnClickListener(toggle);
        // 长按画面 = 更多（头像在这里改头像 / 恢复默认）
        playerStage.setOnLongClickListener(v -> {
            showWatchMoreMenu();
            return true;
        });
        playerVideo.setOnLongClickListener(v -> {
            showWatchMoreMenu();
            return true;
        });
        if (playerExo != null) {
            playerExo.setOnLongClickListener(v -> {
                showWatchMoreMenu();
                return true;
            });
        }
        playerAudio.setOnLongClickListener(v -> {
            showWatchMoreMenu();
            return true;
        });
        playerOverlay.setOnLongClickListener(v -> {
            showWatchMoreMenu();
            return true;
        });
        // overlay 铺满全屏，点空白处相当于点画面：显示中则收起，隐藏时无法点击（GONE）
        playerOverlay.setOnClickListener(v -> toggleWatchChrome());

        // 左上角 backspace：退出观看
        playerPanel.findViewById(R.id.player_close).setOnClickListener(v -> exitWatch());
        playerAudioToggle.setOnClickListener(v -> {
            togglePlay();
            showPlayerOverlay();
        });
        btnSpeed.setOnClickListener(v -> {
            cycleSpeed();
            showPlayerOverlay();
        });
        btnSpeed.setText(speedLabel());
        playerVolume.setProgress(100);
        playerVolumeVal.setText("100%");
        // 音量浮层默认收起，点音量图标才在图标上方展开（滑杆是竖排的）
        if (playerVolumePop != null) playerVolumePop.setVisibility(View.GONE);
        playerPanel.findViewById(R.id.player_volume_icon).setOnClickListener(v -> {
            boolean show = playerVolumePop != null
                    && playerVolumePop.getVisibility() != View.VISIBLE;
            if (playerVolumePop != null) {
                playerVolumePop.setVisibility(show ? View.VISIBLE : View.GONE);
            }
            // 展开时先别让控制条自己收起来，否则浮层会跟着消失
            ui.removeCallbacks(hideOverlay);
            if (show) ui.postDelayed(hideOverlay, 6000);
            else showPlayerOverlay();
        });
        if (playerFullBtn != null) {
            playerFullBtn.setOnClickListener(v -> enterFullPlay());
        }
        // 图片模式：缩略图条 + 底部操作（对照系统相册的看图界面）
        playerSub = playerPanel.findViewById(R.id.player_sub);
        playerSubtitleText = playerPanel.findViewById(R.id.player_subtitle_text);
        playerSubtitleBtn = playerPanel.findViewById(R.id.player_subtitle);
        playerSubtitleBtn.setOnClickListener(v -> showSubtitleDialog());
        playerChaptersBtn = playerPanel.findViewById(R.id.player_chapters);
        if (playerChaptersBtn != null) {
            playerChaptersBtn.setOnClickListener(v -> showChaptersDialog());
        }
        playerAudioTrackBtn = playerPanel.findViewById(R.id.player_audio_track);
        if (playerAudioTrackBtn != null) {
            playerAudioTrackBtn.setOnClickListener(v -> showAudioTrackDialog());
        }
        playerQueueBtn = playerPanel.findViewById(R.id.player_queue);
        if (playerQueueBtn != null) {
            playerQueueBtn.setOnClickListener(v -> toggleQueueDrawer());
        }
        playerSleepBtn = playerPanel.findViewById(R.id.player_sleep);
        if (playerSleepBtn != null) {
            playerSleepBtn.setOnClickListener(v -> showSleepTimerDialog());
        }
        ImageButton playerCastBtn = playerPanel.findViewById(R.id.player_cast);
        if (playerCastBtn != null) {
            playerCastBtn.setOnClickListener(v -> showCastDialog());
        }
        applySubtitleStyle();
        updateSleepButtonState();
        playerImgBar = playerPanel.findViewById(R.id.player_img_bar);
        playerThumbs = playerPanel.findViewById(R.id.player_thumbs);
        playerThumbsScroll = playerPanel.findViewById(R.id.player_thumbs_scroll);
        playerSeekWrap = playerPanel.findViewById(R.id.player_seek_wrap);
        playerImgActions = playerPanel.findViewById(R.id.player_img_actions);
        playerImgShare = playerPanel.findViewById(R.id.player_img_share);
        playerImgInfo = playerPanel.findViewById(R.id.player_img_info);
        playerImgDelete = playerPanel.findViewById(R.id.player_img_delete);
        playerImgShare.setOnClickListener(v -> shareCurrentMedia());
        playerImgInfo.setOnClickListener(v -> showCurrentMediaInfo());
        playerImgDelete.setOnClickListener(v -> deleteCurrentMedia());

        setupImageZoom();

        playerAudioSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser) {
                    showPlayerOverlay();
                    if (exoActive && exoPlayer != null) {
                        try {
                            exoPlayer.seekTo(progress);
                        } catch (Throwable ignored) {
                        }
                    } else {
                        MediaPlayer mp = currentMp;
                        if (mp != null) {
                            try {
                                mp.seekTo(progress);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    PlaybackService.updateProgress(progress, currentPlaybackDuration());
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                showPlayerOverlay();
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                showPlayerOverlay();
            }
        });
        playerVolume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                showPlayerOverlay();
                // 一键静音：拖音量条不改实际输出，始终静音
                if (silentMode) {
                    s.setProgress(0);
                    playerVolumeVal.setText("静音");
                    Toast.makeText(MainActivity.this, "一键静音开启中，无法调节音量", Toast.LENGTH_SHORT).show();
                    return;
                }
                playVolume = progress / 100f;
                playerVolumeVal.setText(progress + "%");
                if (exoActive && exoPlayer != null) {
                    try {
                        exoPlayer.setVolume(effectiveVolume());
                    } catch (Throwable ignored) {
                    }
                } else if (currentMp != null) {
                    try {
                        currentMp.setVolume(effectiveVolume(), effectiveVolume());
                    } catch (Throwable ignored) {
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                showPlayerOverlay();
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });

        // 下载当前正在观看的网络媒体：优先用解析条目的 formatId，否则用直链 url: 机制
        playerDownload = playerPanel.findViewById(R.id.player_download);
        playerDownload.setOnClickListener(v -> downloadCurrentWatch());
    }

    private void downloadCurrentWatch() {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String source = watchSource;
        if (source == null || (!source.startsWith("http://") && !source.startsWith("https://"))) {
            Toast.makeText(this, "本地文件无需下载", Toast.LENGTH_SHORT).show();
            return;
        }
        final String title = watchTitle == null || watchTitle.isEmpty()
                ? mediaNameFromUrl(source) : watchTitle;
        final String pageUrl = previewPageUrl != null && previewPageUrl.startsWith("http")
                ? previewPageUrl : source;
        final String thumb = currentThumb == null ? "" : currentThumb;
        new Thread(() -> {
            try {
                // 解析预览：formatId 复用原始清晰度；浏览器直链：url: 前缀走通用下载器
                String fmtId = "url:" + source;
                JSONObject fmt = findCurrentPreviewFormat();
                if (fmt != null && !fmt.optString("formatId", "").isEmpty()) {
                    fmtId = fmt.optString("formatId");
                }
                boolean merge = fmt != null && fmt.optBoolean("needsMerge", false);
                if (hasActiveDownload(pageUrl, fmtId)) {
                    ui.post(() -> Toast.makeText(this, "这个清晰度已经在下载队列中", Toast.LENGTH_SHORT).show());
                    return;
                }
                py.getModule("vsp").callAttr("start_download", pageUrl,
                        fmtId, title, thumb, merge,
                        "", "", "", nameTemplate());
                keepDownloadServiceAlive();
                lastTasksJson = "";
                refreshTasks();
                ui.post(() -> Toast.makeText(this, "已加入下载队列 · 我的 → 下载队列", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "下载失败：" + friendlyError(e), Toast.LENGTH_SHORT).show());
            }
        }, "vsp-watch-dl").start();
    }

    /** 从解析结果里找当前预览条目对应的 format，复用其清晰度 id */
    private JSONObject findCurrentPreviewFormat() {
        if (previewFormatId == null || previewFormatId.isEmpty()) return null;
        for (JSONObject f : currentFormats) {
            if (previewFormatId.equals(f.optString("formatId", ""))) return f;
        }
        return null;
    }

    private void bindGlobal() {
        findViewById(R.id.tab_home).setOnClickListener(v -> switchPage(PAGE_HOME));
        findViewById(R.id.tab_local).setOnClickListener(v -> switchPage(PAGE_LAN));
        findViewById(R.id.tab_me).setOnClickListener(v -> switchPage(PAGE_ME));
        btnHistory.setOnClickListener(v -> showHistory());
        btnMore.setOnClickListener(v -> showLocalMenu(v));
        selCount = findViewById(R.id.sel_count);
        findViewById(R.id.sel_all).setOnClickListener(v -> selectAll());
        findViewById(R.id.sel_delete).setOnClickListener(v -> confirmSelected());
        findViewById(R.id.sel_cancel).setOnClickListener(v -> exitSelection());
    }

    /** 本地页右上角两个点：提取视频配乐 / 扫描 */
    private void showLocalMenu(View anchor) {
        CharSequence[] items = {"提取视频配乐", "扫描本地媒体", "查找重复文件"};
        dialogBuilder()
                .setTitle("本机媒体")
                .setItems(items, (d, which) -> {
                    if (which == 0) openVideosPage();
                    else if (which == 2) scanDuplicates();
                    else switchPage(PAGE_SCAN);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 按大小预筛 + SHA-256 流式比对下载目录里的重复文件，结果可一键移入回收站。 */
    private void scanDuplicates() {
        Toast.makeText(this, "正在扫描重复文件…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final List<List<File>> groups = new ArrayList<>();
            String error = "";
            try {
                List<File> all = new ArrayList<>();
                collectDownloadFilesAll(downloadRootDir(), all);
                Map<Long, List<File>> bySize = new HashMap<>();
                for (File f : all) {
                    if (f.length() <= 0) continue;
                    bySize.computeIfAbsent(f.length(), k -> new ArrayList<>()).add(f);
                }
                for (List<File> sameSize : bySize.values()) {
                    if (sameSize.size() < 2) continue;
                    Map<String, List<File>> byHash = new LinkedHashMap<>();
                    for (File f : sameSize) {
                        String hash = sha256OfFile(f);
                        if (hash.isEmpty()) continue;
                        byHash.computeIfAbsent(hash, k -> new ArrayList<>()).add(f);
                    }
                    for (List<File> dup : byHash.values()) {
                        if (dup.size() > 1) groups.add(dup);
                    }
                }
                groups.sort((a, b) -> Long.compare(
                        b.get(0).length() * (b.size() - 1),
                        a.get(0).length() * (a.size() - 1)));
            } catch (Throwable t) {
                error = t.getMessage() == null ? "扫描失败" : t.getMessage();
            }
            final String err = error;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!err.isEmpty()) {
                    Toast.makeText(this, "扫描失败：" + err, Toast.LENGTH_SHORT).show();
                    return;
                }
                if (groups.isEmpty()) {
                    Toast.makeText(this, "未发现重复文件", Toast.LENGTH_LONG).show();
                    return;
                }
                showDuplicateGroups(groups);
            });
        }, "vsp-dup-scan").start();
    }

    private String sha256OfFile(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------------- 主题 ----------------

    private void setDarkMode(boolean dark) {
        if (darkMode == dark) return;
        darkMode = dark;
        synchronized (syncLock) {
            prefs.edit().putBoolean("dark_mode", dark).apply();
            touchSyncSettingsLocked();
        }
        P = dark ? Palette.dark(pinkTheme) : Palette.light(pinkTheme);
        applyTheme();
        refreshLocalFilterColors();
    }

    /** 主题色：琥珀黄 / 樱花粉，与深浅色独立组合 */
    private void pickAccentTheme() {
        dialogBuilder()
                .setTitle("主题色")
                .setSingleChoiceItems(new String[]{"琥珀黄", "樱花粉"}, pinkTheme ? 1 : 0,
                        (d, which) -> {
                            setAccentTheme(which == 1);
                            d.dismiss();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private void setAccentTheme(boolean pink) {
        if (pinkTheme == pink) return;
        pinkTheme = pink;
        synchronized (syncLock) {
            prefs.edit().putString("accent_theme", pink ? "pink" : "amber").apply();
            touchSyncSettingsLocked();
        }
        P = darkMode ? Palette.dark(pink) : Palette.light(pink);
        applyTheme();
        updateAccentLabel();
        refreshLocalFilterColors();
    }

    private void updateAccentLabel() {
        if (accentValue != null) accentValue.setText(pinkTheme ? "樱花粉 ›" : "琥珀黄 ›");
    }

    // ---------------- 应用图标与名称 ----------------

    private File customIconFile() {
        return new File(getFilesDir(), "custom_app_icon.png");
    }

    private Bitmap loadCustomIcon() {
        try {
            File f = customIconFile();
            if (!f.exists()) return null;
            return BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Throwable t) {
            return null;
        }
    }

    private int iconRes(String key) {
        if ("pink".equals(key)) return R.mipmap.ic_launcher_pink;
        if ("graphite".equals(key)) return R.mipmap.ic_launcher_graphite;
        return R.mipmap.ic_launcher;
    }

    private String iconLabel(String key) {
        if ("pink".equals(key)) return "樱花粉";
        if ("graphite".equals(key)) return "石墨黑";
        return "琥珀黄";
    }

    private void updateAppIconLabel() {
        if (appIconValue != null) appIconValue.setText(iconLabel(appIconKey) + " ›");
        if (appIconPreview != null) appIconPreview.setImageResource(iconRes(appIconKey));
        applyBrandMark();
    }

    /** 顶栏与启动页的 V 标跟着桌面图标一起换，别出现「图标粉了、顶栏还是黄」 */
    private void applyBrandMark() {
        int mark = R.drawable.brand_mark;
        if ("pink".equals(appIconKey)) mark = R.drawable.brand_mark_pink;
        else if ("graphite".equals(appIconKey)) mark = R.drawable.brand_mark_graphite;
        View logo = findViewById(R.id.top_logo);
        if (logo != null) logo.setBackgroundResource(mark);
        ImageView splash = findViewById(R.id.splash_icon);
        if (splash != null) splash.setImageResource(mark);
    }

    /** 切换真实桌面图标：三个 activity-alias 只留一个启用 */
    private void setAppIcon(String key) {
        if (key == null || key.equals(appIconKey)) return;
        PackageManager pm = getPackageManager();
        String[] keys = {"amber", "pink", "graphite"};
        String[] classes = {".IconAmber", ".IconPink", ".IconGraphite"};
        for (int i = 0; i < keys.length; i++) {
            int state = keys[i].equals(key)
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            try {
                pm.setComponentEnabledSetting(new ComponentName(this, getPackageName() + classes[i]),
                        state, PackageManager.DONT_KILL_APP);
            } catch (Throwable ignored) {
            }
        }
        appIconKey = key;
        prefs.edit().putString("app_icon", key).apply();
        updateAppIconLabel();
        Toast.makeText(this, "桌面图标已切换为「" + iconLabel(key) + "」，桌面可能需要几秒刷新",
                Toast.LENGTH_SHORT).show();
    }

    private void showAppIconDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_app_icon, null);
        applyThemeToTree(view);

        final Dialog dialog = new Dialog(dialogContext());
        dialog.setContentView(view);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(0));
        }

        LinearLayout row = view.findViewById(R.id.icon_row);
        addIconCell(row, dialog, "amber", R.mipmap.ic_launcher);
        addIconCell(row, dialog, "pink", R.mipmap.ic_launcher_pink);
        addIconCell(row, dialog, "graphite", R.mipmap.ic_launcher_graphite);

        ImageView preview = view.findViewById(R.id.custom_icon_preview);
        TextView customValue = view.findViewById(R.id.custom_icon_value);
        if (customIconBitmap != null) {
            preview.setImageBitmap(customIconBitmap);
            customValue.setText("点击更换 ›");
        }
        view.findViewById(R.id.row_custom_icon).setOnClickListener(v -> {
            dialog.dismiss();
            pickCustomIcon();
        });

        TextView nameValue = view.findViewById(R.id.app_name_value);
        nameValue.setText((customAppName.isEmpty() ? getString(R.string.app_name) : customAppName) + " ›");
        view.findViewById(R.id.row_app_name).setOnClickListener(v -> {
            dialog.dismiss();
            editCustomAppName();
        });

        view.findViewById(R.id.btn_pin).setOnClickListener(v -> pinAppShortcut());
        view.findViewById(R.id.btn_close).setOnClickListener(v -> dialog.dismiss());

        dialog.show();
        if (dialog.getWindow() != null) {
            int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.92f);
            dialog.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private void addIconCell(LinearLayout row, final Dialog dialog, final String key, int res) {
        boolean active = key.equals(appIconKey);
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(android.view.Gravity.CENTER_HORIZONTAL);
        cell.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView iv = new ImageView(this);
        int size = dp(56);
        iv.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageResource(res);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(16));
        ring.setColor(active ? P.soft : Color.TRANSPARENT);
        ring.setStroke(dp(active ? 2 : 1), active ? P.accent : P.divider);
        iv.setBackground(ring);

        TextView tv = new TextView(this);
        tv.setText(iconLabel(key));
        tv.setTextSize(11);
        tv.setGravity(android.view.Gravity.CENTER);
        tv.setPadding(0, dp(6), 0, 0);
        tv.setTextColor(active ? P.accentInk : P.dim);

        cell.addView(iv);
        cell.addView(tv);
        cell.setOnClickListener(v -> {
            dialog.dismiss();
            setAppIcon(key);
            showAppIconDialog();
        });
        row.addView(cell);
    }

    private void pickCustomIcon() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, "选择图标"), REQ_PICK_ICON);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的相册应用", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把选中的图片裁成正方形、缩到 512px 存到私有目录，用作快捷方式与应用内图标 */
    private void saveCustomIcon(Uri uri) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            getContentResolver().openInputStream(uri).close();
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            BitmapFactory.decodeStream(in, null, bounds);
            in.close();
            int sample = 1;
            int minSide = Math.min(bounds.outWidth, bounds.outHeight);
            while (minSide / sample > 1024) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = getContentResolver().openInputStream(uri);
            Bitmap src = BitmapFactory.decodeStream(in, null, opts);
            in.close();
            if (src == null) {
                Toast.makeText(this, "这张图片读不出来", Toast.LENGTH_SHORT).show();
                return;
            }
            int side = Math.min(src.getWidth(), src.getHeight());
            Bitmap square = Bitmap.createBitmap(src, (src.getWidth() - side) / 2,
                    (src.getHeight() - side) / 2, side, side);
            Bitmap out = Bitmap.createScaledBitmap(square, 512, 512, true);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(customIconFile());
            out.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            customIconBitmap = out;
            if (square != src) square.recycle();
            src.recycle();
            Toast.makeText(this, "自定义图标已保存，用「添加到桌面」生成快捷方式",
                    Toast.LENGTH_LONG).show();
            showAppIconDialog();
        } catch (Throwable t) {
            Toast.makeText(this, "设置图标失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void editCustomAppName() {
        EditText input = new EditText(this);
        input.setText(customAppName.isEmpty() ? getString(R.string.app_name) : customAppName);
        input.setSelection(input.getText().length());
        input.setSingleLine(true);
        input.setTag("input");
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        applyThemeToTree(input);

        AlertDialog dialog = dialogBuilder()
                .setTitle("应用名称")
                .setView(input)
                .setPositiveButton("保存", (d, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.length() > 12) name = name.substring(0, 12);
                    customAppName = name;
                    prefs.edit().putString("custom_app_name", name).apply();
                    Toast.makeText(this, "名称已保存，用「添加到桌面」生成快捷方式", Toast.LENGTH_LONG).show();
                    showAppIconDialog();
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
        styleDialogPanel(dialog);
    }

    /** 用自定义图标 + 名称生成桌面快捷方式（Android 不允许运行时改已安装应用的图标与名称） */
    private void pinAppShortcut() {
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "Android 8.0 及以上才支持添加到桌面", Toast.LENGTH_SHORT).show();
            return;
        }
        ShortcutManager sm = (ShortcutManager) getSystemService(SHORTCUT_SERVICE);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            Toast.makeText(this, "当前桌面不支持添加快捷方式", Toast.LENGTH_SHORT).show();
            return;
        }
        String label = customAppName.isEmpty() ? getString(R.string.app_name) : customAppName;
        Bitmap bmp = customIconBitmap;
        if (bmp == null) {
            bmp = BitmapFactory.decodeResource(getResources(), iconRes(appIconKey));
        }
        Intent launch = new Intent(this, MainActivity.class);
        launch.setAction(Intent.ACTION_MAIN);
        launch.addCategory(Intent.CATEGORY_LAUNCHER);
        ShortcutInfo info = new ShortcutInfo.Builder(this, "vsp_pinned_custom")
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(android.graphics.drawable.Icon.createWithBitmap(bmp))
                .setIntent(launch)
                .build();
        sm.requestPinShortcut(info, null);
        Toast.makeText(this, "已请求添加到桌面，确认后即可看到「" + label + "」",
                Toast.LENGTH_LONG).show();
    }

    /** 一键静音开关：写入偏好并立刻把当前播放器的音量压到 0（或恢复） */
    private void setSilentMode(boolean on) {
        if (silentMode == on) return;
        silentMode = on;
        prefs.edit().putBoolean("silent_mode", on).apply();
        suppressSilentSwitch = true;
        if (silentSwitch != null) silentSwitch.setChecked(on);
        suppressSilentSwitch = false;
        // 立刻作用到所有在播的播放器
        applySilentNow();
        Toast.makeText(this, on ? "已开启一键静音：VSP 始终静音" : "已关闭一键静音", Toast.LENGTH_SHORT).show();
    }

    /** 实际生效音量：静音模式恒为 0；被其它应用临时压低（duck）时降到 25% */
    private float effectiveVolume() {
        if (silentMode) return 0f;
        return focusDucked ? playVolume * 0.25f : playVolume;
    }

    private void applyPlayerVolumeNow() {
        float v = effectiveVolume();
        try {
            if (exoActive && exoPlayer != null) exoPlayer.setVolume(v);
        } catch (Throwable ignored) {
        }
        try {
            if (currentMp != null) currentMp.setVolume(v, v);
        } catch (Throwable ignored) {
        }
        try {
            if (audioPlayer != null && audioPlayer != currentMp) audioPlayer.setVolume(v, v);
        } catch (Throwable ignored) {
        }
    }

    private void setFocusDucked(boolean duck) {
        if (focusDucked == duck) return;
        focusDucked = duck;
        applyPlayerVolumeNow();
    }

    /** 把静音状态应用到当前所有播放器 + 浏览器网页视频 + 音量条 UI */
    private void applySilentNow() {
        applyPlayerVolumeNow();
        // 音量条：静音时归零并禁用；恢复时回到之前的 playVolume
        if (playerVolume != null) {
            int pct = silentMode ? 0 : Math.round(playVolume * 100);
            playerVolume.setProgress(pct);
            playerVolume.setEnabled(!silentMode);
        }
        if (playerVolumeVal != null) {
            playerVolumeVal.setText(silentMode ? "静音" : (Math.round(playVolume * 100) + "%"));
        }
        // 网页里的 <video>/<audio>：注入静音脚本（纯设置媒体元素，不碰网页逻辑）
        applyBrowserSilent();
    }

    /** 向当前网页注入脚本，把所有媒体元素静音；静音开关切换 / 页面加载完调用 */
    private void applyBrowserSilent() {
        if (browserView == null) return;
        try {
            String js = "(function(){var vs=document.querySelectorAll('video,audio');"
                    + "for(var i=0;i<vs.length;i++){vs[i].muted=" + (silentMode ? "true" : "false")
                    + ";vs[i].volume=" + (silentMode ? "0" : "1") + ";}return vs.length;})()";
            browserView.evaluateJavascript(js, null);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 弹窗专用 Context：按 App 内当前的深色 / 浅色开关选择弹窗主题，
     * 避免系统 Material You 把按钮和单选染成蓝紫色，也避免深色 App 里弹出白框。
     */
    private Context dialogContext() {
        return new android.view.ContextThemeWrapper(this,
                darkMode ? R.style.VspDialogDark : R.style.VspDialogLight);
    }

    /** 统一弹窗构造器：show() 之后把系统方角面板换成与 App 一致的圆角卡片。 */
    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(dialogContext()) {
            @Override
            public AlertDialog show() {
                AlertDialog dialog = super.show();
                styleDialogPanel(dialog);
                return dialog;
            }
        };
    }

    /**
     * 系统 AlertDialog 的圆角来自内部 parentPanel 的背景，单改 windowBackground 会被它盖住。
     * 这里在显示后把这个面板换成主题圆角背景，并保留原有内边距。
     */
    private void styleDialogPanel(AlertDialog dialog) {
        if (dialog == null) return;
        try {
            Window window = dialog.getWindow();
            if (window == null) return;
            View content = window.findViewById(android.R.id.content);
            if (content instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) content;
                for (int i = 0; i < group.getChildCount(); i++) {
                    View panel = group.getChildAt(i);
                    int l = panel.getPaddingLeft();
                    int t = panel.getPaddingTop();
                    int r = panel.getPaddingRight();
                    int b = panel.getPaddingBottom();
                    panel.setBackgroundResource(darkMode
                            ? R.drawable.vsp_dialog_bg_dark
                            : R.drawable.vsp_dialog_bg_light);
                    panel.setPadding(l, t, r, b);
                    panel.setClipToOutline(true);
                }
            }
            // 系统按钮默认用纯黄字，在白底上对比度不够；改用与 App 一致的深黄 / 亮黄。
            int actionColor = P.accentInk;
            int[] buttons = {AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                    AlertDialog.BUTTON_NEUTRAL};
            for (int which : buttons) {
                Button b = dialog.getButton(which);
                if (b != null) b.setTextColor(actionColor);
            }
            // 标题和正文也显式上色，避免浅色/深色切换后仍沿用系统 Material 的默认墨色。
            TextView title = window.findViewById(android.R.id.title);
            if (title != null) {
                title.setTextColor(P.text);
                title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            }
            TextView message = window.findViewById(android.R.id.message);
            if (message != null) message.setTextColor(P.dim);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        } catch (Throwable ignored) {
        }
    }

    private void applyTheme() {
        if (P == null || root == null) return;
        getWindow().setStatusBarColor(P.bg);
        getWindow().setNavigationBarColor(P.bg);
        applyStatusBarIcons();
        applyThemeToTree(root);
        if (lanDeviceGlyph != null) lanDeviceGlyph.setColors(P.accent, Color.parseColor("#9B9B93"), Color.parseColor("#F2F2ED"));
        tintLanLoading();
        refreshLanQualityUi();
        if (playerPanel != null) applyThemeToTree(playerPanel);

        suppressThemeSwitch = true;
        themeSwitch.setChecked(darkMode);
        suppressThemeSwitch = false;
        if (Build.VERSION.SDK_INT >= 23) {
            try {
                themeSwitch.setThumbTintList(ColorStateList.valueOf(P.accent));
                themeSwitch.setTrackTintList(ColorStateList.valueOf(P.divider));
                if (silentSwitch != null) {
                    silentSwitch.setThumbTintList(ColorStateList.valueOf(P.accent));
                    silentSwitch.setTrackTintList(ColorStateList.valueOf(P.divider));
                }
                if (gallerySwitch != null) {
                    gallerySwitch.setThumbTintList(ColorStateList.valueOf(P.accent));
                    gallerySwitch.setTrackTintList(ColorStateList.valueOf(P.divider));
                }
            } catch (Throwable ignored) {
            }
        }
        refreshTabColors();
        refreshFormatTabColors();
        refreshBrowserNav();
        refreshAutoTabColors();
        if (autoSubAdapter != null) autoSubAdapter.notifyDataSetChanged();
        if (autoSchedAdapter != null) autoSchedAdapter.notifyDataSetChanged();
        loadAvatar();
        updateSelectionBar();
    }

    private void applyStatusBarIcons() {
        if (Build.VERSION.SDK_INT < 23) return;
        if (fullscreen) return;
        View decor = getWindow().getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (darkMode) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(flags);
    }

    private void applyThemeToTree(View v) {
        if (v == null) return;
        Object tag = v.getTag();
        if (tag instanceof String) applyTag(v, (String) tag);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyThemeToTree(g.getChildAt(i));
        }
    }

    private void applyTag(View v, String tag) {
        switch (tag) {
            case "bg":
                v.setBackgroundColor(P.bg);
                break;
            case "card":
                v.setBackgroundColor(P.card);
                break;
            case "topbar":
                v.setBackgroundColor(P.bg);
                break;
            case "panel":
                roundBg(v, P.card, 18, true);
                break;
            case "icon_box":
                roundBg(v, P.soft, 13, false);
                break;
            case "nav":
                v.setBackgroundColor(P.card);
                v.setElevation(0);
                break;
            case "stage":
                roundBg(v, 0xff141412, 16, false);
                break;
            case "segmented":
                roundBg(v, P.soft, 14, false);
                break;
            case "divider":
                v.setBackgroundColor(P.divider);
                break;
            case "soft":
                v.setBackgroundColor(P.soft);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.text);
                break;
            case "soft_btn":
                roundBg(v, P.soft, 14, false);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.text);
                break;
            case "danger_btn":
                roundBg(v, P.errorBg, 14, false);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.danger);
                break;
            case "text":
                if (v instanceof TextView) ((TextView) v).setTextColor(P.text);
                break;
            case "dim":
                if (v instanceof TextView) ((TextView) v).setTextColor(P.dim);
                break;
            case "accent":
                if (v instanceof TextView) ((TextView) v).setTextColor(P.accentInk);
                break;
            case "danger":
                if (v instanceof TextView) ((TextView) v).setTextColor(P.danger);
                break;
            case "accent_bg":
                accentBg(v, 14);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.onAccent);
                break;
            case "input":
                roundBg(v, P.input, 14, false);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(P.text);
                    if (v instanceof EditText) ((EditText) v).setHintTextColor(P.dim);
                }
                break;
            case "error":
                roundBg(v, P.errorBg, 14, false);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.errorText);
                break;
            case "icon":
                if (v instanceof ImageView) ((ImageView) v).setColorFilter(P.icon);
                break;
            case "overlay_text":
                // 控制条永远叠在半透明黑底上，与主题无关，强制白字
                if (v instanceof TextView) ((TextView) v).setTextColor(Color.WHITE);
                break;
            case "overlay_icon":
                if (v instanceof ImageView) ((ImageView) v).setColorFilter(Color.WHITE);
                break;
            case "accent_icon":
                if (v instanceof ImageView) ((ImageView) v).setColorFilter(P.accentInk);
                break;
            case "download_btn":
                roundBg(v, P.soft, 12, false);
                if (v instanceof ImageView) ((ImageView) v).setColorFilter(P.accentInk);
                break;
            case "badge":
                roundBg(v, P.soft, 7, false);
                if (v instanceof TextView) ((TextView) v).setTextColor(P.text);
                break;
            case "danger_icon":
                if (v instanceof ImageView) ((ImageView) v).setColorFilter(P.danger);
                break;
            case "thumb":
                roundBg(v, P.divider, 12, false);
                if (v instanceof ImageView) {
                    ImageView iv = (ImageView) v;
                    if (iv.getDrawable() instanceof BitmapDrawable) iv.clearColorFilter();
                    else iv.setColorFilter(P.icon);
                }
                break;
            case "tab_home":
                setActiveColor(v, currentPage == PAGE_HOME);
                break;
            case "tab_local":
                setActiveColor(v, currentPage == PAGE_LAN);
                break;
            case "tab_me":
                setActiveColor(v, currentPage == PAGE_ME);
                break;
            case "fmt_tab":
                boolean active = (v.getId() == R.id.tab_videos && "videos".equals(currentTab))
                        || (v.getId() == R.id.tab_audios && "audios".equals(currentTab))
                        || (v.getId() == R.id.tab_images && "images".equals(currentTab));
                if (v instanceof TextView) ((TextView) v).setTextColor(active ? P.accentInk : P.dim);
                break;
            default:
                break;
        }
    }

    /** 主按钮/品牌色：纯黄色填充，深色文字保证对比度。 */
    private void accentBg(View v, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(P.accent);
        d.setCornerRadius(dp(radiusDp));
        v.setBackground(d);
        try {
            v.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    /** 统一圆角背景：卡片、输入框、按钮和缩略图共用同一套视觉。 */
    private void roundBg(View v, int fill, int radiusDp, boolean stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke) d.setStroke(1, P.divider);
        v.setBackground(d);
        try {
            v.setClipToOutline(true);
        } catch (Throwable ignored) {
        }
    }

    private void setActiveColor(View v, boolean active) {
        if (v == null) return;
        int c = active ? P.accentInk : P.dim;
        if (v instanceof ImageView) ((ImageView) v).setColorFilter(c);
        else if (v instanceof TextView) ((TextView) v).setTextColor(c);
    }

    private void refreshTabColors() {
        setActiveColor(findViewById(R.id.tab_home_icon), currentPage == PAGE_HOME);
        setActiveColor(findViewById(R.id.tab_home_text), currentPage == PAGE_HOME);
        setActiveColor(findViewById(R.id.tab_local_icon), currentPage == PAGE_LAN);
        setActiveColor(findViewById(R.id.tab_local_text), currentPage == PAGE_LAN);
        setActiveColor(findViewById(R.id.tab_me_icon), currentPage == PAGE_ME);
        setActiveColor(findViewById(R.id.tab_me_text), currentPage == PAGE_ME);
    }

    private void refreshFormatTabColors() {
        if (tabVideos == null) return;
        TextView[] tabs = {tabVideos, tabAudios, tabImages};
        String[] keys = {"videos", "audios", "images"};
        for (int i = 0; i < tabs.length; i++) {
            boolean active = keys[i].equals(currentTab);
            tabs[i].setTextColor(active ? P.onAccent : P.dim);
            if (active) {
                accentBg(tabs[i], 11);
            } else {
                tabs[i].setBackground(null);
            }
        }
    }

    // ---------------- 页面 ----------------

    /**
     * 软键盘弹起时把底部三个标签隐藏，而不是让它们跟着窗口一起上浮。
     * 用全局布局监听比较可用高度，兼容 adjustResize 与各种键盘实现方式。
     */
    private void setupKeyboardWatcher() {
        final android.graphics.Rect frame = new android.graphics.Rect();
        View decor = getWindow().getDecorView();
        decor.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            decor.getWindowVisibleDisplayFrame(frame);
            int available = frame.height();
            int screen = decor.getRootView().getHeight();
            boolean visible = screen - available > dp(120);
            if (visible != keyboardVisible) {
                keyboardVisible = visible;
                updateBottomTabVisibility();
            }
        });
    }

    private boolean isTopLevelPage() {
        return currentPage == PAGE_HOME || currentPage == PAGE_LAN || currentPage == PAGE_ME;
    }

    private void updateBottomTabVisibility() {
        if (bottomTab == null) return;
        bottomTab.setVisibility(isTopLevelPage() && !keyboardVisible && !fullscreen
                ? View.VISIBLE : View.GONE);
    }

    private void switchPage(int page) {
        if (selectionMode && page != selectionOwner) exitSelection();
        if (fullscreen && page != currentPage) exitWatch();
        // 离开浏览器前记住正在看的网页，下次进来直接接着看
        if (currentPage == PAGE_BROWSER && page != PAGE_BROWSER) saveBrowserState();
        // 离开已连接设备页时停止远控（含仍在等待授权），避免看不到画面却还在推流/注入输入。
        if (currentPage == PAGE_LAN_DEVICE && page != PAGE_LAN_DEVICE) {
            dismissLanQualityPopup();
            if (lanControlling || lanControlRequesting) stopLanControl(true);
        }
        if (currentPage == PAGE_LAN_DEVICE && page != PAGE_LAN_DEVICE && lanFullscreen) {
            setLanFullscreen(false);
        }
        // 切页时收起播放器，避免看不到面板却还在播放
        if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
            ui.removeCallbacks(hideOverlay);
            stopPlayer();
            playerPanel.setVisibility(View.GONE);
        }
        currentPage = page;
        pageHome.setVisibility(page == PAGE_HOME ? View.VISIBLE : View.GONE);
        pageMe.setVisibility(page == PAGE_ME ? View.VISIBLE : View.GONE);
        pageQueue.setVisibility(page == PAGE_QUEUE ? View.VISIBLE : View.GONE);
        pageLocal.setVisibility(page == PAGE_LOCAL ? View.VISIBLE : View.GONE);
        pageStorage.setVisibility(page == PAGE_STORAGE ? View.VISIBLE : View.GONE);
        pageFiles.setVisibility(page == PAGE_FILES ? View.VISIBLE : View.GONE);
        pageVideos.setVisibility(page == PAGE_VIDEOS ? View.VISIBLE : View.GONE);
        pageScan.setVisibility(page == PAGE_SCAN ? View.VISIBLE : View.GONE);
        pageBrowser.setVisibility(page == PAGE_BROWSER ? View.VISIBLE : View.GONE);
        pageLan.setVisibility(page == PAGE_LAN ? View.VISIBLE : View.GONE);
        pageLanDevice.setVisibility(page == PAGE_LAN_DEVICE ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(page == PAGE_SETTINGS ? View.VISIBLE : View.GONE);
        pageAutomation.setVisibility(page == PAGE_AUTOMATION ? View.VISIBLE : View.GONE);
        // 打开互传与远控页面时，只有开关已打开才启动发现；两个都关就什么都不做
        if (page == PAGE_LAN && lanAnyEnabled()) {
            ensureLan();
            showLanLoading();
        }

        // 最高级页面（解析 / 互传 / 我的）显示底部标签；互传页自带标题栏，
        // 解析与我的使用全局标题栏。子页面只保留自己的返回栏。
        // 最高级页面（解析 / 互传 / 我的）共用同一条全局标题栏
        boolean topLevel = (page == PAGE_HOME || page == PAGE_ME || page == PAGE_LAN);
        topBar.setVisibility(topLevel ? View.VISIBLE : View.GONE);
        TextView topTitle = findViewById(R.id.top_title);
        if (topTitle != null) topTitle.setText(page == PAGE_ME ? "我的"
                : page == PAGE_LAN ? "互传与远控" : "VSP解析");
        btnHistory.setVisibility(page == PAGE_HOME ? View.VISIBLE : View.GONE);
        btnSettings.setVisibility(page == PAGE_ME ? View.VISIBLE : View.GONE);
        if (btnLanRefresh != null) btnLanRefresh.setVisibility(page == PAGE_LAN ? View.VISIBLE : View.GONE);
        if (btnLanSettings != null) btnLanSettings.setVisibility(page == PAGE_LAN ? View.VISIBLE : View.GONE);
        btnMore.setVisibility(View.GONE);
        updateBottomTabVisibility();
        refreshTabColors();
        // 扫描只由用户主动触发（扫描页 / 切换扫描区域），切页不重扫，结果一直复用
        if (page == PAGE_STORAGE) refreshStorage();
        if (page == PAGE_AUTOMATION) refreshAutomation();
        if (page == PAGE_FILES) refreshFilesPage();
        if (page == PAGE_VIDEOS) renderVideos();
        if (page == PAGE_SCAN && !scanning && localFiles.isEmpty()) {
            scanStatus.setText("尚未扫描");
            scanCount.setText("点下方「开始扫描」扫描手机里的视频、音频和图片");
        }
        if (page == PAGE_BROWSER) applyBrowserSilent();
        if (page == PAGE_LAN_DEVICE && lanControlButton != null) {
            lanControlButton.post(this::positionLanControlButton);
        }
    }

    private void switchTab(String tab) {
        currentTab = tab;
        formatExpanded = false;
        refreshFormatTabColors();
        showFormatsFromCache();
    }

    @Override
    public void onBackPressed() {
        handleBackPressed();
    }

    /** 返回键统一入口：旧系统走 onBackPressed，Android 13+ 走 OnBackInvokedCallback。 */
    private void handleBackPressed() {
        // 远程键盘展开时先收键盘，不要一次返回就把远控断掉
        if ((lanTextBar != null && lanTextBar.getVisibility() == View.VISIBLE)
                || (lanTextBarFull != null && lanTextBarFull.getVisibility() == View.VISIBLE)) {
            setLanTextBarVisible(false);
            return;
        }
        if (lanFullscreen) {
            // 远控全屏下按返回直接结束远控，避免退回竖屏内嵌画面留下上下大黑边。
            if (lanControlling) stopLanControlAndShowDevice();
            else setLanFullscreen(false);
            return;
        }
        if (lanControlling) {
            // 竖屏内嵌远控没有红色 X，返回键负责退出，不能只切回列表页把拉流线程留在后台。
            stopLanControlAndShowDevice();
            return;
        }
        if (lanControlRequesting) {
            // 还在等对方授权时返回：撤销申请，留在设备页，避免后台悄悄开始拉流。
            stopLanControl(true);
            if (lanStatusText != null) lanStatusText.setText("已取消远程控制申请");
            return;
        }
        if (fullscreen) {
            exitWatch();
            return;
        }
        if (selectionMode) {
            exitSelection();
            return;
        }
        // 浏览器独立页：网页能回退就回退，否则退回「我的」
        if (currentPage == PAGE_BROWSER) {
            if (browserView != null && browserView.canGoBack()) browserView.goBack();
            else switchPage(PAGE_ME);
            return;
        }
        if (currentPage == PAGE_LAN_DEVICE) {
            // 返回列表但保持连接；真正断开用设备页里的「断开」
            switchPage(PAGE_LAN);
            return;
        }
        if (currentPage == PAGE_LAN) {
            switchPage(PAGE_HOME);
            return;
        }
        if (currentPage == PAGE_QUEUE || currentPage == PAGE_STORAGE
                || currentPage == PAGE_AUTOMATION) {
            switchPage(PAGE_ME);
            return;
        }
        if (currentPage == PAGE_FILES || currentPage == PAGE_LOCAL) {
            switchPage(PAGE_ME);
            return;
        }
        if (currentPage == PAGE_VIDEOS || currentPage == PAGE_SCAN) {
            switchPage(PAGE_LOCAL);
            return;
        }
        if (currentPage == PAGE_ME) {
            switchPage(PAGE_HOME);
            return;
        }
        if (currentPage == PAGE_SETTINGS) {
            switchPage(PAGE_ME);
            return;
        }
        finish();
    }

    // ---------------- 头像 ----------------

    private void loadAvatar() {
        if (avatar == null) return;
        if (avatarFile != null && avatarFile.exists()) {
            try {
                Bitmap b = decodeSampled(avatarFile, 512);
                if (b != null) {
                    avatar.setImageBitmap(b);
                    avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    applyTag(avatar, "thumb");
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        avatar.setImageResource(R.drawable.ic_avatar_default);
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        applyTag(avatar, "thumb");
    }

    /** 长按头像：设置 / 更换 / 恢复默认（原来看图界面里那个「更多」按钮的位置） */
    private void showAvatarActions() {
        final boolean has = avatarFile != null && avatarFile.exists();
        CharSequence[] items = has
                ? new CharSequence[]{"更换头像", "查看头像", "恢复默认头像"}
                : new CharSequence[]{"设置头像"};
        dialogBuilder()
                .setTitle("头像")
                .setItems(items, (d, which) -> {
                    if (!has) {
                        pickAvatar();
                    } else if (which == 0) {
                        pickAvatar();
                    } else if (which == 1) {
                        showAvatarViewer();
                    } else {
                        dialogBuilder()
                                .setTitle("恢复默认头像")
                                .setMessage("当前头像会被清除，确定吗？")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("恢复", (dd, ww) -> clearAvatar())
                                .show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 点击头像：直接全屏观看（可缩放），长按换头像 */
    private void showAvatarViewer() {
        if (avatarFile == null || !avatarFile.exists()) {
            dialogBuilder()
                    .setTitle("头像")
                    .setMessage("还没有设置头像")
                    .setPositiveButton("去设置", (d, w) -> pickAvatar())
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        List<MediaItem> sib = new ArrayList<>();
        sib.add(new MediaItem(avatarFile.getAbsolutePath(), "我的头像",
                avatarFile.length(), avatarFile.lastModified(), TYPE_IMAGE, -1, 0));
        openPlayer(avatarFile.getAbsolutePath(), TYPE_IMAGE, "我的头像", true, sib, 0);
        watchingAvatar = true;
        renderWatchThumbs();
    }

    private void pickAvatar() {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Android 13+ 系统照片选择器：由系统相册提供图片，不经过文件管理
                i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                i.setType("image/*");
            } else {
                // 旧系统走相册自己的 ACTION_PICK，同样是图片 App 的选择界面
                i = new Intent(Intent.ACTION_PICK);
                i.setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*");
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_AVATAR);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开相册选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void clearAvatar() {
        if (avatarFile != null && avatarFile.exists()) avatarFile.delete();
        loadAvatar();
        Toast.makeText(this, "已恢复默认头像", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CONFIG_EXPORT) {
            final String payload = pendingConfigExportJson;
            pendingConfigExportJson = "";
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && payload != null && !payload.isEmpty()) {
                writeConfigBackupUri(data.getData(), payload);
            }
            return;
        }
        if (requestCode == REQ_CONFIG_IMPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importConfigBackupUri(data.getData());
            }
            return;
        }
        if (requestCode == REQ_M3U_EXPORT) {
            final String payload = pendingM3uExport;
            pendingM3uExport = "";
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && payload != null && !payload.isEmpty()) {
                writeTextToUri(data.getData(), payload, "播放列表已导出");
            }
            return;
        }
        if (requestCode == REQ_M3U_IMPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                readM3uFromUri(data.getData());
            }
            return;
        }
        if (requestCode == REQ_PICK_ICON) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                saveCustomIcon(data.getData());
            } else {
                showAppIconDialog();
            }
            return;
        }
        if (requestCode == REQ_COOKIE_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importCookieFile(data.getData());
            } else {
                showNetworkSettingsDialog();
            }
            return;
        }
        if (requestCode == REQ_SUBTITLE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                String name = lanFileName(uri);
                List<SubtitleUtil.Cue> cues = SubtitleUtil.loadUri(this, uri, name);
                applySubtitleCues(cues, name);
            }
            return;
        }
        if (requestCode == REQ_LAN_PROJECTION) {
            String cid = lanPendingControlCid;
            lanPendingControlCid = null;
            // 成功时让 LanScreenService 在 startForeground 之后自己收掉占位服务：
            // 授权返回的瞬间进程仍可能被判定为后台，提前停掉会留下没有前台服务的空窗。
            if (isFinishing() || isDestroyed() || lan == null) {
                if (lan != null) {
                    lan.stopPrepareService();
                    if (cid != null) lan.decideControl(cid, false);
                }
                return;
            }
            if (resultCode == RESULT_OK && data != null) {
                // 只有仍然有效的申请才建立通道；对端可能已经超时/停止。
                if (cid == null || !lan.hasControlRequest(cid)) {
                    lan.stopPrepareService();
                    Toast.makeText(this, "远控请求已失效，未开启屏幕共享", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!lan.startProjection(resultCode, data) || !lan.approveControl(cid)) {
                    // 服务已起来但审批失效时立刻停掉，绝不留后台截屏。
                    try { lan.stopProjectionService(); } catch (Throwable ignored) { }
                    lan.stopPrepareService();
                    lan.decideControl(cid, false);
                    Toast.makeText(this, "屏幕共享开启失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                Toast.makeText(this, "屏幕共享已开启，对方现在可以查看本手机", Toast.LENGTH_LONG).show();
                showAccessibilityTip();
            } else {
                lan.stopPrepareService();
                if (cid != null) lan.decideControl(cid, false);
                Toast.makeText(this, "已取消屏幕共享授权", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode == REQ_LAN_UPLOAD) {
            if (resultCode == RESULT_OK && data != null && lan != null && lanSelected != null) {
                java.util.List<Uri> uris = new java.util.ArrayList<>();
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++)
                        uris.add(data.getClipData().getItemAt(i).getUri());
                } else if (data.getData() != null) uris.add(data.getData());
                final LanCore.Device target = lanSelected;
                new Thread(() -> {
                    int ok = 0;
                    for (Uri u : uris) {
                        String name = lanFileName(u);
                        try {
                            java.io.InputStream in = getContentResolver().openInputStream(u);
                            if (in == null) continue;
                            java.io.File tmp = new java.io.File(getCacheDir(), name);
                            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
                            byte[] buf = new byte[16384]; int n;
                            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                            fos.close(); in.close();
                            final String display = name;
                            ui.post(() -> setLanTransfer(true, 0, "正在发送：" + display));
                            if (lan.upload(target, tmp, p -> {
                                final int pct = (int) (p * 100);
                                ui.post(() -> setLanTransfer(true, pct, "正在发送：" + display + " · " + pct + "%"));
                            })) ok++;
                            tmp.delete();
                        } catch (Throwable ignored) { }
                    }
                    final int sent = ok;
                    ui.post(() -> {
                        setLanTransfer(false, 0, null);
                        Toast.makeText(this, "已发送 " + sent + " 个文件", Toast.LENGTH_SHORT).show();
                        refreshLanFiles();
                    });
                }, "lan-upload").start();
            }
            return;
        }
        if (requestCode == REQ_SCAN_TREE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri tree = data.getData();
                try {
                    getContentResolver().takePersistableUriPermission(
                            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) {
                }
                prefs.edit()
                        .putString("scan_mode", "tree")
                        .putString("scan_tree", tree.toString())
                        .putString("scan_label", "自定义文件夹")
                        .apply();
                updateScanScope();
                scanStatus.setText("已切换到自定义文件夹");
                promptScanManual();
            }
            return;
        }
        if (requestCode != REQ_AVATAR || resultCode != RESULT_OK || data == null || data.getData() == null)
            return;
        final Uri uri = data.getData();
        new Thread(() -> {
            try {
                // 原图原样落盘：不裁剪、不缩放、不重新编码，避免用户头像被压花
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new Exception("无法读取图片");
                File tmp = new File(avatarFile.getAbsolutePath() + ".tmp");
                FileOutputStream fos = new FileOutputStream(tmp);
                byte[] buf = new byte[64 * 1024];
                int n;
                long total = 0;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                }
                fos.flush();
                fos.close();
                in.close();
                if (total <= 0) throw new Exception("图片是空的");
                if (avatarFile.exists()) avatarFile.delete();
                if (!tmp.renameTo(avatarFile)) throw new Exception("保存失败");
                // 解码一次确认能用，避免存了坏图进来一片空白
                if (decodeSampled(avatarFile, 512) == null) throw new Exception("图片解码失败");
                ui.post(() -> {
                    loadAvatar();
                    Toast.makeText(this, "头像已更新", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "头像设置失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "vsp-avatar").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LAN_NETWORK) {
            if (hasLanNetworkPermission()) {
                lanNetPermissionAsked = false;
                if (lanAnyEnabled()) {
                    ensureLan();
                    renderLanDevices();
                }
            } else {
                Toast.makeText(this, "未授予局域网权限，无法发现和传输文件", Toast.LENGTH_LONG).show();
                if (lanStatusText != null)
                    lanStatusText.setText("未授予局域网权限，点「刷新」去系统设置允许「附近的设备」");
            }
            return;
        }
        if (requestCode == REQ_GALLERY_PERM) {
            List<JSONObject> pending = pendingLegacyGallery;
            pendingLegacyGallery = null;
            galleryPermRequested = false;
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                if (pending != null) queueGalleryExports(pending, true);
            } else {
                Toast.makeText(this, "未授予存储权限，无法把下载同步到系统相册", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (requestCode != REQ_MEDIA_PERM) return;
        if (hasMediaPermission()) {
            startScan();
        } else {
            Toast.makeText(this, "没有媒体读取权限，无法扫描手机里的文件", Toast.LENGTH_LONG).show();
            scanStatus.setText("缺少媒体读取权限");
            scanCount.setText("请在系统设置里允许读取视频、音频和图片，或改用「自定义扫描」指定文件夹");
        }
    }

    private byte[] readAll(Uri uri) throws Exception {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("无法读取图片");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 24 * 1024 * 1024) throw new Exception("图片过大");
        }
        in.close();
        return out.toByteArray();
    }

    /** 居中裁成正方形并补不透明底，不再做圆形遮罩 */
    /** 按目标像素采样解码，原图多大都不会把内存撑爆 */
    private Bitmap decodeSampled(File f, int targetPx) {
        if (f == null || !f.exists()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int sample = 1;
            int max = Math.max(bounds.outWidth, bounds.outHeight);
            while (max > 0 && max / sample > targetPx) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = Math.max(1, sample);
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 缩略图 ----------------

    private void loadThumb(ImageView iv, String url) {
        loadThumb(iv, url, 2);
    }

    // ---------------- 缩略图磁盘缓存 ----------------
    //
    // 之前缩略图只存在内存 Map 里，退出 app 就没了，所以「缓存」永远是 0 字节。
    // 现在网络图与本地首帧都落盘到 cacheDir/thumbs，下次进来直接读文件。

    private File thumbDir() {
        File d = new File(getCacheDir(), "thumbs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private File thumbDiskFile(String key) {
        return new File(thumbDir(), hashKey(key) + ".img");
    }

    private static String hashKey(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.US, "%02x", d[i]));
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(Math.abs(s.hashCode()));
        }
    }

    private Bitmap readDiskThumb(String key) {
        try {
            File f = thumbDiskFile(key);
            if (!f.exists() || f.length() == 0) return null;
            // 旧版本写过 1000px 级的图，这里也按 360 采样，别再整张读进内存
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sampleFor(bounds, THUMB_PX);
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Throwable t) {
            return null;
        }
    }

    private void writeDiskThumb(String key, Bitmap bmp) {
        if (bmp == null) return;
        FileOutputStream fos = null;
        try {
            File f = thumbDiskFile(key);
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            fos = new FileOutputStream(tmp);
            bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos);
            fos.flush();
            if (f.exists()) f.delete();
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Throwable ignored) {
        } finally {
            try {
                if (fos != null) fos.close();
            } catch (Throwable ignored) {
            }
        }
        // 每写 32 张检查一次总量，超了就从最旧的开始删，避免缓存目录无限膨胀
        if (++thumbWriteCount % 32 == 0) trimThumbDir();
    }

    /** 缩略图缓存上限；超过就按最后修改时间删掉最旧的一部分 */
    private void trimThumbDir() {
        final long limit = 32L * 1024 * 1024;
        try {
            File dir = thumbDir();
            File[] fs = dir.listFiles();
            if (fs == null || fs.length == 0) return;
            long total = 0;
            for (File f : fs) total += f.length();
            if (total <= limit) return;
            java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File f : fs) {
                if (total <= limit) break;
                long len = f.length();
                if (f.delete()) total -= len;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按目标像素算采样率：长边不超过 targetPx */
    private static int sampleFor(BitmapFactory.Options bounds, int targetPx) {
        int sample = 1;
        int max = Math.max(bounds.outWidth, bounds.outHeight);
        while (max > 0 && max / sample > targetPx) sample *= 2;
        return Math.max(1, sample);
    }

    /** 本地图片生成缩略图：先量尺寸再按 360 采样，内存与磁盘占用都被按住 */
    private Bitmap decodeLocalThumb(String source) {
        InputStream in = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            if (source.startsWith("content://")) {
                in = getContentResolver().openInputStream(Uri.parse(source));
                if (in == null) return null;
                BitmapFactory.decodeStream(in, null, bounds);
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                in = null;
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = sampleFor(bounds, THUMB_PX);
                in = getContentResolver().openInputStream(Uri.parse(source));
                if (in == null) return null;
                return BitmapFactory.decodeStream(in, null, opt);
            }
            BitmapFactory.decodeFile(source, bounds);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sampleFor(bounds, THUMB_PX);
            return BitmapFactory.decodeFile(source, opt);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void loadThumb(ImageView iv, String url, int sample) {
        if (iv == null) return;
        final String key = url == null ? "" : url;
        boolean same = key.equals(iv.getTag(R.id.thumb_url));
        iv.setTag(R.id.thumb_url, key);
        if (!same) {
            if ("thumb".equals(iv.getTag())) roundBg(iv, P.divider, 10, false);
            else iv.setBackgroundColor(P.divider);
        }
        if (key.isEmpty()) {
            iv.setImageResource(R.drawable.ic_image);
            iv.setColorFilter(P.icon);
            return;
        }
        Bitmap cached;
        synchronized (thumbCache) {
            cached = thumbCache.get(key);
        }
        if (cached != null && same) {
            iv.setImageBitmap(cached);
            iv.clearColorFilter();
            return;
        }
        // 同一条目重新绑定（轮询 / 切页）时保留当前封面，只让异步任务继续补
        if (!same) {
            iv.setImageResource(R.drawable.ic_image);
            iv.setColorFilter(P.icon);
        }
        thumbPool.execute(() -> {
            Bitmap bmp = readDiskThumb(key);
            if (bmp == null) {
                bmp = fetchBitmap(key, sample);
                if (bmp != null) writeDiskThumb(key, bmp);
            }
            if (bmp != null) {
                synchronized (thumbCache) {
                    thumbCache.put(key, bmp);
                    // 360px 缩略图单张约 400KB，60 张封顶约 24MB；再多就是白白占堆
                    if (thumbCache.size() > 60) {
                        Iterator<String> it = thumbCache.keySet().iterator();
                        if (it.hasNext()) {
                            it.next();
                            it.remove();
                        }
                    }
                }
            }
            final Bitmap got = bmp;
            ui.post(() -> {
                if (got != null && key.equals(iv.getTag(R.id.thumb_url))) {
                    iv.setImageBitmap(got);
                    iv.clearColorFilter();
                }
            });
        });
    }

    private Bitmap fetchBitmap(String url, int sample) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            // 图床（hdslb / douyinpic / kwaicdn）都要求原站 Referer，
            // 拿图床自己的域名当 Referer 会被判盗链
            String ref = refererFor(url);
            if (ref != null) c.setRequestProperty("Referer", ref);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = Math.max(1, sample);
            return BitmapFactory.decodeStream(c.getInputStream(), null, opt);
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 本地媒体缩略图：视频取首帧，图片取样解码，音频读专辑封面/内嵌封面，没有则音符图标 */
    private void loadMediaThumb(ImageView iv, MediaItem m) {
        if (iv == null) return;
        // 网络图集的缩略图不能走本地文件解码，直接复用封面加载器。
        if (m.type == TYPE_IMAGE && m.source != null
                && (m.source.startsWith("http://") || m.source.startsWith("https://"))) {
            loadThumb(iv, m.source, 1);
            return;
        }
        final String key = "media:" + m.source;
        // RecyclerView 会把同一个 ImageView 复用给别的条目。先记下这次要显示的
        // key，异步回来时对不上就直接丢弃，否则旧图的缩略图会贴到新条目上。
        boolean same = key.equals(iv.getTag(R.id.thumb_url));
        iv.setTag(R.id.thumb_url, key);
        final boolean audio = m.type == TYPE_AUDIO;
        Bitmap cached;
        synchronized (thumbCache) {
            cached = thumbCache.get(key);
        }
        if (cached != null && same) {
            iv.setImageBitmap(cached);
            iv.clearColorFilter();
            return;
        }
        // 同一个条目重新绑定时不要退回占位图，避免整屏闪烁
        if (!same) {
            iv.setImageResource(audio ? R.drawable.ic_music
                    : m.type == TYPE_IMAGE ? R.drawable.ic_image : R.drawable.ic_video);
            iv.setColorFilter(P.icon);
        }
        thumbPool.execute(() -> {
            Bitmap bmp = readDiskThumb(key);
            try {
                if (bmp != null) {
                    // 命中磁盘缓存
                } else if (audio) {
                    bmp = audioCover(m);
                } else if (m.type == TYPE_IMAGE) {
                    bmp = decodeLocalThumb(m.source);
                } else {
                    bmp = videoThumb(m);
                }
            } catch (Throwable ignored) {
            }
            if (bmp != null) {
                writeDiskThumb(key, bmp);
                synchronized (thumbCache) {
                    thumbCache.put(key, bmp);
                    // 360px 缩略图单张约 400KB，60 张封顶约 24MB；再多就是白白占堆
                    if (thumbCache.size() > 60) {
                        Iterator<String> it = thumbCache.keySet().iterator();
                        if (it.hasNext()) {
                            it.next();
                            it.remove();
                        }
                    }
                }
            }
            final Bitmap fb = bmp;
            ui.post(() -> {
                if (fb != null && key.equals(iv.getTag(R.id.thumb_url))) {
                    iv.setImageBitmap(fb);
                    iv.clearColorFilter();
                }
            });
        });
    }

    /** 音频封面：MediaStore 专辑封面或 MediaMetadataRetriever 内嵌图片，失败返回 null */
    private Bitmap audioCover(MediaItem m) {
        if (m == null) return null;
        try {
            if (m.coverPath != null && !m.coverPath.isEmpty()) {
                Bitmap b = decodeCoverUri(Uri.parse(m.coverPath), 360);
                if (b != null) return b;
            }
            if (m.albumId > 0) {
                Uri art = ContentUris.withAppendedId(
                        Uri.parse("content://media/external/audio/albumart"), m.albumId);
                Bitmap b = decodeCoverUri(art, 360);
                if (b != null) return b;
            }
            if (m.source == null || m.source.isEmpty()) return null;
            android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
            try {
                if (m.source.startsWith("content://")) r.setDataSource(MainActivity.this, Uri.parse(m.source));
                else r.setDataSource(m.source);
                byte[] pic = r.getEmbeddedPicture();
                if (pic == null || pic.length == 0) return null;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(pic, 0, pic.length, bounds);
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = sampleFor(bounds, 360);
                return BitmapFactory.decodeByteArray(pic, 0, pic.length, opt);
            } finally {
                try {
                    r.release();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private Bitmap decodeCoverUri(Uri uri, int targetPx) {
        InputStream in = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            in = null;
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sampleFor(bounds, targetPx);
            in = getContentResolver().openInputStream(uri);
            if (in == null) return null;
            return BitmapFactory.decodeStream(in, null, opt);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private Bitmap videoThumb(MediaItem m) {
        try {
            Uri uri = Uri.parse(m.source);
            if (m.source.startsWith("content://")) {
                if (Build.VERSION.SDK_INT >= 29) {
                    return getContentResolver().loadThumbnail(uri, new Size(360, 200), null);
                }
                if (m.id > 0) {
                    return MediaStore.Video.Thumbnails.getThumbnail(
                            getContentResolver(), m.id, MediaStore.Video.Thumbnails.MINI_KIND, null);
                }
                return null;
            }
            return ThumbnailUtils.createVideoThumbnail(m.source,
                    MediaStore.Video.Thumbnails.MINI_KIND);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 跨设备同步：历史 / 收藏 / 安全设置 ----------------

    private static String sha256Hex(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String normalizeSyncTheme(String theme) {
        return theme != null && "dark".equalsIgnoreCase(theme.trim()) ? "dark" : "light";
    }

    private static String normalizeSyncAccent(String accent) {
        return accent != null && "pink".equalsIgnoreCase(accent.trim()) ? "pink" : "amber";
    }

    private static final class SyncSettingsValues {
        String theme = "light";
        String accent = "amber";
        boolean autoSubtitles = true;
        String nameTemplate = "{title} [{quality}]";
        int parseTtlSeconds = 600;
        int subtitleDelayMs = 0;
        int subtitleFontScalePct = 100;
        boolean subtitleStroke = true;
        boolean subtitleBg = true;
        int subtitleBottomPct = 46;
        int queueMode = 0;
    }

    private static String syncTrim(String value) {
        return value == null ? "" : value.trim();
    }

    private static String syncTruncate(String text, int max) {
        if (text == null) text = "";
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String normalizeSyncNameTemplate(String value) {
        String name = value == null ? "" : value.replace("\r", "").replace("\n", "").trim();
        name = syncTruncate(name, 200);
        if (name.isEmpty()) name = "{title} [{quality}]";
        return name;
    }

    private static SyncSettingsValues normalizeSyncSettingsValues(SyncSettingsValues raw) {
        if (raw == null) raw = new SyncSettingsValues();
        SyncSettingsValues v = new SyncSettingsValues();
        v.theme = normalizeSyncTheme(raw.theme);
        v.accent = normalizeSyncAccent(raw.accent);
        v.autoSubtitles = raw.autoSubtitles;
        v.nameTemplate = normalizeSyncNameTemplate(raw.nameTemplate);
        v.parseTtlSeconds = clampInt(raw.parseTtlSeconds, 0, 86400);
        v.subtitleDelayMs = clampInt(raw.subtitleDelayMs, -30000, 30000);
        v.subtitleFontScalePct = clampInt(raw.subtitleFontScalePct, 70, 180);
        v.subtitleStroke = raw.subtitleStroke;
        v.subtitleBg = raw.subtitleBg;
        v.subtitleBottomPct = clampInt(raw.subtitleBottomPct, 0, 100);
        v.queueMode = clampInt(raw.queueMode, 0, 2);
        return v;
    }

    private static String syncJsonString(JSONObject o, String key, String def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        Object v = o.opt(key);
        if (v == null) return def;
        return v instanceof String ? (String) v : String.valueOf(v);
    }

    private static boolean syncJsonBool(JSONObject o, String key, boolean def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        Object v = o.opt(key);
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0d;
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty() || "0".equals(s) || "false".equals(s) || "no".equals(s)
                    || "off".equals(s) || "none".equals(s) || "null".equals(s)) return false;
            return true;
        }
        return def;
    }

    private static long syncJsonLong(JSONObject o, String key, long def) {
        if (o == null || !o.has(key) || o.isNull(key)) return def;
        Object v = o.opt(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.isEmpty()) return def;
            try { return Long.parseLong(s); } catch (Throwable ignored) { }
            try { return (long) Double.parseDouble(s); } catch (Throwable ignored) { }
        }
        return def;
    }

    private static int syncJsonInt(JSONObject o, String key, int def) {
        long v = syncJsonLong(o, key, def);
        if (v > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (v < Integer.MIN_VALUE) return Integer.MIN_VALUE;
        return (int) v;
    }

    private static SyncSettingsValues readSyncSettings(JSONObject raw) {
        SyncSettingsValues v = new SyncSettingsValues();
        if (raw != null) {
            v.theme = syncJsonString(raw, "theme", v.theme);
            v.accent = syncJsonString(raw, "accentTheme", v.accent);
            v.autoSubtitles = syncJsonBool(raw, "autoSubtitles", v.autoSubtitles);
            v.nameTemplate = syncJsonString(raw, "nameTemplate", v.nameTemplate);
            v.parseTtlSeconds = syncJsonInt(raw, "parseTtlSeconds", v.parseTtlSeconds);
            v.subtitleDelayMs = syncJsonInt(raw, "subtitleDelayMs", v.subtitleDelayMs);
            v.subtitleFontScalePct = syncJsonInt(raw, "subtitleFontScalePct", v.subtitleFontScalePct);
            v.subtitleStroke = syncJsonBool(raw, "subtitleStroke", v.subtitleStroke);
            v.subtitleBg = syncJsonBool(raw, "subtitleBg", v.subtitleBg);
            v.subtitleBottomPct = syncJsonInt(raw, "subtitleBottomPct", v.subtitleBottomPct);
            v.queueMode = syncJsonInt(raw, "queueMode", v.queueMode);
        }
        return normalizeSyncSettingsValues(v);
    }

    private SyncSettingsValues currentLocalSyncSettings() {
        SyncSettingsValues v = new SyncSettingsValues();
        if (prefs != null) {
            v.theme = prefs.getBoolean("dark_mode", false) ? "dark" : "light";
            v.accent = prefs.getString("accent_theme", "amber");
            v.autoSubtitles = prefs.getBoolean(KEY_AUTO_SUBTITLE, true);
            v.nameTemplate = prefs.getString("name_template", "{title} [{quality}]");
            v.parseTtlSeconds = prefs.getInt("parse_ttl", 600);
            v.subtitleDelayMs = prefs.getInt("subtitle_delay_ms", 0);
            float scale = clampFloat(prefs.getFloat("subtitle_font_scale", 1f), 0.7f, 1.8f);
            v.subtitleFontScalePct = clampInt(Math.round(scale * 100f), 70, 180);
            v.subtitleStroke = prefs.getBoolean("subtitle_stroke", true);
            v.subtitleBg = prefs.getBoolean("subtitle_bg", true);
            v.subtitleBottomPct = prefs.getInt("subtitle_bottom_pct", 46);
        }
        if (playbackPrefs != null) {
            v.queueMode = playbackPrefs.getInt("queue_mode", QUEUE_ORDER);
        }
        return normalizeSyncSettingsValues(v);
    }

    private static JSONObject syncSettingsToJson(SyncSettingsValues raw) {
        SyncSettingsValues v = normalizeSyncSettingsValues(raw);
        try {
            return new JSONObject()
                    .put("theme", v.theme)
                    .put("accentTheme", v.accent)
                    .put("autoSubtitles", v.autoSubtitles)
                    .put("nameTemplate", v.nameTemplate)
                    .put("parseTtlSeconds", v.parseTtlSeconds)
                    .put("subtitleDelayMs", v.subtitleDelayMs)
                    .put("subtitleFontScalePct", v.subtitleFontScalePct)
                    .put("subtitleStroke", v.subtitleStroke)
                    .put("subtitleBg", v.subtitleBg)
                    .put("subtitleBottomPct", v.subtitleBottomPct)
                    .put("queueMode", v.queueMode);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static String safeSettingsHash(SyncSettingsValues raw) {
        SyncSettingsValues s = normalizeSyncSettingsValues(raw);
        String canonical = "theme=" + s.theme + "\n"
                + "accentTheme=" + s.accent + "\n"
                + "autoSubtitles=" + (s.autoSubtitles ? "1" : "0") + "\n"
                + "nameTemplate=" + s.nameTemplate + "\n"
                + "parseTtlSeconds=" + s.parseTtlSeconds + "\n"
                + "subtitleDelayMs=" + s.subtitleDelayMs + "\n"
                + "subtitleFontScalePct=" + s.subtitleFontScalePct + "\n"
                + "subtitleStroke=" + (s.subtitleStroke ? "1" : "0") + "\n"
                + "subtitleBg=" + (s.subtitleBg ? "1" : "0") + "\n"
                + "subtitleBottomPct=" + s.subtitleBottomPct + "\n"
                + "queueMode=" + s.queueMode + "\n";
        return sha256Hex(canonical);
    }

    private String currentLocalSyncHash() {
        return safeSettingsHash(currentLocalSyncSettings());
    }

    private void applyParseTtlToPython(int seconds) {
        if (!pyReady || py == null) return;
        try { py.getModule("vsp").callAttr("set_parse_ttl", seconds); } catch (Throwable ignored) { }
    }

    private void ensureSyncBaselineHash() {
        if (prefs == null || syncPrefs == null) return;
        synchronized (syncLock) {
            if (!syncPrefs.getString("settings_hash", "").isEmpty()) return;
            syncPrefs.edit().putString("settings_hash", currentLocalSyncHash()).apply();
        }
    }

    /** 本地安全设置变化后调用（已持有 syncLock）：哈希真的变了才推进时间戳。 */
    private void touchSyncSettingsLocked() {
        if (prefs == null || syncPrefs == null) return;
        String hash = currentLocalSyncHash();
        String old = syncPrefs.getString("settings_hash", "");
        if (old.isEmpty()) {
            syncPrefs.edit().putString("settings_hash", hash).apply();
            return;
        }
        if (old.equals(hash)) return;
        long now = System.currentTimeMillis();
        long prev = syncPrefs.getLong("settings_updated_at", 0L);
        long updated = Math.max(now, prev + 1);
        syncPrefs.edit().putString("settings_hash", hash)
                .putLong("settings_updated_at", updated).apply();
    }

    /** 旧版本只有最近解析（vsp_recent），升级后迁移为完整历史 / 收藏存储。 */
    private void migrateHistoryIfNeeded() {
        if (historyPrefs == null) return;
        if (historyPrefs.getBoolean("seeded", false)) return;
        JSONArray out = new JSONArray();
        JSONArray recent = getRecent();
        long now = System.currentTimeMillis();
        for (int i = 0; i < recent.length(); i++) {
            JSONObject o = recent.optJSONObject(i);
            if (o == null) continue;
            String url = o.optString("url", "").trim();
            if (url.isEmpty()) continue;
            try {
                out.put(new JSONObject()
                        .put("url", url)
                        .put("title", o.optString("title", "").trim())
                        .put("uploader", "")
                        .put("source", "")
                        .put("time", Math.max(0L, now - i * 1000L))
                        .put("favorite", false));
            } catch (Throwable ignored) { }
        }
        historyPrefs.edit().putString("items", out.toString()).putBoolean("seeded", true).apply();
    }

    private JSONArray readHistoryLocked() {
        if (historyPrefs == null) return new JSONArray();
        try {
            JSONArray arr = new JSONArray(historyPrefs.getString("items", "[]"));
            return arr == null ? new JSONArray() : arr;
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static void trimHistoryArray(JSONArray arr) {
        while (arr.length() > 300) {
            int victim = -1;
            for (int i = arr.length() - 1; i >= 0; i--) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !o.optBoolean("favorite", false)) {
                    victim = i;
                    break;
                }
            }
            if (victim < 0) break;
            arr.remove(victim);
        }
        while (arr.length() > 500) arr.remove(arr.length() - 1);
    }

    private void recordHistory(String url, String title, String uploader, String source) {
        if (historyPrefs == null || url == null) return;
        String u = url.trim();
        if (u.isEmpty()) return;
        synchronized (syncLock) {
            try {
                JSONArray arr = readHistoryLocked();
                JSONObject previous = null;
                JSONArray rest = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (u.equalsIgnoreCase(o.optString("url", "").trim())) {
                        previous = o;
                    } else {
                        rest.put(o);
                    }
                }
                String t = title == null ? "" : title.trim();
                String up = uploader == null ? "" : uploader.trim();
                String src = source == null ? "" : source.trim();
                if (t.isEmpty() && previous != null) t = previous.optString("title", "");
                if (up.isEmpty() && previous != null) up = previous.optString("uploader", "");
                if (src.isEmpty() && previous != null) src = previous.optString("source", "");
                JSONObject item = new JSONObject()
                        .put("url", u)
                        .put("title", t)
                        .put("uploader", up)
                        .put("source", src)
                        .put("time", System.currentTimeMillis())
                        .put("favorite", previous != null && previous.optBoolean("favorite", false));
                JSONArray out = new JSONArray();
                out.put(item);
                for (int i = 0; i < rest.length(); i++) {
                    JSONObject o = rest.optJSONObject(i);
                    if (o != null) out.put(o);
                }
                trimHistoryArray(out);
                historyPrefs.edit().putString("items", out.toString()).apply();
            } catch (Throwable ignored) { }
        }
    }

    private boolean toggleHistoryFavorite(String url) {
        if (historyPrefs == null || url == null) return false;
        String u = url.trim();
        if (u.isEmpty()) return false;
        synchronized (syncLock) {
            try {
                JSONArray arr = readHistoryLocked();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (u.equalsIgnoreCase(o.optString("url", "").trim())) {
                        boolean next = !o.optBoolean("favorite", false);
                        o.put("favorite", next);
                        historyPrefs.edit().putString("items", arr.toString()).apply();
                        return next;
                    }
                }
            } catch (Throwable ignored) { }
        }
        return false;
    }

    private void clearAllHistory() {
        synchronized (syncLock) {
            if (historyPrefs != null)
                historyPrefs.edit().putString("items", "[]").putBoolean("seeded", true).apply();
            if (recentPrefs != null) recentPrefs.edit().remove("items").apply();
        }
    }

    private static JSONObject buildHistoryItem(JSONObject raw) {
        if (raw == null) return null;
        String url = raw.optString("url", "").trim();
        if (url.isEmpty()) return null;
        try {
            return new JSONObject()
                    .put("url", url)
                    .put("title", raw.optString("title", "").trim())
                    .put("uploader", raw.optString("uploader", "").trim())
                    .put("source", raw.optString("source", "").trim())
                    .put("time", Math.max(0L, raw.optLong("time", 0L)))
                    .put("favorite", raw.optBoolean("favorite", false));
        } catch (Throwable t) {
            return null;
        }
    }

    private static String combineHistoryField(String xRaw, String yRaw, long tx, long ty) {
        String x = xRaw == null ? "" : xRaw.trim();
        String y = yRaw == null ? "" : yRaw.trim();
        if (tx > ty) return x.isEmpty() ? y : x;
        if (ty > tx) return y.isEmpty() ? x : y;
        if (x.isEmpty()) return y;
        if (y.isEmpty()) return x;
        return x.compareTo(y) >= 0 ? x : y;
    }

    private static JSONObject combineHistoryItem(JSONObject a, JSONObject b) {
        long ta = a.optLong("time", 0L), tb = b.optLong("time", 0L);
        try {
            return new JSONObject()
                    .put("url", combineHistoryField(a.optString("url"), b.optString("url"), ta, tb))
                    .put("title", combineHistoryField(a.optString("title"), b.optString("title"), ta, tb))
                    .put("uploader", combineHistoryField(a.optString("uploader"), b.optString("uploader"), ta, tb))
                    .put("source", combineHistoryField(a.optString("source"), b.optString("source"), ta, tb))
                    .put("time", Math.max(ta, tb))
                    .put("favorite", a.optBoolean("favorite", false) || b.optBoolean("favorite", false));
        } catch (Throwable t) {
            return a;
        }
    }

    private static void addHistoryItemsLocked(java.util.LinkedHashMap<String, JSONObject> map, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = buildHistoryItem(arr.optJSONObject(i));
            if (item == null) continue;
            String key = item.optString("url", "").toLowerCase(java.util.Locale.ROOT);
            JSONObject existing = map.get(key);
            map.put(key, existing == null ? item : combineHistoryItem(existing, item));
        }
    }

    private static JSONArray mergeHistoryArrays(JSONArray left, JSONArray right) {
        java.util.LinkedHashMap<String, JSONObject> map = new java.util.LinkedHashMap<>();
        addHistoryItemsLocked(map, left);
        addHistoryItemsLocked(map, right);
        java.util.List<JSONObject> list = new java.util.ArrayList<>(map.values());
        java.util.Collections.sort(list, (a, b) -> {
            long ta = a.optLong("time", 0L), tb = b.optLong("time", 0L);
            if (ta != tb) return Long.compare(tb, ta);
            String ua = a.optString("url", ""), ub = b.optString("url", "");
            int c = ua.compareToIgnoreCase(ub);
            return c != 0 ? c : ua.compareTo(ub);
        });
        JSONArray out = new JSONArray();
        for (JSONObject o : list) out.put(o);
        trimHistoryArray(out);
        return out;
    }

    private static SyncSettingsValues mergeSyncSettings(JSONObject local, JSONObject remote,
                                                        long[] updatedOut) {
        SyncSettingsValues l = readSyncSettings(local == null ? null : local.optJSONObject("settings"));
        SyncSettingsValues r = readSyncSettings(remote == null ? null : remote.optJSONObject("settings"));
        String lh = safeSettingsHash(l), rh = safeSettingsHash(r);
        long lu = Math.max(0L, local == null ? 0L : local.optLong("settingsUpdatedAt", 0L));
        long ru = Math.max(0L, remote == null ? 0L : remote.optLong("settingsUpdatedAt", 0L));
        if (lh.equals(rh)) {
            updatedOut[0] = Math.max(lu, ru);
            return l;
        }
        if (lu > ru) {
            updatedOut[0] = lu;
            return l;
        }
        if (ru > lu) {
            updatedOut[0] = ru;
            return r;
        }
        if (lh.compareTo(rh) >= 0) {
            updatedOut[0] = lu;
            return l;
        }
        updatedOut[0] = ru;
        return r;
    }

    // ---------------- 同步集合：订阅 / 定时 / 规则 / 进度 ----------------

    private static final class SyncSubscription {
        String url = "", title = "", kind = "video";
        int intervalMinutes = 360;
        boolean enabled = true;
        long createdAt = 0L, updatedAt = 0L;

        JSONObject toJson() {
            try {
                return new JSONObject()
                        .put("url", url)
                        .put("title", title)
                        .put("kind", kind)
                        .put("intervalMinutes", intervalMinutes)
                        .put("enabled", enabled)
                        .put("createdAt", createdAt)
                        .put("updatedAt", updatedAt);
            } catch (Throwable t) {
                return new JSONObject();
            }
        }
    }

    private static final class SyncSchedule {
        String url = "", title = "", kind = "video", cron = "", timezone = "";
        long runAt = 0L, createdAt = 0L, updatedAt = 0L;

        JSONObject toJson() {
            try {
                return new JSONObject()
                        .put("url", url)
                        .put("title", title)
                        .put("kind", kind)
                        .put("runAt", runAt)
                        .put("createdAt", createdAt)
                        .put("cron", cron)
                        .put("timezone", timezone)
                        .put("updatedAt", updatedAt);
            } catch (Throwable t) {
                return new JSONObject();
            }
        }
    }

    private static final class SyncRule {
        String name = "custom", kind = "referer";
        List<String> hosts = new ArrayList<>();
        String pattern, referer, urlTemplate;
        Object group;

        JSONObject toJson() {
            try {
                JSONObject out = new JSONObject()
                        .put("name", name)
                        .put("hosts", syncStringArray(hosts))
                        .put("kind", kind);
                if (pattern != null) out.put("pattern", pattern);
                if (referer != null) out.put("referer", referer);
                if (urlTemplate != null) out.put("urlTemplate", urlTemplate);
                if (group != null) out.put("group", group);
                return out;
            } catch (Throwable t) {
                return new JSONObject();
            }
        }
    }

    private static final class SyncProgress {
        String key = "", title = "";
        long positionMs = 0L, durationMs = 0L, updatedAt = 0L;

        JSONObject toJson() {
            try {
                return new JSONObject()
                        .put("key", key)
                        .put("positionMs", positionMs)
                        .put("durationMs", durationMs)
                        .put("title", title)
                        .put("updatedAt", updatedAt);
            } catch (Throwable t) {
                return new JSONObject();
            }
        }
    }

    private static JSONArray syncStringArray(List<String> values) {
        JSONArray out = new JSONArray();
        if (values != null) for (String value : values) out.put(value == null ? "" : value);
        return out;
    }

    private static String syncAsciiLower(String value) {
        if (value == null || value.isEmpty()) return "";
        char[] chars = value.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] >= 'A' && chars[i] <= 'Z') chars[i] = (char) (chars[i] + 32);
        }
        return new String(chars);
    }

    private static int syncCompareText(String a, String b) {
        return (a == null ? "" : a).compareTo(b == null ? "" : b);
    }

    private static String syncNormalizeKind(String kind) {
        return "audio".equals(syncTrim(kind).toLowerCase(Locale.ROOT)) ? "audio" : "video";
    }

    private static int syncNormalizeInterval(int value) {
        if (value <= 0) value = 360;
        return clampInt(value, 15, 10080);
    }

    private static boolean syncTruthy(JSONObject o, String key, boolean def) {
        if (o == null || !o.has(key)) return def;
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return def;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0d;
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase(Locale.ROOT);
            return "1".equals(s) || "true".equals(s) || "yes".equals(s)
                    || "on".equals(s) || "y".equals(s);
        }
        return def;
    }

    private static SyncSubscription normalizeSyncSubscription(JSONObject raw) {
        if (raw == null) return null;
        String url = syncJsonString(raw, "url", "").trim();
        if (url.isEmpty() || url.length() > 2048) return null;
        SyncSubscription item = new SyncSubscription();
        item.url = url;
        item.title = syncTruncate(syncJsonString(raw, "title", "").trim(), 200);
        item.kind = syncNormalizeKind(syncJsonString(raw, "kind", ""));
        item.intervalMinutes = syncNormalizeInterval(syncJsonInt(raw, "intervalMinutes", 0));
        item.enabled = syncTruthy(raw, "enabled", true);
        item.createdAt = Math.max(0L, syncJsonLong(raw, "createdAt", 0L));
        item.updatedAt = Math.max(0L, syncJsonLong(raw, "updatedAt", 0L));
        if (item.updatedAt <= 0) item.updatedAt = item.createdAt;
        return item;
    }

    private static int compareSyncSubscription(SyncSubscription a, SyncSubscription b) {
        int c = syncCompareText(a.url, b.url);
        if (c != 0) return c;
        c = syncCompareText(a.title, b.title);
        if (c != 0) return c;
        c = syncCompareText(a.kind, b.kind);
        if (c != 0) return c;
        c = Integer.compare(a.intervalMinutes, b.intervalMinutes);
        if (c != 0) return c;
        c = Long.compare(a.createdAt, b.createdAt);
        if (c != 0) return c;
        c = Long.compare(a.updatedAt, b.updatedAt);
        if (c != 0) return c;
        return Boolean.compare(a.enabled, b.enabled);
    }

    private static void addSyncSubscriptions(Map<String, SyncSubscription> merged, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            SyncSubscription item = normalizeSyncSubscription(arr.optJSONObject(i));
            if (item == null) continue;
            String key = syncAsciiLower(item.url);
            SyncSubscription existing = merged.get(key);
            if (existing == null || item.updatedAt > existing.updatedAt
                    || (item.updatedAt == existing.updatedAt
                    && compareSyncSubscription(item, existing) > 0)) {
                merged.put(key, item);
            }
        }
    }

    private static JSONArray mergeSyncSubscriptions(JSONArray left, JSONArray right) {
        Map<String, SyncSubscription> merged = new LinkedHashMap<>();
        addSyncSubscriptions(merged, left);
        addSyncSubscriptions(merged, right);
        List<String> keys = new ArrayList<>(merged.keySet());
        Collections.sort(keys);
        JSONArray out = new JSONArray();
        for (int i = 0; i < keys.size() && i < 200; i++) {
            out.put(merged.get(keys.get(i)).toJson());
        }
        return out;
    }

    private static SyncSchedule normalizeSyncSchedule(JSONObject raw) {
        if (raw == null) return null;
        String url = syncJsonString(raw, "url", "").trim();
        if (url.isEmpty() || url.length() > 2048) return null;
        SyncSchedule item = new SyncSchedule();
        item.url = url;
        item.title = syncTruncate(syncJsonString(raw, "title", "").trim(), 200);
        item.kind = syncNormalizeKind(syncJsonString(raw, "kind", ""));
        item.runAt = Math.max(0L, syncJsonLong(raw, "runAt", 0L));
        item.createdAt = Math.max(0L, syncJsonLong(raw, "createdAt", 0L));
        item.updatedAt = Math.max(0L, syncJsonLong(raw, "updatedAt", 0L));
        if (item.updatedAt <= 0) item.updatedAt = item.createdAt;
        item.cron = syncTruncate(syncJsonString(raw, "cron", "").trim(), 200);
        item.timezone = syncTruncate(syncJsonString(raw, "timezone", "").trim(), 100);
        return item;
    }

    private static String syncScheduleKey(SyncSchedule item) {
        String base = syncAsciiLower(item.url) + "|" + item.kind;
        if (item.cron != null && !item.cron.isEmpty()) {
            return base + "|cron|" + item.cron + "|" + item.timezone;
        }
        return base + "|at|" + item.runAt;
    }

    private static int compareSyncSchedule(SyncSchedule a, SyncSchedule b) {
        int c = syncCompareText(a.url, b.url);
        if (c != 0) return c;
        c = syncCompareText(a.title, b.title);
        if (c != 0) return c;
        c = syncCompareText(a.kind, b.kind);
        if (c != 0) return c;
        c = Long.compare(a.runAt, b.runAt);
        if (c != 0) return c;
        c = Long.compare(a.createdAt, b.createdAt);
        if (c != 0) return c;
        c = Long.compare(a.updatedAt, b.updatedAt);
        if (c != 0) return c;
        c = syncCompareText(a.cron, b.cron);
        if (c != 0) return c;
        return syncCompareText(a.timezone, b.timezone);
    }

    private static void addSyncSchedules(Map<String, SyncSchedule> merged, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            SyncSchedule item = normalizeSyncSchedule(arr.optJSONObject(i));
            if (item == null) continue;
            String key = syncScheduleKey(item);
            SyncSchedule existing = merged.get(key);
            if (existing == null || item.updatedAt > existing.updatedAt
                    || (item.updatedAt == existing.updatedAt
                    && compareSyncSchedule(item, existing) > 0)) {
                merged.put(key, item);
            }
        }
    }

    private static JSONArray mergeSyncSchedules(JSONArray left, JSONArray right) {
        Map<String, SyncSchedule> merged = new LinkedHashMap<>();
        addSyncSchedules(merged, left);
        addSyncSchedules(merged, right);
        List<String> keys = new ArrayList<>(merged.keySet());
        Collections.sort(keys);
        JSONArray out = new JSONArray();
        for (int i = 0; i < keys.size() && i < 200; i++) {
            out.put(merged.get(keys.get(i)).toJson());
        }
        return out;
    }

    private static void addSyncRuleHost(List<String> hosts, String value) {
        String host = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("*.")) host = host.substring(2);
        while (host.startsWith(".")) host = host.substring(1);
        if (host.isEmpty() || hosts.size() >= 50 || hosts.contains(host)) return;
        if (!host.matches("[a-z0-9.-]+")) return;
        hosts.add(host);
    }

    private static String syncRuleOptionalText(JSONObject raw, String key, int max) {
        if (raw == null) return null;
        Object value = raw.opt(key);
        if (value == null || value == JSONObject.NULL) return null;
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) return null;
        return syncTruncate(text, max);
    }

    private static Object normalizeSyncRuleGroup(JSONObject raw) {
        if (raw == null || !raw.has("group")) return null;
        Object value = raw.opt("group");
        if (value == null || value == JSONObject.NULL) return "None";
        if (value instanceof Boolean) return ((Boolean) value) ? 1L : 0L;
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            String text = ((String) value).trim();
            try {
                return Long.parseLong(text);
            } catch (Throwable ignored) {
            }
            return syncTruncate((String) value, 20);
        }
        return syncTruncate(String.valueOf(value), 20);
    }

    private static SyncRule normalizeSyncRule(JSONObject raw) {
        if (raw == null) return null;
        List<String> hosts = new ArrayList<>();
        Object rawHosts = raw.opt("hosts");
        if (rawHosts instanceof JSONArray) {
            JSONArray arr = (JSONArray) rawHosts;
            for (int i = 0; i < arr.length() && hosts.size() < 50; i++) {
                if (arr.isNull(i)) continue;
                addSyncRuleHost(hosts, arr.optString(i, ""));
            }
        } else if (rawHosts instanceof String) {
            addSyncRuleHost(hosts, (String) rawHosts);
        }
        if (hosts.isEmpty()) return null;
        Collections.sort(hosts);

        SyncRule rule = new SyncRule();
        Object rawName = raw.opt("name");
        boolean nameFalsey = rawName == null || rawName == JSONObject.NULL
                || (rawName instanceof Boolean && !((Boolean) rawName))
                || (rawName instanceof Number && ((Number) rawName).doubleValue() == 0d)
                || (rawName instanceof String && ((String) rawName).isEmpty());
        String name = nameFalsey ? "custom" : syncTruncate(String.valueOf(rawName).trim(), 60);
        if (name.isEmpty()) name = "custom";
        rule.name = name;
        rule.hosts = hosts;
        String kind = syncJsonString(raw, "kind", "referer").trim().toLowerCase(Locale.ROOT);
        if (!"referer".equals(kind) && !"direct".equals(kind)
                && !"regex".equals(kind) && !"json".equals(kind)) {
            kind = "referer";
        }
        rule.kind = kind;
        rule.pattern = syncRuleOptionalText(raw, "pattern", 4000);
        rule.referer = syncRuleOptionalText(raw, "referer", 1000);
        rule.urlTemplate = syncRuleOptionalText(raw, "urlTemplate", 1000);
        rule.group = normalizeSyncRuleGroup(raw);
        return rule;
    }

    private static void addSyncRuleText(List<String> parts, String label, String value) {
        String text = value == null ? "" : value;
        parts.add(label + "=" + text.length() + ":" + text);
    }

    private static String syncRuleCanonical(SyncRule rule) {
        List<String> parts = new ArrayList<>();
        addSyncRuleText(parts, "name", rule.name);
        StringBuilder hosts = new StringBuilder();
        for (int i = 0; i < rule.hosts.size(); i++) {
            if (i > 0) hosts.append(',');
            hosts.append(rule.hosts.get(i));
        }
        addSyncRuleText(parts, "hosts", hosts.toString());
        addSyncRuleText(parts, "kind", rule.kind);
        if (rule.pattern != null && !rule.pattern.isEmpty()) {
            addSyncRuleText(parts, "pattern", rule.pattern);
        }
        if (rule.referer != null && !rule.referer.isEmpty()) {
            addSyncRuleText(parts, "referer", rule.referer);
        }
        if (rule.urlTemplate != null && !rule.urlTemplate.isEmpty()) {
            addSyncRuleText(parts, "urlTemplate", rule.urlTemplate);
        }
        if (rule.group != null) {
            if (rule.group instanceof Number) {
                parts.add("group=i:" + ((Number) rule.group).longValue());
            } else {
                addSyncRuleText(parts, "group", String.valueOf(rule.group));
            }
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) out.append(';');
            out.append(parts.get(i));
        }
        return out.toString();
    }

    private static void addSyncRules(Map<String, SyncRule> seen, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            SyncRule rule = normalizeSyncRule(arr.optJSONObject(i));
            if (rule == null) continue;
            String canonical = syncRuleCanonical(rule);
            if (!seen.containsKey(canonical)) seen.put(canonical, rule);
        }
    }

    private static JSONArray mergeSyncRules(JSONArray left, JSONArray right) {
        Map<String, SyncRule> seen = new LinkedHashMap<>();
        addSyncRules(seen, left);
        addSyncRules(seen, right);
        List<String> keys = new ArrayList<>(seen.keySet());
        Collections.sort(keys);
        JSONArray out = new JSONArray();
        for (int i = 0; i < keys.size() && i < 100; i++) {
            out.put(seen.get(keys.get(i)).toJson());
        }
        return out;
    }

    private static SyncProgress normalizeSyncProgress(JSONObject raw) {
        if (raw == null) return null;
        String key = syncJsonString(raw, "key", "").trim();
        if (key.isEmpty() || key.length() > 2048) return null;
        SyncProgress item = new SyncProgress();
        item.key = key;
        item.positionMs = Math.max(0L, syncJsonLong(raw, "positionMs", 0L));
        item.durationMs = Math.max(0L, syncJsonLong(raw, "durationMs", 0L));
        item.title = syncTruncate(syncJsonString(raw, "title", "").trim(), 200);
        item.updatedAt = Math.max(0L, syncJsonLong(raw, "updatedAt", 0L));
        return item;
    }

    private static int compareSyncProgress(SyncProgress a, SyncProgress b) {
        int c = syncCompareText(a.key, b.key);
        if (c != 0) return c;
        c = syncCompareText(a.title, b.title);
        if (c != 0) return c;
        c = Long.compare(a.positionMs, b.positionMs);
        if (c != 0) return c;
        c = Long.compare(a.durationMs, b.durationMs);
        if (c != 0) return c;
        return Long.compare(a.updatedAt, b.updatedAt);
    }

    private static void addSyncProgress(Map<String, SyncProgress> merged, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            SyncProgress item = normalizeSyncProgress(arr.optJSONObject(i));
            if (item == null) continue;
            SyncProgress existing = merged.get(item.key);
            if (existing == null || item.updatedAt > existing.updatedAt
                    || (item.updatedAt == existing.updatedAt
                    && compareSyncProgress(item, existing) > 0)) {
                merged.put(item.key, item);
            }
        }
    }

    private static JSONArray mergeSyncProgress(JSONArray left, JSONArray right) {
        Map<String, SyncProgress> merged = new LinkedHashMap<>();
        addSyncProgress(merged, left);
        addSyncProgress(merged, right);
        List<String> keys = new ArrayList<>(merged.keySet());
        Collections.sort(keys);
        JSONArray out = new JSONArray();
        for (int i = 0; i < keys.size() && i < 200; i++) {
            out.put(merged.get(keys.get(i)).toJson());
        }
        return out;
    }

    private static JSONObject mergeSyncSnapshots(JSONObject local, JSONObject remote) throws Exception {
        if (local == null) local = new JSONObject();
        if (remote == null) remote = new JSONObject();
        JSONArray history = mergeHistoryArrays(local.optJSONArray("history"), remote.optJSONArray("history"));
        long[] updated = new long[]{0L};
        SyncSettingsValues settings = mergeSyncSettings(local, remote, updated);
        return new JSONObject()
                .put("history", history)
                .put("settings", syncSettingsToJson(settings))
                .put("settingsUpdatedAt", updated[0])
                .put("settingsHash", safeSettingsHash(settings))
                .put("subscriptions", mergeSyncSubscriptions(
                        local.optJSONArray("subscriptions"), remote.optJSONArray("subscriptions")))
                .put("schedules", mergeSyncSchedules(
                        local.optJSONArray("schedules"), remote.optJSONArray("schedules")))
                .put("rules", mergeSyncRules(
                        local.optJSONArray("rules"), remote.optJSONArray("rules")))
                .put("progress", mergeSyncProgress(
                        local.optJSONArray("progress"), remote.optJSONArray("progress")));
    }

    private static JSONObject syncDefsJsonOf(JSONObject snapshot) {
        JSONObject defs = new JSONObject();
        try {
            JSONArray subs = snapshot == null ? null : snapshot.optJSONArray("subscriptions");
            JSONArray scheds = snapshot == null ? null : snapshot.optJSONArray("schedules");
            JSONArray rules = snapshot == null ? null : snapshot.optJSONArray("rules");
            defs.put("subscriptions", subs == null ? new JSONArray() : subs);
            defs.put("schedules", scheds == null ? new JSONArray() : scheds);
            defs.put("rules", rules == null ? new JSONArray() : rules);
        } catch (Throwable ignored) {
        }
        return defs;
    }

    /** Chaquopy 的 dict 返回值要经 json.dumps 才能变成 Java 能解析的 JSON 文本。 */
    private JSONObject callPythonSyncDefs(String function, String... args) {
        if (!pyReady || py == null) return null;
        try {
            PyObject result = py.getModule("vsp").callAttr(function, (Object[]) args);
            String json = py.getModule("json").callAttr("dumps", result).toString();
            return new JSONObject(json);
        } catch (Throwable t) {
            Log.w("VSP", "同步自动化定义失败 " + function, t);
            return null;
        }
    }

    private boolean applySyncDefsToMergedLocked(JSONObject merged, JSONObject local,
                                                JSONObject remote) {
        if (merged == null) return false;
        try {
            JSONObject mergedDefs = callPythonSyncDefs("sync_defs_merge",
                    syncDefsJsonOf(local).toString(), syncDefsJsonOf(remote).toString());
            if (mergedDefs == null) return false;
            JSONObject applied = callPythonSyncDefs("sync_defs_apply", mergedDefs.toString());
            if (applied == null) return false;
            putMergedSyncDefinitions(merged, applied);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean applySyncDefsFromMergedLocked(JSONObject merged) {
        if (merged == null) return false;
        JSONObject applied = callPythonSyncDefs("sync_defs_apply", syncDefsJsonOf(merged).toString());
        if (applied == null) return false;
        putMergedSyncDefinitions(merged, applied);
        return true;
    }

    private static void putMergedSyncDefinitions(JSONObject merged, JSONObject defs) {
        if (merged == null || defs == null) return;
        try {
            merged.put("subscriptions", mergeSyncSubscriptions(
                    defs.optJSONArray("subscriptions"), null));
            merged.put("schedules", mergeSyncSchedules(
                    defs.optJSONArray("schedules"), null));
            merged.put("rules", mergeSyncRules(defs.optJSONArray("rules"), null));
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject findRecentProgressInfo(JSONArray recent, String key) {
        if (recent == null || key == null) return null;
        for (int i = 0; i < recent.length(); i++) {
            JSONObject o = recent.optJSONObject(i);
            if (o != null && key.equals(o.optString("key", "").trim())) return o;
        }
        return null;
    }

    private JSONArray buildSyncProgressLocked() {
        if (playbackPrefs == null) return new JSONArray();
        JSONArray meta = loadProgressMeta();
        JSONArray recent = loadRecentPlayed();
        JSONArray items = new JSONArray();
        Set<String> seenKeys = new HashSet<>();
        for (int i = 0; i < meta.length(); i++) {
            JSONObject o = meta.optJSONObject(i);
            if (o == null) continue;
            String key = o.optString("key", "").trim();
            if (key.isEmpty()) continue;
            long pos = playbackPrefs.getLong("pos_" + hashKey(key), 0L);
            if (pos <= 0) continue;
            seenKeys.add(key);
            JSONObject recentItem = findRecentProgressInfo(recent, key);
            String title = syncJsonString(o, "title", "").trim();
            if (title.isEmpty() && recentItem != null) {
                title = recentItem.optString("title", "").trim();
            }
            if (title.isEmpty()) title = new File(key).getName();
            long dur = Math.max(0L, syncJsonLong(o, "durationMs", 0L));
            if (dur <= 0 && recentItem != null) {
                dur = Math.max(0L, recentItem.optLong("dur", 0L));
            }
            try {
                items.put(new JSONObject()
                        .put("key", key)
                        .put("positionMs", pos)
                        .put("durationMs", dur)
                        .put("title", syncTruncate(title, 200))
                        .put("updatedAt", Math.max(0L, syncJsonLong(o, "updatedAt", 0L))));
            } catch (Throwable ignored) {
            }
        }
        // 旧版本只写过 pos_ 与最近播放、没有元数据：从最近播放补一份，升级后首次同步不丢进度。
        for (int i = 0; i < recent.length(); i++) {
            JSONObject r = recent.optJSONObject(i);
            if (r == null) continue;
            String key = r.optString("key", "").trim();
            if (key.isEmpty() || seenKeys.contains(key)) continue;
            long pos = playbackPrefs.getLong("pos_" + hashKey(key), 0L);
            if (pos <= 0) continue;
            String title = r.optString("title", "").trim();
            if (title.isEmpty()) title = new File(key).getName();
            try {
                items.put(new JSONObject()
                        .put("key", key)
                        .put("positionMs", pos)
                        .put("durationMs", Math.max(0L, r.optLong("dur", 0L)))
                        .put("title", syncTruncate(title, 200))
                        .put("updatedAt", Math.max(0L, r.optLong("time", 0L))));
            } catch (Throwable ignored) {
            }
        }
        return mergeSyncProgress(items, null);
    }

    /** 应用合并后的进度集合：整表替换位置与元数据，并同步最近播放的进度显示。 */
    private void applySyncProgressLocked(JSONArray raw) {
        if (playbackPrefs == null) return;
        JSONArray normalized = mergeSyncProgress(raw, null);
        try {
            Map<String, JSONObject> byKey = new HashMap<>();
            for (int i = 0; i < normalized.length(); i++) {
                JSONObject o = normalized.optJSONObject(i);
                if (o != null) byKey.put(o.optString("key", ""), o);
            }
            SharedPreferences.Editor editor = playbackPrefs.edit();
            for (String k : new ArrayList<>(playbackPrefs.getAll().keySet())) {
                if (k.startsWith("pos_")) editor.remove(k);
            }
            JSONArray meta = new JSONArray();
            for (int i = 0; i < normalized.length(); i++) {
                JSONObject o = normalized.optJSONObject(i);
                if (o == null) continue;
                String key = o.optString("key", "").trim();
                if (key.isEmpty()) continue;
                long pos = Math.max(0L, o.optLong("positionMs", 0L));
                if (pos > 0) editor.putLong("pos_" + hashKey(key), pos);
                meta.put(new JSONObject()
                        .put("key", key)
                        .put("title", o.optString("title", ""))
                        .put("positionMs", pos)
                        .put("durationMs", Math.max(0L, o.optLong("durationMs", 0L)))
                        .put("updatedAt", Math.max(0L, o.optLong("updatedAt", 0L))));
            }
            editor.putString("progress_meta", meta.toString()).apply();

            JSONArray recent = loadRecentPlayed();
            for (int i = 0; i < recent.length(); i++) {
                JSONObject r = recent.optJSONObject(i);
                if (r == null) continue;
                String key = r.optString("key", "").trim();
                JSONObject p = byKey.get(key);
                if (p == null) {
                    r.put("pos", 0);
                } else {
                    r.put("pos", Math.max(0L, p.optLong("positionMs", 0L)));
                    long dur = Math.max(0L, p.optLong("durationMs", 0L));
                    if (dur > 0) r.put("dur", dur);
                }
            }
            playbackPrefs.edit().putString("recent", recent.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 调用方持有 syncLock。 */
    private JSONObject buildSyncSnapshotLocked() throws Exception {
        JSONArray arr = readHistoryLocked();
        JSONArray sorted = mergeHistoryArrays(arr, null);
        SyncSettingsValues settings = currentLocalSyncSettings();
        JSONObject defs = callPythonSyncDefs("sync_defs_export");
        return new JSONObject()
                .put("history", sorted)
                .put("settings", syncSettingsToJson(settings))
                .put("settingsUpdatedAt", syncPrefs == null ? 0L
                        : Math.max(0L, syncPrefs.getLong("settings_updated_at", 0L)))
                .put("settingsHash", safeSettingsHash(settings))
                .put("subscriptions", mergeSyncSubscriptions(
                        defs == null ? null : defs.optJSONArray("subscriptions"), null))
                .put("schedules", mergeSyncSchedules(
                        defs == null ? null : defs.optJSONArray("schedules"), null))
                .put("rules", mergeSyncRules(
                        defs == null ? null : defs.optJSONArray("rules"), null))
                .put("progress", buildSyncProgressLocked());
    }

    /** 调用方持有 syncLock：把合并结果落盘为本地状态（不推进本机设置时间戳）。 */
    private void applyMergedSnapshotLocked(JSONObject merged) {
        if (merged == null) return;
        try {
            JSONArray hist = merged.optJSONArray("history");
            if (hist == null) hist = new JSONArray();
            if (historyPrefs != null)
                historyPrefs.edit().putString("items", hist.toString()).putBoolean("seeded", true).apply();
            rebuildRecentFromHistoryLocked(hist);

            SyncSettingsValues s = readSyncSettings(merged.optJSONObject("settings"));
            if (prefs != null) {
                prefs.edit()
                        .putBoolean("dark_mode", "dark".equals(s.theme))
                        .putString("accent_theme", s.accent)
                        .putBoolean(KEY_AUTO_SUBTITLE, s.autoSubtitles)
                        .putString("name_template", s.nameTemplate)
                        .putInt("parse_ttl", s.parseTtlSeconds)
                        .putInt("subtitle_delay_ms", s.subtitleDelayMs)
                        .putFloat("subtitle_font_scale", s.subtitleFontScalePct / 100f)
                        .putBoolean("subtitle_stroke", s.subtitleStroke)
                        .putBoolean("subtitle_bg", s.subtitleBg)
                        .putInt("subtitle_bottom_pct", s.subtitleBottomPct)
                        .apply();
            }
            if (playbackPrefs != null) {
                playbackPrefs.edit().putInt("queue_mode", s.queueMode).apply();
            }
            darkMode = "dark".equals(s.theme);
            pinkTheme = "pink".equals(s.accent);
            subtitleDelayMs = s.subtitleDelayMs;
            subtitleFontScale = s.subtitleFontScalePct / 100f;
            subtitleStroke = s.subtitleStroke;
            subtitleBg = s.subtitleBg;
            subtitleBottomPct = s.subtitleBottomPct;
            queueMode = s.queueMode;

            String hash = merged.optString("settingsHash", "");
            if (hash == null || hash.isEmpty()) hash = safeSettingsHash(s);
            if (syncPrefs != null) {
                syncPrefs.edit()
                        .putLong("settings_updated_at", Math.max(0L, merged.optLong("settingsUpdatedAt", 0L)))
                        .putString("settings_hash", hash)
                        .apply();
            }
            applyParseTtlToPython(s.parseTtlSeconds);
            applySyncProgressLocked(merged.optJSONArray("progress"));
        } catch (Throwable ignored) { }
    }

    private void rebuildRecentFromHistoryLocked(JSONArray hist) {
        if (recentPrefs == null) return;
        try {
            java.util.Map<String, JSONObject> old = new java.util.HashMap<>();
            JSONArray oldRecent = getRecent();
            for (int i = 0; i < oldRecent.length(); i++) {
                JSONObject o = oldRecent.optJSONObject(i);
                if (o == null) continue;
                old.put(o.optString("url", "").toLowerCase(java.util.Locale.ROOT), o);
            }
            JSONArray out = new JSONArray();
            for (int i = 0; i < hist.length() && out.length() < RECENT_MAX; i++) {
                JSONObject o = hist.optJSONObject(i);
                if (o == null) continue;
                String url = o.optString("url", "").trim();
                if (url.isEmpty()) continue;
                JSONObject oldItem = old.get(url.toLowerCase(java.util.Locale.ROOT));
                String title = o.optString("title", "");
                if (title.isEmpty() && oldItem != null) title = oldItem.optString("title", "");
                String thumb = oldItem == null ? "" : oldItem.optString("thumb", "");
                out.put(new JSONObject().put("url", url).put("title", title).put("thumb", thumb));
            }
            recentPrefs.edit().putString("items", out.toString()).apply();
        } catch (Throwable ignored) { }
    }

    /** 在 UI 线程把同步后的主题 / 字幕 / 队列 / 列表刷新到界面。 */
    private void applyMergedSnapshotUi(JSONObject merged) {
        if (merged == null) return;
        try {
            SyncSettingsValues s = readSyncSettings(merged.optJSONObject("settings"));
            darkMode = "dark".equals(s.theme);
            pinkTheme = "pink".equals(s.accent);
            subtitleDelayMs = s.subtitleDelayMs;
            subtitleFontScale = s.subtitleFontScalePct / 100f;
            subtitleStroke = s.subtitleStroke;
            subtitleBg = s.subtitleBg;
            subtitleBottomPct = s.subtitleBottomPct;
            queueMode = s.queueMode;
            P = darkMode ? Palette.dark(pinkTheme) : Palette.light(pinkTheme);
            applyTheme();
            updateAccentLabel();
            refreshLocalFilterColors();
            applySubtitleStyle();
            updateSubtitleText(currentPlaybackPosition());
            syncPlaybackService();
            if (currentPage == PAGE_LOCAL) renderRecentPlayedRow();
            if (currentPage == PAGE_AUTOMATION) refreshAutomation();
        } catch (Throwable ignored) { }
    }

    /** LanCore 服务端 /sync 回调（HTTP 工作线程）：合并、落盘并返回合并后的快照 JSON。 */
    private String handleIncomingSync(String snapshotJson) {
        if (snapshotJson == null) return null;
        synchronized (syncLock) {
            if (!lanSyncEnabled) return null;
            try {
                JSONObject remote = new JSONObject(snapshotJson);
                JSONObject local = buildSyncSnapshotLocked();
                JSONObject merged = mergeSyncSnapshots(local, remote);
                applySyncDefsToMergedLocked(merged, local, remote);
                applyMergedSnapshotLocked(merged);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    applyMergedSnapshotUi(merged);
                });
                return merged.toString();
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** 主动同步：手动触发显示结果提示；连接建立后自动触发只更新状态。 */
    private void syncLanNow(final boolean manual) {
        final LanCore core = lan;
        final LanCore.Device peer = core == null ? null : core.getConnectedDevice();
        if (core == null || peer == null) {
            if (manual) showLanToast("请先连接设备");
            return;
        }
        if (!lanSyncEnabled) {
            if (manual) showLanToast("同步已关闭，可在连接设置中开启");
            return;
        }
        if ("web".equalsIgnoreCase(peer.kind)) {
            if (manual) showLanToast("网页端会主动发起同步");
            return;
        }
        if (lanSyncing) {
            if (manual) showLanToast("正在同步，请稍候…");
            return;
        }
        lanSyncing = true;
        final int gen = ++lanSyncGeneration;
        if (manual && lanStatusText != null) {
            lanStatusText.setVisibility(View.VISIBLE);
            lanStatusText.setText("正在同步历史、设置与自动化…");
        }
        new Thread(() -> {
            String localJson = null;
            try {
                synchronized (syncLock) { localJson = buildSyncSnapshotLocked().toString(); }
            } catch (Throwable ignored) { }
            final String res = localJson == null ? null : core.requestSync(peer, localJson);
            JSONObject merged = null;
            if (res != null) {
                try {
                    synchronized (syncLock) {
                        JSONObject parsed = new JSONObject(res);
                        merged = mergeSyncSnapshots(parsed, parsed);
                        applySyncDefsFromMergedLocked(merged);
                        applyMergedSnapshotLocked(merged);
                    }
                } catch (Throwable ignored) { merged = null; }
            }
            final JSONObject mergedFinal = merged;
            ui.post(() -> {
                if (gen != lanSyncGeneration) return;
                lanSyncing = false;
                if (isFinishing() || isDestroyed()) return;
                if (mergedFinal == null) {
                    if (manual) showLanToast("同步失败：对方未开启同步或连接已断开");
                    if (lanStatusText != null && core.isConnectedTo(peer.id))
                        lanStatusText.setText("已连接 " + peer.name);
                    return;
                }
                applyMergedSnapshotUi(mergedFinal);
                JSONArray hist = mergedFinal.optJSONArray("history");
                int count = hist == null ? 0 : hist.length();
                int fav = 0;
                if (hist != null) {
                    for (int i = 0; i < hist.length(); i++) {
                        JSONObject o = hist.optJSONObject(i);
                        if (o != null && o.optBoolean("favorite", false)) fav++;
                    }
                }
                if (lanStatusText != null && core.isConnectedTo(peer.id)) {
                    lanStatusText.setVisibility(View.VISIBLE);
                    lanStatusText.setText("已连接 " + peer.name + " · 已同步 " + count + " 条"
                            + (fav > 0 ? " · " + fav + " 收藏" : ""));
                }
                if (manual) {
                    showLanToast("同步完成：" + count + " 条历史"
                            + (fav > 0 ? "，" + fav + " 条收藏" : ""));
                }
            });
        }, "lan-sync").start();
    }

    // ---------------- 最近解析 ----------------

    private void saveRecent(String url, String title, String thumb) {
        try {
            JSONArray arr = getRecent();
            JSONArray out = new JSONArray();
            out.put(new JSONObject().put("url", url).put("title", title).put("thumb", thumb));
            for (int i = 0; i < arr.length() && out.length() < RECENT_MAX; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !url.equals(o.optString("url", ""))) out.put(o);
            }
            recentPrefs.edit().putString("items", out.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private JSONArray getRecent() {
        try {
            return new JSONArray(recentPrefs.getString("items", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** 弹窗标题栏图标按钮：与页面顶栏一致的触控区和无边框水波纹。 */
    private ImageButton historyIconButton(int icon, int tint, String desc) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(icon);
        b.setColorFilter(tint);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        b.setContentDescription(desc);
        android.util.TypedValue tv = new android.util.TypedValue();
        if (getTheme().resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, tv, true)) {
            b.setBackgroundResource(tv.resourceId);
        }
        LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(dp(38), dp(38));
        lp.setMarginStart(dp(4));
        b.setLayoutParams(lp);
        return b;
    }

    private void showHistory() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(P.card);
        box.setPadding(dp(18), dp(14), dp(14), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("解析历史");
        title.setTextColor(P.text);
        title.setTextSize(16);
        title.setTypeface(null, Typeface.BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageButton clear = historyIconButton(R.drawable.ic_delete, P.danger, "清空解析历史");
        head.addView(clear);
        ImageButton close = historyIconButton(R.drawable.ic_close, P.dim, "关闭");
        head.addView(close);
        box.addView(head);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        JSONArray arr;
        synchronized (syncLock) { arr = readHistoryLocked(); }
        final java.util.Map<String, String> thumbByUrl = new java.util.HashMap<>();
        JSONArray recent = getRecent();
        for (int i = 0; i < recent.length(); i++) {
            JSONObject o = recent.optJSONObject(i);
            if (o == null) continue;
            String u = o.optString("url", "").trim().toLowerCase(java.util.Locale.ROOT);
            String th = o.optString("thumb", "");
            if (!u.isEmpty() && !th.isEmpty()) thumbByUrl.put(u, th);
        }
        if (arr.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("暂无解析记录");
            empty.setTextColor(P.dim);
            empty.setTextSize(13);
            empty.setGravity(android.view.Gravity.CENTER);
            empty.setPadding(0, dp(36), 0, dp(36));
            list.addView(empty);
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            final String u = o.optString("url", "");
            String label = o.optString("title", "").trim();
            if (label.isEmpty()) label = u;

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            roundBg(iv, P.divider, 8, false);
            row.addView(iv, new LinearLayout.LayoutParams(dp(50), dp(50)));
            loadThumb(iv, thumbByUrl.getOrDefault(
                    u.toLowerCase(java.util.Locale.ROOT), ""));

            LinearLayout txt = new LinearLayout(this);
            txt.setOrientation(LinearLayout.VERTICAL);
            txt.setPadding(dp(12), 0, 0, 0);
            TextView t = new TextView(this);
            t.setText(label);
            t.setTextColor(P.text);
            t.setTextSize(13);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            txt.addView(t);
            TextView s = new TextView(this);
            s.setText(u);
            s.setTextColor(P.dim);
            s.setTextSize(11);
            s.setSingleLine(true);
            s.setEllipsize(android.text.TextUtils.TruncateAt.END);
            txt.addView(s);
            row.addView(txt, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            final TextView star = new TextView(this);
            final boolean[] fav = {o.optBoolean("favorite", false)};
            star.setText(fav[0] ? "★" : "☆");
            star.setTextSize(20);
            star.setTextColor(fav[0] ? P.accentInk : P.dim);
            star.setGravity(android.view.Gravity.CENTER);
            star.setPadding(dp(8), dp(8), dp(8), dp(8));
            star.setContentDescription(fav[0] ? "取消收藏" : "收藏");
            star.setOnClickListener(v -> {
                fav[0] = toggleHistoryFavorite(u);
                star.setText(fav[0] ? "★" : "☆");
                star.setTextColor(fav[0] ? P.accentInk : P.dim);
                star.setContentDescription(fav[0] ? "取消收藏" : "收藏");
            });
            row.addView(star, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setOnClickListener(v -> {
                urlInput.setText(u);
                switchPage(PAGE_HOME);
                if (historyDialog != null) historyDialog.dismiss();
                doParse();
            });
            list.addView(row);
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));

        historyDialog = dialogBuilder().setView(box).create();
        clear.setOnClickListener(v -> {
            clearAllHistory();
            historyDialog.dismiss();
            Toast.makeText(this, "已清空解析历史", Toast.LENGTH_SHORT).show();
        });
        close.setOnClickListener(v -> historyDialog.dismiss());
        historyDialog.show();
        styleDialogPanel(historyDialog);
    }

    // ---------------- 解析 / 下载 / 预览 ----------------

    private void setParsing(boolean on) {
        btnParse.setEnabled(!on);
        btnParse.setText(on ? "" : "解析");
        parseProgress.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** 清空解析：输入框、结果卡、格式列表、播放器和本地缓存一起复位 */
    private void clearParseAll() {
        parseGeneration++;              // 让在途解析的结果作废
        batchCancel = true;
        batchParsing = false;
        setParsing(false);
        if (parseBatchStatus != null) parseBatchStatus.setVisibility(View.GONE);
        parsedData = null;
        currentUrl = "";
        currentThumb = "";
        pendingReparse = false;
        urlInput.setText("");
        errorText.setVisibility(View.GONE);
        resultMeta.setVisibility(View.GONE);
        formatHeader.setVisibility(View.GONE);
        tabs.setVisibility(View.GONE);
        refreshParseActions(null);
        formatHint.setVisibility(View.GONE);
        formatMore.setVisibility(View.GONE);
        if (formatAdapter != null && !formatAdapter.data.isEmpty()) {
            formatAdapter.data.clear();
            formatAdapter.notifyDataSetChanged();
        }
        // 预览中的视频一起关掉，否则清空了画面还在后台播
        if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
            stopPlayer();
            playerPanel.setVisibility(View.GONE);
        }
        try {
            File f = lastParseFile();
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
        dismissKeyboard();
        Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
    }

    /**
     * 从任意粘贴内容里取出第一个链接。
     * 抖音 / 小红书分享出来的是「文案 + 短链 + 复制提示」，直接当 URL 解析必然失败。
     */
    private String extractUrl(String raw) {
        if (raw == null) return "";
        String text = raw.trim();
        if (text.isEmpty()) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("https?://[^\\s\\u4e00-\\u9fa5，。！？、；：“”‘’（）【】]+",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(text);
        if (m.find()) return m.group();
        // 没有协议头时，取第一段像域名的内容
        java.util.regex.Matcher m2 = java.util.regex.Pattern
                .compile("(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(?:/[^\\s\\u4e00-\\u9fa5，。！？、；：]*)?")
                .matcher(text);
        if (m2.find()) return m2.group();
        return text.split("\\s+")[0];
    }

    private void doParse() {
        // 批量解析期间同一个按钮被复用成「取消」：只停止后续链接，
        // 正在执行的 Python 调用会自然结束，避免强行中断引擎留下半截状态。
        if (batchParsing) {
            batchCancel = true;
            if (parseBatchStatus != null) parseBatchStatus.setText("正在取消，当前链接结束后停止…");
            return;
        }
        if (parseBatchStatus != null) parseBatchStatus.setVisibility(View.GONE);
        List<String> batch = collectHttpUrls(urlInput.getText().toString());
        if (batch.size() > 1) {
            confirmBatchParse(batch);
            return;
        }
        String u = extractUrl(urlInput.getText().toString());
        if (u.isEmpty()) {
            Toast.makeText(this, "先粘贴一个链接", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!u.startsWith("http")) u = "https://" + u;
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        currentUrl = u;
        urlInput.setText(u);
        errorText.setVisibility(View.GONE);
        setParsing(true);

        final String target = u;
        final int token = ++parseGeneration;
        // 解析可能卡在站点风控/网络重试上；90 秒后无条件收起转圈并给出可重试的提示。
        ui.postDelayed(() -> {
            if (token != parseGeneration) return;
            parseGeneration++;
            setParsing(false);
            errorText.setText("解析超时，请检查网络后点「解析」重试");
            errorText.setVisibility(View.VISIBLE);
        }, PARSE_TIMEOUT_MS);
        new Thread(() -> {
            try {
                String result = py.getModule("vsp").callAttr("parse", target).toString();
                JSONObject data = parseResultJson(result, target, token);
                ui.post(() -> {
                    if (token != parseGeneration) return;
                    parseGeneration++;
                    setParsing(false);
                    parsedData = data;
                    currentThumb = data.optString("thumbnail", "");
                    resultMeta.setVisibility(View.VISIBLE);
                    formatHeader.setVisibility(View.VISIBLE);
                    tabs.setVisibility(View.VISIBLE);
                    refreshParseActions(data);
                    formatExpanded = false;
                    resultTitle.setText(data.optString("title", ""));
                    resultUploader.setText(data.optString("uploader", ""));
                    loadThumb(resultThumb, currentThumb);
                    saveRecent(target, data.optString("title", ""), currentThumb);
                    recordHistory(target, data.optString("title", ""),
                            data.optString("uploader", ""), data.optString("source", ""));
                    // 优先停在有内容的分类上，避免「没有视频」的空列表
                    int v = data.optJSONArray("videos") == null ? 0 : data.optJSONArray("videos").length();
                    int a = data.optJSONArray("audios") == null ? 0 : data.optJSONArray("audios").length();
                    int i = data.optJSONArray("images") == null ? 0 : data.optJSONArray("images").length();
                    if (v == 0 && a > 0) currentTab = "audios";
                    else if (v == 0 && a == 0 && i > 0) currentTab = "images";
                    else currentTab = "videos";
                    refreshFormatTabColors();
                    showFormatsFromCache();
                    saveLastParse(target, data);
                    Toast.makeText(this, "解析成功 · 视频 " + v + " / 音频 " + a + " / 图片 " + i,
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (token != parseGeneration) return;
                    parseGeneration++;
                    setParsing(false);
                    errorText.setText("解析失败：" + friendlyError(e));
                    errorText.setVisibility(View.VISIBLE);
                });
            }
        }).start();
    }

    private List<String> collectHttpUrls(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("https?://[^\\s\\u4e00-\\u9fa5，。！？、；：“”‘’（）【】]+",
                        java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(raw);
        while (m.find()) {
            String u = m.group();
            if (!out.contains(u)) out.add(u);
        }
        return out;
    }

    private void confirmBatchParse(final List<String> urls) {
        final List<String> targets = urls.size() > 12
                ? new ArrayList<>(urls.subList(0, 12)) : urls;
        dialogBuilder()
                .setTitle("批量解析")
                .setMessage("检测到 " + urls.size() + " 条链接"
                        + (targets.size() < urls.size() ? "，本次先处理前 " + targets.size() + " 条" : "")
                        + "。\n\n将逐条解析并下载：视频/音频取最佳画质，图集保存全部图片。")
                .setPositiveButton("开始", (d, w) -> runBatchParse(targets))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 一个链接可能产出多条任务：视频/音频取第一条，图集保存所有图片。 */
    private List<JSONObject> batchFormats(JSONObject data) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray videos = data.optJSONArray("videos");
        JSONArray audios = data.optJSONArray("audios");
        JSONArray images = data.optJSONArray("images");
        if (videos != null && videos.length() > 0) {
            JSONObject o = videos.optJSONObject(0);
            if (o != null) out.add(o);
            return out;
        }
        if (audios != null && audios.length() > 0) {
            JSONObject o = audios.optJSONObject(0);
            if (o != null) out.add(o);
            return out;
        }
        if (images != null) {
            List<JSONObject> covers = new ArrayList<>();
            for (int i = 0; i < images.length(); i++) {
                JSONObject o = images.optJSONObject(i);
                if (o == null) continue;
                String u = o.optString("url", "");
                if (!u.startsWith("http")) continue;
                if ("封面".equals(o.optString("quality", ""))) covers.add(o);
                else out.add(o);
            }
            if (out.isEmpty()) out.addAll(covers);
        }
        return out;
    }

    /** 批量解析期间用户取消：只用来跳出等待，不把当前链接算作失败。 */
    private static final class BatchCanceledException extends Exception {
        BatchCanceledException() { super("已取消"); }
    }

    /**
     * 在线程里跑一条解析，并给批量模式加 90 秒上限。
     * Python 调用本身无法中断，但批量线程可以先走开去响应「取消」，
     * 卡住的解析线程最终会随 yt-dlp 自己的超时结束，结果直接丢弃。
     */
    private String parseBatchTarget(final String target) throws Exception {
        final java.util.concurrent.atomic.AtomicReference<String> out =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Throwable> err =
                new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                out.set(py.getModule("vsp").callAttr("parse", target).toString());
            } catch (Throwable t) {
                err.set(t);
            }
        }, "vsp-batch-item");
        worker.setDaemon(true);
        worker.start();
        long deadline = System.currentTimeMillis() + PARSE_TIMEOUT_MS;
        while (worker.isAlive()) {
            worker.join(250);
            if (batchCancel) throw new BatchCanceledException();
            if (System.currentTimeMillis() > deadline) throw new Exception("解析超时");
        }
        Throwable t = err.get();
        if (t != null) {
            String msg = t.getMessage();
            throw new Exception(msg == null || msg.isEmpty() ? t.toString() : msg, t);
        }
        String json = out.get();
        if (json == null || json.isEmpty()) throw new Exception("解析没有返回结果");
        return json;
    }

    private void runBatchParse(final List<String> targets) {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        batchParsing = true;
        batchCancel = false;
        setParsing(true);
        // 批量期间按钮复用为取消：不显示转圈（否则会压住「取消」两个字），
        // 进度改由下方文字持续更新。
        if (btnParse != null) {
            btnParse.setEnabled(true);
            btnParse.setText("取消");
        }
        if (parseProgress != null) parseProgress.setVisibility(View.GONE);
        if (parseBatchStatus != null) {
            parseBatchStatus.setText("批量解析 0/" + targets.size() + " · 准备中…");
            parseBatchStatus.setVisibility(View.VISIBLE);
        }
        final int token = ++parseGeneration;
        new Thread(() -> {
            int ok = 0, failed = 0, skipped = 0;
            String firstError = "";
            for (int i = 0; i < targets.size(); i++) {
                if (batchCancel) break;
                final int current = i + 1;
                final int addedSoFar = ok;
                ui.post(() -> {
                    if (token == parseGeneration && parseBatchStatus != null) {
                        parseBatchStatus.setText("批量解析 " + current + "/" + targets.size()
                                + " · 已加入 " + addedSoFar + " 个任务");
                    }
                });
                final String target = targets.get(i);
                try {
                    String json = parseBatchTarget(target);
                    JSONObject data = new JSONObject(json);
                    String title = data.optString("title", mediaNameFromUrl(target));
                    String thumb = data.optString("thumbnail", "");
                    String id = data.optString("id", "");
                    String uploader = data.optString("uploader", "");
                    String source = data.optString("source", "");
                    List<JSONObject> formats = batchFormats(data);
                    if (formats.isEmpty()) throw new Exception("没有可下载内容");
                    for (JSONObject fmt : formats) {
                        String fid = fmt.optString("formatId", "");
                        if (fid.isEmpty()) continue;
                        if (hasActiveDownload(target, fid)) {
                            skipped++;
                            continue;
                        }
                        String t = title;
                        if (fid.startsWith("img:")) {
                            String q = fmt.optString("quality", "");
                            if (!q.isEmpty() && !"封面".equals(q)) t = title + " " + q;
                        }
                        py.getModule("vsp").callAttr("start_download", target, fid, t, thumb,
                                fmt.optBoolean("needsMerge", false), id, uploader, source,
                                nameTemplate());
                        ok++;
                        if (ok == 1) keepDownloadServiceAlive();
                    }
                } catch (BatchCanceledException ce) {
                    break;
                } catch (Exception e) {
                    failed++;
                    if (firstError.isEmpty()) firstError = friendlyError(e);
                }
            }
            final int done = ok, bad = failed, dup = skipped;
            final boolean canceled = batchCancel;
            final String why = firstError;
            ui.post(() -> {
                // 不论 UI 是否已被清空，都要把批量状态复位，否则解析按钮会一直停在「取消」。
                batchParsing = false;
                batchCancel = false;
                if (token != parseGeneration) return;
                parseGeneration++;
                setParsing(false);
                if (parseBatchStatus != null) parseBatchStatus.setVisibility(View.GONE);
                lastTasksJson = "";
                refreshTasks();
                String msg = (canceled ? "已取消批量解析" : "批量完成")
                        + "：加入 " + done + " 个任务"
                        + (dup > 0 ? "，" + dup + " 个已在队列" : "")
                        + (bad > 0 ? "，" + bad + " 条失败" : "");
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                if (bad > 0 && !canceled) {
                    errorText.setText("部分链接失败：" + why);
                    errorText.setVisibility(View.VISIBLE);
                }
            });
        }, "vsp-batch-parse").start();
    }

    /**
     * 引擎返回的是 json.dumps 的字符串。网络抖动/风控时可能拿到空串或被截断的结果，
     * 直接 new JSONObject 会抛「End of input at character …」这种用户看不懂的英文。
     * 这里先做一次结构检查，失败就立刻重解析一次，仍不行再抛可读原因。
     */
    private JSONObject parseResultJson(String result, String target, int token) throws Exception {
        String text = result == null ? "" : result.trim();
        // 引擎偶发返回空串时最多重试一次；多次串联调用会让转圈几分钟不结束。
        if ((text.isEmpty() || !text.startsWith("{")) && token == parseGeneration) {
            text = py.getModule("vsp").callAttr("parse", target).toString().trim();
        }
        try {
            return new JSONObject(text);
        } catch (Exception first) {
            if (token != parseGeneration) throw new Exception("已取消", first);
            throw new Exception("解析结果不完整，请重试");
        }
    }

    /** Chaquopy 把 Python 异常包了一层，取最后一段真正的原因给用户看 */
    private String friendlyError(Exception e) {
        String msg = e.getMessage() == null ? e.toString() : e.getMessage();
        int idx = msg.lastIndexOf("Exception: ");
        if (idx >= 0) msg = msg.substring(idx + 11);
        // org.json / Python 的原始报错对用户没意义，翻译成能据此操作的说法
        if (msg.contains("End of input") || msg.contains("Unterminated")
                || msg.contains("Expecting value") || msg.contains("Expecting ','")
                || msg.contains("Unterminated string")) {
            msg = "接口返回的不是有效 JSON（多为风控或网络拦截），重试一下";
        }
        if (msg.length() > 220) msg = msg.substring(0, 220) + "…";
        return msg.trim();
    }

    /** 是否已经有同 URL+formatId 的任务正在下载；只看任务表，简单且无竞态问题 */
    private boolean hasActiveDownload(String url, String formatId) {
        if (url == null || url.isEmpty() || formatId == null || formatId.isEmpty()) return false;
        try {
            // get_tasks 不返回 url/formatId，旧实现拿两个空字符串比对，
            // 重复检测实际上从来没生效过；改由引擎在锁内直接判断。
            String hit = py.getModule("vsp")
                    .callAttr("has_active_download", url, formatId).toString();
            return "1".equals(hit) || "true".equalsIgnoreCase(hit);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void showFormatsFromCache() {
        if (parsedData == null) return;
        JSONArray arr = parsedData.optJSONArray(currentTab);
        if (arr == null) arr = new JSONArray();
        List<JSONObject> items = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) items.add(o);
        }
        currentFormats = items;
        // 多播放器文章页返回的是「第 1 段…第 N 段」，它们是并列的视频而不是同一视频的清晰度。
        // 这类结果必须全部展开，否则用户会以为只解析出了前几段。
        boolean multiClip = false;
        if ("videos".equals(currentTab)) {
            for (JSONObject o : items) {
                String q = o.optString("quality", "");
                if (q.contains("第") && q.contains("段")) { multiClip = true; break; }
            }
        }
        if (multiClip) formatExpanded = true;
        // 默认只展示第一条推荐格式，避免一屏堆满清晰度；点「查看全部」再展开。
        List<JSONObject> shown = items;
        if (!formatExpanded && items.size() > 1) {
            shown = new ArrayList<>();
            shown.add(items.get(0));
        }
        if (formatAdapter != null) {
            syncList(formatAdapter.data, shown);
            formatAdapter.notifyDataSetChanged();
        }
        if (formatHint != null) {
            if (multiClip) {
                // 明确告诉用户这是 N 段并列视频，而不是只解析出了列表里的前几条。
                formatHint.setVisibility(View.VISIBLE);
                formatHint.setText("共 " + items.size() + " 段视频，已全部列出");
            } else {
                formatHint.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                if (items.isEmpty()) formatHint.setText("这个分类下暂无可用格式");
            }
        }
        if (formatMore != null) {
            // 分段视频不提供「收起」：收起会把其余视频藏起来，正是之前的数量错觉来源。
            if (items.size() <= 1 || multiClip) {
                formatMore.setVisibility(View.GONE);
            } else {
                formatMore.setVisibility(View.VISIBLE);
                formatMore.setText(formatExpanded
                        ? "收起格式列表" : "查看全部 " + items.size() + " 个格式 ›");
            }
        }
        // RecyclerView 在 ScrollView 里测量高度时只会拿到剩余的可视高度，
        // 展开后第 7 条以后的 item 会被裁掉。这里按完整内容高度重新量一次。
        if (formatList != null) {
            formatList.setNestedScrollingEnabled(false);
            formatList.post(this::resizeFormatList);
        }
        if (saveAllImages != null) {
            boolean gallery = "images".equals(currentTab) && items.size() > 1;
            saveAllImages.setVisibility(gallery ? View.VISIBLE : View.GONE);
        }
        refreshFormatTabColors();
    }

    /**
     * ScrollView 给 RecyclerView 的可用高度只有当前屏幕剩余空间，
     * 直接 wrap_content 会把展开后的第 7 条以后裁掉。按不受限高度量一次，
     * 把完整高度写回 LayoutParams，让外层 ScrollView 负责滚动。
     */
    private void resizeFormatList() {
        if (formatList == null || formatAdapter == null) return;
        ViewGroup.LayoutParams lp = formatList.getLayoutParams();
        if (lp == null) return;
        if (!formatExpanded || formatAdapter.data.isEmpty()) {
            if (lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                formatList.setLayoutParams(lp);
            }
            return;
        }
        int width = formatList.getWidth();
        if (width <= 0) {
            width = getResources().getDisplayMetrics().widthPixels - dp(24);
        }
        int widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        formatList.measure(widthSpec, heightSpec);
        int fullHeight = formatList.getMeasuredHeight();
        if (fullHeight > 0 && lp.height != fullHeight) {
            lp.height = fullHeight;
            formatList.setLayoutParams(lp);
        }
    }

    /** 仅音频：不下载画面，交给引擎的 audio: 前缀走 bestaudio。 */
    private void enqueueAudioOnly() {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = currentUrl;
        final String baseTitle = resultTitle.getText().toString();
        final String thumb = currentThumb;
        final JSONObject data = parsedData;
        new Thread(() -> {
            boolean added = false;
            String why = "";
            try {
                JSONObject fmt = new JSONObject();
                fmt.put("formatId", "audio:best");
                String title = (baseTitle == null || baseTitle.trim().isEmpty() ? "音频" : baseTitle) + " 音频";
                added = enqueueDownload(pageUrl, title, thumb, fmt, data);
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final boolean ok = added;
            final String error = why;
            ui.post(() -> {
                lastTasksJson = "";
                refreshTasks();
                if (ok) {
                    Toast.makeText(this, "已加入音频下载 · 我的 → 下载队列", Toast.LENGTH_SHORT).show();
                } else if (!error.isEmpty()) {
                    Toast.makeText(this, "加入失败：" + error, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "这条音频已在下载队列中", Toast.LENGTH_SHORT).show();
                }
            });
        }, "vsp-audio-dl").start();
    }

    /** 合集：打开合集浏览器（频道信息 / 搜索 / 排序 / 分页 / 多选），勾选后加入下载队列。 */
    private void confirmPlaylistDownload() {
        showPlaylistBrowser(false);
    }

    private void startPlaylistItemsDownload(final JSONArray items) {
        final String itemsJson = items.toString();
        new Thread(() -> {
            int added = 0, total = 0, skipped = 0, failed = 0;
            String why = "";
            try {
                String raw = py.getModule("vsp")
                        .callAttr("start_playlist_items_download", itemsJson, "", false).toString();
                JSONObject o = new JSONObject(raw);
                added = o.optInt("count", 0);
                total = o.optInt("total", 0);
                skipped = o.optInt("skipped", 0);
                failed = o.optInt("failed", 0);
                why = o.optString("error", "");
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final int n = added, all = total, skip = skipped, bad = failed;
            final String error = why;
            ui.post(() -> {
                lastTasksJson = "";
                refreshTasks();
                if (n == 0 && all > 0) {
                    Toast.makeText(this, "没有加入新条目" + (skip > 0 ? "（" + skip + " 个已在队列）" : "")
                            + (bad > 0 ? "，失败 " + bad : ""), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "已加入 " + n + "/" + all + " 个合集条目"
                            + (skip > 0 ? "，" + skip + " 个已在队列" : "")
                            + (bad > 0 ? "，" + bad + " 个失败" : "")
                            + " · 我的 → 下载队列", Toast.LENGTH_LONG).show();
                }
                if (!error.isEmpty()) {
                    errorText.setText("部分合集条目加入失败：" + error);
                    errorText.setVisibility(View.VISIBLE);
                }
            });
        }, "vsp-playlist-dl").start();
    }

    /** HLS 直播录制：任务进入下载队列，取消时引擎会收尾保存已录内容。 */
    private void startLiveRecord() {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = currentUrl;
        final String title = resultTitle.getText().toString();
        if (pageUrl == null || pageUrl.trim().isEmpty()) {
            Toast.makeText(this, "请先解析直播链接", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在连接直播…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String why = "";
            try {
                py.getModule("vsp").callAttr("start_record", pageUrl, title, "", 0);
                keepDownloadServiceAlive();
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final String error = why;
            ui.post(() -> {
                lastTasksJson = "";
                refreshTasks();
                if (error.isEmpty()) {
                    Toast.makeText(this, "正在录制 · 我的 → 下载队列可停止", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "录制失败：" + error, Toast.LENGTH_LONG).show();
                }
            });
        }, "vsp-record").start();
    }

    /** B 站弹幕转 ASS：与下载目录里的视频同名，播放时自动作为字幕加载。 */
    private void downloadDanmaku() {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = currentUrl;
        final String title = resultTitle.getText().toString();
        final String tpl = nameTemplate();
        final String quality = primaryQuality();
        final String uploader = parsedData.optString("uploader", "");
        final String mediaId = parsedData.optString("id", "");
        final String source = parsedData.optString("source", "bilibili");
        Toast.makeText(this, "正在下载弹幕…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String name = "";
            int count = 0;
            String why = "";
            try {
                String raw = py.getModule("vsp")
                        .callAttr("download_danmaku", pageUrl, title, "", tpl, quality,
                                uploader, mediaId, source).toString();
                JSONObject o = new JSONObject(raw);
                name = o.optString("name", "");
                count = o.optInt("count", 0);
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final String file = name;
            final int n = count;
            final String error = why;
            ui.post(() -> {
                if (!file.isEmpty()) {
                    Toast.makeText(this, "弹幕已保存：" + file + "（" + n + " 条）", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "弹幕下载失败：" + error, Toast.LENGTH_LONG).show();
                }
            });
        }, "vsp-danmaku").start();
    }

    private boolean autoSubtitleEnabled() {
        return prefs == null || prefs.getBoolean(KEY_AUTO_SUBTITLE, true);
    }

    /** 按常见语言优先级选一个字幕条目下标；无条目返回 -1。 */
    private static int preferredSubtitleIndex(JSONArray subs) {
        if (subs == null || subs.length() == 0) return -1;
        String[] prefs = {"zh-hans", "zh-cn", "zh", "ai-zh", "zh-hant", "en", "en-us", "en-gb"};
        for (String pref : prefs) {
            for (int i = 0; i < subs.length(); i++) {
                JSONObject o = subs.optJSONObject(i);
                String code = o == null ? "" : o.optString("code", "").toLowerCase(Locale.ROOT);
                if (code.equals(pref) || (pref.length() <= 5 && code.startsWith(pref))) return i;
            }
        }
        return 0;
    }

    private String preferredSubtitleCode(JSONObject data) {
        if (data == null) return "";
        JSONArray subs = data.optJSONArray("subtitles");
        int idx = preferredSubtitleIndex(subs);
        if (idx < 0) return "";
        JSONObject o = subs.optJSONObject(idx);
        return o == null ? "" : o.optString("code", "");
    }

    /** 在线字幕：列出站点可用语言，可多选下载，并可开关「下载视频时自动保存首选字幕」。 */
    private void downloadSubtitles() {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        JSONArray subs = parsedData.optJSONArray("subtitles");
        final List<String> labels = new ArrayList<>();
        final List<String> codes = new ArrayList<>();
        int total = subs == null ? 0 : subs.length();
        for (int i = 0; i < total; i++) {
            JSONObject o = subs.optJSONObject(i);
            if (o == null) continue;
            String code = o.optString("code", "").trim();
            if (code.isEmpty()) continue;
            String name = o.optString("name", code).trim();
            if (o.optBoolean("auto", false)) name = name + "（自动生成）";
            labels.add(name + " · " + code);
            codes.add(code);
        }
        final boolean[] checked;
        if (labels.isEmpty()) {
            labels.add("自动选择（优先中文）");
            codes.add("");
            checked = new boolean[]{true};
        } else {
            checked = new boolean[labels.size()];
            JSONArray arr = new JSONArray();
            for (int i = 0; i < labels.size(); i++) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("code", codes.get(i));
                    arr.put(o);
                } catch (Throwable ignored) {
                }
            }
            int preferred = preferredSubtitleIndex(arr);
            if (preferred >= 0 && preferred < checked.length) checked[preferred] = true;
            else checked[0] = true;
        }
        CharSequence[] items = labels.toArray(new CharSequence[0]);
        final boolean auto = autoSubtitleEnabled();
        AlertDialog dialog = dialogBuilder()
                .setTitle("下载在线字幕")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("下载所选", (d, w) -> {
                    List<String> picked = new ArrayList<>();
                    for (int i = 0; i < codes.size() && i < checked.length; i++) {
                        if (checked[i]) picked.add(codes.get(i));
                    }
                    if (picked.isEmpty()) {
                        Toast.makeText(this, "请至少选择一种字幕", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    downloadSubtitleLangs(picked);
                })
                .setNeutralButton(auto ? "自动下载：开" : "自动下载：关", (d, w) -> {
                    boolean next = !autoSubtitleEnabled();
                    synchronized (syncLock) {
                        if (prefs != null) prefs.edit().putBoolean(KEY_AUTO_SUBTITLE, next).apply();
                        touchSyncSettingsLocked();
                    }
                    Toast.makeText(this, next ? "已开启：下载视频时自动保存首选字幕" : "已关闭随视频自动下载字幕",
                            Toast.LENGTH_SHORT).show();
                    ui.postDelayed(this::downloadSubtitles, 180);
                })
                .setNegativeButton("取消", null)
                .create();
        dialog.show();
    }

    private void downloadSubtitleLangs(final List<String> langs) {
        final String pageUrl = currentUrl;
        final String title = resultTitle.getText().toString();
        final String tpl = nameTemplate();
        final String quality = primaryQuality();
        final String uploader = parsedData.optString("uploader", "");
        final String mediaId = parsedData.optString("id", "");
        final String source = parsedData.optString("source", "");
        if (langs.size() > 1) Toast.makeText(this, "正在下载 " + langs.size() + " 种在线字幕…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            List<String> saved = new ArrayList<>();
            String why = "";
            for (String lang : langs) {
                try {
                    String raw = py.getModule("vsp")
                            .callAttr("download_subtitles", pageUrl, title, lang, "", tpl, quality,
                                    uploader, mediaId, source).toString();
                    JSONObject o = new JSONObject(raw);
                    String name = o.optString("name", "");
                    String label = o.optString("label", "");
                    if (label.isEmpty()) label = o.optString("lang", lang);
                    if (!name.isEmpty()) saved.add(name + (label.isEmpty() ? "" : "（" + label + "）"));
                } catch (Exception e) {
                    if (why.isEmpty()) why = friendlyError(e);
                }
            }
            final List<String> files = saved;
            final String error = why;
            ui.post(() -> {
                if (!files.isEmpty()) {
                    String summary = files.size() == 1 ? files.get(0) : (files.get(0) + " 等 " + files.size() + " 个");
                    Toast.makeText(this, "字幕已保存：" + summary
                            + (error.isEmpty() ? "" : "（部分失败：" + error + "）"), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "字幕下载失败：" + error, Toast.LENGTH_LONG).show();
                }
            });
        }, "vsp-subtitles").start();
    }

    /** 入队视频后按设置自动下载首选字幕，与视频套用同一份标题 / 模板 / 清晰度标签。 */
    private void maybeAutoDownloadSubtitle(final String pageUrl, final String title,
                                           final JSONObject fmt, final JSONObject data) {
        if (!pyReady || !autoSubtitleEnabled() || data == null || fmt == null) return;
        String formatId = fmt.optString("formatId", "");
        if ("images".equals(currentTab) || "audios".equals(currentTab)
                || "thumb".equals(formatId) || formatId.startsWith("img:")
                || formatId.startsWith("audio:")) return;
        JSONArray subs = data.optJSONArray("subtitles");
        if (subs == null || subs.length() == 0) return;
        final String lang = preferredSubtitleCode(data);
        final String tpl = nameTemplate();
        final String quality = fmt.optString("quality", primaryQuality());
        final String uploader = data.optString("uploader", "");
        final String mediaId = data.optString("id", "");
        final String source = data.optString("source", "");
        try {
            String raw = py.getModule("vsp")
                    .callAttr("download_subtitles", pageUrl, title, lang, "", tpl, quality,
                            uploader, mediaId, source).toString();
            JSONObject o = new JSONObject(raw);
            String name = o.optString("name", "");
            if (!name.isEmpty()) {
                ui.post(() -> Toast.makeText(this, "已自动保存字幕：" + name, Toast.LENGTH_SHORT).show());
            }
        } catch (Throwable ignored) {
            // 自动字幕失败不影响视频下载本身
        }
    }

    /** 推荐下载格式的 quality 标签；弹幕 / 字幕要与视频任务套同一份命名模板。 */
    private String primaryQuality() {
        if (parsedData == null) return "";
        JSONArray videos = parsedData.optJSONArray("videos");
        if (videos != null && videos.length() > 0) {
            JSONObject o = videos.optJSONObject(0);
            if (o != null) return o.optString("quality", "");
        }
        JSONArray audios = parsedData.optJSONArray("audios");
        if (audios != null && audios.length() > 0) {
            JSONObject o = audios.optJSONObject(0);
            if (o != null) return o.optString("quality", "");
        }
        return "";
    }

    /** 解析结果变化时刷新「仅音频 / 合集 / 弹幕 / 字幕」按钮，不显示无效入口。 */
    private void refreshParseActions(JSONObject data) {
        if (actionRow == null) return;
        if (data == null) {
            actionRow.setVisibility(View.GONE);
            return;
        }
        int videos = data.optJSONArray("videos") == null ? 0 : data.optJSONArray("videos").length();
        int audios = data.optJSONArray("audios") == null ? 0 : data.optJSONArray("audios").length();
        int playlist = Math.max(data.optInt("playlistCount", 0), data.optInt("pageCount", 0));
        JSONArray subs = data.optJSONArray("subtitles");
        boolean bilibili = "bilibili".equalsIgnoreCase(data.optString("source", ""));
        boolean hasSubs = bilibili || (subs != null && subs.length() > 0);
        boolean live = data.optBoolean("isLive", false) || currentUrl.contains(".m3u8");
        actionAudio.setVisibility(videos > 0 || audios > 0 ? View.VISIBLE : View.GONE);
        actionPlaylist.setVisibility(playlist > 1 ? View.VISIBLE : View.GONE);
        actionRecord.setVisibility(live ? View.VISIBLE : View.GONE);
        actionDanmaku.setVisibility(bilibili ? View.VISIBLE : View.GONE);
        actionSubtitles.setVisibility(hasSubs ? View.VISIBLE : View.GONE);
        actionRow.setVisibility(videos > 0 || audios > 0 || playlist > 1 || hasSubs || live
                ? View.VISIBLE : View.GONE);
    }

    /** 图集一键保存：跳过与第一张重复的封面，只下真正的图集图片。 */
    private void downloadAllImages() {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        JSONArray arr = parsedData.optJSONArray("images");
        if (arr == null) return;
        List<JSONObject> picked = new ArrayList<>();
        List<JSONObject> covers = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String u = o.optString("url", "");
            if (!u.startsWith("http://") && !u.startsWith("https://")) continue;
            if ("封面".equals(o.optString("quality", ""))) covers.add(o);
            else picked.add(o);
        }
        if (picked.isEmpty()) picked = covers;   // 只有封面时，保存封面本身
        if (picked.isEmpty()) {
            Toast.makeText(this, "没有可保存的图片", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<JSONObject> items = picked;
        dialogBuilder()
                .setTitle("保存全部图片")
                .setMessage("将 " + items.size() + " 张图片加入下载队列，确定吗？")
                .setPositiveButton("保存", (d, w) -> {
                    final String pageUrl = currentUrl;
                    final String baseTitle = resultTitle.getText().toString();
                    final String thumb = currentThumb;
                    final JSONObject data = parsedData;
                    // 逐张查询 Python 任务表很慢，几十张图放在主线程会明显卡顿；
                    // 统一丢到后台线程入队，再一次性回到 UI 报结果。
                    new Thread(() -> {
                        int added = 0, dup = 0, failed = 0;
                        String firstError = "";
                        for (JSONObject o : items) {
                            String q = o.optString("quality", "").trim();
                            String title = baseTitle;
                            if (!q.isEmpty() && !"封面".equals(q)) title = baseTitle + " " + q;
                            try {
                                if (enqueueDownload(pageUrl, title, thumb, o, data)) added++;
                                else dup++;
                            } catch (Exception e) {
                                failed++;
                                if (firstError.isEmpty()) firstError = friendlyError(e);
                            }
                        }
                        final int n = added, skipped = dup, bad = failed;
                        final String why = firstError;
                        ui.post(() -> {
                            lastTasksJson = "";
                            refreshTasks();
                            if (n == 0 && skipped > 0 && bad == 0) {
                                Toast.makeText(this, "这些图片已在下载队列中", Toast.LENGTH_SHORT).show();
                            } else {
                                Toast.makeText(this, "已加入 " + n + " 张图片"
                                                + (skipped > 0 ? "，" + skipped + " 张已在队列" : "")
                                                + (bad > 0 ? "，" + bad + " 张失败" : "")
                                                + " · 我的 → 下载队列",
                                        Toast.LENGTH_SHORT).show();
                            }
                            if (bad > 0) {
                                errorText.setText("部分图片加入失败：" + why);
                                errorText.setVisibility(View.VISIBLE);
                            }
                        });
                    }, "vsp-gallery-dl").start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 真正入队的唯一入口：调用方必须在后台线程，返回 false 表示重复任务或无效格式。 */
    /** 入队后立刻拉起前台保活服务，别等下一次 2 秒轮询才出现通知。 */
    private void keepDownloadServiceAlive() {
        try {
            DownloadService.ensureStarted(getApplicationContext());
        } catch (Throwable ignored) {
        }
    }

    private boolean enqueueDownload(String pageUrl, String title, String thumb,
                                    JSONObject fmt, JSONObject data) {
        String formatId = fmt.optString("formatId", "");
        if (formatId.isEmpty()) return false;
        // 任务的 url 存的是「页面地址」，不是媒体直链；以前拿 fmt.url 比对，
        // 图集和视频永远匹配不上，重复点下载会反复入队。
        if (hasActiveDownload(pageUrl, formatId)) return false;
        py.getModule("vsp").callAttr("start_download", pageUrl, formatId, title,
                thumb == null ? "" : thumb,
                fmt.optBoolean("needsMerge", false),
                data == null ? "" : data.optString("id", ""),
                data == null ? "" : data.optString("uploader", ""),
                data == null ? "" : data.optString("source", ""),
                nameTemplate());
        keepDownloadServiceAlive();
        return true;
    }

    private void startDownload(JSONObject fmt, boolean quiet) {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String formatId = fmt.optString("formatId", "");
        if (formatId.isEmpty()) return;
        String t = resultTitle.getText().toString();
        // 图集所有图片共用一个标题；把「图集 N」带上，下载目录里才不会只剩
        // 一串同名文件，用户也能看出顺序。
        if ("images".equals(currentTab)) {
            String q = fmt.optString("quality", "").trim();
            if (!q.isEmpty() && !q.equals("封面")) t = t + " " + q;
        }
        final String title = t;
        final String pageUrl = currentUrl;
        final String thumb = currentThumb;
        final JSONObject data = parsedData;
        new Thread(() -> {
            try {
                if (!enqueueDownload(pageUrl, title, thumb, fmt, data)) {
                    if (!quiet) {
                        ui.post(() -> Toast.makeText(this, "已有相同任务在下载", Toast.LENGTH_SHORT).show());
                    }
                    return;
                }
                lastTasksJson = "";
                refreshTasks();
                if (!quiet) {
                    ui.post(() -> Toast.makeText(this, "已加入下载队列 · 我的 → 下载队列", Toast.LENGTH_SHORT).show());
                }
                maybeAutoDownloadSubtitle(pageUrl, title, fmt, data);
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "下载失败: " + friendlyError(e), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    /** 解析页格式行「发送到电脑」：把当前页面链接发给已连接的桌面端，由对方解析入队。 */
    private void sendFormatToDesktop(JSONObject fmt) {
        final LanCore core = lan;
        if (core == null || !core.hasConnectedDesktop()) {
            Toast.makeText(this, "请先在「我的 → 局域网互传」连接电脑", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = currentUrl;
        if (pageUrl == null || pageUrl.trim().isEmpty()) {
            Toast.makeText(this, "当前没有可发送的链接", Toast.LENGTH_SHORT).show();
            return;
        }
        final String title = resultTitle == null ? "" : resultTitle.getText().toString();
        final LanCore.Device peer = core.getConnectedDevice();
        final String peerName = peer == null ? "电脑" : peer.name;
        Toast.makeText(this, "正在发送到 " + peerName + " 入队…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = core.enqueueOnDesktop(pageUrl, title);
            ui.post(() -> Toast.makeText(MainActivity.this,
                    ok ? "已发送到电脑，对方解析后自动加入下载队列"
                       : "发送失败，请确认电脑端在线且已开启互传",
                    Toast.LENGTH_SHORT).show());
        }, "lan-enqueue").start();
    }

    // ---------------- 播放器：章节 & 音轨 ----------------
    /** 解析结果里的章节信息挂到格式上；图片 / 音频不需要。 */
    private JSONObject withChaptersFromResult(JSONObject fmt, boolean video) {
        if (fmt == null || !video || parsedData == null) return fmt;
        JSONArray chs = fmt.optJSONArray("chapters");
        if (chs != null && chs.length() > 0) return fmt;
        JSONArray src = parsedData.optJSONArray("chapters");
        if (src == null || src.length() == 0) return fmt;
        try {
            JSONObject copy = new JSONObject(fmt.toString());
            copy.put("chapters", src);
            return copy;
        } catch (Throwable ignored) {
            return fmt;
        }
    }

    /** 把预览接口返回的章节 / 音轨列表复制到播放格式里。 */
    private void putPreviewExtras(JSONObject target, JSONObject info) {
        if (target == null || info == null) return;
        try {
            JSONArray chs = info.optJSONArray("chapters");
            if (chs != null && chs.length() > 0) target.put("chapters", chs);
            JSONArray tracks = info.optJSONArray("audioTracks");
            if (tracks != null && tracks.length() > 0) target.put("audioTracks", tracks);
        } catch (Throwable ignored) {
        }
    }

    private List<String[]> parseChapterList(JSONObject fmt) {
        JSONArray arr = fmt == null ? null : fmt.optJSONArray("chapters");
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            int start = Math.max(0, o.optInt("start", 0));
            String title = o.optString("title", "").trim();
            if (title.isEmpty()) title = "章节 " + (out.size() + 1);
            out.add(new String[]{String.valueOf(start), title});
        }
        return out;
    }

    private List<String[]> parseAudioTrackList(JSONObject fmt) {
        JSONArray arr = fmt == null ? null : fmt.optJSONArray("audioTracks");
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<String[]> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("formatId", "").trim();
            if (id.isEmpty()) continue;
            String label = o.optString("label", "").trim();
            if (label.isEmpty()) label = id;
            String lang = o.optString("language", "").trim();
            if (!lang.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(lang.toLowerCase(Locale.ROOT))) {
                label = label + " (" + lang + ")";
            }
            int kbps = o.optInt("bitrate", 0);
            if (kbps > 0) label = label + " · " + kbps + "kbps";
            out.add(new String[]{id, label});
        }
        return out;
    }

    private static int safeInt(String text) {
        try {
            return Integer.parseInt(text == null ? "" : text.trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private void seekPlayerToMs(long ms) {
        long target = Math.max(0L, ms);
        try {
            if (exoActive && exoPlayer != null) {
                exoPlayer.seekTo(target);
                PlaybackService.updateProgress((int) target, currentPlaybackDuration());
            } else if (currentMp != null) {
                currentMp.seekTo((int) target);
                PlaybackService.updateProgress((int) target, currentPlaybackDuration());
            } else {
                pendingPlayerSeek = (int) target;
            }
        } catch (Throwable ignored) {
        }
    }

    private void showChaptersDialog() {
        if (watchChapters.isEmpty()) {
            Toast.makeText(this, "当前视频没有章节信息", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[watchChapters.size()];
        for (int i = 0; i < watchChapters.size(); i++) {
            String[] ch = watchChapters.get(i);
            labels[i] = (i + 1) + ". " + fmtTime(safeInt(ch[0]) * 1000) + "  " + ch[1];
        }
        dialogBuilder()
                .setTitle("章节（共 " + watchChapters.size() + " 段）")
                .setItems(labels, (d, which) -> {
                    seekPlayerToMs(safeInt(watchChapters.get(which)[0]) * 1000L);
                    Toast.makeText(this, "跳到：" + watchChapters.get(which)[1], Toast.LENGTH_SHORT).show();
                    showPlayerOverlay();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAudioTrackDialog() {
        if (watchAudioTracks.size() <= 1) {
            Toast.makeText(this, "当前视频只有一条音轨", Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] labels = new String[watchAudioTracks.size()];
        int checked = -1;
        for (int i = 0; i < watchAudioTracks.size(); i++) {
            labels[i] = watchAudioTracks.get(i)[1];
            if (watchAudioTracks.get(i)[0].equals(watchAudioFormatId)) checked = i;
        }
        dialogBuilder()
                .setTitle("选择音轨")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    switchAudioTrack(watchAudioTracks.get(which)[0]);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String trackLabel(String trackId) {
        for (String[] tr : watchAudioTracks) {
            if (tr[0].equals(trackId)) return tr[1];
        }
        return trackId;
    }

    /** 切换独立音轨：重新向引擎要一份「画面 + 指定音轨」的播放信息，保留当前进度。 */
    private void switchAudioTrack(final String trackId) {
        if (trackId == null || trackId.isEmpty() || trackId.equals(watchAudioFormatId)) return;
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String page = previewPageUrl == null || previewPageUrl.isEmpty() ? currentUrl : previewPageUrl;
        final String fid = previewFormatId == null ? "" : previewFormatId;
        if (page == null || page.isEmpty()) {
            Toast.makeText(this, "当前条目缺少页面地址，无法切换音轨", Toast.LENGTH_SHORT).show();
            return;
        }
        final int keepPos = Math.max(0, currentPlaybackPosition());
        Toast.makeText(this, "正在切换音轨…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String raw = "";
            String why = "";
            try {
                raw = py.getModule("vsp")
                        .callAttr("get_preview_info", page, fid, "", true, trackId)
                        .toString();
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final String json = raw == null ? "" : raw;
            final String error = why;
            ui.post(() -> {
                if (isFinishing() || isDestroyed() || !exoActive) return;
                JSONObject info = null;
                try {
                    info = new JSONObject(json);
                } catch (Throwable ignored) {
                }
                String newUrl = info == null ? "" : info.optString("url", "");
                if (newUrl.isEmpty()) {
                    String err = info == null ? "" : info.optString("error", "");
                    Toast.makeText(this, "切换音轨失败：" + (err.isEmpty() ? (error.isEmpty() ? "没有可用音轨" : error) : err),
                            Toast.LENGTH_LONG).show();
                    return;
                }
                JSONObject next = new JSONObject();
                try {
                    String audio = info.optString("audioUrl", "");
                    next.put("formatId", fid);
                    next.put("url", newUrl);
                    next.put("kind", info.optString("kind", ""));
                    next.put("audioUrl", audio);
                    next.put("needsMerge", !audio.isEmpty());
                    next.put("ext", info.optString("ext", ""));
                    next.put("audioTrack", trackId);
                    JSONArray chs = info.optJSONArray("chapters");
                    if ((chs == null || chs.length() == 0) && watchFmtJson != null) {
                        chs = watchFmtJson.optJSONArray("chapters");
                    }
                    if (chs != null) next.put("chapters", chs);
                    JSONArray tracks = info.optJSONArray("audioTracks");
                    if ((tracks == null || tracks.length() == 0) && watchFmtJson != null) {
                        tracks = watchFmtJson.optJSONArray("audioTracks");
                    }
                    if (tracks != null) next.put("audioTracks", tracks);
                } catch (Throwable ignored) {
                }
                watchFmtJson = next;
                watchAudioFormatId = trackId;
                watchChapters = parseChapterList(next);
                watchAudioTracks = parseAudioTrackList(next);
                if (!playQueue.isEmpty() && playQueueIndex >= 0 && playQueueIndex < playQueue.size()) {
                    PlayQueueItem qi = playQueue.get(playQueueIndex);
                    if (qi != null && !qi.local) {
                        qi.source = newUrl;
                        qi.fmt = next;
                        qi.unresolved = false;
                    }
                }
                exoSource = newUrl;
                exoKind = previewKindOf(newUrl, next);
                exoAudioUrl = next.optString("audioUrl", "");
                exoTriedDropAudio = false;
                exoTriedRefresh = false;
                buildExoPlayer(exoSource, exoKind, exoAudioUrl);
                if (keepPos > 0) seekPlayerToMs(keepPos);
                Toast.makeText(this, "已切换音轨：" + trackLabel(trackId), Toast.LENGTH_SHORT).show();
            });
        }, "vsp-audio-track").start();
    }

    /** 解析页预览：直接进入完整播放器，不再经过「竖屏预览 + 全屏播放按钮」。 */
    private void openPreviewPlayer(String source, int type, String title,
                                   List<MediaItem> siblings, int index, JSONObject fmt) {
        openPlayer(source, type, title, false, siblings, index, fmt);
    }

    private void doPreview(JSONObject fmt) {
        final String formatId = fmt.optString("formatId", "");
        final boolean image = "thumb".equals(formatId) || "images".equals(currentTab);
        final int type = image ? TYPE_IMAGE : ("audios".equals(currentTab) ? TYPE_AUDIO : TYPE_VIDEO);
        final String title = resultTitle.getText().toString();
        previewPageUrl = currentUrl;
        previewFormatId = formatId;

        if (type == TYPE_IMAGE) {
            // 图集的每一张都有自己的地址；以前一律拿 currentThumb，
            // 点第 2、3 张仍然显示封面。优先用当前条目的 url。
            String url = fmt.optString("url", "").trim();
            if (url.isEmpty() && formatId.startsWith("img:")) url = formatId.substring(4).trim();
            if (url.isEmpty() && "thumb".equals(formatId)) url = currentThumb;
            if (url.isEmpty()) {
                Toast.makeText(this, "无法获取图片预览", Toast.LENGTH_SHORT).show();
                return;
            }
            // 图集支持左右滑动：把同一页的所有图片一起交给观看层。
            List<MediaItem> siblings = null;
            int index = -1;
            JSONArray imgs = parsedData == null ? null : parsedData.optJSONArray("images");
            if (imgs != null && imgs.length() > 1) {
                List<MediaItem> list = new ArrayList<>();
                for (int k = 0; k < imgs.length(); k++) {
                    JSONObject o = imgs.optJSONObject(k);
                    if (o == null) continue;
                    String u = o.optString("url", "").trim();
                    if (!u.startsWith("http://") && !u.startsWith("https://")) continue;
                    if (u.equals(url)) index = list.size();
                    String name = o.optString("quality", "").trim();
                    list.add(new MediaItem(u, name.isEmpty() ? "图片 " + (list.size() + 1) : name,
                            0, 0, TYPE_IMAGE, -1, 0));
                }
                if (index >= 0 && list.size() > 1) siblings = list;
            }
            openPreviewPlayer(url, TYPE_IMAGE, title, siblings, index, fmt);
            return;
        }

        // 解析结果里已经带了直链（yt-dlp 的 format 也带 url）。直接用它：
        // 以前所有预览都重新跑一次 get_preview_url，部分站点的 format_id 两次解析
        // 并不稳定，链接也会在这期间过期，表现就是「同一个视频有时能预览、有时不能」。
        String direct = fmt.optString("url", "").trim();
        if (direct.startsWith("http://") || direct.startsWith("https://")) {
            openPreviewPlayer(direct, type, title, null, -1,
                    withChaptersFromResult(fmt, type == TYPE_VIDEO));
            return;
        }

        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在准备预览…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String out = "";
            String fail = "";
            try {
                out = py.getModule("vsp")
                        .callAttr("get_preview_info", currentUrl, formatId, "", false)
                        .toString();
            } catch (Exception e) {
                fail = friendlyError(e);
            }
            final String json = out == null ? "" : out;
            final String error = fail;
            ui.post(() -> {
                JSONObject info = null;
                try {
                    info = new JSONObject(json);
                } catch (Throwable ignored) {
                }
                String previewUrl = info == null ? "" : info.optString("url", "");
                if (previewUrl.isEmpty()) {
                    // 解析层没给出直链，也把原因摊出来（别只丢一句「无法获取预览」）
                    String why = info == null ? "" : info.optString("error", "");
                    if (why.isEmpty()) why = error;
                    showPreviewDiagnosis(null, -1, -1,
                            why.isEmpty()
                                    ? "解析没有返回可播放的直链（该条目可能只有分离的音视频轨）"
                                    : "解析没有返回可播放的直链：" + why);
                } else {
                    // 把这一轮的容器类型 / 音轨一起交给播放层，避免只凭 URL 后缀猜
                    JSONObject built = new JSONObject();
                    String audio = info.optString("audioUrl", "");
                    try {
                        built.put("formatId", formatId);
                        built.put("url", previewUrl);
                        built.put("kind", info.optString("kind", ""));
                        built.put("audioUrl", audio);
                        built.put("needsMerge", !audio.isEmpty());
                        built.put("ext", info.optString("ext", ""));
                        putPreviewExtras(built, info);
                    } catch (Throwable ignored) {
                    }
                    openPreviewPlayer(previewUrl, type, title, null, -1, built);
                }
            });
        }).start();
    }

    // ---------------- 观看层（全屏） ----------------

    /** 把观看层挂到 decor 顶层：点条目直接全屏观看，不再在页面里嵌小窗 */
    private void attachToWatchHost() {
        if (playerPanel == null) return;
        try {
            if (fullscreenHost == null) {
                fullscreenHost = new FrameLayout(this);
                fullscreenHost.setBackgroundColor(Color.BLACK);
                fullscreenHost.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                ViewGroup decor = (ViewGroup) getWindow().getDecorView();
                // 挂在 DecorView 上而不是 android.R.id.content：
                // content 会被软键盘 / adjustResize 压缩，观看层跟着被压扁就只剩一条缝
                decor.addView(fullscreenHost, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
            }
            fullscreenHost.setVisibility(View.VISIBLE);
            if (playerPanel.getParent() != fullscreenHost) {
                if (playerPanel.getParent() instanceof ViewGroup) {
                    ((ViewGroup) playerPanel.getParent()).removeView(playerPanel);
                }
                fullscreenHost.addView(playerPanel, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT));
            }
        } catch (Throwable t) {
            Log.w("VSP", "挂载观看层失败", t);
        }
    }

    /**
     * 加载观看层主图。解码全部放后台线程，并用递增序号丢弃过期结果：
     * 连续左右滑动时，前一张的解码回来晚了也不会盖掉当前这张。
     */
    private void loadWatchImage(final String source, final boolean local, final boolean isContent) {
        loadWatchImage(source, local, isContent, false);
    }

    /**
     * @param keepOld true 时先保留当前画面，等新图解码完再替换。
     *                跟手翻页落定后要用它：相邻图已经顶到正中，这时再清空会黑一下。
     */
    private void loadWatchImage(final String source, final boolean local, final boolean isContent,
                                final boolean keepOld) {
        final int token = ++watchImageToken;
        if (!keepOld) {
            playerImage.setBackgroundColor(Color.BLACK);
            playerImage.setImageDrawable(null);
        }
        new Thread(() -> {
            Bitmap b;
            boolean recyclable = true;
            if (isContent) {
                b = decodeContentImage(source, 2400);
            } else if (local) {
                b = decodeSampled(new File(source), 2400);
            } else {
                // 网络图可能来自 thumbCache，不能随手 recycle
                b = fetchBitmap(source, 1);
                recyclable = false;
            }
            final Bitmap got = b;
            final boolean canRecycle = recyclable;
            ui.post(() -> {
                if (token != watchImageToken) {
                    if (got != null && canRecycle) recycleQuiet(got);
                    return;
                }
                if (got == null) {
                    Toast.makeText(this, "图片加载失败", Toast.LENGTH_SHORT).show();
                    // defer 模式下这时还留着暂停态的视频/音频；拿不到图片就立刻结束，
                    // 不能留个黑页 + 加载失败 toast。
                    if (playerType == TYPE_IMAGE) {
                        if (playerVideo != null) playerVideo.setVisibility(View.VISIBLE);
                        if (playerExo != null) playerExo.setVisibility(View.VISIBLE);
                        if (playerAudio != null) playerAudio.setVisibility(View.VISIBLE);
                        stopPlayer();
                    }
                    return;
                }
                Bitmap old = watchImageBitmap;
                boolean oldRecyclable = watchImageRecyclable;
                watchImageBitmap = got;
                watchImageRecyclable = canRecycle;
                watchImageSource = source;
                playerImage.setImageBitmap(got);
                // 同步算矩阵：以前是 post 出去的，换图与重算之间会有一帧
                // 拿新位图套旧 scale 画出来，看着就是「闪一下、图跳一下」
                applyImageFit();
                if (old != null && old != got && oldRecyclable) recycleQuiet(old);
                // 图片已经画出来了，这时候才真正收掉视频/音频那一层
                if (playerType == TYPE_IMAGE) completeVideoToImageSwitch();
            });
        }, "vsp-view-image").start();
    }

    /** 释放当前主图（退出观看、切到视频时调用） */
    private void releaseWatchImage() {
        watchImageToken++;
        releaseSwipeImage();
        if (playerImage != null) playerImage.setImageDrawable(null);
        watchImageSource = "";
        if (watchImageBitmap != null) {
            if (watchImageRecyclable) recycleQuiet(watchImageBitmap);
            watchImageBitmap = null;
            watchImageRecyclable = false;
        }
    }

    /** content:// 图片按目标尺寸采样解码：先量边界再定 inSampleSize，避免整张大图进内存 */
    private Bitmap decodeContentImage(String source, int targetPx) {
        InputStream in = null;
        try {
            Uri u = Uri.parse(source);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            in = getContentResolver().openInputStream(u);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
            try {
                in.close();
            } catch (Throwable ignored) {
            }
            int sample = 1;
            int max = Math.max(bounds.outWidth, bounds.outHeight);
            while (max > 0 && max / sample > targetPx) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = Math.max(1, sample);
            in = getContentResolver().openInputStream(u);
            if (in == null) return null;
            return BitmapFactory.decodeStream(in, null, opt);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void openPlayer(String source, int type, String title, boolean local) {
        openPlayer(source, type, title, local, null, -1, null);
    }

    /** 视频 / 音频切到图片的过渡期：只暂停，不销毁，画面留在屏幕上 */
    private void pauseForImageTransition() {
        try {
            if (playerVideo != null && playerVideo.getVisibility() == View.VISIBLE) playerVideo.pause();
        } catch (Throwable ignored) {
        }
        try {
            if (playerExo != null && playerExo.getPlayer() != null) playerExo.getPlayer().pause();
        } catch (Throwable ignored) {
        }
        try {
            if (audioPlayer != null && audioPlayer.isPlaying()) audioPlayer.pause();
        } catch (Throwable ignored) {
        }
        // 图片过渡期间先把媒体通知收掉，不能让锁屏一直显示上一段视频在播放
        PlaybackService.stopPlayback(this);
    }

    /** 图片已经画出来了：这时候才收掉播放层，整个切换过程屏幕上一直有内容 */
    private void completeVideoToImageSwitch() {
        if (playerImage != null) playerImage.setBackgroundColor(Color.BLACK);
        if (playerType != TYPE_IMAGE) return;   // 中途又切走了，不要乱收
        if (playerVideo != null) playerVideo.setVisibility(View.GONE);
        if (playerExo != null) playerExo.setVisibility(View.GONE);
        if (playerAudio != null) playerAudio.setVisibility(View.GONE);
        stopPlayer();
        // 盖板淡出是在后台异步的 140ms 动画；图片已经画出来的这一刻就该把它撤掉，
        // 还要留它压住当前画面约 900ms，就会产生明显的“切图跳到黑帧再到图”的观感。
        hideStageCover();
    }

    private void openPlayer(String source, int type, String title, boolean local,
                            List<MediaItem> siblings, int index) {
        openPlayer(source, type, title, local, siblings, index, null);
    }

    /**
     * 图片 ↔ 视频切换时的「定格盖板」。
     *
     * 直接切过去的话，视频要等 MediaPlayer prepare 完才有第一帧、图片要等解码，
     * 中间就是一块纯黑 —— 这就是「切换一点都不丝滑」的观感来源。
     * 做法是把当前画面拍成一张位图盖在上面，新内容出来再淡出，屏幕里始终有画面。
     */
    private ImageView stageCover;
    private Bitmap stageCoverBmp;

    private void snapshotStageCover() {
        if (playerStage == null) return;
        int w = playerStage.getWidth();
        int h = playerStage.getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap b = null;
        try {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            playerStage.draw(new Canvas(b));
        } catch (Throwable t) {
            if (b != null) recycleQuiet(b);
            return;
        }
        hideStageCoverNow();
        stageCoverBmp = b;
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_XY);
        iv.setImageBitmap(b);
        iv.setBackgroundColor(Color.BLACK);
        iv.setClickable(false);
        iv.setFocusable(false);
        ((ViewGroup) playerStage).addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stageCover = iv;
        // 兜底：视频迟迟不出第一帧也别把旧画面一直压在上面
        ui.removeCallbacks(hideStageCoverRunnable);
        ui.postDelayed(hideStageCoverRunnable, 900);
    }

    private final Runnable hideStageCoverRunnable = this::hideStageCover;

    private void hideStageCover() {
        final ImageView iv = stageCover;
        if (iv == null) return;
        stageCover = null;
        ui.removeCallbacks(hideStageCoverRunnable);
        iv.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            if (iv.getParent() instanceof ViewGroup) ((ViewGroup) iv.getParent()).removeView(iv);
            if (stageCoverBmp != null) {
                recycleQuiet(stageCoverBmp);
                stageCoverBmp = null;
            }
        }).start();
    }

    /** 立刻撤（换下一张盖板前用，不做淡出） */
    private void hideStageCoverNow() {
        ui.removeCallbacks(hideStageCoverRunnable);
        if (stageCover != null) {
            if (stageCover.getParent() instanceof ViewGroup) {
                ((ViewGroup) stageCover.getParent()).removeView(stageCover);
            }
            stageCover = null;
        }
        if (stageCoverBmp != null) {
            recycleQuiet(stageCoverBmp);
            stageCoverBmp = null;
        }
    }

    private void openPlayer(String source, int type, String title, boolean local,
                            List<MediaItem> siblings, int index, JSONObject fmt) {
        // 解析输入框还带着焦点时直接进观看层，软键盘会把窗口顶起来：
        // 观看层被压扁、底部进度条跑到屏幕外，只能退出 app 重进才恢复。先进来先收键盘。
        stopDlnaCast(true);
        dismissKeyboard();
        final int prevType = playerType;
        // 视频 / 音频切到图片：图片解码要几十到几百毫秒，这期间不能先把画面收了，
        // 否则中间就是一块纯黑（用户看到的就是「划到图片时看不到图片」）。
        // 所以这里先暂停、把旧画面留着，等图片真的画出来再收。
        final boolean deferVideoStop = type == TYPE_IMAGE && prevType != TYPE_IMAGE;
        if (deferVideoStop) {
            pauseForImageTransition();
            // 此时 playerType / watchSource 还指向上一段视频，先把进度落盘再切走
            saveCurrentPlaybackNow();
        } else {
            stopPlayer();
        }
        attachToWatchHost();
        playerPanel.setBackgroundColor(Color.BLACK);
        playerPanel.setVisibility(View.VISIBLE);
        boolean media = type != TYPE_IMAGE;
        playerType = type;
        fullscreen = true;
        updateBottomTabVisibility();
        watchingAvatar = false;
        watchSource = source;
        watchTitle = title;
        watchLocal = local;
        watchSiblings = siblings;
        watchIndex = index;
        installQueueForOpen(source, type, title, local, siblings, index, fmt);
        exoResumeAppliedFor = "";
        pendingPlayerSeek = -1;
        lastPlaybackSave = System.currentTimeMillis();
        watchSubtitles = Collections.emptyList();
        watchSubtitleName = "";
        if (playerSubtitleText != null) {
            playerSubtitleText.setText("");
            playerSubtitleText.setVisibility(View.GONE);
        }
        if (playerSubtitleBtn != null) {
            playerSubtitleBtn.setVisibility(type == TYPE_VIDEO ? View.VISIBLE : View.GONE);
        }
        watchFmtJson = fmt;
        watchChapters = parseChapterList(fmt);
        watchAudioTracks = parseAudioTrackList(fmt);
        watchAudioFormatId = fmt == null ? "" : fmt.optString("audioTrack", "");
        if (playerChaptersBtn != null) {
            playerChaptersBtn.setVisibility(type == TYPE_VIDEO && !watchChapters.isEmpty()
                    ? View.VISIBLE : View.GONE);
        }
        if (playerAudioTrackBtn != null) {
            playerAudioTrackBtn.setVisibility(type == TYPE_VIDEO && watchAudioTracks.size() > 1
                    ? View.VISIBLE : View.GONE);
        }
        if (playerQueueBtn != null) {
            playerQueueBtn.setVisibility(type == TYPE_IMAGE ? View.GONE : View.VISIBLE);
        }
        if (playerSleepBtn != null) {
            playerSleepBtn.setVisibility(type == TYPE_IMAGE ? View.GONE : View.VISIBLE);
        }
        if (playerPip != null) {
            playerPip.setVisibility(type == TYPE_VIDEO ? View.VISIBLE : View.GONE);
        }
        // 本地视频自动找同名字幕；用户手动关过字幕的，本次不再自动加载。
        if (type == TYPE_VIDEO && local && source != null
                && !source.startsWith("content://") && !source.equals(autoSubtitleOffFor)) {
            String sidecar = SubtitleUtil.findSidecar(source);
            if (!sidecar.isEmpty()) {
                List<SubtitleUtil.Cue> cues = SubtitleUtil.loadFile(sidecar);
                if (!cues.isEmpty()) {
                    watchSubtitles = cues;
                    watchSubtitleName = new File(sidecar).getName();
                }
            }
        }
        if (type != TYPE_IMAGE) {
            touchRecentPlayed(source, title, type, local,
                    (int) loadPlaybackPosition(source), 0);
        }
        // 从本地媒体列表或图集进入：保持同一套「相册式」底栏，
        // 避免从图片划到视频时缩略图、信息、分享、删除突然消失。
        final boolean gallery = !watchingAvatar && siblings != null && !siblings.isEmpty()
                && (local || type == TYPE_IMAGE);
        // 图集里划到下一张后，下载按钮必须跟着当前这一张走，不能还下第一张。
        if (type == TYPE_IMAGE && !local && source != null
                && (source.startsWith("http://") || source.startsWith("https://"))) {
            previewFormatId = "img:" + source;
        }
        final boolean isContent = source != null && source.startsWith("content://");
        // 网络视频统一交给 ExoPlayer：HLS 相对分片、DASH、FLV / MKV、
        // 以及 yt-dlp 常见的「画面流 + 独立音轨」都能正确播。
        final boolean isNetworkVideo = type == TYPE_VIDEO && !local && !isContent
                && source != null && source.startsWith("http");
        exoActive = isNetworkVideo;
        // 网络媒体（解析预览 / 浏览器直链）显示下载按钮；本地 / content 不显示
        watchCanDownload = !local && !isContent && source != null
                && (source.startsWith("http://") || source.startsWith("https://"));
        if (playerDownload != null) {
            playerDownload.setVisibility(watchCanDownload ? View.VISIBLE : View.GONE);
        }
        // 每次打开播放器都应用一键静音，确保新播放器实例也是静音
        applySilentNow();
        if (fmt != null) {
            previewFormatId = fmt.optString("formatId", previewFormatId);
        }
        // 视频一律直接进完整播放器：解析页预览也不再停在「竖屏预览态」，
        // 因此不会出现「全屏播放」按钮和分辨率提示，进来就是进度条。
        playerFull = type == TYPE_VIDEO;
        // 切换文件时不触发顶部标题的淡出动画，末尾统一按类型亮一次
        ui.removeCallbacks(hideOverlay);
        ui.removeCallbacks(hideImageChrome);
        if (playerOverlay != null) playerOverlay.setVisibility(View.GONE);
        if (playerImgBar != null) {
            playerImgBar.setVisibility(media && !gallery ? View.GONE : View.VISIBLE);
        }
        // 进度条必须在这里显式恢复：曾经只写了「非媒体就 GONE」，
        // 结果看过一次图片之后，之后所有视频的进度条都再也不出现。
        if (playerSeekWrap != null) playerSeekWrap.setVisibility(View.VISIBLE);
        if (playerVolumePop != null) playerVolumePop.setVisibility(View.GONE);
        // 从图片切到视频 / 音频：先放掉主图占的内存
        if (type != TYPE_IMAGE && prevType == TYPE_IMAGE) snapshotStageCover();
        if (type != TYPE_IMAGE) releaseWatchImage();
        playerVideo.setVisibility(type == TYPE_VIDEO && !isNetworkVideo ? View.VISIBLE
                : (deferVideoStop ? playerVideo.getVisibility() : View.GONE));
        if (playerExo != null) {
            playerExo.setVisibility(isNetworkVideo ? View.VISIBLE
                    : (deferVideoStop ? playerExo.getVisibility() : View.GONE));
        }
        playerAudio.setVisibility(type == TYPE_AUDIO ? View.VISIBLE
                : (deferVideoStop ? playerAudio.getVisibility() : View.GONE));
        playerImage.setVisibility(type == TYPE_IMAGE ? View.VISIBLE : View.GONE);
        // 等图片画出来的这段时间，主图这层先别铺黑，否则会把下面的旧画面盖成黑屏
        if (deferVideoStop) playerImage.setBackgroundColor(Color.TRANSPARENT);
        playerAudioSeek.setProgress(0);
        playerTime.setText("00:00");
        playerDuration.setText("00:00");
        playerAudioToggle.setImageResource(R.drawable.ic_resume);
        btnSpeed.setText(speedLabel());
        // 顶部：文件名 + 类型；分辨率和体积只在「信息」里展示
        setPlayerTitleText(title);
        playerKind.setText(type == TYPE_VIDEO ? "视频" : type == TYPE_AUDIO ? "音频" : "图片");
        if (playerSub != null) {
            playerSub.setText("");
            playerSub.setVisibility(View.GONE);
        }
        // 视频默认竖屏「预览态」（和图片一样先看内容），点全屏播放按钮才转横屏
        try {
            setRequestedOrientation(type == TYPE_VIDEO && playerFull
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        } catch (Throwable ignored) {
        }
        applyImmersive(true);
        resetImageZoom();
        // 从视频/音频划到图片：如果这张图已经预解码过，直接贴上去，
        // 这样切换动画里滑进来的就是真图，不是黑块。
        if (type == TYPE_IMAGE) {
            Bitmap seed = seedImageBitmap;
            String seedSrc = seedImageSource;
            seedImageBitmap = null;
            seedImageSource = null;
            if (seed != null && !seed.isRecycled() && source != null && source.equals(seedSrc)) {
                watchImageBitmap = seed;
                watchImageRecyclable = true;
                watchImageSource = source;
                playerImage.setImageBitmap(seed);
                applyImageFit();
                completeVideoToImageSwitch();
            }
        }

        if (type == TYPE_VIDEO) {
            if (isNetworkVideo) {
                startExoVideo(source, fmt);
            } else {
                Map<String, String> headers = new HashMap<>();
                headers.put("User-Agent", UA);
                String ref = refererFor(source);
                if (ref != null) headers.put("Referer", ref);
                if (local && !isContent) playerVideo.setVideoPath(source);
                else playerVideo.setVideoURI(Uri.parse(source), headers);
                playerVideo.setOnPreparedListener(mp -> {
                    currentMp = mp;
                    applyPlaybackSettings(mp);
                    maybeResumePlayback(mp, source);
                    playerAudioToggle.setImageResource(R.drawable.ic_pause);
                    updateVideoInlineMeta(mp, source, local);
                    updateSubtitleText(0);
                    // 第一帧已经就绪，撤掉图片留下的定格盖板
                    playerVideo.postDelayed(this::hideStageCover, 90);
                    ui.removeCallbacks(progressTick);
                    ui.post(progressTick);
                    syncPlaybackService();
                });
                playerVideo.setOnInfoListener((mp, what, extra) -> {
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) hideStageCover();
                    return false;
                });
                playerVideo.setOnErrorListener((mp, what, extra) -> {
                    Toast.makeText(this, "无法播放该视频（格式可能不受支持）",
                            Toast.LENGTH_SHORT).show();
                    return true;
                });
                playerVideo.setOnCompletionListener(mp -> {
                    playerAudioToggle.setImageResource(R.drawable.ic_resume);
                    ui.removeCallbacks(progressTick);
                    savePlaybackPosition(source, 0, 0, watchTitle, playerType, watchLocal);
                    renderRecentPlayedRow();
                    ui.post(() -> handlePlaybackCompleted(source));
                });
                playerVideo.start();
            }
        } else if (type == TYPE_AUDIO) {
            playerAudioTitle.setText(title);
            playerAudioTime.setText("音频播放");
            MediaItem audioItem = currentWatchItem();
            if (playerAudioCover != null) {
                playerAudioCover.setImageResource(R.drawable.ic_music);
                playerAudioCover.setColorFilter(P.icon);
                if (audioItem != null && audioItem.type == TYPE_AUDIO) {
                    loadMediaThumb(playerAudioCover, audioItem);
                }
            }
            prepareAudio(source, local);
            // 音频没有画面，盖板留一下就走
            ui.postDelayed(this::hideStageCover, 220);
        } else {
            // 解码统一放后台：以前在主线程 decode 一张几千万像素的原图要几百毫秒到 1 秒，
            // 表现就是切图卡住、单击唤出操作条也慢半拍。顺带用序号丢弃过期结果。
            loadWatchImage(source, local, isContent);
            preloadSwipeNeighbors();
        }
        if (!media) {
            // 图片：底部铺同批缩略图条；尺寸/体积仍写入 playerSub，但顶部不再显示
            renderWatchThumbs();
            fillImageMeta(source, local);
        } else {
            updateVideoInlineMeta(null, source, local);
            // 视频 / 音频从本地列表进入时也保留同一套底栏
            if (gallery) {
                renderWatchThumbs();
                // 看视频时也预取前后两格：划回图片、划到下一个视频都能立刻看到画面
                preloadSwipeNeighbors();
            }
        }
        // 图片仍走相册 chrome（缩略图 + 分享 / 信息 / 删除）；视频 / 音频不论从哪里进入
        // 都只显示播放控制条，不再把相册底栏当成控制条收起后的默认状态。
        if (gallery && type == TYPE_IMAGE) {
            setInlineBarVisible(false);
            showImageChrome();
        } else if (type == TYPE_VIDEO && !playerFull) {
            setInlineBarVisible(true);
            setHeaderVisible(true);
            ui.removeCallbacks(hideOverlay);
            ui.postDelayed(hideOverlay, 3200);
        } else if (media) {
            setInlineBarVisible(false);
            showPlayerOverlay();
        } else {
            setInlineBarVisible(false);
            showImageChrome();
        }
        refreshQueueDrawer();
        if (type != TYPE_IMAGE) syncPlaybackService();
    }

    // ---------------- 网络视频预览（ExoPlayer） ----------------

    /**
     * 为什么网络视频不再用系统 MediaPlayer / VideoView：
     * 下载走 yt-dlp 或 urllib，能处理 HLS 分片、重定向、独立音轨；
     * 系统播放器遇到 m3u8 相对分片（经本机代理后相对地址全失效）、
     * FLV / MKV、DASH 分离流时就会「能下载但播不了」。
     * ExoPlayer 原生支持这些容器，MergingMediaSource 还能把画面流和音轨合起来播。
     */
    @androidx.media3.common.util.UnstableApi
    private void startExoVideo(String source, JSONObject fmt) {
        exoSource = source;
        exoKind = previewKindOf(source, fmt);
        // 优先用本轮预览信息自带的音轨；解析结果里没有时才回退到全局音频列表。
        // （重新解析拿直链时，音频和画面必须来自同一次提取，时长才对得上）
        String ownAudio = fmt == null ? "" : fmt.optString("audioUrl", "");
        exoAudioUrl = !ownAudio.isEmpty()
                ? ownAudio
                : (formatNeedsAudio(fmt) ? bestAudioUrl() : "");
        exoTriedDropAudio = false;
        exoTriedRefresh = false;
        exoPrepared = false;
        if (playerInlineMeta != null) {
            playerInlineMeta.setText("正在加载…");
            playerInlineMeta.setVisibility(View.VISIBLE);
        }
        buildExoPlayer(source, exoKind, exoAudioUrl);
    }

    @androidx.media3.common.util.UnstableApi
    private void buildExoPlayer(String videoUrl, String kind, String audioUrl) {
        releaseExoPlayer();
        if (playerExo == null || videoUrl == null || videoUrl.isEmpty()) return;
        try {
            exoPlayer = new ExoPlayer.Builder(this).build();
            playerExo.setPlayer(exoPlayer);
            playerExo.setVisibility(View.VISIBLE);
            playerVideo.setVisibility(View.GONE);
            exoPlayer.addListener(new androidx.media3.common.Player.Listener() {
                @Override
                public void onRenderedFirstFrame() {
                    // ExoPlayer 第一帧真正上屏了才撤定格盖板
                    hideStageCover();
                }
            });
            try {
                exoPlayer.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(), false);
            } catch (Throwable ignored) {
            }
            MediaSource video = buildMediaSource(
                    Uri.parse(videoUrl), kind, previewHeaders(videoUrl));
            MediaSource playSource = video;
            if (audioUrl != null && !audioUrl.isEmpty()) {
                MediaSource audio = buildMediaSource(
                        Uri.parse(audioUrl), previewKindOf(audioUrl, null),
                        previewHeaders(audioUrl));
                playSource = new MergingMediaSource(video, audio);
            }
            exoPrepared = false;
            exoPlayer.addListener(exoListener);
            exoPlayer.setMediaSource(playSource);
            exoPlayer.setPlayWhenReady(true);
            exoPlayer.setVolume(effectiveVolume());
            try {
                exoPlayer.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
            } catch (Throwable ignored) {
            }
            exoPlayer.prepare();
            ui.removeCallbacks(exoLoadTimeout);
            ui.postDelayed(exoLoadTimeout, 18000);
        } catch (Throwable t) {
            Log.w("VSP", "ExoPlayer 启动失败", t);
            handleExoFailure("播放器初始化失败：" + shortMsg(new Exception(t)));
        }
    }

    @androidx.media3.common.util.UnstableApi
    private MediaSource buildMediaSource(Uri uri, String kind, Map<String, String> headers) {
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(DESKTOP_UA)
                .setDefaultRequestProperties(headers == null ? new HashMap<>() : headers)
                // 手动跟随 302，每一跳都重新带上 UA / Referer；
                // 这正是以前 MediaPlayer 跳 CDN 后丢 Referer、403 的病根
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(20000)
                .setReadTimeoutMs(20000);
        DataSource.Factory ds = new DefaultDataSource.Factory(this, http);
        androidx.media3.common.MediaItem item =
                androidx.media3.common.MediaItem.fromUri(uri);
        if (KIND_HLS.equals(kind)) {
            return new HlsMediaSource.Factory(ds).createMediaSource(item);
        }
        if (KIND_DASH.equals(kind)) {
            return new DashMediaSource.Factory(ds).createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(ds).createMediaSource(item);
    }

    private String previewKindOf(String url, JSONObject fmt) {
        String kind = fmt == null ? "" : fmt.optString("kind", "");
        if ("hls".equalsIgnoreCase(kind)) return KIND_HLS;
        if ("dash".equalsIgnoreCase(kind)) return KIND_DASH;
        String proto = fmt == null ? "" : fmt.optString("protocol", "");
        String ext = fmt == null ? "" : fmt.optString("ext", "");
        String quality = fmt == null ? "" : fmt.optString("quality", "");
        // 只拿 path 判容器，绝不把整条 URL 拼进来做 contains：
        // 抖音等 CDN 的签名 query 里会随机出现 hls / m3u8 字样（例如 hLS1k），
        // 以前 low.contains("hls") 会把普通 MP4 误判成 HLS，
        // ExoPlayer 用 HlsPlaylistParser 去读 MP4，直接报
        // “Input does not start with the #EXTM3U header”，预览就是 3002。
        String path = "";
        try {
            path = Uri.parse(url == null ? "" : url).getPath();
            if (path == null) path = "";
        } catch (Throwable ignored) {
        }
        path = path.toLowerCase(Locale.ROOT);
        String extLower = ext.toLowerCase(Locale.ROOT);
        String hint = (proto + " " + ext + " " + quality).toLowerCase(Locale.ROOT);
        if (path.endsWith(".m3u8") || "m3u8".equals(extLower)
                || hint.contains("m3u8") || hint.contains("hls")) {
            return KIND_HLS;
        }
        if (path.endsWith(".mpd") || "mpd".equals(extLower)
                || hint.contains(".mpd") || hint.contains("dash")) {
            return KIND_DASH;
        }
        return KIND_PROGRESSIVE;
    }

    /** 只有画面没有音轨的格式：预览时补一条音轨，和下载时的合并逻辑对齐 */
    private boolean formatNeedsAudio(JSONObject fmt) {
        if (fmt == null) return false;
        if (fmt.optBoolean("needsMerge", false)) return true;
        String ac = fmt.optString("acodec", "");
        return ac.isEmpty() || "none".equalsIgnoreCase(ac) || "null".equalsIgnoreCase(ac);
    }

    /** 解析结果里码率最高的音频轨（音频列表已在 Python 侧按 bitrate 排好） */
    private String bestAudioUrl() {
        if (parsedData == null) return "";
        JSONArray arr = parsedData.optJSONArray("audios");
        if (arr == null) return "";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = arr.optJSONObject(i);
            if (a == null) continue;
            String u = a.optString("url", "");
            if (u.startsWith("http://") || u.startsWith("https://")) return u;
        }
        return "";
    }

    /** 预览请求头：和下载链路一致，桌面 UA + 原页面 Referer */
    private Map<String, String> previewHeaders(String mediaUrl) {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        String ref = previewRefererFor(mediaUrl);
        if (ref != null && !ref.isEmpty()) headers.put("Referer", ref);
        headers.put("Accept", "*/*");
        return headers;
    }

    @androidx.media3.common.util.UnstableApi
    private void handleExoFailure(String note) {
        if (!exoActive) return;
        ui.removeCallbacks(exoLoadTimeout);
        ui.removeCallbacks(progressTick);
        Log.w("VSP", "网络视频预览失败：" + note);
        if (exoPlayer != null) {
            try {
                exoPlayer.stop();
            } catch (Throwable ignored) {
            }
        }
        // 1) 先去掉音轨：部分站点的音轨地址与画面流时长对不上，合并会直接失败
        if (exoAudioUrl != null && !exoAudioUrl.isEmpty() && !exoTriedDropAudio) {
            exoTriedDropAudio = true;
            exoAudioUrl = "";
            Toast.makeText(this, "音轨加载失败，先播放画面", Toast.LENGTH_SHORT).show();
            buildExoPlayer(exoSource, exoKind, "");
            return;
        }
        // 2) 再重新解析一次：签名直链可能已过期，或原格式是 DASH 单独一段
        if (!exoTriedRefresh) {
            exoTriedRefresh = true;
            refreshPreviewAndRetry(note);
            return;
        }
        // 3) 都失败，弹诊断
        showPreviewDiagnosis(exoSource, -1, 0, "播放器：" + note);
    }

    private void refreshPreviewAndRetry(final String note) {
        final String page = previewPageUrl == null || previewPageUrl.isEmpty()
                ? currentUrl : previewPageUrl;
        final String fid = previewFormatId == null ? "" : previewFormatId;
        if (!pyReady || page == null || page.isEmpty()) {
            showPreviewDiagnosis(exoSource, -1, 0,
                    "播放器：" + note + "\n重新解析：解析引擎未就绪");
            return;
        }
        if (playerInlineMeta != null) {
            playerInlineMeta.setText("正在重新获取直链…");
            playerInlineMeta.setVisibility(View.VISIBLE);
        }
        new Thread(() -> {
            String json = "";
            String err = "";
            try {
                json = py.getModule("vsp")
                        .callAttr("get_preview_info", page, fid, "", true)
                        .toString();
            } catch (Throwable t) {
                err = shortMsg(new Exception(t));
            }
            final String out = json == null ? "" : json;
            final String failure = err;
            ui.post(() -> {
                if (!exoActive) return;
                JSONObject o = null;
                try {
                    o = new JSONObject(out);
                } catch (Throwable ignored) {
                }
                String url = o == null ? "" : o.optString("url", "");
                String infoErr = o == null ? "" : o.optString("error", "");
                if (!url.isEmpty() && !url.equals(exoSource)) {
                    exoSource = url;
                    exoKind = o.optString("kind", previewKindOf(url, null));
                    exoAudioUrl = o.optString("audioUrl", "");
                    exoTriedDropAudio = false;
                    buildExoPlayer(exoSource, exoKind, exoAudioUrl);
                    return;
                }
                String why = note;
                if (!failure.isEmpty()) why += "；" + failure;
                if (!infoErr.isEmpty()) why += "；" + infoErr;
                showPreviewDiagnosis(exoSource, -1, 0, "播放器：" + why);
            });
        }, "vsp-preview-refresh").start();
    }

    private void releaseExoPlayer() {
        ui.removeCallbacks(exoLoadTimeout);
        ExoPlayer p = exoPlayer;
        exoPlayer = null;
        if (p != null) {
            try {
                p.removeListener(exoListener);
            } catch (Throwable ignored) {
            }
            try {
                p.release();
            } catch (Throwable ignored) {
            }
        }
        if (playerExo != null) {
            try {
                playerExo.setPlayer(null);
            } catch (Throwable ignored) {
            }
            playerExo.setVisibility(View.GONE);
        }
        exoPrepared = false;
    }

    /** 收起软键盘并把焦点从输入框上摘掉（否则进观看层时窗口会被键盘压缩） */
    private void dismissKeyboard() {
        try {
            View focus = getCurrentFocus();
            if (focus != null) focus.clearFocus();
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 旧的「时长 · 分辨率 + 全屏播放」预览条已废弃：视频直接进控制条，不再显示它 */
    private void setInlineBarVisible(boolean visible) {
        if (playerInlineBar != null) playerInlineBar.setVisibility(View.GONE);
    }

    private void updateVideoInlineMeta(MediaPlayer mp, String source, boolean local) {
        if (playerInlineMeta == null) return;
        if (exoActive && !exoPrepared) {
            playerInlineMeta.setText("正在加载…");
            playerInlineMeta.setVisibility(View.VISIBLE);
            return;
        }
        StringBuilder sb = new StringBuilder();
        int dur = 0, vw = 0, vh = 0;
        if (exoActive && exoPlayer != null) {
            try {
                long d = exoPlayer.getDuration();
                if (d != C.TIME_UNSET && d > 0) dur = (int) d;
            } catch (Throwable ignored) {
            }
            try {
                VideoSize vs = exoPlayer.getVideoSize();
                vw = vs.width;
                vh = vs.height;
            } catch (Throwable ignored) {
            }
        } else if (mp != null) {
            try {
                dur = mp.getDuration();
            } catch (Throwable ignored) {
            }
            try {
                vw = mp.getVideoWidth();
                vh = mp.getVideoHeight();
            } catch (Throwable ignored) {
            }
        }
        MediaItem m = currentWatchItem();
        if (dur <= 0 && m != null && m.duration > 0) dur = (int) m.duration;
        if (dur > 0) sb.append(fmtTime(dur));
        if (vw > 0 && vh > 0) {
            if (!sb.toString().isEmpty()) sb.append(" · ");
            sb.append(vw).append("×").append(vh);
        }
        long bytes = 0;
        if (m != null) bytes = m.size;
        if (bytes <= 0 && local && source != null && !source.startsWith("content://")) {
            try {
                bytes = new File(source).length();
            } catch (Throwable ignored) {
            }
        }
        if (bytes > 0) {
            if (!sb.toString().isEmpty()) sb.append(" · ");
            sb.append(humanSize(bytes));
        }
        playerInlineMeta.setText(sb.toString());
        playerInlineMeta.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        // 顶部不显示，但「信息」弹窗需要读到时长 / 分辨率 / 体积
        if (playerSub != null) {
            playerSub.setText(sb.toString());
            playerSub.setVisibility(View.GONE);
        }
    }

    /** 预览态 → 全屏播放：转横屏、收掉按钮、展开完整控制条 */
    private void enterFullPlay() {
        if (playerType != TYPE_VIDEO) return;
        playerFull = true;
        setInlineBarVisible(false);
        try {
            setRequestedOrientation(
                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } catch (Throwable ignored) {
        }
        applyImmersive(true);
        showPlayerOverlay();
        showTopHint("已全屏 · 点画面唤出控制条，左上角退出");
    }

    /** 图片副标题：分辨率 · 体积（系统相册头部那两行信息） */
    private void fillImageMeta(String source, boolean local) {
        if (playerSub == null) return;
        playerSub.setText("");
        final int token = watchImageToken;
        new Thread(() -> {
            String meta = "";
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                long bytes = 0;
                if (source != null && source.startsWith("content://")) {
                    InputStream in = getContentResolver().openInputStream(Uri.parse(source));
                    BitmapFactory.decodeStream(in, null, o);
                    if (in != null) in.close();
                    try (android.content.res.AssetFileDescriptor fd =
                                 getContentResolver().openAssetFileDescriptor(Uri.parse(source), "r")) {
                        if (fd != null) bytes = fd.getLength();
                    } catch (Throwable ignored) {
                    }
                } else if (local && source != null) {
                    File f = new File(source);
                    BitmapFactory.decodeFile(source, o);
                    bytes = f.length();
                }
                if (o.outWidth > 0 && o.outHeight > 0) {
                    meta = o.outWidth + " × " + o.outHeight;
                }
                if (bytes > 0) meta += (meta.isEmpty() ? "" : " · ") + humanSize(bytes);
            } catch (Throwable ignored) {
            }
            final String text = meta;
            ui.post(() -> {
                // 连续切图时旧图的解码结果晚回来，不能把新图的尺寸 / 体积覆盖掉；
                // 切到视频后 releaseWatchImage 会递增 token，这一条也会自动作废。
                if (token != watchImageToken || playerType != TYPE_IMAGE) return;
                if (playerSub != null) playerSub.setText(text.isEmpty() ? "图片" : text);
            });
        }, "vsp-img-meta").start();
    }

    /** 底部缩略图条：同一批图片里点哪张就切哪张 */
    private void renderWatchThumbs() {
        if (playerThumbs == null || playerImgBar == null) return;
        if (watchingAvatar) {
            // 头像只有一张，底部整块收起；更换 / 恢复默认改由长按触发
            watchThumbsFor = null;
            playerThumbs.removeAllViews();
            playerImgBar.setVisibility(View.GONE);
            playerThumbsScroll.setVisibility(View.GONE);
            if (playerImgActions != null) playerImgActions.setVisibility(View.GONE);
            return;
        }
        // 图片 ↔ 视频互相切换时复用已经铺好的缩略图，只更新选中框：
        // 重建整条缩略图会让一次切换变成几十次解码，正是之前卡顿的来源。
        // 注意：复用判断必须放在 removeAllViews 之前，否则子 View 已清空，永远走不到这里。
        if (watchThumbsFor == watchSiblings && watchSiblings != null
                && !watchSiblings.isEmpty()
                && playerThumbs.getChildCount() == watchSiblings.size()) {
            playerThumbsScroll.setVisibility(View.VISIBLE);
            if (playerImgActions != null) playerImgActions.setVisibility(View.VISIBLE);
            updateThumbSelection();
            return;
        }
        watchThumbsFor = watchSiblings;
        playerThumbs.removeAllViews();
        playerThumbsScroll.setVisibility(View.VISIBLE);
        if (playerImgActions != null) playerImgActions.setVisibility(View.VISIBLE);
        if (watchSiblings == null || watchSiblings.isEmpty()) {
            playerThumbsScroll.setVisibility(View.GONE);
            return;
        }
        int size = dp(46);
        int gap = dp(4);
        // 以前写死只渲染前 80 张，图片多的用户会觉得「缩略图不全」，这里铺满整批
        for (int i = 0; i < watchSiblings.size(); i++) {
            final int pos = i;
            MediaItem m = watchSiblings.get(i);
            FrameLayout cell = new FrameLayout(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.rightMargin = gap;
            cell.setLayoutParams(lp);
            if (i == watchIndex) cell.setBackgroundResource(R.drawable.thumb_ring);

            ImageView iv = new ImageView(this);
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT);
            if (i == watchIndex) ilp.setMargins(dp(2), dp(2), dp(2), dp(2));
            iv.setLayoutParams(ilp);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundColor(0xFF1A1A1A);
            loadMediaThumb(iv, m);
            cell.addView(iv);

            // 缩略图只叠时长，不显示文件名 / 路径这类文件信息；照片没有时长就不加
            if (m.duration > 0) {
                TextView d = new TextView(this);
                d.setText(fmtTime((int) m.duration));
                d.setTextSize(9);
                d.setTextColor(0xFFFFFFFF);
                d.setBackgroundColor(0x99000000);
                d.setPadding(dp(3), 0, dp(3), 0);
                FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT);
                dlp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.END;
                dlp.setMargins(0, 0, dp(2), dp(2));
                d.setLayoutParams(dlp);
                cell.addView(d);
            }

            cell.setOnClickListener(v -> {
                if (pos == watchIndex) return;
                switchWatchImage(pos);
            });
            playerThumbs.addView(cell);
        }
        if (watchIndex > 0) {
            final int idx = watchIndex;
            playerThumbsScroll.post(() -> {
                try {
                    View child = playerThumbs.getChildAt(Math.min(idx, playerThumbs.getChildCount() - 1));
                    if (child != null) {
                        playerThumbsScroll.smoothScrollTo(
                                Math.max(0, child.getLeft() - dp(30)), 0);
                    }
                } catch (Throwable ignored) {
                }
            });
        }
    }

    // ---------------- 观看层里的分享 / 信息 / 删除 / 更多 ----------------

    private MediaItem currentWatchItem() {
        if (watchSiblings == null || watchIndex < 0 || watchIndex >= watchSiblings.size()) return null;
        return watchSiblings.get(watchIndex);
    }

    private void shareCurrentMedia() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            String src = watchSource == null ? "" : watchSource;
            if (src.startsWith("content://")) {
                send.setType(playerType == TYPE_VIDEO ? "video/*"
                        : playerType == TYPE_AUDIO ? "audio/*" : "image/*");
                send.putExtra(Intent.EXTRA_STREAM, Uri.parse(src));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else if (watchLocal && new File(src).exists()) {
                // Android 7+ 不允许把 file:// 放进 Intent，否则接收方一打开就崩。
                // 下载目录已在 file_paths.xml 的 external-files-path 里，走 FileProvider。
                Uri shareUri = FileProvider.getUriForFile(this,
                        getPackageName() + ".fileprovider", new File(src));
                send.setType(playerType == TYPE_VIDEO ? "video/*"
                        : playerType == TYPE_AUDIO ? "audio/*" : "image/*");
                send.putExtra(Intent.EXTRA_STREAM, shareUri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, watchTitle + "\n" + src);
            }
            startActivity(Intent.createChooser(send, "分享到"));
        } catch (Throwable t) {
            Toast.makeText(this, "分享失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showCurrentMediaInfo() {
        MediaItem m = currentWatchItem();
        StringBuilder sb = new StringBuilder();
        sb.append("名称：").append(watchTitle == null ? "未命名" : watchTitle).append("\n");
        String kind = playerType == TYPE_VIDEO ? "视频" : playerType == TYPE_AUDIO ? "音频" : "图片";
        sb.append("类型：").append(kind).append("\n");
        if (m != null && m.size > 0) sb.append("大小：").append(humanSize(m.size)).append("\n");
        if (m != null && m.duration > 0) sb.append("时长：").append(fmtTime((int) m.duration)).append("\n");
        String src = watchSource == null ? "" : watchSource;
        sb.append(watchLocal || src.startsWith("content://") ? "位置：" : "链接：");
        sb.append(src.startsWith("content://") ? "手机媒体库" : src);
        // playerSub 顶部虽然隐藏，仍保存着「时长 · 分辨率 · 体积」，信息弹窗在这里复用
        if (playerSub != null && playerSub.getText().length() > 0) {
            sb.append("\n详情：").append(playerSub.getText());
        }
        dialogBuilder()
                .setTitle("信息")
                .setMessage(sb.toString())
                .setPositiveButton("好", null)
                .show();
    }

    private void deleteCurrentMedia() {
        MediaItem m = currentWatchItem();
        if (m == null || !(m.source.startsWith("content://") || new File(m.source).exists())) {
            Toast.makeText(this, "远程文件无法删除，请先下载到本地", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean toTrash = !m.source.startsWith("content://")
                && isUnderDownloadDir(new File(m.source));
        dialogBuilder()
                .setTitle(toTrash ? "移入回收站" : "删除文件")
                .setMessage(toTrash
                        ? "确定将「" + m.name + "」移入回收站？可在 存储管理 → 回收站 恢复。"
                        : "确定删除「" + m.name + "」？删除后不可恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton(toTrash ? "移入回收站" : "删除", (d, w) -> {
                    boolean ok;
                    try {
                        if (m.source.startsWith("content://")) {
                            ok = getContentResolver().delete(Uri.parse(m.source), null, null) > 0;
                        } else if (toTrash) {
                            ok = moveToTrash(new File(m.source), m.name);
                            if (ok) forgetPlaybackKey(m.source);
                        } else {
                            ok = new File(m.source).delete();
                        }
                    } catch (Throwable t) {
                        ok = false;
                    }
                    Toast.makeText(this, ok ? (toTrash ? "已移入回收站" : "已删除")
                                    : "删除失败（可能没有权限）",
                            Toast.LENGTH_SHORT).show();
                    if (ok) {
                        refreshStorage();
                        exitWatch();
                        localFiles.remove(m);
                        videoFiles.remove(m);
                        saveScanCache(localFiles);
                        renderLocal();
                    }
                })
                .show();
    }

    private void showWatchMoreMenu() {
        if (watchingAvatar) {
            dialogBuilder()
                    .setTitle("头像")
                    .setItems(new CharSequence[]{"更换头像", "恢复默认头像"}, (d, which) -> {
                        exitWatch();
                        if (which == 0) pickAvatar();
                        else clearAvatar();
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        java.util.List<CharSequence> items = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        if (playerType == TYPE_VIDEO) {
            items.add("保存当前画面");
            actions.add(this::saveSnapshot);
            items.add("截取 15 秒片段");
            actions.add(() -> saveClip(15_000_000L));
        }
        // 视频 / 音频不再靠点画面唤出相册底栏，本机的分享 / 信息 / 删除收进这里
        final boolean mediaLocal = watchLocal && playerType != TYPE_IMAGE;
        if (mediaLocal) {
            items.add("分享");
            actions.add(this::shareCurrentMedia);
            items.add("查看信息");
            actions.add(this::showCurrentMediaInfo);
        }
        items.add("用其他应用打开");
        actions.add(() -> {
            try {
                MediaItem m = currentWatchItem();
                Intent i = new Intent(Intent.ACTION_VIEW);
                String src = watchSource == null ? "" : watchSource;
                int type = m != null && m.type >= 0 ? m.type : playerType;
                String mime = type == TYPE_VIDEO ? "video/*"
                        : type == TYPE_AUDIO ? "audio/*" : "image/*";
                if (src.startsWith("content://")) {
                    i.setDataAndType(Uri.parse(src), mime);
                } else if (src.startsWith("http://") || src.startsWith("https://")) {
                    i.setDataAndType(Uri.parse(src), mime);
                } else {
                    // 本地下载文件同样不能暴露 file://，否则接收方打开即崩
                    i.setDataAndType(FileProvider.getUriForFile(this,
                            getPackageName() + ".fileprovider", new File(src)), mime);
                }
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(i);
            } catch (Throwable t) {
                Toast.makeText(this, "没有可打开该文件的应用", Toast.LENGTH_SHORT).show();
            }
        });
        items.add("重新加载");
        actions.add(() -> {
            String src = watchSource;
            int type = playerType;
            String title = watchTitle;
            boolean local = watchLocal;
            List<MediaItem> sib = watchSiblings;
            int idx = watchIndex;
            openPlayer(src, type, title, local, sib, idx);
        });
        if (mediaLocal) {
            items.add("删除");
            actions.add(this::deleteCurrentMedia);
        }
        items.add("退出观看");
        actions.add(this::exitWatch);
        dialogBuilder()
                .setItems(items.toArray(new CharSequence[0]), (d, picked) -> {
                    if (picked >= 0 && picked < actions.size()) actions.get(picked).run();
                })
                .show();
    }

    // ---------------- 图片缩放 ----------------

    private void setupImageZoom() {
        imageScaleDetector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector d) {
                        setImageScale(imageScale * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                        return true;
                    }
                });
        imageGestureDetector = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(MotionEvent e) {
                        // 单击画面：唤出 / 收起顶部标题与底部缩略图条
                        toggleImageChrome();
                        return true;
                    }

                    @Override
                    public void onLongPress(MotionEvent e) {
                        // 长按画面：更多（头像在这里改头像 / 恢复默认）
                        showWatchMoreMenu();
                    }

                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        float base = imageBaseScale();
                        if (imageScale > base + 0.02f) resetImageZoom();
                        else setImageScale(base * 2.6f, e.getX(), e.getY());
                        return true;
                    }

                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                        if (imageScale > imageBaseScale() + 0.02f) {
                            imageTx -= dx;
                            imageTy -= dy;
                            clampImageTranslation();
                            applyImageMatrix();
                        }
                        return true;
                    }

                    @Override
                    public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                        // 翻页已经不在这里做了：左右滑动改成跟手拖动（见 handleWatchTouch），
                        // 两处都处理会一次划动翻两页
                        return false;
                    }
                });
        playerImage.setOnTouchListener((v, ev) -> {
            if (playerType != TYPE_IMAGE) return false;
            if (imageScaleDetector != null) imageScaleDetector.onTouchEvent(ev);
            if (imageGestureDetector != null) imageGestureDetector.onTouchEvent(ev);
            return handleWatchTouch(ev);
        });
    }

    // ---------------- 图片左右滑动（跟手） ----------------

    /**
     * 横滑判定阈值。系统 getScaledTouchSlop 在多数机器上只有 8dp，
     * 手指按住不动时那点抖动就会越线，于是一动不动屏幕自己往左右挪。
     * 这里取「12dp 与 1.6 倍 touchSlop 的较大值」，并额外要求横向位移
     * 明显大于纵向（见 handleWatchTouch），两个条件都满足才算真的要翻页。
     */
    private float swipeSlopPx() {
        if (swipeSlop <= 0f) {
            int ts = ViewConfiguration.get(this).getScaledTouchSlop();
            swipeSlop = Math.max(dp(12), ts * 1.6f);
        }
        return swipeSlop;
    }

    /**
     * 视频 / 音频（以及相册模式下的任何媒体）整层跟手翻页。
     *
     * 图片走的是 playerImage 上的 handleWatchTouch（要配合双指缩放），
     * 视频没有可拖的位图，就把 player_stage 整层跟着手指走：
     * 松手超过屏宽 22% 落定，切下一条时从反方向滑进来，避免中间黑一帧。
     */
    private void setupStageSwipe(final View.OnClickListener tapToggle) {
        if (playerStage == null) return;
        View.OnTouchListener listener = (v, ev) -> {
            // 图片交给 playerImage 的缩放 + 跟手翻页；视频/音频统一在这里处理。
            if (playerType == TYPE_IMAGE) return false;
            final boolean canSwipe = watchSiblings != null && watchSiblings.size() >= 2;
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (canSwipe && swipePending != 0) settleSwipeNow();
                    stageDownX = ev.getX();
                    stageDownY = ev.getY();
                    stageDownTime = System.currentTimeMillis();
                    stageSwiping = false;
                    stageCancel = false;
                    stageDir = 0;
                    stageGesture = GESTURE_NONE;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (stageCancel && stageGesture == GESTURE_NONE) return true;
                    float dx = ev.getX() - stageDownX;
                    float dy = ev.getY() - stageDownY;
                    if (stageGesture == GESTURE_NONE && !stageSwiping) {
                        float slop = swipeSlopPx();
                        if (Math.abs(dx) < slop && Math.abs(dy) < slop) return true;
                        if (Math.abs(dy) > Math.abs(dx) * 1.15f) {
                            // 左半屏调亮度，右半屏调音量；和主流播放器一致。
                            beginStageVerticalGesture(ev.getX());
                        } else if (canSwipe) {
                            stageDir = dx < 0 ? 1 : -1;
                            stageSwiping = true;
                        } else {
                            // 单条视频没有「上一条 / 下一条」可翻，横滑改成快进快退。
                            beginStageSeek();
                        }
                    }
                    if (stageGesture == GESTURE_BRIGHTNESS) {
                        updateStageBrightness(dy);
                        return true;
                    }
                    if (stageGesture == GESTURE_VOLUME) {
                        updateStageVolume(dy);
                        return true;
                    }
                    if (stageGesture == GESTURE_SEEK) {
                        updateStageSeek(dx);
                        return true;
                    }
                    if (stageSwiping) {
                        float move = canStep(stageDir) ? dx : dx * 0.3f;
                        playerStage.setTranslationX(move * 0.72f);
                        return true;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    long dt = System.currentTimeMillis() - stageDownTime;
                    final boolean up = ev.getActionMasked() == MotionEvent.ACTION_UP;
                    if (stageGesture != GESTURE_NONE) {
                        finishStageGesture(up);
                        return true;
                    }
                    if (!stageSwiping) {
                        // 没滑成：手动补一次点击 / 长按，否则控制条唤出会失灵
                        if (!stageCancel && up) {
                            if (dt >= 600) v.performLongClick();
                            else handleStageTap(tapToggle);
                        }
                        playerStage.animate().cancel();
                        playerStage.setTranslationX(0f);
                        return true;
                    }
                    float w = Math.max(1f, playerStage.getWidth());
                    float total = ev.getX() - stageDownX;
                    boolean atEdge = !canStep(stageDir);
                    if (atEdge && Math.abs(total) > w * 0.1f) hintEdge(stageDir < 0);
                    stageSwiping = false;
                    if (!atEdge && Math.abs(total) > w * 0.22f) {
                        commitStageSwipe(stageDir);
                    } else {
                        playerStage.animate().translationX(0f).setDuration(150).start();
                    }
                    return true;
                }
                default:
                    return false;
            }
        };
        // VideoView / ExoPlayer / 音频层自己带着点击监听，会先把事件吃掉，
        // 所以同一套手势要挂到所有播放层上，否则只有黑边能滑、画面本身滑不动。
        playerStage.setOnTouchListener(listener);
        if (playerVideo != null) playerVideo.setOnTouchListener(listener);
        if (playerExo != null) playerExo.setOnTouchListener(listener);
        playerAudio.setOnTouchListener(listener);
    }

    /** 短按延迟 280ms 执行：给双击留判定窗口，双击切播放 / 暂停。 */
    private void handleStageTap(final View.OnClickListener tapToggle) {
        long now = SystemClock.uptimeMillis();
        if (now - lastStageTapAt < 300) {
            ui.removeCallbacks(stageSingleTap);
            lastStageTapAt = 0;
            togglePlay();
            showPlayerOverlay();
            return;
        }
        lastStageTapAt = now;
        if (stageSingleTap == null) {
            stageSingleTap = () -> {
                if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
                    toggleWatchChrome();
                }
            };
        }
        ui.removeCallbacks(stageSingleTap);
        if (tapToggle != null) ui.postDelayed(stageSingleTap, 280);
    }

    private void beginStageVerticalGesture(float x) {
        stageCancel = true;
        if (x < playerStage.getWidth() / 2f) {
            stageGesture = GESTURE_BRIGHTNESS;
            float sysValue = 0.5f;
            try {
                int sys = android.provider.Settings.System.getInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS, 128);
                sysValue = Math.max(0.05f, Math.min(1f, sys / 255f));
            } catch (Throwable ignored) { }
            float current = -1f;
            try { current = getWindow().getAttributes().screenBrightness; } catch (Throwable ignored) { }
            stageGestureStartValue = current >= 0f ? current : sysValue;
        } else {
            stageGesture = GESTURE_VOLUME;
            stageGestureStartValue = playVolume;
        }
    }

    private void updateStageBrightness(float dy) {
        float v = Math.max(0.05f, Math.min(1f,
                stageGestureStartValue - dy / Math.max(1f, playerStage.getHeight())));
        try {
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = v;
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) { }
        showGestureHint("亮度 " + Math.round(v * 100) + "%");
    }

    private void updateStageVolume(float dy) {
        if (silentMode) {
            showGestureHint("已开启一键静音");
            return;
        }
        float v = Math.max(0f, Math.min(1f,
                stageGestureStartValue - dy / Math.max(1f, playerStage.getHeight())));
        playVolume = v;
        try {
            if (exoActive && exoPlayer != null) exoPlayer.setVolume(effectiveVolume());
            else if (currentMp != null) currentMp.setVolume(effectiveVolume(), effectiveVolume());
        } catch (Throwable ignored) { }
        int pct = Math.round(v * 100);
        if (playerVolume != null) playerVolume.setProgress(pct);
        if (playerVolumeVal != null) playerVolumeVal.setText(pct + "%");
        showGestureHint("音量 " + pct + "%");
    }

    private void beginStageSeek() {
        int duration = currentPlaybackDuration();
        if (duration <= 0) return;
        stageCancel = true;
        stageGesture = GESTURE_SEEK;
        stageGestureStartPosition = currentPlaybackPosition();
        stageGestureStartValue = duration;
        stageGestureLastSeekAt = 0;
    }

    private void updateStageSeek(float dx) {
        int duration = (int) stageGestureStartValue;
        if (duration <= 0) return;
        // 一条屏幕宽度最多对应 2 分钟：长视频不会轻轻一划就跳到结尾。
        long span = Math.min(duration, 120000);
        long delta = (long) (dx / Math.max(1f, playerStage.getWidth()) * span);
        long target = Math.max(0, Math.min(duration, stageGestureStartPosition + delta));
        long now = SystemClock.uptimeMillis();
        if (now - stageGestureLastSeekAt >= 90) {
            stageGestureLastSeekAt = now;
            seekWatchTo((int) target);
        }
        String sign = delta >= 0 ? "+" : "-";
        showGestureHint(fmtTime((int) target) + " / " + fmtTime(duration)
                + "  " + sign + fmtTime((int) Math.abs(delta)));
    }

    private void finishStageGesture(boolean commit) {
        if (stageGesture == GESTURE_SEEK && !commit) {
            // 手势被取消：回到按下时的位置，不能把画面留在半路。
            seekWatchTo((int) stageGestureStartPosition);
        }
        stageGesture = GESTURE_NONE;
        stageCancel = false;
        hideGestureHintDelayed();
    }

    private void seekWatchTo(int ms) {
        try {
            if (exoActive && exoPlayer != null) exoPlayer.seekTo(ms);
            else if (playerVideo != null && playerVideo.getVisibility() == View.VISIBLE) playerVideo.seekTo(ms);
            else if (currentMp != null) currentMp.seekTo(ms);
        } catch (Throwable ignored) { }
    }

    private void showGestureHint(String text) {
        if (playerGestureHint == null) return;
        playerGestureHint.setText(text);
        playerGestureHint.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideGestureHint);
        ui.postDelayed(hideGestureHint, 900);
    }

    private void hideGestureHintDelayed() {
        if (playerGestureHint == null) return;
        ui.removeCallbacks(hideGestureHint);
        ui.postDelayed(hideGestureHint, 600);
    }

    private final Runnable hideGestureHint = () -> {
        if (playerGestureHint != null) playerGestureHint.setVisibility(View.GONE);
    };

    /** 视频 / 音频落定：整层滑出去 → 在反方向就位 → 换内容 → 滑回来 */
    private void commitStageSwipe(int dir) {
        float w = Math.max(1f, playerStage.getWidth());
        final int target = watchIndex + dir;
        if (watchSiblings == null || target < 0 || target >= watchSiblings.size()) {
            playerStage.animate().translationX(0f).setDuration(150).start();
            return;
        }
        playerStage.animate().cancel();
        // 下一格是图片，且已经预解码过：先把它交给 openPlayer，落定时能立刻上屏
        MediaItem lookahead = watchSiblings.get(target);
        int lookType = lookahead.type >= 0 ? lookahead.type : guessType(lookahead.name);
        if (lookType == TYPE_IMAGE) {
            Bitmap cached = swipeCache.get(target);
            if (cached != null && !cached.isRecycled()) {
                seedImageBitmap = cached;
                seedImageSource = lookahead.source;
            }
        }
        playerStage.animate().translationX(-dir * w).setDuration(150)
                .withEndAction(() -> {
                    MediaItem m = watchSiblings.get(target);
                    int t = m.type >= 0 ? m.type : guessType(m.name);
                    // 先放到来的那一侧，再换内容，最后滑进正中：
                    // 这样切换过程中屏幕里始终有画面在动，不会闪一下黑
                    playerStage.setTranslationX(dir * w);
                    openPlayer(m.source, t, m.name, true, watchSiblings, target);
                    playerStage.animate().translationX(0f).setDuration(180).start();
                })
                .start();
    }

    /**
     * 跟手翻页：手指往哪拖，当前图就往哪走，下一张（或上一张）从另一侧跟进来，
     * 松手按位移决定落定还是回弹。以前是 fling 一甩就瞬间换图，看不到过程。
     *
     * @return true 表示本手势已被处理
     */
    private boolean handleWatchTouch(MotionEvent ev) {
        boolean zoomed = imageScale > imageBaseScale() + 0.02f;
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // 上一次落定的 190ms 动画还没跑完就又按下：立刻结账。
                // 否则两次 commitSwipe 会前后脚改 watchIndex，索引错位后位图跟着错，直接崩。
                if (swipePending != 0) settleSwipeNow();
                // 上一轮的回弹动画必须停掉并把位移归零：它还在跑的时候新一次拖动会
                // 和它抢同一个位置，两帧两个值，就是那个「一直闪」。
                cancelSwipeAnim();
                swipeOffset = 0f;
                applySwipeVisual();
                swipeDx = 0f;
                swipeLocked = false;
                swipeRejected = false;
                pendingAdvance = 0;
                swipeDirection = 0;
                swipeDownX = ev.getX();
                swipeDownY = ev.getY();
                // 速度追踪：松手时靠它判断「甩」出去还是弹回，相册那种跟手感来自这里
                try {
                    if (swipeVelocity != null) swipeVelocity.recycle();
                    swipeVelocity = VelocityTracker.obtain();
                    swipeVelocity.addMovement(ev);
                } catch (Throwable ignored) {
                    swipeVelocity = null;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (swipeVelocity != null) {
                    try {
                        swipeVelocity.addMovement(ev);
                    } catch (Throwable ignored) {
                    }
                }
                if (zoomed || watchSiblings == null || watchSiblings.size() < 2) return true;
                float dx = ev.getX() - swipeDownX;
                float dy = ev.getY() - swipeDownY;
                if (!swipeLocked) {
                    // 本次手势已经判成竖向：后面手指再怎么左右晃也不翻页
                    if (swipeRejected) return true;
                    float slop = swipeSlopPx();
                    if (Math.abs(dx) < slop) {
                        if (Math.abs(dy) > slop * 1.2f) swipeRejected = true;
                        return true;
                    }
                    // 竖向分量明显更大：这是上下滑动（看图时常见），不抢
                    if (Math.abs(dx) < Math.abs(dy) * 1.6f) {
                        swipeRejected = true;
                        return true;
                    }
                    swipeLocked = true;
                    swipeDirection = dx < 0 ? 1 : -1;
                    beginSwipe(swipeDirection);
                }
                swipeDx = dx;
                applySwipeOffset(dx);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (swipeLocked) {
                    float w = Math.max(1f, playerImage.getWidth());
                    boolean atEdge = !canStep(swipeDirection);
                    float vx = 0f;
                    if (swipeVelocity != null) {
                        try {
                            swipeVelocity.addMovement(ev);
                            swipeVelocity.computeCurrentVelocity(1000, 6000f);
                            vx = swipeVelocity.getXVelocity();
                        } catch (Throwable ignored) {
                            vx = 0f;
                        }
                    }
                    // 甩得快就算没拖到 18% 也翻页；慢慢拖则要过 18% 才翻
                    boolean fling = Math.abs(vx) > 900f && (!atEdge);
                    boolean commit = !atEdge && (Math.abs(swipeDx) > w * 0.18f || fling);
                    // 拖到尽头给一句提示，不然只有回弹会让人以为卡住了
                    if (atEdge && Math.abs(swipeDx) > w * 0.12f) hintEdge(swipeDirection < 0);
                    finishSwipe(commit);
                    swipeLocked = false;
                    swipeDx = 0f;
                }
                return true;
            default:
                return true;
        }
    }

    private boolean canStep(int dir) {
        if (watchSiblings == null || watchIndex < 0) return false;
        int next = watchIndex + dir;
        return next >= 0 && next < watchSiblings.size();
    }

    /** 打开图片或落定后，提前解好前后两张 1600px 邻图 */
    private void preloadSwipeNeighbors() {
        if (watchSiblings == null || watchIndex < 0) return;
        int prev = watchIndex - 1;
        int next = watchIndex + 1;
        clearSwipeCacheExcept(prev, next);
        if (prev >= 0) preloadSwipeBitmap(prev);
        if (next < watchSiblings.size()) preloadSwipeBitmap(next);
    }

    private void clearSwipeCacheExcept(int keepA, int keepB) {
        for (int i = swipeCache.size() - 1; i >= 0; i--) {
            int key = swipeCache.keyAt(i);
            if (key == keepA || key == keepB) continue;
            Bitmap bmp = swipeCache.valueAt(i);
            swipeCache.removeAt(i);
            if (bmp != null && bmp != watchSwipeBitmap && bmp != watchImageBitmap) {
                recycleQuiet(bmp);
            }
        }
    }

    private void preloadSwipeBitmap(final int pos) {
        if (watchSiblings == null || pos < 0 || pos >= watchSiblings.size()) return;
        if (swipeCache.get(pos) != null) return;
        MediaItem m = watchSiblings.get(pos);
        if (m == null) return;
        int type = m.type >= 0 ? m.type : guessType(m.name);
        if (type != TYPE_IMAGE && type != TYPE_VIDEO) return;   // 音频没有可取的预览画面
        final String src = m.source;
        if (src == null || src.isEmpty()) return;
        final boolean isContent = src.startsWith("content://");
        final int srcType = type;
        swipePool.execute(() -> {
            Bitmap b = srcType == TYPE_IMAGE
                    ? (isContent ? decodeContentImage(src, 1600) : decodeSampled(new File(src), 1600))
                    : videoCoverFrame(src, isContent);
            if (b == null) return;
            ui.post(() -> {
                // 看视频时也要留着相邻页的预览：从视频划回图片、或划到下一个视频都靠它
                if (watchSiblings == null || watchIndex < 0
                        || Math.abs(pos - watchIndex) > 1) {
                    recycleQuiet(b);
                    return;
                }
                if (swipeCache.get(pos) != null) {
                    recycleQuiet(b);
                    return;
                }
                swipeCache.put(pos, b);
            });
        });
    }

    /** 相邻图的那一层：加在主图下面，拖动时两张图并排出现 */
    private ImageView ensureSwipeView() {
        if (watchSwipeImage != null) return watchSwipeImage;
        if (playerImage == null || !(playerImage.getParent() instanceof ViewGroup)) return null;
        ViewGroup parent = (ViewGroup) playerImage.getParent();
        ImageView iv = new ImageView(this);
        iv.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setBackgroundColor(Color.BLACK);
        iv.setVisibility(View.GONE);
        iv.setClickable(false);
        iv.setFocusable(false);
        int idx = parent.indexOfChild(playerImage);
        parent.addView(iv, idx < 0 ? 0 : idx, iv.getLayoutParams());
        watchSwipeImage = iv;
        return iv;
    }

    /** 开始拖动：把相邻图放到对应一侧并开始解码 */
    private void beginSwipe(int dir) {
        ImageView edge = ensureSwipeView();
        if (edge == null) return;
        // 高刷屏上每帧重绘一张几千万像素的图，栅格化跟不上就会出现「隔帧闪」；
        // 拖动期间给主图挂一层硬件层，内容直接复用上一帧纹理，跟手才稳。
        try {
            playerImage.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        } catch (Throwable ignored) {
        }
        // 主图这层底色是不透明黑。位移走的是矩阵（挪内容，不挪这一层），
        // 黑底留在原地就会把下面那层相邻图整块盖住，于是拖动时看不到「即将滑到的图」。
        // 拖动期间放开底色，让相邻图从被挪空的那一侧透出来；松手复位再补回黑色。
        playerImage.setBackgroundColor(Color.TRANSPARENT);
        int target = watchIndex + dir;
        float w = Math.max(1f, playerImage.getWidth());
        // 先无条件断开上一张的引用。上一张的位图可能已经在落定后被主图接管并 recycle 了，
        // 这时候只要 View 还拿着它、还被显示出来，绘制线程就会抛
        // "Cannot draw a recycled bitmap" —— 这是本次闪退的直接原因。
        edge.setImageDrawable(null);
        edge.setTranslationX(dir > 0 ? w : -w);
        if (target < 0 || target >= watchSiblings.size()) {
            // 到头了：这一侧没有图，只让主图跟着走一点做反馈
            edge.setVisibility(View.VISIBLE);
            watchSwipeIndex = -1;
            return;
        }
        if (watchSwipeIndex == target && watchSwipeBitmap != null
                && !watchSwipeBitmap.isRecycled()) {
            // 上一轮回弹时解出来的还留着，直接贴上去，省一次解码
            edge.setImageBitmap(watchSwipeBitmap);
            edge.setVisibility(View.VISIBLE);
            return;
        }
        Bitmap cached = swipeCache.get(target);
        if (cached != null && !cached.isRecycled()) {
            // 预解码命中：拖动一开始就能看到邻图，不用等磁盘解码
            swipeCache.remove(target);
            Bitmap old = watchSwipeBitmap;
            watchSwipeBitmap = cached;
            watchSwipeIndex = target;
            edge.setImageBitmap(cached);
            edge.setVisibility(View.VISIBLE);
            if (old != null && old != cached) recycleQuiet(old);
            return;
        }
        // 还没解码：先别显形（黑底闪一下也是「闪烁」），等位图回来自动滑进来
        edge.setVisibility(View.INVISIBLE);
        loadSwipeImage(target);
    }

    /** 后台解码相邻图（1600px 够拖动时看清内容，比主图的 2400 更快） */
    private void loadSwipeImage(final int pos) {
        final int token = ++watchSwipeToken;
        watchSwipeIndex = pos;
        MediaItem m = watchSiblings.get(pos);
        int type = m.type >= 0 ? m.type : guessType(m.name);
        if (type != TYPE_IMAGE) {
            final String vsrc = m.source;
            // 相邻不是图片时先摆一张占位（视频播放键 / 音频音符）。
            // 以前这里要么等首帧解码、要么干脆不显示，于是「从图片划到视频/音频」
            // 永远缺一张邻页，松手只能回弹 —— 这就是划不过去的原因。
            showSwipePlaceholder(pos, type == TYPE_VIDEO ? R.drawable.ic_play : R.drawable.ic_audio);
            if (type == TYPE_VIDEO && vsrc != null && !vsrc.isEmpty()) {
                final boolean vContent = vsrc.startsWith("content://");
                swipePool.execute(() -> {
                    Bitmap b = videoCoverFrame(vsrc, vContent);
                    ui.post(() -> landSwipeBitmap(token, b));
                });
            }
            return;
        }
        final String src = m.source;
        final boolean isContent = src != null && src.startsWith("content://");
        swipePool.execute(() -> {
            Bitmap b;
            if (isContent) b = decodeContentImage(src, 1600);
            else b = decodeSampled(new File(src), 1600);
            ui.post(() -> landSwipeBitmap(token, b));
        });
    }

    /** 相邻页是非图片时用的占位图：有内容就不会触发「回弹等待」，松手能正常翻页 */
    private void showSwipePlaceholder(int target, int iconRes) {
        ImageView edge = watchSwipeImage;
        if (edge == null) return;
        watchSwipeIndex = target;
        edge.setImageResource(iconRes);
        edge.setVisibility(View.VISIBLE);
        if (swipeLocked && swipeDirection != 0) applySwipeOffset(swipeDx);
    }

    /** 相邻页位图到位：贴图 / 跟手 / 补格，三处共用 */
    private void landSwipeBitmap(int token, Bitmap got) {
        if (token != watchSwipeToken || watchSwipeImage == null) {
            if (got != null) recycleQuiet(got);
            return;
        }
        Bitmap old = watchSwipeBitmap;
        watchSwipeBitmap = got;
        if (got != null && !got.isRecycled()) {
            watchSwipeImage.setImageBitmap(got);
            if (swipeLocked && swipeDirection != 0) {
                // 手指还按着：贴到当前跟手位置
                watchSwipeImage.setVisibility(View.VISIBLE);
                applySwipeOffset(swipeDx);
            } else if (pendingAdvance != 0) {
                // 松手时这一页还没准备好，先回弹了：一到位就立刻补上，
                // 直接换、不做动画，免得「滑到黑屏上再冒出一张图」
                int dir = pendingAdvance;
                pendingAdvance = 0;
                swipeDirection = dir;
                commitSwipe();
            }
        }
        if (old != null && old != got) recycleQuiet(old);
    }

    /** 视频第一帧，用作相邻页预览；取不到返回 null */
    private Bitmap videoCoverFrame(String src, boolean isContent) {
        return videoFrameAt(src, isContent, 0);
    }

    /** 取指定时间点的画面帧，用于「保存当前画面」；时间单位微秒。 */
    private Bitmap videoFrameAt(String src, boolean isContent, long timeUs) {
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            if (isContent) r.setDataSource(this, Uri.parse(src));
            else r.setDataSource(src);
            Bitmap full = r.getFrameAtTime(Math.max(0, timeUs),
                    android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (full == null) return null;
            int w = full.getWidth();
            if (w > 1600 && w > 0) {
                int nh = Math.max(1, Math.round(full.getHeight() * 1600f / w));
                Bitmap s = Bitmap.createScaledBitmap(full, 1600, nh, true);
                if (s != full) full.recycle();
                return s;
            }
            return full;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 保存当前帧到图片目录，并通知系统媒体库扫描。 */
    private void saveSnapshot() {
        final String src = watchSource;
        if (src == null || src.isEmpty() || playerType == TYPE_IMAGE) {
            Toast.makeText(this, "当前媒体没有可保存的画面", Toast.LENGTH_SHORT).show();
            return;
        }
        final long timeUs = currentPositionUs();
        final boolean content = src.startsWith("content://") || src.startsWith("file://");
        new Thread(() -> {
            Bitmap b = videoFrameAt(src, content, timeUs);
            if (b == null) {
                ui.post(() -> Toast.makeText(this, "取帧失败", Toast.LENGTH_SHORT).show());
                return;
            }
            File out = new File(mediaOutputDir(), "截图-" + System.currentTimeMillis() + ".jpg");
            try (java.io.OutputStream os = new java.io.FileOutputStream(out)) {
                b.compress(Bitmap.CompressFormat.JPEG, 92, os);
                b.recycle();
                sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(out)));
                ui.post(() -> Toast.makeText(this, "已保存截图：" + out.getName(), Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                ui.post(() -> Toast.makeText(this, "保存失败：" + t.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }, "vsp-snapshot").start();
    }

    /** 截取当前位置起 15 秒片段；在线流不支持时用原文件地址。 */
    private void saveClip(final long durationUs) {
        final String src = watchSource;
        if (src == null || src.isEmpty() || playerType != TYPE_VIDEO) {
            Toast.makeText(this, "只有视频可以截取片段", Toast.LENGTH_SHORT).show();
            return;
        }
        final long startUs = Math.max(0, currentPositionUs());
        new Thread(() -> {
            File out = new File(mediaOutputDir(), "片段-" + System.currentTimeMillis() + ".mp4");
            boolean ok = MediaUtil.clip(getApplicationContext(), src, out.getAbsolutePath(),
                    startUs, startUs + durationUs);
            final boolean result = ok && out.length() > 0;
            ui.post(() -> {
                if (result) {
                    sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(out)));
                    Toast.makeText(this, "已保存片段：" + out.getName(), Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "截取失败：该源可能不支持本地片段复制", Toast.LENGTH_LONG).show();
                }
            });
        }, "vsp-clip").start();
    }

    private long currentPositionUs() {
        try {
            if (exoPlayer != null) return exoPlayer.getCurrentPosition() * 1000L;
            if (playerType == TYPE_VIDEO && playerVideo != null) return playerVideo.getCurrentPosition() * 1000L;
            if (playerType == TYPE_AUDIO && currentMp != null) return currentMp.getCurrentPosition() * 1000L;
        } catch (Throwable ignored) { }
        return 0;
    }

    /** 快捷键：空格播放/暂停，左右键 10 秒，F 全屏，S 截图。 */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (playerPanel != null && playerPanel.getParent() != null) {
            try {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_SPACE:
                        togglePlay(); return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        seekBy(-10_000L); return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        seekBy(10_000L); return true;
                    case KeyEvent.KEYCODE_F:
                        enterFullPlay(); return true;
                    case KeyEvent.KEYCODE_S:
                        saveSnapshot(); return true;
                    case KeyEvent.KEYCODE_MEDIA_PLAY:
                        resumePlaybackFromControl(); return true;
                    case KeyEvent.KEYCODE_MEDIA_PAUSE:
                        pausePlaybackForFocus(); return true;
                    case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    case KeyEvent.KEYCODE_HEADSETHOOK:
                        togglePlay(); return true;
                    case KeyEvent.KEYCODE_MEDIA_NEXT:
                        stepPlayQueue(1, true); return true;
                    case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                        stepPlayQueue(-1, true); return true;
                    case KeyEvent.KEYCODE_MEDIA_STOP:
                        exitWatch(); return true;
                }
            } catch (Throwable ignored) { }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void seekBy(long deltaUs) {
        try {
            if (exoPlayer != null) {
                exoPlayer.seekTo(exoPlayer.getCurrentPosition() + deltaUs / 1000L);
            } else if (playerType == TYPE_VIDEO && playerVideo != null) {
                playerVideo.seekTo((int) (playerVideo.getCurrentPosition() + deltaUs / 1000L));
            } else if (currentMp != null) {
                currentMp.seekTo((int) (currentMp.getCurrentPosition() + deltaUs / 1000L));
            }
            showPlayerOverlay();
        } catch (Throwable ignored) { }
    }

    /**
     * 拖动中：主图跟着手指，相邻图贴着它一起走。
     *
     * 位移只存进 swipeOffset 一个变量，主图由 applyImageMatrix() 写进矩阵、
     * 相邻层由 applySwipeVisual() 写 translationX —— 两条都是同一个函数在写，
     * 没有第二个人（ViewPropertyAnimator）在每帧覆盖同一个属性。
     * 之前画面以 30Hz 在相差 48px 的两个位置之间跳，就是两个写入者互相覆盖造成的。
     */
    private void applySwipeOffset(float dx) {
        cancelSwipeAnim();
        swipeOffset = canStep(swipeDirection) ? dx : dx * 0.32f;
        applySwipeVisual();
    }

    /** 唯一写「主图 + 相邻层」位置的地方 */
    private void applySwipeVisual() {
        applyImageMatrix();
        if (watchSwipeImage == null) return;
        float w = Math.max(1f, playerImage.getWidth());
        float start = canStep(swipeDirection) ? (swipeDirection > 0 ? w : -w) : (swipeDirection > 0 ? w : -w);
        watchSwipeImage.setTranslationX(start + swipeOffset);
    }

    private void cancelSwipeAnim() {
        if (swipeAnim != null) {
            swipeAnim.removeAllUpdateListeners();
            swipeAnim.removeAllListeners();
            swipeAnim.cancel();
            swipeAnim = null;
        }
    }

    /** 用自己持有的 ValueAnimator 跑位移：它只改 swipeOffset，再交给 applySwipeVisual 画 */
    private void animateSwipeTo(float target, long duration, final Runnable endAction) {
        cancelSwipeAnim();
        final float from = swipeOffset;
        if (Math.abs(target - from) < 1f || duration <= 0) {
            swipeOffset = target;
            applySwipeVisual();
            if (endAction != null) endAction.run();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(from, target);
        anim.setDuration(duration);
        anim.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> {
            swipeOffset = (Float) a.getAnimatedValue();
            applySwipeVisual();
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                if (swipeAnim != a) return;
                swipeAnim = null;
                if (endAction != null) endAction.run();
            }
        });
        swipeAnim = anim;
        anim.start();
    }

    private void finishSwipe(boolean commit) {
        float w = Math.max(1f, playerImage.getWidth());
        boolean hasEdge = watchSwipeImage != null && watchSwipeImage.getVisibility() == View.VISIBLE;
        if (!commit) {
            swipePending = 0;
            if (Math.abs(swipeOffset) < swipeSlopPx()) {
                // 几乎没拖动（手指只是抖了几像素）：直接归位，不跑动画
                swipeOffset = 0f;
                applySwipeVisual();
                hideSwipeView();
                return;
            }
            animateSwipeTo(0f, 180, this::hideSwipeView);
            return;
        }
        swipePending = swipeDirection;
        if (!hasEdge) {
            // 相邻图还没解出来：这时候把主图滑出去，屏幕上就是一块黑，
            // 再等图回来 —— 这正是「滑动时闪一下」的第二处来源。
            // 先回弹，图一到位立刻补上这一格（loadSwipeImage 里处理）。
            pendingAdvance = swipeDirection;
            swipePending = 0;
            animateSwipeTo(0f, 140, null);
            return;
        }
        animateSwipeTo(-swipeDirection * w, 200, this::commitSwipe);
    }

    /** 动画还没结束就又按下了：别等 endAction，立刻把待落定的那一步做完 */
    private void settleSwipeNow() {
        if (swipePending == 0) return;
        cancelSwipeAnim();
        if (swipeDirection == 0) swipeDirection = swipePending;
        swipeOffset = -(swipeDirection > 0 ? 1 : -1) * Math.max(1f, playerImage.getWidth());
        commitSwipe();
    }

    /** 落定：把相邻图的内容挪到主图，再切索引，视觉上不会闪一下黑 */
    private void commitSwipe() {
        swipePending = 0;
        int dir = swipeDirection;
        int target = watchIndex + dir;
        if (watchSiblings == null || target < 0 || target >= watchSiblings.size()) {
            cancelSwipeAnim();
            swipeOffset = 0f;
            applySwipeVisual();
            hideSwipeView();
            return;
        }
        Bitmap edge = watchSwipeBitmap;
        watchSwipeBitmap = null;
        // 同一位置可能还有预取副本，避免和主图重复持有同一张图
        Bitmap cached = swipeCache.get(target);
        swipeCache.remove(target);
        if (cached != null && cached != edge) recycleQuiet(cached);
        cancelSwipeAnim();
        if (edge != null && !edge.isRecycled()) {
            // 顺序很要紧：先换图、再同步重算矩阵、最后才把相邻层藏掉。
            // 原来是先藏再换，藏起来到换完之间那一帧主图还是上一张，
            // 肉眼看到的就是一次「闪回旧图」。
            Bitmap old = watchImageBitmap;
            boolean oldRecyclable = watchImageRecyclable;
            watchImageBitmap = edge;
            watchImageRecyclable = true;
            watchImageSource = watchSiblings.get(target).source == null
                    ? "" : watchSiblings.get(target).source;
            swipeOffset = 0f;
            playerImage.setImageBitmap(edge);
            applyImageFit();
            if (old != null && old != edge) {
                if (oldRecyclable) recycleQuiet(old);
            }
        } else {
            swipeOffset = 0f;
            applySwipeVisual();
        }
        // 关键：整层等下一帧画完再撤。原来同一次 UI 里先换图再撤层，
        // 有些机型会在「新图还没绘出来、旧层已消失」之间插一帧空画面，
        // 就是用户看到的闪一下。post 出去之后这一帧始终有内容。
        playerImage.post(this::hideSwipeView);
        swipeDirection = 0;
        switchWatchImage(target);
    }

    private void hideSwipeView() {
        watchSwipeToken++;   // 在途解码的结果直接作废
        if (playerImage != null) {
            try {
                playerImage.setLayerType(View.LAYER_TYPE_NONE, null);
            } catch (Throwable ignored) {
            }
            playerImage.setBackgroundColor(Color.BLACK);
        }
        if (watchSwipeImage == null) return;
        watchSwipeImage.animate().cancel();
        // 关键：必须把 ImageView 上的位图引用断掉。相邻图落定后会被主图接管，
        // 主图换原尺寸时又会把这张位图 recycle；如果 View 还拿着它，
        // 下次一显示就是 "Cannot draw a recycled bitmap"，直接闪退。
        watchSwipeImage.setImageDrawable(null);
        watchSwipeImage.setVisibility(View.GONE);
        watchSwipeImage.setTranslationX(0f);
    }

    /** 丢掉相邻图与位图（退出观看、切到视频时调用） */
    private void releaseSwipeImage() {
        hideSwipeView();
        if (watchSwipeBitmap != null) {
            recycleQuiet(watchSwipeBitmap);
            watchSwipeBitmap = null;
        }
        for (int i = 0; i < swipeCache.size(); i++) {
            Bitmap b = swipeCache.valueAt(i);
            if (b != null && b != watchSwipeBitmap && b != watchImageBitmap) recycleQuiet(b);
        }
        swipeCache.clear();
        watchSwipeIndex = -1;
        swipeLocked = false;
        swipeDirection = 0;
        swipePending = 0;
        pendingAdvance = 0;
        cancelSwipeAnim();
        swipeOffset = 0f;
    }

    /** 回收位图，任何异常都吞掉：宁可漏回收一点内存，也不能因为一次 recycle 把界面搞崩 */
    private void recycleQuiet(Bitmap b) {
        if (b == null) return;
        try {
            if (!b.isRecycled()) b.recycle();
        } catch (Throwable ignored) {
        }
    }

    /** 左右滑动到边界时给一句提示（拖到尽头只回弹，不静默） */
    private void hintEdge(boolean first) {
        showTopHint(first ? "已经是第一张" : "已经是最后一张");
    }

    /**
     * 在同一批媒体里切到第 pos 项。
     *
     * 图片只是换一张图，没必要把整个观看层推倒重建：以前这一步走的是 openPlayer，
     * 每次都要重新排版缩略图条（几十上百个 ImageView，每个还各开一个解码线程），
     * 所以切图慢、缓存暴涨，连划几张还会因为内存打满闪退。现在只换主图 + 高亮。
     */
    private void switchWatchImage(int pos) {
        if (watchSiblings == null || pos < 0 || pos >= watchSiblings.size()) return;
        MediaItem m = watchSiblings.get(pos);
        int type = m.type >= 0 ? m.type : guessType(m.name);
        if (type != TYPE_IMAGE || playerType != TYPE_IMAGE) {
            // 视频 / 音频，或当前正停在视频上点图片缩略图：都要走完整切换，
            // 否则 playerType 还是视频，图片只会加载到隐藏的 ImageView 里。
            openPlayer(m.source, type, m.name, true, watchSiblings, pos);
            return;
        }
        watchIndex = pos;
        watchSource = m.source;
        watchTitle = m.name;
        watchLocal = true;
        cancelSwipeAnim();
        swipeOffset = 0f;
        setPlayerTitleText(m.name);
        playerKind.setText("图片");
        updateThumbSelection();
        // 跟手翻页已经把这张图顶到屏幕正中，这里再解一次大图只会让画面
        // 「换一下再重画」——用户看到的就是切换闪一下。相同文件就不再重载。
        boolean already = m.source != null && m.source.equals(watchImageSource)
                && watchImageBitmap != null && !watchImageBitmap.isRecycled()
                && playerImage.getDrawable() != null;
        if (!already) {
            // 先发起主图加载（会递增 token），再取图片尺寸：
            // 反过来会让 fillImageMeta 捕获到旧 token，结果被当成过期数据丢弃。
            loadWatchImage(m.source, true, m.source != null && m.source.startsWith("content://"), true);
        }
        fillImageMeta(m.source, true);
        preloadSwipeNeighbors();
        resetImageZoom();
    }

    /** 只更新缩略图条的高亮与滚动位置，不重建整条 */
    private void updateThumbSelection() {
        if (playerThumbs == null || watchSiblings == null) return;
        int n = Math.min(playerThumbs.getChildCount(), watchSiblings.size());
        for (int i = 0; i < n; i++) {
            View child = playerThumbs.getChildAt(i);
            if (!(child instanceof ViewGroup)) continue;
            ViewGroup cell = (ViewGroup) child;
            View inner = cell.getChildAt(0);
            boolean on = i == watchIndex;
            if (on) cell.setBackgroundResource(R.drawable.thumb_ring);
            else cell.setBackgroundColor(0x00000000);
            if (inner != null) {
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT);
                if (on) lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                inner.setLayoutParams(lp);
            }
        }
        if (watchIndex >= 0 && watchIndex < playerThumbs.getChildCount()
                && playerThumbsScroll != null) {
            View target = playerThumbs.getChildAt(watchIndex);
            if (target != null) {
                playerThumbsScroll.smoothScrollTo(Math.max(0, target.getLeft() - dp(60)), 0);
            }
        }
    }

    /** 铺满可用区域且不裁切的基准缩放 */
    private float imageBaseScale() {
        Drawable d = playerImage.getDrawable();
        int vw = playerImage.getWidth();
        int vh = playerImage.getHeight();
        if (d == null || vw <= 0 || vh <= 0) return 1f;
        float dw = d.getIntrinsicWidth();
        float dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return 1f;
        return Math.min(vw / dw, vh / dh);
    }

    private void applyImageMatrix() {
        imageMatrix.reset();
        imageMatrix.setScale(imageScale, imageScale);
        // 横滑位移也走矩阵：这样「拖动 / 回弹 / 落定」都只改 swipeOffset 一个量，
        // 不会再有第二个东西去覆盖 View 的 translationX。
        imageMatrix.postTranslate(imageTx + swipeOffset, imageTy);
        playerImage.setImageMatrix(imageMatrix);
    }

    /** 放大后限制平移范围，避免把图拖出屏幕 */
    private void clampImageTranslation() {
        Drawable d = playerImage.getDrawable();
        if (d == null) return;
        float vw = playerImage.getWidth();
        float vh = playerImage.getHeight();
        float w = d.getIntrinsicWidth() * imageScale;
        float h = d.getIntrinsicHeight() * imageScale;
        if (w <= vw) imageTx = (vw - w) / 2f;
        else imageTx = Math.max(vw - w, Math.min(0f, imageTx));
        if (h <= vh) imageTy = (vh - h) / 2f;
        else imageTy = Math.max(vh - h, Math.min(0f, imageTy));
    }

    /** 以某个点为中心缩放，范围 1x ~ 5x 基准 */
    private void setImageScale(float target, float focusX, float focusY) {
        float base = imageBaseScale();
        if (base <= 0f) return;
        float t = Math.max(base, Math.min(base * 5f, target));
        if (imageScale <= 0f) imageScale = base;
        float k = t / imageScale;
        imageTx = focusX - (focusX - imageTx) * k;
        imageTy = focusY - (focusY - imageTy) * k;
        imageScale = t;
        clampImageTranslation();
        applyImageMatrix();
    }

    private void applyImageFit() {
        if (playerImage.getWidth() <= 0 || playerImage.getHeight() <= 0) {
            // 还没量过尺寸，等下一帧再算；直接算会把 scale 定成 1，图像先放大再缩回去，很晃
            playerImage.post(this::applyImageFit);
            return;
        }
        float base = imageBaseScale();
        imageScale = base;
        imageTx = 0f;
        imageTy = 0f;
        clampImageTranslation();
        applyImageMatrix();
    }

    private void resetImageZoom() {
        imageScale = 1f;
        imageTx = 0f;
        imageTy = 0f;
        if (playerImage.getWidth() > 0) applyImageFit();
        else playerImage.post(this::applyImageFit);
    }

    /** 图片模式：顶部标题与底部缩略图条一起显示，3.5 秒后自动收起，点画面可再次唤出 */
    private final Runnable hideImageChrome = () -> hideImageChrome();

    /** 是否处于「本地相册」观看：从本地媒体列表进入，底部保留缩略图 + 分享/信息/删除 */
    private boolean isGalleryWatch() {
        return !watchingAvatar && watchLocal
                && watchSiblings != null && !watchSiblings.isEmpty();
    }

    /** 点画面：图片切换相册 chrome；视频 / 音频只展开或收起播放控制条（以及侧边播放列表）。 */
    private void toggleWatchChrome() {
        if (playerType == TYPE_IMAGE) return;
        if (queueDrawerOpen) {
            closeQueueDrawer(true);
            return;
        }
        if (playerOverlay != null && playerOverlay.getVisibility() == View.VISIBLE) {
            hidePlayerOverlay();
        } else {
            showPlayerOverlay();
        }
    }

    private void showPlayerOverlay() {
        if (playerOverlay == null) return;
        if (playerType == TYPE_IMAGE) {
            showImageChrome();
            return;
        }
        if (isGalleryWatch()) {
            // 视频控制条和相册底栏二选一显示，避免叠在一起
            ui.removeCallbacks(hideImageChrome);
            if (playerImgBar != null) playerImgBar.setVisibility(View.GONE);
        }
        playerOverlay.setVisibility(View.VISIBLE);
        setHeaderVisible(true);
        // 控制条展开时让出下方的「全屏播放」那一行，避免两块叠在一起
        setInlineBarVisible(false);
        ui.removeCallbacks(hideOverlay);
        ui.postDelayed(hideOverlay, 3000);
    }

    private void hidePlayerOverlay() {
        ui.removeCallbacks(hideOverlay);
        if (playerOverlay != null) playerOverlay.setVisibility(View.GONE);
        if (playerVolumePop != null) playerVolumePop.setVisibility(View.GONE);
        // 本地相册里的视频 / 音频：控制条收起就是收起，不再自动弹回底部的分享 / 信息 / 删除栏
        if (isGalleryWatch() && playerType != TYPE_IMAGE && playerImgBar != null) {
            playerImgBar.setVisibility(View.GONE);
        }
        setHeaderVisible(false);
        // 预览态收起控制条后，把全屏播放按钮放回来；相册模式下不显示，避免压住缩略图
        setInlineBarVisible(playerType == TYPE_VIDEO && !playerFull && !isGalleryWatch());
    }

    /** 顶部返回键 + 文件名：淡入淡出，收起后不占点击区域 */
    private void setHeaderVisible(boolean visible) {
        if (playerHeader == null) return;
        headerShown = visible;
        playerHeader.animate().cancel();
        if (visible) {
            playerHeader.setVisibility(View.VISIBLE);
            playerHeader.animate().alpha(1f).setDuration(160).start();
        } else {
            playerHeader.animate().alpha(0f).setDuration(160).withEndAction(() -> {
                if (!headerShown && playerHeader != null) playerHeader.setVisibility(View.GONE);
            }).start();
        }
    }

    /** 顶部只留一行文件名；显示不全时出现的「…」可以点开看全名 */
    private void setPlayerTitleText(String title) {
        if (playerTitle == null) return;
        String text = title == null || title.trim().isEmpty() ? "未命名" : title.trim();
        playerTitle.setText(text);
        updateTitleMoreVisibility();
    }

    /**
     * 文件名是否超过一行。这里用画笔宽度判断而不是等布局完成后的
     * getEllipsisCount：切换文件时标题宽度不变，布局不一定会再回调，
     * 用旧 layout 判断会导致省略号点击层时有时无。
     */
    private void updateTitleMoreVisibility() {
        if (playerTitle == null || playerTitleMore == null) return;
        int width = playerTitle.getWidth()
                - playerTitle.getPaddingLeft() - playerTitle.getPaddingRight();
        CharSequence text = playerTitle.getText();
        boolean cut = width > 0 && text != null && text.length() > 0
                && playerTitle.getPaint().measureText(text, 0, text.length()) > width + 0.5f;
        playerTitleMore.setVisibility(cut ? View.VISIBLE : View.GONE);
    }

    private void showFullPlayerTitle() {
        String title = playerTitle == null ? "" : playerTitle.getText().toString();
        dialogBuilder()
                .setTitle("完整文件名")
                .setMessage(title)
                .setPositiveButton("好", null)
                .show();
    }

    private void showImageChrome() {
        if (playerType != TYPE_IMAGE && !isGalleryWatch()) return;
        if (playerType != TYPE_IMAGE) {
            // 本地相册里的视频：显示底栏时收起视频控制条
            ui.removeCallbacks(hideOverlay);
            if (playerOverlay != null) playerOverlay.setVisibility(View.GONE);
            setInlineBarVisible(false);
        }
        setHeaderVisible(true);
        if (playerImgBar != null && !watchingAvatar) playerImgBar.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideImageChrome);
        // 图片照旧 3.5 秒后收起；本地相册里的视频把底栏当默认态常驻，
        // 点画面切到视频控制条，控制条自动收起后再回到这排缩略图/操作。
        // 本机媒体的缩略图条不自动收：点当前画面才隐藏，再点一次显示。
        // 网络图片仍保留 3.5 秒自动收起，避免挡住内容。
        if (playerType == TYPE_IMAGE && !watchLocal) {
            ui.postDelayed(hideImageChrome, 3500);
        }
    }

    private void hideImageChrome() {
        if (playerType != TYPE_IMAGE && !isGalleryWatch()) return;
        ui.removeCallbacks(hideImageChrome);
        setHeaderVisible(false);
        if (playerImgBar != null) playerImgBar.setVisibility(View.GONE);
    }

    /** 点图片：切换「看干净的图」与「带标题 / 缩略图条」两种状态 */
    private void toggleImageChrome() {
        if (headerShown) hideImageChrome();
        else showImageChrome();
    }

    /** 横屏观看 / 竖屏观看切换（视频与图片都能用） */
    private void toggleOrientation() {
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean video = playerType == TYPE_VIDEO;
        // 转回竖屏即退出「全屏播放」，全屏播放按钮跟着回来
        if (video) playerFull = !landscape;
        try {
            setRequestedOrientation(landscape
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } catch (Throwable ignored) {
        }
        setInlineBarVisible(video && landscape);
        showTopHint(landscape ? "竖屏观看" : "横屏观看");
    }

    /**
     * 观看层的安全区。手机顶部的状态栏（时间、电量）、底部手势条、刘海都会盖住内容，
     * 顶部返回键与底部控制行必须按实际 inset 让开，否则按钮会贴到状态栏上。
     */
    private void setupWatchInsets() {
        if (playerPanel == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(playerPanel, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            watchInsetTop = Math.max(bars.top, cut.top);
            watchInsetBottom = Math.max(bars.bottom, cut.bottom);
            watchInsetLeft = Math.max(bars.left, cut.left);
            watchInsetRight = Math.max(bars.right, cut.right);
            applyWatchPadding();
            return insets;
        });
        ViewCompat.requestApplyInsets(playerPanel);
    }

    private void applyWatchPadding() {
        int headerTop = Math.max(dp(10), watchInsetTop + dp(6));
        int bottomGap = Math.max(dp(10), watchInsetBottom + dp(6));
        if (playerHeader != null) {
            playerHeader.setPadding(dp(4) + watchInsetLeft, headerTop,
                    dp(16) + watchInsetRight, dp(10));
        }
        if (playerBottom != null) {
            playerBottom.setPadding(0, dp(26), 0, bottomGap);
        }
        if (playerSeekWrap != null) {
            playerSeekWrap.setPadding(dp(14) + watchInsetLeft, 0, dp(14) + watchInsetRight, 0);
        }
        if (playerCtrlRow != null) {
            playerCtrlRow.setPadding(dp(10) + watchInsetLeft, dp(4), dp(10) + watchInsetRight, dp(8));
        }
        if (playerThumbsScroll != null) {
            playerThumbsScroll.setPadding(dp(10) + watchInsetLeft, 0, dp(10) + watchInsetRight, 0);
        }
        if (playerImgActions != null) {
            playerImgActions.setPadding(watchInsetLeft, dp(8), watchInsetRight, bottomGap + dp(6));
        }
        // 视频预览态的「全屏播放」按钮：贴在底部手势条上方
        if (playerInlineBar != null) {
            playerInlineBar.setPadding(0, dp(10), 0, bottomGap + dp(18));
        }
        // 音量浮层要抬到控制行上方，别被手势条盖住
        if (playerVolumePop != null) {
            ViewGroup.LayoutParams lp = playerVolumePop.getLayoutParams();
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) lp;
                mp.bottomMargin = dp(104) + watchInsetBottom;
                playerVolumePop.setLayoutParams(mp);
            }
        }
    }

    // ---------------- 观看 / 退出 ----------------

    // ---------------- DLNA 投屏 ----------------

    private DlnaCast.MediaServer castMediaServer;
    private DlnaCast.Controller castController;
    private String castDeviceName = "";
    private int castSeq;

    private String castMimeHint(String source) {
        if (playerType == TYPE_AUDIO) return "audio/mpeg";
        if (source != null && source.startsWith("content://")) {
            try {
                String type = getContentResolver().getType(Uri.parse(source));
                if (type != null && !type.isEmpty()) return type;
            } catch (Throwable ignored) { }
        }
        return "";
    }

    private void stopDlnaCast(boolean sendStop) {
        castSeq++;
        final DlnaCast.Controller old = castController;
        castController = null;
        castDeviceName = "";
        if (castMediaServer != null) {
            try { castMediaServer.stop(); } catch (Throwable ignored) { }
            castMediaServer = null;
        }
        if (sendStop && old != null) {
            new Thread(() -> { try { old.stop(); } catch (Throwable ignored) { } }, "vsp-dlna-stop").start();
        }
    }

    private void showCastDialog() {
        final String source = watchSource;
        if (source == null || source.trim().isEmpty()) {
            Toast.makeText(this, "当前没有可投屏的媒体", Toast.LENGTH_SHORT).show();
            return;
        }
        if (playerType == TYPE_IMAGE) {
            Toast.makeText(this, "目前仅支持视频和音频投屏", Toast.LENGTH_SHORT).show();
            return;
        }
        final android.app.AlertDialog progress = dialogBuilder()
                .setTitle("投屏")
                .setMessage("正在搜索局域网 DLNA 投屏设备…")
                .setNegativeButton("取消", null)
                .create();
        progress.show();
        DlnaCast.discover(this, (devices, error) -> ui.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            try { if (progress.isShowing()) progress.dismiss(); } catch (Throwable ignored) { }
            if ((devices == null || devices.isEmpty()) && (castController == null)) {
                String msg = error != null && !error.isEmpty()
                        ? "搜索失败：" + error
                        : "未找到投屏设备，请确认电视/盒子与手机在同一 Wi-Fi 并已开启 DLNA 投屏";
                dialogBuilder().setTitle("投屏").setMessage(msg)
                        .setPositiveButton("知道了", null).show();
                return;
            }
            List<DlnaCast.Renderer> list = devices == null ? new ArrayList<>() : devices;
            List<String> labels = new ArrayList<>();
            if (castController != null) labels.add("停止投屏（当前：" + castDeviceName + "）");
            for (DlnaCast.Renderer r : list) labels.add(r.name + " · " + r.host);
            final int offset = castController != null ? 1 : 0;
            dialogBuilder().setTitle("投屏到…")
                    .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                        if (which < offset) {
                            stopDlnaCast(true);
                            Toast.makeText(MainActivity.this, "已停止投屏", Toast.LENGTH_SHORT).show();
                        } else {
                            startDlnaCast(list.get(which - offset), source);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }));
    }

    private void startDlnaCast(DlnaCast.Renderer renderer, String source) {
        if (renderer == null) return;
        stopDlnaCast(true);
        final int seq = ++castSeq;
        final String title = watchTitle == null || watchTitle.isEmpty() ? "VSP" : watchTitle;
        final String referer = previewPageUrl != null && previewPageUrl.startsWith("http")
                ? previewPageUrl : "";
        final String mime = castMimeHint(source);
        Toast.makeText(this, "正在连接 " + renderer.name + "…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            DlnaCast.MediaServer server = null;
            try {
                server = DlnaCast.MediaServer.start(MainActivity.this, source, referer, mime);
                DlnaCast.Controller controller = new DlnaCast.Controller(renderer);
                boolean ok = controller.cast(server.url(), title, server.contentType());
                if (!ok) {
                    try { server.stop(); } catch (Throwable ignored) { }
                }
                final DlnaCast.MediaServer readyServer = ok ? server : null;
                final DlnaCast.Controller readyController = ok ? controller : null;
                ui.post(() -> {
                    if (isFinishing() || isDestroyed() || castSeq != seq
                            || playerPanel == null || playerPanel.getVisibility() != View.VISIBLE) {
                        if (readyController != null) {
                            final DlnaCast.Controller c = readyController;
                            new Thread(() -> { try { c.stop(); } catch (Throwable ignored) { } },
                                    "vsp-dlna-stop").start();
                        }
                        if (readyServer != null) readyServer.stop();
                        return;
                    }
                    if (readyController == null) {
                        Toast.makeText(MainActivity.this,
                                "投屏失败：设备不支持或网络不可达", Toast.LENGTH_LONG).show();
                        return;
                    }
                    castMediaServer = readyServer;
                    castController = readyController;
                    castDeviceName = renderer.name;
                    pausePlaybackForFocus();
                    Toast.makeText(MainActivity.this,
                            "正在投屏到 " + renderer.name, Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                if (server != null) {
                    try { server.stop(); } catch (Throwable ignored) { }
                }
                final String msg = t.getMessage() == null ? "投屏失败" : t.getMessage();
                ui.post(() -> {
                    if (castSeq == seq) Toast.makeText(MainActivity.this,
                            "投屏失败：" + msg, Toast.LENGTH_LONG).show();
                });
            }
        }, "vsp-dlna-cast").start();
    }

    /** 退出观看：停播、还原方向与系统栏、收起观看层 */
    private void exitWatch() {
        if (playerPanel == null) return;
        closeQueueDrawer(false);
        try {
            hideStageCoverNow();
            // 先清掉定时和队列，再停播放器，避免停止过程中又被同步成“正在播放”
            stopDlnaCast(true);
            cancelSleepTimer(false);
            playQueue.clear();
            playQueueIndex = -1;
            queueResolveToken++;
            stopPlayer();
            hidePlayerOverlay();
            fullscreen = false;
            updateBottomTabVisibility();
            try {
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            } catch (Throwable ignored) {
            }
            applyImmersive(false);
            if (fullscreenHost != null) {
                fullscreenHost.removeAllViews();
                fullscreenHost.setVisibility(View.GONE);
            }
            playerPanel.setVisibility(View.GONE);
            playerPanel.setBackgroundColor(Color.BLACK);
            // 翻页时整层会被平移出去，退出必须复位，否则下次进来画面偏在屏幕外
            if (playerStage != null) {
                playerStage.animate().cancel();
                playerStage.setTranslationX(0f);
            }
            stageSwiping = false;
            stageCancel = false;
            playerType = TYPE_IMAGE;
            watchingAvatar = false;
            watchSiblings = null;
            watchSubtitles = Collections.emptyList();
            watchSubtitleName = "";
            autoSubtitleOffFor = "";
            if (playerSubtitleText != null) {
                playerSubtitleText.setText("");
                playerSubtitleText.setVisibility(View.GONE);
            }
            if (playerSubtitleBtn != null) playerSubtitleBtn.setVisibility(View.GONE);
            // 同一批列表下次可能已经增删过文件，退出时让缩略图条下次重建
            watchThumbsFor = null;
            watchIndex = -1;
            playerFull = false;
            setInlineBarVisible(false);
            if (playerVolumePop != null) playerVolumePop.setVisibility(View.GONE);
            // 退出时把主图位图交还给系统：一张 2400px 的图占十几 MB，留着纯属浪费
            releaseWatchImage();
            resetImageZoom();
        } catch (Throwable t) {
            Log.w("VSP", "退出观看失败", t);
        }
    }

    private int dpHeight(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    private void applyImmersive(boolean on) {
        View decor = getWindow().getDecorView();
        // 沉浸层背后的 decor 也要跟着变黑，否则挖孔/系统栏收起的瞬间会露出白底。
        decor.setBackgroundColor(on ? Color.BLACK : (P != null ? P.bg : Color.WHITE));
        // targetSdk 36 上 setSystemUiVisibility 已失效，必须走 WindowInsetsController，
        // 否则状态栏不会隐藏，顶部返回键会压在时间上
        try {
            WindowCompat.setDecorFitsSystemWindows(getWindow(), !on);
            WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), decor);
            if (c != null) {
                if (on) {
                    c.hide(WindowInsetsCompat.Type.systemBars());
                    c.setSystemBarsBehavior(
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    c.show(WindowInsetsCompat.Type.systemBars());
                }
            }
        } catch (Throwable ignored) {
        }
        if (on) {
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            applyStatusBarIcons();
        }
        // 系统栏隐藏 / 恢复后 inset 会变，重新排一次顶部与底部的安全边距
        if (playerPanel != null) ViewCompat.requestApplyInsets(playerPanel);
    }

    private void prepareAudio(String source, boolean local) {
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioStreamType(android.media.AudioManager.STREAM_MUSIC);
            if (source != null && source.startsWith("content://")) {
                // SAF / MediaStore 的音频，用 content Uri 交给系统解析
                mp.setDataSource(this, Uri.parse(source));
            } else if (local) {
                mp.setDataSource(source);
            } else {
                String playSrc = playUrlFor(source, false, false);
                if (playSrc != null && playSrc.contains("127.0.0.1")) {
                    mp.setDataSource(playSrc);
                } else {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("User-Agent", DESKTOP_UA);
                    String ref = previewRefererFor(source);
                    if (ref != null) headers.put("Referer", ref);
                    mp.setDataSource(this, Uri.parse(source), headers);
                }
            }
            mp.setOnPreparedListener(m -> {
                audioPrepared = true;
                audioPlaying = true;
                currentMp = m;
                applyPlaybackSettings(m);
                maybeResumePlayback(m, source);
                m.start();
                playerAudioToggle.setImageResource(R.drawable.ic_pause);
                playerAudioSeek.setMax(m.getDuration());
                playerDuration.setText(fmtTime(m.getDuration()));
                ui.removeCallbacks(progressTick);
                ui.post(progressTick);
                syncPlaybackService();
            });
            mp.setOnCompletionListener(m -> {
                audioPlaying = false;
                playerAudioToggle.setImageResource(R.drawable.ic_resume);
                ui.removeCallbacks(progressTick);
                savePlaybackPosition(source, 0, 0, watchTitle, playerType, watchLocal);
                renderRecentPlayedRow();
                ui.post(() -> handlePlaybackCompleted(source));
            });
            mp.setOnErrorListener((m, what, extra) -> {
                if (local) {
                    Toast.makeText(this, "无法播放该音频", Toast.LENGTH_SHORT).show();
                } else {
                    showPreviewDiagnosis(source, what, extra, null);
                }
                return true;
            });
            audioPlayer = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            Toast.makeText(this, "音频加载失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** 播放 / 暂停：视频与音频都作用于同一个 MediaPlayer 引用。 */
    private void togglePlay() {
        if (playerType == TYPE_VIDEO && exoActive && exoPlayer != null) {
            try {
                if (exoPlayer.isPlaying()) {
                    exoPlayer.pause();
                    audioPlaying = false;
                    saveCurrentPlaybackNow();
                    playerAudioToggle.setImageResource(R.drawable.ic_resume);
                    ui.removeCallbacks(progressTick);
                } else {
                    if (exoPlayer.getPlaybackState() == Player.STATE_ENDED) {
                        exoPlayer.seekTo(0);
                    }
                    exoPlayer.play();
                    audioPlaying = true;
                    applyPlaybackSettings(null);
                    playerAudioToggle.setImageResource(R.drawable.ic_pause);
                    ui.removeCallbacks(progressTick);
                    ui.post(progressTick);
                }
            } catch (Throwable t) {
                Toast.makeText(this, "播放控制失败", Toast.LENGTH_SHORT).show();
            }
            syncPlaybackService();
            return;
        }
        MediaPlayer mp = currentMp;
        if (mp == null) {
            Toast.makeText(this, "尚未开始播放", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (mp.isPlaying()) {
                mp.pause();
                audioPlaying = false;
                saveCurrentPlaybackNow();
                playerAudioToggle.setImageResource(R.drawable.ic_resume);
                ui.removeCallbacks(progressTick);
            } else {
                mp.start();
                audioPlaying = true;
                applyPlaybackSettings(mp);
                playerAudioToggle.setImageResource(R.drawable.ic_pause);
                ui.removeCallbacks(progressTick);
                ui.post(progressTick);
            }
        } catch (Exception e) {
            Toast.makeText(this, "播放控制失败", Toast.LENGTH_SHORT).show();
        }
        syncPlaybackService();
    }

    /** 音量作用于播放器自身，不影响系统媒体音量；倍速从 API 23 起支持。 */
    /**
     * 播放 / 请求该地址时站点要求的 Referer。
     * B 站 CDN 最挑：缺 Referer 或给成 CDN 自己的域名都会 403，播放器就只剩黑屏。
     */
    /**
     * 网络流统一走本地转发代理：App 只连 127.0.0.1，由 Python 带齐 UA / Referer 去拉真实地址，
     * 再把状态码、类型、长度和 Range 原样转发回来。
     *
     * 这么改的理由：下载走的就是 Python 拉流，下载能成；预览却交给 MediaPlayer 直连，
     * 一遇到 302 跳 CDN 就丢 Referer、或者干脆不报错一直缓冲。让预览走和下载同一条路，
     * 只要下载能成，预览就能成。
     */
    private String playUrlFor(String source, boolean local, boolean isContent) {
        if (source == null || local || isContent) return source;
        if (!source.startsWith("http")) return source;
        if (source.contains("127.0.0.1")) return source;
        if (!pyReady) return source;
        try {
            String ref = previewRefererFor(source);
            String got = py.getModule("vsp")
                    .callAttr("preview_proxy_url", source, ref == null ? "" : ref)
                    .toString();
            if (got != null && got.startsWith("http://127.0.0.1")) return got;
        } catch (Throwable t) {
            Log.w("VSP", "起预览代理失败，退回直链", t);
        }
        return source;
    }

    /**
     * 预览失败时把能查的东西全摊出来：播放器错误码、目标站返回的状态码 / 类型 / 长度、
     * 文件头对应的容器格式、代理地址。一键复制就能贴出来，不用再靠猜。
     */
    private void showPreviewDiagnosis(String source, int what, int extra, String note) {
        final String src = source == null ? "" : source;
        new Thread(() -> {
            String probe = "";
            if (pyReady) {
                try {
                    String ref = previewRefererFor(src);
                    probe = py.getModule("vsp")
                            .callAttr("preview_probe", src, ref == null ? "" : ref)
                            .toString();
                } catch (Throwable ignored) {
                }
            }
            final String json = probe == null ? "" : probe;
            ui.post(() -> {
                StringBuilder sb = new StringBuilder();
                if (what >= 0) {
                    sb.append("播放器：what=").append(what).append(" extra=").append(extra)
                            .append("（").append(mediaErrorHint(extra)).append("）\n");
                }
                if (note != null && !note.isEmpty()) sb.append(note).append('\n');
                JSONObject o = null;
                try {
                    o = new JSONObject(json);
                } catch (Throwable ignored) {
                }
                if (o == null) {
                    sb.append("拉流探测：不可用").append(json.isEmpty() ? "" : "（" + json + "）");
                } else {
                    String host = o.optString("host", "");
                    sb.append("目标：").append(host.isEmpty() ? "（无法解析）" : host).append('\n');
                    sb.append("HTTP：").append(o.optInt("status", 0));
                    String err = o.optString("error", "");
                    if (!err.isEmpty()) sb.append("（").append(err).append("）");
                    sb.append('\n');
                    String type = o.optString("type", "");
                    if (!type.isEmpty()) sb.append("类型：").append(type).append('\n');
                    long len = o.optLong("len", 0);
                    if (len > 0) sb.append("大小：").append(humanSize(len)).append('\n');
                    String magic = o.optString("magic", "");
                    sb.append("文件头：").append(magic.isEmpty() ? "（空）" : magic)
                            .append(" → ").append(guessContainer(magic)).append('\n');
                    String proxy = o.optString("proxy", "");
                    sb.append("代理：").append(proxy.isEmpty() ? "未启动" : "已就绪");
                }
                final String text = sb.toString();
                dialogBuilder()
                        .setTitle("预览失败诊断")
                        .setMessage(text)
                        .setPositiveButton("复制", (d, w) -> {
                            try {
                                android.content.ClipboardManager cm =
                                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("vsp", text));
                                Toast.makeText(this, "已复制，可以直接发出来", Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {
                            }
                        })
                        .setNegativeButton("关闭", null)
                        .show();
            });
        }, "vsp-preview-probe").start();
    }

    /** MediaPlayer 的 extra 码翻成人话 */
    private String mediaErrorHint(int extra) {
        switch (extra) {
            case -1004:
                return "IO 错误，多半是请求被拒或连接被断开";
            case -1005:
                return "数据格式错误";
            case -1010:
                return "编码 / 容器不支持";
            case -110:
                return "超时";
            case -2147483648:
                return "未知";
            default:
                return extra == 0 ? "无附加信息" : "参考 MediaPlayer 错误码";
        }
    }

    /** 文件头前 4~16 字节 → 容器类型，用来判断是不是播放器支持不了的格式 */
    private String guessContainer(String hexMagic) {
        if (hexMagic == null || hexMagic.length() < 8) return "没读到数据";
        String h = hexMagic.toLowerCase(Locale.ROOT);
        if (h.contains("66747970")) return "MP4 / MOV（ftyp）";
        if (h.startsWith("1a45dfa3")) return "WebM / MKV";
        if (h.startsWith("234558544d33")) return "HLS 分片播放列表（m3u8）";
        if (h.startsWith("ffd8ff")) return "JPEG 图片";
        if (h.startsWith("89504e47")) return "PNG 图片";
        if (h.startsWith("474946")) return "GIF";
        if (h.startsWith("3026b275")) return "ASF / WMV";
        if (h.startsWith("52494646")) return "RIFF（AVI / WAV）";
        if (h.startsWith("3c6874") || h.startsWith("3c2144")) return "HTML 页面（多半是拦截页或链接过期）";
        return "未识别的容器";
    }

    /** 已知站点返回固定 Referer；普通 CDN 返回 null（不拿 CDN 域名冒充站点） */
    private String siteRefererFor(String url) {
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null) return null;
            String h = host.toLowerCase(Locale.ROOT);
            if (h.contains("bilibili") || h.contains("bilivideo") || h.contains("b23.tv")
                    || h.contains("hdslb"))
                return "https://www.bilibili.com/";
            if (h.contains("douyin") || h.contains("douyinvod") || h.contains("zjcdn")
                    || h.contains("snssdk") || h.contains("amemv"))
                return "https://www.douyin.com/";
            if (h.contains("kuaishou") || h.contains("gifshow") || h.contains("kwaicdn"))
                return "https://www.kuaishou.com/";
            if (h.contains("xiaohongshu") || h.contains("xhscdn"))
                return "https://www.xiaohongshu.com/";
            if (h.contains("weibo") || h.contains("sinaimg") || h.contains("wbcdn"))
                return "https://weibo.com/";
            if (h.contains("zhihu") || h.contains("zhimg"))
                return "https://www.zhihu.com/";
            if (h.contains("ixigua") || h.contains("ixiguavideo"))
                return "https://www.ixigua.com/";
            if (h.contains("gtimg") || h.contains("qq.com"))
                return "https://v.qq.com/";
            if (h.contains("youku") || h.contains("ykimg"))
                return "https://v.youku.com/";
            if (h.contains("acfun") || h.contains("aixifan"))
                return "https://www.acfun.cn/";
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private String refererFor(String url) {
        String site = siteRefererFor(url);
        if (site != null) return site;
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null) return null;
            int port = u.getPort();
            return u.getScheme() + "://" + host + (port > 0 ? ":" + port : "") + "/";
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 预览 / 下载共用的 Referer。
     * 普通站点的直链常落在另一个 CDN 域名上，CDN 会校验「原页面」Referer；
     * 以前拿直链域名拼 Referer，下载（按原页面取）能成、预览却 403。
     */
    private String previewRefererFor(String mediaUrl) {
        String site = siteRefererFor(mediaUrl);
        if (site != null) return site;
        if (previewPageUrl != null && previewPageUrl.startsWith("http")) return previewPageUrl;
        return refererFor(mediaUrl);
    }

    private void applyPlaybackSettings(MediaPlayer mp) {
        float speed = SPEEDS[speedIndex];
        if (exoActive && exoPlayer != null) {
            try {
                exoPlayer.setVolume(effectiveVolume());
            } catch (Throwable ignored) {
            }
            try {
                exoPlayer.setPlaybackParameters(new PlaybackParameters(speed));
            } catch (Throwable ignored) {
            }
            return;
        }
        if (mp == null) return;
        try {
            mp.setVolume(effectiveVolume(), effectiveVolume());
        } catch (Throwable ignored) {
        }
        // 1.0x 时不要碰 PlaybackParams：部分机型只要调过一次
        // 就会把音频输出切走，表现正好是「有画面、没声音」。
        if (Build.VERSION.SDK_INT >= 23 && Math.abs(speed - 1f) > 0.001f) {
            applySpeed(mp);
        }
    }

    /** 设置播放倍速；重设后补一次音量，避免被系统重置成 0 */
    private void applySpeed(MediaPlayer mp) {
        if (mp == null || Build.VERSION.SDK_INT < 23) return;
        try {
            android.media.PlaybackParams params = new android.media.PlaybackParams();
            params.setSpeed(SPEEDS[speedIndex]);
            mp.setPlaybackParams(params);
            mp.setVolume(effectiveVolume(), effectiveVolume());
        } catch (Throwable ignored) {
        }
    }

    private void cycleSpeed() {
        speedIndex = (speedIndex + 1) % SPEEDS.length;
        btnSpeed.setText(speedLabel());
        if (exoActive && exoPlayer != null) {
            try {
                exoPlayer.setPlaybackParameters(new PlaybackParameters(SPEEDS[speedIndex]));
            } catch (Throwable ignored) {
            }
        } else {
            MediaPlayer mp = currentMp;
            if (mp != null) {
                try {
                    // 切回 1.0x 也要设一次，把之前调过的倍速恢复掉
                    applySpeed(mp);
                } catch (Throwable ignored) {
                }
            }
        }
        Toast.makeText(this, "倍速 " + speedLabel(), Toast.LENGTH_SHORT).show();
        syncPlaybackService();
    }

    private String speedLabel() {
        float s = SPEEDS[speedIndex];
        String v = (s == (long) s)
                ? String.format(Locale.getDefault(), "%.1f", s)
                : String.format(Locale.getDefault(), "%.2f", s);
        return v + "x";
    }

    // ---------------- 后台播放服务 / 音频焦点 ----------------

    private void syncPlaybackService() {
        if (playerPanel == null || playerType == TYPE_IMAGE) return;
        if (watchSource == null || watchSource.isEmpty()) return;
        try {
            String title = watchTitle == null || watchTitle.isEmpty()
                    ? mediaNameFromUrl(watchSource) : watchTitle;
            StringBuilder sub = new StringBuilder(playerType == TYPE_AUDIO ? "音频" : "视频");
            if (!playQueue.isEmpty() && playQueueIndex >= 0 && playQueue.size() > 1) {
                sub.append(" · ").append(playQueueIndex + 1).append("/").append(playQueue.size());
            }
            if (sleepTimerActive) {
                sub.append(" · 睡眠定时");
            } else if (sleepStopAfterCurrent) {
                sub.append(" · 播完当前停止");
            }
            boolean playing = isWatchPlaying();
            int pos = currentPlaybackPosition();
            int dur = currentPlaybackDuration();
            float speed = SPEEDS[clampInt(speedIndex, 0, SPEEDS.length - 1)];
            PlaybackService.update(this, title, sub.toString(), playing,
                    canPrevQueue(), canNextQueue(), pos, dur, speed);
        } catch (Throwable ignored) {
        }
    }

    private void pausePlaybackForFocus() {
        try {
            if (exoActive && exoPlayer != null) {
                if (exoPlayer.isPlaying()) exoPlayer.pause();
            } else if (currentMp != null) {
                if (currentMp.isPlaying()) currentMp.pause();
            } else if (playerVideo != null && playerVideo.isPlaying()) {
                playerVideo.pause();
            }
        } catch (Throwable ignored) {
        }
        audioPlaying = false;
        if (playerAudioToggle != null) playerAudioToggle.setImageResource(R.drawable.ic_resume);
        syncPlaybackService();
    }

    private void resumePlaybackFromControl() {
        if (playerPanel == null || playerPanel.getVisibility() != View.VISIBLE) return;
        if (playerType == TYPE_IMAGE || watchSource == null || watchSource.isEmpty()) return;
        if (isWatchPlaying()) return;
        try {
            if (exoActive && exoPlayer != null) {
                if (exoPlayer.getPlaybackState() == Player.STATE_ENDED) exoPlayer.seekTo(0);
                exoPlayer.play();
                audioPlaying = true;
            } else if (currentMp != null) {
                currentMp.start();
                audioPlaying = true;
            } else {
                return;
            }
        } catch (Throwable ignored) {
            return;
        }
        applyPlaybackSettings(exoActive ? null : currentMp);
        if (playerAudioToggle != null) playerAudioToggle.setImageResource(R.drawable.ic_pause);
        ui.removeCallbacks(progressTick);
        ui.post(progressTick);
        syncPlaybackService();
    }

    private void resumePlaybackForFocus() {
        if (playerPanel == null || playerPanel.getVisibility() != View.VISIBLE) return;
        if (playerType == TYPE_IMAGE) return;
        if (isWatchPlaying()) return;
        resumePlaybackFromControl();
    }

    private void seekPlaybackTo(long positionMs) {
        try {
            long target = Math.max(0L, positionMs);
            if (exoActive && exoPlayer != null) {
                exoPlayer.seekTo(target);
            } else if (currentMp != null) {
                int dur = currentPlaybackDuration();
                if (dur > 0) target = Math.min(target, dur);
                currentMp.seekTo((int) target);
            } else if (playerType == TYPE_VIDEO && playerVideo != null) {
                int dur = currentPlaybackDuration();
                if (dur > 0) target = Math.min(target, dur);
                playerVideo.seekTo((int) target);
            }
            updateSubtitleText((int) target);
            PlaybackService.updateProgress(target, currentPlaybackDuration());
            showPlayerOverlay();
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 睡眠定时 ----------------

    private void updateSleepButtonState() {
        if (playerSleepBtn == null) return;
        boolean active = sleepTimerActive || sleepStopAfterCurrent;
        playerSleepBtn.setAlpha(active ? 1f : 0.55f);
        playerSleepBtn.setSelected(active);
    }

    private String sleepTimerRemainingLabel() {
        long left = Math.max(0L, sleepTimerEndAt - System.currentTimeMillis());
        long min = (left + 59999L) / 60000L;
        if (min <= 0) return "即将结束";
        return min + " 分钟";
    }

    private void showSleepTimerDialog() {
        String title = sleepTimerActive
                ? "睡眠定时 · 剩余 " + sleepTimerRemainingLabel()
                : sleepStopAfterCurrent ? "睡眠定时 · 播完当前停止" : "睡眠定时";
        String[] items = {
                "关闭定时",
                "15 分钟后暂停播放",
                "30 分钟后暂停播放",
                "60 分钟后暂停播放",
                "90 分钟后暂停播放",
                "播完当前内容后停止"
        };
        dialogBuilder()
                .setTitle(title)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        cancelSleepTimer(true);
                        if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
                            syncPlaybackService();
                        }
                    } else if (which == 1) startSleepTimer(15);
                    else if (which == 2) startSleepTimer(30);
                    else if (which == 3) startSleepTimer(60);
                    else if (which == 4) startSleepTimer(90);
                    else if (which == 5) startSleepAfterCurrent();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startSleepTimer(int minutes) {
        long delay = Math.max(1, minutes) * 60_000L;
        sleepStopAfterCurrent = false;
        sleepTimerActive = true;
        sleepTimerEndAt = System.currentTimeMillis() + delay;
        scheduleSleepAlarm(sleepTimerEndAt);
        ui.removeCallbacks(sleepTimerRunnable);
        ui.postDelayed(sleepTimerRunnable, delay);
        updateSleepButtonState();
        syncPlaybackService();
        Toast.makeText(this, "睡眠定时：" + minutes + " 分钟后暂停播放", Toast.LENGTH_SHORT).show();
    }

    private void startSleepAfterCurrent() {
        cancelSleepAlarm();
        ui.removeCallbacks(sleepTimerRunnable);
        sleepTimerActive = false;
        sleepTimerEndAt = 0L;
        sleepStopAfterCurrent = true;
        updateSleepButtonState();
        syncPlaybackService();
        Toast.makeText(this, "播完当前内容后自动停止", Toast.LENGTH_SHORT).show();
    }

    private void cancelSleepTimer(boolean toast) {
        boolean had = sleepTimerActive || sleepStopAfterCurrent;
        sleepTimerActive = false;
        sleepTimerEndAt = 0L;
        sleepStopAfterCurrent = false;
        ui.removeCallbacks(sleepTimerRunnable);
        cancelSleepAlarm();
        updateSleepButtonState();
        if (toast && had) Toast.makeText(this, "已关闭睡眠定时", Toast.LENGTH_SHORT).show();
    }

    private void scheduleSleepAlarm(long triggerAtMs) {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(this, SleepTimerReceiver.class);
            i.setAction(SleepTimerReceiver.ACTION_SLEEP_TIMER);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(this, REQ_SLEEP_ALARM, i, flags);
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
            }
        } catch (Throwable ignored) {
        }
    }

    private void cancelSleepAlarm() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(this, SleepTimerReceiver.class);
            i.setAction(SleepTimerReceiver.ACTION_SLEEP_TIMER);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(this, REQ_SLEEP_ALARM, i, flags);
            am.cancel(pi);
            pi.cancel();
        } catch (Throwable ignored) {
        }
    }

    private void onSleepTimerExpired() {
        if (!sleepTimerActive && !sleepStopAfterCurrent) return;
        sleepTimerActive = false;
        sleepTimerEndAt = 0L;
        sleepStopAfterCurrent = false;
        ui.removeCallbacks(sleepTimerRunnable);
        cancelSleepAlarm();
        updateSleepButtonState();
        pausePlaybackForSleep();
        Toast.makeText(this, "睡眠定时已到，已暂停播放", Toast.LENGTH_SHORT).show();
    }

    private void pausePlaybackForSleep() {
        try {
            if (exoActive && exoPlayer != null) {
                if (exoPlayer.isPlaying()) exoPlayer.pause();
            } else if (currentMp != null) {
                if (currentMp.isPlaying()) currentMp.pause();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (playerVideo != null && playerVideo.isPlaying()) playerVideo.pause();
        } catch (Throwable ignored) {
        }
        audioPlaying = false;
        if (playerAudioToggle != null) playerAudioToggle.setImageResource(R.drawable.ic_resume);
        ui.removeCallbacks(progressTick);
        saveCurrentPlaybackNow();
        syncPlaybackService();
    }

    // ---------------- 播放队列 ----------------

    private void installQueueForOpen(String source, int type, String title, boolean local,
                                     List<MediaItem> siblings, int index, JSONObject fmt) {
        if (keepQueueOnOpen) return;
        if (type == TYPE_IMAGE) {
            playQueue.clear();
            playQueueIndex = -1;
            return;
        }
        if (siblings != null && !siblings.isEmpty() && index >= 0) {
            List<PlayQueueItem> built = new ArrayList<>();
            int current = -1;
            for (int i = 0; i < siblings.size(); i++) {
                MediaItem m = siblings.get(i);
                if (m == null) continue;
                int mt = m.type >= 0 ? m.type : guessType(m.name);
                if (mt == TYPE_IMAGE) continue;
                if (i == index || (current < 0 && source != null && source.equals(m.source))) {
                    current = built.size();
                }
                PlayQueueItem qi = new PlayQueueItem(m.source, m.name, mt, true);
                qi.siblings = siblings;
                qi.siblingIndex = i;
                built.add(qi);
            }
            if (current < 0 && type != TYPE_IMAGE) {
                PlayQueueItem self = new PlayQueueItem(source, title, type, local);
                self.siblings = siblings;
                self.siblingIndex = index;
                current = built.size();
                built.add(self);
            }
            playQueue.clear();
            playQueue.addAll(built);
            playQueueIndex = current >= 0 ? current : (built.isEmpty() ? -1 : 0);
            return;
        }
        playQueue.clear();
        PlayQueueItem one = new PlayQueueItem(source, title, type, local);
        if (!local && source != null && !source.startsWith("content://")) {
            one.pageUrl = previewPageUrl == null ? "" : previewPageUrl;
            one.formatId = previewFormatId == null ? "" : previewFormatId;
            one.fmt = fmt;
        }
        playQueue.add(one);
        playQueueIndex = 0;
    }

    private void showPlaylistActions() {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        dialogBuilder()
                .setTitle("合集 / 播放列表")
                .setItems(new String[]{"播放合集（按顺序连播）", "下载合集（选择条目）"}, (d, which) -> {
                    if (which == 0) startPlaylistQueue();
                    else confirmPlaylistDownload();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startPlaylistQueue() {
        showPlaylistBrowser(true);
    }

    // ------------------------------------------------------------ 合集浏览器
    /** 合集里的一行：勾选状态跟着条目走，搜索 / 排序 / 加载更多都不会丢。 */
    private static class PlaylistRow {
        JSONObject raw;
        String url = "";
        String title = "";
        String uploader = "";
        String thumbnail = "";
        String source = "";
        int duration = 0;
        boolean checked = true;
    }

    /** 合集浏览器适配器：保存全部条目，按搜索词与排序模式生成可见列表。 */
    private class PlaylistBrowserAdapter extends android.widget.BaseAdapter {
        final List<PlaylistRow> all = new ArrayList<>();
        final List<PlaylistRow> shown = new ArrayList<>();
        String query = "";
        int sortMode = 0;
        Runnable onStateChanged;

        void addAll(JSONArray items) {
            if (items == null) return;
            for (int i = 0; i < items.length(); i++) {
                JSONObject o = items.optJSONObject(i);
                if (o == null) continue;
                String u = o.optString("url", "").trim();
                if (u.isEmpty()) continue;
                PlaylistRow r = new PlaylistRow();
                r.raw = o;
                r.url = u;
                r.title = o.optString("title", "").trim();
                r.uploader = o.optString("uploader", "").trim();
                r.thumbnail = o.optString("thumbnail", "").trim();
                r.source = o.optString("source", "").trim();
                r.duration = o.optInt("duration", 0);
                all.add(r);
            }
            rebuild();
        }

        int allCount() {
            return all.size();
        }

        void setQuery(String q) {
            query = q == null ? "" : q.trim();
            rebuild();
        }

        void setSortMode(int mode) {
            sortMode = mode;
            rebuild();
        }

        void rebuild() {
            shown.clear();
            String q = query.toLowerCase(Locale.ROOT);
            for (PlaylistRow r : all) {
                if (!q.isEmpty()) {
                    String hay = (r.title + " " + r.uploader + " " + r.source).toLowerCase(Locale.ROOT);
                    if (!hay.contains(q)) continue;
                }
                shown.add(r);
            }
            if (sortMode == 1) {
                Collections.sort(shown, (a, b) -> a.title.compareToIgnoreCase(b.title));
            } else if (sortMode == 2) {
                Collections.sort(shown, (a, b) -> Integer.compare(
                        a.duration <= 0 ? Integer.MAX_VALUE : a.duration,
                        b.duration <= 0 ? Integer.MAX_VALUE : b.duration));
            } else if (sortMode == 3) {
                Collections.sort(shown, (a, b) -> Integer.compare(b.duration, a.duration));
            }
            notifyDataSetChanged();
        }

        int checkedCount() {
            int n = 0;
            for (PlaylistRow r : all) if (r.checked) n++;
            return n;
        }

        void setAllChecked(boolean checked) {
            for (PlaylistRow r : all) r.checked = checked;
            notifyDataSetChanged();
        }

        JSONArray checkedItems() {
            JSONArray out = new JSONArray();
            for (PlaylistRow r : all) {
                if (r.checked && r.raw != null) out.put(r.raw);
            }
            return out;
        }

        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View convertView, ViewGroup parent) {
            PlaylistRow r = shown.get(i);
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            CheckBox cb = new CheckBox(MainActivity.this);
            cb.setChecked(r.checked);
            cb.setClickable(false);
            cb.setFocusable(false);
            try { cb.setButtonTintList(ColorStateList.valueOf(P.accent)); } catch (Throwable ignored) { }
            row.addView(cb, new LinearLayout.LayoutParams(dp(38), dp(34)));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(MainActivity.this);
            title.setText((i + 1) + ". " + (r.title.isEmpty() ? r.url : r.title));
            title.setTextColor(P.text);
            title.setTextSize(13);
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView meta = new TextView(MainActivity.this);
            StringBuilder mb = new StringBuilder();
            if (r.duration > 0) mb.append(fmtTime(r.duration * 1000)).append(" · ");
            if (!r.uploader.isEmpty()) mb.append(r.uploader).append(" · ");
            mb.append(r.source.isEmpty() ? "合集条目" : r.source);
            meta.setText(mb.toString());
            meta.setTextColor(P.dim);
            meta.setTextSize(11);
            meta.setSingleLine(true);
            meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(title);
            col.addView(meta);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> {
                r.checked = !r.checked;
                notifyDataSetChanged();
                if (onStateChanged != null) onStateChanged.run();
            });
            return row;
        }
    }

    private void updatePlaylistHeader(View header, ImageView avatar, TextView titleView,
                                      TextView metaView, JSONObject ch) {
        String t = ch.optString("title", "").trim();
        String up = ch.optString("uploader", "").trim();
        String av = ch.optString("avatar", "").trim();
        int total = ch.optInt("total", 0);
        if (t.isEmpty() && up.isEmpty() && av.isEmpty() && total <= 0) {
            header.setVisibility(View.GONE);
            return;
        }
        header.setVisibility(View.VISIBLE);
        titleView.setText(!t.isEmpty() ? t : (!up.isEmpty() ? up : "合集"));
        StringBuilder sb = new StringBuilder();
        if (!up.isEmpty() && !up.equals(titleView.getText().toString())) sb.append(up);
        if (total > 0) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("共 ").append(total).append(" 条");
        }
        metaView.setText(sb.toString());
        if (!av.isEmpty()) {
            avatar.setVisibility(View.VISIBLE);
            loadThumb(avatar, av);
        } else {
            avatar.setVisibility(View.GONE);
        }
    }

    /** 合集浏览器：频道信息 + 搜索 + 排序 + 每页 50 条加载更多 + 多选（下载或连播）。 */
    private void showPlaylistBrowser(final boolean forPlay) {
        if (parsedData == null || !pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = currentUrl;
        Toast.makeText(this, "正在读取合集…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            JSONObject first = null;
            String why = "";
            try {
                String raw = py.getModule("vsp")
                        .callAttr("playlist_page_json", pageUrl, 50, 0, "").toString();
                first = new JSONObject(raw);
            } catch (Exception e) {
                why = friendlyError(e);
            }
            final JSONObject pageData = first;
            final String error = why;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                JSONArray items = pageData == null ? null : pageData.optJSONArray("items");
                if (items == null) {
                    Toast.makeText(this, "合集读取失败：" + (error.isEmpty() ? "没有条目" : error), Toast.LENGTH_LONG).show();
                    return;
                }
                if (items.length() == 0) {
                    Toast.makeText(this, "合集读取失败：没有条目", Toast.LENGTH_LONG).show();
                    return;
                }
                boolean firstHasMore = pageData.optBoolean("hasMore", false);
                if (items.length() <= 1 && !firstHasMore) {
                    Toast.makeText(this, "这条链接没有合集，直接下载当前视频即可", Toast.LENGTH_SHORT).show();
                    return;
                }
                showPlaylistBrowserDialog(pageUrl, forPlay, pageData, items, firstHasMore);
            });
        }, "vsp-playlist-open").start();
    }

    private void showPlaylistBrowserDialog(final String pageUrl, final boolean forPlay,
                                           JSONObject pageData, JSONArray firstItems,
                                           boolean firstHasMore) {
        final View view = getLayoutInflater().inflate(R.layout.dialog_playlist_browser, null);
        applyThemeToTree(view);
        final View header = view.findViewById(R.id.pl_header);
        final ImageView avatar = view.findViewById(R.id.pl_avatar);
        final TextView chTitle = view.findViewById(R.id.pl_channel_title);
        final TextView chMeta = view.findViewById(R.id.pl_channel_meta);
        final EditText search = view.findViewById(R.id.pl_search);
        final TextView sortBtn = view.findViewById(R.id.pl_sort);
        final android.widget.ListView list = view.findViewById(R.id.pl_list);
        final TextView hint = view.findViewById(R.id.pl_hint);
        final TextView toggle = view.findViewById(R.id.pl_toggle);
        final TextView more = view.findViewById(R.id.pl_more);
        final TextView confirm = view.findViewById(R.id.pl_confirm);
        confirm.setText(forPlay ? "播放所选" : "下载所选");

        final PlaylistBrowserAdapter adapter = new PlaylistBrowserAdapter();
        adapter.addAll(firstItems);
        list.setAdapter(adapter);
        JSONObject firstChannel = pageData.optJSONObject("channel");
        if (firstChannel != null) updatePlaylistHeader(header, avatar, chTitle, chMeta, firstChannel);

        final boolean[] loading = {false};
        final boolean[] hasMore = {firstHasMore && !pageData.optString("nextCursor", "").isEmpty()};
        final String[] cursor = {pageData.optString("nextCursor", "")};
        final int[] totalCount = {firstChannel == null ? 0 : firstChannel.optInt("total", 0)};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        final Runnable refreshFooter = new Runnable() {
            @Override
            public void run() {
                int checked = adapter.checkedCount();
                toggle.setText(checked > 0 ? "清空所选" : "全选");
                confirm.setAlpha(checked > 0 ? 1f : 0.45f);
                StringBuilder sb = new StringBuilder();
                sb.append("已加载 ").append(adapter.allCount());
                if (totalCount[0] > 0) sb.append(" / 共 ").append(totalCount[0]).append(" 条");
                else sb.append(" 条");
                if (adapter.getCount() != adapter.allCount()) {
                    sb.append(" · 匹配 ").append(adapter.getCount()).append(" 条");
                }
                if (checked > 0) sb.append(" · 已选 ").append(checked);
                if (loading[0]) sb.append(" · 加载中…");
                else if (!hasMore[0]) sb.append(" · 已全部加载");
                hint.setText(sb.toString());
                more.setVisibility(hasMore[0] ? View.VISIBLE : View.GONE);
                more.setAlpha(loading[0] ? 0.45f : 1f);
                more.setEnabled(!loading[0]);
            }
        };
        adapter.onStateChanged = refreshFooter;

        final Runnable loadMore = new Runnable() {
            @Override
            public void run() {
                if (loading[0] || !hasMore[0]) return;
                loading[0] = true;
                refreshFooter.run();
                final int offset = adapter.allCount();
                final String cur = cursor[0];
                new Thread(() -> {
                    JSONObject page = null;
                    String why = "";
                    try {
                        String raw = py.getModule("vsp")
                                .callAttr("playlist_page_json", pageUrl, 50, offset, cur).toString();
                        page = new JSONObject(raw);
                    } catch (Exception e) {
                        why = friendlyError(e);
                    }
                    final JSONObject pageObj = page;
                    final String error = why;
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        loading[0] = false;
                        if (pageObj == null) {
                            refreshFooter.run();
                            Toast.makeText(MainActivity.this, "加载更多失败：" + error, Toast.LENGTH_LONG).show();
                            return;
                        }
                        JSONArray moreItems = pageObj.optJSONArray("items");
                        if (moreItems != null) adapter.addAll(moreItems);
                        JSONObject ch = pageObj.optJSONObject("channel");
                        if (ch != null) {
                            updatePlaylistHeader(header, avatar, chTitle, chMeta, ch);
                            int t = ch.optInt("total", 0);
                            if (t > 0) totalCount[0] = t;
                        }
                        String next = pageObj.optString("nextCursor", "");
                        hasMore[0] = pageObj.optBoolean("hasMore", false) && !next.isEmpty();
                        cursor[0] = next;
                        if (moreItems == null || moreItems.length() == 0) hasMore[0] = false;
                        refreshFooter.run();
                    });
                }, "vsp-playlist-more").start();
            }
        };

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                adapter.setQuery(s == null ? "" : s.toString());
                refreshFooter.run();
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });

        final String[] sortNames = {"默认", "标题", "时长↑", "时长↓"};
        sortBtn.setOnClickListener(v -> {
            adapter.setSortMode((adapter.sortMode + 1) % sortNames.length);
            sortBtn.setText("排序：" + sortNames[adapter.sortMode]);
            refreshFooter.run();
        });
        toggle.setOnClickListener(v -> {
            boolean allChecked = adapter.allCount() > 0 && adapter.checkedCount() >= adapter.allCount();
            adapter.setAllChecked(!allChecked);
            refreshFooter.run();
        });
        more.setOnClickListener(v -> loadMore.run());
        confirm.setOnClickListener(v -> {
            JSONArray picked = adapter.checkedItems();
            if (picked.length() == 0) {
                Toast.makeText(this, "请至少选择一个条目", Toast.LENGTH_SHORT).show();
                return;
            }
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (forPlay) playPlaylistEntries(picked);
            else startPlaylistItemsDownload(picked);
        });

        AlertDialog dialog = dialogBuilder()
                .setView(view)
                .setNegativeButton("取消", null)
                .create();
        dlgRef[0] = dialog;
        dialog.show();
        styleDialogPanel(dialog);
        refreshFooter.run();
    }

    private void playPlaylistEntries(JSONArray entries) {
        if (entries == null || entries.length() == 0) return;
        List<PlayQueueItem> built = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject o = entries.optJSONObject(i);
            if (o == null) continue;
            String url = o.optString("url", "").trim();
            if (url.isEmpty()) continue;
            String t = o.optString("title", "").trim();
            PlayQueueItem qi = new PlayQueueItem(url,
                    t.isEmpty() ? ("第 " + (built.size() + 1) + " 集") : t, TYPE_VIDEO, false);
            qi.pageUrl = url;
            qi.unresolved = true;
            built.add(qi);
        }
        if (built.isEmpty()) {
            Toast.makeText(this, "合集里没有可播放的条目", Toast.LENGTH_SHORT).show();
            return;
        }
        playQueue.clear();
        playQueue.addAll(built);
        playQueueIndex = 0;
        Toast.makeText(this, "已加入播放队列：" + built.size() + " 集", Toast.LENGTH_SHORT).show();
        playQueueIndex(0);
    }

    private void playQueueIndex(int idx) {
        if (idx < 0 || idx >= playQueue.size()) return;
        playQueueIndex = idx;
        refreshQueueDrawer();
        final PlayQueueItem item = playQueue.get(idx);
        if (item.unresolved) {
            if (!pyReady) {
                Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
                return;
            }
            final int token = ++queueResolveToken;
            Toast.makeText(this, "正在解析：" + shortQueueTitle(item.title), Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                String raw = "";
                String why = "";
                try {
                    raw = py.getModule("vsp")
                            .callAttr("get_preview_info",
                                    item.pageUrl == null ? item.source : item.pageUrl,
                                    item.formatId == null ? "" : item.formatId, "", false)
                            .toString();
                } catch (Exception e) {
                    why = friendlyError(e);
                }
                final String json = raw == null ? "" : raw;
                final String error = why;
                ui.post(() -> {
                    if (token != queueResolveToken) return;
                    if (idx != playQueueIndex) return;
                    JSONObject info = null;
                    try {
                        info = new JSONObject(json);
                    } catch (Throwable ignored) {
                    }
                    String url = info == null ? "" : info.optString("url", "");
                    String err = info == null ? "" : info.optString("error", "");
                    if (url.isEmpty()) {
                        Toast.makeText(this, "第 " + (idx + 1) + " 集解析失败："
                                + (err.isEmpty() ? (error.isEmpty() ? "没有可用直链" : error) : err),
                                Toast.LENGTH_LONG).show();
                        syncPlaybackService();
                        return;
                    }
                    try {
                        JSONObject built = new JSONObject();
                        built.put("formatId", item.formatId == null ? "" : item.formatId);
                        built.put("url", url);
                        built.put("kind", info.optString("kind", ""));
                        String audio = info.optString("audioUrl", "");
                        built.put("audioUrl", audio);
                        built.put("needsMerge", !audio.isEmpty());
                        built.put("ext", info.optString("ext", ""));
                        putPreviewExtras(built, info);
                        item.fmt = built;
                    } catch (Throwable ignored) {
                    }
                    item.source = url;
                    item.unresolved = false;
                    openQueueItemNow(idx);
                });
            }, "vsp-queue-resolve").start();
            return;
        }
        openQueueItemNow(idx);
    }

    private void openQueueItemNow(int idx) {
        if (idx < 0 || idx >= playQueue.size()) return;
        PlayQueueItem item = playQueue.get(idx);
        keepQueueOnOpen = true;
        try {
            if (item.local) {
                previewPageUrl = "";
                previewFormatId = "";
            } else {
                previewPageUrl = item.pageUrl == null ? "" : item.pageUrl;
                previewFormatId = item.formatId == null ? "" : item.formatId;
            }
            openPlayer(item.source, item.type, item.title, item.local,
                    item.siblings, item.siblingIndex, item.fmt);
        } finally {
            keepQueueOnOpen = false;
        }
    }

    private void handlePlaybackCompleted(String completedSource) {
        // 播放器已切到新内容时，旧播放器的完成回调不能再去推进新队列
        if (completedSource == null || !completedSource.equals(watchSource)) return;
        handlePlaybackCompleted();
    }

    private void handlePlaybackCompleted() {
        if (playerType == TYPE_IMAGE) return;
        if (sleepStopAfterCurrent) {
            onSleepTimerExpired();
            return;
        }
        if (playQueue.isEmpty() || playQueueIndex < 0 || playQueueIndex >= playQueue.size()) {
            syncPlaybackService();
            return;
        }
        if (queueMode == QUEUE_LOOP_ONE) {
            replayCurrentQueueItem();
            return;
        }
        int next = playQueueIndex + 1;
        if (next >= playQueue.size()) {
            if (queueMode == QUEUE_LOOP_ALL) next = 0;
            else {
                syncPlaybackService();
                return;
            }
        }
        if (next == playQueueIndex) {
            replayCurrentQueueItem();
            return;
        }
        final int target = next;
        Toast.makeText(this, "自动播放：" + shortQueueTitle(playQueue.get(target).title),
                Toast.LENGTH_SHORT).show();
        playQueueIndex(target);
    }

    private void replayCurrentQueueItem() {
        try {
            if (exoActive && exoPlayer != null) {
                exoPlayer.seekTo(0);
                exoPlayer.play();
            } else if (currentMp != null) {
                currentMp.seekTo(0);
                currentMp.start();
            } else {
                return;
            }
            audioPlaying = true;
            if (playerAudioToggle != null) playerAudioToggle.setImageResource(R.drawable.ic_pause);
            ui.removeCallbacks(progressTick);
            ui.post(progressTick);
            syncPlaybackService();
        } catch (Throwable ignored) {
        }
    }

    private void stepPlayQueue(int dir, boolean manual) {
        if (playQueue.isEmpty()) {
            Toast.makeText(this, "当前没有播放列表", Toast.LENGTH_SHORT).show();
            return;
        }
        if (playQueue.size() <= 1) {
            Toast.makeText(this, "队列只有 1 条", Toast.LENGTH_SHORT).show();
            return;
        }
        int next = playQueueIndex + dir;
        if (next < 0) {
            if (queueMode != QUEUE_ORDER) next = playQueue.size() - 1;
            else {
                Toast.makeText(this, "已经是第一集", Toast.LENGTH_SHORT).show();
                return;
            }
        } else if (next >= playQueue.size()) {
            if (queueMode != QUEUE_ORDER) next = 0;
            else {
                Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        playQueueIndex(next);
    }

    // ---------------- 播放列表侧边抽屉 ----------------
    private View queueDrawer, queueDrawerPanel;
    private android.widget.ListView queueDrawerList;
    private TextView queueDrawerTitle, queueDrawerSub, queueDrawerMode, queueDrawerEmpty;
    private QueueDrawerAdapter queueDrawerAdapter;
    private boolean queueDrawerOpen = false;

    /** 侧边播放列表适配器：直接读写 playQueue，当前播放项高亮。 */
    private class QueueDrawerAdapter extends android.widget.BaseAdapter {
        @Override
        public int getCount() {
            return playQueue.size();
        }

        @Override
        public Object getItem(int position) {
            return position >= 0 && position < playQueue.size() ? playQueue.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final int i = position;
            if (i < 0 || i >= playQueue.size()) return new View(MainActivity.this);
            PlayQueueItem it = playQueue.get(i);
            boolean current = i == playQueueIndex;

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(4), dp(10));
            row.setBackgroundColor(current ? P.soft : Color.TRANSPARENT);

            TextView idx = new TextView(MainActivity.this);
            idx.setText(current ? "▶" : String.valueOf(i + 1));
            idx.setTextColor(current ? P.accent : P.dim);
            idx.setTextSize(12);
            idx.setGravity(Gravity.CENTER);
            row.addView(idx, new LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout col = new LinearLayout(MainActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(MainActivity.this);
            String base = it.title == null || it.title.trim().isEmpty()
                    ? (it.local ? mediaNameFromUrl(it.source) : "未命名") : it.title.trim();
            title.setText(base);
            title.setTextColor(current ? P.accentInk : P.text);
            title.setTextSize(13);
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(title);
            TextView sub = new TextView(MainActivity.this);
            String kind = it.type == TYPE_AUDIO ? "音频" : "视频";
            sub.setText(current ? "正在播放 · " + kind : (it.local ? "本地" : "网络") + " · " + kind);
            sub.setTextColor(current ? P.accent : P.dim);
            sub.setTextSize(11);
            sub.setSingleLine(true);
            col.addView(sub);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView remove = new TextView(MainActivity.this);
            remove.setText("✕");
            remove.setTextColor(P.dim);
            remove.setTextSize(13);
            remove.setGravity(Gravity.CENTER);
            remove.setContentDescription("从播放列表移除");
            remove.setPadding(dp(8), dp(8), dp(8), dp(8));
            remove.setOnClickListener(v -> removeQueueItem(i));
            row.addView(remove, new LinearLayout.LayoutParams(dp(36), dp(36)));

            row.setOnClickListener(v -> {
                if (i != playQueueIndex) playQueueIndex(i);
                closeQueueDrawer(true);
            });
            return row;
        }
    }

    private void ensureQueueDrawer() {
        if (queueDrawer != null || playerPanel == null) return;
        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setBackgroundColor(0x99000000);
        root.setVisibility(View.GONE);
        root.setClickable(true);
        root.setOnClickListener(v -> closeQueueDrawer(true));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int panelW = Math.min(dp(320),
                (int) (getResources().getDisplayMetrics().widthPixels * 0.84f));
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.gravity = Gravity.END;
        panel.setLayoutParams(plp);
        panel.setBackgroundColor(P.card);
        panel.setClickable(true);
        panel.setElevation(dp(12));

        // 顶部 / 底部按安全区留白，避免标题压到状态栏或列表被手势条挡住
        View topPad = new View(this);
        panel.addView(topPad, new LinearLayout.LayoutParams(1, Math.max(watchInsetTop, dp(12))));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(6), dp(8), dp(6));
        queueDrawerTitle = new TextView(this);
        queueDrawerTitle.setText("播放列表");
        queueDrawerTitle.setTextColor(P.text);
        queueDrawerTitle.setTextSize(16);
        queueDrawerTitle.getPaint().setFakeBoldText(true);
        header.addView(queueDrawerTitle);
        queueDrawerSub = new TextView(this);
        queueDrawerSub.setTextColor(P.dim);
        queueDrawerSub.setTextSize(11);
        queueDrawerSub.setPadding(dp(8), 0, 0, 0);
        header.addView(queueDrawerSub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextColor(P.dim);
        close.setTextSize(15);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭播放列表");
        close.setPadding(dp(10), dp(8), dp(10), dp(8));
        close.setOnClickListener(v -> closeQueueDrawer(true));
        header.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        panel.addView(header);

        queueDrawerMode = new TextView(this);
        queueDrawerMode.setTextColor(P.accent);
        queueDrawerMode.setTextSize(12);
        queueDrawerMode.setPadding(dp(16), dp(4), dp(16), dp(10));
        queueDrawerMode.setContentDescription("切换循环模式");
        queueDrawerMode.setOnClickListener(v -> cycleQueueMode());
        panel.addView(queueDrawerMode);

        View divider = new View(this);
        divider.setBackgroundColor(P.divider);
        panel.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        FrameLayout listWrap = new FrameLayout(this);
        queueDrawerList = new android.widget.ListView(this);
        queueDrawerList.setDivider(null);
        queueDrawerList.setDividerHeight(0);
        queueDrawerList.setSelector(android.R.color.transparent);
        queueDrawerList.setVerticalScrollBarEnabled(true);
        queueDrawerAdapter = new QueueDrawerAdapter();
        queueDrawerList.setAdapter(queueDrawerAdapter);
        listWrap.addView(queueDrawerList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        queueDrawerEmpty = new TextView(this);
        queueDrawerEmpty.setText("播放列表为空");
        queueDrawerEmpty.setTextColor(P.dim);
        queueDrawerEmpty.setTextSize(13);
        queueDrawerEmpty.setGravity(Gravity.CENTER);
        queueDrawerEmpty.setVisibility(View.GONE);
        listWrap.addView(queueDrawerEmpty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        panel.addView(listWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View bottomPad = new View(this);
        panel.addView(bottomPad, new LinearLayout.LayoutParams(1, Math.max(watchInsetBottom, dp(8))));

        root.addView(panel);
        ((ViewGroup) playerPanel).addView(root);
        queueDrawer = root;
        queueDrawerPanel = panel;
    }

    private void refreshQueueDrawer() {
        if (queueDrawer == null || queueDrawerAdapter == null) return;
        if (queueDrawerPanel != null) queueDrawerPanel.setBackgroundColor(P.card);
        if (queueDrawerTitle != null) queueDrawerTitle.setTextColor(P.text);
        if (queueDrawerEmpty != null) queueDrawerEmpty.setTextColor(P.dim);
        boolean empty = playQueue.isEmpty();
        if (queueDrawerList != null) queueDrawerList.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (queueDrawerEmpty != null) queueDrawerEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (queueDrawerSub != null) {
            queueDrawerSub.setText(empty ? "" : (Math.max(0, playQueueIndex) + 1) + " / " + playQueue.size());
        }
        if (queueDrawerMode != null) {
            queueDrawerMode.setTextColor(P.accent);
            queueDrawerMode.setText("循环模式：" + queueModeLabel() + "  ⇄");
        }
        queueDrawerAdapter.notifyDataSetChanged();
    }

    private void cycleQueueMode() {
        queueMode = (queueMode + 1) % 3;
        synchronized (syncLock) {
            if (playbackPrefs != null) playbackPrefs.edit().putInt("queue_mode", queueMode).apply();
            touchSyncSettingsLocked();
        }
        refreshQueueDrawer();
        Toast.makeText(this, "循环模式：" + queueModeLabel(), Toast.LENGTH_SHORT).show();
        syncPlaybackService();
    }

    private void toggleQueueDrawer() {
        if (queueDrawerOpen) closeQueueDrawer(true);
        else openQueueDrawer();
    }

    private void openQueueDrawer() {
        if (playerType == TYPE_IMAGE) {
            Toast.makeText(this, "图片浏览不进入播放列表", Toast.LENGTH_SHORT).show();
            return;
        }
        ensureQueueDrawer();
        if (queueDrawer == null) return;
        refreshQueueDrawer();
        if (queueDrawerOpen) return;
        queueDrawerOpen = true;
        showPlayerOverlay();
        queueDrawer.setVisibility(View.VISIBLE);
        queueDrawer.setAlpha(0f);
        queueDrawer.animate().alpha(1f).setDuration(160).start();
        int w = queueDrawerPanel.getWidth() > 0 ? queueDrawerPanel.getWidth() : dp(320);
        queueDrawerPanel.setTranslationX(w);
        queueDrawerPanel.animate().translationX(0f).setDuration(220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void closeQueueDrawer(boolean animate) {
        if (!queueDrawerOpen || queueDrawer == null) return;
        queueDrawerOpen = false;
        queueDrawer.animate().cancel();
        queueDrawerPanel.animate().cancel();
        if (!animate) {
            queueDrawer.setVisibility(View.GONE);
            queueDrawer.setAlpha(1f);
            queueDrawerPanel.setTranslationX(0f);
            return;
        }
        int w = queueDrawerPanel.getWidth() > 0 ? queueDrawerPanel.getWidth() : dp(320);
        queueDrawer.animate().alpha(0f).setDuration(160).start();
        queueDrawerPanel.animate().translationX(w).setDuration(180)
                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                .withEndAction(() -> {
                    if (!queueDrawerOpen && queueDrawer != null) {
                        queueDrawer.setVisibility(View.GONE);
                        queueDrawer.setAlpha(1f);
                        queueDrawerPanel.setTranslationX(0f);
                    }
                }).start();
    }

    private void removeQueueItem(int index) {
        if (index < 0 || index >= playQueue.size()) return;
        boolean removingCurrent = index == playQueueIndex;
        playQueue.remove(index);
        if (playQueue.isEmpty()) {
            playQueueIndex = -1;
            refreshQueueDrawer();
            Toast.makeText(this, "播放列表已清空", Toast.LENGTH_SHORT).show();
            syncPlaybackService();
            return;
        }
        if (index < playQueueIndex) {
            playQueueIndex--;
            refreshQueueDrawer();
            return;
        }
        if (removingCurrent) {
            int next = Math.min(index, playQueue.size() - 1);
            playQueueIndex = next;
            refreshQueueDrawer();
            playQueueIndex(next);
            return;
        }
        refreshQueueDrawer();
        syncPlaybackService();
    }

    private String queueModeLabel() {
        if (queueMode == QUEUE_LOOP_ALL) return "列表循环";
        if (queueMode == QUEUE_LOOP_ONE) return "单集循环";
        return "顺序播放";
    }

    private boolean canPrevQueue() {
        if (playQueue.size() <= 1) return false;
        return playQueueIndex > 0 || queueMode != QUEUE_ORDER;
    }

    private boolean canNextQueue() {
        if (playQueue.size() <= 1) return false;
        return playQueueIndex < playQueue.size() - 1 || queueMode != QUEUE_ORDER;
    }

    private String shortQueueTitle(String title) {
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) return "未命名";
        return t.length() > 28 ? t.substring(0, 28) + "…" : t;
    }

    private void stopPlayer() {
        saveCurrentPlaybackNow();
        releaseExoPlayer();
        exoActive = false;
        exoSource = "";
        exoAudioUrl = "";
        exoTriedDropAudio = false;
        exoTriedRefresh = false;
        try {
            if (playerVideo != null) playerVideo.stopPlayback();
        } catch (Throwable ignored) {
        }
        if (audioPlayer != null) {
            try {
                audioPlayer.reset();
            } catch (Throwable ignored) {
            }
            try {
                audioPlayer.release();
            } catch (Throwable ignored) {
            }
            audioPlayer = null;
        }
        currentMp = null;
        ui.removeCallbacks(progressTick);
        audioPrepared = false;
        audioPlaying = false;
        focusDucked = false;
        if (playerAudioToggle != null) playerAudioToggle.setImageResource(R.drawable.ic_resume);
        if (playerTime != null) playerTime.setText("00:00");
        if (playerDuration != null) playerDuration.setText("00:00");
        if (playerAudioSeek != null) playerAudioSeek.setProgress(0);
        PlaybackService.stopPlayback(this);
    }

    // ---------------- 播放进度 / 最近播放 / 字幕 ----------------

    private long loadPlaybackPosition(String source) {
        if (playbackPrefs == null || source == null || source.isEmpty()) return 0;
        return playbackPrefs.getLong("pos_" + hashKey(source), 0);
    }

    /** 保存进度并同步最近播放的“看到哪”；临近结尾则清掉进度，下次从头开始。 */
    private void savePlaybackPosition(String source, int pos, int dur, String title,
                                      int type, boolean local) {
        if (playbackPrefs == null || source == null || source.isEmpty()) return;
        long usablePos = pos;
        boolean usable = dur > 0 && pos > 5000 && pos < dur - 5000;
        if (!usable) {
            usablePos = 0;
            playbackPrefs.edit().remove("pos_" + hashKey(source)).apply();
            removeProgressMetaEntry(source);
        } else {
            playbackPrefs.edit().putLong("pos_" + hashKey(source), pos).apply();
            upsertProgressMetaEntry(source, title, pos, dur, System.currentTimeMillis());
        }
        if (type != TYPE_IMAGE) {
            touchRecentPlayed(source, title, type, local, (int) usablePos, dur);
        }
    }

    private JSONArray loadProgressMeta() {
        if (playbackPrefs == null) return new JSONArray();
        try {
            String raw = playbackPrefs.getString("progress_meta", "");
            if (raw == null || raw.isEmpty()) return new JSONArray();
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private void saveProgressMeta(JSONArray meta) {
        if (playbackPrefs == null) return;
        try {
            playbackPrefs.edit().putString("progress_meta",
                    meta == null ? "[]" : meta.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void upsertProgressMetaEntry(String source, String title, long posMs,
                                         long durMs, long updatedAt) {
        if (playbackPrefs == null || source == null) return;
        String key = source.trim();
        if (key.isEmpty()) return;
        String t = title == null ? "" : title.trim();
        if (t.isEmpty()) t = mediaNameFromUrl(source);
        if (t.isEmpty()) {
            try { t = new File(source).getName(); } catch (Throwable ignored) { }
        }
        t = syncTruncate(t, 200);
        try {
            JSONArray meta = loadProgressMeta();
            JSONArray next = new JSONArray();
            for (int i = 0; i < meta.length(); i++) {
                JSONObject o = meta.optJSONObject(i);
                if (o == null) continue;
                String existing = o.optString("key", "").trim();
                if (key.equals(existing)) continue;
                next.put(o);
            }
            next.put(new JSONObject()
                    .put("key", key)
                    .put("title", t)
                    .put("positionMs", Math.max(0L, posMs))
                    .put("durationMs", Math.max(0L, durMs))
                    .put("updatedAt", Math.max(0L, updatedAt)));
            saveProgressMeta(next);
        } catch (Throwable ignored) {
        }
    }

    private void removeProgressMetaEntry(String source) {
        if (playbackPrefs == null || source == null) return;
        String key = source.trim();
        if (key.isEmpty()) return;
        try {
            JSONArray meta = loadProgressMeta();
            JSONArray next = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < meta.length(); i++) {
                JSONObject o = meta.optJSONObject(i);
                if (o == null) { changed = true; continue; }
                String existing = o.optString("key", "").trim();
                if (key.equals(existing)) { changed = true; continue; }
                next.put(o);
            }
            if (changed) saveProgressMeta(next);
        } catch (Throwable ignored) {
        }
    }

    private void migrateProgressMetaKey(String oldPath, String newPath) {
        if (playbackPrefs == null || oldPath == null || newPath == null) return;
        String oldKey = oldPath.trim();
        String newKey = newPath.trim();
        if (oldKey.isEmpty() || newKey.isEmpty()) return;
        try {
            JSONArray meta = loadProgressMeta();
            JSONArray next = new JSONArray();
            boolean changed = false;
            for (int i = 0; i < meta.length(); i++) {
                JSONObject o = meta.optJSONObject(i);
                if (o == null) continue;
                if (oldKey.equals(o.optString("key", "").trim())) {
                    o.put("key", newKey);
                    try { o.put("title", syncTruncate(new File(newPath).getName(), 200)); }
                    catch (Throwable ignored) { }
                    changed = true;
                }
                next.put(o);
            }
            if (changed) saveProgressMeta(next);
        } catch (Throwable ignored) {
        }
    }

    private void maybeResumePlayback(MediaPlayer mp, String source) {
        if (mp == null || source == null || !source.equals(watchSource)) return;
        try {
            int dur = mp.getDuration();
            int target = pendingPlayerSeek >= 0 ? pendingPlayerSeek : (int) loadPlaybackPosition(source);
            pendingPlayerSeek = -1;
            if (target > 5000 && dur > 0 && target < dur - 5000) {
                mp.seekTo(target);
                Toast.makeText(this, "已从上次位置继续播放 · " + fmtTime(target),
                        Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    private int currentPlaybackDuration() {
        try {
            if (playerType == TYPE_VIDEO && exoActive && exoPlayer != null) {
                long d = exoPlayer.getDuration();
                return d == C.TIME_UNSET || d < 0 ? 0 : (int) d;
            }
            if (currentMp != null) return currentMp.getDuration();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private void saveCurrentPlaybackNow() {
        if (watchSource == null || watchSource.isEmpty() || playerType == TYPE_IMAGE) return;
        savePlaybackPosition(watchSource, currentPlaybackPosition(), currentPlaybackDuration(),
                watchTitle, playerType, watchLocal);
        renderRecentPlayedRow();
    }

    /** 最近播放放在 SharedPreferences 的 JSON 数组里，最多 10 条，最新在前。 */
    private void touchRecentPlayed(String source, String title, int type, boolean local,
                                   int pos, int dur) {
        if (playbackPrefs == null || source == null || source.isEmpty()) return;
        try {
            JSONArray old = loadRecentPlayed();
            JSONArray next = new JSONArray();
            JSONObject item = new JSONObject();
            item.put("key", source);
            item.put("title", title == null || title.isEmpty() ? mediaNameFromUrl(source) : title);
            item.put("type", type);
            item.put("local", local);
            item.put("pos", Math.max(0, pos));
            item.put("dur", Math.max(0, dur));
            item.put("time", System.currentTimeMillis());
            next.put(item);
            for (int i = 0; i < old.length() && next.length() < 10; i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null || source.equals(o.optString("key", ""))) continue;
                next.put(o);
            }
            playbackPrefs.edit().putString("recent", next.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private JSONArray loadRecentPlayed() {
        if (playbackPrefs == null) return new JSONArray();
        try {
            String raw = playbackPrefs.getString("recent", "");
            if (raw == null || raw.isEmpty()) return new JSONArray();
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private void renderRecentPlayedRow() {
        if (filesRecent == null) return;
        filesRecent.removeAllViews();
        JSONArray recent = loadRecentPlayed();
        int shown = 0;
        for (int i = 0; i < recent.length(); i++) {
            JSONObject o = recent.optJSONObject(i);
            if (o == null) continue;
            String key = o.optString("key", "");
            boolean local = o.optBoolean("local", false);
            if (key.isEmpty()) continue;
            if (local && !key.startsWith("content://") && !new File(key).exists()) continue;

            String title = o.optString("title", "");
            if (title.isEmpty()) title = mediaNameFromUrl(key);
            if (title.length() > 22) title = title.substring(0, 22) + "…";
            int pos = o.optInt("pos", 0);
            String sub = pos > 5000 ? "看到 " + fmtTime(pos) : "从头播放";
            final JSONObject entry = o;

            TextView pill = new TextView(this);
            pill.setText(title + "\n" + sub);
            pill.setTextSize(12);
            pill.setTextColor(P.text);
            pill.setTag("text");
            pill.setBackground(softPill());
            pill.setPadding(dp(12), dp(8), dp(12), dp(8));
            pill.setMaxLines(2);
            pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pill.setOnClickListener(v -> openRecentPlayed(entry));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(8));
            filesRecent.addView(pill, lp);
            shown++;
            if (shown >= 8) break;
        }
        if (filesRecentWrap != null) {
            filesRecentWrap.setVisibility(shown > 0 ? View.VISIBLE : View.GONE);
        }
    }

    private void openRecentPlayed(JSONObject o) {
        String key = o.optString("key", "");
        if (key.isEmpty()) return;
        int type = o.optInt("type", TYPE_VIDEO);
        boolean local = o.optBoolean("local", false);
        if (local && !key.startsWith("content://") && !new File(key).exists()) {
            Toast.makeText(this, "文件已不存在，正在从最近播放移除", Toast.LENGTH_SHORT).show();
            removeRecentPlayed(key);
            return;
        }
        String title = o.optString("title", mediaNameFromUrl(key));
        openPlayer(key, type, title, local);
    }

    private void removeRecentPlayed(String key) {
        if (playbackPrefs == null) return;
        try {
            JSONArray old = loadRecentPlayed();
            JSONArray next = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null || key.equals(o.optString("key", ""))) continue;
                next.put(o);
            }
            playbackPrefs.edit().putString("recent", next.toString()).apply();
        } catch (Throwable ignored) {
        }
        renderRecentPlayedRow();
    }

    private void confirmClearRecentPlayed() {
        dialogBuilder()
                .setTitle("清空最近播放")
                .setMessage("只会清除播放记录，不会删除任何文件。")
                .setPositiveButton("清空", (d, w) -> {
                    if (playbackPrefs != null) playbackPrefs.edit().remove("recent").apply();
                    renderRecentPlayedRow();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateSubtitleText(int pos) {
        if (playerSubtitleText == null) return;
        if (playerType != TYPE_VIDEO || watchSubtitles.isEmpty()) {
            playerSubtitleText.setVisibility(View.GONE);
            return;
        }
        int queryPos = Math.max(0, pos - subtitleDelayMs);
        String text = SubtitleUtil.textAt(watchSubtitles, queryPos);
        if (text == null || text.isEmpty()) {
            playerSubtitleText.setVisibility(View.GONE);
        } else {
            if (!text.contentEquals(playerSubtitleText.getText())) playerSubtitleText.setText(text);
            playerSubtitleText.setVisibility(View.VISIBLE);
        }
    }

    /** 字幕字号 / 描边 / 背景 / 垂直位置，立即生效并写入偏好 */
    private void applySubtitleStyle() {
        if (playerSubtitleText == null) return;
        try {
            playerSubtitleText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
                    Math.max(8f, 15f * subtitleFontScale));
            if (subtitleStroke) {
                playerSubtitleText.setShadowLayer(4f, 0f, 0f, Color.BLACK);
            } else {
                playerSubtitleText.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
            }
            if (subtitleBg) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor("#A6000000"));
                bg.setCornerRadius(dp(6));
                playerSubtitleText.setBackground(bg);
            } else {
                playerSubtitleText.setBackground(null);
            }
            ViewGroup.LayoutParams raw = playerSubtitleText.getLayoutParams();
            if (raw instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                lp.bottomMargin = Math.max(dp(12), dp(16) + Math.round(subtitleBottomPct / 100f * dp(220)));
                playerSubtitleText.setLayoutParams(lp);
            }
            playerSubtitleText.setPadding(dp(14), dp(7), dp(14), dp(7));
        } catch (Throwable ignored) {
        }
    }

    private void saveSubtitlePrefs() {
        try {
            synchronized (syncLock) {
                prefs.edit()
                        .putInt("subtitle_delay_ms", subtitleDelayMs)
                        .putFloat("subtitle_font_scale", subtitleFontScale)
                        .putBoolean("subtitle_stroke", subtitleStroke)
                        .putBoolean("subtitle_bg", subtitleBg)
                        .putInt("subtitle_bottom_pct", subtitleBottomPct)
                        .apply();
                touchSyncSettingsLocked();
            }
        } catch (Throwable ignored) {
        }
    }

    private void showSubtitleDialog() {
        if (playerType != TYPE_VIDEO) {
            Toast.makeText(this, "字幕只用于视频", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Integer> actions = new ArrayList<>();
        String sidecar = "";
        if (watchLocal && watchSource != null && !watchSource.startsWith("content://")) {
            sidecar = SubtitleUtil.findSidecar(watchSource);
        }
        if (!watchSubtitles.isEmpty()) {
            labels.add("关闭字幕");
            actions.add(1);
        }
        if (!sidecar.isEmpty() && !new File(sidecar).getName().equals(watchSubtitleName)) {
            labels.add("使用同目录字幕：" + new File(sidecar).getName());
            actions.add(2);
        }
        labels.add("选择字幕文件…");
        actions.add(3);
        labels.add("字幕延迟：" + subtitleDelayLabel());
        actions.add(4);
        labels.add("字幕样式与位置…");
        actions.add(5);

        final String sidecarPath = sidecar;
        dialogBuilder()
                .setTitle("字幕")
                .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                    int action = actions.get(which);
                    if (action == 1) {
                        clearSubtitle(true);
                    } else if (action == 2) {
                        applySubtitleFile(sidecarPath);
                    } else if (action == 3) {
                        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        intent.addCategory(Intent.CATEGORY_OPENABLE);
                        intent.setType("*/*");
                        try {
                            startActivityForResult(intent, REQ_SUBTITLE);
                        } catch (Throwable t) {
                            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                        }
                    } else if (action == 4) {
                        showSubtitleDelayDialog();
                    } else if (action == 5) {
                        showSubtitleStyleDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String subtitleDelayLabel() {
        if (subtitleDelayMs == 0) return "0 秒（同步）";
        float sec = subtitleDelayMs / 1000f;
        String v = Math.abs(sec) == (int) Math.abs(sec)
                ? String.format(Locale.getDefault(), "%.0f", Math.abs(sec))
                : String.format(Locale.getDefault(), "%.1f", Math.abs(sec));
        return subtitleDelayMs > 0 ? v + " 秒后出现" : v + " 秒提前";
    }

    private void showSubtitleDelayDialog() {
        final int[] steps = {-1000, -500, 500, 1000};
        final String[] labels = {
                "提前 1 秒 ( -1.0s )",
                "提前 0.5 秒 ( -0.5s )",
                "延后 0.5 秒 ( +0.5s )",
                "延后 1 秒 ( +1.0s )",
                "重置延迟（0 秒）"
        };
        dialogBuilder()
                .setTitle("字幕延迟 · 当前 " + subtitleDelayLabel())
                .setItems(labels, (d, which) -> {
                    if (which >= 0 && which < steps.length) {
                        subtitleDelayMs = clampInt(subtitleDelayMs + steps[which], -30000, 30000);
                    } else {
                        subtitleDelayMs = 0;
                    }
                    saveSubtitlePrefs();
                    updateSubtitleText(currentPlaybackPosition());
                    Toast.makeText(this, "字幕延迟 " + subtitleDelayLabel(), Toast.LENGTH_SHORT).show();
                    showSubtitleDelayDialog();
                })
                .setNegativeButton("完成", null)
                .show();
    }

    private void showSubtitleStyleDialog() {
        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(8), dp(20), dp(4));

        final float oldFontScale = subtitleFontScale;
        final boolean oldStroke = subtitleStroke;
        final boolean oldBg = subtitleBg;
        final int oldBottomPct = subtitleBottomPct;

        final TextView sizeLabel = new TextView(this);
        sizeLabel.setTextColor(P.text);
        sizeLabel.setTextSize(13);
        sizeLabel.setText("字号：" + Math.round(subtitleFontScale * 100) + "%");
        panel.addView(sizeLabel);
        final SeekBar sizeBar = new SeekBar(this);
        sizeBar.setMax(100);
        sizeBar.setProgress(Math.round((subtitleFontScale - 0.7f) / 1.1f * 100f));
        panel.addView(sizeBar);

        final TextView posLabel = new TextView(this);
        posLabel.setTextColor(P.text);
        posLabel.setTextSize(13);
        posLabel.setText("垂直位置：" + subtitleBottomPct + "%（越大越靠上）");
        panel.addView(posLabel);
        final SeekBar posBar = new SeekBar(this);
        posBar.setMax(100);
        posBar.setProgress(subtitleBottomPct);
        panel.addView(posBar);

        final CheckBox strokeBox = new CheckBox(this);
        strokeBox.setText("文字描边 / 阴影");
        strokeBox.setTextColor(P.text);
        strokeBox.setChecked(subtitleStroke);
        panel.addView(strokeBox);

        final CheckBox bgBox = new CheckBox(this);
        bgBox.setText("半透明背景条");
        bgBox.setTextColor(P.text);
        bgBox.setChecked(subtitleBg);
        panel.addView(bgBox);

        final Runnable preview = () -> {
            applySubtitleStyle();
            updateSubtitleText(currentPlaybackPosition());
        };
        final Runnable restore = () -> {
            subtitleFontScale = oldFontScale;
            subtitleStroke = oldStroke;
            subtitleBg = oldBg;
            subtitleBottomPct = oldBottomPct;
            preview.run();
        };

        sizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                subtitleFontScale = 0.7f + progress / 100f * 1.1f;
                sizeLabel.setText("字号：" + Math.round(subtitleFontScale * 100) + "%");
                if (fromUser) preview.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        posBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                subtitleBottomPct = progress;
                posLabel.setText("垂直位置：" + subtitleBottomPct + "%（越大越靠上）");
                if (fromUser) preview.run();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        strokeBox.setOnCheckedChangeListener((b, checked) -> {
            subtitleStroke = checked;
            preview.run();
        });
        bgBox.setOnCheckedChangeListener((b, checked) -> {
            subtitleBg = checked;
            preview.run();
        });

        dialogBuilder()
                .setTitle("字幕样式")
                .setView(panel)
                .setPositiveButton("保存", (d, w) -> {
                    saveSubtitlePrefs();
                    preview.run();
                })
                .setNeutralButton("重置", (d, w) -> {
                    subtitleFontScale = 1f;
                    subtitleStroke = true;
                    subtitleBg = true;
                    subtitleBottomPct = 46;
                    saveSubtitlePrefs();
                    preview.run();
                })
                .setNegativeButton("取消", (d, w) -> restore.run())
                .setOnCancelListener(d -> restore.run())
                .show();
    }

    private void applySubtitleFile(String path) {
        if (path == null || path.isEmpty()) return;
        List<SubtitleUtil.Cue> cues = SubtitleUtil.loadFile(path);
        applySubtitleCues(cues, new File(path).getName());
    }

    private void applySubtitleCues(List<SubtitleUtil.Cue> cues, String name) {
        if (cues == null || cues.isEmpty()) {
            Toast.makeText(this, "没有解析到字幕内容", Toast.LENGTH_SHORT).show();
            return;
        }
        watchSubtitles = cues;
        watchSubtitleName = name == null ? "" : name;
        autoSubtitleOffFor = "";
        Toast.makeText(this, "字幕已加载：" + watchSubtitleName + "（" + cues.size() + " 条）",
                Toast.LENGTH_SHORT).show();
        updateSubtitleText(currentPlaybackPosition());
    }

    private void clearSubtitle(boolean disableAuto) {
        watchSubtitles = Collections.emptyList();
        watchSubtitleName = "";
        if (disableAuto) autoSubtitleOffFor = watchSource;
        if (playerSubtitleText != null) {
            playerSubtitleText.setText("");
            playerSubtitleText.setVisibility(View.GONE);
        }
        Toast.makeText(this, "已关闭字幕", Toast.LENGTH_SHORT).show();
    }

    private int currentPlaybackPosition() {
        try {
            if (playerType == TYPE_VIDEO && exoActive && exoPlayer != null) {
                return (int) Math.max(0, exoPlayer.getCurrentPosition());
            }
            if (currentMp != null) return Math.max(0, currentMp.getCurrentPosition());
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private String fmtTime(int ms) {
        int s = Math.max(0, ms) / 1000;
        int h = s / 3600;
        if (h > 0) return String.format(Locale.getDefault(), "%d:%02d:%02d", h, (s % 3600) / 60, s % 60);
        return String.format(Locale.getDefault(), "%02d:%02d", s / 60, s % 60);
    }

    // ---------------- 本地扫描 ----------------

    private String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_IMAGES};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasMediaPermission() {
        for (String p : mediaPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void startScan() {
        if (scanning) return;
        if (!hasMediaPermission()) {
            scanStatus.setText("需要读取媒体权限");
            scanCount.setText("点击下方「重新扫描」授权后即可扫描手机里的视频、音频和图片");
            requestPermissions(mediaPermissions(), REQ_MEDIA_PERM);
            return;
        }
        scanning = true;
        scanProgress.setVisibility(View.VISIBLE);
        scanBtnProgress.setVisibility(View.VISIBLE);
        btnScanStart.setText("");
        btnScanStart.setEnabled(false);
        scanStatus.setText("正在扫描…");
        scanCount.setText("正在读取媒体库，请稍候");

        final String mode = prefs.getString("scan_mode", "media");
        final String tree = prefs.getString("scan_tree", "");
        final String path = prefs.getString("scan_path", "");
        final boolean wantVideo = prefs.getBoolean("filter_video", true);
        final boolean wantAudio = prefs.getBoolean("filter_audio", true);
        final boolean wantImage = prefs.getBoolean("filter_image", true);
        // 设置项：只保留本次结果，还是与上次结果合并
        final boolean replaceOld = prefs.getBoolean("scan_replace", true);
        final List<MediaItem> base = replaceOld
                ? new ArrayList<>() : new ArrayList<>(localFiles);

        new Thread(() -> {
            List<MediaItem> found = new ArrayList<>(base);
            Set<String> seen = new HashSet<>();
            for (MediaItem m : found) seen.add(m.source);
            boolean failed = false;
            try {
                if ("tree".equals(mode) && !tree.isEmpty()) {
                    Uri rootUri = Uri.parse(tree);
                    String rootId = DocumentsContract.getTreeDocumentId(rootUri);
                    collectFromTree(rootUri, rootId, folderFromDocumentId(rootId),
                            found, seen, 0, wantVideo, wantAudio, wantImage);
                } else if ("path".equals(mode) && !path.isEmpty()) {
                    collectMedia(new File(path), found, seen, 0, wantVideo, wantAudio, wantImage);
                } else {
                    collectMediaStore(found, wantVideo, wantAudio, wantImage, seen);
                }
            } catch (Throwable t) {
                Log.w("VSP", "扫描失败", t);
                failed = true;
            }
            for (MediaItem m : found) {
                if (m.type == TYPE_AUDIO) enrichAudioMeta(m);
            }
            found.sort((a, b) -> Long.compare(b.time, a.time));
            if (found.size() > SCAN_MAX) found = new ArrayList<>(found.subList(0, SCAN_MAX));
            final List<MediaItem> result = found;
            final boolean err = failed;
            ui.post(() -> {
                scanning = false;
                localFiles = result;
                saveScanCache(result);
                scanProgress.setVisibility(View.GONE);
                scanBtnProgress.setVisibility(View.GONE);
                btnScanStart.setText("重新扫描");
                btnScanStart.setEnabled(true);
                renderLocal();
                renderVideos();
                if (err) {
                    scanStatus.setText("扫描失败");
                    scanCount.setText("读取媒体库出错，可以改用「自定义扫描」指定文件夹");
                    Toast.makeText(this, "扫描失败，请改用自定义扫描", Toast.LENGTH_LONG).show();
                } else {
                    scanStatus.setText("扫描完成");
                    scanCount.setText("共找到 " + result.size() + " 个文件 · 视频 "
                            + countType(result, TYPE_VIDEO) + " / 音频 "
                            + countType(result, TYPE_AUDIO) + " / 图片 "
                            + countType(result, TYPE_IMAGE));
                    Toast.makeText(this, "扫描完成，共 " + result.size() + " 个文件",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }, "vsp-scan").start();
    }

    private int countType(List<MediaItem> list, int type) {
        int n = 0;
        for (MediaItem m : list) if (m.type == type) n++;
        return n;
    }

    // ---------------- 扫描结果 / 解析结果持久化 ----------------

    private File scanCacheFile() {
        return new File(getFilesDir(), "scan_cache.json");
    }

    private File lastParseFile() {
        return new File(getFilesDir(), "last_parse.json");
    }

    /** 写入临时文件再改名，避免写一半被杀导致缓存损坏 */
    private boolean writeFileAtomic(File target, String content) {
        try {
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                fo.write(content.getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
            if (target.exists() && !target.delete()) return false;
            return tmp.renameTo(target);
        } catch (Throwable t) {
            Log.w("VSP", "写缓存失败 " + target.getName(), t);
            return false;
        }
    }

    private String readFileText(File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                return readStream(in);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private void saveScanCache(List<MediaItem> list) {
        if (list == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (MediaItem m : list) {
                JSONObject o = new JSONObject();
                o.put("s", m.source);
                o.put("n", m.name);
                o.put("z", m.size);
                o.put("t", m.time);
                o.put("y", m.type);
                o.put("i", m.id);
                o.put("d", m.duration);
                o.put("ti", m.title == null ? "" : m.title);
                o.put("ar", m.artist == null ? "" : m.artist);
                o.put("al", m.album == null ? "" : m.album);
                o.put("fo", m.folder == null ? "" : m.folder);
                o.put("ai", m.albumId);
                o.put("cp", m.coverPath == null ? "" : m.coverPath);
                arr.put(o);
            }
            JSONObject root = new JSONObject();
            root.put("ts", System.currentTimeMillis());
            root.put("items", arr);
            final String json = root.toString();
            new Thread(() -> writeFileAtomic(scanCacheFile(), json), "vsp-save-scan").start();
        } catch (Throwable t) {
            Log.w("VSP", "序列化扫描结果失败", t);
        }
    }

    private void loadScanCache() {
        try {
            File f = scanCacheFile();
            if (!f.exists()) return;
            String json = readFileText(f);
            if (json.isEmpty()) return;
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("items");
            if (arr == null) return;
            List<MediaItem> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String src = o.optString("s", "");
                if (src.isEmpty()) continue;
                MediaItem m = new MediaItem(src, o.optString("n", "未知文件"),
                        o.optLong("z", 0), o.optLong("t", 0), o.optInt("y", TYPE_VIDEO),
                        o.optLong("i", -1), o.optLong("d", 0));
                m.title = o.optString("ti", "");
                m.artist = o.optString("ar", "");
                m.album = o.optString("al", "");
                String fo = o.optString("fo", "");
                if (!fo.isEmpty()) m.folder = fo;
                m.albumId = o.optLong("ai", -1);
                m.coverPath = o.optString("cp", "");
                list.add(m);
            }
            if (list.isEmpty()) return;
            localFiles = list;
            renderLocal();
            renderVideos();
            long ts = root.optLong("ts", 0);
            if (scanStatus != null) scanStatus.setText("已恢复上次扫描结果");
            if (scanCount != null) {
                scanCount.setText("共 " + list.size() + " 个文件 · 视频 "
                        + countType(list, TYPE_VIDEO) + " / 音频 "
                        + countType(list, TYPE_AUDIO) + " / 图片 "
                        + countType(list, TYPE_IMAGE)
                        + (ts > 0 ? " · " + relativeTime(ts) : ""));
            }
            if (btnScanStart != null) btnScanStart.setText("重新扫描");
            // 旧版缓存没有音频标签：后台补读一次，立刻刷新列表和缓存
            final List<MediaItem> needTags = new ArrayList<>();
            for (MediaItem m : list) {
                if (m.type == TYPE_AUDIO
                        && (m.title == null || m.title.isEmpty())
                        && (m.artist == null || m.artist.isEmpty())
                        && (m.album == null || m.album.isEmpty())) {
                    needTags.add(m);
                }
            }
            if (!needTags.isEmpty()) {
                new Thread(() -> {
                    boolean any = false;
                    for (MediaItem m : needTags) {
                        String ot = m.title == null ? "" : m.title;
                        String oa = m.artist == null ? "" : m.artist;
                        String oal = m.album == null ? "" : m.album;
                        enrichAudioMeta(m, true);
                        if (!ot.equals(m.title == null ? "" : m.title)
                                || !oa.equals(m.artist == null ? "" : m.artist)
                                || !oal.equals(m.album == null ? "" : m.album)) {
                            any = true;
                        }
                    }
                    if (any) {
                        ui.post(() -> {
                            if (localFiles == list) {
                                saveScanCache(list);
                                renderLocal();
                            }
                        });
                    }
                }, "vsp-scan-tags").start();
            }
        } catch (Throwable t) {
            Log.w("VSP", "恢复扫描结果失败", t);
        }
    }

    private String relativeTime(long ts) {
        long d = System.currentTimeMillis() - ts;
        if (d < 60_000L) return "刚刚扫描";
        if (d < 3_600_000L) return (d / 60_000L) + " 分钟前扫描";
        if (d < 86_400_000L) return (d / 3_600_000L) + " 小时前扫描";
        return (d / 86_400_000L) + " 天前扫描";
    }

    private void saveLastParse(String url, JSONObject data) {
        if (data == null) return;
        try {
            JSONObject root = new JSONObject();
            root.put("url", url == null ? "" : url);
            root.put("tab", currentTab);
            root.put("ts", System.currentTimeMillis());
            root.put("data", data);
            final String json = root.toString();
            new Thread(() -> writeFileAtomic(lastParseFile(), json), "vsp-save-parse").start();
        } catch (Throwable t) {
            Log.w("VSP", "序列化解析结果失败", t);
        }
    }

    private void loadLastParse() {
        try {
            File f = lastParseFile();
            if (!f.exists()) return;
            String json = readFileText(f);
            if (json.isEmpty()) return;
            JSONObject root = new JSONObject(json);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return;
            parsedData = data;
            currentUrl = root.optString("url", "");
            currentThumb = data.optString("thumbnail", "");
            String tab = root.optString("tab", "videos");
            if (!tab.isEmpty()) currentTab = tab;
            if (!currentUrl.isEmpty() && urlInput != null) urlInput.setText(currentUrl);
            // 上次解析结果超过有效期就自动重解析，避免直链过期后用户对着旧列表发呆。
            long savedAt = root.optLong("ts", 0);
            int ttl = prefs.getInt("parse_ttl", 600);
            if (savedAt > 0 && ttl > 0 && System.currentTimeMillis() - savedAt > ttl * 1000L)
                pendingReparse = true;
            resultMeta.setVisibility(View.VISIBLE);
            formatHeader.setVisibility(View.VISIBLE);
            tabs.setVisibility(View.VISIBLE);
            refreshParseActions(data);
            formatExpanded = false;
            resultTitle.setText(data.optString("title", ""));
            resultUploader.setText(data.optString("uploader", ""));
            loadThumb(resultThumb, currentThumb);
            refreshFormatTabColors();
            showFormatsFromCache();
        } catch (Throwable t) {
            Log.w("VSP", "恢复解析结果失败", t);
        }
    }

    /** 扫描手机媒体库：视频 / 音频 / 图片，按修改时间倒序 */
    private void collectMediaStore(List<MediaItem> out, boolean video, boolean audio, boolean image,
                                   Set<String> seen) {
        if (video) queryMedia(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, TYPE_VIDEO, out, true, seen);
        if (audio) queryMedia(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, TYPE_AUDIO, out, true, seen);
        if (image) queryMedia(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, TYPE_IMAGE, out, false, seen);
    }

    private void queryMedia(Uri base, int type, List<MediaItem> out, boolean hasDuration, Set<String> seen) {
        boolean audio = type == TYPE_AUDIO;
        boolean relPath = Build.VERSION.SDK_INT >= 29;
        List<String> cols = new ArrayList<>();
        cols.add(MediaStore.MediaColumns._ID);
        cols.add(MediaStore.MediaColumns.DISPLAY_NAME);
        cols.add(MediaStore.MediaColumns.SIZE);
        cols.add(MediaStore.MediaColumns.DATE_MODIFIED);
        if (hasDuration) cols.add(MediaStore.MediaColumns.DURATION);
        String pathCol = relPath ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
        cols.add(pathCol);
        if (audio) {
            cols.add(MediaStore.Audio.Media.TITLE);
            cols.add(MediaStore.Audio.Media.ARTIST);
            cols.add(MediaStore.Audio.Media.ALBUM);
            cols.add(MediaStore.Audio.Media.ALBUM_ID);
        }
        Cursor c = null;
        try {
            c = getContentResolver().query(base, cols.toArray(new String[0]),
                    null, null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (c == null) return;
            int pathIdx = c.getColumnIndex(pathCol);
            int titleIdx = audio ? c.getColumnIndex(MediaStore.Audio.Media.TITLE) : -1;
            int artistIdx = audio ? c.getColumnIndex(MediaStore.Audio.Media.ARTIST) : -1;
            int albumIdx = audio ? c.getColumnIndex(MediaStore.Audio.Media.ALBUM) : -1;
            int albumIdIdx = audio ? c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID) : -1;
            while (c.moveToNext() && out.size() < SCAN_MAX) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long size = c.isNull(2) ? 0 : c.getLong(2);
                long sec = c.isNull(3) ? 0 : c.getLong(3);
                long dur = 0;
                if (hasDuration && c.getColumnCount() > 4 && !c.isNull(4)) dur = c.getLong(4);
                if (name == null) name = "未知文件";
                Uri item = ContentUris.withAppendedId(base, id);
                if (seen != null && !seen.add(item.toString())) continue;
                MediaItem m = new MediaItem(item.toString(), name, size, sec * 1000, type, id, dur);
                if (pathIdx >= 0 && !c.isNull(pathIdx)) {
                    String p = c.getString(pathIdx);
                    if (p != null && !p.trim().isEmpty()) {
                        String pp = p.trim();
                        m.folder = relPath ? pp : folderFromSource(pp);
                    }
                }
                if (audio) {
                    if (titleIdx >= 0 && !c.isNull(titleIdx)) m.title = cleanMetaTag(c.getString(titleIdx));
                    if (artistIdx >= 0 && !c.isNull(artistIdx)) m.artist = cleanMetaTag(c.getString(artistIdx));
                    if (albumIdx >= 0 && !c.isNull(albumIdx)) m.album = cleanMetaTag(c.getString(albumIdx));
                    long albumId = albumIdIdx >= 0 && !c.isNull(albumIdIdx) ? c.getLong(albumIdIdx) : -1;
                    if (albumId > 0) {
                        m.albumId = albumId;
                        m.coverPath = "content://media/external/audio/albumart/" + albumId;
                    }
                }
                out.add(m);
            }
        } catch (Throwable t) {
            Log.w("VSP", "扫描媒体库失败 " + base, t);
        } finally {
            if (c != null) c.close();
        }
    }

    /** 读取音频文件标签：优先 MediaStore 字段，其余用 MediaMetadataRetriever（SAF / 本地文件）。 */
    private void enrichAudioMeta(MediaItem m) {
        enrichAudioMeta(m, false);
    }

    private void enrichAudioMeta(MediaItem m, boolean force) {
        if (m == null || m.type != TYPE_AUDIO || m.source == null) return;
        if (!force && m.id > 0 && m.source.startsWith("content://")) return;
        boolean full = m.title != null && !m.title.isEmpty()
                && m.artist != null && !m.artist.isEmpty()
                && m.album != null && !m.album.isEmpty();
        if (full) return;
        android.media.MediaMetadataRetriever r = new android.media.MediaMetadataRetriever();
        try {
            if (m.source.startsWith("content://")) r.setDataSource(MainActivity.this, Uri.parse(m.source));
            else r.setDataSource(m.source);
            if (m.title == null || m.title.isEmpty()) {
                m.title = cleanMetaTag(r.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_TITLE));
            }
            if (m.artist == null || m.artist.isEmpty()) {
                m.artist = cleanMetaTag(r.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST));
                if (m.artist.isEmpty()) {
                    m.artist = cleanMetaTag(r.extractMetadata(
                            android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
                }
            }
            if (m.album == null || m.album.isEmpty()) {
                m.album = cleanMetaTag(r.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM));
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 通过 SAF 目录树递归遍历，无需额外存储权限；Android 11+ 也能扫到真实目录 */
    private void collectFromTree(Uri tree, String parentId, String folder, List<MediaItem> out,
                                 Set<String> seen, int depth,
                                 boolean wantVideo, boolean wantAudio, boolean wantImage) {
        if (depth > 3 || out.size() >= SCAN_MAX) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        Cursor c = null;
        try {
            c = getContentResolver().query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
            }, null, null, null);
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                long size = c.isNull(3) ? 0 : c.getLong(3);
                long time = c.isNull(4) ? 0 : c.getLong(4);
                if (id == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    String childFolder = folder == null || folder.isEmpty()
                            ? (name == null ? "" : name) : folder + "/" + (name == null ? "" : name);
                    collectFromTree(tree, id, childFolder, out, seen, depth + 1,
                            wantVideo, wantAudio, wantImage);
                } else if (name != null && out.size() < SCAN_MAX) {
                    int t = guessType(name);
                    if ((t == TYPE_VIDEO && !wantVideo)
                            || (t == TYPE_AUDIO && !wantAudio)
                            || (t == TYPE_IMAGE && !wantImage)) continue;
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                    if (seen.add(doc.toString())) {
                        MediaItem m = new MediaItem(doc.toString(), name, size, time, t, -1, 0);
                        m.folder = folder == null ? "" : folder;
                        out.add(m);
                    }
                }
            }
        } finally {
            if (c != null) c.close();
        }
    }

    private void collectMedia(File dir, List<MediaItem> out, Set<String> seen, int depth,
                              boolean wantVideo, boolean wantAudio, boolean wantImage) {
        if (dir == null || !dir.isDirectory() || depth > 3 || out.size() >= SCAN_MAX) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (out.size() >= SCAN_MAX) break;
            if (f.isDirectory()) {
                collectMedia(f, out, seen, depth + 1, wantVideo, wantAudio, wantImage);
                continue;
            }
            String n = f.getName();
            int t = guessType(n);
            if (t < 0) continue;
            if ((t == TYPE_VIDEO && !wantVideo) || (t == TYPE_AUDIO && !wantAudio)
                    || (t == TYPE_IMAGE && !wantImage)) continue;
            if (seen.add(f.getAbsolutePath())) {
                out.add(new MediaItem(f.getAbsolutePath(), n, f.length(), f.lastModified(), t, -1, 0));
            }
        }
    }

    /** 按当前搜索词与分类过滤后的媒体列表；音频标签优先于文件名参与搜索 */
    private List<MediaItem> filteredLocal() {
        List<MediaItem> out = new ArrayList<>();
        for (MediaItem m : localFiles) {
            if (localType >= 0 && m.type != localType) continue;
            if (!localQuery.isEmpty() && !localMatches(m, localQuery)) continue;
            out.add(m);
        }
        return out;
    }

    private static boolean localMatches(MediaItem m, String q) {
        if (q == null || q.isEmpty()) return true;
        return containsFold(m.name, q) || containsFold(m.title, q)
                || containsFold(m.artist, q) || containsFold(m.album, q)
                || containsFold(folderLabel(m.folder), q);
    }

    private static boolean containsFold(String s, String q) {
        if (s == null || s.isEmpty()) return false;
        return s.toLowerCase(java.util.Locale.ROOT).contains(q);
    }

    private void renderLocal() {
        if (localFilters != null) {
            localFilters.setVisibility(localFiles.isEmpty() ? View.GONE : View.VISIBLE);
            refreshLocalFilterColors();
        }
        if (localGroups != null) {
            localGroups.setVisibility(localFiles.isEmpty() ? View.GONE : View.VISIBLE);
        }
        List<MediaItem> shown = filteredLocal();
        boolean filtering = localType >= 0 || !localQuery.isEmpty();
        if (localFiles.isEmpty()) {
            localEmpty.setVisibility(View.VISIBLE);
            localSummary.setVisibility(View.GONE);
            applyLocalEmptyState(false);
        } else {
            localEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
            localSummary.setVisibility(View.VISIBLE);
            applyLocalEmptyState(shown.isEmpty() && filtering);
            // 概览永远统计全部扫描结果：切到「图片」时不能把视频/音频数抹成 0
            localSummary.setText("共 " + localFiles.size() + " 个 · 视频 "
                    + countType(localFiles, TYPE_VIDEO) + " / 音频 "
                    + countType(localFiles, TYPE_AUDIO) + " / 图片 "
                    + countType(localFiles, TYPE_IMAGE));
        }
        if (localAdapter != null) {
            boolean changed = syncList(localAdapter.data, shown);
            boolean modeChanged = localAdapter.getGroupMode() != localGroup;
            if (changed || modeChanged) {
                localAdapter.setGroupMode(localGroup);
                localAdapter.rebuildRows();
                localAdapter.notifyDataSetChanged();
            } else if (localAdapter.rows.isEmpty() && !shown.isEmpty()) {
                localAdapter.rebuildRows();
                localAdapter.notifyDataSetChanged();
            }
        }
    }

    /** 空列表分两种：还没扫过 → 引导扫描；筛选没命中 → 提示换条件 */
    private void applyLocalEmptyState(boolean noMatch) {
        if (localEmptyTitle == null || localEmptySub == null) return;
        localEmptyTitle.setText(noMatch ? "没有符合条件的媒体" : "还没有本地媒体");
        localEmptySub.setText(noMatch ? "换个分类或关键词试试" : "扫描手机里的视频、音频和图片");
        View scan = pageLocal.findViewById(R.id.local_scan);
        if (scan != null) scan.setVisibility(noMatch ? View.GONE : View.VISIBLE);
    }

    private void openVideosPage() {
        if (localFiles.isEmpty()) {
            Toast.makeText(this, "还没有扫描结果，先扫描一次", Toast.LENGTH_SHORT).show();
            switchPage(PAGE_SCAN);
            return;
        }
        switchPage(PAGE_VIDEOS);
    }

    private void renderVideos() {
        List<MediaItem> videos = new ArrayList<>();
        for (MediaItem m : localFiles) if (m.type == TYPE_VIDEO) videos.add(m);
        videoFiles = videos;
        videoEmpty.setVisibility(videos.isEmpty() ? View.VISIBLE : View.GONE);
        if (videoAdapter != null && syncList(videoAdapter.data, videos)) {
            videoAdapter.notifyDataSetChanged();
        }
    }

    private void playLocal(MediaItem m) {
        int type = m.type >= 0 ? m.type : guessType(m.name);
        // 同一批里点谁就打开谁，图片模式下底部会铺出这批的缩略图。
        // 队列里「打开」的已下载文件不在扫描结果里，此时用只含它自己的列表，
        // 否则 index 会变成 -1，底栏和左右滑动都会指向无关文件。
        List<MediaItem> scope;
        int idx;
        if (localFiles.contains(m)) {
            scope = localFiles;
            idx = scope.indexOf(m);
        } else if (videoFiles.contains(m)) {
            scope = videoFiles;
            idx = scope.indexOf(m);
        } else {
            scope = new ArrayList<>();
            scope.add(m);
            idx = 0;
        }
        String label = m.name;
        if (type == TYPE_AUDIO) {
            String head = m.displayTitle();
            String artistName = m.artist == null ? "" : m.artist.trim();
            label = artistName.isEmpty() ? head : head + " - " + artistName;
        }
        openPlayer(m.source, type, label, true, scope, idx);
    }

    /** 提取配乐：把视频里的音轨原样导出成 m4a，放在下载目录 */
    private void extractAudioFrom(MediaItem m) {
        final File dir = mediaOutputDir();
        if (dir == null) {
            Toast.makeText(this, "下载目录不可用", Toast.LENGTH_SHORT).show();
            return;
        }
        String base = m.name;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        final File out = new File(dir, base + " 配乐.m4a");
        if (out.exists()) out.delete();
        Toast.makeText(this, "正在提取配乐…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean ok = MediaUtil.extractAudio(this, m.source, out.getAbsolutePath());
            ui.post(() -> {
                if (ok) {
                    Toast.makeText(this, "已保存到 " + out.getName(), Toast.LENGTH_LONG).show();
                    openPlayer(out.getAbsolutePath(), TYPE_AUDIO, out.getName(), true);
                    refreshStorage();
                } else {
                    Toast.makeText(this, "提取失败：该视频没有可用的音轨", Toast.LENGTH_LONG).show();
                }
            });
        }, "vsp-extract-audio").start();
    }

    private File mediaOutputDir() {
        File dir = null;
        if (!downloadDir.isEmpty()) dir = new File(downloadDir);
        if (dir == null || !dir.isDirectory()) {
            File ext = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            dir = ext != null ? new File(ext, "VSP解析") : getFilesDir();
        }
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private void showScanDirPicker() {
        String[] items = {"扫描手机全部媒体（默认）", "应用下载目录", "系统下载目录",
                "自定义文件夹", "手动输入路径"};
        dialogBuilder()
                .setTitle("自定义扫描")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            prefs.edit().putString("scan_mode", "media")
                                    .putString("scan_label", "手机全部媒体").apply();
                            promptScanManual();
                            break;
                        case 1:
                            prefs.edit().putString("scan_mode", "path")
                                    .putString("scan_path", downloadDir)
                                    .putString("scan_label", "应用下载目录").apply();
                            promptScanManual();
                            break;
                        case 2:
                            prefs.edit().putString("scan_mode", "public")
                                    .putString("scan_label", "系统下载目录").apply();
                            promptScanManual();
                            break;
                        case 3:
                            pickScanTree();
                            break;
                        default:
                            showScanPathInput();
                            break;
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickScanTree() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_SCAN_TREE);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件夹选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void showScanPathInput() {
        final EditText et = new EditText(this);
        et.setHint("/storage/emulated/0/Download");
        et.setText(prefs.getString("scan_path", ""));
        et.setTextColor(P.text);
        et.setHintTextColor(P.dim);
        roundBg(et, P.input, 12, false);
        et.setPadding(dp(16), dp(10), dp(16), dp(10));
        dialogBuilder()
                .setTitle("输入扫描目录的绝对路径")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    String p = et.getText().toString().trim();
                    if (p.isEmpty()) {
                        Toast.makeText(this, "路径不能为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.edit()
                            .putString("scan_mode", "path")
                            .putString("scan_path", p)
                            .putString("scan_label", new File(p).getName())
                            .apply();
                    promptScanManual();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showScanFilter() {
        final boolean[] sel = {
                prefs.getBoolean("filter_video", true),
                prefs.getBoolean("filter_audio", true),
                prefs.getBoolean("filter_image", true)
        };
        final boolean[] replace = {prefs.getBoolean("scan_replace", true)};

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(10), dp(20), dp(2));

        final CheckBox[] cbs = new CheckBox[3];
        String[] names = {"视频", "音频", "图片"};
        for (int i = 0; i < 3; i++) {
            cbs[i] = new CheckBox(this);
            cbs[i].setText(names[i]);
            cbs[i].setChecked(sel[i]);
            cbs[i].setTextColor(P.text);
            cbs[i].setTextSize(14);
            cbs[i].setPadding(0, dp(5), 0, dp(5));
            cbs[i].setButtonTintList(new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{P.accent, P.icon}));
            box.addView(cbs[i]);
        }

        View div = new View(this);
        div.setBackgroundColor(P.divider);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        dlp.topMargin = dp(8);
        dlp.bottomMargin = dp(8);
        box.addView(div, dlp);

        final CheckBox onlyNew = new CheckBox(this);
        onlyNew.setText("每次扫描只保留本次结果");
        onlyNew.setChecked(replace[0]);
        onlyNew.setTextColor(P.text);
        onlyNew.setTextSize(14);
        onlyNew.setPadding(0, dp(4), 0, dp(4));
        onlyNew.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{P.accent, P.icon}));
        box.addView(onlyNew);

        TextView hint = new TextView(this);
        hint.setText("勾选：扫描前清空上次结果；不勾：与上次结果合并保留。");
        hint.setTextColor(P.dim);
        hint.setTextSize(11);
        hint.setPadding(0, 0, 0, dp(6));
        box.addView(hint);

        dialogBuilder()
                .setTitle("扫描过滤设置")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    if (!cbs[0].isChecked() && !cbs[1].isChecked() && !cbs[2].isChecked()) {
                        Toast.makeText(this, "至少要保留一种类型", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    prefs.edit()
                            .putBoolean("filter_video", cbs[0].isChecked())
                            .putBoolean("filter_audio", cbs[1].isChecked())
                            .putBoolean("filter_image", cbs[2].isChecked())
                            .putBoolean("scan_replace", onlyNew.isChecked())
                            .apply();
                    promptScanManual();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 扫描范围 / 过滤条件改动后只更新提示：扫描必须由用户点「开始扫描」触发 */
    private void promptScanManual() {
        updateScanScope();
        if (scanStatus != null) scanStatus.setText("扫描范围已更新");
        if (scanCount != null) {
            scanCount.setText(localFiles.isEmpty()
                    ? "点下方「开始扫描」开始，不会自动执行"
                    : "现有 " + localFiles.size() + " 个文件，可点「重新扫描」刷新");
        }
        if (btnScanStart != null) {
            btnScanStart.setText(localFiles.isEmpty() ? "开始扫描" : "重新扫描");
            btnScanStart.setEnabled(true);
        }
    }

    private void updateScanScope() {
        if (scanScope == null) return;
        String where = prefs.getString("scan_label", "手机全部媒体");
        StringBuilder types = new StringBuilder();
        if (prefs.getBoolean("filter_video", true)) types.append("视频 ");
        if (prefs.getBoolean("filter_audio", true)) types.append("音频 ");
        if (prefs.getBoolean("filter_image", true)) types.append("图片 ");
        if (types.length() == 0) types.append("未选择");
        scanScope.setText("扫描范围：" + where + " · 类型：" + types.toString().trim());
    }

    // ---------------- 存储空间 ----------------

    private List<File> listDownloadFiles() {
        List<File> out = new ArrayList<>();
        String dir = downloadDir;
        if (dir == null || dir.isEmpty()) {
            File ext = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (ext != null) dir = new File(ext, "VSP解析").getAbsolutePath();
        }
        if (dir == null || dir.isEmpty()) return out;
        File d = new File(dir);
        File[] fs = d.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (f.isFile() && !f.getName().startsWith(".") && !isInternalDownloadFile(f)) out.add(f);
        }
        String sort = prefs == null ? "time" : prefs.getString("files_sort", "time");
        if ("name".equals(sort)) {
            out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        } else if ("size".equals(sort)) {
            out.sort((a, b) -> Long.compare(b.length(), a.length()));
        } else {
            out.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        }
        return out;
    }

    /**
     * 清理旧版引擎在公共「下载」目录留下的内部状态文件。
     * Android 11+ 分区存储下 Python 的 os.remove 会失败，MediaStore 对「本应用创建的文件」
     * 仍然放行删除；不是本应用创建的会被系统拒绝，正好避免误删用户文件。
     */
    private void cleanupLegacyEngineFiles() {
        String[] names = {"vsp_tasks.json", "vsp_control.json"};
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                java.util.List<String> paths = new java.util.ArrayList<>();
                for (String name : names) {
                    File rootFile = new File(dl, name);
                    if (rootFile.exists()) paths.add(rootFile.getAbsolutePath());
                    File subFile = new File(new File(dl, "VSP解析"), name);
                    if (subFile.exists()) paths.add(subFile.getAbsolutePath());
                }
                if (paths.isEmpty()) return;
                // 旧版 Python 直接写文件，不会通知 MediaStore，所以下载库里可能根本查不到；
                // 先扫描入库，再按回调返回的 content Uri 删除，才能清掉这类"幽灵文件"。
                android.media.MediaScannerConnection.scanFile(this, paths.toArray(new String[0]), null,
                        (path, uri) -> {
                            if (uri == null) return;
                            try { getContentResolver().delete(uri, null, null); } catch (Throwable ignored) { }
                        });
            } else {
                File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                for (String name : names) {
                    try { new File(dl, name).delete(); } catch (Throwable ignored) { }
                    try { new File(new File(dl, "VSP解析"), name).delete(); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ignored) { }
    }

    /** 下载目录同时存放引擎自己的队列 / 控制 / 规则文件，文件页不要把它们当用户文件展示或删除。 */
    private static boolean isInternalDownloadFile(File f) {
        String n = f == null ? "" : f.getName();
        return "vsp_tasks.json".equals(n)
                || "vsp_control.json".equals(n)
                || "vsp_rules.json".equals(n);
    }

    /** 文件页「管理」：排序、批量重命名、批量删除、清空最近播放。 */
    private void showFileManageMenu() {
        String sort = prefs == null ? "time" : prefs.getString("files_sort", "time");
        String sortLabel = "time".equals(sort) ? "按时间（新→旧）"
                : "name".equals(sort) ? "按名称" : "按大小（大→小）";
        CharSequence[] items = {
                "排序：" + sortLabel,
                "批量重命名…",
                "批量删除…",
                "清空最近播放",
        };
        dialogBuilder()
                .setTitle("文件管理")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        showSortDialog();
                    } else if (which == 1) {
                        showBatchFilePicker(true);
                    } else if (which == 2) {
                        showBatchFilePicker(false);
                    } else {
                        confirmClearRecentPlayed();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showSortDialog() {
        String current = prefs == null ? "time" : prefs.getString("files_sort", "time");
        CharSequence[] items = {"按时间（新→旧）", "按名称", "按大小（大→小）"};
        int checked = "name".equals(current) ? 1 : "size".equals(current) ? 2 : 0;
        dialogBuilder()
                .setTitle("文件排序")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    String key = which == 1 ? "name" : which == 2 ? "size" : "time";
                    prefs.edit().putString("files_sort", key).apply();
                    d.dismiss();
                    refreshFilesPage();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showBatchFilePicker(boolean rename) {
        // 以当前列表里实际展示的文件为准，避免 storageFiles 尚未异步回填时为空。
        final List<File> files = new ArrayList<>(
                fileAdapter != null && !fileAdapter.data.isEmpty() ? fileAdapter.data : storageFiles);
        if (files.isEmpty()) {
            Toast.makeText(this, "下载目录里还没有文件", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] names = new CharSequence[files.size()];
        for (int i = 0; i < files.size(); i++) names[i] = files.get(i).getName();
        final boolean[] checked = new boolean[files.size()];
        dialogBuilder()
                .setTitle(rename ? "选择要重命名的文件" : "选择要删除的文件")
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(rename ? "下一步" : "删除", (d, which) -> {
                    List<File> picked = new ArrayList<>();
                    for (int i = 0; i < files.size(); i++) {
                        if (checked[i]) picked.add(files.get(i));
                    }
                    if (picked.isEmpty()) {
                        Toast.makeText(this, "没有选择文件", Toast.LENGTH_SHORT).show();
                    } else if (rename) {
                        showBatchRenamePrompt(picked);
                    } else {
                        confirmDeleteFiles(picked);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showBatchRenamePrompt(List<File> files) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        TextView hint = new TextView(this);
        hint.setText("扩展名保持不变，按前缀 + 01、02… 重新编号。");
        hint.setTextSize(12);
        hint.setTextColor(P.dim);
        hint.setTag("dim");
        box.addView(hint);

        final EditText input = new EditText(this);
        input.setHint("新名称前缀，例如：旅行视频");
        input.setSingleLine(true);
        input.setTextColor(P.text);
        input.setHintTextColor(P.dim);
        input.setTag("input");
        input.setBackgroundColor(P.input);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams inp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inp.topMargin = dp(12);
        box.addView(input, inp);

        AlertDialog dialog = dialogBuilder()
                .setTitle("批量重命名")
                .setView(box)
                .setPositiveButton("重命名", null)
                .setNegativeButton("取消", null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String prefix = input.getText().toString().trim();
            if (prefix.isEmpty()) {
                Toast.makeText(this, "请输入名称前缀", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            int renamed = renameDownloadFiles(files, prefix);
            refreshStorage();
            renderRecentPlayedRow();
            Toast.makeText(this, "已重命名 " + renamed + " 个文件", Toast.LENGTH_SHORT).show();
        }));
        dialog.show();
        styleDialogPanel(dialog);
    }

    /** 两阶段改名：先全部改成临时名，避免目标名正好是另一选中文件。 */
    private int renameDownloadFiles(List<File> files, String prefix) {
        List<File> ordered = new ArrayList<>(files);
        ordered.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        Set<String> selected = new HashSet<>();
        for (File f : ordered) selected.add(f.getAbsolutePath());

        List<File[]> plan = new ArrayList<>(); // old, temp, target
        Set<String> used = new HashSet<>();
        int index = 1;
        for (File old : ordered) {
            String name = old.getName();
            int dot = name.lastIndexOf('.');
            String ext = dot > 0 ? name.substring(dot) : "";
            String base = prefix + " " + String.format(Locale.US, "%02d", index++);
            File target = new File(old.getParentFile(), base + ext);
            int n = 2;
            while ((target.exists() && !selected.contains(target.getAbsolutePath()))
                    || used.contains(target.getAbsolutePath())) {
                target = new File(old.getParentFile(), base + " (" + n + ")" + ext);
                n++;
            }
            used.add(target.getAbsolutePath());
            File temp = new File(old.getParentFile(),
                    old.getName() + ".vsp-tmp-" + System.currentTimeMillis());
            plan.add(new File[]{old, temp, target});
        }

        int renamed = 0;
        try {
            for (File[] p : plan) {
                if (!p[0].renameTo(p[1])) throw new Exception("无法重命名 " + p[0].getName());
            }
            for (File[] p : plan) {
                if (!p[1].renameTo(p[2])) throw new Exception("无法保存 " + p[2].getName());
                migratePlaybackKey(p[0].getAbsolutePath(), p[2].getAbsolutePath());
                renamed++;
            }
        } catch (Throwable ignored) {
            for (File[] p : plan) {
                try {
                    if (p[1].exists() && !p[0].exists()) p[1].renameTo(p[0]);
                } catch (Throwable ignored2) {
                }
            }
        }
        return renamed;
    }

    private void confirmDeleteFiles(List<File> files) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < files.size() && i < 6; i++) {
            if (i > 0) sb.append('\n');
            sb.append("· ").append(files.get(i).getName());
        }
        if (files.size() > 6) sb.append("\n… 以及另外 ").append(files.size() - 6).append(" 个文件");
        dialogBuilder()
                .setTitle("移入回收站 " + files.size() + " 个文件")
                .setMessage("移入回收站后可在 存储管理 → 回收站 恢复。\n\n" + sb)
                .setPositiveButton("移入回收站", (d, which) -> {
                    int moved = 0;
                    for (File f : files) {
                        try {
                            if (moveToTrash(f, "")) {
                                forgetPlaybackKey(f.getAbsolutePath());
                                moved++;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    refreshStorage();
                    renderRecentPlayedRow();
                    if (currentPage == PAGE_FILES) renderFilesPage(storageFiles);
                    Toast.makeText(this, "已移入回收站 " + moved + " 个文件", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void migratePlaybackKey(String oldPath, String newPath) {
        if (playbackPrefs == null) return;
        migrateProgressMetaKey(oldPath, newPath);
        try {
            String oldKey = "pos_" + hashKey(oldPath);
            long pos = playbackPrefs.getLong(oldKey, -1);
            if (pos >= 0) {
                playbackPrefs.edit().remove(oldKey)
                        .putLong("pos_" + hashKey(newPath), pos).apply();
            }
            JSONArray recent = loadRecentPlayed();
            boolean changed = false;
            for (int i = 0; i < recent.length(); i++) {
                JSONObject o = recent.optJSONObject(i);
                if (o == null || !oldPath.equals(o.optString("key", ""))) continue;
                o.put("key", newPath);
                o.put("title", new File(newPath).getName());
                changed = true;
            }
            if (changed) playbackPrefs.edit().putString("recent", recent.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void forgetPlaybackKey(String path) {
        if (playbackPrefs == null || path == null) return;
        playbackPrefs.edit().remove("pos_" + hashKey(path)).apply();
        removeProgressMetaEntry(path);
        try {
            JSONArray recent = loadRecentPlayed();
            JSONArray next = new JSONArray();
            for (int i = 0; i < recent.length(); i++) {
                JSONObject o = recent.optJSONObject(i);
                if (o == null || path.equals(o.optString("key", ""))) continue;
                next.put(o);
            }
            playbackPrefs.edit().putString("recent", next.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void refreshStorage() {
        new Thread(() -> {
            final List<File> files = listDownloadFiles();
            long total = 0;
            for (File f : files) total += f.length();
            // 缓存 = 内部缓存目录（缩略图）+ 外部缓存目录，之前只算前者所以永远接近 0
            long cacheBytes = dirSize(getCacheDir());
            File extCache = getExternalCacheDir();
            if (extCache != null) cacheBytes += dirSize(extCache);
            // 回收站也占着应用存储，一并计入占用空间
            List<TrashEntry> trashed = listTrash();
            long trashBytes = 0;
            for (TrashEntry e : trashed) trashBytes += e.size;
            final int trashCount = trashed.size();
            final long trashSize = trashBytes;
            final long cache = cacheBytes;
            final long used = total + cacheBytes + trashBytes;
            String ruleText = "";
            if (pyReady && py != null) {
                try {
                    String raw = py.getModule("json").callAttr("dumps",
                            py.getModule("vsp").callAttr("describe_rules")).toString();
                    JSONArray arr = new JSONArray(raw);
                    int custom = 0;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null && !o.optBoolean("builtin", false)) custom++;
                    }
                    ruleText = arr.length() + " 条" + (custom > 0 ? " · 自定义 " + custom : "");
                } catch (Throwable ignored) {
                }
            }
            final String ruleSummary = ruleText;
            ui.post(() -> {
                storageFiles = files;
                stCount.setText(files.size() + " 个");
                stSize.setText(humanSize(used));
                stCache.setText(humanSize(cache));
                if (stTrash != null) {
                    stTrash.setText(trashCount + " 个" + (trashCount > 0 ? " · " + humanSize(trashSize) : ""));
                }
                if (stRules != null && !ruleSummary.isEmpty()) stRules.setText(ruleSummary);
                if (currentPage == PAGE_FILES) renderFilesPage(files);
            });
        }, "vsp-storage").start();
    }

    private void refreshFilesPage() {
        refreshStorage();
        renderFilesPage(storageFiles);
        renderRecentPlayedRow();
    }

    private void renderFilesPage(List<File> files) {
        filesTotal.setText(files.size() + " 个");
        filesEmpty.setVisibility(files.isEmpty() ? View.VISIBLE : View.GONE);
        if (fileAdapter != null && syncList(fileAdapter.data, files)) {
            fileAdapter.notifyDataSetChanged();
        }
        if (selectionMode && selectionOwner == PAGE_FILES) {
            Set<String> alive = new HashSet<>();
            for (File f : files) alive.add(f.getAbsolutePath());
            selectedIds.retainAll(alive);
            if (selectedIds.isEmpty()) exitSelection();
            else updateSelectionBar();
        }
    }

    private long dirSize(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] fs = dir.listFiles();
        if (fs == null) return 0;
        long s = 0;
        for (File f : fs) s += f.isDirectory() ? dirSize(f) : f.length();
        return s;
    }

    private void deleteChildren(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) deleteChildren(f);
            try {
                f.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 清空操作期间按钮内转圈并禁用，与解析按钮一致的反馈。 */
    private void setStorageBusy(boolean cache, boolean busy) {
        TextView btn = cache ? btnClearCache : btnClearAll;
        ProgressBar bar = cache ? clearCacheProgress : clearAllProgress;
        if (btn != null) {
            btn.setEnabled(!busy);
            btn.setText(busy ? "" : (cache ? "清空" : "清空全部"));
        }
        if (bar != null) bar.setVisibility(busy ? View.VISIBLE : View.GONE);
    }

    private void clearCache() {
        setStorageBusy(true, true);
        new Thread(() -> {
            deleteChildren(getCacheDir());
            File ext = getExternalCacheDir();
            if (ext != null) deleteChildren(ext);
            File thumbs = new File(getCacheDir(), "thumbs");
            if (thumbs.exists()) deleteChildren(thumbs);
            synchronized (thumbCache) {
                thumbCache.clear();
            }
            ui.post(() -> {
                setStorageBusy(true, false);
                Toast.makeText(this, "缓存已清空", Toast.LENGTH_SHORT).show();
                refreshStorage();
                if (currentPage == PAGE_LOCAL) renderLocal();
                if (currentPage == PAGE_VIDEOS) renderVideos();
            });
        }).start();
    }

    private void clearAllDownloads() {
        dialogBuilder()
                .setTitle("清空全部下载")
                .setMessage("将把下载目录中的所有文件移入回收站，可在 存储管理 → 回收站 恢复。")
                .setPositiveButton("清空", (d, w) -> {
                    setStorageBusy(false, true);
                    new Thread(() -> {
                        int n = 0;
                        for (File f : listDownloadFiles()) {
                            if (moveToTrash(f, "")) {
                                forgetPlaybackKey(f.getAbsolutePath());
                                n++;
                            }
                        }
                        final int count = n;
                        ui.post(() -> {
                            setStorageBusy(false, false);
                            Toast.makeText(this, "已移入回收站 " + count + " 个文件", Toast.LENGTH_SHORT).show();
                            refreshStorage();
                            if (currentPage == PAGE_FILES) renderFilesPage(storageFiles);
                        });
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void deleteStorageFile(File f) {
        dialogBuilder()
                .setTitle("移入回收站")
                .setMessage(f.getName() + "\n\n可在 存储管理 → 回收站 中恢复。")
                .setPositiveButton("移入回收站", (d, w) -> {
                    boolean ok = moveToTrash(f, "");
                    if (ok) forgetPlaybackKey(f.getAbsolutePath());
                    Toast.makeText(this, ok ? "已移入回收站" : "操作失败", Toast.LENGTH_SHORT).show();
                    refreshStorage();
                    if (currentPage == PAGE_FILES) renderFilesPage(storageFiles);
                    renderRecentPlayedRow();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 回收站 / 空间统计 / 重复清理 / M3U / 解析规则 ----------------

    private static final class TrashEntry {
        String id, fileName, originalPath, title;
        long size, deletedAt;
        File file, dir;
    }

    private static final Set<String> M3U_MEDIA_EXTS = new HashSet<>(java.util.Arrays.asList(
            ".mp4", ".mkv", ".webm", ".flv", ".mov", ".m4v", ".avi", ".ts", ".mpg", ".mpeg",
            ".mp3", ".m4a", ".flac", ".wav", ".aac", ".ogg", ".opus", ".wma",
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp"));

    private File trashDir() {
        return new File(getFilesDir(), "trash");
    }

    private File downloadRootDir() {
        String dir = downloadDir;
        if (dir == null || dir.isEmpty()) {
            File ext = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (ext != null) dir = new File(ext, "VSP解析").getAbsolutePath();
        }
        return dir == null || dir.isEmpty() ? null : new File(dir);
    }

    private boolean isUnderDownloadDir(File f) {
        if (f == null) return false;
        try {
            File root = downloadRootDir();
            if (root == null) return false;
            String r = root.getCanonicalPath();
            if (!r.endsWith(File.separator)) r += File.separator;
            return f.getCanonicalPath().startsWith(r);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String extOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }

    private void collectDownloadFilesAll(File dir, List<File> out) {
        if (dir == null) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                if ("trash".equals(f.getName())) continue;
                collectDownloadFilesAll(f, out);
            } else if (f.isFile() && !isInternalDownloadFile(f)) {
                out.add(f);
            }
        }
    }

    private List<TrashEntry> listTrash() {
        List<TrashEntry> out = new ArrayList<>();
        File root = trashDir();
        File[] dirs = root.listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.isDirectory()) continue;
            try {
                File metaFile = new File(d, "meta.json");
                if (!metaFile.exists()) continue;
                JSONObject o = new JSONObject(new String(readFileBytes(metaFile),
                        java.nio.charset.StandardCharsets.UTF_8));
                TrashEntry e = new TrashEntry();
                e.id = o.optString("id", "");
                e.fileName = o.optString("fileName", "");
                e.originalPath = o.optString("originalPath", "");
                e.title = o.optString("title", "");
                e.size = o.optLong("size", 0);
                e.deletedAt = o.optLong("deletedAt", 0);
                if (e.id.isEmpty() || e.fileName.isEmpty()) continue;
                e.dir = d;
                e.file = new File(d, e.fileName);
                if (!e.file.exists()) continue;
                e.size = e.file.length();
                out.add(e);
            } catch (Throwable ignored) {
            }
        }
        out.sort((a, b) -> Long.compare(b.deletedAt, a.deletedAt));
        return out;
    }

    private boolean moveFile(File src, File dest) {
        if (src == null || dest == null || !src.isFile()) return false;
        try {
            if (src.renameTo(dest) && dest.exists()) return true;
        } catch (Throwable ignored) {
        }
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.getFD().sync();
        } catch (Throwable t) {
            try { dest.delete(); } catch (Throwable ignored) { }
            return false;
        }
        if (!src.delete()) {
            try { dest.delete(); } catch (Throwable ignored) { }
            return false;
        }
        return true;
    }

    private boolean moveToTrash(File f, String title) {
        if (f == null || !f.isFile()) return false;
        try {
            File root = trashDir();
            if (!root.exists() && !root.mkdirs()) return false;
            String id = System.currentTimeMillis() + "-"
                    + java.util.UUID.randomUUID().toString().substring(0, 8);
            File dir = new File(root, id);
            if (!dir.mkdirs()) return false;
            File dest = new File(dir, f.getName());
            if (!moveFile(f, dest)) {
                deleteChildren(dir);
                dir.delete();
                return false;
            }
            JSONObject meta = new JSONObject();
            meta.put("id", id);
            meta.put("fileName", f.getName());
            meta.put("originalPath", f.getAbsolutePath());
            meta.put("size", dest.length());
            meta.put("title", title == null ? "" : title);
            meta.put("deletedAt", System.currentTimeMillis());
            try (FileOutputStream mf = new FileOutputStream(new File(dir, "meta.json"))) {
                mf.write(meta.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return true;
        } catch (Throwable t) {
            Log.w("VSP", "移入回收站失败 " + f, t);
            return false;
        }
    }

    private String restoreTrashEntry(TrashEntry e) {
        if (e == null || e.file == null || !e.file.exists()) return "";
        try {
            File target = new File(e.originalPath == null ? "" : e.originalPath);
            File parent = target.getParentFile();
            if (parent == null) return "";
            if (!parent.exists()) parent.mkdirs();
            if (target.exists()) {
                String name = target.getName();
                String stem = name, ext = "";
                int dot = name.lastIndexOf('.');
                if (dot > 0) {
                    stem = name.substring(0, dot);
                    ext = name.substring(dot);
                }
                int n = 1;
                while (target.exists()) {
                    target = new File(parent, stem + " (恢复 " + (n++) + ")" + ext);
                }
            }
            if (!moveFile(e.file, target) || !target.exists()) return "";
            try {
                File meta = new File(e.dir, "meta.json");
                if (meta.exists()) meta.delete();
                e.dir.delete();
            } catch (Throwable ignored) {
            }
            return target.getAbsolutePath();
        } catch (Throwable t) {
            return "";
        }
    }

    private boolean deleteTrashEntry(TrashEntry e) {
        if (e == null || e.dir == null) return false;
        try {
            deleteChildren(e.dir);
            File meta = new File(e.dir, "meta.json");
            if (meta.exists()) meta.delete();
            return e.dir.delete() || !e.dir.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    private String formatDateTime(long ts) {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                    .format(new java.util.Date(ts));
        } catch (Throwable t) {
            return "";
        }
    }

    private void showTrashDialog() {
        new Thread(() -> {
            final List<TrashEntry> entries = listTrash();
            long total = 0;
            for (TrashEntry e : entries) total += e.size;
            final long totalSize = total;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (entries.isEmpty()) {
                    dialogBuilder()
                            .setTitle("回收站")
                            .setMessage("回收站是空的。删除的下载文件会先移到这里，可以恢复或永久删除。")
                            .setPositiveButton("好", null)
                            .show();
                    return;
                }
                CharSequence[] labels = new CharSequence[entries.size()];
                for (int i = 0; i < entries.size(); i++) {
                    TrashEntry e = entries.get(i);
                    String name = e.fileName.length() > 26
                            ? e.fileName.substring(0, 26) + "…" : e.fileName;
                    labels[i] = name + "  ·  " + humanSize(e.size);
                }
                AlertDialog dlg = dialogBuilder()
                        .setTitle("回收站 " + entries.size() + " 个 · " + humanSize(totalSize))
                        .setItems(labels, (d, which) -> {
                            if (which >= 0 && which < entries.size()) {
                                showTrashEntryActions(entries.get(which));
                            }
                        })
                        .setPositiveButton("清空回收站", null)
                        .setNegativeButton("关闭", null)
                        .create();
                dlg.show();
                styleDialogPanel(dlg);
                dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(v -> confirmEmptyTrash(dlg));
            });
        }, "vsp-trash").start();
    }

    private void showTrashEntryActions(final TrashEntry e) {
        dialogBuilder()
                .setTitle(e.fileName)
                .setMessage("大小：" + humanSize(e.size)
                        + "\n删除时间：" + formatDateTime(e.deletedAt)
                        + "\n原位置：" + (e.originalPath == null ? "" : e.originalPath))
                .setPositiveButton("恢复", (d, w) -> new Thread(() -> {
                    final String restored = restoreTrashEntry(e);
                    final boolean ok = !restored.isEmpty();
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        Toast.makeText(this, ok ? "已恢复到原位置" : "恢复失败",
                                Toast.LENGTH_SHORT).show();
                        refreshStorage();
                        if (currentPage == PAGE_FILES) renderFilesPage(storageFiles);
                        renderRecentPlayedRow();
                    });
                }, "vsp-trash-restore").start())
                .setNeutralButton("永久删除", (d, w) -> dialogBuilder()
                        .setTitle("永久删除")
                        .setMessage("永久删除后无法恢复：" + e.fileName)
                        .setPositiveButton("永久删除", (dd, ww) -> new Thread(() -> {
                            final boolean ok = deleteTrashEntry(e);
                            ui.post(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                Toast.makeText(this, ok ? "已永久删除" : "删除失败",
                                        Toast.LENGTH_SHORT).show();
                                refreshStorage();
                            });
                        }, "vsp-trash-del").start())
                        .setNegativeButton("取消", null)
                        .show())
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmEmptyTrash(final AlertDialog parent) {
        dialogBuilder()
                .setTitle("清空回收站")
                .setMessage("将永久删除回收站中的所有文件，无法恢复。")
                .setPositiveButton("清空", (d, w) -> new Thread(() -> {
                    int n = 0;
                    long freed = 0;
                    for (TrashEntry e : listTrash()) {
                        long size = e.size;
                        if (deleteTrashEntry(e)) {
                            n++;
                            freed += size;
                        }
                    }
                    final int count = n;
                    final long bytes = freed;
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (parent != null && parent.isShowing()) parent.dismiss();
                        Toast.makeText(this, "已清空 " + count + " 个文件，释放 " + humanSize(bytes),
                                Toast.LENGTH_SHORT).show();
                        refreshStorage();
                    });
                }, "vsp-trash-empty").start())
                .setNegativeButton("取消", null)
                .show();
    }

    private void showStorageStats() {
        new Thread(() -> {
            final StringBuilder sb = new StringBuilder();
            try {
                File root = downloadRootDir();
                List<File> all = new ArrayList<>();
                collectDownloadFilesAll(root, all);
                long totalBytes = 0;
                Map<String, long[]> byExt = new HashMap<>();
                Map<String, long[]> byFolder = new HashMap<>();
                String rootPath = root == null ? "" : root.getAbsolutePath();
                for (File f : all) {
                    long len = f.length();
                    totalBytes += len;
                    String ext = extOf(f.getName());
                    if (ext.isEmpty()) ext = "（无扩展名）";
                    long[] ev = byExt.get(ext);
                    if (ev == null) { ev = new long[2]; byExt.put(ext, ev); }
                    ev[0] += len;
                    ev[1]++;
                    String p = f.getAbsolutePath();
                    String rel = p.startsWith(rootPath) ? p.substring(rootPath.length()) : f.getName();
                    if (rel.startsWith(File.separator)) rel = rel.substring(1);
                    int sep = rel.indexOf(File.separatorChar);
                    String folder = sep < 0 ? "根目录" : rel.substring(0, sep);
                    long[] fv = byFolder.get(folder);
                    if (fv == null) { fv = new long[2]; byFolder.put(folder, fv); }
                    fv[0] += len;
                    fv[1]++;
                }
                long cacheBytes = dirSize(getCacheDir());
                File extCache = getExternalCacheDir();
                if (extCache != null) cacheBytes += dirSize(extCache);
                List<TrashEntry> trashed = listTrash();
                long trashBytes = 0;
                for (TrashEntry e : trashed) trashBytes += e.size;

                sb.append("下载文件：").append(all.size()).append(" 个 · ").append(humanSize(totalBytes)).append('\n');
                sb.append("缓存：").append(humanSize(cacheBytes)).append('\n');
                sb.append("回收站：").append(trashed.size()).append(" 个 · ")
                        .append(humanSize(trashBytes)).append('\n');
                sb.append("合计占用：").append(humanSize(totalBytes + cacheBytes + trashBytes));

                appendStatsSection(sb, "按文件类型", byExt);
                if (byFolder.size() > 1 || (byFolder.size() == 1 && !byFolder.containsKey("根目录"))) {
                    appendStatsSection(sb, "按文件夹", byFolder);
                }
            } catch (Throwable t) {
                sb.append("统计失败：").append(t.getMessage() == null ? "" : t.getMessage());
            }
            final String text = sb.toString().trim();
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                dialogBuilder()
                        .setTitle("空间统计")
                        .setMessage(text)
                        .setPositiveButton("好", null)
                        .show();
            });
        }, "vsp-stats").start();
    }

    private void appendStatsSection(StringBuilder sb, String title, Map<String, long[]> map) {
        if (map.isEmpty()) return;
        List<Map.Entry<String, long[]>> list = new ArrayList<>(map.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        sb.append("\n\n").append(title);
        int shown = 0;
        for (Map.Entry<String, long[]> en : list) {
            if (shown >= 8) break;
            sb.append('\n').append(en.getKey()).append("  ")
                    .append(humanSize(en.getValue()[0])).append(" · ")
                    .append(en.getValue()[1]).append(" 个");
            shown++;
        }
        if (list.size() > shown) sb.append("\n… 另有 ").append(list.size() - shown).append(" 类");
    }

    private void showDuplicateGroups(final List<List<File>> groups) {
        int removable = 0;
        long freed = 0;
        for (List<File> g : groups) {
            for (int i = 1; i < g.size(); i++) {
                removable++;
                freed += g.get(i).length();
            }
        }
        StringBuilder sb = new StringBuilder();
        int shownGroups = 0;
        int shownLines = 0;
        for (List<File> g : groups) {
            if (shownGroups >= 6 || shownLines >= 16) break;
            for (int i = 0; i < g.size() && i < 4; i++) {
                File f = g.get(i);
                if (i == 0) sb.append("保留  ").append(shortQueueTitle(f.getName())).append('\n');
                else sb.append("清理  ").append(shortQueueTitle(f.getName())).append('\n');
                shownLines++;
            }
            if (g.size() > 4) {
                sb.append("… 同组还有 ").append(g.size() - 4).append(" 个\n");
            }
            shownGroups++;
        }
        if (groups.size() > shownGroups) {
            sb.append("… 还有 ").append(groups.size() - shownGroups).append(" 组");
        }
        final int count = removable;
        final long bytes = freed;
        dialogBuilder()
                .setTitle("发现 " + groups.size() + " 组重复文件")
                .setMessage("每组保留第一个文件，其余移入回收站（可恢复）。\n\n" + sb.toString().trim())
                .setPositiveButton("清理 " + count + " 个", (d, w) -> new Thread(() -> {
                    int moved = 0;
                    long size = 0;
                    for (List<File> g : groups) {
                        for (int i = 1; i < g.size(); i++) {
                            File f = g.get(i);
                            if (!isUnderDownloadDir(f)) continue;
                            long len = f.length();
                            if (moveToTrash(f, "重复文件")) {
                                moved++;
                                size += len;
                                forgetPlaybackKey(f.getAbsolutePath());
                            }
                        }
                    }
                    final int n = moved;
                    final long freedBytes = size;
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        Toast.makeText(this, "已移入回收站 " + n + " 个，释放 " + humanSize(freedBytes),
                                Toast.LENGTH_LONG).show();
                        refreshStorage();
                        if (currentPage == PAGE_FILES) renderFilesPage(storageFiles);
                        renderRecentPlayedRow();
                    });
                }, "vsp-dup-clean").start())
                .setNegativeButton("取消", null)
                .show();
    }

    private void showM3uDialog() {
        dialogBuilder()
                .setTitle("M3U 播放列表")
                .setItems(new CharSequence[]{"导出到文件", "导入并播放"}, (d, which) -> {
                    if (which == 0) exportM3u();
                    else importM3u();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void exportM3u() {
        new Thread(() -> {
            List<File> all = new ArrayList<>();
            collectDownloadFilesAll(downloadRootDir(), all);
            all.sort((a, b) -> a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath()));
            StringBuilder sb = new StringBuilder("#EXTM3U\n");
            int count = 0;
            for (File f : all) {
                if (!M3U_MEDIA_EXTS.contains(extOf(f.getName()))) continue;
                String name = f.getName();
                int dot = name.lastIndexOf('.');
                if (dot > 0) name = name.substring(0, dot);
                sb.append("#EXTINF:-1,").append(name).append('\n')
                        .append(f.getAbsolutePath()).append('\n');
                count++;
            }
            final String content = sb.toString();
            final int n = count;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (n == 0) {
                    Toast.makeText(this, "下载目录里没有可导出的媒体文件", Toast.LENGTH_SHORT).show();
                    return;
                }
                pendingM3uExport = content;
                try {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("audio/x-mpegurl");
                    i.putExtra(Intent.EXTRA_TITLE, "VSP播放列表.m3u");
                    startActivityForResult(i, REQ_M3U_EXPORT);
                    Toast.makeText(this, "将导出 " + n + " 个媒体条目", Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                    pendingM3uExport = "";
                    Toast.makeText(this, "无法打开文件保存界面", Toast.LENGTH_SHORT).show();
                }
            });
        }, "vsp-m3u-export").start();
    }

    private void importM3u() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            startActivityForResult(i, REQ_M3U_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择界面", Toast.LENGTH_SHORT).show();
        }
    }

    private void writeTextToUri(final Uri uri, final String payload, final String okTip) {
        new Thread(() -> {
            boolean ok = false;
            String error = "";
            try {
                java.io.OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(uri, "wt");
                } catch (Throwable ignored) {
                }
                if (out == null) out = getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new Exception("无法写入文件");
                try {
                    out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                    ok = true;
                } finally {
                    out.close();
                }
            } catch (Throwable t) {
                error = t.getMessage() == null ? "写入失败" : t.getMessage();
            }
            final boolean done = ok;
            final String err = error;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(this, done ? okTip : "导出失败：" + err, Toast.LENGTH_SHORT).show();
            });
        }, "vsp-write-uri").start();
    }

    private void readM3uFromUri(final Uri uri) {
        new Thread(() -> {
            String text = "";
            String error = "";
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new Exception("无法读取文件");
                text = readStream(in);
            } catch (Throwable t) {
                error = t.getMessage() == null ? "读取失败" : t.getMessage();
            }
            final String content = text;
            final String err = error;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!err.isEmpty()) {
                    Toast.makeText(this, "导入失败：" + err, Toast.LENGTH_SHORT).show();
                    return;
                }
                List<String> urls = new ArrayList<>();
                List<String> titles = new ArrayList<>();
                parseM3uEntries(content, urls, titles);
                if (urls.isEmpty()) {
                    Toast.makeText(this, "没有从文件里找到可播放的 http(s) 链接", Toast.LENGTH_SHORT).show();
                    return;
                }
                startImportedM3u(urls, titles);
            });
        }, "vsp-m3u-import").start();
    }

    private void parseM3uEntries(String content, List<String> urls, List<String> titles) {
        if (content == null) return;
        final java.util.Set<String> seen = new HashSet<>();
        final java.util.regex.Pattern urlPattern = java.util.regex.Pattern
                .compile("https?://[^\\s\"'<>]+", java.util.regex.Pattern.CASE_INSENSITIVE);
        String pendingTitle = "";
        for (String rawLine : content.split("\n")) {
            String line = rawLine.trim();
            while (line.startsWith("\uFEFF")) line = line.substring(1).trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                int comma = line.indexOf(',');
                pendingTitle = comma >= 0 ? line.substring(comma + 1).trim() : "";
                continue;
            }
            if (line.startsWith("#")) continue;
            int bar = line.indexOf('|');
            if (bar > 0) line = line.substring(0, bar).trim();
            java.util.regex.Matcher m = urlPattern.matcher(line);
            if (!m.find()) {
                pendingTitle = "";
                continue;
            }
            String url = m.group();
            while (url.endsWith(",") || url.endsWith(";") || url.endsWith(")")
                    || url.endsWith("]")) {
                url = url.substring(0, url.length() - 1);
            }
            try {
                Uri u = Uri.parse(url);
                String scheme = u.getScheme();
                if (scheme == null || !(scheme.equalsIgnoreCase("http")
                        || scheme.equalsIgnoreCase("https"))) {
                    pendingTitle = "";
                    continue;
                }
            } catch (Throwable t) {
                pendingTitle = "";
                continue;
            }
            if (!seen.add(url)) {
                pendingTitle = "";
                continue;
            }
            urls.add(url);
            titles.add(pendingTitle);
            pendingTitle = "";
            if (urls.size() >= 200) break;
        }
    }

    private void startImportedM3u(List<String> urls, List<String> titles) {
        List<PlayQueueItem> built = new ArrayList<>();
        for (int i = 0; i < urls.size(); i++) {
            String url = urls.get(i);
            String t = i < titles.size() ? titles.get(i) : "";
            if (t == null || t.trim().isEmpty()) t = "第 " + (i + 1) + " 条";
            int type = TYPE_VIDEO;
            try {
                String path = Uri.parse(url).getPath();
                int g = guessType(path == null ? url : path);
                if (g == TYPE_AUDIO) type = TYPE_AUDIO;
            } catch (Throwable ignored) {
            }
            PlayQueueItem qi = new PlayQueueItem(url, t, type, false);
            qi.pageUrl = url;
            qi.formatId = "";
            built.add(qi);
        }
        closeQueueDrawer(false);
        playQueue.clear();
        playQueue.addAll(built);
        playQueueIndex = 0;
        Toast.makeText(this, "已导入播放列表：" + built.size() + " 条", Toast.LENGTH_SHORT).show();
        playQueueIndex(0);
    }

    private void showRulesDialog() {
        if (!pyReady || py == null) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            final JSONArray rules = new JSONArray();
            final JSONArray userRules = new JSONArray();
            String error = "";
            try {
                String raw = py.getModule("json").callAttr("dumps",
                        py.getModule("vsp").callAttr("describe_rules")).toString();
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    rules.put(o);
                    if (!o.optBoolean("builtin", false)) userRules.put(o);
                }
            } catch (Throwable t) {
                error = t instanceof Exception ? friendlyError((Exception) t)
                        : (t.getMessage() == null ? "读取失败" : t.getMessage());
            }
            final String err = error;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!err.isEmpty()) {
                    Toast.makeText(this, "读取规则失败：" + err, Toast.LENGTH_SHORT).show();
                    return;
                }
                showRulesDialogUi(rules, userRules);
            });
        }, "vsp-rules").start();
    }

    private void showRulesDialogUi(final JSONArray rules, final JSONArray userRules) {
        final List<String> labels = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<String> hostsAll = new ArrayList<>();
        final List<Boolean> builtins = new ArrayList<>();
        for (int i = 0; i < rules.length(); i++) {
            JSONObject o = rules.optJSONObject(i);
            if (o == null) continue;
            boolean builtin = o.optBoolean("builtin", false);
            JSONArray hosts = o.optJSONArray("hosts");
            StringBuilder brief = new StringBuilder();
            StringBuilder all = new StringBuilder();
            if (hosts != null) {
                for (int j = 0; j < hosts.length(); j++) {
                    String h = hosts.optString(j, "");
                    if (j > 0) {
                        if (j < 4) brief.append("、");
                        all.append('\n');
                    }
                    if (j < 4) brief.append(h);
                    all.append(h);
                }
                if (hosts.length() > 4) brief.append(" 等 ").append(hosts.length()).append(" 个");
            }
            String name = o.optString("name", "custom");
            names.add((builtin ? "内置 · " : "自定义 · ") + name);
            labels.add((builtin ? "内置 · " : "自定义 · ") + name + "\n"
                    + o.optString("kind", "referer") + " · " + brief);
            hostsAll.add(all.toString());
            builtins.add(builtin);
        }
        int custom = userRules.length();
        dialogBuilder()
                .setTitle("解析规则 " + rules.length() + " 条"
                        + (custom > 0 ? "（自定义 " + custom + "）" : ""))
                .setItems(labels.toArray(new CharSequence[0]), (d, which) -> {
                    if (which < 0 || which >= labels.size()) return;
                    if (builtins.get(which)) {
                        dialogBuilder()
                                .setTitle(names.get(which))
                                .setMessage("内置规则只读\n\n适用域名：\n" + hostsAll.get(which))
                                .setPositiveButton("好", null)
                                .show();
                    } else {
                        showRuleJsonEditor(userRules);
                    }
                })
                .setPositiveButton("编辑自定义规则", (d, w) -> showRuleJsonEditor(userRules))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void showRuleJsonEditor(final JSONArray userRules) {
        String pretty;
        try {
            pretty = userRules == null || userRules.length() == 0 ? "[]" : userRules.toString(2);
        } catch (Throwable t) {
            pretty = "[]";
        }
        final EditText edit = new EditText(this);
        edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setGravity(Gravity.TOP | Gravity.START);
        edit.setTextColor(P.text);
        edit.setHintTextColor(P.dim);
        edit.setTextSize(12);
        edit.setHint("[{\"name\":\"示例\",\"hosts\":[\"example.com\"],\"kind\":\"referer\","
                + "\"referer\":\"https://example.com/\"}]");
        edit.setText(pretty);
        edit.setBackgroundColor(P.input);
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        edit.setMinLines(8);
        edit.setHorizontallyScrolling(false);
        edit.setVerticalScrollBarEnabled(true);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(dp(18), dp(6), dp(18), 0);
        wrap.addView(edit, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(280)));
        final AlertDialog dlg = dialogBuilder()
                .setTitle("自定义规则 JSON")
                .setView(wrap)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        dlg.show();
        styleDialogPanel(dlg);
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = edit.getText() == null ? "" : edit.getText().toString().trim();
            if (text.isEmpty()) text = "[]";
            try {
                JSONArray arr = new JSONArray(text);
                if (arr.length() > 100) {
                    Toast.makeText(this, "最多保存 100 条自定义规则", Toast.LENGTH_SHORT).show();
                    return;
                }
            } catch (Throwable t) {
                Toast.makeText(this, "JSON 格式错误：" + t.getMessage(), Toast.LENGTH_LONG).show();
                return;
            }
            final String payload = text;
            new Thread(() -> {
                try {
                    String saved = py.getModule("vsp").callAttr("save_user_rules", payload).toString();
                    ui.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (dlg.isShowing()) dlg.dismiss();
                        Toast.makeText(this, "已保存 " + saved + " 条自定义规则",
                                Toast.LENGTH_SHORT).show();
                        refreshStorage();
                    });
                } catch (Throwable t) {
                    final String err = t instanceof Exception ? friendlyError((Exception) t)
                            : (t.getMessage() == null ? "保存失败" : t.getMessage());
                    ui.post(() -> Toast.makeText(this, "保存失败：" + err, Toast.LENGTH_SHORT).show());
                }
            }, "vsp-rules-save").start();
        });
    }

    private String humanSize(long n) {
        if (n <= 0) return "0 B";
        String[] units = {"B", "KB", "MB", "GB"};
        double v = n;
        int i = 0;
        while (v >= 1024 && i < units.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.getDefault(), "%.1f %s", v, units[i]);
    }

    private String versionName() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.PackageInfoFlags.of(0)).versionName;
            }
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    // ---------------- 检查更新（GitHub） ----------------

    /** 一次检查的结果：来源 / 版本 / 说明 / 时间 / 安装包地址与大小 */
    private static class UpdateInfo {
        String from = "";        // "github" / "gitee"
        String version = "";
        String notes = "";
        String date = "";
        String apkUrl = "";
        long size = 0L;
        String sha256 = "";
    }

    private void checkUpdate() {
        cleanupStaleUpdateState();

        // 已有下载在进行 / 上次中断但安装包还在：直接接回原来的进度，绝不重新下载
        if (UpdateService.running || UpdateStore.hasResumable(this)) {
            resumePendingDownload(true);
            showTopHint(UpdateService.running ? "正在更新中，请等当前下载结束" : "正在继续上次的下载");
            return;
        }
        // 已经下完但还没安装：继续提供安装入口，不重新检查 / 下载
        if (UpdateStore.hasCompleted(this)) {
            showUpdateProgress();
            return;
        }

        if (checkingUpdate) return;
        checkingUpdate = true;
        latestApkUrl = "";
        latestVersion = "";
        latestNotes = "";
        latestDate = "";
        latestMirrors = new java.util.ArrayList<>();
        latestSize = 0L;
        latestSha256 = "";
        repoEmpty = false;
        updateProgress.setVisibility(View.VISIBLE);
        updateVersion.setText("检查中…");
        new Thread(() -> {
            UpdateInfo gh = null, ge = null, gi = null;
            String ghErr = null, geErr = null;
            try {
                gh = fromGitHub(fetchLatestRelease());
            } catch (Exception e) {
                ghErr = shortMsg(e);
            }
            try {
                ge = fromGitee(fetchGiteeRelease());
            } catch (Exception e) {
                geErr = shortMsg(e);
            }
            // 两个仓库的 apk/dist/latest.json 是手机版专属索引，不受 Release 顺序影响。
            // 桌面端发版把 /releases/latest 占成 desktop-v* 后，release 源会被过滤为空，
            // 这里必须回退到索引，否则用户会一直收不到手机版更新。
            try {
                gi = fromIndex(fetchText(GITHUB_INDEX, 3), "github");
            } catch (Exception ignore) { }
            try {
                UpdateInfo giGitee = fromIndex(fetchText(GITEE_INDEX, 3), "gitee");
                gi = pickNewer(gi, giGitee);
            } catch (Exception ignore) { }
            // release 与索引都参与比较，取版本最高的手机版。
            UpdateInfo best = pickNewer(pickNewer(ge, gh), gi);
            // Gitee 的 release 附件接口不返回 size，同版本时借 GitHub 的大小把「版本 · 大小」补全
            if (best != null && best.size <= 0 && gh != null
                    && best.version.equals(gh.version) && gh.size > 0) {
                best.size = gh.size;
            }
            final String err;
            if (best != null && !best.version.isEmpty()) {
                latestVersion = best.version;
                latestNotes = best.notes;
                latestDate = best.date;
                latestApkUrl = best.apkUrl;
                latestMirrors = buildApkMirrors(best.version, best.apkUrl);
                latestSize = best.size;
                latestSha256 = best.sha256;
                latestSource = best.from;
                err = null;
            } else {
                repoEmpty = true;
                if (ghErr != null && geErr != null) {
                    err = "两个更新源都访问不到（GitHub：" + ghErr + "；Gitee：" + geErr + "）";
                } else {
                    err = "GitHub 与 Gitee 上都还没有发布任何版本，暂时没有可更新的安装包。";
                }
            }
            ui.post(() -> {
                checkingUpdate = false;
                updateProgress.setVisibility(View.GONE);
                updateVersion.setText("v" + versionName());
                if (err != null) showUpdateError(err);
                else showUpdateResult();
            });
        }, "vsp-update-check").start();
    }

    /** 两个源都拿到时取版本更高的那个；只有一个时用那一个 */
    private UpdateInfo pickNewer(UpdateInfo a, UpdateInfo b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a.version.isEmpty()) return b;
        if (b.version.isEmpty()) return a;
        return compareVersion(b.version, a.version) > 0 ? b : a;
    }

    /**
     * 组装同一版本 APK 在 GitHub / Gitee 两端的下载地址，供下载前并发测速、失败切换。
     * 首选地址（best.apkUrl）放第一位；再按版本号补全两端 Release 附件地址并去重。
     * 这样即使 /releases/latest 被桌面版占用，下载仍能拿到两个可用镜像。
     */
    private java.util.List<String> buildApkMirrors(String version, String primaryUrl) {
        java.util.List<String> urls = new java.util.ArrayList<>();
        String v = version == null ? "" : version.replaceFirst("^[vV]", "");
        if (!v.isEmpty()) {
            String name = "VSP-Parse-v" + v + ".apk";
            // Gitee 优先（国内网络更稳），主地址和 GitHub 作为后续测速/失败切换候选
            addMirrorUrl(urls, "https://gitee.com/" + GITEE_REPO + "/releases/download/v" + v + "/" + name);
            addMirrorUrl(urls, primaryUrl);
            addMirrorUrl(urls, "https://github.com/" + UPDATE_REPO + "/releases/download/v" + v + "/" + name);
        } else if (primaryUrl != null && !primaryUrl.isEmpty()) {
            urls.add(primaryUrl);
        }
        return urls;
    }

    private void addMirrorUrl(java.util.List<String> urls, String url) {
        for (String u : urls) {
            if (u.equalsIgnoreCase(url)) return;
        }
        urls.add(url);
    }

    private String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        return m.length() > 60 ? m.substring(0, 60) : m;
    }

    /** 桌面端发版用 desktop-v* 标签，手机检查更新必须忽略，否则会把桌面版当成 App 更新 */
    private static boolean isDesktopTag(String tag) {
        return tag != null && tag.trim().toLowerCase(Locale.ROOT).startsWith("desktop");
    }

    private UpdateInfo fromGitHub(JSONObject rel) {
        if (rel == null) return null;
        String rawTag = rel.optString("tag_name", "").trim();
        if (isDesktopTag(rawTag)) return null;
        UpdateInfo info = new UpdateInfo();
        info.from = "github";
        info.version = rawTag.replaceFirst("^[vV]", "");
        info.notes = rel.optString("body", "").trim();
        info.date = rel.optString("published_at", "").trim();
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                if (a.optString("name", "").toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    info.apkUrl = a.optString("browser_download_url", "");
                    info.size = a.optLong("size", 0L);
                    info.sha256 = a.optString("digest", "").trim();
                    break;
                }
            }
        }
        if (info.apkUrl.isEmpty() && !info.version.isEmpty()) {
            info.apkUrl = "https://github.com/" + UPDATE_REPO
                    + "/releases/download/v" + info.version + "/VSP-Parse-v" + info.version + ".apk";
        }
        return info;
    }

    private UpdateInfo fromGitee(JSONObject rel) {
        if (rel == null) return null;
        String rawTag = rel.optString("tag_name", "").trim();
        if (isDesktopTag(rawTag)) return null;
        UpdateInfo info = new UpdateInfo();
        info.from = "gitee";
        info.version = rawTag.replaceFirst("^[vV]", "");
        info.notes = rel.optString("body", "").trim();
        info.date = rel.optString("created_at", "").trim();
        if (info.date.isEmpty()) info.date = rel.optString("published_at", "").trim();
        JSONArray assets = rel.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                if (a.optString("name", "").toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    info.apkUrl = a.optString("browser_download_url", "");
                    info.size = a.optLong("size", 0L);
                    info.sha256 = a.optString("digest", "").trim();
                    break;
                }
            }
        }
        if (info.apkUrl.isEmpty() && !info.version.isEmpty()) {
            info.apkUrl = "https://gitee.com/" + GITEE_REPO
                    + "/releases/download/v" + info.version + "/VSP-Parse-v" + info.version + ".apk";
        }
        return info;
    }

    /** Gitee 仓库里的版本索引：{version, notes, date, apk, size} */
    private JSONObject fetchGiteeIndex() throws Exception {
        String body = fetchText(GITEE_INDEX, 3);
        if (!body.startsWith("{")) throw new Exception("索引内容异常");
        return new JSONObject(body);
    }

    /** 取文本，自己跟随 302（Gitee 的 raw 会跳到带签名的 CDN 地址） */
    private String fetchText(String url, int hops) throws Exception {
        String cur = url;
        for (int i = 0; i < Math.max(1, hops); i++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", UA);
            try {
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.isEmpty()) throw new Exception("跳转缺少地址");
                    cur = loc.startsWith("http") ? loc : new URL(new URL(cur), loc).toString();
                    continue;
                }
                if (code != 200) throw new Exception("返回 " + code);
                return readStream(c.getInputStream()).trim();
            } finally {
                c.disconnect();
            }
        }
        throw new Exception("跳转次数过多");
    }

    /** 直接解析索引原文（JSON 字符串），source = github / gitee 决定安装包兜底地址 */
    private UpdateInfo fromIndex(String body, String source) throws Exception {
        if (body == null || !body.trim().startsWith("{")) return null;
        return fromIndex(new JSONObject(body), source);
    }

    /** 解析手机版索引对象；source 决定相对 apk 文件名补全到哪个仓库的 Release */
    private UpdateInfo fromIndex(JSONObject idx, String source) {
        if (idx == null) return null;
        String ver = idx.optString("version", "").trim().replaceFirst("^[vV]", "");
        if (ver.isEmpty() || isDesktopTag(ver)) return null;
        UpdateInfo info = new UpdateInfo();
        info.from = source;
        info.version = ver;
        info.notes = idx.optString("notes", "").trim();
        info.date = idx.optString("date", "").trim();
        String apk = idx.optString("apk", "").trim();
        if (apk.startsWith("http://") || apk.startsWith("https://")) {
            info.apkUrl = apk;
        } else {
            // 安装包不进源码仓（apk/dist/* 被忽略），索引里的 apk 只是文件名参考；
            // 能下的是 release 附件，按来源补全到对应仓库。
            String repo = "github".equals(source) ? UPDATE_REPO : GITEE_REPO;
            String host = "github".equals(source) ? "github.com" : "gitee.com";
            info.apkUrl = "https://" + host + "/" + repo
                    + "/releases/download/v" + ver + "/VSP-Parse-v" + ver + ".apk";
        }
        info.size = idx.optLong("size", 0L);
        info.sha256 = idx.optString("sha256", "").trim();
        return info;
    }

    private UpdateInfo fromGiteeIndex(JSONObject idx) {
        return fromIndex(idx, "gitee");
    }

    private JSONObject fetchLatestRelease() throws Exception {
        return firstAppRelease(getJsonArray(UPDATE_API_LIST, "application/vnd.github+json"));
    }

    /** Gitee 的 OpenAPI 无需 token 也能读取公开仓库的 Release 列表 */
    private JSONObject fetchGiteeRelease() throws Exception {
        return firstAppRelease(getJsonArray(GITEE_API_LIST, "application/json"));
    }

    /** 从 Release 列表中挑版本最高的非桌面、带 apk 附件的版本（Gitee 列表是升序，不能取第一条） */
    private JSONObject firstAppRelease(JSONArray arr) {
        if (arr == null) return null;
        JSONObject best = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject rel = arr.optJSONObject(i);
            if (rel == null) continue;
            String tag = rel.optString("tag_name", "").trim();
            if (tag.isEmpty() || isDesktopTag(tag)) continue;
            JSONArray assets = rel.optJSONArray("assets");
            if (assets == null) continue;
            for (int j = 0; j < assets.length(); j++) {
                JSONObject a = assets.optJSONObject(j);
                if (a != null && a.optString("name", "").toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    if (best == null || compareVersion(tag, best.optString("tag_name", "")) > 0)
                        best = rel;
                    break;
                }
            }
        }
        return best;
    }

    private JSONArray getJsonArray(String api, String accept) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", accept);
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() != 200) return null;
            String body = readStream(c.getInputStream()).trim();
            if (!body.startsWith("[")) return null;
            return new JSONArray(body);
        } finally {
            c.disconnect();
        }
    }

    private JSONObject getJson(String api, String accept) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(api).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(15000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("Accept", accept);
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() != 200) return null;
            String body = readStream(c.getInputStream());
            if (body == null || body.trim().isEmpty()) return null;
            String t = body.trim();
            if (!t.startsWith("{")) return null;
            return new JSONObject(t);
        } finally {
            c.disconnect();
        }
    }

    /** API 被限流时的兜底：读 releases.atom，取最新一条的 tag */
    private String fetchLatestTagFromAtom() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(UPDATE_ATOM).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() != 200) return "";
            String body = readStream(c.getInputStream());
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("<title>([^<]+)</title>").matcher(body);
            String first = "";
            while (m.find()) {
                String t = m.group(1).trim();
                if (t.isEmpty() || "Release notes".equalsIgnoreCase(t)) continue;
                first = t;
                break;
            }
            return first.replaceFirst("^[vV]", "");
        } finally {
            c.disconnect();
        }
    }

    private String readStream(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    private static final int UPDATE_MODE_AVAILABLE = 0;
    private static final int UPDATE_MODE_PROGRESS = 1;
    private static final int UPDATE_MODE_DONE = 2;
    private static final int UPDATE_MODE_FAILED = 3;

    private void showUpdateResult() {
        String cur = versionName();
        boolean newer = compareVersion(latestVersion, cur) > 0;
        if (!newer) {
            // 已是最新：只在顶部轻提示一句，不弹仓库/版本信息框
            showTopHint("当前已是最新版本 v" + cur);
            return;
        }
        showUpdateDialog(UPDATE_MODE_AVAILABLE);
    }

    /**
     * 与 App 主题一致的更新弹窗：圆角卡片、橙色描边主按钮。
     * 同一个 Dialog 内切换「有新版 / 下载中 / 下载完成 / 下载中断」四种状态，
     * 点「后台继续」或按返回只会关掉弹窗，下载服务仍在后台跑。
     */
    private void ensureUpdateDialog() {
        if (updateDialog != null && updateDialog.isShowing()) return;

        Dialog d = new Dialog(this);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCancelable(true);
        d.setCanceledOnTouchOutside(false);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(updateRoundRect(P.card, dp(18), 0, 0));
        card.setPadding(dp(22), dp(20), dp(22), dp(18));

        updateDialogTitle = new TextView(this);
        updateDialogTitle.setTextColor(P.text);
        updateDialogTitle.setTextSize(18);
        updateDialogTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        updateDialogTitle.setGravity(android.view.Gravity.CENTER);
        card.addView(updateDialogTitle);

        updateDialogSubtitle = new TextView(this);
        updateDialogSubtitle.setTextColor(P.dim);
        updateDialogSubtitle.setTextSize(12);
        updateDialogSubtitle.setGravity(android.view.Gravity.CENTER);
        LinearLayout.LayoutParams subtitleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subtitleLp.topMargin = dp(6);
        card.addView(updateDialogSubtitle, subtitleLp);

        // 更新内容
        LinearLayout notesWrap = new LinearLayout(this);
        notesWrap.setOrientation(LinearLayout.VERTICAL);
        TextView notesLabel = new TextView(this);
        notesLabel.setText("更新内容：");
        notesLabel.setTextColor(P.text);
        notesLabel.setTextSize(13);
        notesLabel.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        notesWrap.addView(notesLabel);

        ScrollView notesScroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                // 更新说明再长也不让弹窗顶出屏幕，内容在框内滚动
                super.onMeasure(widthMeasureSpec,
                        MeasureSpec.makeMeasureSpec(dp(210), MeasureSpec.AT_MOST));
            }
        };
        notesScroll.setVerticalScrollBarEnabled(true);
        notesScroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        updateDialogNotes = new TextView(this);
        updateDialogNotes.setTextColor(P.text);
        updateDialogNotes.setTextSize(13);
        updateDialogNotes.setLineSpacing(dp(3), 1f);
        notesScroll.addView(updateDialogNotes);
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        notesLp.topMargin = dp(8);
        notesWrap.addView(notesScroll, notesLp);
        updateDialogNotesWrap = notesWrap;
        LinearLayout.LayoutParams notesWrapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        notesWrapLp.topMargin = dp(18);
        card.addView(notesWrap, notesWrapLp);

        // 下载进度
        LinearLayout progressWrap = new LinearLayout(this);
        progressWrap.setOrientation(LinearLayout.VERTICAL);
        updateDialogPercent = new TextView(this);
        updateDialogPercent.setTextColor(P.accentInk);
        updateDialogPercent.setTextSize(22);
        updateDialogPercent.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        updateDialogPercent.setGravity(android.view.Gravity.END);
        progressWrap.addView(updateDialogPercent);

        updateDialogBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        updateDialogBar.setMax(100);
        try {
            updateDialogBar.setProgressTintList(ColorStateList.valueOf(P.accent));
            updateDialogBar.setProgressBackgroundTintList(ColorStateList.valueOf(P.divider));
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(8));
        barLp.topMargin = dp(10);
        progressWrap.addView(updateDialogBar, barLp);

        updateDialogLine = new TextView(this);
        updateDialogLine.setTextColor(P.dim);
        updateDialogLine.setTextSize(12);
        updateDialogLine.setSingleLine(true);
        updateDialogLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lineLp.topMargin = dp(10);
        progressWrap.addView(updateDialogLine, lineLp);

        updateDialogError = new TextView(this);
        updateDialogError.setTextColor(P.errorText);
        updateDialogError.setTextSize(12);
        updateDialogError.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(8);
        progressWrap.addView(updateDialogError, errLp);
        updateDialogProgressWrap = progressWrap;
        LinearLayout.LayoutParams progressWrapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        progressWrapLp.topMargin = dp(18);
        card.addView(progressWrap, progressWrapLp);

        // 有新版：取消 / 下载并安装
        updateDialogActionsAvailable = updateDialogActionRow();
        TextView availableCancel = updateDialogButton("取消", 0);
        TextView availableDownload = updateDialogButton(
                latestApkUrl.isEmpty() ? "打开下载页" : "下载并安装", 1);
        updateDialogActionsAvailable.addView(availableCancel,
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams dlLp =
                new LinearLayout.LayoutParams(0, dp(44), 1.55f);
        dlLp.leftMargin = dp(10);
        updateDialogActionsAvailable.addView(availableDownload, dlLp);
        availableCancel.setOnClickListener(v -> dismissUpdateDialog());
        availableDownload.setOnClickListener(v -> {
            if (latestApkUrl.isEmpty()) {
                openUrl("gitee".equals(latestSource) ? GITEE_PAGE : UPDATE_PAGE);
                dismissUpdateDialog();
            } else {
                downloadAndInstall(latestApkUrl, latestVersion);
            }
        });
        card.addView(updateDialogActionsAvailable, updateActionRowLp());

        // 下载中：取消下载 / 后台继续
        updateDialogActionsProgress = updateDialogActionRow();
        TextView progressCancel = updateDialogButton("取消下载", 2);
        TextView progressBackground = updateDialogButton("后台继续", 1);
        updateDialogActionsProgress.addView(progressCancel,
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams bgLp =
                new LinearLayout.LayoutParams(0, dp(44), 1.55f);
        bgLp.leftMargin = dp(10);
        updateDialogActionsProgress.addView(progressBackground, bgLp);
        progressCancel.setOnClickListener(v -> cancelUpdateDownload());
        progressBackground.setOnClickListener(v -> {
            dismissUpdateDialog();
            showTopHint("下载会在后台继续，可从通知栏查看进度");
        });
        card.addView(updateDialogActionsProgress, updateActionRowLp());

        // 下载完成：稍后 / 立即安装
        updateDialogActionsDone = updateDialogActionRow();
        TextView doneLater = updateDialogButton("稍后", 0);
        TextView doneInstall = updateDialogButton("立即安装", 1);
        updateDialogActionsDone.addView(doneLater,
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams installLp =
                new LinearLayout.LayoutParams(0, dp(44), 1.55f);
        installLp.leftMargin = dp(10);
        updateDialogActionsDone.addView(doneInstall, installLp);
        doneLater.setOnClickListener(v -> dismissUpdateDialog());
        doneInstall.setOnClickListener(v -> installDownloadedUpdate());
        card.addView(updateDialogActionsDone, updateActionRowLp());

        // 下载中断：取消 / 继续下载
        updateDialogActionsFailed = updateDialogActionRow();
        TextView failedCancel = updateDialogButton("取消", 2);
        TextView failedRetry = updateDialogButton("继续下载", 1);
        updateDialogActionsFailed.addView(failedCancel,
                new LinearLayout.LayoutParams(0, dp(44), 1f));
        LinearLayout.LayoutParams retryLp =
                new LinearLayout.LayoutParams(0, dp(44), 1.55f);
        retryLp.leftMargin = dp(10);
        updateDialogActionsFailed.addView(failedRetry, retryLp);
        failedCancel.setOnClickListener(v -> cancelUpdateDownload());
        failedRetry.setOnClickListener(v -> retryUpdateDownload());
        card.addView(updateDialogActionsFailed, updateActionRowLp());

        updateDialogBrowser = new TextView(this);
        updateDialogBrowser.setText("改用浏览器下载");
        updateDialogBrowser.setTextColor(P.accentInk);
        updateDialogBrowser.setTextSize(12);
        updateDialogBrowser.setGravity(android.view.Gravity.CENTER);
        updateDialogBrowser.setPadding(0, dp(10), 0, dp(2));
        updateDialogBrowser.setOnClickListener(v -> {
            openUrl("gitee".equals(latestSource) ? GITEE_PAGE : UPDATE_PAGE);
        });
        card.addView(updateDialogBrowser);

        d.setContentView(card);
        d.setOnDismissListener(x -> {
            updatePolling = false;
            ui.removeCallbacks(updatePollTick);
            updateDialog = null;
            updateDialogMode = -1;
        });

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.62f;
            w.setAttributes(lp);
        }
        updateDialog = d;
        try {
            d.show();
        } catch (Throwable t) {
            updateDialog = null;
            return;
        }
        if (w != null) {
            int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.90f);
            w.setLayout(Math.min(width, dp(440)), WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private LinearLayout updateDialogActionRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout.LayoutParams updateActionRowLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(20);
        return lp;
    }

    /** type: 0 = 次要文字按钮，1 = 橙色描边主按钮，2 = 危险文字按钮 */
    private TextView updateDialogButton(String text, int type) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setGravity(android.view.Gravity.CENTER);
        b.setClickable(true);
        b.setFocusable(true);
        b.setPadding(dp(10), 0, dp(10), 0);
        if (type == 1) {
            b.setTextColor(P.accentInk);
            b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            b.setBackground(updateRoundRect(Color.TRANSPARENT, dp(11),
                    Math.max(2, dp(1)), P.accentInk));
        } else if (type == 2) {
            b.setTextColor(P.danger);
        } else {
            b.setTextColor(P.dim);
        }
        return b;
    }

    private GradientDrawable updateRoundRect(int fill, float radius, int strokeWidth, int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(radius);
        bg.setColor(fill);
        if (strokeWidth > 0) bg.setStroke(strokeWidth, strokeColor);
        return bg;
    }

    private void showUpdateDialog(int mode) {
        ensureUpdateDialog();
        if (updateDialog == null) return;
        applyUpdateDialogMode(mode);
        if (mode == UPDATE_MODE_PROGRESS) startUpdatePolling();
    }

    private void applyUpdateDialogMode(int mode) {
        if (updateDialog == null) return;
        updateDialogMode = mode;

        updateDialogNotesWrap.setVisibility(
                mode == UPDATE_MODE_AVAILABLE ? View.VISIBLE : View.GONE);
        updateDialogProgressWrap.setVisibility(
                mode == UPDATE_MODE_AVAILABLE ? View.GONE : View.VISIBLE);
        updateDialogActionsAvailable.setVisibility(
                mode == UPDATE_MODE_AVAILABLE ? View.VISIBLE : View.GONE);
        updateDialogActionsProgress.setVisibility(
                mode == UPDATE_MODE_PROGRESS ? View.VISIBLE : View.GONE);
        updateDialogActionsDone.setVisibility(
                mode == UPDATE_MODE_DONE ? View.VISIBLE : View.GONE);
        updateDialogActionsFailed.setVisibility(
                mode == UPDATE_MODE_FAILED ? View.VISIBLE : View.GONE);
        updateDialogBrowser.setVisibility(
                mode == UPDATE_MODE_FAILED ? View.VISIBLE : View.GONE);

        String ver = updateVersionForUi();
        long total = updateTotalForUi();
        if (mode == UPDATE_MODE_AVAILABLE) {
            updateDialogTitle.setText("发现新版本");
            updateDialogSubtitle.setText("v" + latestVersion
                    + (latestSize > 0 ? " · " + humanSize(latestSize) : ""));
            String notes = latestNotes == null ? "" : latestNotes.trim();
            if (notes.length() > 4000) notes = notes.substring(0, 4000) + "…";
            updateDialogNotes.setText(notes.isEmpty() ? "该版本没有填写更新说明。" : notes);
            updateDialogNotes.setTextColor(notes.isEmpty() ? P.dim : P.text);
        } else if (mode == UPDATE_MODE_PROGRESS) {
            updateDialogTitle.setText("正在下载新版本");
            updateDialogSubtitle.setText("v" + ver + (total > 0 ? " · " + humanSize(total) : ""));
            updateDialogError.setVisibility(View.GONE);
            updateProgressUi();
        } else if (mode == UPDATE_MODE_DONE) {
            updateDialogTitle.setText("下载完成");
            updateDialogSubtitle.setText("v" + ver + (total > 0 ? " · " + humanSize(total) : ""));
            updateDialogPercent.setText("100%");
            updateDialogBar.setProgress(100);
            updateDialogLine.setText("安装包已下载完成，点击「立即安装」完成更新");
            updateDialogError.setVisibility(View.GONE);
        } else {
            updateDialogTitle.setText("下载中断");
            updateDialogSubtitle.setText("v" + ver + (total > 0 ? " · " + humanSize(total) : ""));
            updateProgressUi();
            String err = UpdateService.errorText;
            if (err == null || err.isEmpty()) err = UpdateStore.error(this);
            updateDialogError.setText(err == null || err.isEmpty()
                    ? "网络连接中断，可稍后继续下载。" : err);
            updateDialogError.setVisibility(View.VISIBLE);
        }
    }

    private String updateVersionForUi() {
        String v = UpdateService.version;
        if (v == null || v.isEmpty()) v = UpdateStore.version(this);
        return v == null ? "" : v;
    }

    private long updateTotalForUi() {
        long t = UpdateService.totalSize;
        if (t <= 0) t = UpdateStore.size(this);
        return Math.max(0L, t);
    }

    private void updateProgressUi() {
        if (updateDialogPercent == null || updateDialogBar == null || updateDialogLine == null) {
            return;
        }
        int pct;
        long got;
        long total;
        String speed;
        if (!UpdateStore.STATE_IDLE.equals(UpdateService.state)) {
            pct = UpdateService.percent;
            got = UpdateService.downloaded;
            total = UpdateService.totalSize;
            speed = UpdateService.speedText;
        } else {
            got = UpdateStore.downloaded(this);
            total = UpdateStore.size(this);
            pct = total > 0 ? (int) Math.min(100L, got * 100L / total) : 0;
            speed = "";
        }
        if (total > 0) pct = (int) Math.min(100L, Math.max(0L, got) * 100L / total);
        pct = Math.max(0, Math.min(100, pct));
        updateDialogPercent.setText(pct + "%");
        updateDialogBar.setProgress(pct);
        String line = total > 0
                ? humanSize(got) + " / " + humanSize(total)
                : "已下载 " + humanSize(got);
        if (speed != null && !speed.isEmpty()) line += " · " + speed;
        updateDialogLine.setText(line);
    }

    private void startUpdatePolling() {
        if (updatePolling) return;
        updatePolling = true;
        ui.postDelayed(updatePollTick, 400);
    }

    private void stopUpdatePolling() {
        updatePolling = false;
        ui.removeCallbacks(updatePollTick);
    }

    /** 轮询前台服务的下载状态，弹窗跟着刷新；弹窗关掉后自动停止轮询 */
    private void pollUpdateProgress() {
        if (!updatePolling) return;
        if (updateDialog == null || !updateDialog.isShowing()) {
            updatePolling = false;
            return;
        }

        if (UpdateStore.hasCompleted(this)) {
            if (updateDialogMode != UPDATE_MODE_DONE) {
                applyUpdateDialogMode(UPDATE_MODE_DONE);
            } else {
                updateProgressUi();
            }
            updatePolling = false;
            return;
        }

        String st = UpdateService.state;
        if (UpdateStore.STATE_FAILED.equals(st)) {
            applyUpdateDialogMode(UPDATE_MODE_FAILED);
            updatePolling = false;
            return;
        }

        if (!UpdateService.running && UpdateStore.STATE_DOWNLOADING.equals(UpdateStore.state(this))) {
            // 服务被系统回收过：启动一次续传，成功后继续轮询
            if (!updateResumeTried) {
                updateResumeTried = true;
                UpdateService.resume(this);
            }
        }

        if (UpdateStore.STATE_IDLE.equals(st) && !UpdateStore.hasResumable(this)) {
            updatePolling = false;
            dismissUpdateDialog();
            return;
        }

        if (updateDialogMode != UPDATE_MODE_PROGRESS) {
            applyUpdateDialogMode(UPDATE_MODE_PROGRESS);
        } else {
            updateProgressUi();
        }
        ui.postDelayed(updatePollTick, 400);
    }

    private void dismissUpdateDialog() {
        stopUpdatePolling();
        Dialog d = updateDialog;
        updateDialog = null;
        updateDialogMode = -1;
        if (d != null) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void installDownloadedUpdate() {
        String path = UpdateStore.path(this);
        if (path == null || path.isEmpty()) path = UpdateService.savedPath;
        File f = new File(path == null ? "" : path);
        if (!f.isFile() || f.length() < 200L * 1024L) {
            Toast.makeText(this, "更新包不完整，请重新下载", Toast.LENGTH_LONG).show();
            UpdateStore.clear(this);
            UpdateService.state = UpdateStore.STATE_IDLE;
            dismissUpdateDialog();
            return;
        }
        // 下载完成到点击安装之间文件可能被替换 / 损坏：安装前再核对一次 SHA-256。
        if (!UpdateService.verifyFileSha256(this, f)) {
            try { f.delete(); } catch (Throwable ignored) { }
            CrashLog.logEvent(this, "update", "安装前 SHA-256 校验失败");
            Toast.makeText(this, "安装包校验失败，已删除，请重新下载", Toast.LENGTH_LONG).show();
            UpdateStore.clear(this);
            UpdateService.state = UpdateStore.STATE_IDLE;
            dismissUpdateDialog();
            return;
        }
        dismissUpdateDialog();
        installApk(f);
    }

    private void retryUpdateDownload() {
        if (UpdateService.running) {
            showUpdateProgress();
            return;
        }
        String url = UpdateStore.url(this);
        String ver = UpdateStore.version(this);
        if (url.isEmpty() || ver.isEmpty()) {
            dismissUpdateDialog();
            checkUpdate();
            return;
        }
        updateResumeTried = false;
        UpdateService.start(this, url, ver, UpdateStore.size(this), UpdateStore.sha256(this));
        showUpdateProgress();
        startUpdatePolling();
    }

    /** 清掉已经装上、文件丢失或版本已追平的旧下载状态 */
    private void cleanupStaleUpdateState() {
        String st = UpdateStore.state(this);
        if (UpdateStore.STATE_DONE.equals(st)) {
            String ver = UpdateStore.version(this);
            File f = new File(UpdateStore.path(this));
            if (!f.isFile() || f.length() < 200L * 1024L
                    || compareVersion(ver, versionName()) <= 0) {
                UpdateStore.clear(this);
                if (UpdateStore.STATE_DONE.equals(UpdateService.state)) {
                    UpdateService.state = UpdateStore.STATE_IDLE;
                }
            }
        } else if (UpdateStore.STATE_DOWNLOADING.equals(st)
                || UpdateStore.STATE_FAILED.equals(st)) {
            String ver = UpdateStore.version(this);
            // 地址 / 版本缺失，或下载的是已经装上的旧版本：都没有继续的意义
            if (UpdateStore.url(this).isEmpty() || ver.isEmpty()
                    || compareVersion(ver, versionName()) <= 0) {
                UpdateStore.clear(this);
            }
        }
    }

    /** 有未完成的下载时接回服务（不重复下载），show = true 时同时把弹窗换成进度态 */
    private void resumePendingDownload(boolean show) {
        if (UpdateStore.hasCompleted(this)) {
            if (show) showUpdateProgress();
            return;
        }
        if (!UpdateStore.hasResumable(this)) return;
        if (!UpdateService.running) {
            updateResumeTried = true;
            UpdateService.resume(this);
        }
        if (show) showUpdateProgress();
    }

    /** 顶部滑入的轻提示：只用于「已是最新版」这类不需要用户决策的反馈 */
    private void showTopHint(String msg) {
        try {
            ViewGroup host = findViewById(android.R.id.content);
            if (host == null) {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                return;
            }
            TextView tv = new TextView(this);
            tv.setText(msg);
            tv.setTextSize(13);
            tv.setTextColor(0xFFFFFFFF);
            tv.setGravity(android.view.Gravity.CENTER);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xF01F232C);
            bg.setCornerRadius(dp(22));
            tv.setBackground(bg);
            tv.setPadding(dp(18), dp(10), dp(18), dp(10));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(64);
            tv.setAlpha(0f);
            tv.setTranslationY(-dp(12));
            host.addView(tv, lp);
            tv.animate().alpha(1f).translationY(0f).setDuration(180).start();
            ui.postDelayed(() -> tv.animate().alpha(0f).translationY(-dp(12))
                    .setDuration(220)
                    .withEndAction(() -> {
                        try {
                            host.removeView(tv);
                        } catch (Throwable ignored) {
                        }
                    }).start(), 2000);
        } catch (Throwable t) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
    }

    /** 2026-11-10T05:20:31Z → 2026-11-10 13:20（本地时区） */
    private String shortDate(String iso) {
        try {
            java.text.SimpleDateFormat in =
                    new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            in.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            java.util.Date d = in.parse(iso.replaceAll("\\.\\d+Z$", "Z"));
            if (d == null) return iso;
            java.text.SimpleDateFormat out =
                    new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault());
            return out.format(d);
        } catch (Exception e) {
            return iso;
        }
    }

    private void showUpdateError(String err) {
        // 检查失败也不必糊一屏地址，给一句提示 + 一个「重试」入口
        dialogBuilder()
                .setTitle(repoEmpty ? "暂无可用更新" : "检查更新失败")
                .setMessage(err)
                .setPositiveButton("重试", (d, w) -> checkUpdate())
                .setNegativeButton("关闭", null)
                .show();
    }

    private int compareVersion(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        String[] x = a.split("[^0-9]+");
        String[] y = b.split("[^0-9]+");
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length && !x[i].isEmpty() ? parseIntSafe(x[i]) : 0;
            int yi = i < y.length && !y[i].isEmpty() ? parseIntSafe(y[i]) : 0;
            if (xi != yi) return xi > yi ? 1 : -1;
        }
        return 0;
    }

    private int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    /** 开始下载新版本：交给前台服务下载，通知栏与弹窗同步显示进度 / 大小 / 速度 */
    private void downloadAndInstall(String apkUrl, String ver) {
        // 已有同一版本的下载（包括上次中断的 .part）就接着来，不要再开一份
        if (UpdateService.running || UpdateStore.hasResumable(this)) {
            resumePendingDownload(false);
            showUpdateProgress();
            Toast.makeText(this, "正在继续上次的下载", Toast.LENGTH_SHORT).show();
            return;
        }
        if (apkUrl == null || apkUrl.isEmpty()) {
            openUrl("gitee".equals(latestSource) ? GITEE_PAGE : UPDATE_PAGE);
            return;
        }
        ensureNotificationPermission();
        updateResumeTried = false;
        // 优先用刚检查更新得到的双源地址（下载前测速选最快、失败切换）；
        // 只有恢复旧状态等拿不到地址列表的场景，才退回单一 apkUrl。
        if (latestMirrors != null && !latestMirrors.isEmpty()) {
            UpdateService.start(this, latestMirrors, ver, latestSize, latestSha256);
        } else {
            UpdateService.start(this, apkUrl, ver, latestSize, latestSha256);
        }
        showUpdateProgress();
    }

    /** Android 13+ 不授权通知权限时，通知栏看不到下载进度 */
    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == PackageManager.PERMISSION_GRANTED) return;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF_PERM);
        } catch (Throwable ignored) {
        }
    }

    private void showUpdateProgress() {
        // 服务刚被拉起时持久化状态可能还是上一次的 failed，不能因此把正在重试的下载
        // 又显示成「下载中断」；只有服务确实不在跑时才认持久化的失败状态。
        boolean active = UpdateService.running
                || UpdateStore.STATE_DOWNLOADING.equals(UpdateService.state);
        int mode;
        if (UpdateStore.hasCompleted(this) || UpdateStore.STATE_DONE.equals(UpdateService.state)) {
            mode = UPDATE_MODE_DONE;
        } else if (!active && (UpdateStore.STATE_FAILED.equals(UpdateService.state)
                || UpdateStore.STATE_FAILED.equals(UpdateStore.state(this)))) {
            mode = UPDATE_MODE_FAILED;
        } else {
            mode = UPDATE_MODE_PROGRESS;
        }
        showUpdateDialog(mode);
        if (mode == UPDATE_MODE_PROGRESS) startUpdatePolling();
    }

    private void cancelUpdateDownload() {
        UpdateService.cancel(this);
        UpdateStore.clear(this);
        UpdateService.state = UpdateStore.STATE_IDLE;
        UpdateService.running = false;
        dismissUpdateDialog();
        Toast.makeText(this, "已取消下载更新", Toast.LENGTH_SHORT).show();
    }

    /** 退出重进时如果后台还在下载，直接把进度弹窗接回来；下载完成的不自动弹窗 */
    private void resumePendingUpdate() {
        cleanupStaleUpdateState();
        if (UpdateService.running) {
            showUpdateProgress();
            return;
        }
        if (UpdateStore.STATE_DOWNLOADING.equals(UpdateStore.state(this))
                && UpdateStore.hasResumable(this)) {
            UpdateService.resume(this);
            showUpdateProgress();
        }
    }

    private void installApk(File f) {
        if (f == null || !f.exists()) {
            Toast.makeText(this, "安装包不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "请先允许安装未知来源应用，再点一次检查更新", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "无法启动安装：" + shortMsg(e), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------- 下载目录 / 打开本地 ----------------

    private void openDir() {
        try {
            Intent i = new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(
                    Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"),
                    "vnd.android.document/directory");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
            return;
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "应用下载目录: "
                + (downloadDir.isEmpty() ? "未初始化" : downloadDir), Toast.LENGTH_LONG).show();
    }

    private void openLocal(JSONObject t) {
        if (!pyReady) {
            Toast.makeText(this, "正在初始化，请稍候…", Toast.LENGTH_SHORT).show();
            return;
        }
        final String fn = t.optString("filename", "");
        if (fn.isEmpty()) {
            Toast.makeText(this, "文件信息缺失", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!isPlayable(fn) && !isImageFile(fn)) {
            Toast.makeText(this, "该文件不支持在 app 内打开", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            try {
                String dir = py.getModule("vsp").callAttr("get_save_dir").toString();
                final File f = new File(dir, fn);
                ui.post(() -> {
                    if (!f.exists()) Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show();
                    else playLocal(new MediaItem(f.getAbsolutePath(), fn, f.length(), f.lastModified()));
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "打开失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private static boolean isPlayable(String name) {
        return guessType(name) == TYPE_VIDEO || guessType(name) == TYPE_AUDIO;
    }

    private static boolean isAudioFile(String name) {
        return guessType(name) == TYPE_AUDIO;
    }

    private static boolean isImageFile(String name) {
        return guessType(name) == TYPE_IMAGE;
    }

    /** 按扩展名判断类型；不认识返回 -1 */
    private static int guessType(String name) {
        if (name == null) return -1;
        String n = name.toLowerCase(Locale.ROOT);
        String[] video = {".mp4", ".webm", ".mkv", ".mov", ".m4v", ".avi", ".3gp", ".flv", ".ts"};
        String[] audio = {".mp3", ".m4a", ".aac", ".opus", ".flac", ".wav", ".ogg", ".m4b", ".aiff"};
        String[] image = {".jpg", ".jpeg", ".png", ".webp", ".gif", ".bmp"};
        for (String ext : video) if (n.endsWith(ext)) return TYPE_VIDEO;
        for (String ext : audio) if (n.endsWith(ext)) return TYPE_AUDIO;
        for (String ext : image) if (n.endsWith(ext)) return TYPE_IMAGE;
        return -1;
    }

    // ---------------- 下载队列 ----------------

    private void startTaskPolling() {
        taskPoller = Executors.newSingleThreadScheduledExecutor();
        taskPoller.scheduleWithFixedDelay(() -> {
            try {
                refreshTasks();
            } catch (Throwable ignored) {
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private synchronized void refreshTasks() {
        if (!pyReady) return;
        try {
            String tasksJson = py.getModule("vsp").callAttr("get_tasks").toString();
            // 任务 JSON 没变也可能因为用户把已下载文件移走而需要重绘：
            // 文件存在性签名变化时同样走一次渲染，把对应条目置灰。
            String fileSig = taskFileSignature();
            if (tasksJson.equals(lastTasksJson) && fileSig.equals(lastTaskFileSig)) {
                // JSON 没变也要确认服务还活着：低内存时前台服务可能被系统收掉，
                // 而 Python 下载线程仍在进程里跑，下一次轮询负责把它重新拉起来。
                DownloadService.sync(getApplicationContext(), lastRunningCount);
                return;
            }
            lastTasksJson = tasksJson;
            lastTaskFileSig = fileSig;
            JSONArray arr = new JSONArray(tasksJson);
            List<JSONObject> active = new ArrayList<>();
            List<JSONObject> finished = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String st = o.optString("status", "running");
                String err = o.optString("error", "");
                // 网络/保存失败留在「下载中」，方便直接点重试；
                // 用户主动取消的任务没有重试意义，仍归到已完成列表。
                boolean canceled = "error".equals(st) && "已取消".equals(err);
                if ("running".equals(st) || "paused".equals(st)
                        || ("error".equals(st) && !canceled)) active.add(o);
                else finished.add(o);
            }
            Collections.reverse(active);
            Collections.reverse(finished);
            int runningCount = 0;
            for (JSONObject o : active) {
                String st = o.optString("status", "");
                if ("running".equals(st) || "paused".equals(st)) runningCount++;
            }
            lastRunningCount = runningCount;
            DownloadService.sync(getApplicationContext(), runningCount);
            // Android 13+ 没通知权限时前台服务通知不可见，第一次开始下载时问一次。
            if (runningCount > 0 && !notifPermissionPrompted) {
                notifPermissionPrompted = true;
                ui.post(this::ensureNotificationPermission);
            }
            ui.post(() -> renderTasks(active, finished));
            // 相册同步放在 UI 渲染之后：复制大文件比较慢，绝不能占着主线程
            syncGalleryFinished(finished);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 相册同步 ----------------

    /**
     * 下载目录在 Android/data 下，系统媒体库不会索引，相册自然看不到。
     * 完成的任务在这里排进复制队列，由后台线程写进公共媒体集合。
     */
    private void syncGalleryFinished(List<JSONObject> finished) {
        if (prefs == null) return;
        List<JSONObject> candidates = galleryCandidates(finished);
        if (candidates.isEmpty()) return;
        if (!prefs.getBoolean(KEY_GALLERY_BACKLOG_CHECKED, false)) {
            prefs.edit().putBoolean(KEY_GALLERY_BACKLOG_CHECKED, true).apply();
            if (!prefs.getBoolean(KEY_GALLERY_EXPORT, true)) return;
            // 升级前已经下好的文件不默认复制（可能有几十 GB），只提示一次由用户决定
            long total = 0;
            for (JSONObject o : candidates) {
                File f = downloadedFileOf(o.optString("filename", ""));
                if (f != null) total += f.length();
            }
            final List<JSONObject> backlog = new ArrayList<>(candidates);
            final long totalBytes = total;
            // 先记成「用户待决定」：后续轮询不会绕过弹窗把旧文件直接复制掉
            markGalleryHandled(backlog);
            ui.post(() -> showGalleryBacklogDialog(backlog, totalBytes));
            return;
        }
        if (!prefs.getBoolean(KEY_GALLERY_EXPORT, true)) return;
        queueGalleryExports(candidates, false);
    }

    /** 已完成、本地存在、并且属于相册类型（视频 / 音频 / 图片）的任务。 */
    private List<JSONObject> galleryCandidates(List<JSONObject> finished) {
        List<JSONObject> out = new ArrayList<>();
        if (finished == null) return out;
        for (JSONObject o : finished) {
            if (o == null || !"done".equals(o.optString("status", ""))) continue;
            File f = downloadedFileOf(o.optString("filename", ""));
            if (f == null || !f.isFile() || f.length() <= 0) continue;
            if (GalleryExporter.mimeOf(f.getName()) == null) continue;
            out.add(o);
        }
        return out;
    }

    /** 任务指纹：重试后重新生成的文件大小会变，需要重新同步一份。 */
    private String galleryKey(JSONObject o, File f) {
        return o.optString("taskId", "") + "|" + f.getName() + "|" + f.length();
    }

    private void showGalleryBacklogDialog(List<JSONObject> backlog, long totalBytes) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this)
                .setTitle("同步到系统相册")
                .setMessage("检测到 " + backlog.size() + " 个之前下载的文件（" + humanSize(totalBytes)
                        + "）。\n\n应用私有目录不会被相册索引，需要复制一份到相册才能直接打开。"
                        + "以后的新下载会自动同步。")
                .setPositiveButton("同步", (d, w) -> queueGalleryExports(backlog, true))
                .setNegativeButton("暂不", null)
                .show();
    }

    /**
     * 把任务排进相册复制队列。manual=true 是用户明确点「同步」，此时即使开关关闭也执行。
     */
    private void queueGalleryExports(List<JSONObject> tasks, boolean manual) {
        if (prefs == null) return;
        if (!manual && !prefs.getBoolean(KEY_GALLERY_EXPORT, true)) return;
        // Android 9 及以下没有分区存储，写公共目录需要存储权限
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            if (!galleryPermRequested) {
                galleryPermRequested = true;
                pendingLegacyGallery = tasks == null ? null : new ArrayList<>(tasks);
                // requestPermissions 必须在主线程发起；这里也可能是队列轮询线程
                ui.post(() -> {
                    if (isFinishing()) return;
                    requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                            REQ_GALLERY_PERM);
                });
            }
            return;
        }
        Set<String> exported = prefs.getStringSet(KEY_GALLERY_EXPORTED, Collections.emptySet());
        Set<String> handled = prefs.getStringSet(KEY_GALLERY_HANDLED, Collections.emptySet());
        int added = 0;
        synchronized (galleryLock) {
            if (tasks != null) {
                for (JSONObject o : tasks) {
                    if (o == null) continue;
                    File f = downloadedFileOf(o.optString("filename", ""));
                    if (f == null || !f.isFile() || f.length() <= 0) continue;
                    if (GalleryExporter.mimeOf(f.getName()) == null) continue;
                    String key = galleryKey(o, f);
                    // 手动「同步」无视等待处理标记；自动同步要尊重用户之前的「暂不」
                    if (!manual && handled.contains(key)) continue;
                    if (exported.contains(key) || galleryQueued.contains(key)) continue;
                    galleryQueued.add(key);
                    galleryQueue.add(new String[]{key, f.getAbsolutePath()});
                    added++;
                }
            }
            if (!galleryQueue.isEmpty() && galleryWorker == null) {
                startGalleryWorkerLocked();
            }
        }
        if (manual && added == 0) {
            Toast.makeText(this, "没有需要同步的已完成文件", Toast.LENGTH_SHORT).show();
        }
    }

    private void startGalleryWorkerLocked() {
        galleryWorker = new Thread(() -> {
            int ok = 0, fail = 0;
            String lastError = "";
            while (true) {
                String[] item;
                synchronized (galleryLock) {
                    item = galleryQueue.poll();
                    if (item == null) {
                        galleryWorker = null;
                        break;
                    }
                }
                File f = new File(item[1]);
                boolean success = false;
                for (int attempt = 0; attempt < 2 && !success; attempt++) {
                    try {
                        GalleryExporter.export(getApplicationContext(), f);
                        success = true;
                    } catch (Throwable t) {
                        lastError = t.getMessage() == null ? "" : t.getMessage();
                        if (attempt == 0) {
                            try {
                                Thread.sleep(800);
                            } catch (InterruptedException ignored) {
                                break;
                            }
                        }
                    }
                }
                if (success) {
                    markGalleryExported(item[0]);
                    ok++;
                } else {
                    fail++;
                }
                galleryQueued.remove(item[0]);
            }
            final int okCount = ok, failCount = fail;
            final String error = lastError;
            if (okCount == 0 && failCount == 0) return;
            ui.post(() -> {
                if (isFinishing()) return;
                if (failCount == 0) {
                    Toast.makeText(this, "已同步 " + okCount + " 个文件到系统相册", Toast.LENGTH_SHORT).show();
                } else if (okCount == 0) {
                    Toast.makeText(this, "同步相册失败：" + (error.isEmpty() ? "请检查存储空间" : error),
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "已同步 " + okCount + " 个，另有 " + failCount + " 个失败",
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "gallery-export");
        galleryWorker.start();
    }

    private void markGalleryExported(String key) {
        if (prefs == null) return;
        synchronized (galleryLock) {
            Set<String> done = new HashSet<>(
                    prefs.getStringSet(KEY_GALLERY_EXPORTED, Collections.emptySet()));
            done.add(key);
            Set<String> handled = new HashSet<>(
                    prefs.getStringSet(KEY_GALLERY_HANDLED, Collections.emptySet()));
            handled.remove(key);
            prefs.edit()
                    .putStringSet(KEY_GALLERY_EXPORTED, done)
                    .putStringSet(KEY_GALLERY_HANDLED, handled)
                    .apply();
        }
    }

    /** 旧任务在用户选择「暂不」后保持不自动同步；手动点同步时会无视这个标记。 */
    private void markGalleryHandled(List<JSONObject> tasks) {
        if (prefs == null || tasks == null || tasks.isEmpty()) return;
        synchronized (galleryLock) {
            Set<String> handled = new HashSet<>(
                    prefs.getStringSet(KEY_GALLERY_HANDLED, Collections.emptySet()));
            for (JSONObject o : tasks) {
                if (o == null) continue;
                File f = downloadedFileOf(o.optString("filename", ""));
                if (f != null && f.isFile()) handled.add(galleryKey(o, f));
            }
            prefs.edit().putStringSet(KEY_GALLERY_HANDLED, handled).apply();
        }
    }

    /** 下载任务的落盘文件：filename 可能是绝对路径，也可能只是下载目录里的文件名 */
    private File downloadedFileOf(String name) {
        if (name == null || name.isEmpty()) return null;
        File f = new File(name);
        if (!f.isAbsolute() && downloadDir != null && !downloadDir.isEmpty()) {
            f = new File(downloadDir, name);
        }
        return f;
    }

    /** 已下载文件被移动 / 删除后，队列条目要变灰而不是自动删记录 */
    private boolean downloadedFileMissing(String name) {
        File f = downloadedFileOf(name);
        return f != null && !f.exists();
    }

    /** 只比较「已完成」任务的 in/out 状态，文件一移动就能触发重绘 */
    private String taskFileSignature() {
        StringBuilder sb = new StringBuilder();
        for (JSONObject o : finishedTasks) {
            sb.append(downloadedFileMissing(o.optString("filename", "")) ? '0' : '1');
        }
        return sb.toString();
    }

    /** 解析页格式行的下载状态签名；任务状态一变就重绘按钮。 */
    private String formatTaskSignature() {
        StringBuilder sb = new StringBuilder();
        for (JSONObject o : activeTasks) {
            sb.append(o.optString("url", "")).append('|')
                    .append(o.optString("formatId", "")).append('|')
                    .append(o.optString("status", "")).append('|')
                    .append(o.optInt("progress", 0)).append('|')
                    .append(o.optString("taskId", "")).append(';');
        }
        for (JSONObject o : finishedTasks) {
            sb.append(o.optString("url", "")).append('|')
                    .append(o.optString("formatId", "")).append('|')
                    .append(o.optString("status", "")).append('|')
                    .append(downloadedFileMissing(o.optString("filename", "")) ? '0' : '1')
                    .append(';');
        }
        return sb.toString();
    }

    private void renderTasks(List<JSONObject> active, List<JSONObject> finished) {
        activeTasks = active;
        finishedTasks = finished;
        // 只换数据，不换 Adapter：ViewHolder 保留下来，已加载的缩略图不会被重置
        if (downloadingAdapter != null && syncList(downloadingAdapter.data, active)) {
            downloadingAdapter.notifyDataSetChanged();
        }
        if (finishedAdapter != null && syncList(finishedAdapter.data, finished)) {
            finishedAdapter.notifyDataSetChanged();
        }
        // 解析页的下载图标跟随任务状态（下载中 / 已完成）切换；
        // 只有状态签名变化才重绘格式列表，避免每 2 秒轮询都把列表闪一下。
        String formatSig = formatTaskSignature();
        if (!formatSig.equals(lastFormatTaskSig)) {
            lastFormatTaskSig = formatSig;
            if (formatAdapter != null && !formatAdapter.data.isEmpty()) {
                formatAdapter.notifyDataSetChanged();
            }
        }
        boolean empty = active.isEmpty() && finished.isEmpty();
        boolean hasActive = !active.isEmpty();
        boolean hasFinished = !finished.isEmpty();
        queueEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        queueActiveTitle.setVisibility(hasActive ? View.VISIBLE : View.GONE);
        downloadingList.setVisibility(hasActive ? View.VISIBLE : View.GONE);
        queueDoneTitle.setVisibility(hasFinished ? View.VISIBLE : View.GONE);
        taskList.setVisibility(hasFinished ? View.VISIBLE : View.GONE);
        dlCount.setText(empty ? "" : active.size() + " 下载中 · " + finished.size() + " 已完成");
        if (dlClear != null) dlClear.setVisibility(hasFinished ? View.VISIBLE : View.GONE);
        refreshQueueHeader();
        queueSummary.setText(empty ? "›" : active.size() + " 下载中 / " + finished.size() + " 已完成 ›");

        if (selectionOwner != PAGE_HOME) {
            Set<String> alive = new HashSet<>();
            for (JSONObject o : active) alive.add(o.optString("taskId", ""));
            for (JSONObject o : finished) alive.add(o.optString("taskId", ""));
            selectedIds.retainAll(alive);
            updateSelectionBar();
        }
    }

    private void togglePause(String tid, String status) {
        final boolean resume = "paused".equals(status);
        new Thread(() -> {
            try {
                py.getModule("vsp").callAttr(resume ? "resume_task" : "pause_task", tid);
                lastTasksJson = "";
                refreshTasks();
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "操作失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void retryTask(String tid) {
        new Thread(() -> {
            try {
                py.getModule("vsp").callAttr("retry_task", tid);
                lastTasksJson = "";
                refreshTasks();
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "重试失败: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    /** 清空已完成/失败记录，只移除队列条目，下载目录里的文件保持不动。 */
    private void confirmClearFinished() {
        int count = finishedTasks.size();
        if (count == 0) {
            Toast.makeText(this, "没有可清空的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        dialogBuilder()
                .setTitle("清空已完成记录")
                .setMessage("将移除 " + count + " 条队列记录，已下载的文件会保留。")
                .setPositiveButton("清空", (d, w) -> new Thread(() -> {
                    try {
                        py.getModule("vsp").callAttr("clear_finished");
                        lastTasksJson = "";
                        refreshTasks();
                        ui.post(() -> Toast.makeText(this, "已清空 " + count + " 条记录",
                                Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        ui.post(() -> Toast.makeText(this, "清空失败: " + friendlyError(e),
                                Toast.LENGTH_SHORT).show());
                    }
                }, "vsp-clear-finished").start())
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------------- 多选 ----------------

    private void enterSelection(int owner, String firstId) {
        selectionMode = true;
        selectionOwner = owner;
        selectedIds.clear();
        selectedIds.add(firstId);
        updateSelectionBar();
        notifyAdapters();
    }

    private void exitSelection() {
        selectionMode = false;
        selectionOwner = -1;
        selectedIds.clear();
        selectionBar.setVisibility(View.GONE);
        refreshFilesHeader();
        refreshQueueHeader();
        notifyAdapters();
    }

    private void toggleSelect(String id) {
        if (selectedIds.contains(id)) selectedIds.remove(id);
        else selectedIds.add(id);
        updateSelectionBar();
        notifyAdapters();
    }

    private void updateSelectionBar() {
        if (!selectionMode) {
            selectionBar.setVisibility(View.GONE);
            refreshFilesHeader();
            refreshQueueHeader();
            return;
        }
        selectionBar.setVisibility(View.VISIBLE);
        selCount.setText("已选择 " + selectedIds.size() + " 项");
        TextView action = findViewById(R.id.sel_delete);
        boolean batchDownload = selectionOwner == PAGE_HOME;
        action.setText(batchDownload ? "下载" : "删除");
        action.setTextColor(batchDownload ? P.accentInk : P.danger);
        // 文件页的「全选」挪到右上角替换「管理」；下载队列也照此处理，
        // 底部只留删除/取消，不再占一个「全选」位置。
        boolean queueSelecting = selectionOwner == SEL_ACTIVE || selectionOwner == SEL_FINISHED;
        View selectAllButton = findViewById(R.id.sel_all);
        if (selectAllButton != null)
            selectAllButton.setVisibility(selectionOwner == PAGE_FILES || queueSelecting
                    ? View.GONE : View.VISIBLE);
        refreshFilesHeader();
        refreshQueueHeader();
    }

    /** 下载队列右上角：多选时显示「全选」，并把清空记录让位。 */
    private void refreshQueueHeader() {
        if (dlSelectAll == null) return;
        boolean selecting = selectionMode
                && (selectionOwner == SEL_ACTIVE || selectionOwner == SEL_FINISHED);
        dlSelectAll.setVisibility(selecting ? View.VISIBLE : View.GONE);
        // 多选时把右上角的统计文字让出来，只保留「全选」；和下载文件页一致。
        if (dlCount != null) dlCount.setVisibility(selecting ? View.GONE : View.VISIBLE);
        if (dlClear != null) {
            dlClear.setVisibility(!selecting && finishedTasks != null
                    && !finishedTasks.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /** 文件页右上角在「管理 / 全选」之间切换；多选时不再显示文件总数。 */
    private void refreshFilesHeader() {
        if (filesManage == null) return;
        boolean selecting = selectionMode && selectionOwner == PAGE_FILES;
        filesManage.setText(selecting ? "全选" : "管理");
        filesManage.setContentDescription(selecting ? "全选文件" : "管理下载文件");
        if (filesTotal != null)
            filesTotal.setVisibility(selecting ? View.GONE : View.VISIBLE);
    }

    /** 主页格式用「位置」当选择键：图集每张图的 formatId 以前都叫 thumb，按 id 去重会全选 / 只选一张。 */
    private static String formatKey(int index) {
        return "#" + index;
    }

    private void selectAll() {
        if (selectionOwner == PAGE_HOME) {
            for (int i = 0; i < currentFormats.size(); i++) selectedIds.add(formatKey(i));
        } else if (selectionOwner == PAGE_FILES) {
            if (fileAdapter != null) {
                for (File f : fileAdapter.data) selectedIds.add(f.getAbsolutePath());
            }
        } else {
            List<JSONObject> list = selectionOwner == SEL_ACTIVE ? activeTasks : finishedTasks;
            for (JSONObject o : list) selectedIds.add(o.optString("taskId", ""));
        }
        updateSelectionBar();
        notifyAdapters();
    }

    private void confirmSelected() {
        if (selectionOwner == PAGE_FILES) deleteSelectedFiles();
        else if (selectionOwner == PAGE_HOME) downloadSelected();
        else deleteSelected();
    }

    /** 下载文件页的多选删除：路径即选择键，与 FileAdapter 展示顺序无关。 */
    private void deleteSelectedFiles() {
        if (selectedIds.isEmpty()) {
            Toast.makeText(this, "请先选择文件", Toast.LENGTH_SHORT).show();
            return;
        }
        final Set<String> ids = new HashSet<>(selectedIds);
        List<File> picked = new ArrayList<>();
        if (fileAdapter != null) {
            for (File f : new ArrayList<>(fileAdapter.data)) {
                if (ids.contains(f.getAbsolutePath())) picked.add(f);
            }
        }
        exitSelection();
        if (!picked.isEmpty()) confirmDeleteFiles(picked);
    }

    private void downloadSelected() {
        if (selectedIds.isEmpty()) {
            Toast.makeText(this, "请先选择条目", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> ids = new ArrayList<>(selectedIds);
        List<JSONObject> picked = new ArrayList<>();
        for (int i = 0; i < currentFormats.size(); i++) {
            if (ids.contains(formatKey(i))) picked.add(currentFormats.get(i));
        }
        exitSelection();
        if (picked.isEmpty()) return;
        final List<JSONObject> items = picked;
        final String pageUrl = currentUrl;
        final String thumb = currentThumb;
        final String baseTitle = resultTitle.getText().toString();
        final boolean imagesTab = "images".equals(currentTab);
        final JSONObject data = parsedData;
        // 曾经每个条目各起一个线程，选几十张图会同时连源站、刷一串 Toast；
        // 和「保存全部图片」一样统一丢到一个后台线程按顺序入队。
        new Thread(() -> {
            int added = 0, dup = 0, failed = 0;
            String firstError = "";
            for (JSONObject o : items) {
                String q = o.optString("quality", "").trim();
                String title = imagesTab && !q.isEmpty() && !"封面".equals(q)
                        ? baseTitle + " " + q : baseTitle;
                try {
                    if (enqueueDownload(pageUrl, title, thumb, o, data)) added++;
                    else dup++;
                } catch (Exception e) {
                    failed++;
                    if (firstError.isEmpty()) firstError = friendlyError(e);
                }
            }
            final int n = added, skipped = dup, bad = failed;
            final String why = firstError;
            ui.post(() -> {
                lastTasksJson = "";
                refreshTasks();
                Toast.makeText(this, "已加入 " + n + " 个任务"
                                + (skipped > 0 ? "，" + skipped + " 个已在队列" : "")
                                + (bad > 0 ? "，" + bad + " 个失败" : "")
                                + " · 我的 → 下载队列",
                        Toast.LENGTH_SHORT).show();
                if (bad > 0) {
                    errorText.setText("部分条目加入失败：" + why);
                    errorText.setVisibility(View.VISIBLE);
                }
            });
        }, "vsp-selected-dl").start();
    }

    private void deleteSelected() {
        if (selectedIds.isEmpty()) {
            Toast.makeText(this, "请先选择任务", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> ids = new ArrayList<>(selectedIds);
        dialogBuilder()
                .setTitle("删除所选任务")
                .setMessage("将删除 " + ids.size() + " 个任务及其已下载文件，确定吗？")
                .setPositiveButton("删除", (d, w) -> {
                    exitSelection();
                    new Thread(() -> {
                        for (String id : ids) {
                            try {
                                py.getModule("vsp").callAttr("delete_task", id);
                            } catch (Exception ignored) {
                            }
                        }
                        lastTasksJson = "";
                        refreshTasks();
                        ui.post(() -> Toast.makeText(this, "已删除 " + ids.size() + " 个任务",
                                Toast.LENGTH_SHORT).show());
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 原地同步 Adapter 的列表；内容没变就不刷新，切页时避免整屏重绑 */
    private static <T> boolean syncList(List<T> target, List<T> source) {
        if (target == source || target.equals(source)) return false;
        target.clear();
        target.addAll(source);
        return true;
    }

    private void notifyAdapters() {
        safeNotify(formatList);
        safeNotify(taskList);
        safeNotify(downloadingList);
        safeNotify(filesList);
    }

    private void safeNotify(RecyclerView rv) {
        if (rv == null) return;
        RecyclerView.Adapter a = rv.getAdapter();
        if (a != null) a.notifyDataSetChanged();
    }

    // ---------------- Adapter ----------------

    /** 把 ffmpeg 编码名收成用户看得懂的短标签 */
    private static String codecLabel(String codec) {
        String c = codec == null ? "" : codec.trim().toLowerCase(Locale.ROOT);
        if (c.isEmpty() || "none".equals(c) || "null".equals(c)) return "";
        if (c.startsWith("avc") || c.startsWith("h264")) return "H.264";
        if (c.startsWith("hev") || c.startsWith("h265")) return "H.265";
        if (c.startsWith("av01")) return "AV1";
        if (c.startsWith("vp09") || c.startsWith("vp9")) return "VP9";
        if (c.startsWith("mp4a") || c.startsWith("aac")) return "AAC";
        if (c.startsWith("opus")) return "Opus";
        return c.split("\\.")[0];
    }

    class FormatAdapter extends RecyclerView.Adapter<FormatAdapter.VH> {
        final List<JSONObject> data;

        FormatAdapter(List<JSONObject> d) {
            data = d;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(getLayoutInflater().inflate(R.layout.item_format, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            JSONObject f = data.get(i);
            final String fid = f.optString("formatId", "");
            String quality = f.optString("quality", "").trim();
            if (quality.isEmpty() || "null".equalsIgnoreCase(quality)) {
                // 直链格式的 formatId 是一整条 URL，不能拿来当标题
                String fidText = f.optString("formatId", "");
                quality = fidText.startsWith("url:") || fidText.startsWith("http") ? "" : fidText.trim();
            }
            h.quality.setText(quality.isEmpty() ? "未知格式" : quality);
            h.badge.setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            h.icon.setImageResource("videos".equals(currentTab) ? R.drawable.ic_video
                    : "audios".equals(currentTab) ? R.drawable.ic_audio : R.drawable.ic_image);

            // 实际分辨率、帧率、码率比一句「720p」更能说明这一条到底是什么，
            // 同一清晰度有多条线路时也能看出差异。
            StringBuilder meta = new StringBuilder();
            int width = f.optInt("width", 0);
            int height = f.optInt("height", 0);
            if (width > 0 && height > 0) meta.append(width).append("×").append(height);
            else if (height > 0) meta.append(height).append("P");
            else {
                String ext = f.optString("ext", "").trim();
                if (!ext.isEmpty()) meta.append(ext.toUpperCase(Locale.ROOT));
            }
            double fps = f.optDouble("fps", 0);
            if (fps > 1) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(Math.round(fps)).append("fps");
            }
            double bitrate = f.optDouble("bitrate", 0);
            if (bitrate > 0) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(Math.round(bitrate)).append(" kbps");
            }
            String vcodec = codecLabel(f.optString("vcodec", ""));
            String acodec = codecLabel(f.optString("acodec", ""));
            if (!vcodec.isEmpty() || !acodec.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(vcodec);
                if (!vcodec.isEmpty() && !acodec.isEmpty()) meta.append("/");
                meta.append(acodec);
            }
            if (f.optBoolean("needsMerge", false)) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append("下载时自动补音轨");
            }
            h.meta.setText(meta.toString());
            h.meta.setVisibility(meta.length() == 0 ? View.GONE : View.VISIBLE);

            String size = f.optString("size", "").trim();
            if (size.isEmpty() || "-".equals(size)) size = "大小未知";
            h.size.setText(size);

            boolean choosing = selectionMode && selectionOwner == PAGE_HOME;
            h.check.setVisibility(choosing ? View.VISIBLE : View.GONE);
            final String key = formatKey(i);
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(choosing && selectedIds.contains(key));
            h.check.setOnCheckedChangeListener((b, checked) -> {
                if (checked) selectedIds.add(key);
                else selectedIds.remove(key);
                updateSelectionBar();
            });

            // 同一个 formatId 的下载任务：下载中显示进度环，暂停时环里换成播放三角；
            // 完成后仍用下载图标，不再用刷新图标。
            final JSONObject matchingTask = formatTask(f);
            final String taskStatus = matchingTask == null ? "" : matchingTask.optString("status", "");
            final String taskId = matchingTask == null ? "" : matchingTask.optString("taskId", "");
            final boolean paused = "paused".equals(taskStatus);
            final boolean downloading = isFormatDownloading(matchingTask);
            final boolean downloaded = isFormatDownloaded(matchingTask);
            if (downloading) {
                int pct = (int) Math.round(matchingTask.optDouble("progress", 0));
                h.downloadProgress.setProgress(pct);
            }
            h.downloadProgress.setPaused(paused);
            h.downloadProgress.setVisibility(downloading ? View.VISIBLE : View.GONE);
            h.downloadProgress.setClickable(downloading);
            h.downloadProgress.setFocusable(downloading);
            h.downloadProgress.setOnClickListener(downloading
                    ? v -> togglePause(taskId, taskStatus) : null);
            h.downloadProgress.setContentDescription(paused ? "继续下载" : "暂停下载");
            h.btnDownload.setEnabled(!downloading || paused);
            if (downloading) {
                h.btnDownload.setImageDrawable(null);
                h.btnDownload.setContentDescription(paused ? "已暂停" : "正在下载");
            } else {
                h.btnDownload.setImageResource(R.drawable.ic_download);
                h.btnDownload.setContentDescription(downloaded ? "重新下载" : "下载");
            }

            boolean desktopOnline = lan != null && lan.hasConnectedDesktop();
            h.btnEnqueue.setVisibility(desktopOnline && !choosing ? View.VISIBLE : View.GONE);
            h.btnEnqueue.setOnClickListener(v -> sendFormatToDesktop(f));

            h.btnDownload.setOnClickListener(v -> {
                if (choosing) toggleSelect(key);
                else if (isFormatDownloading(formatTask(f))) {
                    JSONObject t = formatTask(f);
                    String st = t == null ? "" : t.optString("status", "");
                    if ("paused".equals(st)) togglePause(t.optString("taskId", ""), st);
                    else Toast.makeText(MainActivity.this, "正在下载，点进度环可暂停",
                            Toast.LENGTH_SHORT).show();
                } else {
                    startDownload(f, false);
                }
            });
            h.itemView.setOnClickListener(v -> {
                if (choosing) toggleSelect(key);
                else doPreview(f);
            });
            h.itemView.setOnLongClickListener(v -> {
                enterSelection(PAGE_HOME, key);
                return true;
            });
            applyThemeToTree(h.itemView);
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        /** 当前格式对应的任务：优先下载中的任务，避免旧完成记录盖住新任务。 */
        private JSONObject formatTask(JSONObject f) {
            String formatId = f.optString("formatId", "");
            if (formatId.isEmpty()) return null;
            for (JSONObject t : activeTasks) {
                if (sameFormatTask(t, formatId)) return t;
            }
            for (JSONObject t : finishedTasks) {
                if (sameFormatTask(t, formatId)) return t;
            }
            return null;
        }

        private boolean sameFormatTask(JSONObject t, String formatId) {
            if (currentUrl == null || !currentUrl.equals(t.optString("url", ""))) return false;
            String taskFormat = t.optString("formatId", "");
            if (formatId.equals(taskFormat)) return true;
            // 下载重试会换 CDN 域名，formatId 的 host 会变但路径相同；按路径兜底，进度才接得上。
            return sameFormatPath(formatId, taskFormat);
        }

        private boolean sameFormatPath(String a, String b) {
            String pa = formatPathOf(a);
            String pb = formatPathOf(b);
            return !pa.isEmpty() && pa.equals(pb);
        }

        private String formatPathOf(String formatId) {
            if (formatId == null) return "";
            int colon = formatId.indexOf(':');
            String raw = colon >= 0 ? formatId.substring(colon + 1) : formatId;
            try {
                String path = java.net.URI.create(raw).getPath();
                return path == null ? "" : path;
            } catch (Throwable ignored) {
                int q = raw.indexOf('?');
                return q >= 0 ? raw.substring(0, q) : raw;
            }
        }

        private boolean isFormatDownloading(JSONObject t) {
            if (t == null) return false;
            String status = t.optString("status", "");
            return "running".equals(status) || "paused".equals(status);
        }

        private boolean isFormatDownloaded(JSONObject t) {
            if (t == null) return false;
            // 只要这个格式曾经下载成功，按钮就显示「重新下载」的下载图标。
            // 文件被移动或删除时也保留下载图标，用户可以直接再下一份。
            return "done".equals(t.optString("status", ""));
        }

        class VH extends RecyclerView.ViewHolder {
            TextView quality, meta, size, badge;
            ImageView icon, btnDownload, btnEnqueue;
            DownloadProgressView downloadProgress;
            CheckBox check;

            VH(View v) {
                super(v);
                quality = v.findViewById(R.id.f_quality);
                meta = v.findViewById(R.id.f_meta);
                size = v.findViewById(R.id.f_size);
                badge = v.findViewById(R.id.f_badge);
                icon = v.findViewById(R.id.f_icon);
                btnDownload = v.findViewById(R.id.btn_download);
                btnEnqueue = v.findViewById(R.id.btn_desktop_enqueue);
                downloadProgress = v.findViewById(R.id.f_download_progress);
                check = v.findViewById(R.id.f_check);
            }
        }
    }

    class TaskAdapter extends RecyclerView.Adapter<TaskAdapter.VH> {
        final List<JSONObject> data;
        final boolean activeMode;

        TaskAdapter(List<JSONObject> d, boolean active) {
            data = d;
            activeMode = active;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(getLayoutInflater().inflate(R.layout.item_task, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            JSONObject t = data.get(i);
            final String tid = t.optString("taskId", "");
            final String status = t.optString("status", "running");
            final String fn = t.optString("filename", "");
            int pct = (int) t.optDouble("progress", 0);
            // 文件被移走后整条置灰，不自动删记录、也不自动重新扫描
            final boolean fileMissing = !activeMode && "done".equals(status)
                    && downloadedFileMissing(fn);
            h.itemView.setAlpha(fileMissing ? 0.45f : 1f);

            h.title.setText(t.optString("title", ""));
            loadThumb(h.thumb, t.optString("thumb", ""));
            String postNotes = t.optString("postNotes", "");
            String postError = t.optString("postError", "");
            String postText = "";
            if (!postError.isEmpty()) postText = "后处理失败：" + postError;
            else if (!postNotes.isEmpty()) postText = "后处理：" + postNotes;
            if (postText.isEmpty()) {
                h.post.setVisibility(View.GONE);
            } else {
                h.post.setText(postText);
                h.post.setVisibility(View.VISIBLE);
            }

            int myOwner = activeMode ? SEL_ACTIVE : SEL_FINISHED;
            boolean choosing = selectionMode && selectionOwner == myOwner;
            h.check.setVisibility(choosing ? View.VISIBLE : View.GONE);
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(choosing && selectedIds.contains(tid));
            h.check.setOnCheckedChangeListener((b, checked) -> {
                if (checked) selectedIds.add(tid);
                else selectedIds.remove(tid);
                updateSelectionBar();
            });

            if (activeMode) {
                long total = t.optLong("total", 0L);
                long done = t.optLong("downloaded", 0L);
                String speed = t.optString("speed", "");
                boolean paused = "paused".equals(status);
                boolean failed = "error".equals(status);
                // 速度字段有时被当成阶段提示用（「合并音视频…」「已暂停」），这类不算速度
                boolean realSpeed = speed.endsWith("/s");
                if (failed) {
                    String err = t.optString("error", "");
                    h.status.setText(err.isEmpty() ? "下载失败" : "下载失败：" + err);
                } else if (paused) {
                    h.status.setText("已暂停 · " + pct + "%");
                } else {
                    h.status.setText(!speed.isEmpty() && !realSpeed ? speed : "下载中 · " + pct + "%");
                }
                // 进度条右边紧跟「已下载 / 总大小 · 速度」，进度与速度在同一行
                // 进度条右边是「已下载 / 总大小」，速度再单独占一格贴在它右边
                String sizeLine;
                if (total > 0) sizeLine = humanSize(done) + "/" + humanSize(total);
                else if (done > 0) sizeLine = humanSize(done);
                else sizeLine = "连接中…";
                h.size.setText(sizeLine);
                h.size.setVisibility(View.VISIBLE);
                if (realSpeed && !failed) {
                    h.speed.setText(speed);
                    h.speed.setVisibility(View.VISIBLE);
                } else {
                    h.speed.setVisibility(View.GONE);
                }
                h.progress.setVisibility(View.VISIBLE);
                h.progress.setProgress(pct);
                h.open.setVisibility(View.GONE);
                h.pause.setVisibility(View.VISIBLE);
                h.pause.setText(failed ? "重试" : paused ? "继续" : "暂停");
                h.pause.setOnClickListener(v -> {
                    if (choosing) toggleSelect(tid);
                    else if (failed) retryTask(tid);
                    else togglePause(tid, status);
                });
            } else {
                String err = t.optString("error", "");
                h.status.setText(fileMissing ? "文件已移走 · 无法打开"
                        : "done".equals(status) ? "完成"
                        : "已取消".equals(err) ? "已取消" : "失败");
                h.size.setVisibility(View.GONE);
                h.speed.setVisibility(View.GONE);
                h.progress.setVisibility(View.GONE);
                boolean canOpen = !fileMissing && "done".equals(status)
                        && (isPlayable(fn) || isImageFile(fn));
                h.open.setVisibility(canOpen ? View.VISIBLE : View.GONE);
                h.open.setOnClickListener(v -> {
                    if (!choosing) openLocal(t);
                });
                h.pause.setVisibility(View.GONE);
            }

            h.itemView.setOnClickListener(v -> {
                if (choosing) toggleSelect(tid);
                else if (fileMissing) Toast.makeText(MainActivity.this, "文件已移走，已标记为失效", Toast.LENGTH_SHORT).show();
                else if (!activeMode && "done".equals(status)
                        && (isPlayable(fn) || isImageFile(fn))) openLocal(t);
            });
            h.itemView.setOnLongClickListener(v -> {
                enterSelection(activeMode ? SEL_ACTIVE : SEL_FINISHED, tid);
                return true;
            });
            applyThemeToTree(h.itemView);
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView title, status, open, size, speed, pause, post;
            ImageView thumb;
            CheckBox check;
            ProgressBar progress;

            VH(View v) {
                super(v);
                title = v.findViewById(R.id.t_title);
                status = v.findViewById(R.id.t_status);
                post = v.findViewById(R.id.t_post);
                size = v.findViewById(R.id.t_size);
                speed = v.findViewById(R.id.t_speed);
                thumb = v.findViewById(R.id.t_thumb);
                check = v.findViewById(R.id.t_check);
                progress = v.findViewById(R.id.t_progress);
                open = v.findViewById(R.id.t_open);
                pause = v.findViewById(R.id.t_pause);
            }
        }
    }

    /** 本地媒体网格：三列，视频/图片显示缩略图，音频显示封面、标题与标签；可按文件夹/专辑/艺术家分组 */
    class MediaAdapter extends RecyclerView.Adapter<MediaAdapter.VH> {
        final List<MediaItem> data;
        final boolean videoPage;
        final List<LocalRow> rows = new ArrayList<>();
        int groupMode = LOCAL_GROUP_NONE;
        static final int TYPE_HEADER = 0;
        static final int TYPE_MEDIA = 1;

        static class LocalRow {
            final boolean header;
            final String title;
            final MediaItem item;

            LocalRow(String title) {
                this.header = true;
                this.title = title == null ? "" : title;
                this.item = null;
            }

            LocalRow(MediaItem item) {
                this.header = false;
                this.title = "";
                this.item = item;
            }
        }

        MediaAdapter(List<MediaItem> d, boolean videoPage) {
            data = d;
            this.videoPage = videoPage;
        }

        int getGroupMode() {
            return groupMode;
        }

        void setGroupMode(int mode) {
            groupMode = mode >= LOCAL_GROUP_NONE && mode <= LOCAL_GROUP_ARTIST
                    ? mode : LOCAL_GROUP_NONE;
        }

        boolean isHeaderPosition(int position) {
            return position >= 0 && position < rows.size() && rows.get(position).header;
        }

        void rebuildRows() {
            rows.clear();
            if (videoPage || groupMode == LOCAL_GROUP_NONE || data.isEmpty()) {
                for (MediaItem m : data) rows.add(new LocalRow(m));
                return;
            }
            // LinkedHashMap 保留分组首次出现顺序，组内沿用当前排序
            java.util.LinkedHashMap<String, List<MediaItem>> groups = new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String, String> titles = new java.util.LinkedHashMap<>();
            for (MediaItem m : data) {
                String key;
                String title;
                if (m.type == TYPE_AUDIO) {
                    if (groupMode == LOCAL_GROUP_FOLDER) {
                        String f = m.folder == null ? "" : m.folder.trim();
                        key = "f:" + f;
                        title = folderLabel(f);
                    } else if (groupMode == LOCAL_GROUP_ALBUM) {
                        String al = m.album == null ? "" : m.album.trim();
                        key = "al:" + al;
                        title = al.isEmpty() ? "未知专辑" : al;
                    } else {
                        String ar = m.artist == null ? "" : m.artist.trim();
                        key = "ar:" + ar;
                        title = ar.isEmpty() ? "未知艺术家" : ar;
                    }
                } else if (groupMode == LOCAL_GROUP_FOLDER) {
                    String f = m.folder == null ? "" : m.folder.trim();
                    key = "f:" + f;
                    title = folderLabel(f);
                } else {
                    key = m.type == TYPE_VIDEO ? "kind:v" : "kind:i";
                    title = m.type == TYPE_VIDEO ? "视频" : "图片";
                }
                List<MediaItem> bucket = groups.get(key);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    groups.put(key, bucket);
                    titles.put(key, title);
                }
                bucket.add(m);
            }
            for (java.util.Map.Entry<String, List<MediaItem>> e : groups.entrySet()) {
                List<MediaItem> bucket = e.getValue();
                rows.add(new LocalRow(titles.get(e.getKey()) + "  ·  " + bucket.size()));
                for (MediaItem m : bucket) rows.add(new LocalRow(m));
            }
        }

        @Override
        public int getItemViewType(int position) {
            return position >= 0 && position < rows.size() && rows.get(position).header
                    ? TYPE_HEADER : TYPE_MEDIA;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int viewType) {
            if (viewType == TYPE_HEADER) {
                TextView tv = new TextView(MainActivity.this);
                tv.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                tv.setPadding(dp(6), dp(10), dp(6), dp(6));
                tv.setTextSize(13);
                tv.setTypeface(null, android.graphics.Typeface.BOLD);
                tv.setTextColor(P.text);
                return new VH(tv);
            }
            return new VH(getLayoutInflater().inflate(
                    videoPage ? R.layout.item_video : R.layout.item_local, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            if (i < 0 || i >= rows.size()) return;
            LocalRow row = rows.get(i);
            if (row.header) {
                TextView tv = (TextView) h.itemView;
                tv.setText(row.title);
                tv.setTextColor(P.text);
                return;
            }
            final MediaItem m = row.item;
            final boolean missing = m.source != null && !m.source.startsWith("content://")
                    && !new File(m.source).exists();
            h.itemView.setAlpha(missing ? 0.45f : 1f);
            // 视频/图片保持纯封面卡片；音频额外展示标签标题与「艺术家 · 专辑」
            if (h.name != null) {
                if (m.type == TYPE_AUDIO) {
                    h.name.setText(m.displayTitle());
                    h.name.setVisibility(View.VISIBLE);
                } else {
                    h.name.setVisibility(View.GONE);
                }
            }
            if (h.meta != null) {
                if (m.type == TYPE_AUDIO) {
                    String meta = m.metaLine();
                    h.meta.setText(meta);
                    h.meta.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);
                } else {
                    h.meta.setText("");
                    h.meta.setVisibility(View.GONE);
                }
            }
            if (h.dur != null) {
                if (m.duration > 0) {
                    h.dur.setText(fmtTime((int) m.duration));
                    h.dur.setVisibility(View.VISIBLE);
                } else {
                    h.dur.setVisibility(View.GONE);
                }
            }
            if (h.type != null) {
                // 照片不摆类型小标（系统相册也没有），视频 / 音频才显示，靠角标一眼区分
                if (m.type == TYPE_VIDEO || m.type == TYPE_AUDIO) {
                    h.type.setImageResource(m.type == TYPE_VIDEO ? R.drawable.ic_video : R.drawable.ic_music);
                    h.type.setVisibility(View.VISIBLE);
                } else {
                    h.type.setVisibility(View.GONE);
                }
            }
            loadMediaThumb(h.thumb, m);
            h.itemView.setOnClickListener(v -> {
                if (missing) Toast.makeText(MainActivity.this, "文件已移走，已标记为失效", Toast.LENGTH_SHORT).show();
                else playLocal(m);
            });
            if (h.extract != null) {
                h.extract.setVisibility(missing ? View.GONE : View.VISIBLE);
                h.extract.setOnClickListener(v -> extractAudioFrom(m));
            }
            h.itemView.setOnLongClickListener(v -> {
                if (videoPage) {
                    showVideoActions(m);
                    return true;
                }
                return false;
            });
            applyThemeToTree(h.itemView);
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView name, meta, dur;
            ImageView thumb, type;
            ImageButton extract;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.l_name);
                meta = v.findViewById(R.id.l_meta);
                thumb = v.findViewById(R.id.l_thumb);
                type = v.findViewById(R.id.l_type);
                dur = v.findViewById(R.id.l_dur);
                extract = v.findViewById(R.id.v_extract);
                // item_video 用的是 v_ 前缀，取不到时按视频卡片再找一次
                if (name == null) name = v.findViewById(R.id.v_name);
                if (meta == null) meta = v.findViewById(R.id.v_meta);
                if (thumb == null) thumb = v.findViewById(R.id.v_thumb);
                if (dur == null) dur = v.findViewById(R.id.v_dur);
            }
        }
    }

    private void showVideoActions(MediaItem m) {
        dialogBuilder()
                .setTitle(m.name)
                .setItems(new CharSequence[]{"播放", "提取配乐"}, (d, which) -> {
                    if (which == 0) playLocal(m);
                    else extractAudioFrom(m);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    class FileAdapter extends RecyclerView.Adapter<FileAdapter.VH> {
        final List<File> data;

        FileAdapter(List<File> d) {
            data = d;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(getLayoutInflater().inflate(R.layout.item_file, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            final File f = data.get(i);
            final String path = f.getAbsolutePath();
            final String n = f.getName();
            h.name.setText(n);
            String time = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                    .format(new java.util.Date(f.lastModified()));
            h.meta.setText(humanSize(f.length()) + " · " + time);
            h.icon.setImageResource(isImageFile(n) ? R.drawable.ic_image
                    : isAudioFile(n) ? R.drawable.ic_music : R.drawable.ic_video);

            final boolean choosing = selectionMode && selectionOwner == PAGE_FILES;
            h.check.setVisibility(choosing ? View.VISIBLE : View.GONE);
            h.check.setButtonTintList(android.content.res.ColorStateList.valueOf(P.accent));
            h.check.setOnCheckedChangeListener(null);
            h.check.setChecked(choosing && selectedIds.contains(path));
            h.check.setOnCheckedChangeListener((b, checked) -> {
                if (checked) selectedIds.add(path);
                else selectedIds.remove(path);
                updateSelectionBar();
            });
            // 单击直接播放；长按进入多选，之后单击勾选，底部操作条统一删除。
            h.itemView.setOnClickListener(v -> {
                if (selectionMode && selectionOwner == PAGE_FILES) toggleSelect(path);
                else playLocal(new MediaItem(path, n, f.length(), f.lastModified()));
            });
            h.itemView.setOnLongClickListener(v -> {
                if (selectionMode && selectionOwner == PAGE_FILES) toggleSelect(path);
                else enterSelection(PAGE_FILES, path);
                return true;
            });
            applyThemeToTree(h.itemView);
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView name, meta;
            ImageView icon;
            CheckBox check;

            VH(View v) {
                super(v);
                name = v.findViewById(R.id.fm_name);
                meta = v.findViewById(R.id.fm_meta);
                icon = v.findViewById(R.id.fm_icon);
                check = v.findViewById(R.id.fm_check);
            }
        }
    }

    class AutoSubAdapter extends RecyclerView.Adapter<AutoSubAdapter.VH> {
        final List<Automation.Sub> data;

        AutoSubAdapter(List<Automation.Sub> d) {
            data = d;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(getLayoutInflater().inflate(R.layout.item_automation_sub, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            final Automation.Sub s = data.get(i);
            h.title.setText(autoSubTitle(s));
            h.meta.setText(autoSubMetaText(s));
            h.url.setText(s.url == null ? "" : s.url);
            h.status.setText(autoSubStatusText(s));
            h.status.setVisibility(h.status.getText().length() == 0 ? View.GONE : View.VISIBLE);
            styleAutoSwitch(h.toggle);
            h.toggle.setEnabled(true);
            h.toggle.setOnCheckedChangeListener(null);
            h.toggle.setChecked(s.enabled);
            h.toggle.setOnCheckedChangeListener((b, checked) -> {
                if (checked == s.enabled) return;
                toggleSubscription(s, checked, h.toggle);
            });
            h.run.setOnClickListener(v -> runSubscriptionNow(s));
            h.edit.setOnClickListener(v -> showSubscriptionDialog(s));
            h.delete.setOnClickListener(v -> confirmRemoveSubscription(s));
            applyThemeToTree(h.itemView);
            h.status.setTextColor("error".equalsIgnoreCase(s.lastStatus) ? P.danger : P.dim);
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView title, meta, url, status, run, edit, delete;
            Switch toggle;

            VH(View v) {
                super(v);
                title = v.findViewById(R.id.as_title);
                meta = v.findViewById(R.id.as_meta);
                url = v.findViewById(R.id.as_url);
                status = v.findViewById(R.id.as_status);
                run = v.findViewById(R.id.as_run);
                edit = v.findViewById(R.id.as_edit);
                delete = v.findViewById(R.id.as_delete);
                toggle = v.findViewById(R.id.as_switch);
            }
        }
    }

    class AutoSchedAdapter extends RecyclerView.Adapter<AutoSchedAdapter.VH> {
        final List<Automation.Sched> data;

        AutoSchedAdapter(List<Automation.Sched> d) {
            data = d;
        }

        @Override
        public VH onCreateViewHolder(ViewGroup p, int t) {
            return new VH(getLayoutInflater().inflate(R.layout.item_automation_sched, p, false));
        }

        @Override
        public void onBindViewHolder(VH h, int i) {
            final Automation.Sched s = data.get(i);
            String st = s.status == null ? "" : s.status.toLowerCase(Locale.ROOT);
            h.title.setText(autoSchedTitle(s));
            h.status.setText(autoSchedStatusLabel(s.status));
            h.meta.setText(autoSchedMetaText(s));
            h.url.setText(s.url == null ? "" : s.url);
            String detail = autoSchedDetail(s);
            h.error.setText(detail);
            h.error.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
            h.delete.setOnClickListener(v -> confirmRemoveSchedule(s));
            applyThemeToTree(h.itemView);
            if ("error".equals(st)) {
                roundBg(h.status, P.errorBg, 7, false);
                h.status.setTextColor(P.errorText);
                h.error.setTextColor(P.danger);
            } else {
                h.status.setTextColor(P.text);
                h.error.setTextColor(P.dim);
            }
        }

        @Override
        public int getItemCount() {
            return data.size();
        }

        class VH extends RecyclerView.ViewHolder {
            TextView title, status, meta, url, error, delete;

            VH(View v) {
                super(v);
                title = v.findViewById(R.id.asc_title);
                status = v.findViewById(R.id.asc_status);
                meta = v.findViewById(R.id.asc_meta);
                url = v.findViewById(R.id.asc_url);
                error = v.findViewById(R.id.asc_error);
                delete = v.findViewById(R.id.asc_delete);
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clampFloat(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    /** 画中画：系统小窗继续播放，离开应用也不打断。 */
    private void enterWatchPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "当前系统不支持画中画", Toast.LENGTH_SHORT).show();
            return;
        }
        if (isFinishing() || isDestroyed() || isInPictureInPictureMode()) return;
        if (playerType != TYPE_VIDEO) {
            Toast.makeText(this, "只有视频可以进入画中画", Toast.LENGTH_SHORT).show();
            return;
        }
        if (playerPanel == null || playerPanel.getVisibility() != View.VISIBLE) return;
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "当前设备不支持画中画", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                    .setAspectRatio(watchPipRatio());
            enterPictureInPictureMode(builder.build());
        } catch (Throwable t) {
            Toast.makeText(this, "进入画中画失败", Toast.LENGTH_SHORT).show();
        }
    }

    /** 小窗比例跟随视频本身；系统限制在 0.42 ~ 2.39 之间。 */
    private Rational watchPipRatio() {
        int w = 0, h = 0;
        try {
            if (exoActive && exoPlayer != null) {
                VideoSize vs = exoPlayer.getVideoSize();
                w = vs.width;
                h = vs.height;
                if (w > 0 && h > 0 && vs.pixelWidthHeightRatio > 0f)
                    w = Math.round(w * vs.pixelWidthHeightRatio);
            }
            if ((w <= 0 || h <= 0) && playerVideo != null) {
                // VideoView 只在 prepared 之后才有宽高，这里仅作兜底。
                w = playerVideo.getWidth();
                h = playerVideo.getHeight();
            }
        } catch (Throwable ignored) {
        }
        if (w <= 0 || h <= 0) return new Rational(16, 9);
        double r = (double) w / h;
        if (r < 0.42) return new Rational(42, 100);
        if (r > 2.39) return new Rational(239, 100);
        return new Rational(w, h);
    }

    private boolean isWatchPlaying() {
        try {
            if (exoActive && exoPlayer != null) return exoPlayer.isPlaying();
            if (currentMp != null) return currentMp.isPlaying();
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 按 Home 时自动缩进画中画；只是切到应用内其他页面不会走这里。 */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (playerPanel == null || playerPanel.getVisibility() != View.VISIBLE) return;
        if (playerType != TYPE_VIDEO || !isWatchPlaying()) return;
        enterWatchPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPip, Configuration config) {
        super.onPictureInPictureModeChanged(isInPip, config);
        if (isInPip) {
            // 小窗里只留画面：控制条、标题栏和手势提示全部收起。
            ui.removeCallbacks(hideOverlay);
            if (playerOverlay != null) playerOverlay.setVisibility(View.GONE);
            if (playerVolumePop != null) playerVolumePop.setVisibility(View.GONE);
            if (playerInlineBar != null) playerInlineBar.setVisibility(View.GONE);
            if (playerGestureHint != null) playerGestureHint.setVisibility(View.GONE);
            setHeaderVisible(false);
            return;
        }
        if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
            setHeaderVisible(true);
            showPlayerOverlay();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从无障碍设置返回后复查一次，让用户立即知道现在是否可以操作屏幕。
        if (lanAwaitingAccessibility) {
            lanAwaitingAccessibility = false;
            Toast.makeText(this, LanAccessibilityService.getInstance() != null
                    ? "无障碍服务已开启，对方现在可以点击和滑动"
                    : "无障碍服务仍未开启，目前只能查看屏幕", Toast.LENGTH_LONG).show();
        }
        checkClipboardLink();
        if (currentPage == PAGE_AUTOMATION) refreshAutomation();
    }

    private String lastClipboardUrl = "";

    /** 回到前台时看一眼剪贴板：只提示，不自动解析，避免误读用户刚复制的隐私内容。 */
    private void checkClipboardLink() {
        if (clipboardHint == null || urlInput == null) return;
        if (!urlInput.getText().toString().trim().isEmpty()) {
            clipboardHint.setVisibility(View.GONE);
            return;
        }
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            android.content.ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            String text = cs == null ? "" : cs.toString();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("https?://[^\\s\\u4e00-\\u9fa5，。！？、；：“”‘’（）【】]+",
                            java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(text);
            if (!m.find()) {
                clipboardHint.setVisibility(View.GONE);
                return;
            }
            final String url = m.group();
            if (url.equals(lastClipboardUrl)) return;
            lastClipboardUrl = url;
            String shown = url.length() > 60 ? url.substring(0, 60) + "…" : url;
            clipboardHint.setText("剪贴板发现链接：" + shown + " · 点击填入");
            clipboardHint.setVisibility(View.VISIBLE);
            clipboardHint.setOnClickListener(v -> {
                urlInput.setText(url);
                urlInput.setSelection(urlInput.length());
                clipboardHint.setVisibility(View.GONE);
            });
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 切后台也可能被直接回收：播放进度先落盘，回来还能接着看
        try {
            if (playerPanel != null && playerPanel.getVisibility() == View.VISIBLE) {
                saveCurrentPlaybackNow();
            }
        } catch (Throwable ignored) {
        }
        // 进程被系统回收时不一定走 onDestroy，切后台先落一份队列快照
        try {
            if (pyReady && py != null) py.getModule("vsp").callAttr("flush_tasks");
        } catch (Throwable ignored) { }
        // 浏览器里正在打开的网页也落一份：用户直接划掉后台进程也能恢复
        try { saveBrowserState(); } catch (Throwable ignored) { }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (pyReady && py != null) py.getModule("vsp").callAttr("flush_tasks");
        } catch (Throwable ignored) { }
        try {
            if (updateDialog != null) updateDialog.dismiss();
        } catch (Throwable ignored) {
        }
        updateDialog = null;
        if (taskPoller != null) taskPoller.shutdownNow();
        if (swipePool != null) swipePool.shutdownNow();
        if (thumbPool != null) thumbPool.shutdownNow();
        stopLanControl(false);
        if (lanControlDialog != null) { try { lanControlDialog.dismiss(); } catch (Throwable ignored) { } lanControlDialog = null; }
        if (lan != null) { try { lan.stop(); } catch (Throwable ignored) { } lan = null; }
        PlaybackService.unbindController(playbackController);
        cancelSleepTimer(false);
        ui.removeCallbacksAndMessages(null);
        stopPlayer();
    }
}
