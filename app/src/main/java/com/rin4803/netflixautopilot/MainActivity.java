package com.rin4803.netflixautopilot;

import android.app.Activity;
import android.content.ComponentName;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.provider.Settings;
import android.text.TextUtils;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.TextView;
import android.widget.Toast;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;

public class MainActivity extends Activity {
    private static final String PREFS = "pilot_settings";
    private static final String KEY_MASTER = "master_enabled";
    private static final String KEY_SKIP = "skip_intro";
    private static final String KEY_NEXT = "next_episode";
    private static final String KEY_FLOATING = "floating_control";
    private static final String KEY_DIAGNOSTIC = "last_diagnostic";
    private static final String KEY_NODE_SUMMARY = "last_node_summary";
    private static final String KEY_NEXT_DELAY = "next_delay_ms";
    private static final String KEY_SKIP_DELAY = "skip_delay_ms";

    private TextView statusText;
    private final int bg = Color.rgb(17, 24, 39);
    private final int panel = Color.rgb(31, 41, 55);
    private final int muted = Color.rgb(183, 194, 208);
    private final int accent = Color.rgb(229, 9, 20);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applySafetyMigration();
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        buildScreen();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void applySafetyMigration() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getInt("safety_migration", 0) < 4) {
            // Keep the user's Auto Next choice, but migrate its delay to immediate.
            prefs.edit().putInt(KEY_NEXT_DELAY, 0)
                    .putInt("safety_migration", 4)
                    .apply();
        }
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(24), dp(20), dp(28));
        page.setBackgroundColor(bg);
        scroll.addView(page);

        TextView title = new TextView(this);
        title.setText("NF-SKIP");
        title.setTextColor(Color.WHITE);
        title.setTextSize(23);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        page.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("ระบบช่วยข้ามอินโทรและไปตอนถัดไปอัตโนมัติ");
        subtitle.setTextColor(muted);
        subtitle.setTextSize(14);
        subtitle.setPadding(0, dp(7), 0, dp(18));
        page.addView(subtitle);

        statusText = new TextView(this);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(14);
        statusText.setPadding(dp(14), dp(13), dp(14), dp(13));
        statusText.setBackground(round(panel, 14));
        page.addView(statusText);

        addCheck(page, "เปิดใช้งานระบบอัตโนมัติ", KEY_MASTER, true);
        addCheck(page, "ข้าม Skip Intro / Skip Recap", KEY_SKIP, true);
        addCheck(page, "เล่นตอนถัดไปอัตโนมัติ (เมื่อปุ่ม Netflix ปรากฏ)", KEY_NEXT, false);
        addCheck(page, "แสดงปุ่มลอย NF (ลากย้ายตำแหน่งได้)", KEY_FLOATING, false);
        addDescription(page, "ลากปุ่ม NF เพื่อย้ายตำแหน่งและปล่อยเพื่อบันทึก แตะหนึ่งครั้งเพื่อเปิดหรือปิดระบบอัตโนมัติ");

        addSectionTitle(page, "เวลาหน่วงก่อนกด");
        addDescription(page, "ตั้งเวลาหน่วงก่อนกดปุ่มตอนถัดไป หากเลือก “ทันที” ระบบจะกดทันทีที่พบปุ่ม Next ของ Netflix");

        addLabel(page, "ข้ามอินโทร");
        addDelaySpinner(page, new String[]{"ทันที", "1 วินาที", "2 วินาที", "3 วินาที"},
                new int[]{0, 1000, 2000, 3000}, KEY_SKIP_DELAY, 0);

        addLabel(page, "เล่นตอนถัดไป");
        addDelaySpinner(page, new String[]{"ทันที", "1 วินาที", "3 วินาที", "5 วินาที", "8 วินาที", "10 วินาที", "15 วินาที"},
                new int[]{0, 1000, 3000, 5000, 8000, 10000, 15000}, KEY_NEXT_DELAY, 0);

        Button accessibility = makeButton("เปิดการตั้งค่า Accessibility", accent);
        accessibility.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        page.addView(accessibility, buttonParams());

        Button backgroundAccess = makeButton("อนุญาตให้ NF-Skip ทำงานเบื้องหลัง", Color.rgb(55, 65, 81));
        backgroundAccess.setOnClickListener(v -> requestBackgroundRun());
        page.addView(backgroundAccess, buttonParams());
        addDescription(page, "บน vivo ให้เปิด Autostart และอนุญาต Background power consumption ของ NF-Skip ด้วย เพื่อไม่ให้ระบบประหยัดพลังงานหยุดบริการ");

        Button appSettings = makeButton("เปิดหน้าตั้งค่าแอป / Autostart", Color.rgb(55, 65, 81));
        appSettings.setOnClickListener(v -> openAppSettings());
        page.addView(appSettings, buttonParams());

        Button openNetflix = makeButton("เปิด Netflix", Color.rgb(55, 65, 81));
        openNetflix.setOnClickListener(v -> {
            try {
                Intent launch = getPackageManager().getLaunchIntentForPackage("com.netflix.mediaclient");
                if (launch == null) {
                    statusText.setText("ไม่พบหน้าเปิดแอป Netflix ตรวจสอบว่าติดตั้ง Netflix อยู่หรือไม่");
                    Toast.makeText(this, "ไม่พบแอป Netflix ในเครื่อง", Toast.LENGTH_LONG).show();
                    return;
                }
                launch.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(launch);
            } catch (ActivityNotFoundException | SecurityException error) {
                statusText.setText("เปิด Netflix ไม่สำเร็จ: " + error.getClass().getSimpleName());
                Toast.makeText(this, "เปิด Netflix ไม่สำเร็จ", Toast.LENGTH_LONG).show();
            }
        });
        page.addView(openNetflix, buttonParams());

        Button copyReport = makeButton("คัดลอกรายงานการตรวจจับ", Color.rgb(55, 65, 81));
        copyReport.setOnClickListener(v -> {
            String diagnostic = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString(KEY_DIAGNOSTIC, "ยังไม่มีข้อมูลการตรวจจับ");
            String nodes = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString(KEY_NODE_SUMMARY, "ยังไม่มีรายการ Accessibility nodes");
            String report = "NF-Skip diagnostic" + System.lineSeparator() + "ล่าสุด: " + diagnostic + System.lineSeparator() + System.lineSeparator() + "Nodes:" + System.lineSeparator() + nodes;
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("NF-Skip diagnostic", report));
                Toast.makeText(this, "คัดลอกรายงานแล้ว", Toast.LENGTH_SHORT).show();
            }
        });
        page.addView(copyReport, buttonParams());

        TextView note = new TextView(this);
        note.setText("Auto Next จะกดทันทีเมื่อพบปุ่มตอนถัดไปที่ Netflix แสดงอยู่ และตรวจซ้ำว่าปุ่มยังอยู่ก่อนแตะ หากต้องการใช้งานให้เปิด “เล่นตอนถัดไปอัตโนมัติ” ด้วย\n\nการป้องกันแอปถูกปิด: อนุญาตการทำงานเบื้องหลังในหน้านี้ และบน vivo เปิด Autostart + Background power consumption ให้ NF-Skip ด้วย การปิดหน้าต่าง NF-Skip ไม่จำเป็นต้องเปิดแอปค้างไว้ แต่ Android ยังต้องอนุญาต Accessibility Service อยู่");
        note.setTextColor(muted);
        note.setTextSize(12);
        note.setPadding(0, dp(17), 0, 0);
        page.addView(note);

        setContentView(scroll);
        refreshStatus();
    }

    private void requestBackgroundRun() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power != null && power.isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, "NF-Skip ได้รับอนุญาตไม่ให้จำกัดแบตเตอรี่แล้ว", Toast.LENGTH_LONG).show();
                openAppSettings();
                return;
            }
            try {
                Intent request = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                request.setData(Uri.parse("package:" + getPackageName()));
                startActivity(request);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Fall back to the normal app details page on vendor-modified Android.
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

    private CheckBox addCheck(LinearLayout parent, String label, String key, boolean defaultValue) {
        CheckBox check = new CheckBox(this);
        check.setText(label);
        check.setTextColor(Color.WHITE);
        check.setTextSize(15);
        check.setButtonTintList(android.content.res.ColorStateList.valueOf(accent));
        check.setPadding(dp(5), dp(9), dp(5), dp(9));
        check.setChecked(getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(key, defaultValue));
        check.setOnCheckedChangeListener((button, checked) -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(key, checked).apply();
            if (KEY_MASTER.equals(key)) refreshStatus();
        });
        parent.addView(check);
        return check;
    }

    private Spinner addDelaySpinner(LinearLayout parent, String[] labels, int[] values, String prefKey, int defaultValue) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        int selected = 0;
        int saved = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(prefKey, defaultValue);
        for (int i = 0; i < values.length; i++) if (values[i] == saved) selected = i;
        spinner.setSelection(selected);
        spinner.setBackground(round(Color.WHITE, 10));
        spinner.setPadding(dp(8), dp(3), dp(8), dp(3));
        spinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parentView, View view, int position, long id) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt(prefKey, values[position]).apply();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parentView) { }
        });
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, dp(48)));
        return spinner;
    }

    private void addSectionTitle(LinearLayout parent, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(Color.WHITE);
        label.setTextSize(17);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setPadding(0, dp(18), 0, dp(4));
        parent.addView(label);
    }

    private void addLabel(LinearLayout parent, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(Color.WHITE);
        label.setTextSize(14);
        label.setPadding(0, dp(12), 0, dp(6));
        parent.addView(label);
    }

    private void addDescription(LinearLayout parent, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(muted);
        label.setTextSize(12);
        label.setPadding(0, 0, 0, dp(5));
        parent.addView(label);
    }

    private Button makeButton(String label, int color) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(Color.WHITE);
        button.setTextSize(14);
        button.setBackground(round(color, 12));
        return button;
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(50));
        params.topMargin = dp(12);
        return params;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void refreshStatus() {
        if (statusText == null) return;
        boolean enabled = isAccessibilityEnabled();
        boolean master = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_MASTER, true);
        if (!enabled) statusText.setText("สถานะ: ยังไม่ได้เปิด Accessibility Service\nกดปุ่มด้านล่างเพื่อไปเปิดสิทธิ์ให้แอป");
        else if (!master) statusText.setText("สถานะ: Service พร้อมใช้งาน แต่ระบบอัตโนมัติปิดอยู่");
        else statusText.setText("สถานะ: พร้อมทำงาน · รอเปิด Netflix");
        String diagnostic = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_DIAGNOSTIC, "ยังไม่มีข้อมูลการตรวจจับ");
        statusText.append("\n\nตรวจจับล่าสุด: " + diagnostic);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            boolean unrestricted = power != null && power.isIgnoringBatteryOptimizations(getPackageName());
            statusText.append(unrestricted
                    ? "\nแบตเตอรี่: อนุญาตทำงานเบื้องหลังแล้ว"
                    : "\nแบตเตอรี่: ยังมีโอกาสถูกระบบหยุดทำงาน");
        }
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
