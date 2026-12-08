package com.workstation.mobile;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsAnimationControlListenerCompat;
import androidx.core.view.WindowInsetsAnimationControllerCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "workstation_prefs";
    private static final String KEY_SERVER_URL = "server_url";
    private static final String ACTION_SETTINGS = "com.workstation.mobile.ACTION_SETTINGS";

    private View rootContainer;
    private WebView webView;
    private TopZoneSwipeRefreshLayout swipeRefresh;
    private ProgressBar progressBar;
    private LinearLayout errorLayout;
    private TextView errorDetail;

    private ValueCallback<Uri[]> filePathCallback;
    private LhyLightningBridge lightningBridge;
    private long lastBackPressedMs = 0L;
    private boolean pageHadError = false;
    private boolean pageLoaded = false;
    private boolean imeAnimating = false;
    private int imeNavBottomPx = 0;
    private float lastReportedImeDp = -1f;

    // 交互式线性键盘控制（Android 11+ WindowInsetsAnimationControllerCompat：位置+透明度 1:1 跟手、可停顿、可回退）
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean imeScrubActive = false;
    private boolean imeScrubSuppressCallback = false;
    private boolean imeScrubStartingShown = true;
    private float imeScrubRatio = 1f;
    private WindowInsetsAnimationControllerCompat imeScrubController = null;
    private CancellationSignal imeScrubCancelSignal = null;
    private ValueAnimator imeScrubAnimator = null;
    private Boolean imeScrubPendingFinish = null;
    private int imeScrubPendingDurMs = 200;
    private Runnable imeScrubTimeoutRunnable = null;

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) {
                    return;
                }
                Uri[] results = null;
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Intent data = result.getData();
                    if (data.getClipData() != null) {
                        int count = data.getClipData().getItemCount();
                        results = new Uri[count];
                        for (int i = 0; i < count; i++) {
                            results[i] = data.getClipData().getItemAt(i).getUri();
                        }
                    } else if (data.getData() != null) {
                        results = new Uri[]{data.getData()};
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        requestHighRefreshRate();
        LhyLightningBridge.applySavedSystemBarTheme(this);
        setContentView(R.layout.activity_main);

        rootContainer = findViewById(R.id.rootContainer);
        LhyLightningBridge.applySavedRootBackground(this, rootContainer);
        webView = findViewById(R.id.webView);
        swipeRefresh = findViewById(R.id.swipeRefresh);
        progressBar = findViewById(R.id.progressBar);
        errorLayout = findViewById(R.id.errorLayout);
        errorDetail = findViewById(R.id.errorDetail);

        setupImeInsetsAnimation();

        Button btnRetry = findViewById(R.id.btnRetry);
        Button btnChangeUrl = findViewById(R.id.btnChangeUrl);

        btnRetry.setOnClickListener(v -> loadSavedServer(true));
        btnChangeUrl.setOnClickListener(v -> showServerUrlDialog(false));

        swipeRefresh.setEnabled(false);
        swipeRefresh.setOnRefreshListener(() -> swipeRefresh.setRefreshing(false));

        setupWebView();
        setupBackNavigation();
        if (lightningBridge != null) {
            lightningBridge.requestInitialPermissionsIfNeeded();
        }

        if (ACTION_SETTINGS.equals(getIntent().getAction())) {
            showServerUrlDialog(false);
        } else {
            String savedUrl = getSavedUrl();
            if (savedUrl.isEmpty()) {
                showServerUrlDialog(true);
            } else {
                loadSavedServer(true);
            }
            if (lightningBridge != null) {
                lightningBridge.handleIncomingShareIntent(getIntent(), false);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (lightningBridge != null) {
            lightningBridge.onPermissionsResult(requestCode, grantResults);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (ACTION_SETTINGS.equals(intent.getAction())) {
            showServerUrlDialog(false);
        } else if (lightningBridge != null) {
            lightningBridge.handleIncomingShareIntent(intent, pageLoaded);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        // Always pull latest frontend assets when home PC updates
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new WebAppBridge(), "WorkstationApp");
        lightningBridge = new LhyLightningBridge(this, webView);
        webView.addJavascriptInterface(lightningBridge, "LhyNative");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                pageHadError = false;
                pageLoaded = false;
                errorLayout.setVisibility(View.GONE);
                progressBar.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                swipeRefresh.setRefreshing(false);
                progressBar.setVisibility(View.GONE);
                if (!pageHadError) {
                    errorLayout.setVisibility(View.GONE);
                    pageLoaded = true;
                    injectNativeImeFlag();
                    if (lightningBridge != null) {
                        lightningBridge.flushPendingShare();
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    pageHadError = true;
                    swipeRefresh.setRefreshing(false);
                    progressBar.setVisibility(View.GONE);
                    String desc = error != null && error.getDescription() != null
                            ? error.getDescription().toString()
                            : "连接失败";
                    errorDetail.setText("目标地址: " + getSavedUrl() + "\n原因: " + desc
                            + "\n\n提示：请确认家里电脑已开机且 workstation 正在运行");
                    errorLayout.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String saved = getSavedUrl();
                if (!saved.isEmpty()) {
                    Uri baseUri = Uri.parse(saved);
                    if (baseUri.getHost() != null && baseUri.getHost().equalsIgnoreCase(uri.getHost())) {
                        return false;
                    }
                }
                if ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback,
                                             FileChooserParams fileChooserParams) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                String mimeType = "*/*";
                if (fileChooserParams != null && fileChooserParams.getAcceptTypes() != null) {
                    String[] acceptTypes = fileChooserParams.getAcceptTypes();
                    if (acceptTypes.length == 1 && acceptTypes[0] != null && !acceptTypes[0].trim().isEmpty()) {
                        mimeType = acceptTypes[0].trim();
                    } else if (acceptTypes.length > 1) {
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes);
                    }
                }
                intent.setType(mimeType);
                if (fileChooserParams != null && fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try {
                    fileChooserLauncher.launch(Intent.createChooser(intent, "选择图片或文件"));
                } catch (Exception e) {
                    MainActivity.this.filePathCallback = null;
                    Toast.makeText(MainActivity.this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                if (mimeType != null && !mimeType.isEmpty()) {
                    request.setMimeType(mimeType);
                }
                if (userAgent != null && !userAgent.isEmpty()) {
                    request.addRequestHeader("User-Agent", userAgent);
                }
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null && !cookies.isEmpty()) {
                    request.addRequestHeader("Cookie", cookies);
                }
                request.setTitle(fileName);
                request.setDescription("正在下载文件…");
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(request);
                    Toast.makeText(MainActivity.this, "开始下载：" + fileName, Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(MainActivity.this, "系统下载服务不可用", Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                Toast.makeText(MainActivity.this, "下载失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void requestHighRefreshRate() {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
            Display display = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    ? getDisplay()
                    : getWindowManager().getDefaultDisplay();
            if (display == null) return;
            Display.Mode current = display.getMode();
            Display.Mode best = current;
            for (Display.Mode mode : display.getSupportedModes()) {
                if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                        && mode.getPhysicalHeight() == current.getPhysicalHeight()
                        && mode.getRefreshRate() > best.getRefreshRate()) {
                    best = mode;
                }
            }
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            if (best != null && best.getRefreshRate() >= 60f) {
                lp.preferredDisplayModeId = best.getModeId();
                lp.preferredRefreshRate = best.getRefreshRate();
                getWindow().setAttributes(lp);
            }
        } catch (Exception ignored) {}
    }

    private void evalImeJs(final String js) {
        if (!pageLoaded || webView == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            webView.evaluateJavascript(js, null);
        } else {
            webView.post(() -> {
                if (webView != null) {
                    webView.evaluateJavascript(js, null);
                }
            });
        }
    }

    private void injectNativeImeFlag() {
        if (webView == null) return;
        webView.post(() -> {
            if (webView == null) return;
            float density = getResources().getDisplayMetrics().density;
            float curDp = 0f;
            try {
                WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(getWindow().getDecorView());
                if (rootInsets != null) {
                    int navBottom = rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
                    int imeBottom = rootInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                    curDp = Math.max(0f, (imeBottom - navBottom) / density);
                }
            } catch (Exception ignored) {}
            lastReportedImeDp = curDp;
            String dpStr = String.format(Locale.US, "%.2f", curDp);
            webView.evaluateJavascript(
                    "(function(){window.__LHY_NATIVE_IME__=true;if(window.__lhyDisableVvFallback)window.__lhyDisableVvFallback();if("
                            + (curDp > 0.5f ? "true" : "false")
                            + "&&window.__onNativeImeEnd)window.__onNativeImeEnd(" + dpStr + ");})();",
                    null
            );
        });
    }

    private void setupImeInsetsAnimation() {
        if (rootContainer == null) return;

        final float density = getResources().getDisplayMetrics().density;

        // 1. 根容器只应用状态栏/导航栏安全区，绝不把 IME 传给 WebView（锁死 WebView 物理高度，彻底消除第 0 帧闪现）
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            if (v.getPaddingLeft() != sys.left
                    || v.getPaddingTop() != sys.top
                    || v.getPaddingRight() != sys.right
                    || v.getPaddingBottom() != sys.bottom) {
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            }
            return new WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                    .build();
        });

        // 2. 唯一键盘动画源：挂在 decorView 上逐帧计算「净抬升高度(dp)」推给前端
        ViewCompat.setWindowInsetsAnimationCallback(
                getWindow().getDecorView(),
                new WindowInsetsAnimationCompat.Callback(
                        WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {

                    @Override
                    public void onPrepare(@NonNull WindowInsetsAnimationCompat animation) {
                        if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0) return;
                        if (imeScrubActive || imeScrubSuppressCallback) return;
                        imeAnimating = true;
                        WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(getWindow().getDecorView());
                        imeNavBottomPx = rootInsets != null
                                ? rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                                : 0;
                    }

                    @NonNull
                    @Override
                    public WindowInsetsAnimationCompat.BoundsCompat onStart(
                            @NonNull WindowInsetsAnimationCompat animation,
                            @NonNull WindowInsetsAnimationCompat.BoundsCompat bounds) {
                        if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0
                                && !imeScrubActive && !imeScrubSuppressCallback) {
                            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(getWindow().getDecorView());
                            boolean isImeOpening = rootInsets != null && rootInsets.isVisible(WindowInsetsCompat.Type.ime());
                            float targetLiftDp = isImeOpening
                                    ? Math.max(0f, (bounds.getUpperBound().bottom - imeNavBottomPx) / density)
                                    : 0f;
                            evalImeJs(String.format(Locale.US,
                                    "window.__onNativeImeStart && window.__onNativeImeStart(%s, %.2f);",
                                    isImeOpening ? "true" : "false", targetLiftDp));
                        }
                        return bounds;
                    }

                    @NonNull
                    @Override
                    public WindowInsetsCompat onProgress(
                            @NonNull WindowInsetsCompat insets,
                            @NonNull List<WindowInsetsAnimationCompat> runningAnimations) {
                        if (imeScrubActive || imeScrubSuppressCallback) {
                            return insets;
                        }
                        boolean hasIme = false;
                        for (WindowInsetsAnimationCompat anim : runningAnimations) {
                            if ((anim.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) {
                                hasIme = true;
                                break;
                            }
                        }
                        if (hasIme) {
                            int imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
                            float liftDp = Math.max(0f, (imeBottom - imeNavBottomPx) / density);
                            evalImeJs(String.format(Locale.US,
                                    "window.__onNativeImeProgress && window.__onNativeImeProgress(%.2f);", liftDp));
                        }
                        return insets;
                    }

                    @Override
                    public void onEnd(@NonNull WindowInsetsAnimationCompat animation) {
                        if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) == 0) return;
                        if (imeScrubActive || imeScrubSuppressCallback) {
                            imeAnimating = false;
                            return;
                        }
                        imeAnimating = false;
                        WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(getWindow().getDecorView());
                        int navBottom = rootInsets != null
                                ? rootInsets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                                : imeNavBottomPx;
                        int imeBottom = rootInsets != null
                                ? rootInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                                : 0;
                        float finalDp = Math.max(0f, (imeBottom - navBottom) / density);
                        lastReportedImeDp = finalDp;
                        evalImeJs(String.format(Locale.US,
                                "window.__onNativeImeEnd && window.__onNativeImeEnd(%.2f);", finalDp));
                    }
                }
        );

        ViewCompat.requestApplyInsets(rootContainer);
    }

    private boolean isImeVisible() {
        try {
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(getWindow().getDecorView());
            return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
        } catch (Exception ignored) {
            return false;
        }
    }

    private void hideSoftKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            View focusView = getCurrentFocus();
            if (focusView == null) focusView = webView;
            if (imm != null && focusView != null) {
                imm.hideSoftInputFromWindow(focusView.getWindowToken(), 0);
            }
        } catch (Exception ignored) {}
    }

    private void showSoftKeyboard() {
        try {
            View target = getCurrentFocus();
            if (target == null) target = webView;
            if (target != null) {
                WindowInsetsControllerCompat wic = WindowCompat.getInsetsController(getWindow(), target);
                if (wic != null) {
                    wic.show(WindowInsetsCompat.Type.ime());
                    return;
                }
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT);
                }
            }
        } catch (Exception ignored) {}
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }

    private void clearImeScrubTimeout() {
        if (imeScrubTimeoutRunnable != null) {
            mainHandler.removeCallbacks(imeScrubTimeoutRunnable);
            imeScrubTimeoutRunnable = null;
        }
    }

    private void cancelImeScrubAnimator() {
        if (imeScrubAnimator != null) {
            try {
                imeScrubAnimator.cancel();
            } catch (Exception ignored) {}
            imeScrubAnimator = null;
        }
    }

    private void applyImeScrubRatio(float ratio) {
        if (imeScrubController == null
                || !imeScrubController.isReady()
                || imeScrubController.isFinished()
                || imeScrubController.isCancelled()) {
            return;
        }
        float r = clamp01(ratio);
        Insets hidden = imeScrubController.getHiddenStateInsets();
        Insets shown = imeScrubController.getShownStateInsets();
        int bottom = Math.round(hidden.bottom + (shown.bottom - hidden.bottom) * r);
        float fraction = imeScrubStartingShown ? (1f - r) : r;
        // 高度与透明度严格同步线性联动：r=1 时 100% 展开且不透明，r=0 时 0% 高度且完全透明
        imeScrubController.setInsetsAndAlpha(Insets.of(0, 0, 0, bottom), r, fraction);
    }

    private void finishImeScrubControllerNow(boolean keepOpen) {
        clearImeScrubTimeout();
        imeScrubAnimator = null;
        imeScrubPendingFinish = null;
        WindowInsetsAnimationControllerCompat ctrl = imeScrubController;
        imeScrubController = null;
        imeScrubCancelSignal = null;
        imeScrubSuppressCallback = true;
        if (ctrl != null && !ctrl.isFinished() && !ctrl.isCancelled()) {
            try {
                ctrl.finish(keepOpen);
            } catch (Exception ignored) {}
        }
        imeScrubActive = false;
        mainHandler.postDelayed(() -> imeScrubSuppressCallback = false, 60);
    }

    private void animateImeScrubFinish(final boolean keepOpen, int durationMs) {
        cancelImeScrubAnimator();
        clearImeScrubTimeout();
        final float startR = clamp01(imeScrubRatio);
        final float endR = keepOpen ? 1f : 0f;
        int dur = Math.max(80, Math.min(360, durationMs));
        if (Math.abs(endR - startR) < 0.01f) {
            imeScrubRatio = endR;
            applyImeScrubRatio(endR);
            finishImeScrubControllerNow(keepOpen);
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(startR, endR);
        anim.setDuration(dur);
        anim.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        final boolean[] cancelled = new boolean[]{false};
        anim.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            imeScrubRatio = v;
            applyImeScrubRatio(v);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (!cancelled[0]) {
                    imeScrubRatio = endR;
                    applyImeScrubRatio(endR);
                    finishImeScrubControllerNow(keepOpen);
                }
            }
        });
        imeScrubAnimator = anim;
        anim.start();
    }

    private void beginInteractiveImeScrub(float initialRatio) {
        cancelImeScrubAnimator();
        clearImeScrubTimeout();
        float r = clamp01(initialRatio);
        imeScrubRatio = r;
        imeScrubPendingFinish = null;

        // 若已有活跃控制器（例如回弹中途再次抓住抽屉），直接无缝接管
        if (imeScrubController != null
                && imeScrubController.isReady()
                && !imeScrubController.isFinished()
                && !imeScrubController.isCancelled()) {
            imeScrubActive = true;
            applyImeScrubRatio(r);
            return;
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || webView == null) {
            imeScrubActive = false;
            return;
        }

        WindowInsetsControllerCompat wic = WindowCompat.getInsetsController(getWindow(), webView);
        if (wic == null) {
            imeScrubActive = false;
            return;
        }

        if (imeScrubCancelSignal != null) {
            try { imeScrubCancelSignal.cancel(); } catch (Exception ignored) {}
        }
        imeScrubCancelSignal = new CancellationSignal();
        imeScrubStartingShown = isImeVisible();
        imeScrubActive = true;

        try {
            wic.controlWindowInsetsAnimation(
                    WindowInsetsCompat.Type.ime(),
                    -1L,
                    null,
                    imeScrubCancelSignal,
                    new WindowInsetsAnimationControlListenerCompat() {
                        @Override
                        public void onReady(@NonNull WindowInsetsAnimationControllerCompat controller, int types) {
                            clearImeScrubTimeout();
                            imeScrubController = controller;
                            applyImeScrubRatio(imeScrubRatio);
                            if (imeScrubPendingFinish != null) {
                                boolean keep = imeScrubPendingFinish;
                                int dur = imeScrubPendingDurMs;
                                imeScrubPendingFinish = null;
                                animateImeScrubFinish(keep, dur);
                            }
                        }

                        @Override
                        public void onFinished(@NonNull WindowInsetsAnimationControllerCompat controller) {
                            if (imeScrubController == controller) {
                                imeScrubController = null;
                                imeScrubCancelSignal = null;
                                imeScrubActive = false;
                                imeScrubPendingFinish = null;
                            }
                        }

                        @Override
                        public void onCancelled(@Nullable WindowInsetsAnimationControllerCompat controller) {
                            clearImeScrubTimeout();
                            cancelImeScrubAnimator();
                            if (imeScrubController == controller || imeScrubController == null) {
                                imeScrubController = null;
                                imeScrubCancelSignal = null;
                                Boolean pending = imeScrubPendingFinish;
                                imeScrubPendingFinish = null;
                                imeScrubActive = false;
                                if (pending != null) {
                                    if (pending) showSoftKeyboard();
                                    else hideSoftKeyboard();
                                }
                            }
                        }
                    }
            );
        } catch (Exception ignored) {
            imeScrubActive = false;
            imeScrubCancelSignal = null;
        }
    }

    private void updateInteractiveImeScrub(float ratio) {
        float r = clamp01(ratio);
        imeScrubRatio = r;
        if (imeScrubController != null
                && imeScrubController.isReady()
                && !imeScrubController.isFinished()
                && !imeScrubController.isCancelled()) {
            applyImeScrubRatio(r);
        }
    }

    private void finishInteractiveImeScrub(boolean keepOpen, int durationMs) {
        int dur = Math.max(80, Math.min(360, durationMs));
        if (imeScrubController != null
                && imeScrubController.isReady()
                && !imeScrubController.isFinished()
                && !imeScrubController.isCancelled()) {
            animateImeScrubFinish(keepOpen, dur);
        } else if (imeScrubActive) {
            imeScrubPendingFinish = keepOpen;
            imeScrubPendingDurMs = dur;
            clearImeScrubTimeout();
            imeScrubTimeoutRunnable = () -> {
                imeScrubTimeoutRunnable = null;
                if (imeScrubActive && imeScrubController == null) {
                    if (imeScrubCancelSignal != null) {
                        try { imeScrubCancelSignal.cancel(); } catch (Exception ignored) {}
                        imeScrubCancelSignal = null;
                    }
                    imeScrubActive = false;
                    imeScrubPendingFinish = null;
                    if (keepOpen) showSoftKeyboard();
                    else hideSoftKeyboard();
                }
            };
            mainHandler.postDelayed(imeScrubTimeoutRunnable, 220);
        } else {
            if (keepOpen) {
                if (!isImeVisible()) showSoftKeyboard();
            } else {
                hideSoftKeyboard();
            }
        }
    }

    @Override
    protected void onDestroy() {
        clearImeScrubTimeout();
        cancelImeScrubAnimator();
        if (imeScrubCancelSignal != null) {
            try { imeScrubCancelSignal.cancel(); } catch (Exception ignored) {}
            imeScrubCancelSignal = null;
        }
        super.onDestroy();
    }

    private void performDefaultBack() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            long now = System.currentTimeMillis();
            if (now - lastBackPressedMs < 2000) {
                finish();
            } else {
                lastBackPressedMs = now;
                Toast.makeText(MainActivity.this, "再按一次退出 AI 团队", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                String curUrl = webView != null ? webView.getUrl() : null;
                boolean canDispatchJs = webView != null && (pageLoaded || (curUrl != null && !curUrl.startsWith("about:")));
                if (canDispatchJs) {
                    webView.evaluateJavascript(
                            "(function(){try{return window.__lhyHandleBackPress?String(window.__lhyHandleBackPress()||''):'';}catch(e){return '';}})()",
                            value -> {
                                String handled = value == null ? "" : value.replace("\"", "").trim();
                                if ("keyboard".equals(handled)) {
                                    hideSoftKeyboard();
                                    return;
                                }
                                if (!handled.isEmpty() && !"null".equals(handled) && !"undefined".equals(handled)) {
                                    return;
                                }
                                if (isImeVisible()) {
                                    hideSoftKeyboard();
                                    return;
                                }
                                performDefaultBack();
                            }
                    );
                } else {
                    if (isImeVisible()) {
                        hideSoftKeyboard();
                        return;
                    }
                    performDefaultBack();
                }
            }
        });
    }

    private String getSavedUrl() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        return prefs.getString(KEY_SERVER_URL, "").trim();
    }

    private void saveUrl(String rawUrl) {
        String url = rawUrl.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_SERVER_URL, url).apply();
    }

    private void loadSavedServer(boolean clearCacheFirst) {
        String url = getSavedUrl();
        if (url.isEmpty()) {
            showServerUrlDialog(true);
            return;
        }
        errorLayout.setVisibility(View.GONE);
        if (clearCacheFirst) {
            webView.clearCache(true);
        }
        webView.loadUrl(url);
    }

    private void showServerUrlDialog(boolean isFirstLaunch) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("例如 https://你的域名 或 http://100.x.x.x:8787");
        input.setText(getSavedUrl());
        input.setSelection(input.getText().length());

        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);
        container.addView(input);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("设置工作站服务器地址")
                .setMessage("输入家里电脑的固定域名或 Tailscale 地址。以后长按桌面应用图标可随时修改。")
                .setView(container)
                .setPositiveButton("保存并连接", (dialog, which) -> {
                    String entered = input.getText().toString().trim();
                    if (entered.isEmpty()) {
                        Toast.makeText(this, "地址不能为空", Toast.LENGTH_SHORT).show();
                        if (isFirstLaunch) {
                            showServerUrlDialog(true);
                        }
                        return;
                    }
                    saveUrl(entered);
                    loadSavedServer(true);
                });

        if (!isFirstLaunch) {
            builder.setNegativeButton("取消", null);
        } else {
            builder.setCancelable(false);
        }
        builder.show();
    }

    public class WebAppBridge {
        @JavascriptInterface
        public void openSettings() {
            runOnUiThread(() -> showServerUrlDialog(false));
        }

        @JavascriptInterface
        public void reloadLatest() {
            runOnUiThread(() -> loadSavedServer(true));
        }

        @JavascriptInterface
        public boolean isNativeImeEnabled() {
            return true;
        }

        @JavascriptInterface
        public boolean isInteractiveImeScrubSupported() {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
        }

        @JavascriptInterface
        public void beginImeScrub(float initialRatio) {
            runOnUiThread(() -> beginInteractiveImeScrub(initialRatio));
        }

        @JavascriptInterface
        public void updateImeScrub(float ratio) {
            runOnUiThread(() -> updateInteractiveImeScrub(ratio));
        }

        @JavascriptInterface
        public void finishImeScrub(boolean keepOpen, int durationMs) {
            runOnUiThread(() -> finishInteractiveImeScrub(keepOpen, durationMs));
        }
    }
}
