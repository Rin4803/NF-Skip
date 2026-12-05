package com.rin4803.netflixautopilot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import java.util.Locale;

public class NetflixPilotService extends AccessibilityService {
    private static final String NETFLIX_PACKAGE = "com.netflix.mediaclient";
    private static final String PREFS = "pilot_settings";
    private static final String KEY_MASTER = "master_enabled";
    private static final String KEY_SKIP = "skip_intro";
    private static final String KEY_NEXT = "next_episode";
    private static final String KEY_NEXT_DELAY = "next_delay_ms";
    private static final String KEY_SKIP_DELAY = "skip_delay_ms";

    private static final int ACTION_NONE = 0;
    private static final int ACTION_SKIP = 1;
    private static final int ACTION_NEXT = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private TextView floatingView;
    private Runnable pendingRunnable;
    private int pendingAction = ACTION_NONE;
    private long lastActionAt = 0L;
    private long lastScheduleAt = 0L;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 120;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
        showFloatingControl();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;
        if (!NETFLIX_PACKAGE.contentEquals(event.getPackageName())) {
            cancelPending();
            hideFloatingControl();
            return;
        }
        showFloatingControl();
        if (!isMasterEnabled()) {
            updateFloatingLabel("NF-Skip · OFF");
            return;
        }
        handler.removeCallbacks(scanRunnable);
        handler.postDelayed(scanRunnable, 180L);
    }

    private final Runnable scanRunnable = this::scanCurrentWindow;

    private void scanCurrentWindow() {
        if (!isMasterEnabled()) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) return;
            if (isFeatureEnabled(KEY_SKIP, true)) {
                AccessibilityNodeInfo skip = findMatchingNode(root, ACTION_SKIP, 0, new int[]{0});
                if (skip != null) {
                    scheduleAction(ACTION_SKIP, getDelay(KEY_SKIP_DELAY, 0));
                    return;
                }
            }
            if (isFeatureEnabled(KEY_NEXT, true)) {
                AccessibilityNodeInfo next = findMatchingNode(root, ACTION_NEXT, 0, new int[]{0});
                if (next != null) scheduleAction(ACTION_NEXT, getDelay(KEY_NEXT_DELAY, 5000));
            }
        } finally {
            root.recycle();
        }
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, int action, int depth, int[] visited) {
        if (node == null || depth > 18 || visited[0] > 650) return null;
        visited[0]++;
        CharSequence text = node.getText();
        CharSequence description = node.getContentDescription();
        if (node.isVisibleToUser() && (matches(text, action) || matches(description, action))) return node;

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findMatchingNode(child, action, depth + 1, visited);
            if (found != null) return found;
        }
        return null;
    }

    private boolean matches(CharSequence raw, int action) {
        if (raw == null) return false;
        String value = raw.toString().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (action == ACTION_SKIP) {
            return value.equals("skip intro")
                    || value.equals("skip recap")
                    || value.equals("skip previously on")
                    || value.equals("ข้ามอินโทร")
                    || value.equals("ข้ามบทนำ")
                    || value.equals("ข้ามสรุป")
                    || value.equals("ข้ามสรุปตอนก่อนหน้า");
        }
        if (action == ACTION_NEXT) {
            return value.equals("play next episode")
                    || value.equals("next episode")
                    || value.equals("เล่นตอนถัดไป")
                    || value.equals("เล่นตอนต่อไป")
                    || value.equals("ตอนถัดไป")
                    || value.equals("ตอนต่อไป");
        }
        return false;
    }

    private void scheduleAction(int action, int delayMs) {
        long now = System.currentTimeMillis();
        if (pendingAction != ACTION_NONE || now - lastActionAt < 7000L || now - lastScheduleAt < 1000L) return;

        pendingAction = action;
        lastScheduleAt = now;
        pendingRunnable = () -> {
            int expected = pendingAction;
            pendingAction = ACTION_NONE;
            if (expected != action || !isMasterEnabled()) return;
            if (action == ACTION_SKIP && !isFeatureEnabled(KEY_SKIP, true)) return;
            if (action == ACTION_NEXT && !isFeatureEnabled(KEY_NEXT, true)) return;

            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                updateFloatingLabel("NF-Skip · ON");
                return;
            }
            try {
                if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) return;
                AccessibilityNodeInfo match = findMatchingNode(root, action, 0, new int[]{0});
                if (match == null) return;
                AccessibilityNodeInfo clickable = findClickableAncestor(match);
                if (clickable != null && clickable.isEnabled()) {
                    boolean clicked = clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    if (clicked) lastActionAt = System.currentTimeMillis();
                }
            } finally {
                root.recycle();
                updateFloatingLabel("NF-Skip · ON");
            }
        };

        handler.postDelayed(pendingRunnable, Math.max(0, delayMs));
        updateFloatingLabel(action == ACTION_SKIP ? "กำลังรอข้ามอินโทร…" : "กำลังรอเล่นตอนถัดไป…");
    }

    private AccessibilityNodeInfo findClickableAncestor(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        for (int i = 0; current != null && i < 7; i++) {
            if (current.isClickable()) return current;
            current = current.getParent();
        }
        return null;
    }

    private boolean isMasterEnabled() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_MASTER, true);
    }

    private boolean isFeatureEnabled(String key, boolean fallback) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(key, fallback);
    }

    private int getDelay(String key, int fallback) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(key, fallback);
    }

    private void showFloatingControl() {
        if (floatingView != null) return;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        floatingView = new TextView(this);
        floatingView.setTextColor(Color.WHITE);
        floatingView.setTextSize(12);
        floatingView.setPadding(dp(13), dp(9), dp(13), dp(9));
        floatingView.setGravity(Gravity.CENTER);
        floatingView.setBackground(pill(isMasterEnabled() ? Color.rgb(190, 20, 30) : Color.rgb(70, 78, 90)));
        floatingView.setText(isMasterEnabled() ? "NF-Skip · ON" : "NF-Skip · OFF");
        floatingView.setOnClickListener(v -> {
            boolean enabled = !isMasterEnabled();
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_MASTER, enabled).apply();
            if (!enabled) cancelPending();
            updateFloatingLabel(enabled ? "NF-Skip · ON" : "NF-Skip · OFF");
        });

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.END;
        params.x = dp(12);
        params.y = dp(110);
        try {
            windowManager.addView(floatingView, params);
        } catch (Exception ignored) {
            floatingView = null;
        }
    }

    private void hideFloatingControl() {
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
            } catch (Exception ignored) {
                // The window may already have been removed by Android.
            }
            floatingView = null;
        }
    }

    private void updateFloatingLabel(String text) {
        if (floatingView == null) return;
        floatingView.setText(text);
        boolean enabled = isMasterEnabled();
        floatingView.setBackground(pill(enabled ? Color.rgb(190, 20, 30) : Color.rgb(70, 78, 90)));
    }

    private GradientDrawable pill(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(24));
        drawable.setStroke(dp(1), Color.argb(100, 255, 255, 255));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void cancelPending() {
        if (pendingRunnable != null) handler.removeCallbacks(pendingRunnable);
        pendingRunnable = null;
        pendingAction = ACTION_NONE;
    }

    @Override
    public void onInterrupt() {
        cancelPending();
    }

    @Override
    public void onDestroy() {
        cancelPending();
        handler.removeCallbacks(scanRunnable);
        hideFloatingControl();
        super.onDestroy();
    }
}
