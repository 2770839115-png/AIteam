package com.workstation.mobile;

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
import android.os.Environment;
import android.text.InputType;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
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
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsAnimationCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.List;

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
    private WindowInsetsCompat lastWindowInsets = null;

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

        swipeRefresh.setOnRefreshListener(() -> {
            webView.clearCache(true);
            String currentUrl = webView.getUrl();
            if (currentUrl != null && !currentUrl.startsWith("about:")) {
                webView.reload();
            } else {
                loadSavedServer(true);
            }
        });

        setupWebView();
        setupBackNavigation();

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

    private void applyContainerInsets(WindowInsetsCompat insets) {
        if (rootContainer == null || insets == null) return;
        Insets sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
        Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
        int bottom = Math.max(sysBars.bottom, ime.bottom);
        if (rootContainer.getPaddingLeft() != sysBars.left
                || rootContainer.getPaddingTop() != sysBars.top
                || rootContainer.getPaddingRight() != sysBars.right
                || rootContainer.getPaddingBottom() != bottom) {
            rootContainer.setPadding(sysBars.left, sysBars.top, sysBars.right, bottom);
        }
    }

    private void notifyNativeImeAnim(final boolean active) {
        if (!pageLoaded || webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
                "(function(){try{if(window.__lhySetNativeImeAnim)window.__lhySetNativeImeAnim(" + (active ? "true" : "false") + ");}catch(e){}})()",
                null
        ));
    }

    private void setupImeInsetsAnimation() {
        if (rootContainer == null) return;

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, insets) -> {
            lastWindowInsets = insets;
            if (!imeAnimating) {
                applyContainerInsets(insets);
            }
            return WindowInsetsCompat.CONSUMED;
        });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ViewCompat.setWindowInsetsAnimationCallback(
                    rootContainer,
                    new WindowInsetsAnimationCompat.Callback(
                            WindowInsetsAnimationCompat.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {

                        @Override
                        public void onPrepare(@NonNull WindowInsetsAnimationCompat animation) {
                            if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) {
                                imeAnimating = true;
                                notifyNativeImeAnim(true);
                            }
                        }

                        @NonNull
                        @Override
                        public WindowInsetsCompat onProgress(
                                @NonNull WindowInsetsCompat insets,
                                @NonNull List<WindowInsetsAnimationCompat> runningAnimations) {
                            boolean hasIme = false;
                            for (WindowInsetsAnimationCompat anim : runningAnimations) {
                                if ((anim.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) {
                                    hasIme = true;
                                    break;
                                }
                            }
                            if (hasIme) {
                                applyContainerInsets(insets);
                            }
                            return insets;
                        }

                        @Override
                        public void onEnd(@NonNull WindowInsetsAnimationCompat animation) {
                            if ((animation.getTypeMask() & WindowInsetsCompat.Type.ime()) != 0) {
                                imeAnimating = false;
                                notifyNativeImeAnim(false);
                                WindowInsetsCompat current = ViewCompat.getRootWindowInsets(rootContainer);
                                applyContainerInsets(current != null ? current : lastWindowInsets);
                            }
                        }
                    }
            );
        }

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
                if (pageLoaded && webView != null) {
                    webView.evaluateJavascript(
                            "(function(){try{return window.__lhyHandleBackPress?String(window.__lhyHandleBackPress()||''):'';}catch(e){return '';}})()",
                            value -> {
                                String handled = value == null ? "" : value.replace("\"", "").trim();
                                if ("modal".equals(handled) || "drawer".equals(handled)) {
                                    return;
                                }
                                if ("keyboard".equals(handled)) {
                                    hideSoftKeyboard();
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
    }
}
