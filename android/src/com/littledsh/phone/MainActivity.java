package com.littledsh.phone;

import android.app.Activity;
import android.app.DownloadManager;
import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.ContentValues;
import android.media.MediaScannerConnection;
import android.provider.MediaStore;
import android.util.Base64;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * DSH Phone 2.0
 *
 * 设计目标：
 *  1. 页面与电脑端 Web GUI 完全同构——用固定桌面宽度渲染（默认 1024，可切 1280/自适应），
 *     不在页面里注入任何隐藏、改样式的补丁。
 *  2. 手机横屏是一等公民：旋转不重建 Activity、不重载页面，控制面板在横屏走右侧抽屉，竖屏走底部卡片。
 *  3. 连接默认走 Tailscale（MagicDNS 优先，失败回落 100.x IP），也保留局域网自动发现。
 *  4. 原生外壳只做三件事：启动连接页、页面加载状态、右侧滑出的控制面板。
 */
public class MainActivity extends Activity {

    /* ------------------------------- 常量 ------------------------------- */

    private static final String PREFS = "dsh-phone";
    private static final String KEY_URL = "url";
    private static final String KEY_WIDTH = "pageWidth";
    private static final String KEY_ORIENT = "orient";

    private static final String DEFAULT_HOST = "";
    private static final String DEFAULT_IP = "";
    private static final String DEFAULT_PORT = "8788";
    private static final String VERSION = "2.11";
    private static final int PAGE_WIDTH_MIN = 360;
    private static final int PAGE_WIDTH_MAX = 1600;

    private static final int REQ_FILE = 1001;

    private static final int C_BG = 0xFFF5F7FA;
    private static final int C_SURFACE = 0xFFFFFFFF;
    private static final int C_SURFACE2 = 0xFFEEF1F5;
    private static final int C_BORDER = 0xFFE3E8EF;
    private static final int C_TEXT = 0xFF1A1D23;
    private static final int C_MUTED = 0xFF647084;
    private static final int C_DIM = 0xFF97A1B0;
    private static final int C_ACCENT = 0xFF0E8CA8;
    private static final int C_ACCENT_SOFT = 0x1A0E8CA8;
    private static final int C_GREEN = 0xFF16A36A;
    private static final int C_RED = 0xFFD64545;

    /* ------------------------------- 状态 ------------------------------- */

    private FrameLayout root;
    private WebView web;
    private ProgressBar bar;
    private View setup;
    private View panel;
    private View splash;
    private View handle;
    private TextView splashStatus;
    private TextView setupStatus;
    private TextView connectButton;
    private EditText addressInput;
    private EditText pinInput;
    private ValueCallback<Uri[]> fileCallback;

    private String homeUrl = "";
    private boolean pageReady = false;
    private long lastBack = 0L;
    private int crashCount = 0;
    private long crashAt = 0L;

    private int insetLeft, insetTop, insetRight, insetBottom, insetTopPad;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /* ------------------------------ 生命周期 ------------------------------ */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF0B0E13));
        getWindow().getDecorView().setBackgroundColor(0xFF0B0E13);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0E13);
        setContentView(root);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                applyInsets(insets);
                return insets;
            }
        });

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.GONE);
        if (Build.VERSION.SDK_INT >= 21 && bar.getProgressDrawable() != null) {
            bar.getProgressDrawable().setColorFilter(C_ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2), Gravity.TOP));

        String saved = prefs().getString(KEY_URL, "");
        if (!handleConnectIntent(getIntent())) {
            if (saved == null || saved.isEmpty()) {
                showSetup(null, null);
            } else {
                open(saved, false);
            }
        }

        root.post(new Runnable() {
            @Override
            public void run() {
                enterImmersive();
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleConnectIntent(intent);
    }

    /** 扫码（dsh-phone://connect?url=...&pin=...）或系统相机 deep link 进来时直接连接。 */
    private boolean handleConnectIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        if (!"dsh-phone".equals(data.getScheme())) return false;
        String url = data.getQueryParameter("url");
        String pin = data.getQueryParameter("pin");
        if (url == null || url.trim().isEmpty()) return false;
        String norm = normalize(url);
        prefs().edit().putString(KEY_URL, norm).apply();
        open(withPin(norm, pin == null ? "" : pin), true);
        return true;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersive();
    }

    @Override
    public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        if (root.getRootWindowInsets() != null) applyInsets(root.getRootWindowInsets());
        if (panel != null) closePanel();
        if (web != null) {
            final String w = prefs().getString(KEY_WIDTH, "auto");
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (web != null) {
                        // 桥接脚本已经在页面里；旋转后主动调一次，防止个别 WebView 不重算媒体查询。
                        web.evaluateJavascript("(function(){try{if(window.__dshPhoneSetWidth)window.__dshPhoneSetWidth('"
                                + w + "');}catch(e){}})();", null);
                    }
                    applyWallpaperFill();
                }
            }, 320);
        }
        if (setup != null) {
            // 旋转后重建连接页，保留用户已经输入的内容。
            String a = addressInput == null ? null : addressInput.getText().toString();
            String p = pinInput == null ? null : pinInput.getText().toString();
            showSetup(a, p);
        }
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        destroyWeb();
        super.onDestroy();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /* ------------------------------ 全屏沉浸 ------------------------------ */

    private void enterImmersive() {
        Window window = getWindow();
        View decor = window.getDecorView();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);

        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(lp);
        }

        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            window.setStatusBarColor(0xFF0B0E13);
            window.setNavigationBarColor(0xFF0B0E13);
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.setSystemBarsAppearance(0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
            }
        } else {
            window.setStatusBarColor(0xFF0B0E13);
            window.setNavigationBarColor(0xFF0B0E13);
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
        }
    }

    /** 只避开刘海/挖孔和输入法，页面本身仍然铺满。 */
    private void applyInsets(WindowInsets insets) {
        int l = 0, t = 0, r = 0, b = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
            l = cut.left; t = cut.top; r = cut.right; b = cut.bottom;
            int ime = insets.getInsets(WindowInsets.Type.ime()).bottom;
            if (ime > b) b = ime;
        } else if (Build.VERSION.SDK_INT >= 28) {
            DisplayCutout cut = insets.getDisplayCutout();
            if (cut != null) {
                l = cut.getSafeInsetLeft();
                t = cut.getSafeInsetTop();
                r = cut.getSafeInsetRight();
                b = cut.getSafeInsetBottom();
            }
        }
        // 设置页需要避开挖孔；进入 Web 页面后整页铺满，顶部挖孔区域也交给页面绘制，
        // 不然竖屏顶端会留一条和页面背景不同的色带。
        int topPad = (setup != null) ? t : 0;
        if (l != insetLeft || t != insetTop || r != insetRight || b != insetBottom
                || topPad != insetTopPad) {
            insetLeft = l; insetTop = t; insetRight = r; insetBottom = b;
            insetTopPad = topPad;
            // 横屏时挖孔/刘海常落在左侧，留安全边会露出一条白边；忽略左右，让页面铺满。
            root.setPadding(0, topPad, 0, b);
        }
    }

    /* ------------------------------- 小工具 ------------------------------- */

    private int dp(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private TextView tv(String text, float sp, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        return v;
    }

    private TextView tvMedium(String text, float sp, int color) {
        TextView v = tv(text, sp, color);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }

    private GradientDrawable bg(int color, float radiusDp) {
        return bg(color, radiusDp, 0);
    }

    private GradientDrawable bg(int color, float radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    private Drawable ripple(int maskColor, Drawable content) {
        return new RippleDrawable(ColorStateList.valueOf(maskColor), content, null);
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    private void space(LinearLayout parent, int hDp) {
        View v = new View(this);
        parent.addView(v, lp(1, dp(hDp)));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void hideKeyboard() {
        View focus = getCurrentFocus();
        if (focus == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    /* ------------------------------- 连接页 ------------------------------- */

    private void showSetup(String presetAddress, String presetPin) {
        String keepAddress = presetAddress;
        String keepPin = presetPin;
        if (keepAddress == null && addressInput != null) {
            keepAddress = addressInput.getText().toString();
        }
        if (keepPin == null && pinInput != null) {
            keepPin = pinInput.getText().toString();
        }
        if (keepAddress == null || keepAddress.trim().isEmpty()) {
            String saved = prefs().getString(KEY_URL, "");
            keepAddress = (saved != null && !saved.isEmpty()) ? saved : "";
        }
        if (keepPin == null) keepPin = "";

        destroyWeb();
        closePanel();
        root.removeAllViews();
        root.setBackgroundColor(C_BG);
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2), Gravity.TOP));

        final String defaultAddress = "";
        final String savedUrl = prefs().getString(KEY_URL, "");

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(C_BG);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(this);
        boolean land = isLandscape();
        content.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        content.setPadding(dp(land ? 46 : 24), dp(26), dp(land ? 46 : 24), dp(26));

        /* ----- 品牌区 ----- */
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setGravity(land ? Gravity.START : Gravity.CENTER_HORIZONTAL);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        brand.addView(icon, new LinearLayout.LayoutParams(dp(land ? 84 : 76), dp(land ? 84 : 76)));

        TextView title = tvMedium("DSH Phone", land ? 34 : 29, C_TEXT);
        title.setLetterSpacing(0.01f);
        title.setPadding(0, dp(16), 0, dp(4));
        brand.addView(title);

        TextView role = tv("DeepSeek Harness · 随身终端", 13, C_MUTED);
        brand.addView(role);

        LinearLayout tags = new LinearLayout(this);
        tags.setOrientation(LinearLayout.HORIZONTAL);
        tags.setPadding(0, dp(14), 0, 0);
        tags.addView(tag("Tailscale 直连"));
        View tagGap = new View(this);
        tags.addView(tagGap, lp(dp(8), dp(1)));
        tags.addView(tag("与电脑同构"));
        brand.addView(tags);

        TextView brandNote = tv("页面就是电脑上的那一套：同样的侧栏、同样的会话、同样的输入框。\n横屏时按桌面宽度整页铺开。",
                12, C_DIM);
        brandNote.setLineSpacing(dp(3), 1f);
        brandNote.setPadding(0, dp(18), 0, 0);
        brand.addView(brandNote);

        LinearLayout.LayoutParams brandLp = land
                ? lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.95f)
                : lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (land) brandLp.rightMargin = dp(38);
        content.addView(brand, brandLp);

        /* ----- 表单卡片 ----- */
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(22), dp(22), dp(20));
        card.setBackground(bg(C_SURFACE, 22, C_BORDER));
        card.setElevation(dp(10));

        TextView cardTitle = tvMedium("连接到电脑", 19, C_TEXT);
        card.addView(cardTitle);

        TextView cardSub = tv("第一次连接：点下面的「扫一扫」，扫电脑屏幕上的二维码。之后打开 App 会自动连。", 12, C_MUTED);
        cardSub.setLineSpacing(dp(2), 1f);
        cardSub.setPadding(0, dp(5), 0, dp(18));
        card.addView(cardSub);

        card.addView(fieldLabel("电脑地址"));
        addressInput = new EditText(this);
        addressInput.setText(keepAddress);
        addressInput.setHint("http://电脑地址:" + DEFAULT_PORT + "/");
        addressInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        addressInput.setSingleLine(true);
        addressInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        addressInput.setTextColor(C_TEXT);
        addressInput.setHintTextColor(C_DIM);
        addressInput.setSingleLine(false);
        addressInput.setMaxLines(2);
        addressInput.setHorizontallyScrolling(false);
        addressInput.setBackground(bg(C_BG, 13, C_BORDER));
        addressInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        card.addView(addressInput, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View addrHintGap = new View(this);
        card.addView(addrHintGap, lp(1, dp(7)));
        TextView addrHint = tv("Tailscale 填 MagicDNS 名字即可，失败会自动回落 100.x IP。", 11, C_DIM);
        card.addView(addrHint);

        if (savedUrl != null && !savedUrl.isEmpty()
                && !savedUrl.equals(defaultAddress)
                && !savedUrl.equals(keepAddress)) {
            TextView last = tv("上次连接：" + savedUrl, 11, C_ACCENT);
            last.setPadding(0, dp(8), 0, 0);
            last.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addressInput.setText(savedUrl);
                    refreshSetupStatus(savedUrl);
                }
            });
            card.addView(last);
        }

        space(card, 16);
        card.addView(fieldLabel("配对码"));
        pinInput = new EditText(this);
        pinInput.setText(keepPin);
        pinInput.setHint("6 位数字");
        pinInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        pinInput.setSingleLine(true);
        pinInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        pinInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        pinInput.setTextColor(C_TEXT);
        pinInput.setHintTextColor(C_DIM);
        pinInput.setGravity(Gravity.CENTER);
        pinInput.setLetterSpacing(0.45f);
        pinInput.setBackground(bg(C_BG, 13, C_BORDER));
        pinInput.setPadding(dp(14), dp(11), dp(14), dp(11));
        card.addView(pinInput, lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView pinHint = tv("扫码会自动填；手动连接时按电脑窗口里的配对码填。Tailscale 内网可留空。", 11, C_DIM);
        pinHint.setPadding(0, dp(7), 0, 0);
        card.addView(pinHint);

        space(card, 18);
        TextView scanBig = tvMedium("扫一扫，连接电脑", 16, C_BG);
        scanBig.setGravity(Gravity.CENTER);
        scanBig.setBackground(ripple(0x553CC8E6, bg(C_ACCENT, 14)));
        scanBig.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showScanner();
            }
        });
        card.addView(scanBig, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        space(card, 12);
        TextView orDivider = tv("— 或手动填写 —", 11, C_DIM);
        orDivider.setGravity(Gravity.CENTER);
        card.addView(orDivider);

        space(card, 12);
        connectButton = tvMedium("连接", 16, C_BG);
        connectButton.setGravity(Gravity.CENTER);
        connectButton.setBackground(ripple(0x553CC8E6, bg(C_ACCENT, 14)));
        connectButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doConnect();
            }
        });
        card.addView(connectButton, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        space(card, 10);
        LinearLayout secondary = new LinearLayout(this);
        secondary.setOrientation(LinearLayout.HORIZONTAL);

        TextView scan = tv("自动发现", 13, C_TEXT);
        scan.setGravity(Gravity.CENTER);
        scan.setBackground(ripple(0x11000000, bg(0x00000000, 13, C_BORDER)));
        scan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                discover();
            }
        });
        secondary.addView(scan, lp(0, dp(44), 1f));

        View secGap = new View(this);
        secondary.addView(secGap, lp(dp(10), dp(1)));

        TextView paste = tv("粘贴地址", 13, C_TEXT);
        paste.setGravity(Gravity.CENTER);
        paste.setBackground(ripple(0x11000000, bg(0x00000000, 13, C_BORDER)));
        paste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteAddress();
            }
        });
        secondary.addView(paste, lp(0, dp(44), 1f));
        card.addView(secondary);

        setupStatus = tv("", 11, C_MUTED);
        setupStatus.setGravity(Gravity.CENTER);
        setupStatus.setPadding(0, dp(12), 0, 0);
        card.addView(setupStatus);

        LinearLayout.LayoutParams cardLp = land
                ? lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f)
                : lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (!land) cardLp.topMargin = dp(24);
        content.addView(card, cardLp);

        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setup = scroll;
        root.addView(setup, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (root.getRootWindowInsets() != null) applyInsets(root.getRootWindowInsets());

        refreshSetupStatus(stripQuery(normalize(keepAddress)));
    }

    private TextView tag(String text) {
        TextView t = tv(text, 11, C_ACCENT);
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        t.setBackground(bg(C_ACCENT_SOFT, 8));
        return t;
    }

    private TextView fieldLabel(String text) {
        TextView v = tv(text, 11, C_MUTED);
        v.setLetterSpacing(0.08f);
        v.setPadding(dp(2), 0, 0, dp(7));
        return v;
    }

    private void doConnect() {
        if (addressInput == null) return;
        if (connectButton != null && !connectButton.isEnabled()) return;
        String typed = addressInput.getText().toString().trim();
        String pin = pinInput == null ? "" : pinInput.getText().toString().trim();
        if (typed.isEmpty()) {
            toast("先填电脑地址");
            return;
        }
        if (!pin.isEmpty() && pin.length() != 6) {
            toast("配对码是 6 位数字");
            return;
        }
        hideKeyboard();
        final String base = normalize(typed);
        final String fPin = pin;
        connectButton.setEnabled(false);
        connectButton.setText("连接中…");
        setupStatus.setText("正在检测桥接…");

        new Thread(new Runnable() {
            @Override
            public void run() {
                final String chosen = chooseReachable(base, typed);
                final boolean ok = probeCode(chosen) > 0;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (connectButton != null) {
                            connectButton.setEnabled(true);
                            connectButton.setText("连接");
                        }
                        if (!ok && setupStatus != null) {
                            setupStatus.setText("没探测到桥接，仍然尝试连接…");
                        }
                        open(withPin(chosen, fPin), true);
                    }
                });
            }
        }).start();
    }

    private void pasteAddress() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            toast("剪贴板里没有内容");
            return;
        }
        ClipData cd = cm.getPrimaryClip();
        if (cd == null || cd.getItemCount() == 0) return;
        CharSequence text = cd.getItemAt(0).coerceToText(this);
        if (text == null || text.length() == 0) return;
        addressInput.setText(text.toString().trim());
        refreshSetupStatus(normalize(text.toString()));
    }

    /* ------------------------------- 扫码连接 ------------------------------- */

    private View scannerOverlay;
    private WebView scannerWeb;

    private void showScanner() {
        if (scannerOverlay != null) return;
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 2002);
            return;
        }
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xE6000000);

        WebView scanView = new WebView(this);
        WebSettings ws = scanView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        scanView.setBackgroundColor(0xFF000000);
        scanView.addJavascriptInterface(new ScanBridge(), "DSHScanner");
        scanView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        request.grant(request.getResources());
                    }
                });
            }
        });
        scanView.loadUrl("file:///android_asset/scan.html");
        overlay.addView(scanView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scannerOverlay = overlay;
        scannerWeb = scanView;
    }

    private void closeScanner() {
        if (scannerOverlay != null) {
            root.removeView(scannerOverlay);
            scannerOverlay = null;
        }
        if (scannerWeb != null) {
            scannerWeb.destroy();
            scannerWeb = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 2002) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showScanner();
            } else {
                toast("需要相机权限才能扫码");
            }
        }
    }

    private class ScanBridge {
        @JavascriptInterface
        public void onScan(final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    closeScanner();
                    if (text == null) return;
                    String raw = text.trim();
                    String first = raw;
                    String pinValue = "";
                    final List<String> candidates = new ArrayList<String>();
                    if (raw.startsWith("dsh-phone://")) {
                        try {
                            Uri u = Uri.parse(raw);
                            String q = u.getQueryParameter("url");
                            String alt = u.getQueryParameter("alt");
                            String p = u.getQueryParameter("pin");
                            if (p != null) pinValue = p;
                            if (q != null) first = q;
                            if (alt != null) {
                                for (String s : alt.split(",")) {
                                    String t = s.trim();
                                    if (!t.isEmpty()) candidates.add(t);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    if (first.isEmpty()) {
                        toast("二维码里没有地址");
                        return;
                    }
                    candidates.add(0, first);
                    final String pinCode = pinValue;
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            String chosen = normalize(candidates.get(0));
                            for (String cand : candidates) {
                                String norm = normalize(cand);
                                if (probeCode(norm) > 0) {
                                    chosen = norm;
                                    break;
                                }
                            }
                            final String finalUrl = chosen;
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    prefs().edit().putString(KEY_URL, finalUrl).apply();
                                    open(withPin(finalUrl, pinCode), true);
                                }
                            });
                        }
                    }).start();
                }
            });
        }

        @JavascriptInterface
        public void close() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    closeScanner();
                }
            });
        }
    }

    private void refreshSetupStatus(final String base) {
        if (setupStatus == null || base.isEmpty()) return;
        setupStatus.setText("桥接检测中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int code = probeCode(base);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (setupStatus != null) {
                            if (code == 401) {
                                setupStatus.setText("桥接在线 · 这个地址需要配对码");
                            } else if (code > 0) {
                                setupStatus.setText("桥接在线 · Tailscale 免配对码，直接连接");
                            } else {
                                setupStatus.setText("没探测到桥接 · 确认电脑端 DSH 和桥接窗口都开着");
                            }
                        }
                    }
                });
            }
        }).start();
    }

    /* ------------------------------- 局域网发现 ------------------------------- */

    private void discover() {
        if (setupStatus == null) return;
        setupStatus.setText("正在搜索同一 WiFi 下的电脑…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String found = null;
                DatagramSocket sock = null;
                try {
                    sock = new DatagramSocket();
                    sock.setBroadcast(true);
                    sock.setSoTimeout(2600);
                    byte[] ping = "DSH-PHONE-DISCOVER".getBytes("UTF-8");
                    InetAddress all = InetAddress.getByName("255.255.255.255");
                    sock.send(new DatagramPacket(ping, ping.length, all, 8788));
                    byte[] buf = new byte[1024];
                    long end = System.currentTimeMillis() + 2600;
                    while (System.currentTimeMillis() < end) {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        sock.receive(p);
                        String text = new String(p.getData(), 0, p.getLength(), "UTF-8");
                        JSONObject o = new JSONObject(text);
                        if ("dsh-phone".equals(o.optString("app"))) {
                            found = "http://" + o.optString("host") + ":" + o.optInt("port", 8788) + "/";
                            break;
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (sock != null) sock.close();
                }
                final String result = found;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (setupStatus == null) return;
                        if (result == null) {
                            setupStatus.setText("没搜到。Tailscale 连法请直接填 MagicDNS 地址。");
                        } else {
                            addressInput.setText(result);
                            setupStatus.setText("找到：" + result);
                        }
                    }
                });
            }
        }).start();
    }

    /* ------------------------------- 页面外壳 ------------------------------- */

    private void open(String rawUrl, boolean fromSetup) {
        final String url = normalize(rawUrl);
        homeUrl = stripQuery(url);
        prefs().edit().putString(KEY_URL, homeUrl).apply();

        closePanel();
        if (setup != null) {
            root.removeView(setup);
            setup = null;
        }
        root.setBackgroundColor(0xFF0B0E13);
        if (root.getRootWindowInsets() != null) applyInsets(root.getRootWindowInsets());
        if (addressInput != null) addressInput = null;
        if (pinInput != null) pinInput = null;
        if (setupStatus != null) setupStatus = null;

        destroyWeb();
        pageReady = false;

        web = new WebView(this);
        web.setBackgroundColor(0xFF0B0E13);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " DSHPhone/" + VERSION);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.addJavascriptInterface(new DownloadBridge(), "DSHNative");
        // 让桥接知道手机想要的页面宽度；auto = 竖屏自适应 / 横屏 1024。
        CookieManager.getInstance().setCookie(originOf(homeUrl),
                "dshw=" + prefs().getString(KEY_WIDTH, "auto"));

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                bar.setVisibility(View.VISIBLE);
                bar.setProgress(0);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                bar.setVisibility(View.GONE);
                pageReady = true;
                // viewport 已由桥接在 HTML 层注入；这里只装下载桥和壁纸铺满。
                installDownloadBridge();
                applyWallpaperFill();
                if (handle != null) handle.setVisibility(View.VISIBLE);
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        hideSplash();
                    }
                }, 420);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                // 只处理主文档错误；子资源失败（脚本/图片/字体）不弹整页错误。
                if (request.isForMainFrame()) {
                    showError(String.valueOf(error.getDescription()));
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (view != web) return true;
                // 渲染进程崩溃时不能复用旧 WebView，销毁后按当前地址重建。
                String url = view.getUrl();
                recoverWeb(url == null || url.isEmpty() ? homeUrl : url);
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int progress) {
                bar.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
                bar.setProgress(progress);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(Intent.createChooser(i, "选择文件"), REQ_FILE);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });

        web.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                try {
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    String cookie = CookieManager.getInstance().getCookie(url);
                    if (cookie != null && !cookie.isEmpty()) {
                        r.addRequestHeader("Cookie", cookie);
                        r.addRequestHeader("User-Agent", userAgent);
                    }
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                            android.webkit.URLUtil.guessFileName(url, contentDisposition, mimeType));
                    ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
                    toast("开始下载");
                } catch (Exception e) {
                    toast("下载失败：" + e.getMessage());
                }
            }
        });

        root.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildHandle();
        showSplash();
        web.loadUrl(url);
        if (fromSetup) hideKeyboard();
    }

    private boolean handleUrl(Uri u) {
        String scheme = u.getScheme() == null ? "" : u.getScheme();
        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (sameHost(u.toString())) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, u));
            } catch (Exception ignored) {
            }
            return true;
        }
        if ("dshphone".equals(scheme)) {
            showSetup(homeUrl, "");
            return true;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {
        }
        return true;
    }

    private boolean sameHost(String url) {
        try {
            URL a = new URL(homeUrl);
            URL b = new URL(url);
            return a.getHost() != null && a.getHost().equalsIgnoreCase(b.getHost())
                    && a.getPort() == b.getPort();
        } catch (Exception e) {
            return false;
        }
    }

    /** 首屏 viewport 由桥接 HTML 重写层注入；这个方法只处理用户在面板里改宽度。 */
    private void applyViewportValue(String v) {
        if (web == null) return;
        CookieManager.getInstance().setCookie(originOf(homeUrl), "dshw=" + v);
        String meta = "auto".equals(v)
                ? "width=device-width, initial-scale=1"
                : "width=" + v + ", user-scalable=no";
        String js = "(function(){try{"
                + "var m=document.querySelector('meta[name=\"viewport\"]');"
                + "if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}"
                + "if(window.__dshPhoneSetWidth){window.__dshPhoneSetWidth('" + v + "');}"
                + "if('" + v + "'!=='auto'){m.setAttribute('content','" + meta + "');}"
                + "else if(!window.__dshPhoneSetWidth){m.setAttribute('content','" + meta + "');}"
                + "}catch(e){}})();";
        web.evaluateJavascript(js, null);
    }

    private String originOf(String url) {
        try {
            URL u = new URL(url);
            return u.getProtocol() + "://" + u.getHost() + ":" + u.getPort() + "/";
        } catch (Exception e) {
            return url;
        }
    }

    /** blob:/data: 下载：DownloadListener 看不到这两种协议，只能在 DOM 里抓。 */
    private void installDownloadBridge() {
        if (web == null) return;
        String js = "(function(){if(window.__dshPhoneDlBound)return;window.__dshPhoneDlBound=true;"
                + "document.addEventListener('click',function(e){"
                + "var t=e.target;var a=t&&t.closest?t.closest('a'):null;if(!a)return;"
                + "var href=a.getAttribute('href')||'';if(!/^(blob:|data:)/i.test(href))return;"
                + "var name=a.getAttribute('download')||'dsh-download';"
                + "e.preventDefault();e.stopPropagation();"
                + "if(href.indexOf('data:')===0){try{window.DSHNative.saveDataUrl(name,href);}catch(x){}return;}"
                + "fetch(href).then(function(r){return r.blob();}).then(function(b){"
                + "var fr=new FileReader();fr.onload=function(){try{window.DSHNative.saveDataUrl(name,String(fr.result));}catch(x){}};fr.readAsDataURL(b);"
                + "}).catch(function(){});"
                + "},true);})();";
        web.evaluateJavascript(js, null);
    }

    /** 渲染进程崩溃：旧 WebView 不能复用，销毁后按原地址重建。 */
    private void recoverWeb(String url) {
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        if (handle != null) {
            root.removeView(handle);
            handle = null;
        }
        pageReady = false;
        long now = System.currentTimeMillis();
        if (now - crashAt > 60000L) {
            crashAt = now;
            crashCount = 0;
        }
        crashCount++;
        if (crashCount > 3) {
            showError("页面渲染进程反复崩溃，请刷新或重新设置。");
            return;
        }
        final String target = (url == null || url.isEmpty()) ? homeUrl : url;
        ui.post(new Runnable() {
            @Override
            public void run() {
                open(target, false);
            }
        });
    }

    /**
     * 壁纸铺满：只动 #dsh-wallpaper-engine-layer 这一层，不碰页面其它任何元素。
     * 横竖屏切换时 WebView 会 resize，但壁纸插件不一定重新计算，这里强制它始终
     * 以整页视口为容器；图片/视频用 cover，live 壁纸的 iframe 直接拉满，
     * 视频壁纸复用插件原来的 <video>（不新建第二个解码器）。
     */
    private void applyWallpaperFill() {
        if (web == null) return;
        String js = "(function(){try{"
                + "var L=document.getElementById('dsh-wallpaper-engine-layer');if(!L)return;"
                + "var fix=function(){try{"
                + "var s=L.style;"
                + "s.setProperty('position','fixed','important');"
                + "s.setProperty('left','0','important');s.setProperty('top','0','important');"
                + "s.setProperty('right','0','important');s.setProperty('bottom','0','important');"
                + "s.setProperty('width','100%','important');s.setProperty('height','100%','important');"
                + "s.setProperty('overflow','hidden','important');s.setProperty('z-index','-2','important');"
                + "var k=L.querySelectorAll('img,video,canvas,iframe');"
                + "for(var i=0;i<k.length;i++){var e=k[i],q=e.style;"
                + "q.setProperty('position','absolute','important');"
                + "q.setProperty('left','0','important');q.setProperty('top','0','important');"
                + "q.setProperty('width','100%','important');q.setProperty('height','100%','important');"
                + "if(e.tagName==='IMG'||e.tagName==='VIDEO'){q.setProperty('object-fit','cover','important');}"
                + "if(e.tagName==='IFRAME'){q.setProperty('border','0','important');}"
                + "}"
                + "var v=L.querySelector('video');"
                + "if(v){v.muted=true;v.loop=true;v.setAttribute('playsinline','');"
                + "var p=v.play();if(p&&p.catch)p.catch(function(){});}"
                + "var c=L.querySelector('canvas');if(v&&c){c.style.setProperty('display','none','important');}"
                + "}catch(e){}};"
                + "fix();"
                + "if(!window.__dshPhoneWpBound){window.__dshPhoneWpBound=true;window.addEventListener('resize',fix);}"
                + "if(window.__dshPhoneWpTimer)clearInterval(window.__dshPhoneWpTimer);"
                + "var n=0;window.__dshPhoneWpTimer=setInterval(function(){fix();n++;"
                + "if(n>60){clearInterval(window.__dshPhoneWpTimer);window.__dshPhoneWpTimer=null;}},250);"
                + "}catch(e){}})();";
        web.evaluateJavascript(js, null);
    }

    private void destroyWeb() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.stopLoading();
            web.destroy();
            web = null;
        }
        if (handle != null) {
            root.removeView(handle);
            handle = null;
        }
        pageReady = false;
    }

    /* ------------------------------- 启动屏 ------------------------------- */

    private void showSplash() {
        hideSplashNow();
        FrameLayout layer = new FrameLayout(this);
        GradientDrawable splashBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFF8FBFD, 0xFFE6F2F7});
        layer.setBackground(splashBg);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        box.addView(icon, new LinearLayout.LayoutParams(dp(92), dp(92)));

        TextView name = tvMedium("DSH", 22, C_TEXT);
        name.setPadding(0, dp(16), 0, dp(4));
        name.setGravity(Gravity.CENTER);
        box.addView(name);

        ProgressBar spin = new ProgressBar(this);
        spin.setIndeterminate(true);
        if (spin.getIndeterminateDrawable() != null) {
            spin.getIndeterminateDrawable().setColorFilter(C_ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        spinLp.topMargin = dp(20);
        spinLp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(spin, spinLp);

        layer.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        splash = layer;
        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (splash != null && splashStatus != null) {
                    splashStatus.setText("网络有点慢…确认电脑端桥接和 Tailscale 都在线");
                }
            }
        }, 18000);
    }

    private void hideSplash() {
        if (splash == null) return;
        final View s = splash;
        splash = null;
        splashStatus = null;
        s.animate().alpha(0f).setDuration(260).withEndAction(new Runnable() {
            @Override
            public void run() {
                root.removeView(s);
            }
        }).start();
    }

    private void hideSplashNow() {
        if (splash != null) {
            root.removeView(splash);
            splash = null;
            splashStatus = null;
        }
    }

    private void showError(String detail) {
        hideSplashNow();
        if (web != null) web.setVisibility(View.INVISIBLE);

        FrameLayout layer = new FrameLayout(this);
        layer.setBackgroundColor(C_BG);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(28), dp(28), dp(28));

        TextView title = tvMedium("连不上电脑", 22, C_TEXT);
        title.setGravity(Gravity.CENTER);
        box.addView(title);

        TextView d = tv(detail == null ? "" : detail, 12, C_MUTED);
        d.setGravity(Gravity.CENTER);
        d.setPadding(0, dp(10), 0, dp(18));
        box.addView(d);

        TextView tips = tv("检查三件事：\n1. 电脑上的 DSH 桌面版开着\n2. 桥接窗口（start-bridge）开着\n3. 手机 Tailscale 已打开，电脑在线", 12, C_MUTED);
        tips.setLineSpacing(dp(4), 1f);
        box.addView(tips);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(22), 0, 0);

        TextView retry = tvMedium("重试", 14, C_BG);
        retry.setGravity(Gravity.CENTER);
        retry.setBackground(ripple(0x553CC8E6, bg(C_ACCENT, 12)));
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                root.removeView(layer);
                if (web != null) {
                    web.setVisibility(View.VISIBLE);
                    showSplash();
                    web.reload();
                }
            }
        });
        row.addView(retry, lp(dp(110), dp(46)));

        View gap = new View(this);
        row.addView(gap, lp(dp(10), dp(1)));

        TextView cfg = tv("重新设置", 14, C_TEXT);
        cfg.setGravity(Gravity.CENTER);
        cfg.setBackground(ripple(0x11000000, bg(0x00000000, 12, C_BORDER)));
        cfg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSetup(null, "");
            }
        });
        row.addView(cfg, lp(dp(120), dp(46)));

        box.addView(row);
        layer.addView(box, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        root.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /* ------------------------------- 控制面板 ------------------------------- */

    private void buildHandle() {
        if (handle != null) {
            root.removeView(handle);
        }
        TextView grip = new TextView(this);
        grip.setText("‹");
        grip.setGravity(Gravity.CENTER);
        grip.setTextColor(C_ACCENT);
        grip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        GradientDrawable g = bg(C_ACCENT_SOFT, 20);
        g.setStroke(dp(1), 0x660E8CA8);
        grip.setBackground(g);
        grip.setAlpha(0.9f);
        grip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPanel();
            }
        });
        handle = grip;
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                dp(16), dp(88), Gravity.END | Gravity.CENTER_VERTICAL);
        hlp.rightMargin = dp(0);
        handle.setVisibility(View.GONE);
        root.addView(handle, hlp);
    }

    private void showPanel() {
        if (panel != null) return;
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xAA000000);
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
            }
        });

        final boolean land = isLandscape();
        final LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(bg(C_SURFACE, 18, C_BORDER));
        sheet.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 吃掉点击，避免点面板本身也关闭
            }
        });

        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(false);
        sc.setVerticalScrollBarEnabled(false);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(18));

        /* 头部 */
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(this);
        dot.setBackground(bg(pageReady ? C_GREEN : C_RED, 5));
        head.addView(dot, lp(dp(9), dp(9)));

        LinearLayout headCol = new LinearLayout(this);
        headCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hcLp = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hcLp.leftMargin = dp(10);
        headCol.addView(tvMedium(pageReady ? "已连接" : "连接中", 15, C_TEXT));
        headCol.addView(tv(shortHost(), 11, C_MUTED));
        head.addView(headCol, hcLp);

        TextView close = tv("✕", 20, C_MUTED);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(10), dp(4), dp(4), dp(4));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
            }
        });
        head.addView(close, lp(dp(40), dp(40)));
        c.addView(head);

        space(c, 16);
        c.addView(divider());
        space(c, 16);

        /* 页面宽度：滑块 360–1600 px；auto = 竖屏自适应 / 横屏 1024 */
        c.addView(sectionLabel("页面宽度"));
        final String savedWidth = prefs().getString(KEY_WIDTH, "auto");
        final boolean widthAuto = !savedWidth.matches("\\d+");
        int startWidth = 1024;
        if (!widthAuto) {
            try {
                startWidth = Integer.parseInt(savedWidth);
            } catch (Exception ignored) {
            }
        }
        startWidth = Math.max(PAGE_WIDTH_MIN, Math.min(PAGE_WIDTH_MAX, startWidth));

        LinearLayout widthRow = new LinearLayout(this);
        widthRow.setOrientation(LinearLayout.HORIZONTAL);
        widthRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView widthValueLabel = tv(widthAuto ? "自适应" : startWidth + " px", 13, C_ACCENT);
        widthValueLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        widthRow.addView(widthValueLabel, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView autoBtn = tv(widthAuto ? "已自适应" : "自适应", 12, widthAuto ? C_ACCENT : C_MUTED);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(12), dp(5), dp(12), dp(5));
        autoBtn.setBackground(bg(widthAuto ? C_ACCENT_SOFT : 0x00000000, 9));
        widthRow.addView(autoBtn, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)));
        c.addView(widthRow);

        final SeekBar widthBar = new SeekBar(this);
        widthBar.setMax(PAGE_WIDTH_MAX - PAGE_WIDTH_MIN);
        widthBar.setProgress(startWidth - PAGE_WIDTH_MIN);
        if (Build.VERSION.SDK_INT >= 21) {
            widthBar.setProgressTintList(ColorStateList.valueOf(C_ACCENT));
            widthBar.setThumbTintList(ColorStateList.valueOf(C_ACCENT));
        }
        LinearLayout.LayoutParams widthBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        widthBarLp.topMargin = dp(2);
        c.addView(widthBar, widthBarLp);

        widthBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int px = PAGE_WIDTH_MIN + progress;
                widthValueLabel.setText(px + " px");
                widthValueLabel.setTextColor(C_ACCENT);
                autoBtn.setText("自适应");
                autoBtn.setTextColor(C_MUTED);
                autoBtn.setBackground(bg(0x00000000, 9));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int px = PAGE_WIDTH_MIN + seekBar.getProgress();
                String v = String.valueOf(px);
                prefs().edit().putString(KEY_WIDTH, v).apply();
                applyViewportValue(v);
                applyWallpaperFill();
                toast("页面宽度 " + v + " px");
            }
        });

        autoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                prefs().edit().putString(KEY_WIDTH, "auto").apply();
                widthBar.setProgress(1024 - PAGE_WIDTH_MIN);
                widthValueLabel.setText("自适应");
                widthValueLabel.setTextColor(C_ACCENT);
                autoBtn.setText("已自适应");
                autoBtn.setTextColor(C_ACCENT);
                autoBtn.setBackground(bg(C_ACCENT_SOFT, 9));
                applyViewportValue("auto");
                applyWallpaperFill();
                toast("竖屏自适应 / 横屏 1024");
            }
        });

        TextView widthHint = tv("拖动滑块调页面宽度（360–1600 px），越大越像电脑桌面；点「自适应」恢复竖屏手机宽度、横屏 1024。", 11, C_DIM);
        widthHint.setPadding(dp(2), dp(8), 0, 0);
        c.addView(widthHint);

        space(c, 18);
        c.addView(sectionLabel("屏幕方向"));
        final String orient = prefs().getString(KEY_ORIENT, "auto");
        int orientIndex = "land".equals(orient) ? 1 : ("port".equals(orient) ? 2 : 0);
        c.addView(segmented(new String[]{"自动", "横屏", "竖屏"}, orientIndex, new SegmentListener() {
            @Override
            public void onPick(int index) {
                String v = index == 0 ? "auto" : (index == 1 ? "land" : "port");
                prefs().edit().putString(KEY_ORIENT, v).apply();
                closePanel();
                applyOrientation(v);
                toast(index == 0 ? "跟随系统旋转" : (index == 1 ? "已锁定横屏" : "已锁定竖屏"));
            }
        }));

        space(c, 18);
        c.addView(sectionLabel("操作"));

        c.addView(actionRow("刷新页面", "重新加载当前页面", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
                if (web != null) {
                    showSplash();
                    web.reload();
                }
            }
        }));
        space(c, 8);
        c.addView(actionRow("回到主页", "回到 DSH 首页", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
                if (web != null && !homeUrl.isEmpty()) web.loadUrl(homeUrl);
            }
        }));
        space(c, 8);
        c.addView(actionRow("更换电脑 / 重新配对", "换地址或重填配对码", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSetup(homeUrl, "");
            }
        }));
        space(c, 8);
        c.addView(actionRow("完整插件模式（?full=1）", "白名单外的插件也加载；DSH 升级后先用它逃生", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
                if (web != null && !homeUrl.isEmpty()) web.loadUrl(homeUrl + "?full=1");
            }
        }));
        space(c, 8);
        c.addView(actionRow("精简插件模式（?full=0）", "只加载聊天所需插件，省内存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closePanel();
                if (web != null && !homeUrl.isEmpty()) web.loadUrl(homeUrl + "?full=0");
            }
        }));

        space(c, 18);
        TextView tip = tv("连接走 Tailscale 或局域网，端口 " + DEFAULT_PORT, 11, C_DIM);
        tip.setLineSpacing(dp(3), 1f);
        c.addView(tip);

        space(c, 16);
        TextView quit = tv("退出 DSH Phone", 13, C_RED);
        quit.setGravity(Gravity.CENTER);
        quit.setPadding(0, dp(10), 0, dp(10));
        quit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        c.addView(quit);

        TextView ver = tv("DSH Phone " + VERSION + " · 页面与电脑同构", 10, C_DIM);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(6), 0, 0);
        c.addView(ver);

        sc.addView(c, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.addView(sc, lp(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams sheetLp;
        if (land) {
            int w = Math.min(dp(344), getResources().getDisplayMetrics().widthPixels - dp(32));
            sheetLp = new FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
            sheetLp.topMargin = dp(10);
            sheetLp.bottomMargin = dp(10);
            sheetLp.rightMargin = dp(10);
        } else {
            int h = Math.min(dp(620), (int) (getResources().getDisplayMetrics().heightPixels * 0.78f));
            sheetLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h, Gravity.BOTTOM);
            sheetLp.leftMargin = dp(8);
            sheetLp.rightMargin = dp(8);
            sheetLp.bottomMargin = dp(8);
        }
        overlay.addView(sheet, sheetLp);
        panel = overlay;
        root.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay.setAlpha(0f);
        overlay.animate().alpha(1f).setDuration(170).start();
        sheet.setTranslationX(land ? dp(40) : 0);
        sheet.setTranslationY(land ? 0 : dp(40));
        sheet.animate().translationX(0).translationY(0).setDuration(200).start();
    }

    private void closePanel() {
        if (panel == null) return;
        final View p = panel;
        panel = null;
        p.animate().alpha(0f).setDuration(140).withEndAction(new Runnable() {
            @Override
            public void run() {
                root.removeView(p);
            }
        }).start();
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(C_BORDER);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return v;
    }

    private TextView sectionLabel(String text) {
        TextView v = tv(text, 11, C_MUTED);
        v.setLetterSpacing(0.12f);
        v.setPadding(dp(2), 0, 0, dp(9));
        return v;
    }

    private interface SegmentListener {
        void onPick(int index);
    }

    private LinearLayout segmented(String[] labels, int selected, final SegmentListener listener) {
        final LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        track.setBackground(bg(C_SURFACE2, 13));
        track.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            final TextView item = tv(labels[i], 12, i == selected ? C_BG : C_MUTED);
            item.setGravity(Gravity.CENTER);
            item.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            item.setPadding(dp(3), dp(9), dp(3), dp(9));
            item.setBackground(i == selected ? bg(C_ACCENT, 10) : bg(0x00000000, 10));
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    for (int k = 0; k < track.getChildCount(); k++) {
                        TextView child = (TextView) track.getChildAt(k);
                        boolean on = k == index;
                        child.setTextColor(on ? C_BG : C_MUTED);
                        child.setBackground(on ? bg(C_ACCENT, 10) : bg(0x00000000, 10));
                    }
                    if (listener != null) listener.onPick(index);
                }
            });
            track.addView(item, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return track;
    }

    private View actionRow(String title, String sub, final View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setBackground(ripple(0x18FFFFFF, bg(C_SURFACE2, 12)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(tv(title, 14, C_TEXT));
        TextView s = tv(sub, 11, C_DIM);
        s.setPadding(0, dp(2), 0, 0);
        col.addView(s);
        row.addView(col, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = tv("›", 18, C_DIM);
        row.addView(arrow);

        row.setOnClickListener(click);
        return row;
    }

    private String shortHost() {
        String h = homeUrl;
        if (h.startsWith("http://")) h = h.substring(7);
        if (h.startsWith("https://")) h = h.substring(8);
        if (h.endsWith("/")) h = h.substring(0, h.length() - 1);
        return h.isEmpty() ? "未连接" : h;
    }

    private void applyOrientation(String mode) {
        if ("land".equals(mode)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else if ("port".equals(mode)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        }
    }

    /* ------------------------------- 网络探测 ------------------------------- */

    private int probeCode(String base) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(base);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(2600);
            c.setReadTimeout(2600);
            c.setInstanceFollowRedirects(false);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            return code > 0 ? code : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String chooseReachable(String base, String typed) {
        return base;
    }

    /* ------------------------------- URL 工具 ------------------------------- */

    private String normalize(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        if (u.isEmpty()) return "";
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://" + u;
        int q = u.indexOf('?');
        String base = q >= 0 ? u.substring(0, q) : u;
        String query = q >= 0 ? u.substring(q) : "";
        if (!base.endsWith("/")) base = base + "/";
        return base + query;
    }

    private String stripQuery(String url) {
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
    }

    private String withPin(String url, String pin) {
        if (pin == null || pin.isEmpty()) return url;
        return url + (url.contains("?") ? "&" : "?") + "pin=" + Uri.encode(pin);
    }

    /* ------------------------------- 下载桥 ------------------------------- */

    /** 页面里 blob:/data: 的下载交给原生落盘；普通 http 下载仍走 DownloadListener。 */
    public class DownloadBridge {
        @JavascriptInterface
        public void saveDataUrl(String name, String dataUrl) {
            try {
                if (dataUrl == null || !dataUrl.startsWith("data:")) return;
                int comma = dataUrl.indexOf(',');
                if (comma < 0) return;
                String meta = dataUrl.substring(5, comma);
                boolean base64 = meta.toLowerCase().contains(";base64");
                String mime = meta.split(";")[0];
                if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
                String payload = dataUrl.substring(comma + 1);
                byte[] data = base64
                        ? Base64.decode(payload, Base64.DEFAULT)
                        : Uri.decode(payload).getBytes("UTF-8");
                if (data.length > 96 * 1024 * 1024) {
                    toast("文件太大（>96MB），先在电脑端下载");
                    return;
                }
                saveToDownloads(safeName(name, mime), mime, data);
            } catch (Exception e) {
                toast("保存失败：" + e.getMessage());
            }
        }
    }

    private String safeName(String name, String mime) {
        String n = (name == null || name.trim().isEmpty()) ? "dsh-download" : name.trim();
        n = n.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        if (n.length() > 120) n = n.substring(0, 120);
        if (n.indexOf('.') < 0) {
            String ext = "bin";
            if ("image/png".equals(mime)) ext = "png";
            else if ("image/jpeg".equals(mime)) ext = "jpg";
            else if ("image/webp".equals(mime)) ext = "webp";
            else if ("image/gif".equals(mime)) ext = "gif";
            else if ("application/pdf".equals(mime)) ext = "pdf";
            else if ("text/plain".equals(mime)) ext = "txt";
            else if ("application/json".equals(mime)) ext = "json";
            else if ("application/zip".equals(mime)) ext = "zip";
            n = n + "." + ext;
        }
        return n;
    }

    private void saveToDownloads(String filename, String mime, byte[] data) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    toast("保存失败：无法创建下载项");
                    return;
                }
                OutputStream os = getContentResolver().openOutputStream(uri);
                if (os == null) {
                    toast("保存失败：无法写入");
                    return;
                }
                os.write(data);
                os.close();
                cv.clear();
                cv.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, cv, null, null);
                toast("已保存到下载：" + filename);
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) dir = new File(getFilesDir(), "downloads");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, filename);
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data);
                fos.close();
                MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()}, new String[]{mime}, null);
                toast("已保存：" + f.getAbsolutePath());
            }
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        }
    }

    /* ------------------------------- 生命周期细节 ------------------------------- */

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            if (fileCallback != null) fileCallback.onReceiveValue(results);
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (panel != null) {
                closePanel();
                return true;
            }
            if (web != null && web.canGoBack()) {
                web.goBack();
                return true;
            }
            long now = System.currentTimeMillis();
            if (now - lastBack < 2000) {
                finish();
            } else {
                lastBack = now;
                toast("再按一次退出");
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}