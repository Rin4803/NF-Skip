package com.rin4803.netflixautopilot;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final String PREFS = "pilot_settings";
    private static final String KEY_MASTER = "master_enabled";
    private static final String KEY_SKIP = "skip_intro";
    private static final String KEY_NEXT = "next_episode";
    private static final String KEY_TIKTOK_AD_SWIPE = "tiktok_ad_swipe";
    private static final String KEY_TIKTOK_DIAGNOSTIC = "last_tiktok_diagnostic";
    private static final String KEY_TIKTOK_NODE_SUMMARY = "last_tiktok_node_summary";
    private static final String KEY_FLOATING = "floating_control";
    private static final String KEY_DIAGNOSTIC = "last_diagnostic";
    private static final String KEY_NODE_SUMMARY = "last_node_summary";
    private static final String KEY_NEXT_DELAY = "next_delay_ms";
    private static final String KEY_SKIP_DELAY = "skip_delay_ms";
    private static final String KEY_SERVICE_ACTIVE = "service_active";
    private static final String KEY_SERVICE_HEARTBEAT = "service_heartbeat";

    private static final int BG = Color.rgb(13, 17, 27);
    private static final int CARD = Color.rgb(25, 33, 47);
    private static final int CARD_ALT = Color.rgb(32, 42, 58);
    private static final int MUTED = Color.rgb(170, 182, 199);
    private static final int WHITE = Color.WHITE;
    private static final int RED = Color.rgb(229, 9, 20);
    private static final int GREEN = Color.rgb(70, 190, 130);

    private TextView statusTitle;
    private TextView statusDetail;
    private LinearLayout advancedPanel;
    private LinearLayout diagnosticPanel;
    private Button advancedButton;
    private Button diagnosticButton;
    private Button accessibilityButton;
    private Button reconnectButton;
    private Button batteryButton;
    private TextView setupHelp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applySafetyMigration();
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().getDecorView().setSystemUiVisibility(0);
        buildScreen();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) refreshStatus();
    }

    private void applySafetyMigration() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        int migration = prefs.getInt("safety_migration", 0);
        if (migration < 6) {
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

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(22), dp(20), dp(30));
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));

        TextView brand = text("NF-SKIP", 28, WHITE, true);
        page.addView(brand);

        TextView subtitle = text("ตัวช่วย Netflix และปัดข้ามโฆษณา TikTok", 13, MUTED, false);
        LinearLayout.LayoutParams subtitleParams = wrap();
        subtitleParams.topMargin = dp(4);
        subtitleParams.bottomMargin = dp(18);
        page.addView(subtitle, subtitleParams);

        LinearLayout statusCard = card(page, CARD_ALT);
        statusTitle = text("กำลังตรวจสอบสถานะ…", 17, WHITE, true);
        statusCard.addView(statusTitle);
        statusDetail = text("สถานะสิทธิ์และการทำงานจะแสดงตรงนี้", 12, MUTED, false);
        LinearLayout.LayoutParams detailParams = wrap();
        detailParams.topMargin = dp(7);
        statusCard.addView(statusDetail, detailParams);

        TextView mainHeader = sectionTitle("การทำงานหลัก");
        page.addView(mainHeader, topMargin(dp(20)));

        LinearLayout mainCard = card(page, CARD);
        addSwitchRow(mainCard, "ระบบอัตโนมัติ", "สวิตช์หลัก เปิดหรือปิดการทำงานทั้งหมด", KEY_MASTER, true);
        addDivider(mainCard);
        addSwitchRow(mainCard, "ข้ามตอนต้น", "กด Skip Intro / Skip Recap ให้อัตโนมัติ", KEY_SKIP, true);
        addDivider(mainCard);
        addSwitchRow(mainCard, "เล่นตอนถัดไปอัตโนมัติ", "กดเฉพาะช่วงท้ายตอน เมื่อ Netflix แสดงปุ่มตอนถัดไป", KEY_NEXT, true);
        addDivider(mainCard);
        addSwitchRow(mainCard, "ปัดข้ามโฆษณา TikTok", "รอป้ายโฆษณาและช่วงข้ามได้ แล้วปัดขึ้นไปคลิปถัดไป", KEY_TIKTOK_AD_SWIPE, true);

        TextView quickHeader = sectionTitle("เริ่มใช้งาน");
        page.addView(quickHeader, topMargin(dp(20)));

        LinearLayout quickCard = card(page, CARD);
        accessibilityButton = makeButton("เปิดสิทธิ์ Accessibility", RED);
        accessibilityButton.setOnClickListener(v -> openAccessibilitySettings());
        quickCard.addView(accessibilityButton, buttonMatch());

        reconnectButton = makeButton("รีสตาร์ต Accessibility", CARD_ALT);
        reconnectButton.setOnClickListener(v -> openAccessibilitySettings());
        LinearLayout.LayoutParams reconnectParams = buttonMatch();
        reconnectParams.topMargin = dp(10);
        quickCard.addView(reconnectButton, reconnectParams);

        batteryButton = makeButton("อนุญาตทำงานเบื้องหลัง", CARD_ALT);
        batteryButton.setOnClickListener(v -> requestBackgroundRun());
        LinearLayout.LayoutParams batteryParams = buttonMatch();
        batteryParams.topMargin = dp(10);
        quickCard.addView(batteryButton, batteryParams);

        Button netflix = makeButton("เปิด Netflix", CARD_ALT);
        netflix.setOnClickListener(v -> openNetflix());
        LinearLayout.LayoutParams netflixParams = buttonMatch();
        netflixParams.topMargin = dp(10);
        quickCard.addView(netflix, netflixParams);

        setupHelp = text("รายการที่เปิดสิทธิ์แล้วจะหายไปจากหน้านี้โดยอัตโนมัติ", 12, MUTED, false);
        LinearLayout.LayoutParams helpParams = wrap();
        helpParams.topMargin = dp(11);
        quickCard.addView(setupHelp, helpParams);

        advancedButton = makeButton("การตั้งค่าเพิ่มเติม  ＋", CARD_ALT);
        LinearLayout.LayoutParams advancedButtonParams = buttonMatch();
        advancedButtonParams.topMargin = dp(20);
        page.addView(advancedButton, advancedButtonParams);

        advancedPanel = new LinearLayout(this);
        advancedPanel.setOrientation(LinearLayout.VERTICAL);
        advancedPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams advancedPanelParams = wrap();
        advancedPanelParams.topMargin = dp(10);
        page.addView(advancedPanel, advancedPanelParams);

        LinearLayout advancedCard = card(advancedPanel, CARD);
        addSwitchRow(advancedCard, "ปุ่มลอย NF", "แสดงปุ่มเล็กที่ลากย้ายตำแหน่งได้บน Netflix", KEY_FLOATING, false);
        addDivider(advancedCard);
        addText(advancedCard, "เวลาหน่วงก่อนข้ามอินโทร", 13, WHITE, true, dp(14), dp(10), 0, dp(5));
        addDelaySpinner(advancedCard,
                new String[]{"ทันที", "1 วินาที", "2 วินาที", "3 วินาที"},
                new int[]{0, 1000, 2000, 3000}, KEY_SKIP_DELAY, 0);
        addText(advancedCard, "เวลาหน่วงก่อนเล่นตอนถัดไป", 13, WHITE, true, 0, dp(15), 0, dp(5));
        addDelaySpinner(advancedCard,
                new String[]{"ทันที", "1 วินาที", "3 วินาที", "5 วินาที", "8 วินาที", "10 วินาที"},
                new int[]{0, 1000, 3000, 5000, 8000, 10000}, KEY_NEXT_DELAY, 0);
        Button appSettings = makeButton("เปิดหน้าตั้งค่าแอป / Autostart", CARD_ALT);
        LinearLayout.LayoutParams appSettingsParams = buttonMatch();
        appSettingsParams.topMargin = dp(14);
        advancedCard.addView(appSettings, appSettingsParams);
        appSettings.setOnClickListener(v -> openAppSettings());

        addText(advancedPanel,
                "เพื่อให้ทำงานได้นานขึ้นบน vivo: เปิด Autostart, ตั้ง Background power consumption เป็น Allow / Don't restrict และอย่ากด Force stop หรือใช้แอป Cleaner ปิด NF-Skip\n\nข้อจำกัด: vivo บางรุ่นมีระบบปิด Accessibility เองหลังใช้งานไประยะหนึ่ง ซึ่งแอปไม่สามารถสั่งเปิดสิทธิ์กลับเองได้ ต้องกลับมาเปิดจาก Settings ด้วยตนเอง",
                12, MUTED, false, dp(4), dp(10), dp(4), 0);

        diagnosticButton = makeButton("รายงานการตรวจจับ  ＋", CARD_ALT);
        LinearLayout.LayoutParams diagnosticButtonParams = buttonMatch();
        diagnosticButtonParams.topMargin = dp(12);
        page.addView(diagnosticButton, diagnosticButtonParams);

        diagnosticPanel = new LinearLayout(this);
        diagnosticPanel.setOrientation(LinearLayout.VERTICAL);
        diagnosticPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams diagnosticPanelParams = wrap();
        diagnosticPanelParams.topMargin = dp(9);
        page.addView(diagnosticPanel, diagnosticPanelParams);

        LinearLayout diagnosticCard = card(diagnosticPanel, CARD);
        addText(diagnosticCard, "หากปุ่มตอนถัดไปยังไม่ถูกกด ให้คัดลอกรายงานนี้แล้วส่งกลับมา เพื่อดูว่า Netflix เปิดเผยชื่อปุ่มอะไรให้ระบบอ่านได้", 12, MUTED, false, 0, 0, 0, dp(10));
        Button copyReport = makeButton("คัดลอกรายงาน", RED);
        diagnosticCard.addView(copyReport, buttonMatch());
        copyReport.setOnClickListener(v -> copyDiagnosticReport());

        advancedButton.setOnClickListener(v -> togglePanel(advancedPanel, advancedButton, "การตั้งค่าเพิ่มเติม"));
        diagnosticButton.setOnClickListener(v -> togglePanel(diagnosticPanel, diagnosticButton, "รายงานการตรวจจับ"));

        setContentView(scroll);
        refreshStatus();
    }

    private void togglePanel(LinearLayout panel, Button button, String title) {
        boolean show = panel.getVisibility() != View.VISIBLE;
        panel.setVisibility(show ? View.VISIBLE : View.GONE);
        button.setText(title + (show ? "  −" : "  ＋"));
    }

    private void addSwitchRow(LinearLayout parent, String title, String description, String key, boolean defaultValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(12), dp(2), dp(12));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labelsParams = new LinearLayout.LayoutParams(0, -2, 1f);
        row.addView(labels, labelsParams);

        TextView titleView = text(title, 15, WHITE, true);
        labels.addView(titleView);
        TextView descView = text(description, 11, MUTED, false);
        LinearLayout.LayoutParams descParams = wrap();
        descParams.topMargin = dp(3);
        labels.addView(descView, descParams);

        Switch toggle = new Switch(this);
        toggle.setShowText(false);
        toggle.setChecked(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(key, defaultValue));
        if (Build.VERSION.SDK_INT >= 21) {
            toggle.setThumbTintList(new android.content.res.ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{RED, Color.rgb(180, 188, 200)}));
            toggle.setTrackTintList(new android.content.res.ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                    new int[]{Color.rgb(150, 38, 45), Color.rgb(80, 90, 105)}));
        }
        toggle.setOnCheckedChangeListener((buttonView, checked) -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(key, checked).apply();
            refreshStatus();
        });
        LinearLayout.LayoutParams switchParams = new LinearLayout.LayoutParams(-2, -2);
        switchParams.leftMargin = dp(10);
        row.addView(toggle, switchParams);
        row.setOnClickListener(v -> toggle.setChecked(!toggle.isChecked()));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addDelaySpinner(LinearLayout parent, String[] labels, int[] values, String key, int defaultValue) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        int selected = 0;
        int saved = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(key, defaultValue);
        for (int i = 0; i < values.length; i++) if (values[i] == saved) selected = i;
        spinner.setSelection(selected);
        spinner.setBackground(round(Color.rgb(239, 242, 247), 10));
        spinner.setPadding(dp(10), dp(3), dp(10), dp(3));
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parentView, View view, int position, long id) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(key, values[position]).apply();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parentView) { }
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(46));
        parent.addView(spinner, params);
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException error) {
            Toast.makeText(this, "เปิดหน้าตั้งค่า Accessibility ไม่สำเร็จ", Toast.LENGTH_LONG).show();
        }
    }

    private void requestBackgroundRun() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power != null && power.isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, "อนุญาตไม่จำกัดแบตเตอรี่แล้ว", Toast.LENGTH_SHORT).show();
                openAppSettings();
                return;
            }
            try {
                Intent request = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                request.setData(Uri.parse("package:" + getPackageName()));
                startActivity(request);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Some vendor Android builds do not expose the per-app request screen.
            }
        }
        openAppSettings();
    }

    private void openAppSettings() {
        try {
            Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            settings.setData(Uri.parse("package:" + getPackageName()));
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException error) {
            Toast.makeText(this, "เปิดหน้าตั้งค่าแอปไม่สำเร็จ", Toast.LENGTH_LONG).show();
        }
    }

    private void openNetflix() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.netflix.mediaclient");
            if (launch == null) {
                Toast.makeText(this, "ไม่พบแอป Netflix ในเครื่อง", Toast.LENGTH_LONG).show();
                return;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(launch);
        } catch (ActivityNotFoundException | SecurityException error) {
            Toast.makeText(this, "เปิด Netflix ไม่สำเร็จ", Toast.LENGTH_LONG).show();
        }
    }

    private void copyDiagnosticReport() {
        String diagnostic = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_DIAGNOSTIC, "ยังไม่มีข้อมูลการตรวจจับ");
        String nodes = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_NODE_SUMMARY, "ยังไม่มีรายการ Accessibility nodes");
        String tiktokDiagnostic = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_TIKTOK_DIAGNOSTIC, "ยังไม่มีข้อมูล TikTok");
        String tiktokNodes = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_TIKTOK_NODE_SUMMARY, "ยังไม่มีรายการ TikTok Accessibility nodes");
        String report = "NF-Skip diagnostic" + System.lineSeparator()
                + "Latest: " + diagnostic + System.lineSeparator()
                + System.lineSeparator() + "Netflix Accessibility nodes:" + System.lineSeparator() + nodes
                + System.lineSeparator() + System.lineSeparator() + "TikTok latest: " + tiktokDiagnostic
                + System.lineSeparator() + System.lineSeparator() + "TikTok Accessibility nodes:"
                + System.lineSeparator() + tiktokNodes;
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("NF-Skip diagnostic", report));
            Toast.makeText(this, "คัดลอกรายงานแล้ว", Toast.LENGTH_SHORT).show();
        }
    }

    private LinearLayout card(LinearLayout parent, int color) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(15), dp(5), dp(15), dp(14));
        card.setBackground(round(color, 17));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        parent.addView(card, params);
        return card;
    }

    private void addDivider(LinearLayout parent) {
        View divider = new View(this);
        divider.setBackgroundColor(Color.rgb(52, 63, 80));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(1));
        parent.addView(divider, params);
    }

    private TextView sectionTitle(String value) {
        return text(value, 16, WHITE, true);
    }

    private void addText(LinearLayout parent, String value, int size, int color, boolean bold,
                         int left, int top, int right, int bottom) {
        TextView view = text(value, size, color, bold);
        view.setPadding(left, top, right, bottom);
        parent.addView(view, wrap());
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setIncludeFontPadding(true);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button makeButton(String label, int color) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(WHITE);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setMinHeight(dp(48));
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setBackground(round(color, 12));
        return button;
    }

    private LinearLayout.LayoutParams buttonMatch() {
        return new LinearLayout.LayoutParams(-1, dp(50));
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private LinearLayout.LayoutParams topMargin(int margin) {
        LinearLayout.LayoutParams params = wrap();
        params.topMargin = margin;
        return params;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void refreshStatus() {
        if (statusTitle == null || statusDetail == null) return;

        boolean accessibility = isAccessibilityEnabled();
        boolean batteryAllowed = isBatteryUnrestricted();
        boolean serviceAlive = isServiceHeartbeatFresh();

        if (accessibilityButton != null) {
            accessibilityButton.setVisibility(accessibility ? View.GONE : View.VISIBLE);
        }
        if (reconnectButton != null) {
            reconnectButton.setVisibility(accessibility && !serviceAlive ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) reconnectButton.getLayoutParams();
            params.topMargin = dp(10);
            reconnectButton.setLayoutParams(params);
        }
        if (batteryButton != null) {
            batteryButton.setVisibility(batteryAllowed ? View.GONE : View.VISIBLE);
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) batteryButton.getLayoutParams();
            params.topMargin = (accessibility && !serviceAlive) || batteryAllowed ? dp(10) : dp(10);
            batteryButton.setLayoutParams(params);
        }
        if (setupHelp != null) {
            if (accessibility && !serviceAlive) {
                setupHelp.setText("สิทธิ์เปิดอยู่ แต่ Service ไม่ตอบสนอง ลองรีสตาร์ต Accessibility");
            } else if (accessibility && batteryAllowed) {
                setupHelp.setText("ตั้งค่าสิทธิ์หลักครบแล้ว หากระบบปิด Accessibility ภายหลัง ปุ่มเปิดสิทธิ์จะกลับมาแสดงที่นี่");
            } else if (accessibility) {
                setupHelp.setText("Accessibility เปิดแล้ว เหลืออนุญาตการทำงานเบื้องหลัง");
            } else if (batteryAllowed) {
                setupHelp.setText("อนุญาตแบตเตอรี่แล้ว เหลือเปิด Accessibility");
            } else {
                setupHelp.setText("เปิดสิทธิ์ทั้งสองรายการ เมื่อเปิดแล้วปุ่มจะหายไปเอง");
            }
        }

        boolean master = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_MASTER, true);
        boolean skip = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SKIP, true);
        boolean next = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_NEXT, false);
        boolean tiktokSwipe = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_TIKTOK_AD_SWIPE, true);

        if (!accessibility) {
            statusTitle.setText("ต้องเปิดสิทธิ์ Accessibility");
            statusTitle.setTextColor(Color.rgb(255, 190, 90));
        } else if (!serviceAlive) {
            statusTitle.setText("สิทธิ์เปิดอยู่ · กำลังรอ Accessibility Service");
            statusTitle.setTextColor(Color.rgb(255, 190, 90));
        } else if (!master) {
            statusTitle.setText("ระบบอัตโนมัติปิดอยู่");
            statusTitle.setTextColor(MUTED);
        } else {
            statusTitle.setText("NF-Skip พร้อมทำงาน");
            statusTitle.setTextColor(GREEN);
        }

        StringBuilder detail = new StringBuilder();
        detail.append("ข้ามอินโทร: ").append(skip ? "เปิด" : "ปิด")
                .append("  ·  เล่นตอนถัดไป: ").append(next ? "เปิด" : "ปิด")
                .append("\nปัดข้ามโฆษณา TikTok: ").append(tiktokSwipe ? "เปิด" : "ปิด");
        String diagnostic = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_DIAGNOSTIC, "รอเปิด Netflix");
        detail.append("\nตรวจจับล่าสุด: ").append(diagnostic);
        detail.append("\nAccessibility Service: ").append(serviceAlive ? "เชื่อมต่ออยู่" : (accessibility ? "ยังไม่มีสัญญาณการเชื่อมต่อ" : "ปิดอยู่"));
        detail.append("\nแบตเตอรี่: ").append(batteryAllowed ? "ไม่จำกัด" : "ยังอาจถูกจำกัด");
        statusDetail.setText(detail.toString());
    }

    private boolean isBatteryUnrestricted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        return power != null && power.isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean isServiceHeartbeatFresh() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean active = prefs.getBoolean(KEY_SERVICE_ACTIVE, false);
        long heartbeat = prefs.getLong(KEY_SERVICE_HEARTBEAT, 0L);
        return active && heartbeat > 0L && System.currentTimeMillis() - heartbeat < 35000L;
    }

    private boolean isAccessibilityEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        ComponentName expected = new ComponentName(this, NetflixPilotService.class);
        TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
        splitter.setString(enabled);
        while (splitter.hasNext()) {
            ComponentName component = ComponentName.unflattenFromString(splitter.next());
            if (expected.equals(component)) return true;
        }
        return false;
    }
}
