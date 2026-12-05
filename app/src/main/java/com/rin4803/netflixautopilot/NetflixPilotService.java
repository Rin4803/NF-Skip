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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    // Fail closed: a Next Episode button alone is NOT proof that the episode is ending.
    private static final double NEAR_END_RATIO = 0.97d;
    private static final long NEAR_END_STABLE_MS = 1800L;
    private static final long SKIP_REARM_ABSENT_MS = 2200L;
    private static final long NEXT_REARM_ABSENT_MS = 12000L;

    private static final Pattern TIME_PAIR = Pattern.compile(
            "(?<!\\d)(\\d{1,2}):(\\d{2})\\s*(?:/|\\bof\\b)\\s*(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Pattern COUNTDOWN_NUMBER = Pattern.compile("\\d+");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private TextView floatingView;

    private Runnable pendingRunnable;
    private int pendingAction = ACTION_NONE;
    private long lastActionAt = 0L;

    private long skipAbsentSince = 0L;
    private boolean skipLatched = false;

    private long nextCandidateSince = 0L;
    private long nextAbsentSince = 0L;
    private boolean nextLatched = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        applySafetyMigration();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 150;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
        showFloatingControl();
    }

    private void applySafetyMigration() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getInt("safety_migration", 0) < 2) {
            prefs.edit().putBoolean(KEY_NEXT, false)
                    .putInt("safety_migration", 2)
                    .apply();
        }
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
            cancelPending();
            updateFloatingLabel("NF-Skip · OFF");
            return;
        }
        handler.removeCallbacks(scanRunnable);
        handler.postDelayed(scanRunnable, 220L);
    }

    private final Runnable scanRunnable = this::scanCurrentWindow;

    private void scanCurrentWindow() {
        if (!isMasterEnabled()) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        try {
            if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) return;

            long now = System.currentTimeMillis();

            // Intro/recap controls are transient. Latch after one attempt and re-arm only
            // after the control has been absent for a short period.
            AccessibilityNodeInfo skip = findMatchingNode(root, ACTION_SKIP);
            if (skip == null) {
                if (skipLatched) {
                    if (skipAbsentSince == 0L) skipAbsentSince = now;
                    if (now - skipAbsentSince >= SKIP_REARM_ABSENT_MS) {
                        skipLatched = false;
                        skipAbsentSince = 0L;
                    }
                }
            } else {
                skip.recycle();
                skipAbsentSince = 0L;
                if (skipLatched) return;
                if (isFeatureEnabled(KEY_SKIP, true)) {
                    scheduleAction(ACTION_SKIP, getDelay(KEY_SKIP_DELAY, 0));
                    return;
                }
            }

            // Next Episode is often exposed before the episode actually ends.
            // Require both the exact CTA and independent end-of-episode evidence.
            AccessibilityNodeInfo next = findMatchingNode(root, ACTION_NEXT);
            if (next == null) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);
                if (nextLatched) {
                    if (nextAbsentSince == 0L) nextAbsentSince = now;
                    if (now - nextAbsentSince >= NEXT_REARM_ABSENT_MS) {
                        nextLatched = false;
                        nextAbsentSince = 0L;
                    }
                }
                updateFloatingLabel(nextLatched ? "NF-Skip · WAIT" : "NF-Skip · ON");
                return;
            }
            next.recycle();
            nextAbsentSince = 0L;

            if (!isFeatureEnabled(KEY_NEXT, true)) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);
                return;
            }
            if (nextLatched) {
                updateFloatingLabel("NF-Skip · WAIT");
                return;
            }
            if (!hasNearEndEvidence(root, 0, new int[]{0})) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);
                updateFloatingLabel("พบ Next · ยังไม่ใกล้จบ");
                return;
            }

            if (nextCandidateSince == 0L) nextCandidateSince = now;
            if (now - nextCandidateSince < NEAR_END_STABLE_MS) {
                handler.removeCallbacks(scanRunnable);
                handler.postDelayed(scanRunnable, 450L);
                updateFloatingLabel("ตรวจช่วงท้ายตอน…");
                return;
            }

            scheduleAction(ACTION_NEXT, Math.max(5000, getDelay(KEY_NEXT_DELAY, 5000)));
        } finally {
            root.recycle();
        }
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, int action) {
        return findMatchingNode(node, action, 0, new int[]{0});
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, int action, int depth, int[] visited) {
        if (node == null || depth > 20 || visited[0] > 900) return null;
        visited[0]++;
        if (node.isVisibleToUser()
                && (matches(node.getText(), action) || matches(node.getContentDescription(), action))) {
            return AccessibilityNodeInfo.obtain(node);
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findMatchingNode(child, action, depth + 1, visited);
            child.recycle();
            if (found != null) return found;
        }
        return null;
    }

    private boolean matches(CharSequence raw, int action) {
        if (raw == null) return false;
        String value = normalize(raw);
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
            // Deliberately do not match generic labels such as "Next" or "Next Episode".
            return value.equals("play next episode")
                    || value.equals("เล่นตอนถัดไป")
                    || value.equals("เล่นตอนต่อไป");
        }
        return false;
    }

    private String normalize(CharSequence raw) {
        return raw.toString().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private boolean hasNearEndEvidence(AccessibilityNodeInfo node, int depth, int[] visited) {
        if (node == null || depth > 20 || visited[0] > 900) return false;
        visited[0]++;

        if (node.isVisibleToUser()) {
            AccessibilityNodeInfo.RangeInfo range = node.getRangeInfo();
            if (range != null) {
                CharSequence className = node.getClassName();
                String classValue = className == null ? "" : className.toString().toLowerCase(Locale.ROOT);
                CharSequence rawViewId = node.getViewIdResourceName();
                String viewId = rawViewId == null ? "" : rawViewId.toString().toLowerCase(Locale.ROOT);
                boolean seekBar = classValue.contains("seekbar")
                        || viewId.contains("seekbar")
                        || viewId.contains("seek_bar");
                boolean volumeControl = viewId.contains("volume");
                float min = range.getMin();
                float max = range.getMax();
                if (seekBar && !volumeControl && max > min) {
                    double ratio = (range.getCurrent() - min) / (max - min);
                    if (ratio >= NEAR_END_RATIO) return true;
                }
            }

            if (timeTextShowsNearEnd(node.getText()) || timeTextShowsNearEnd(node.getContentDescription())) {
                return true;
            }
            if (hasExplicitNextCountdown(node.getText()) || hasExplicitNextCountdown(node.getContentDescription())) {
                return true;
            }
        }

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean found = hasNearEndEvidence(child, depth + 1, visited);
            child.recycle();
            if (found) return true;
        }
        return false;
    }

    private boolean timeTextShowsNearEnd(CharSequence raw) {
        if (raw == null) return false;
        Matcher matcher = TIME_PAIR.matcher(raw.toString());
        while (matcher.find()) {
            try {
                int current = Integer.parseInt(matcher.group(1)) * 60
                        + Integer.parseInt(matcher.group(2));
                int total = Integer.parseInt(matcher.group(3)) * 60
                        + Integer.parseInt(matcher.group(4));
                if (total >= 300 && current <= total && current > 0
                        && ((double) current / (double) total) >= NEAR_END_RATIO) return true;
            } catch (NumberFormatException ignored) {
                // Ignore malformed accessibility text.
            }
        }
        return false;
    }

    private boolean hasExplicitNextCountdown(CharSequence raw) {
        if (raw == null) return false;
        String value = normalize(raw);
        boolean countdownPhrase = (value.contains("next episode") && (value.contains("in ") || value.contains("starts in")))
                || value.contains("ตอนถัดไปใน")
                || value.contains("ตอนต่อไปใน")
                || value.contains("เริ่มตอนถัดไปใน")
                || value.contains("เริ่มตอนต่อไปใน");
        return countdownPhrase && COUNTDOWN_NUMBER.matcher(value).find();
    }

    private void scheduleAction(int action, int delayMs) {
        long now = System.currentTimeMillis();
        if (pendingAction != ACTION_NONE || now - lastActionAt < 4000L) return;

        pendingAction = action;
        pendingRunnable = () -> {
            int expected = pendingAction;
            pendingAction = ACTION_NONE;
            pendingRunnable = null;
            if (expected != action || !isMasterEnabled()) return;
            if (action == ACTION_SKIP && !isFeatureEnabled(KEY_SKIP, true)) return;
            if (action == ACTION_NEXT && !isFeatureEnabled(KEY_NEXT, true)) return;

            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            try {
                if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) return;

                if (action == ACTION_NEXT) {
                    // Re-check both the CTA and near-end evidence immediately before tapping.
                    if (nextLatched || nextCandidateSince == 0L
                            || System.currentTimeMillis() - nextCandidateSince < NEAR_END_STABLE_MS
                            || !hasNearEndEvidence(root, 0, new int[]{0})) return;
                }

                AccessibilityNodeInfo match = findMatchingNode(root, action);
                if (match == null) return;

                // Latch an action after the attempt, including a failed accessibility click,
                // so a persistent control cannot be tapped repeatedly.
                if (action == ACTION_NEXT) {
                    nextLatched = true;
                    nextCandidateSince = 0L;
                } else {
                    skipLatched = true;
                }

                boolean clicked = clickClickableAncestor(match);
                if (clicked) {
                    lastActionAt = System.currentTimeMillis();
                    updateFloatingLabel(action == ACTION_NEXT ? "เล่นตอนถัดไปแล้ว" : "ข้ามอินโทรแล้ว");
                }
            } finally {
                root.recycle();
            }
        };

        handler.postDelayed(pendingRunnable, Math.max(0, delayMs));
        updateFloatingLabel(action == ACTION_SKIP ? "กำลังข้ามอินโทร…" : "รอยืนยันช่วงท้ายตอน…");
    }

    // Takes ownership of the matched node and walks up to its clickable parent.
    private boolean clickClickableAncestor(AccessibilityNodeInfo match) {
        AccessibilityNodeInfo current = match;
        for (int i = 0; current != null && i < 7; i++) {
            if (current.isClickable() && current.isEnabled()) {
                boolean result = current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                current.recycle();
                return result;
            }
            AccessibilityNodeInfo parent = current.getParent();
            current.recycle();
            current = parent;
        }
        return false;
    }

    private void cancelPendingAction(int action) {
        if (pendingAction == action) cancelPending();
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
        floatingView.setBackground(pill(isMasterEnabled()
                ? Color.rgb(190, 20, 30) : Color.rgb(70, 78, 90)));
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
