package com.vsp.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/** 局域网远控的被控端：用无障碍手势注入点击 / 滑动 / 系统按键 / 文字。 */
public final class LanAccessibilityService extends AccessibilityService {

    private static volatile LanAccessibilityService instance;
    public static LanAccessibilityService getInstance() { return instance; }

    @Override public void onServiceConnected() { super.onServiceConnected(); instance = this; }
    @Override public void onDestroy() { instance = null; super.onDestroy(); }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    public boolean tap(float x, float y) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 120);
        return dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public boolean swipe(float x1, float y1, float x2, float y2) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        GestureDescription.StrokeDescription stroke = new GestureDescription.StrokeDescription(path, 0, 300);
        return dispatchGesture(new GestureDescription.Builder().addStroke(stroke).build(), null, null);
    }

    public boolean key(String k) {
        if ("enter".equals(k)) return imeEnter();
        if ("backspace".equals(k)) return backspace();
        if ("tab".equals(k)) return typeText("\t");
        int action;
        if ("back".equals(k)) action = GLOBAL_ACTION_BACK;
        else if ("home".equals(k)) action = GLOBAL_ACTION_HOME;
        else if ("recent".equals(k)) action = GLOBAL_ACTION_RECENTS;
        else return false;
        return performGlobalAction(action);
    }

    /** 当前焦点是否是可编辑输入框；主控端据此自动弹出输入法。 */
    public boolean hasEditableFocus() {
        AccessibilityNodeInfo node = focusedInput();
        try {
            return node != null && node.isEditable();
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (node != null) { try { node.recycle(); } catch (Throwable ignored) { } }
        }
    }

    /** 把文字追加到当前焦点输入框；没有焦点输入框时返回 false。 */
    public boolean typeText(String text) {
        if (text == null || text.isEmpty()) return true;
        AccessibilityNodeInfo node = focusedInput();
        if (node == null) return false;
        try {
            if (!node.isEditable()) return false;
            CharSequence old = node.getText();
            String merged = (old == null ? "" : old.toString()) + text;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged);
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { node.recycle(); } catch (Throwable ignored) { }
        }
    }

    private boolean backspace() {
        AccessibilityNodeInfo node = focusedInput();
        if (node == null) return false;
        try {
            if (!node.isEditable()) return false;
            CharSequence old = node.getText();
            String s = old == null ? "" : old.toString();
            if (s.isEmpty()) return true;
            // 代理对（emoji）要一次删两个 char，否则会留下半个字符。
            int cut = Character.isLowSurrogate(s.charAt(s.length() - 1)) && s.length() > 1
                    ? s.length() - 2 : s.length() - 1;
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s.substring(0, cut));
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { node.recycle(); } catch (Throwable ignored) { }
        }
    }

    private boolean imeEnter() {
        AccessibilityNodeInfo node = focusedInput();
        if (node == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // AccessibilityNodeInfo.ACTION_IME_ENTER（API 30），编译 SDK 较低时用常量值。
                return node.performAction(0x01000000);
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { node.recycle(); } catch (Throwable ignored) { }
        }
    }

    private AccessibilityNodeInfo focusedInput() {
        try {
            AccessibilityNodeInfo node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (node != null) return node;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return null;
            AccessibilityNodeInfo found = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            root.recycle();
            return found;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
