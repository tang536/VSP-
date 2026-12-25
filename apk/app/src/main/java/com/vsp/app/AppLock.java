package com.vsp.app;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.util.Base64;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 应用锁 / 隐私空间密码与生物识别封装。
 *
 * 密码只保存加盐 PBKDF2 摘要（API 26+ 用 HmacSHA256，旧系统回退 HmacSHA1），
 * 不保存明文；旧版本遗留的无盐隐私 PIN 摘要只用于一次性校验并自动迁移。
 */
final class AppLock {
    private static final String PREF = "vsp_prefs";
    private static final String KEY_PASSWORD = "app_lock_hash";
    private static final String KEY_BIOMETRIC = "app_lock_biometric";
    private static final String KEY_LOCK_TIMEOUT = "app_lock_timeout_sec";
    private static final String KEY_LOCK_SCREEN_OFF = "app_lock_screen_off";
    private static final String KEY_BACKGROUND_AT = "app_lock_background_at";
    private static final String KEY_PRIVACY_APP_LOCK = "privacy_allow_app_lock";
    private static final String PRIVACY_KEY = "privacy_pin_hash";
    private static final String PREFIX = "pbkdf2";
    private static final int ITERATIONS = 120000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final int MAX_FAILURES = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    interface AuthCallback {
        void onSuccess();
        void onFailed(String message);
        void onError(String message);
        default void onRetry(String message) {
            onFailed(message);
        }
    }

    private AppLock() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String algorithm(String variant) {
        if ("sha256".equals(variant)) return "PBKDF2WithHmacSHA256";
        if ("sha1".equals(variant)) return "PBKDF2WithHmacSHA1";
        return null;
    }

    private static String hashSecret(String secret) throws Exception {
        String variant = Build.VERSION.SDK_INT >= 26 ? "sha256" : "sha1";
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] key = derive(secret, salt, ITERATIONS, algorithm(variant));
        return PREFIX + "$" + variant
                + "$" + ITERATIONS
                + "$" + Base64.encodeToString(salt, Base64.NO_WRAP)
                + "$" + Base64.encodeToString(key, Base64.NO_WRAP);
    }

    private static byte[] derive(String secret, byte[] salt, int iterations, String algorithm)
            throws Exception {
        PBEKeySpec spec = new PBEKeySpec(secret.toCharArray(), salt, iterations, KEY_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(algorithm);
            return factory.generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private static boolean verifyStored(String stored, String secret) {
        if (stored == null || stored.isEmpty() || secret == null) return false;
        if (!stored.startsWith(PREFIX + "$")) return false;
        String[] parts = stored.split("\\$");
        if (parts.length != 5) return false;
        String algorithm = algorithm(parts[1]);
        if (algorithm == null) return false;
        try {
            int iterations = Integer.parseInt(parts[2]);
            if (iterations < 1000 || iterations > 2000000) return false;
            byte[] salt = Base64.decode(parts[3], Base64.NO_WRAP);
            byte[] expected = Base64.decode(parts[4], Base64.NO_WRAP);
            byte[] actual = derive(secret, salt, iterations, algorithm);
            return MessageDigest.isEqual(expected, actual);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ---- 应用锁 ----

    static boolean hasPassword(Context ctx) {
        String stored = prefs(ctx).getString(KEY_PASSWORD, "");
        return stored != null && !stored.isEmpty();
    }

    static void setPassword(Context ctx, String password) throws Exception {
        prefs(ctx).edit().putString(KEY_PASSWORD, hashSecret(password)).apply();
    }

    static void clearPassword(Context ctx) {
        prefs(ctx).edit().remove(KEY_PASSWORD).remove(KEY_BIOMETRIC)
                .remove(KEY_BACKGROUND_AT).remove(KEY_PRIVACY_APP_LOCK)
                .remove(throttleKey("app_lock_fail"))
                .remove(throttleKey("app_lock_until")).apply();
    }

    static boolean verifyPassword(Context ctx, String password) {
        return verifyStored(prefs(ctx).getString(KEY_PASSWORD, ""), password);
    }

    // ---- 自动锁定 / 切屏锁定 ------------------------------------------------

    /** 退到后台后自动上锁的延迟秒数：0=立即，支持 30 或 60。 */
    static int lockTimeoutSeconds(Context ctx) {
        int v = prefs(ctx).getInt(KEY_LOCK_TIMEOUT, 0);
        return (v == 30 || v == 60) ? v : 0;
    }

    static void setLockTimeoutSeconds(Context ctx, int seconds) {
        int v = (seconds == 30 || seconds == 60) ? seconds : 0;
        prefs(ctx).edit().putInt(KEY_LOCK_TIMEOUT, v).apply();
    }

    static String lockTimeoutLabel(int seconds) {
        if (seconds == 30) return "30 秒";
        if (seconds == 60) return "1 分钟";
        return "立即";
    }

    static boolean isLockOnScreenOff(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LOCK_SCREEN_OFF, true);
    }

    static void setLockOnScreenOff(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_LOCK_SCREEN_OFF, enabled).apply();
    }

    static void recordBackground(Context ctx, long nowMs) {
        prefs(ctx).edit().putLong(KEY_BACKGROUND_AT, Math.max(0L, nowMs)).apply();
    }

    static long backgroundAt(Context ctx) {
        return prefs(ctx).getLong(KEY_BACKGROUND_AT, 0L);
    }

    static void clearBackground(Context ctx) {
        prefs(ctx).edit().remove(KEY_BACKGROUND_AT).apply();
    }

    /**
     * 纯逻辑：根据退后台时间与延迟判断回到前台时是否应上锁。
     * timeoutSec=0 表示立即；没有后台记录则不在 resume 时额外锁定（冷启动由初始化锁定）。
     */
    static boolean shouldLockOnResume(long backgroundAtMs, int timeoutSec, long nowMs) {
        if (backgroundAtMs <= 0L) return false;
        if (timeoutSec <= 0) return true;
        return nowMs - backgroundAtMs >= timeoutSec * 1000L;
    }

    static boolean shouldLockOnResume(Context ctx, long nowMs) {
        return shouldLockOnResume(backgroundAt(ctx), lockTimeoutSeconds(ctx), nowMs);
    }

    static String lockTimeoutSummary(Context ctx) {
        int t = lockTimeoutSeconds(ctx);
        return "切后台" + lockTimeoutLabel(t) + "锁定"
                + (isLockOnScreenOff(ctx) ? " · 熄屏立即锁定" : "");
    }

    // ---- 隐私空间独立验证 ----------------------------------------------------

    static boolean isPrivacyAppLockAllowed(Context ctx) {
        return hasPassword(ctx) && prefs(ctx).getBoolean(KEY_PRIVACY_APP_LOCK, true);
    }

    static void setPrivacyAppLockAllowed(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_PRIVACY_APP_LOCK, enabled).apply();
    }

    static boolean isBiometricEnabled(Context ctx) {
        return hasPassword(ctx) && prefs(ctx).getBoolean(KEY_BIOMETRIC, false);
    }

    static void setBiometricEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_BIOMETRIC, enabled).apply();
    }

    static boolean canUseBiometric(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricManager bm = ctx.getSystemService(BiometricManager.class);
                return bm != null && bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                        == BiometricManager.BIOMETRIC_SUCCESS;
            }
            if (Build.VERSION.SDK_INT == 29) {
                BiometricManager bm = ctx.getSystemService(BiometricManager.class);
                return bm != null && bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
            }
            if (Build.VERSION.SDK_INT >= 28) {
                // API 28 只有系统 FingerprintManager（已在后续 SDK 移除公开类），反射查询是否可用。
                @SuppressLint("WrongConstant")
                Object fm = ctx.getSystemService("fingerprint");
                if (fm == null) return false;
                boolean hw = Boolean.TRUE.equals(fm.getClass()
                        .getMethod("isHardwareDetected").invoke(fm));
                boolean enrolled = Boolean.TRUE.equals(fm.getClass()
                        .getMethod("hasEnrolledFingerprints").invoke(fm));
                return hw && enrolled;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---- 隐私空间 PIN ----

    static boolean hasPrivacyPin(SharedPreferences prefs) {
        String stored = prefs == null ? "" : prefs.getString(PRIVACY_KEY, "");
        return stored != null && !stored.isEmpty();
    }

    static void setPrivacyPin(SharedPreferences prefs, String pin) throws Exception {
        prefs.edit().putString(PRIVACY_KEY, hashSecret(pin)).apply();
    }

    static void clearPrivacyPin(SharedPreferences prefs) {
        prefs.edit().remove(PRIVACY_KEY).apply();
    }

    /**
     * 校验隐私空间 PIN；旧版本无盐摘要校验通过后自动升级为加盐 PBKDF2。
     */
    static boolean verifyPrivacyPin(SharedPreferences prefs, String pin) {
        if (prefs == null || pin == null) return false;
        String stored = prefs.getString(PRIVACY_KEY, "");
        if (stored == null || stored.isEmpty()) return false;
        if (stored.startsWith(PREFIX + "$")) {
            return verifyStored(stored, pin);
        }
        // 兼容旧版本：sha256("vsp-privacy:" + pin)
        String legacy = sha256Hex("vsp-privacy:" + pin);
        if (legacy.isEmpty() || !MessageDigest.isEqual(
                legacy.getBytes(StandardCharsets.UTF_8),
                stored.getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        try {
            setPrivacyPin(prefs, pin);
        } catch (Throwable ignored) {
        }
        return true;
    }

    // ---- 失败次数限流：防暴力尝试，重启后仍生效 ----

    private static String throttleKey(String name) {
        return name;
    }

    private static SharedPreferences throttlePrefs(Context ctx) {
        return prefs(ctx);
    }

    static long lockRemainingSeconds(Context ctx, String name) {
        long until = throttlePrefs(ctx).getLong(name + "_until", 0L);
        long now = System.currentTimeMillis();
        return until > now ? Math.max(1L, (until - now + 999L) / 1000L) : 0L;
    }

    static void registerFailure(Context ctx, String name) {
        SharedPreferences p = throttlePrefs(ctx);
        int count = p.getInt(name + "_fail", 0) + 1;
        long now = System.currentTimeMillis();
        long lockMs = 0L;
        if (count >= 10) lockMs = 300000L;
        else if (count >= 8) lockMs = 120000L;
        else if (count >= MAX_FAILURES) lockMs = 30000L;
        SharedPreferences.Editor e = p.edit().putInt(name + "_fail", count);
        if (lockMs > 0) e.putLong(name + "_until", now + lockMs);
        e.apply();
    }

    static void clearFailures(Context ctx, String name) {
        throttlePrefs(ctx).edit().remove(name + "_fail").remove(name + "_until").apply();
    }

    // ---- 系统生物识别 ----

    /**
     * 调起系统指纹 / 面部验证。优先使用 API 28+ BiometricPrompt（同一套系统 UI 支持指纹与面部），
     * API 24-27 回退到 FingerprintManager。取消按钮直接关闭弹窗，页面始终保留密码输入框兜底。
     */
    static CancellationSignal authenticate(Activity activity, String title, String subtitle,
                                           String negative, final AuthCallback callback) {
        final CancellationSignal signal = new CancellationSignal();
        final boolean[] finished = {false};
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                final String negativeLabel = negative == null ? "使用密码" : negative;
                BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity)
                        .setTitle(title == null ? "验证身份" : title);
                if (Build.VERSION.SDK_INT >= 29) builder.setConfirmationRequired(false);
                // Android 10+ 的 BiometricPrompt 默认只允许强生物识别，面部（weak）会被排除；
                // 应用锁只需要验证本机用户，显式允许 BIOMETRIC_WEAK，指纹和面部才能都出现在系统弹窗里。
                if (Build.VERSION.SDK_INT >= 30) {
                    builder.setAllowedAuthenticators(
                            BiometricManager.Authenticators.BIOMETRIC_WEAK);
                }
                // API 29+ 使用带监听器的 setNegativeButton，API 28 只有 setNegativeButtonText；
                // 高版本 SDK 已移除旧方法签名，这里按运行时反射选择，兼容各系统版本。
                try {
                    Method withListener = builder.getClass().getMethod("setNegativeButton",
                            CharSequence.class, java.util.concurrent.Executor.class,
                            android.content.DialogInterface.OnClickListener.class);
                    withListener.invoke(builder, negativeLabel, activity.getMainExecutor(),
                            (android.content.DialogInterface.OnClickListener) (dialog, which) -> {
                                if (finished[0]) return;
                                finished[0] = true;
                                try {
                                    signal.cancel();
                                } catch (Throwable ignored) {
                                }
                                callback.onFailed("已取消生物识别，请输入应用密码");
                            });
                } catch (Throwable ignored) {
                    try {
                        Method legacy = builder.getClass()
                                .getMethod("setNegativeButtonText", CharSequence.class);
                        legacy.invoke(builder, negativeLabel);
                    } catch (Throwable ignored2) {
                    }
                }
                if (subtitle != null && !subtitle.isEmpty()) builder.setSubtitle(subtitle);
                BiometricPrompt prompt = builder.build();
                prompt.authenticate(signal, activity.getMainExecutor(),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override
                            public void onAuthenticationSucceeded(
                                    BiometricPrompt.AuthenticationResult result) {
                                if (finished[0]) return;
                                finished[0] = true;
                                callback.onSuccess();
                            }

                            @Override
                            public void onAuthenticationError(int errorCode, CharSequence errString) {
                                if (finished[0]) return;
                                finished[0] = true;
                                // 5=取消 10=用户取消 13=点击负向按钮
                                if (errorCode == 5 || errorCode == 10 || errorCode == 13) {
                                    callback.onFailed("已取消生物识别，请输入应用密码");
                                } else {
                                    callback.onError(errString == null || errString.length() == 0
                                            ? "生物识别不可用，请输入应用密码" : errString.toString());
                                }
                            }

                            @Override
                            public void onAuthenticationFailed() {
                                // 单次识别未匹配，系统弹窗仍可重试；只提示，不关闭弹窗
                                callback.onRetry("未识别，请重试或使用密码解锁");
                            }
                        });
                return signal;
            }
            // API 24-27 没有系统 BiometricPrompt；解锁页始终可用密码，低版本引导使用密码。
            callback.onError("当前系统版本不支持指纹 / 面部解锁，请输入应用密码");
            return signal;
        } catch (Throwable t) {
            callback.onError("无法启动生物识别，请输入应用密码");
            return signal;
        }
    }

    static void cancel(CancellationSignal signal) {
        if (signal == null) return;
        try {
            signal.cancel();
        } catch (Throwable ignored) {
        }
    }
}
