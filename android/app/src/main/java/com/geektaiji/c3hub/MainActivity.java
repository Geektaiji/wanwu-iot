package com.geektaiji.c3hub;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements BleLink.Listener {

    private static final int REQ_BLE_PERM = 101;
    private static final String PREFS = "c3hub";

    private static final int CH_NONE = 0, CH_BLE = 1, CH_HTTP = 2, CH_CLOUD = 3;

    /** 设备自带热点(SoftAP)的固定参数 */
    static final String AP_SSID = "C3-SensorHub";
    static final String AP_IP = "192.168.4.1";
    /** 更新清单与安装包的公开地址（下载站 /c3hub/* 已放开免登录） */
    static final String UPDATE_BASE = "https://dl.8-138-252-227.sslip.io/c3hub";
    /** 公网远程控制中继（设备长轮询出站，穿 NAT） */
    static final String CLOUD_BASE = "https://dl.8-138-252-227.sslip.io/c3relay";

    private final Handler ui = new Handler(Looper.getMainLooper());

    // 状态条
    private View dot;
    private TextView tvState, tvStateSub;

    // 温湿度
    private TextView tvTemp, tvHum, tvAge;

    // LED
    private Button btnLedOn, btnLedOff;
    private SeekBar sbLed;
    private TextView tvLedVal;

    // 电机
    private Button bMotFwd, bMotRev, bMotStop;
    private SeekBar sbMotor;
    private TextView tvMotorVal;

    // 连接
    private Button btnBle, btnProv, btnCloud;
    private TextView tvNoteBottom;
    private boolean autoSwitched = false;   /* 配网后是否已自动切到远程控制 */
    private long provSentAt = 0;            /* 最近一次下发配网指令的时刻 */
    /* 云端中继：设备 id + 访问 token，第一次通过 BLE/局域网连上设备时学会并持久化 */
    private String cloudId = "";
    private String cloudTok = "";
    private boolean cloudOnline = false;

    private BleLink ble;
    private SharedPreferences sp;

    private int channel = CH_NONE;
    private String httpBase = null;
    private int httpFails = 0;
    private boolean httpBusy = false;
    private boolean noteIsConnecting = false;   // 只有这条占位提示能被轮询结果清掉

    private boolean bleReady = false;
    private String bleAddr = "";
    private String bleName = "";
    private int bleTries = 0;
    private String bleMtu = "MTU 23";

    private HubState last = null;

    // 本地意图（乐观更新）
    private boolean ledOn = false;
    private int ledPwm = 80;
    private int motorDir = 0;
    private int motorPwm = 60;
    private long ledHold = 0, motorHold = 0;
    private boolean dragLed = false, dragMotor = false;

    // 状态条临时提示
    private String note = "";
    private boolean noteErr = false;

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        cloudId = sp.getString("cloudId", "");
        cloudTok = sp.getString("cloudTok", "");
        ble = new BleLink(this, this);
        buildUi();
        ledOn = true;
        ledPwm = 80;
        paintLed();
        paintMotor();
        refreshFromState();
        updateStatus();
        ui.postDelayed(ticker, 1000);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        if (ble != null) ble.disconnect();
        super.onDestroy();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateAge();
            updateStatus();
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------- UI

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(UiKit.BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        col.addView(buildStatusBar());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 14);
        body.setPadding(p, UiKit.dp(this, 10), p, UiKit.dp(this, 14));

        body.addView(buildTempCard(), UiKit.cardLp(this));
        body.addView(buildLedCard(), UiKit.cardLp(this));
        body.addView(buildMotorCard(), UiKit.cardLp(this));
        body.addView(buildConnCard(), UiKit.cardLp(this));

        tvNoteBottom = new TextView(this);
        tvNoteBottom.setTextSize(10);
        tvNoteBottom.setTextColor(UiKit.FAINT);
        tvNoteBottom.setGravity(Gravity.CENTER);
        tvNoteBottom.setPadding(0, UiKit.dp(this, 2), 0, 0);
        tvNoteBottom.setText("BLE 6e400001 · HTTP :80 · v" + BuildConfig.VERSION_NAME);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, UiKit.dp(this, 6), 0, 0);
        foot.addView(tvNoteBottom, UiKit.w(this, 1f));

        Button btnUpdate = UiKit.pill(this, "检查更新");
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 32));
        btnUpdate.setTextSize(11);
        foot.addView(btnUpdate, ulp);
        btnUpdate.setOnClickListener(v -> {
            android.util.Log.i("C3UI", "click btnUpdate");
            checkUpdate();
        });
        body.addView(foot);

        sv.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        applyStatusBarInset(root);
    }

    /** 让开状态栏（信号/电量那一栏）：把系统 inset 加到顶部内边距上。
     *  走 WindowInsets，兼容"系统已自动让位"和"强制全屏(edge-to-edge)"两种情况。 */
    private void applyStatusBarInset(final View root) {
        final int baseTop = root.getPaddingTop();
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int top;
            if (Build.VERSION.SDK_INT >= 30) {
                top = ins.getInsets(android.view.WindowInsets.Type.statusBars()
                        | android.view.WindowInsets.Type.displayCutout()).top;
            } else {
                top = ins.getSystemWindowInsetTop();
            }
            if (v.getPaddingTop() != baseTop + top) {
                v.setPadding(v.getPaddingLeft(), baseTop + top,
                        v.getPaddingRight(), v.getPaddingBottom());
            }
            return ins;
        });
        root.requestApplyInsets();
    }

    private View buildStatusBar() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF10151B);
        bar.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 11),
                UiKit.dp(this, 16), UiKit.dp(this, 11));

        dot = new View(this);
        dot.setBackground(UiKit.circle(this, UiKit.FAINT, 9));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                UiKit.dp(this, 9), UiKit.dp(this, 9));
        dlp.rightMargin = UiKit.dp(this, 10);
        bar.addView(dot, dlp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);

        tvState = UiKit.medium(this, 15, UiKit.TXT);
        tvState.setText("未连接");
        tvStateSub = UiKit.sub(this, "选择下方任一通道连接设备");
        tvStateSub.setTextSize(11);
        tvStateSub.setPadding(0, UiKit.dp(this, 2), 0, 0);
        tvStateSub.setMaxLines(3);

        texts.addView(tvState, UiKit.match(this));
        texts.addView(tvStateSub, UiKit.match(this));
        bar.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        wrap.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(UiKit.divider(this, UiKit.LINE));
        return wrap;
    }

    private View buildTempCard() {
        LinearLayout card = UiKit.card(this);
        card.addView(UiKit.label(this, "环境 · DHT11"), UiKit.match(this));

        LinearLayout row = UiKit.row(this);
        row.setPadding(0, UiKit.dp(this, 6), 0, 0);

        row.addView(metricBlock("温度", "°C", true), UiKit.w(this, 1f));

        View vdiv = new View(this);
        vdiv.setBackgroundColor(UiKit.LINE);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                Math.max(1, UiKit.dp(this, 1)), UiKit.dp(this, 44));
        vlp.leftMargin = UiKit.dp(this, 4);
        vlp.rightMargin = UiKit.dp(this, 16);
        vdiv.setLayoutParams(vlp);
        row.addView(vdiv);

        row.addView(metricBlock("湿度", "%", false), UiKit.w(this, 1f));
        card.addView(row, UiKit.match(this));

        tvAge = UiKit.sub(this, "等待设备数据…");
        tvAge.setPadding(0, UiKit.dp(this, 6), 0, 0);
        card.addView(tvAge, UiKit.match(this));
        return card;
    }

    private LinearLayout metricBlock(String caption, String unit, boolean temp) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.BOTTOM);

        TextView num = UiKit.big(this, 34);
        num.setText("--");
        // 单位并进同一个 TextView（缩小到 42%），数字自己独占整块宽度：
        // 大字号/窄屏下原来"数字 + 单位"两个 View 抢宽度，会把 28.3 挤掉
        num.setMaxLines(1);
        if (Build.VERSION.SDK_INT >= 26) {
            num.setAutoSizeTextTypeUniformWithConfiguration(14, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        if (temp) tvTemp = num; else tvHum = num;

        b.addView(num, UiKit.w(this, 1f));
        return b;
    }

    private View buildLedCard() {
        LinearLayout card = UiKit.card(this);
        LinearLayout head = UiKit.row(this);
        head.addView(UiKit.label(this, "LED 照明"), UiKit.w(this, 1f));
        tvLedVal = UiKit.medium(this, 13, UiKit.ACCENT);
        tvLedVal.setMaxLines(1);   // 大字号下不换行/不截断
        if (Build.VERSION.SDK_INT >= 26) {
            tvLedVal.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        tvLedVal.setText("80%");
        head.addView(tvLedVal, UiKit.wrap(this));
        card.addView(head, UiKit.match(this));

        LinearLayout btns = UiKit.row(this);
        btns.setPadding(0, UiKit.dp(this, 10), 0, 0);

        btnLedOn = UiKit.pill(this, "开");
        btnLedOff = UiKit.pill(this, "关");
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0,
                UiKit.dp(this, 38), 1f);
        l1.rightMargin = UiKit.dp(this, 8);
        btns.addView(btnLedOn, l1);
        btns.addView(btnLedOff, new LinearLayout.LayoutParams(0, UiKit.dp(this, 38), 1f));
        card.addView(btns, UiKit.match(this));

        LinearLayout srow = UiKit.row(this);
        srow.setPadding(0, UiKit.dp(this, 6), 0, 0);
        TextView lb = UiKit.sub(this, "亮度");
        lb.setTextSize(11);
        lb.setPadding(0, 0, UiKit.dp(this, 10), 0);
        srow.addView(lb, UiKit.wrap(this));

        sbLed = new SeekBar(this);
        sbLed.setMax(100);
        sbLed.setProgress(80);
        sbLed.setPadding(0, 0, 0, 0);
        srow.addView(sbLed, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(srow, UiKit.match(this));

        btnLedOn.setOnClickListener(v -> applyLed(true, ledPwm <= 0 ? 50 : ledPwm, true));
        btnLedOff.setOnClickListener(v -> applyLed(false, 0, true));
        sbLed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                if (!fromUser) return;
                ledPwm = prog;
                tvLedVal.setText(prog + "%");
                tvLedVal.setTextColor(prog > 0 ? UiKit.ACCENT : UiKit.DIM);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragLed = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragLed = false;
                int prog = sb.getProgress();
                applyLed(prog > 0, prog, true);
            }
        });
        return card;
    }

    private View buildMotorCard() {
        LinearLayout card = UiKit.card(this);
        LinearLayout head = UiKit.row(this);
        head.addView(UiKit.label(this, "电机"), UiKit.w(this, 1f));
        tvMotorVal = UiKit.medium(this, 13, UiKit.ACCENT);
        tvMotorVal.setMaxLines(1);   // 大字号下不换行/不截断
        if (Build.VERSION.SDK_INT >= 26) {
            tvMotorVal.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        }
        tvMotorVal.setText("停止");
        head.addView(tvMotorVal, UiKit.wrap(this));
        card.addView(head, UiKit.match(this));

        LinearLayout btns = UiKit.row(this);
        btns.setPadding(0, UiKit.dp(this, 10), 0, 0);
        bMotFwd = UiKit.pill(this, "正转");
        bMotRev = UiKit.pill(this, "反转");
        bMotStop = UiKit.pill(this, "停止");
        LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(0, UiKit.dp(this, 38), 1f);
        m1.rightMargin = UiKit.dp(this, 8);
        LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(0, UiKit.dp(this, 38), 1f);
        m2.rightMargin = UiKit.dp(this, 8);
        btns.addView(bMotFwd, m1);
        btns.addView(bMotRev, m2);
        btns.addView(bMotStop, new LinearLayout.LayoutParams(0, UiKit.dp(this, 38), 1f));
        card.addView(btns, UiKit.match(this));

        LinearLayout srow = UiKit.row(this);
        srow.setPadding(0, UiKit.dp(this, 6), 0, 0);
        TextView lb = UiKit.sub(this, "转速");
        lb.setTextSize(11);
        lb.setPadding(0, 0, UiKit.dp(this, 10), 0);
        srow.addView(lb, UiKit.wrap(this));

        sbMotor = new SeekBar(this);
        sbMotor.setMax(100);
        sbMotor.setProgress(0);
        srow.addView(sbMotor, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(srow, UiKit.match(this));

        bMotFwd.setOnClickListener(v -> applyMotor(1, motorPwm <= 0 ? 60 : motorPwm, true));
        bMotRev.setOnClickListener(v -> applyMotor(2, motorPwm <= 0 ? 60 : motorPwm, true));
        bMotStop.setOnClickListener(v -> applyMotor(0, motorPwm, true));   // 停转但保留设定百分比

        sbMotor.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                if (!fromUser) return;
                motorPwm = prog;
                if (prog > 0 && motorDir == 0) motorDir = 1;
                paintMotor();          // 统一由 paintMotor 决定文案，避免两处逻辑不一致
                UiKit.setPill(bMotFwd, motorDir == 1);
                UiKit.setPill(bMotRev, motorDir == 2);
                UiKit.setPill(bMotStop, motorDir == 0);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                dragMotor = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                dragMotor = false;
                int prog = sb.getProgress();
                if (prog == 0) applyMotor(0, 0, true);
                else applyMotor(motorDir == 0 ? 1 : motorDir, prog, true);
            }
        });
        return card;
    }

    private View buildConnCard() {
        LinearLayout card = UiKit.card(this);
        card.addView(UiKit.label(this, "连接"), UiKit.match(this));

        btnBle = UiKit.pill(this, "BLE 连接");
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 40));
        blp.topMargin = UiKit.dp(this, 10);
        card.addView(btnBle, blp);

        LinearLayout r2 = UiKit.row(this);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = UiKit.dp(this, 8);
        btnProv = UiKit.pill(this, "WiFi 配网");
        r2.addView(btnProv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 40)));
        card.addView(r2, r2lp);

        // 远程控制：走公网中继，手机在 4G / 别人家 WiFi 下都能控
        btnCloud = UiKit.pill(this, "远程控制");
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 40));
        clp2.topMargin = UiKit.dp(this, 8);
        card.addView(btnCloud, clp2);

        TextView hint = UiKit.sub(this,
                "配网：手机 WiFi 连 " + AP_SSID + "（无密码）→ 点 WiFi 配网 → 选家里 WiFi 填密码"
                        + " → 设备联网后热点自动关闭，之后手机在同一 WiFi 下远程控制");
        hint.setTextSize(11);
        hint.setLineSpacing(UiKit.dp(this, 2), 1f);
        hint.setPadding(0, UiKit.dp(this, 9), 0, 0);
        card.addView(hint, UiKit.match(this));

        btnBle.setOnClickListener(v -> {
            android.util.Log.i("C3UI", "click btnBle");
            startBleFlow();
        });
        btnCloud.setOnClickListener(v -> {
            android.util.Log.i("C3UI", "click btnCloud");
            startCloud();
        });
        btnProv.setOnClickListener(v -> {
            android.util.Log.i("C3UI", "click btnProv");
            startProvision();
        });
        return card;
    }

    // ------------------------------------------------------------ 状态渲染

    private void updateStatus() {
        int dotColor;
        String title, sub;

        if (!note.isEmpty()) {
            title = noteErr ? "无法继续" : "提示";
            sub = note;
            dotColor = noteErr ? UiKit.DANGER : UiKit.WARN;
        } else if (channel == CH_BLE) {
            if (bleReady) {
                title = "BLE 已连接";
                sub = bleName + " · " + bleMtu + " · 每 2 秒推送";
                dotColor = UiKit.ACCENT;
            } else if (bleTries > 0) {
                title = "BLE 重连中 " + bleTries + "/3";
                sub = bleAddr + " · 第 " + bleTries + " 次重连尝试";
                dotColor = UiKit.WARN;
            } else {
                title = "BLE 连接中…";
                sub = bleAddr;
                dotColor = UiKit.WARN;
            }
        } else if (channel == CH_CLOUD) {
            title = "远程控制" + (cloudOnline ? "（在线）" : "（设备离线）");
            if (httpFails >= 3) {
                sub = "中继连续失败 " + httpFails + " 次，仍在重试";
                dotColor = UiKit.DANGER;
            } else if (!cloudOnline) {
                sub = "已连到云端中继，但设备没上线（检查设备供电/WiFi）· id " + cloudId;
                dotColor = UiKit.WARN;
            } else {
                sub = "经云端中继 · 每 2 秒轮询 · id " + cloudId;
                dotColor = UiKit.ACCENT;
            }
        } else if (channel == CH_HTTP) {
            title = "WiFi " + httpBase.replace("http://", "").replace("https://", "");
            if (httpFails >= 3) {
                sub = httpBase + " · 连续失败 " + httpFails + " 次，仍在重试";
                dotColor = UiKit.DANGER;
            } else if (httpFails > 0) {
                sub = httpBase + " · 通讯失败，重试中";
                dotColor = UiKit.WARN;
            } else if (last == null) {
                sub = httpBase + " · 正在读取状态…";
                dotColor = UiKit.WARN;
            } else {
                sub = httpBase + " · 每 2 秒轮询";
                dotColor = UiKit.ACCENT;
            }
        } else {
            title = "未连接";
            sub = "选择下方任一通道连接设备";
            dotColor = UiKit.FAINT;
        }

        if (!title.equals(tvState.getText().toString())) tvState.setText(title);
        if (!sub.equals(tvStateSub.getText().toString())) tvStateSub.setText(sub);
        tvState.setTextColor(noteErr ? UiKit.DANGER : UiKit.TXT);
        tvStateSub.setTextColor(noteErr ? 0xFFE88A88 : UiKit.DIM);
        dot.setBackground(UiKit.circle(this, dotColor, 9));
    }

    private void updateAge() {
        if (last == null) {
            tvAge.setText(channel == CH_HTTP ? "正在读取 /api/status …" : "等待设备数据…");
            return;
        }
        int age = (int) ((SystemClock.elapsedRealtime() - last.stampMs) / 1000);
        if (!last.dhtOk) {
            tvAge.setText("DHT11 无读数（检查接线）· " + age + " 秒前收到状态");
        } else if (last.hasH && (last.h < 20 || last.h > 90)) {
            tvAge.setText("湿度 " + HubState.fmt1(last.h) + "% 超出 DHT11 量程(20~90%)"
                    + "：查探头是否贴近热源/缺 10K 上拉 · " + age + " 秒前");
        } else if (last.hasT && (last.t < 0 || last.t > 50)) {
            tvAge.setText("温度 " + HubState.fmt1(last.t) + "℃ 超出 DHT11 量程(0~50℃)"
                    + "：查探头与接线 · " + age + " 秒前");
        } else {
            String ssid = last.ssid == null ? "" : last.ssid;
            tvAge.setText("数据 " + age + " 秒前更新" + (ssid.isEmpty() ? "" : " · " + ssid));
        }
    }

    /** 数值 + 小号单位拼在一个 TextView 里，省掉一个抢宽度的子 View */
    private void setMetric(TextView v, String value, String unit) {
        if (v == null) return;
        if (value == null || "--".equals(value)) {
            v.setText("--");
            return;
        }
        android.text.SpannableString ss = new android.text.SpannableString(value + unit);
        int st = value.length(), en = ss.length();
        ss.setSpan(new android.text.style.RelativeSizeSpan(0.42f), st, en,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new android.text.style.ForegroundColorSpan(UiKit.DIM), st, en,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setText(ss);
    }

    private void refreshFromState() {
        // 从设备状态里学 id/token（BLE 或局域网都带），存下来给远程控制用
        if (last != null && last.id != null && !last.id.isEmpty()
                && last.tok != null && !last.tok.isEmpty()) {
            if (!last.id.equals(cloudId) || !last.tok.equals(cloudTok)) {
                cloudId = last.id;
                cloudTok = last.tok;
                sp.edit().putString("cloudId", cloudId).putString("cloudTok", cloudTok).apply();
                if (btnCloud != null) toast("已获取远程控制凭证");
            }
        }
        if (last == null) {
            setMetric(tvTemp, "--", "°C");
            setMetric(tvHum, "--", "%");
            updateAge();
            return;
        }
        setMetric(tvTemp, last.hasT ? HubState.fmt1(last.t) : "--", "°C");
        setMetric(tvHum, last.hasH ? HubState.fmt1(last.h) : "--", "%");

        long now = SystemClock.elapsedRealtime();
        if (now > ledHold) {
            ledOn = last.ledOn == 1;
            ledPwm = last.ledPwm;
            paintLed();
        }
        if (now > motorHold) {
            motorDir = last.motorDir;
            motorPwm = last.motorPwm;
            paintMotor();
        }
        updateAge();
    }

    private void paintLed() {
        UiKit.setPill(btnLedOn, ledOn);
        UiKit.setPill(btnLedOff, !ledOn);
        tvLedVal.setText(ledOn ? (ledPwm + "%") : "已关闭");
        tvLedVal.setTextColor(ledOn ? UiKit.ACCENT : UiKit.DIM);
        if (!dragLed) sbLed.setProgress(ledOn ? ledPwm : 0);
    }

    private void paintMotor() {
        UiKit.setPill(bMotFwd, motorDir == 1);
        UiKit.setPill(bMotRev, motorDir == 2);
        UiKit.setPill(bMotStop, motorDir == 0);
        if (motorDir == 0) {
            // 停着也显示设定值：用户上次调的速度不该凭空消失
            tvMotorVal.setText(motorPwm > 0 ? ("停止 · " + motorPwm + "%") : "停止");
            tvMotorVal.setTextColor(UiKit.DIM);
        } else {
            tvMotorVal.setText((motorDir == 1 ? "正转 " : "反转 ") + motorPwm + "%");
            tvMotorVal.setTextColor(UiKit.ACCENT);
        }
        if (!dragMotor) sbMotor.setProgress(motorPwm);
    }

    // -------------------------------------------------------------- 指令发送

    private void applyLed(boolean on, int pwm, boolean send) {
        ledOn = on;
        ledPwm = on ? Math.max(1, Math.min(100, pwm)) : 0;
        if (!on) ledPwm = 0;
        ledHold = SystemClock.elapsedRealtime() + 1500;
        paintLed();
        if (!send) return;
        try {
            JSONObject o = new JSONObject();
            o.put("cmd", "led");
            o.put("on", on ? 1 : 0);
            o.put("pwm", ledPwm);
            sendCommand(o, "/api/led");
        } catch (Exception e) {
            toast("指令构造失败");
        }
    }

    private void applyMotor(int dir, int pwm, boolean send) {
        motorDir = dir;
        motorPwm = Math.max(0, Math.min(100, pwm));   // 停止时保留设定值，不要归零
        motorHold = SystemClock.elapsedRealtime() + 1500;
        paintMotor();
        if (!send) return;
        try {
            JSONObject o = new JSONObject();
            o.put("cmd", "motor");
            o.put("dir", motorDir);
            o.put("pwm", motorPwm);
            sendCommand(o, "/api/motor");
        } catch (Exception e) {
            toast("指令构造失败");
        }
    }

    private void sendCommand(JSONObject body, String httpPath) {
        if (channel == CH_BLE && bleReady) {
            if (!ble.write(body)) {
                note = "BLE 写入失败，请重新连接";
                noteErr = true;
                updateStatus();
            } else {
                noteErr = false;
                note = "";
                updateStatus();
            }
            return;
        }
        if (channel == CH_HTTP && httpBase != null) {
            HttpLink.post(httpBase + httpPath, body.toString(), (code, resp, err) -> {
                if (code < 200 || code >= 300) {
                    toast("发送失败：" + (err != null ? friendly(err) : ("HTTP " + code)));
                }
            });
            return;
        }
        if (channel == CH_CLOUD && !cloudId.isEmpty()) {
            // 云端只认一套命令体，路径统一是 /app/<id>/cmd
            HttpLink.post(CLOUD_BASE + "/app/" + cloudId + "/cmd?tok=" + cloudTok,
                    body.toString(), (code, resp, err) -> {
                        if (code < 200 || code >= 300) {
                            toast("云端下发失败：" + (err != null ? friendly(err) : ("HTTP " + code)));
                        }
                    });
            return;
        }
        toast("还没有连接设备");
        note = "还没有连接设备，请先点 [BLE 连接] 或 [WiFi 直连]";
        noteErr = true;
        updateStatus();
    }

    // ---------------------------------------------------------------- BLE 流程

    private String[] neededBlePerms() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasBlePerms() {
        for (String p : neededBlePerms()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void startBleFlow() {
        if (!hasBlePerms()) {
            note = "正在请求蓝牙权限…";
            noteErr = false;
            updateStatus();
            requestPermissions(neededBlePerms(), REQ_BLE_PERM);
            return;
        }
        doScan();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_BLE_PERM) return;
        boolean all = res.length > 0;
        for (int r : res) if (r != PackageManager.PERMISSION_GRANTED) all = false;
        if (all) {
            note = "";
            doScan();
        } else {
            note = Build.VERSION.SDK_INT >= 31
                    ? "蓝牙权限被拒绝，无法扫描设备。请到 设置 → 应用 → 万物互联 → 权限 中允许“附近的设备”"
                    : "定位权限被拒绝，Android 11 及以下扫描 BLE 必须开启定位权限。请到 系统设置 中允许本应用的位置权限";
            noteErr = true;
            updateStatus();
        }
    }

    private void doScan() {
        note = "正在扫描附近的 BLE 设备（约 5 秒）…";
        noteErr = false;
        updateStatus();
        btnBle.setEnabled(false);
        ble.scan((list, err) -> {
            btnBle.setEnabled(true);
            if (err != null) {
                note = err;
                noteErr = true;
                updateStatus();
                return;
            }
            note = "";
            noteErr = false;
            updateStatus();
            if (list == null || list.isEmpty()) {
                new AlertDialog.Builder(this)
                        .setTitle("没有发现设备")
                        .setMessage("附近没有扫描到已命名的 BLE 设备。\n\n请确认：\n· 设备已上电且广播名称为 C3-SensorHub\n· 手机蓝牙已打开\n· 已授予定位/附近设备权限")
                        .setPositiveButton("重试", (d, w) -> startBleFlow())
                        .setNegativeButton("关闭", null)
                        .show();
                return;
            }
            String[] items = new String[list.size()];
            for (int i = 0; i < list.size(); i++) items[i] = list.get(i).label();
            new AlertDialog.Builder(this)
                    .setTitle("选择设备")
                    .setItems(items, (d, w) -> {
                        BleLink.Entry e = list.get(w);
                        connectBle(e);
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
    }

    private void connectBle(BleLink.Entry e) {
        if (channel == CH_HTTP) {
            ui.removeCallbacks(pollLoop);
            httpBusy = false;
        }
        channel = CH_BLE;
        bleAddr = e.addr;
        bleName = e.name;
        bleTries = 0;
        bleReady = false;
        note = "正在连接 " + e.name + " …";
        noteErr = false;
        updateStatus();
        ble.connect(e.addr, e.name);
    }

    @Override
    public void onBleConnecting(String addr) {
        channel = CH_BLE;
        bleReady = false;
        // 首次连接才显示"建立 GATT 连接"，重连时让状态条显示 "重连中 N/3"
        note = bleTries == 0 ? "正在建立 GATT 连接…" : "";
        noteErr = false;
        updateStatus();
    }

    @Override
    public void onBleReady(String name, int mtu) {
        bleReady = true;
        bleTries = 0;
        bleName = name;
        bleMtu = "MTU " + mtu;
        note = "";
        noteErr = false;
        updateStatus();
        toast("BLE 已连接：" + name);
    }

    @Override
    public void onBleStatus(HubState s) {
        last = s;
        // 配网成功后自动切到局域网（HTTP）——但只在"刚下发过配网指令"的 90 秒内，
        // 否则用户点 [BLE 连接] 就是想要 BLE，不能两秒后自己跳走
        boolean justProvisioned = provSentAt > 0
                && SystemClock.elapsedRealtime() - provSentAt < 90_000;
        if (!autoSwitched && justProvisioned && s.wifi == 1 && s.ip != null && !s.ip.isEmpty()
                && !"0.0.0.0".equals(s.ip) && channel == CH_BLE) {
            autoSwitched = true;
            note = "设备已联网 " + s.ip + "，已切换远程控制（手机需连同一个 WiFi）";
            noteErr = false;
            connectHttp(s.ip);
            return;
        }
        refreshFromState();
        updateStatus();
    }

    @Override
    public void onBleClosed(String reason) {
        boolean wasReady = bleReady;
        bleReady = false;
        if (channel != CH_BLE) {
            updateStatus();
            return;
        }
        if (bleTries >= 3 || bleAddr.isEmpty()) {
            note = bleTries >= 3
                    ? "已重连 3 次仍失败：" + reason + "。请重新扫描连接"
                    : reason;
            noteErr = true;
            updateStatus();
            return;
        }
        bleTries++;
        note = reason + " · 1 秒后第 " + bleTries + " 次重连";
        noteErr = true;
        updateStatus();
        final String a = bleAddr, n = bleName;
        ui.postDelayed(() -> {
            if (channel == CH_BLE && !bleReady) {
                ble.connect(a, n);
            }
        }, 1000);
    }

    @Override
    public void onBleNote(String msg) {
        bleMtu = msg;
        updateStatus();
    }

    // --------------------------------------------------------------- HTTP 流程

    private void showIpDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 20);
        box.setPadding(p, UiKit.dp(this, 8), p, 0);

        TextView lb = UiKit.sub(this, "设备 IP（可带端口，如 192.168.1.50:8080）");
        box.addView(lb, UiKit.match(this));

        final EditText et = new EditText(this);
        et.setHint("192.168.1.50");
        et.setTextColor(UiKit.TXT);
        et.setHintTextColor(UiKit.FAINT);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        et.setSingleLine(true);
        String saved = sp.getString("ip", "");
        et.setText(saved.isEmpty() ? AP_IP : saved.replace("http://", ""));
        et.setSelection(et.getText().length());
        box.addView(et, UiKit.match(this));

        new AlertDialog.Builder(this)
                .setTitle("WiFi 直连")
                .setView(box)
                .setPositiveButton("连接", (d, w) -> connectHttp(et.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 远程控制：走公网中继，设备通过长轮询主动取命令 */
    private void startCloud() {
        if (cloudId.isEmpty() || cloudTok.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("远程控制需要设备凭证")
                    .setMessage("第一次用，请先点 [BLE 连接] 连一次设备（几秒就够）。\n\n"
                            + "App 会从设备状态里自动取到设备 id 和访问 token 并存下来，"
                            + "之后在任何网络下都能远程控制。")
                    .setPositiveButton("好", null)
                    .show();
            return;
        }
        if (channel == CH_BLE && bleReady && ble != null) {
            ble.disconnect();
            bleReady = false;
        }
        channel = CH_CLOUD;
        cloudOnline = false;
        httpFails = 0;
        httpBusy = false;
        last = null;
        note = "正在连接云端中继 " + cloudId + " …";
        noteErr = false;
        noteIsConnecting = true;
        refreshFromState();
        updateStatus();
        startPolling();
    }

    private void connectHttp(String raw) {
        String base = HttpLink.normalize(raw);
        if (base.isEmpty()) {
            toast("请输入设备 IP");
            return;
        }
        try {
            new java.net.URL(base);
        } catch (Exception e) {
            note = "IP 格式不对：" + raw;
            noteErr = true;
            updateStatus();
            return;
        }
        if (channel == CH_BLE) {
            ble.disconnect();
            bleReady = false;
            bleAddr = "";
        }
        channel = CH_HTTP;
        httpBase = base;
        httpFails = 0;
        httpBusy = false;
        last = null;
        note = "正在连接 " + base + " …";
        noteErr = false;
        noteIsConnecting = true;
        sp.edit().putString("ip", base).apply();
        refreshFromState();
        updateStatus();
        startPolling();
    }

    private void startPolling() {
        ui.removeCallbacks(pollLoop);
        ui.post(pollLoop);
    }

    /** 当前通道要轮询的地址；局域网直连 或 云中继 */
    private String pollUrl() {
        if (channel == CH_HTTP && httpBase != null) return httpBase + "/api/status";
        if (channel == CH_CLOUD && !cloudId.isEmpty())
            return CLOUD_BASE + "/app/" + cloudId + "/status?tok=" + cloudTok;
        return null;
    }

    private final Runnable pollLoop = new Runnable() {
        @Override
        public void run() {
            final String url = pollUrl();
            if (url == null) return;
            if (httpBusy) {
                ui.postDelayed(this, 400);
                return;
            }
            httpBusy = true;
            final int ch = channel;
            HttpLink.get(url, (code, body, err) -> {
                httpBusy = false;
                if (channel != ch) return;
                if (code == 200 && body != null) {
                    try {
                        HubState s = (ch == CH_CLOUD) ? HubState.fromCloud(body) : HubState.fromHttp(body);
                        last = s;
                        httpFails = 0;
                        if (ch == CH_CLOUD) cloudOnline = true;
                        // 注意：这里不要清 note，否则"已下发配网""扫描失败"这类提示会被 2 秒轮询瞬间吞掉
                        refreshFromState();
                    } catch (Exception e) {
                        httpFails++;
                        if (ch == CH_CLOUD) cloudOnline = false;
                    }
                } else {
                    httpFails++;
                }
                // 首个结果到达后只清掉"正在连接 …"这条占位提示，
                // 不要动其它操作（配网/发送）留下的消息，否则会被 2 秒轮询一直吞掉
                if (noteIsConnecting) {
                    note = "";
                    noteErr = false;
                    noteIsConnecting = false;
                }
                updateStatus();
                if (channel == ch) ui.postDelayed(pollLoop, 2000);
            });
        }
    };

    // -------------------------------------------------------------- WiFi 配网

    private void startProvision() {
        android.util.Log.i("C3UI", "startProvision channel=" + channel + " httpBase=" + httpBase + " bleReady=" + bleReady);
        if (channel == CH_BLE && bleReady) {
            showProvisionDialog("", true);
            return;
        }
        if (channel == CH_HTTP && httpBase != null) {
            scanWifiOverHttp();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("WiFi 配网")
                .setMessage("1. 手机 WiFi 连「" + AP_SSID + "」，无需密码\n"
                        + "2. 回到这里点「开始扫描」\n"
                        + "3. 选家里的 WiFi、填密码\n"
                        + "4. 设备联网后热点自动关闭，手机切回自家 WiFi 即可远程控制")
                .setPositiveButton("开始扫描", (d, w) -> {
                    httpBase = "http://" + AP_IP;
                    channel = CH_HTTP;
                    httpFails = 0;
                    last = null;
                    note = "正在通过设备热点扫描…";
                    noteErr = false;
                    noteIsConnecting = false;
                    updateStatus();
                    scanWifiOverHttp();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void scanWifiOverHttp() {
        note = "正在扫描设备附近的热点…";
        noteErr = false;
        updateStatus();
        HttpLink.get(httpBase + "/api/scan", (code, body, err) -> {
            if (code != 200 || body == null) {
                note = "WiFi 扫描失败：" + (err != null ? friendly(err) : ("HTTP " + code));
                noteErr = true;
                updateStatus();
                return;
            }
            note = "";
            noteErr = false;
            updateStatus();
            final List<String> names = new ArrayList<>();
            final List<Integer> rssis = new ArrayList<>();
            try {
                JSONObject o = new JSONObject(body);
                JSONArray arr = o.optJSONArray("nets");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject n = arr.optJSONObject(i);
                        if (n == null) continue;
                        String ssid = n.optString("ssid", "");
                        if (ssid.isEmpty()) continue;
                        names.add(ssid);
                        rssis.add(n.optInt("rssi", 0));
                    }
                }
            } catch (Exception e) {
                note = "扫描结果解析失败";
                noteErr = true;
                updateStatus();
                return;
            }
            if (names.isEmpty()) {
                new AlertDialog.Builder(this)
                        .setTitle("没有扫描到热点")
                        .setMessage("设备回报的 WiFi 列表为空，可手动输入 SSID 配网。")
                        .setPositiveButton("手动输入", (d, w) -> showProvisionDialog("", false))
                        .setNegativeButton("关闭", null)
                        .show();
                return;
            }
            String[] items = new String[names.size()];
            for (int i = 0; i < names.size(); i++) {
                items[i] = names.get(i) + "    " + rssis.get(i) + " dBm";
            }
            new AlertDialog.Builder(this)
                    .setTitle("选择 WiFi")
                    .setItems(items, (d, w) -> showProvisionDialog(names.get(w), false))
                    .setNegativeButton("取消", null)
                    .show();
        });
    }

    private void showProvisionDialog(String presetSsid, boolean viaBle) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, 20);
        box.setPadding(p, UiKit.dp(this, 8), p, 0);

        TextView lb1 = UiKit.sub(this, viaBle ? "WiFi 名称（SSID）· 通过 BLE 下发" : "WiFi 名称（SSID）· 通过 HTTP 下发");
        box.addView(lb1, UiKit.match(this));

        final EditText etSsid = new EditText(this);
        etSsid.setHint("mywifi");
        etSsid.setTextColor(UiKit.TXT);
        etSsid.setHintTextColor(UiKit.FAINT);
        etSsid.setSingleLine(true);
        etSsid.setInputType(InputType.TYPE_CLASS_TEXT);
        if (!presetSsid.isEmpty()) {
            etSsid.setText(presetSsid);
            etSsid.setSelection(etSsid.getText().length());
        }
        box.addView(etSsid, UiKit.match(this));

        TextView lb2 = UiKit.sub(this, "WiFi 密码");
        lb2.setPadding(0, UiKit.dp(this, 10), 0, 0);
        box.addView(lb2, UiKit.match(this));

        final EditText etPass = new EditText(this);
        etPass.setHint("至少 8 位");
        etPass.setTextColor(UiKit.TXT);
        etPass.setHintTextColor(UiKit.FAINT);
        etPass.setSingleLine(true);
        etPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(etPass, UiKit.match(this));

        TextView tip = UiKit.sub(this, "设备会保存并重连该热点，成功后 IP 会变化。");
        tip.setTextSize(11);
        tip.setPadding(0, UiKit.dp(this, 10), 0, 0);
        box.addView(tip, UiKit.match(this));

        new AlertDialog.Builder(this)
                .setTitle("WiFi 配网")
                .setView(box)
                .setPositiveButton("发送", (d, w) -> {
                    String ssid = etSsid.getText().toString().trim();
                    String pass = etPass.getText().toString();
                    if (ssid.isEmpty()) {
                        toast("SSID 不能为空");
                        return;
                    }
                    sendWifi(ssid, pass, viaBle);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendWifi(String ssid, String pass, boolean viaBle) {
        try {
            JSONObject o = new JSONObject();
            o.put("cmd", "wifi");
            o.put("ssid", ssid);
            o.put("pass", pass);
            provSentAt = SystemClock.elapsedRealtime();   // 记下配网时刻，用于"配完自动切局域网"
            autoSwitched = false;
            if (viaBle && channel == CH_BLE && bleReady) {
                if (ble.write(o)) {
                    note = "已通过 BLE 下发配网：" + ssid + "，等待设备联网…";
                    noteErr = false;
                } else {
                    note = "BLE 下发配网失败";
                    noteErr = true;
                }
            } else if (channel == CH_HTTP && httpBase != null) {
                HttpLink.post(httpBase + "/api/wifi", o.toString(), (code, resp, err) -> {
                    if (code >= 200 && code < 300) {
                        note = "已下发配网：" + ssid + "，设备正在连接…";
                        noteErr = false;
                    } else {
                        note = "配网失败：" + (err != null ? friendly(err) : ("HTTP " + code));
                        noteErr = true;
                    }
                    updateStatus();
                });
                note = "已发送配网指令：" + ssid;
                noteErr = false;
            } else {
                note = "还没有连接设备，无法下发配网";
                noteErr = true;
            }
        } catch (Exception e) {
            note = "配网指令构造失败";
            noteErr = true;
        }
        updateStatus();
    }

    // ------------------------------------------------------------ 检查更新

    /** 检查更新：拉取免登录的 version.json，比较 versionCode。 */
    private void checkUpdate() {
        note = "正在检查更新…";
        noteErr = false;
        updateStatus();
        HttpLink.get(UPDATE_BASE + "/latest.json?t=" + System.currentTimeMillis(),
                (code, body, err) -> {
                    if (code != 200 || body == null) {
                        note = "检查更新失败：" + (err != null ? friendly(err) : ("HTTP " + code));
                        noteErr = true;
                        updateStatus();
                        return;
                    }
                    try {
                        JSONObject o = new JSONObject(body);
                        showUpdateDialog(o.optInt("versionCode", 0),
                                o.optString("versionName", ""),
                                o.optString("url", ""),
                                o.optString("notes", ""),
                                o.optLong("size", 0));
                    } catch (Exception e) {
                        note = "更新清单解析失败";
                        noteErr = true;
                        updateStatus();
                    }
                });
    }

    private void showUpdateDialog(final int vc, final String vn, final String url,
                                  final String notes, final long size) {
        note = "";
        noteErr = false;
        updateStatus();

        if (vc <= BuildConfig.VERSION_CODE) {
            new AlertDialog.Builder(this)
                    .setTitle("检查更新")
                    .setMessage("当前已是最新版本\n\n本机 v" + BuildConfig.VERSION_NAME
                            + "（" + BuildConfig.VERSION_CODE + "）\n服务器 v" + vn + "（" + vc + "）")
                    .setPositiveButton("好", null)
                    .show();
            return;
        }
        if (url.isEmpty()) {
            toast("更新清单缺少下载地址");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + vn)
                .setMessage((notes.isEmpty() ? "" : notes + "\n\n")
                        + (size > 0 ? "安装包 " + (size / 1024) + " KB\n" : "")
                        + "当前版本 v" + BuildConfig.VERSION_NAME)
                .setPositiveButton("下载安装", (d, w) -> startApkDownload(url))
                .setNegativeButton("稍后", null)
                .show();
    }

    private void startApkDownload(final String url) {
        note = "开始下载更新包…";
        noteErr = false;
        noteIsConnecting = false;
        updateStatus();

        new Thread(() -> {
            java.io.File out = new java.io.File(ApkProvider.dir(this), "c3-hub-update.apk");
            try {
                java.net.HttpURLConnection c =
                        (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.connect();
                int code = c.getResponseCode();
                if (code != 200 && code != 206) {
                    throw new java.io.IOException("HTTP " + code);
                }
                long total = c.getContentLength();
                java.io.InputStream in = c.getInputStream();
                java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                byte[] buf = new byte[16 * 1024];
                long got = 0;
                int n;
                int lastPct = -1;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    got += n;
                    int pct = total > 0 ? (int) (got * 100 / total) : -1;
                    if (pct != lastPct) {
                        lastPct = pct;
                        final String msg = "下载中 " + (got / 1024) + " KB"
                                + (total > 0 ? " / " + (total / 1024) + " KB（" + pct + "%）" : "");
                        ui.post(() -> {
                            note = msg;
                            noteErr = false;
                            updateStatus();
                        });
                    }
                }
                fos.close();
                in.close();
                c.disconnect();

                final long len = out.length();
                ui.post(() -> {
                    note = "下载完成（" + (len / 1024) + " KB），请在弹出的安装界面点「安装」";
                    noteErr = false;
                    updateStatus();
                    installApk(out);
                });
            } catch (final Exception e) {
                ui.post(() -> {
                    note = "下载失败：" + e.getMessage() + "，可直接用浏览器打开下载页";
                    noteErr = true;
                    updateStatus();
                    try {
                        startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse(url)));
                    } catch (Exception ignore) {
                        toast("下载失败：" + e.getMessage());
                    }
                });
            }
        }, "apk-dl").start();
    }

    /** 用系统安装器打开下载好的 APK（content:// + 临时授权，无需存储权限） */
    private void installApk(java.io.File apk) {
        android.net.Uri uri = android.net.Uri.parse("content://" + ApkProvider.AUTHORITY
                + "/" + apk.getName());
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                | android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            grantUriPermission("com.android.packageinstaller", uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (Exception e) {
            note = "打开安装界面失败：" + e.getMessage() + "（文件已存到应用目录）";
            noteErr = true;
            updateStatus();
        }
    }

    // ------------------------------------------------------------------ utils

    /** 把 Java 网络异常翻译成人话，不要直接把 SocketTimeoutException 甩给用户。 */
    private static String friendly(String err) {
        if (err == null || err.isEmpty()) return "未知错误";
        String e = err.toLowerCase(java.util.Locale.US);
        if (e.contains("timeout")) return "连接超时（设备无响应）";
        if (e.contains("refused")) return "连接被拒绝（端口不对？）";
        if (e.contains("unknownhost") || e.contains("unreachable") || e.contains("noroute"))
            return "网络不可达（手机和设备是否同一 WiFi？）";
        if (e.contains("malformedurl")) return "地址格式不对";
        return err.length() > 48 ? err.substring(0, 48) + "…" : err;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
