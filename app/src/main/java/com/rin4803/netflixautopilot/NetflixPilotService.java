package com.rin4803.netflixautopilot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.util.DisplayMetrics;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NetflixPilotService extends AccessibilityService {
    private static final String NETFLIX_PACKAGE = "com.netflix.mediaclient";
    private static final String TIKTOK_PACKAGE = "com.zhiliaoapp.musically";
    private static final String TIKTOK_LITE_PACKAGE = "com.zhiliaoapp.musically.go";
    private static final String TIKTOK_LEGACY_PACKAGE = "com.ss.android.ugc.trill";
    private static final String PREFS = "pilot_settings";
    private static final String KEY_MASTER = "master_enabled";
    private static final String KEY_SKIP = "skip_intro";
    private static final String KEY_NEXT = "next_episode";
    private static final String KEY_TIKTOK_AD_SWIPE = "tiktok_ad_swipe";
    private static final String KEY_TIKTOK_DIAGNOSTIC = "last_tiktok_diagnostic";
    private static final String KEY_TIKTOK_NODE_SUMMARY = "last_tiktok_node_summary";
    private static final String KEY_FLOATING = "floating_control";
    private static final String KEY_NEXT_DELAY = "next_delay_ms";
    private static final String KEY_SKIP_DELAY = "skip_delay_ms";
    private static final String KEY_DIAGNOSTIC = "last_diagnostic";
    private static final String KEY_NODE_SUMMARY = "last_node_summary";
    private static final String KEY_SERVICE_ACTIVE = "service_active";
    private static final String KEY_SERVICE_HEARTBEAT = "service_heartbeat";

    private static final int ACTION_NONE = 0;
    private static final int ACTION_SKIP = 1;
    private static final int ACTION_NEXT = 2;

    // A Next Episode CTA is not enough by itself. Require independent end-of-video evidence.
    private static final double NEAR_END_RATIO = 0.97d;
    private static final long NEAR_END_STABLE_MS = 1200L;
    private static final long SKIP_REARM_ABSENT_MS = 1800L;
    private static final long NEXT_REARM_ABSENT_MS = 12000L;
    private static final long NEXT_RETRY_INTERVAL_MS = 420L;
    private static final int MAX_NEXT_TAP_ATTEMPTS = 5;
    private static final long TIKTOK_AD_SETTLE_MS = 6500L;
    private static final long TIKTOK_AD_CLEAR_MS = 1400L;
    private static final long TIKTOK_SWIPE_RETRY_MS = 1800L;
    private static final long TIKTOK_SWIPE_REARM_MS = 9000L;
    private static final int MAX_TIKTOK_SWIPE_ATTEMPTS = 2;

    private static final Pattern TIME_PAIR = Pattern.compile(
            "(?<!\\d)(\\d{1,2}):(\\d{2})\\s*(?:/|\\bof\\b)\\s*(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Pattern REMAINING_TIME = Pattern.compile(
            "(?:remaining|time left|left|เหลือ)\\s*(\\d{1,2}):(\\d{2})");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private static final long SERVICE_HEARTBEAT_INTERVAL_MS = 10000L;
    private final Runnable serviceHeartbeatRunnable = new Runnable() {
        @Override public void run() {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_SERVICE_ACTIVE, true)
                    .putLong(KEY_SERVICE_HEARTBEAT, System.currentTimeMillis())
                    .apply();
            handler.postDelayed(this, SERVICE_HEARTBEAT_INTERVAL_MS);
        }
    };
    private WindowManager windowManager;
    private TextView floatingView;
    private WindowManager.LayoutParams floatingParams;
    private float touchDownRawX;
    private float touchDownRawY;
    private int touchStartX;
    private int touchStartY;
    private boolean floatingDragged;
    private int touchSlop;
    private Runnable pendingRunnable;
    private int pendingAction = ACTION_NONE;
    private long lastActionAt = 0L;
    private long lastSnapshotAt = 0L;
    private boolean monitoringNetflix = false;
    private boolean monitoringTikTok = false;
    private long lastTikTokSnapshotAt = 0L;
    private long tiktokAdFirstSeenAt = 0L;
    private long tiktokAdAbsentSince = 0L;
    private long tiktokLastSwipeAt = 0L;
    private boolean tiktokSwipePending = false;
    private boolean tiktokSwipeLatched = false;
    private int tiktokSwipeAttempts = 0;

    private final Runnable inactiveWindowRunnable = new Runnable() {
        @Override public void run() {
            if (!monitoringNetflix && !monitoringTikTok) return;
            boolean netflixActive = isNetflixWindowActive();
            boolean tiktokActive = isTikTokWindowActive();
            if (!netflixActive && !tiktokActive) {
                monitoringNetflix = false;
                monitoringTikTok = false;
                handler.removeCallbacks(pollRunnable);
                handler.removeCallbacks(scanRunnable);
                cancelPending();
                resetTikTokAdState();
                hideFloatingControl();
                setDiagnostic("หยุดตรวจจับเมื่อออกจาก Netflix / TikTok");
            }
        }
    };

    private long skipAbsentSince = 0L;
    private boolean skipLatched = false;
    private long nextCandidateSince = 0L;
    private long nextAbsentSince = 0L;
    private boolean nextLatched = false;
    private long nextLastAttemptAt = 0L;
    private int nextTapAttempts = 0;

    private final Runnable scanRunnable = this::scanCurrentWindow;
    private final Runnable pollRunnable = new Runnable() {
        @Override public void run() {
            if (!monitoringNetflix && !monitoringTikTok) return;
            scanCurrentWindow();
            if (monitoringNetflix || monitoringTikTok) {
                handler.postDelayed(this, monitoringTikTok ? 260L : 220L);
            }
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        applySafetyMigration();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED
                    | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_SCROLLED
                    | AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED
                    | AccessibilityEvent.TYPE_WINDOWS_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.notificationTimeout = 40;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                    | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            setServiceInfo(info);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_SERVICE_ACTIVE, true)
                .putLong(KEY_SERVICE_HEARTBEAT, System.currentTimeMillis())
                .apply();
        handler.removeCallbacks(serviceHeartbeatRunnable);
        handler.postDelayed(serviceHeartbeatRunnable, SERVICE_HEARTBEAT_INTERVAL_MS);
        setDiagnostic("Accessibility Service เชื่อมต่อแล้ว");
    }

    private void applySafetyMigration() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int migration = prefs.getInt("safety_migration", 0);
        if (migration < 6) {
            // Auto Next is now the requested primary feature; enable it once on upgrade.
            prefs.edit().putBoolean(KEY_NEXT, true)
                    .putInt(KEY_NEXT_DELAY, 0)
                    .putInt("safety_migration", 6)
                    .apply();
            migration = 6;
        }
        if (migration < 7) {
            prefs.edit().putBoolean(KEY_TIKTOK_AD_SWIPE, true)
                    .putInt("safety_migration", 7)
                    .apply();
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence packageName = event.getPackageName();
        boolean fromNetflix = packageName != null && NETFLIX_PACKAGE.contentEquals(packageName);
        boolean fromTikTok = isTikTokPackage(packageName);

        if (!fromNetflix && !fromTikTok) {
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && (monitoringNetflix || monitoringTikTok)) {
                // Give transient Android/system windows a grace period before stopping scans.
                handler.removeCallbacks(inactiveWindowRunnable);
                handler.postDelayed(inactiveWindowRunnable, 10000L);
            }
            return;
        }

        handler.removeCallbacks(inactiveWindowRunnable);
        if (fromTikTok) {
            if (!monitoringTikTok) {
                cancelPending();
                resetTikTokAdState();
            }
            monitoringTikTok = true;
            monitoringNetflix = false;
            hideFloatingControl();
        } else {
            if (monitoringTikTok) resetTikTokAdState();
            monitoringTikTok = false;
            monitoringNetflix = true;
            if (isFloatingEnabled()) showFloatingControl();
            else hideFloatingControl();
        }

        if (!isMasterEnabled()) {
            cancelPending();
            resetTikTokAdState();
            updateFloatingAppearance();
            setDiagnostic("ระบบอัตโนมัติปิดอยู่");
            return;
        }

        handler.removeCallbacks(scanRunnable);
        handler.postDelayed(scanRunnable, 45L);
        handler.removeCallbacks(pollRunnable);
        handler.postDelayed(pollRunnable, 100L);
    }

    private boolean isTikTokPackage(CharSequence packageName) {
        if (packageName == null) return false;
        return TIKTOK_PACKAGE.contentEquals(packageName)
                || TIKTOK_LITE_PACKAGE.contentEquals(packageName)
                || TIKTOK_LEGACY_PACKAGE.contentEquals(packageName);
    }

    private boolean isNetflixWindowActive() {
        AccessibilityNodeInfo root = obtainNetflixRoot();
        if (root == null) return false;
        root.recycle();
        return true;
    }

    private boolean isTikTokWindowActive() {
        AccessibilityNodeInfo root = obtainTikTokRoot();
        if (root == null) return false;
        root.recycle();
        return true;
    }

    private AccessibilityNodeInfo obtainNetflixRoot() {
        AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active != null) {
            if (active.getPackageName() != null && NETFLIX_PACKAGE.contentEquals(active.getPackageName())) {
                return active;
            }
            active.recycle();
        }

        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return null;
            for (AccessibilityWindowInfo window : windows) {
                if (window == null) continue;
                AccessibilityNodeInfo candidate = window.getRoot();
                if (candidate == null) continue;
                if (candidate.getPackageName() != null
                        && NETFLIX_PACKAGE.contentEquals(candidate.getPackageName())) {
                    return candidate;
                }
                candidate.recycle();
            }
        } catch (RuntimeException ignored) {
            // Some Android builds restrict window enumeration while secure video is playing.
        }
        return null;
    }

    private AccessibilityNodeInfo obtainTikTokRoot() {
        AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active != null) {
            if (isTikTokPackage(active.getPackageName())) return active;
            active.recycle();
        }

        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows == null) return null;
            for (AccessibilityWindowInfo window : windows) {
                if (window == null) continue;
                AccessibilityNodeInfo candidate = window.getRoot();
                if (candidate == null) continue;
                if (isTikTokPackage(candidate.getPackageName())) return candidate;
                candidate.recycle();
            }
        } catch (RuntimeException ignored) {
            // Some Android builds restrict window enumeration.
        }
        return null;
    }

    private void scanCurrentWindow() {
        if (!isMasterEnabled()) {
            resetTikTokAdState();
            return;
        }

        if (monitoringTikTok) {
            AccessibilityNodeInfo tiktokRoot = obtainTikTokRoot();
            if (tiktokRoot == null) {
                setTikTokDiagnostic("กำลังรอหน้าต่าง TikTok");
                return;
            }
            try {
                scanTikTokWindow(tiktokRoot);
            } finally {
                tiktokRoot.recycle();
            }
            return;
        }

        if (!monitoringNetflix) return;
        AccessibilityNodeInfo root = obtainNetflixRoot();
        if (root == null) {
            setDiagnostic("อ่านหน้าต่าง Netflix ไม่ได้");
            return;
        }

        try {
            if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) {
                setDiagnostic("ยังไม่พบ Accessibility window ของ Netflix");
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastSnapshotAt >= 700L) {
                lastSnapshotAt = now;
                saveNodeSummary(root);
            }

            AccessibilityNodeInfo skip = findMatchingNode(root, ACTION_SKIP);
            if (skip == null) {
                if (skipLatched) {
                    if (skipAbsentSince == 0L) skipAbsentSince = now;
                    if (now - skipAbsentSince >= SKIP_REARM_ABSENT_MS) {
                        skipLatched = false;
                        skipAbsentSince = 0L;
                    }
                }
                if (isFeatureEnabled(KEY_SKIP, true)) {
                    setDiagnostic("กำลังรอปุ่ม Skip Intro / Skip Recap");
                }
            } else {
                skipAbsentSince = 0L;
                if (skipLatched) {
                    skip.recycle();
                } else if (isFeatureEnabled(KEY_SKIP, true)) {
                    setDiagnostic("พบปุ่มข้ามอินโทร กำลังสั่งกด");
                    scheduleAction(ACTION_SKIP, getDelay(KEY_SKIP_DELAY, 0));
                    skip.recycle();
                    return;
                } else {
                    skip.recycle();
                }
            }

            AccessibilityNodeInfo next = findMatchingNode(root, ACTION_NEXT);
            if (next == null) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);

                // A disappearing CTA is the only reliable confirmation that Netflix
                // reacted. Do not latch merely because Android accepted a click request.
                if (nextTapAttempts > 0 && !nextLatched) {
                    nextLatched = true;
                    nextTapAttempts = 0;
                    nextLastAttemptAt = 0L;
                    nextAbsentSince = now;
                    setDiagnostic("ปุ่มตอนถัดไปหายไปแล้ว กำลังรอ Netflix เปิดตอนใหม่");
                }

                if (nextLatched) {
                    if (nextAbsentSince == 0L) nextAbsentSince = now;
                    if (now - nextAbsentSince >= NEXT_REARM_ABSENT_MS) {
                        nextLatched = false;
                        nextAbsentSince = 0L;
                        nextTapAttempts = 0;
                        nextLastAttemptAt = 0L;
                    }
                }
                if (isFeatureEnabled(KEY_NEXT, false) && !nextLatched) {
                    setDiagnostic("กำลังรอปุ่มตอนถัดไปจาก Netflix");
                }
                return;
            }
            next.recycle();
            nextAbsentSince = 0L;

            if (!isFeatureEnabled(KEY_NEXT, false)) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);
                setDiagnostic("พบปุ่ม Next Episode แต่ Auto Next ปิดอยู่");
                return;
            }
            if (nextLatched) {
                setDiagnostic("ส่งคำสั่งตอนถัดไปแล้ว กำลังรอ Netflix เปิดตอนใหม่");
                return;
            }
            if (!hasNearEndEvidence(root, 0, new int[]{0})) {
                nextCandidateSince = 0L;
                cancelPendingAction(ACTION_NEXT);
                setDiagnostic("พบปุ่มตอนถัดไป แต่ยังไม่ถึงช่วงท้ายตอน จึงยังไม่กด");
                return;
            }
            if (pendingAction == ACTION_NEXT) return;
            if (nextTapAttempts >= MAX_NEXT_TAP_ATTEMPTS) {
                setDiagnostic("แตะปุ่มตอนถัดไปแล้ว แต่ Netflix ยังไม่เปลี่ยนหน้าจอ");
                return;
            }
            if (now - nextLastAttemptAt < NEXT_RETRY_INTERVAL_MS) return;

            // Tap as soon as the CTA appears. If Android reports acceptance but the
            // CTA stays visible, retry a limited number of times instead of latching.
            setDiagnostic(nextTapAttempts == 0
                    ? "พบปุ่มตอนถัดไป กำลังแตะทันที"
                    : "ปุ่มตอนถัดไปยังอยู่ กำลังลองแตะอีกครั้ง");
            scheduleAction(ACTION_NEXT, Math.max(0, getDelay(KEY_NEXT_DELAY, 0)));
        } finally {
            root.recycle();
        }
    }

    private void scanTikTokWindow(AccessibilityNodeInfo root) {
        if (root.getPackageName() == null || !isTikTokPackage(root.getPackageName())) return;

        long now = System.currentTimeMillis();
        if (now - lastTikTokSnapshotAt >= 1200L) {
            lastTikTokSnapshotAt = now;
            saveTikTokNodeSummary(root);
        }

        if (!isFeatureEnabled(KEY_TIKTOK_AD_SWIPE, true)) {
            resetTikTokAdState();
            setTikTokDiagnostic("ปิดการปัดข้ามโฆษณา TikTok อยู่");
            return;
        }

        boolean adMarkerVisible = containsTikTokAdMarker(root, 0, new int[]{0});
        if (!adMarkerVisible) {
            if (tiktokAdFirstSeenAt != 0L) {
                if (tiktokAdAbsentSince == 0L) tiktokAdAbsentSince = now;
                if (now - tiktokAdAbsentSince >= TIKTOK_AD_CLEAR_MS) {
                    resetTikTokAdState();
                    setTikTokDiagnostic("ไม่พบป้ายโฆษณา TikTok แล้ว");
                }
            }
            return;
        }

        tiktokAdAbsentSince = 0L;
        if (tiktokAdFirstSeenAt == 0L) {
            tiktokAdFirstSeenAt = now;
            tiktokSwipeAttempts = 0;
            tiktokSwipeLatched = false;
            tiktokLastSwipeAt = 0L;
            setTikTokDiagnostic("พบป้ายโฆษณา TikTok กำลังรอให้ข้ามได้");
        }

        if (tiktokSwipePending) return;

        if (tiktokSwipeLatched) {
            if (now - tiktokLastSwipeAt >= TIKTOK_SWIPE_REARM_MS
                    && tiktokSwipeAttempts < MAX_TIKTOK_SWIPE_ATTEMPTS) {
                tiktokSwipeLatched = false;
            } else {
                return;
            }
        }

        if (tiktokSwipeAttempts >= MAX_TIKTOK_SWIPE_ATTEMPTS) {
            setTikTokDiagnostic("ลองปัดโฆษณาแล้ว แต่หน้าจอยังไม่เปลี่ยน");
            return;
        }

        long adAge = now - tiktokAdFirstSeenAt;
        boolean skipReady = containsTikTokSkipReadyLabel(root, 0, new int[]{0});
        boolean ready = (skipReady && adAge >= 1200L) || adAge >= TIKTOK_AD_SETTLE_MS;
        if (!ready) {
            setTikTokDiagnostic("พบโฆษณา TikTok แล้ว กำลังรอช่วงนับถอยหลังประมาณ 5 วินาที");
            return;
        }

        if (tiktokLastSwipeAt > 0L && now - tiktokLastSwipeAt < TIKTOK_SWIPE_RETRY_MS) return;
        dispatchTikTokSwipe();
    }

    private boolean containsTikTokAdMarker(AccessibilityNodeInfo node, int depth, int[] visited) {
        if (node == null || depth > 28 || visited[0] > 4500) return false;
        visited[0]++;
        if (node.isVisibleToUser()) {
            if (isTikTokAdMarker(node.getText())
                    || isTikTokAdMarker(node.getContentDescription())
                    || isTikTokAdMarker(node.getHintText())) return true;
            if (android.os.Build.VERSION.SDK_INT >= 30
                    && isTikTokAdMarker(node.getStateDescription())) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean found = containsTikTokAdMarker(child, depth + 1, visited);
            child.recycle();
            if (found) return true;
        }
        return false;
    }

    private boolean isTikTokAdMarker(CharSequence raw) {
        if (raw == null) return false;
        String value = normalize(raw);
        return value.equals("sponsored")
                || value.startsWith("sponsored ")
                || value.equals("promoted")
                || value.startsWith("promoted ")
                || value.equals("advertisement")
                || value.equals("ad")
                || value.equals("paid partnership")
                || value.equals("โฆษณา")
                || value.startsWith("โฆษณา ")
                || value.startsWith("โฆษณาโดย")
                || value.equals("ได้รับการสนับสนุน")
                || value.startsWith("ได้รับการสนับสนุน ")
                || value.startsWith("สนับสนุนโดย");
    }

    private boolean containsTikTokSkipReadyLabel(AccessibilityNodeInfo node, int depth, int[] visited) {
        if (node == null || depth > 28 || visited[0] > 4500) return false;
        visited[0]++;
        if (node.isVisibleToUser() && node.isEnabled()) {
            if (isTikTokSkipReadyLabel(node.getText())
                    || isTikTokSkipReadyLabel(node.getContentDescription())) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            boolean found = containsTikTokSkipReadyLabel(child, depth + 1, visited);
            child.recycle();
            if (found) return true;
        }
        return false;
    }

    private boolean isTikTokSkipReadyLabel(CharSequence raw) {
        if (raw == null) return false;
        String value = normalize(raw);
        return value.equals("skip")
                || value.equals("skip ad")
                || value.equals("skip ads")
                || value.equals("ข้าม")
                || value.equals("ข้ามโฆษณา")
                || value.equals("ข้ามโฆษณาได้");
    }

    private void saveTikTokNodeSummary(AccessibilityNodeInfo root) {
        StringBuilder out = new StringBuilder();
        appendNodeSummary(root, out, 0, new int[]{0});
        String summary = out.length() == 0
                ? "TikTok ไม่เปิดเผยข้อความ/คำอธิบายปุ่มใน Accessibility tree"
                : out.toString();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_TIKTOK_NODE_SUMMARY, summary)
                .apply();
    }

    private void setTikTokDiagnostic(String message) {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!message.equals(prefs.getString(KEY_TIKTOK_DIAGNOSTIC, ""))) {
            prefs.edit().putString(KEY_TIKTOK_DIAGNOSTIC, message).apply();
        }
        setDiagnostic(message);
    }

    private void resetTikTokAdState() {
        tiktokAdFirstSeenAt = 0L;
        tiktokAdAbsentSince = 0L;
        tiktokLastSwipeAt = 0L;
        tiktokSwipePending = false;
        tiktokSwipeLatched = false;
        tiktokSwipeAttempts = 0;
    }

    private void dispatchTikTokSwipe() {
        if (tiktokSwipePending || !monitoringTikTok || !isMasterEnabled()
                || !isFeatureEnabled(KEY_TIKTOK_AD_SWIPE, true)) return;

        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) {
            setTikTokDiagnostic("ไม่สามารถอ่านขนาดหน้าจอเพื่อปัด TikTok ได้");
            return;
        }

        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getMetrics(metrics);
        if (metrics.widthPixels <= 0 || metrics.heightPixels <= 0) {
            setTikTokDiagnostic("ไม่สามารถอ่านขนาดหน้าจอเพื่อปัด TikTok ได้");
            return;
        }

        float x = metrics.widthPixels * 0.5f;
        float startY = metrics.heightPixels * 0.82f;
        float endY = metrics.heightPixels * 0.22f;
        Path path = new Path();
        path.moveTo(x, startY);
        path.lineTo(x, endY);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 280))
                .build();

        tiktokSwipePending = true;
        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription description) {
                tiktokSwipePending = false;
                tiktokSwipeLatched = true;
                tiktokSwipeAttempts++;
                tiktokLastSwipeAt = System.currentTimeMillis();
                setTikTokDiagnostic("ปัดขึ้นข้ามโฆษณา TikTok แล้ว");
                if (monitoringTikTok && isMasterEnabled()) {
                    handler.postDelayed(scanRunnable, 450L);
                }
            }

            @Override
            public void onCancelled(GestureDescription description) {
                tiktokSwipePending = false;
                tiktokSwipeAttempts++;
                tiktokLastSwipeAt = System.currentTimeMillis();
                tiktokSwipeLatched = false;
                setTikTokDiagnostic("Android ยกเลิกการปัดหน้าจอ TikTok จะลองอีกครั้ง");
                if (monitoringTikTok && isMasterEnabled()) {
                    handler.postDelayed(scanRunnable, 900L);
                }
            }
        }, handler);

        if (!dispatched) {
            tiktokSwipePending = false;
            tiktokSwipeAttempts++;
            tiktokLastSwipeAt = System.currentTimeMillis();
            tiktokSwipeLatched = false;
            setTikTokDiagnostic("ส่งคำสั่งปัด TikTok ไม่สำเร็จ");
        }
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, int action) {
        return findMatchingNode(node, action, 0, new int[]{0});
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, int action, int depth, int[] visited) {
        if (node == null || depth > 30 || visited[0] > 6000) return null;
        visited[0]++;
        if (node.isVisibleToUser() && matchesNode(node, action)) {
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

    private boolean matchesNode(AccessibilityNodeInfo node, int action) {
        if (matches(node.getText(), action) || matches(node.getContentDescription(), action)) return true;
        if (node.getHintText() != null && matches(node.getHintText(), action)) return true;
        if (android.os.Build.VERSION.SDK_INT >= 28
                && node.getTooltipText() != null && matches(node.getTooltipText(), action)) return true;
        if (android.os.Build.VERSION.SDK_INT >= 30
                && node.getStateDescription() != null && matches(node.getStateDescription(), action)) return true;

        String rawId = node.getViewIdResourceName();
        if (rawId != null) {
            String id = normalize(rawId.replace('_', ' ').replace('.', ' ').replace('-', ' '));
            if (action == ACTION_SKIP && id.contains("skip")
                    && (id.contains("intro") || id.contains("recap") || id.contains("credit"))) return true;
            // Do not infer Next Episode from generic IDs such as "autoplay" or
            // "next item"; they can exist during ordinary playback.

        }
        return false;
    }

    private void saveNodeSummary(AccessibilityNodeInfo root) {
        StringBuilder out = new StringBuilder();
        appendNodeSummary(root, out, 0, new int[]{0});
        String summary = out.length() == 0 ? "Netflix ไม่เปิดเผยข้อความ/คำอธิบายปุ่มใน Accessibility tree" : out.toString();
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_NODE_SUMMARY, summary).apply();
    }

    private void appendNodeSummary(AccessibilityNodeInfo node, StringBuilder out, int depth, int[] count) {
        if (node == null || depth > 30 || count[0] >= 420) return;
        count[0]++;
        if (node.isVisibleToUser()) {
            String text = safeLabel(node.getText());
            String desc = safeLabel(node.getContentDescription());
            String hint = safeLabel(node.getHintText());
            String id = safeLabel(node.getViewIdResourceName());
            String tooltip = "";
            if (android.os.Build.VERSION.SDK_INT >= 28) tooltip = safeLabel(node.getTooltipText());
            String joined = (text + " " + desc + " " + hint + " " + id + " " + tooltip).trim();
            if (!joined.isEmpty()) {
                if (out.length() < 4800) {
                    out.append("• ").append(joined).append(" [")
                            .append(node.isClickable() ? "clickable" : "node").append("]\n");
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            appendNodeSummary(child, out, depth + 1, count);
            child.recycle();
        }
    }

    private String safeLabel(CharSequence value) {
        if (value == null) return "";
        String clean = value.toString().replaceAll("\\s+", " ").trim();
        return clean.length() > 90 ? clean.substring(0, 90) : clean;
    }

    private boolean matches(CharSequence raw, int action) {
        if (raw == null) return false;
        String value = normalize(raw);
        if (action == ACTION_SKIP) {
            return value.equals("skip intro") || value.startsWith("skip intro ") || value.contains("skip intro")
                    || value.equals("skip recap") || value.startsWith("skip recap ") || value.contains("skip recap")
                    || value.equals("skip previously on")
                    || value.equals("ข้ามอินโทร") || value.startsWith("ข้ามอินโทร ")
                    || value.equals("ข้ามบทนำ") || value.equals("ข้ามสรุป")
                    || value.equals("ข้ามสรุปตอนก่อนหน้า");
        }
        if (action == ACTION_NEXT) {
            // Exact Next Episode controls only. Generic "Next", "Up Next",
            // "Autoplay", and surrounding descriptions are not enough.
            return value.equals("play next episode")
                    || value.startsWith("play next episode ")
                    || value.equals("watch next episode")
                    || value.equals("next episode")
                    || value.equals("play next")
                    || value.equals("เล่นตอนถัดไป")
                    || value.startsWith("เล่นตอนถัดไป ")
                    || value.equals("เล่นตอนต่อไป")
                    || value.startsWith("เล่นตอนต่อไป ")
                    || value.equals("ตอนถัดไป")
                    || value.equals("ตอนต่อไป")
                    || value.equals("เล่นรายการ")
                    || value.equals("เล่นรายการถัดไป")
                    || value.equals("เล่นรายการต่อไป")
                    || value.equals("รายการถัดไป")
                    || value.equals("รายการต่อไป")
                    || value.equals("up next")
                    || value.equals("รับชมตอนถัดไป")
                    || value.equals("ดูตอนถัดไป");
        }
        return false;
    }

    private String normalize(CharSequence raw) {
        return raw.toString().trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private boolean hasNearEndEvidence(AccessibilityNodeInfo node, int depth, int[] visited) {
        if (node == null || depth > 26 || visited[0] > 4000) return false;
        visited[0]++;

        if (node.isVisibleToUser()) {
            AccessibilityNodeInfo.RangeInfo range = node.getRangeInfo();
            if (range != null) {
                CharSequence className = node.getClassName();
                String classValue = className == null ? "" : className.toString().toLowerCase(Locale.ROOT);
                String viewId = node.getViewIdResourceName();
                viewId = viewId == null ? "" : viewId.toLowerCase(Locale.ROOT);
                boolean seekBar = classValue.contains("seekbar")
                        || viewId.contains("seekbar") || viewId.contains("seek_bar")
                        || viewId.contains("player_progress");
                if (seekBar && !viewId.contains("volume") && range.getMax() > range.getMin()) {
                    double ratio = (range.getCurrent() - range.getMin()) / (range.getMax() - range.getMin());
                    if (ratio >= NEAR_END_RATIO) return true;
                }
            }

            if (isCreditsIndicator(node.getText()) || isCreditsIndicator(node.getContentDescription())) {
                return true;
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

    private boolean isCreditsIndicator(CharSequence raw) {
        if (raw == null) return false;
        String value = normalize(raw);
        return value.equals("skip credits") || value.startsWith("skip credits ")
                || value.equals("end credits") || value.equals("credits")
                || value.equals("ข้ามเครดิต") || value.equals("เครดิตท้ายเรื่อง");
    }

    private boolean timeTextShowsNearEnd(CharSequence raw) {
        if (raw == null) return false;
        String value = raw.toString().toLowerCase(Locale.ROOT);
        Matcher pair = TIME_PAIR.matcher(value);
        while (pair.find()) {
            try {
                int current = Integer.parseInt(pair.group(1)) * 60 + Integer.parseInt(pair.group(2));
                int total = Integer.parseInt(pair.group(3)) * 60 + Integer.parseInt(pair.group(4));
                if (total >= 300 && current > 0 && current <= total
                        && ((double) current / (double) total) >= NEAR_END_RATIO) return true;
            } catch (NumberFormatException ignored) { }
        }

        Matcher remaining = REMAINING_TIME.matcher(value);
        while (remaining.find()) {
            try {
                int seconds = Integer.parseInt(remaining.group(1)) * 60 + Integer.parseInt(remaining.group(2));
                if (seconds <= 25) return true;
            } catch (NumberFormatException ignored) { }
        }
        return false;
    }

    private boolean hasExplicitNextCountdown(CharSequence raw) {
        if (raw == null) return false;
        String value = normalize(raw);
        boolean englishCountdown = (value.contains("next episode") || value.contains("up next"))
                && value.matches(".*(?:in|starts in|starting in|playing in|autoplay in)\\s+\\d+.*");
        boolean thaiCountdown = (value.contains("ตอนถัดไปใน")
                || value.contains("ตอนต่อไปใน")
                || value.contains("เริ่มตอนถัดไปใน")
                || value.contains("เริ่มตอนต่อไปใน")
                || value.contains("กำลังเล่นรายการใน")
                || value.contains("เล่นรายการใน")
                || value.contains("เริ่มเล่นใน"));
        return englishCountdown || (thaiCountdown && value.matches(".*\\d+.*"));
    }

    private void scheduleAction(int action, int delayMs) {
        long now = System.currentTimeMillis();
        if (pendingAction != ACTION_NONE) return;
        if (action == ACTION_SKIP && now - lastActionAt < 4000L) return;
        if (action == ACTION_NEXT && now - nextLastAttemptAt < NEXT_RETRY_INTERVAL_MS) return;

        pendingAction = action;
        pendingRunnable = () -> {
            int expected = pendingAction;
            pendingAction = ACTION_NONE;
            pendingRunnable = null;
            if (expected != action || !isMasterEnabled()) return;
            if (action == ACTION_SKIP && !isFeatureEnabled(KEY_SKIP, true)) return;
            if (action == ACTION_NEXT && !isFeatureEnabled(KEY_NEXT, false)) return;

            AccessibilityNodeInfo root = obtainNetflixRoot();
            if (root == null) {
                setDiagnostic("กดไม่ได้: อ่านหน้าต่าง Netflix ไม่สำเร็จ");
                return;
            }
            try {
                if (root.getPackageName() == null || !NETFLIX_PACKAGE.contentEquals(root.getPackageName())) return;
                if (action == ACTION_NEXT && nextLatched) {
                    setDiagnostic("ยกเลิกการกด Next ซ้ำ เพราะส่งคำสั่งไปแล้ว");
                    return;
                }
                if (action == ACTION_NEXT && !hasNearEndEvidence(root, 0, new int[]{0})) {
                    setDiagnostic("ยกเลิกการกดตอนถัดไป เพราะยังไม่มีหลักฐานว่าถึงช่วงท้ายตอน");
                    return;
                }

                AccessibilityNodeInfo match = findMatchingNode(root, action);
                if (match == null) {
                    if (action == ACTION_NEXT && nextTapAttempts > 0) {
                        nextLatched = true;
                        nextTapAttempts = 0;
                        nextAbsentSince = System.currentTimeMillis();
                        setDiagnostic("ปุ่มตอนถัดไปหายไปก่อนแตะ คาดว่า Netflix เริ่มเปลี่ยนตอนแล้ว");
                    } else {
                        setDiagnostic(action == ACTION_SKIP ? "พบปุ่มก่อนหน้าแต่ปุ่มหายไปก่อนกด" : "ปุ่ม Next หายไปก่อนกด");
                    }
                    return;
                }

                boolean accepted = clickMatchedNode(match, action);
                if (action == ACTION_NEXT) {
                    nextLastAttemptAt = System.currentTimeMillis();
                    nextTapAttempts++;
                    setDiagnostic(accepted
                            ? "ส่งคำสั่งแตะตอนถัดไปแล้ว กำลังตรวจว่าหน้าจอเปลี่ยนหรือไม่"
                            : "แตะตอนถัดไปไม่สำเร็จ กำลังรอลองใหม่");
                } else if (accepted) {
                    lastActionAt = System.currentTimeMillis();
                    skipLatched = true;
                    setDiagnostic("ส่งคำสั่งกด Skip Intro / Skip Recap แล้ว");
                } else {
                    setDiagnostic("พบปุ่มแล้ว แต่ Netflix ปฏิเสธคำสั่งกด กรุณาทดลองแตะปุ่มเอง");
                }
            } finally {
                root.recycle();
            }
        };

        handler.postDelayed(pendingRunnable, Math.max(0, delayMs));
    }

    // Prefer a real screen tap for the Next CTA. Some Netflix overlay controls
    // report ACTION_CLICK as accepted but do not activate until physically tapped.
    private boolean clickMatchedNode(AccessibilityNodeInfo match, int action) {
        Rect matchBounds = new Rect();
        match.getBoundsInScreen(matchBounds);
        Rect tapBounds = new Rect(matchBounds);
        AccessibilityNodeInfo clickableFallback = null;

        AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain(match);
        match.recycle();
        for (int i = 0; current != null && i < 8; i++) {
            Rect candidateBounds = new Rect();
            current.getBoundsInScreen(candidateBounds);
            if (current.isEnabled() && current.isClickable()) {
                if (isReasonableTapBounds(candidateBounds)) {
                    tapBounds.set(candidateBounds);
                    if (action == ACTION_NEXT && clickableFallback == null) {
                        clickableFallback = AccessibilityNodeInfo.obtain(current);
                    }
                }
                if (action == ACTION_SKIP
                        && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    current.recycle();
                    if (clickableFallback != null) clickableFallback.recycle();
                    return true;
                }
            }
            AccessibilityNodeInfo parent = current.getParent();
            current.recycle();
            current = parent;
        }

        if (!isReasonableTapBounds(tapBounds) || !isMasterEnabled()) {
            if (clickableFallback != null) clickableFallback.recycle();
            return false;
        }

        Path path = new Path();
        path.moveTo(tapBounds.centerX(), tapBounds.centerY());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 70))
                .build();

        boolean dispatched = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription description) {
                setDiagnostic(action == ACTION_NEXT
                        ? "ส่งการแตะปุ่มตอนถัดไปแล้ว"
                        : "ส่งการแตะปุ่มข้ามอินโทรแล้ว");
                handler.postDelayed(scanRunnable, 100L);
            }
            @Override
            public void onCancelled(GestureDescription description) {
                if (action == ACTION_NEXT) {
                    nextLastAttemptAt = 0L;
                    nextTapAttempts = Math.max(0, nextTapAttempts - 1);
                } else if (action == ACTION_SKIP) {
                    skipLatched = false;
                    skipAbsentSince = 0L;
                }
                setDiagnostic("Android ยกเลิกการแตะปุ่ม กำลังลองตรวจปุ่มอีกครั้ง");
                if (monitoringNetflix && isMasterEnabled()) {
                    handler.postDelayed(scanRunnable, 120L);
                }
            }
        }, handler);

        if (dispatched) {
            if (clickableFallback != null) clickableFallback.recycle();
            return true;
        }

        boolean fallbackAccepted = clickableFallback != null
                && clickableFallback.isEnabled()
                && clickableFallback.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (clickableFallback != null) clickableFallback.recycle();
        return fallbackAccepted;
    }

    private boolean isReasonableTapBounds(Rect bounds) {
        if (bounds == null || bounds.isEmpty()) return false;
        DisplayMetrics metrics = new DisplayMetrics();
        if (windowManager == null) windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (windowManager == null) return true;
        windowManager.getDefaultDisplay().getMetrics(metrics);
        long area = (long) bounds.width() * (long) bounds.height();
        long screenArea = (long) metrics.widthPixels * (long) metrics.heightPixels;
        return area > 0 && (screenArea <= 0 || area < screenArea * 0.55d);
    }

    private void cancelPendingAction(int action) {
        if (pendingAction == action) cancelPending();
    }

    private boolean isMasterEnabled() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_MASTER, true);
    }

    private boolean isFloatingEnabled() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_FLOATING, false);
    }

    private boolean isFeatureEnabled(String key, boolean fallback) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(key, fallback);
    }

    private int getDelay(String key, int fallback) {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getInt(key, fallback);
    }

    private void setDiagnostic(String message) {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (!message.equals(prefs.getString(KEY_DIAGNOSTIC, ""))) {
            prefs.edit().putString(KEY_DIAGNOSTIC, message).apply();
        }
    }

    private void showFloatingControl() {
        if (floatingView != null || !isFloatingEnabled()) return;
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        floatingView = new TextView(this);
        floatingView.setText("NF");
        floatingView.setTextColor(Color.WHITE);
        floatingView.setTextSize(11);
        floatingView.setGravity(Gravity.CENTER);
        floatingView.setPadding(dp(10), dp(8), dp(10), dp(8));
        floatingView.setBackground(pill(isMasterEnabled() ? Color.rgb(165, 25, 34) : Color.rgb(70, 78, 90)));
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        floatingParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        floatingParams.gravity = Gravity.TOP | Gravity.LEFT;

        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(metrics);
        int defaultX = Math.max(dp(12), metrics.widthPixels - dp(58));
        floatingParams.x = clamp(prefs.getInt("floating_x", defaultX), 0, Math.max(0, metrics.widthPixels - dp(48)));
        floatingParams.y = clamp(prefs.getInt("floating_y", dp(110)), 0, Math.max(0, metrics.heightPixels - dp(48)));

        floatingView.setOnTouchListener(this::handleFloatingTouch);
        try {
            windowManager.addView(floatingView, floatingParams);
        } catch (Exception ignored) {
            floatingView = null;
            floatingParams = null;
        }
    }

    private boolean handleFloatingTouch(View view, MotionEvent event) {
        if (floatingParams == null || windowManager == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownRawX = event.getRawX();
                touchDownRawY = event.getRawY();
                touchStartX = floatingParams.x;
                touchStartY = floatingParams.y;
                floatingDragged = false;
                return true;

            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - touchDownRawX;
                float dy = event.getRawY() - touchDownRawY;
                if (!floatingDragged && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                    floatingDragged = true;
                }
                if (floatingDragged) {
                    DisplayMetrics metrics = new DisplayMetrics();
                    windowManager.getDefaultDisplay().getMetrics(metrics);
                    int maxX = Math.max(0, metrics.widthPixels - view.getWidth());
                    int maxY = Math.max(0, metrics.heightPixels - view.getHeight());
                    floatingParams.x = clamp(touchStartX + Math.round(dx), 0, maxX);
                    floatingParams.y = clamp(touchStartY + Math.round(dy), 0, maxY);
                    try {
                        windowManager.updateViewLayout(view, floatingParams);
                    } catch (Exception ignored) { }
                }
                return true;

            case MotionEvent.ACTION_UP:
                if (floatingDragged) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putInt("floating_x", floatingParams.x)
                            .putInt("floating_y", floatingParams.y)
                            .apply();
                } else {
                    boolean enabled = !isMasterEnabled();
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_MASTER, enabled).apply();
                    if (!enabled) cancelPending();
                    updateFloatingAppearance();
                    setDiagnostic(enabled ? "เปิดระบบอัตโนมัติจากปุ่มลอย" : "ปิดระบบอัตโนมัติจากปุ่มลอย");
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                floatingDragged = false;
                return true;
            default:
                return true;
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void updateFloatingAppearance() {
        if (floatingView != null) {
            floatingView.setBackground(pill(isMasterEnabled()
                    ? Color.rgb(165, 25, 34) : Color.rgb(70, 78, 90)));
        }
    }

    private void hideFloatingControl() {
        if (floatingView != null && windowManager != null) {
            try {
                windowManager.removeView(floatingView);
            } catch (Exception ignored) { }
            floatingView = null;
            floatingParams = null;
        }
    }

    private GradientDrawable pill(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(24));
        drawable.setStroke(dp(1), Color.argb(90, 255, 255, 255));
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
    public boolean onUnbind(Intent intent) {
        handler.removeCallbacks(serviceHeartbeatRunnable);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_SERVICE_ACTIVE, false)
                .apply();
        setDiagnostic("Accessibility Service ถูกยกเลิกการเชื่อมต่อ");
        return super.onUnbind(intent);
    }

    @Override
    public void onInterrupt() {
        cancelPending();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(serviceHeartbeatRunnable);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_SERVICE_ACTIVE, false)
                .apply();
        cancelPending();
        handler.removeCallbacks(scanRunnable);
        handler.removeCallbacks(pollRunnable);
        handler.removeCallbacks(inactiveWindowRunnable);
        resetTikTokAdState();
        hideFloatingControl();
        super.onDestroy();
    }
}
