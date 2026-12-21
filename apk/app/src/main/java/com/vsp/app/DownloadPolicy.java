package com.vsp.app;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.List;

/**
 * 下载网络 / 电量条件：仅在用户于「下载与解析设置」里开启对应开关时生效。
 * 默认全部关闭，不改变原有下载行为。读取失败时温和放行，避免因 ROM 差异把下载永久卡死。
 */
final class DownloadPolicy {
    private static final String PREF = "vsp_prefs";
    static final String KEY_WIFI_ONLY = "download_wifi_only";
    static final String KEY_CHARGING_ONLY = "download_charging_only";
    static final String KEY_PAUSE_LOW_BATTERY = "download_pause_low_battery";

    private DownloadPolicy() {
    }

    private static SharedPreferences prefs(Context ctx) {
        try {
            return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean wifiOnly(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null && p.getBoolean(KEY_WIFI_ONLY, false);
    }

    static boolean chargingOnly(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null && p.getBoolean(KEY_CHARGING_ONLY, false);
    }

    static boolean pauseLowBattery(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p != null && p.getBoolean(KEY_PAUSE_LOW_BATTERY, false);
    }

    static boolean anyEnabled(Context ctx) {
        return wifiOnly(ctx) || chargingOnly(ctx) || pauseLowBattery(ctx);
    }

    static boolean isAllowed(Context ctx) {
        return blockedReason(ctx) == null;
    }

    /** 返回当前被哪条条件挡住（简短名称）；全部满足或未开启任何开关时返回 null。 */
    static String blockedReason(Context ctx) {
        if (ctx == null) return null;
        boolean wifi = wifiOnly(ctx);
        boolean charging = chargingOnly(ctx);
        boolean low = pauseLowBattery(ctx);
        if (!wifi && !charging && !low) return null;
        boolean onWifi = isOnUnmeteredWifi(ctx);
        boolean chargingNow = isCharging(ctx);
        int level = batteryLevel(ctx);
        if (wifi && !onWifi) return "Wi-Fi";
        if (charging && !chargingNow) return "充电";
        if (low && !chargingNow && level <= 20) return "电量";
        return null;
    }

    /** 通知栏 / 弹窗里的等待提示，如「等待 Wi-Fi / 充电后继续…」 */
    static String waitMessage(Context ctx) {
        if (ctx == null) return "等待网络条件满足后继续…";
        boolean wifi = wifiOnly(ctx) && !isOnUnmeteredWifi(ctx);
        boolean chargingNow = isCharging(ctx);
        boolean charging = chargingOnly(ctx) && !chargingNow;
        boolean low = pauseLowBattery(ctx) && !chargingNow && batteryLevel(ctx) <= 20;
        List<String> parts = new ArrayList<>();
        if (wifi) parts.add("Wi-Fi");
        if (charging) parts.add("充电");
        if (low) parts.add("电量恢复");
        if (parts.isEmpty()) return "等待条件满足后继续…";
        StringBuilder sb = new StringBuilder("等待 ");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(parts.get(i));
        }
        sb.append("后继续…");
        return sb.toString();
    }

    /** 是否连着 Wi-Fi / 以太网；系统服务不可用或查询异常时返回 true（不拦截）。 */
    @SuppressWarnings("deprecation")
    static boolean isOnUnmeteredWifi(Context ctx) {
        if (ctx == null) return true;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network active = cm.getActiveNetwork();
            if (active == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps == null) return true;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                return true;
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                Network[] all = cm.getAllNetworks();
                if (all != null) {
                    for (Network n : all) {
                        NetworkCapabilities c = cm.getNetworkCapabilities(n);
                        if (c != null && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                                || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                            return true;
                        }
                    }
                }
                return false;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    static boolean isCharging(Context ctx) {
        if (ctx == null) return true;
        try {
            BatteryManager bm = (BatteryManager)
                    ctx.getApplicationContext().getSystemService(Context.BATTERY_SERVICE);
            if (bm != null && Build.VERSION.SDK_INT >= 23) {
                return bm.isCharging();
            }
        } catch (Throwable ignored) {
        }
        Intent battery = stickyBattery(ctx);
        if (battery != null) {
            int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (status != -1) {
                return status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
            }
            if (battery.hasExtra(BatteryManager.EXTRA_PLUGGED)) {
                return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        }
        // 无法判断时不拦截
        return true;
    }

    /** 0-100；无法读取时返回 100（视为电量充足，不拦截）。 */
    static int batteryLevel(Context ctx) {
        if (ctx == null) return 100;
        try {
            BatteryManager bm = (BatteryManager)
                    ctx.getApplicationContext().getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (cap >= 0 && cap <= 100) return cap;
            }
        } catch (Throwable ignored) {
        }
        Intent battery = stickyBattery(ctx);
        if (battery != null) {
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) {
                return Math.max(0, Math.min(100, level * 100 / scale));
            }
        }
        return 100;
    }

    private static Intent stickyBattery(Context ctx) {
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            return ctx.getApplicationContext().registerReceiver(null, filter);
        } catch (Throwable t) {
            return null;
        }
    }
}
