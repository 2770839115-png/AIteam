package com.workstation.mobile;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

public class LhyLightningBridge {
    private static final int MAX_INLINE_BYTES = 25 * 1024 * 1024;
    private final Activity activity;
    private final WebView webView;
    private volatile String pendingShareJson = null;

    public LhyLightningBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
    }

    @JavascriptInterface
    public void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("lhy_team", text != null ? text : ""));
        }
    }

    @JavascriptInterface
    public void setSystemBarTheme(final String statusHex, final String navHex, final boolean isDark) {
        applySystemBarTheme(activity, statusHex, navHex, isDark, true);
    }

    public static void applySavedSystemBarTheme(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences("workstation_prefs", Context.MODE_PRIVATE);
        String statusHex = prefs.getString("sysbar_status", "");
        String navHex = prefs.getString("sysbar_nav", "");
        if (statusHex != null && !statusHex.isEmpty()) {
            boolean isDark = prefs.getBoolean("sysbar_dark", false);
            applySystemBarTheme(activity, statusHex, (navHex != null && !navHex.isEmpty()) ? navHex : statusHex, isDark, false);
        }
    }

    public static void applySavedRootBackground(Activity activity, View rootContainer) {
        if (activity == null || rootContainer == null) return;
        SharedPreferences prefs = activity.getSharedPreferences("workstation_prefs", Context.MODE_PRIVATE);
        String navHex = prefs.getString("sysbar_nav", "");
        if (navHex == null || navHex.isEmpty()) {
            navHex = prefs.getString("sysbar_status", "");
        }
        if (navHex != null && !navHex.isEmpty()) {
            try {
                int bg = Color.parseColor(navHex);
                rootContainer.setBackgroundColor(bg);
                Window window = activity.getWindow();
                if (window != null) {
                    window.getDecorView().setBackgroundColor(bg);
                }
            } catch (Exception ignored) {}
        }
    }

    public static void applySystemBarTheme(final Activity activity, final String statusHex, final String navHex, final boolean isDark, final boolean persist) {
        if (persist && statusHex != null && !statusHex.isEmpty()) {
            SharedPreferences prefs = activity.getSharedPreferences("workstation_prefs", Context.MODE_PRIVATE);
            prefs.edit()
                    .putString("sysbar_status", statusHex)
                    .putString("sysbar_nav", (navHex != null && !navHex.isEmpty()) ? navHex : statusHex)
                    .putBoolean("sysbar_dark", isDark)
                    .apply();
        }
        activity.runOnUiThread(() -> {
            try {
                Window window = activity.getWindow();
                if (window == null) return;
                if (statusHex != null && !statusHex.isEmpty()) {
                    window.setStatusBarColor(Color.parseColor(statusHex));
                }
                String effectiveNav = (navHex != null && !navHex.isEmpty()) ? navHex : statusHex;
                if (effectiveNav != null && !effectiveNav.isEmpty()) {
                    int navColor = Color.parseColor(effectiveNav);
                    window.setNavigationBarColor(navColor);
                    window.getDecorView().setBackgroundColor(navColor);
                    View root = activity.findViewById(R.id.rootContainer);
                    if (root != null) {
                        root.setBackgroundColor(navColor);
                    }
                }
                WindowInsetsControllerCompat ctrl = WindowCompat.getInsetsController(window, window.getDecorView());
                if (ctrl != null) {
                    ctrl.setAppearanceLightStatusBars(!isDark);
                    ctrl.setAppearanceLightNavigationBars(!isDark);
                }
            } catch (Exception ignored) {}
        });
    }

    @JavascriptInterface
    public boolean openGeminiApp() {
        PackageManager pm = activity.getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage("com.google.android.apps.bard");
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(launch);
            return true;
        }
        activity.runOnUiThread(() ->
                Toast.makeText(activity, "已复制近况，请手动切换至 Gemini App 粘贴", Toast.LENGTH_SHORT).show()
        );
        return false;
    }

    @JavascriptInterface
    public String readClipboardJson() {
        JSONObject out = new JSONObject();
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip == null || clip.getItemCount() == 0) {
                return out.put("type", "empty").toString();
            }
            ClipData.Item item = clip.getItemAt(0);
            Uri uri = item.getUri();
            if (uri != null) {
                JSONObject fileObj = readUriToJson(uri);
                if (fileObj != null) {
                    fileObj.put("type", "file");
                    return fileObj.toString();
                }
            }
            CharSequence cs = item.coerceToText(activity);
            String text = cs != null ? cs.toString() : "";
            if (!text.trim().isEmpty()) {
                out.put("type", "text");
                out.put("text", text);
                return out.toString();
            }
        } catch (Exception e) {
            try {
                out.put("type", "error");
                out.put("error", e.getMessage() != null ? e.getMessage() : "clipboard read failed");
            } catch (Exception ignored) {}
            return out.toString();
        }
        try {
            out.put("type", "empty");
        } catch (Exception ignored) {}
        return out.toString();
    }

    public void handleIncomingShareIntent(Intent intent, boolean deliverNow) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return;

        try {
            JSONObject payload = new JSONObject();
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText != null && !sharedText.trim().isEmpty()) {
                payload.put("text", sharedText);
            }

            JSONArray filesArr = new JSONArray();
            if (Intent.ACTION_SEND.equals(action)) {
                Uri uri = getParcelableStream(intent);
                if (uri != null) {
                    JSONObject f = readUriToJson(uri);
                    if (f != null) filesArr.put(f);
                }
            } else {
                ArrayList<Uri> uris = getParcelableStreamList(intent);
                if (uris != null) {
                    for (Uri u : uris) {
                        if (u != null) {
                            JSONObject f = readUriToJson(u);
                            if (f != null) filesArr.put(f);
                        }
                    }
                }
            }
            if (filesArr.length() > 0) {
                payload.put("files", filesArr);
            }
            if (payload.length() == 0) return;

            String json = payload.toString();
            pendingShareJson = json;
            if (deliverNow) {
                flushPendingShare();
            }
        } catch (Exception e) {
            activity.runOnUiThread(() ->
                    Toast.makeText(activity, "解析分享内容失败：" + e.getMessage(), Toast.LENGTH_SHORT).show()
            );
        }
    }

    public void flushPendingShare() {
        final String json = pendingShareJson;
        if (json == null || json.isEmpty()) return;
        pendingShareJson = null;
        final String jsArg = JSONObject.quote(json);
        webView.post(() -> {
            String js = "(function(){var s=" + jsArg + ";if(window.onLhyIncomingShare){window.onLhyIncomingShare(s);}else{window.__LHY_PENDING_SHARE__=s;}})();";
            webView.evaluateJavascript(js, null);
        });
    }

    @SuppressWarnings("deprecation")
    private Uri getParcelableStream(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    @SuppressWarnings("deprecation")
    private ArrayList<Uri> getParcelableStreamList(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    private JSONObject readUriToJson(Uri uri) {
        try {
            ContentResolver cr = activity.getContentResolver();
            String mime = cr.getType(uri);
            if (mime == null || mime.isEmpty()) mime = "application/octet-stream";

            String name = "shared_file";
            Cursor c = null;
            try {
                c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) {
                        String n = c.getString(idx);
                        if (n != null && !n.trim().isEmpty()) name = n;
                    }
                }
            } finally {
                if (c != null) c.close();
            }

            byte[] bytes;
            try (InputStream input = cr.openInputStream(uri)) {
                if (input == null) return null;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = input.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_INLINE_BYTES) {
                        throw new IllegalStateException("分享文件超过 25MB 直传上限");
                    }
                    bos.write(buf, 0, n);
                }
                bytes = bos.toByteArray();
            }

            JSONObject obj = new JSONObject();
            obj.put("name", name);
            obj.put("mimeType", mime);
            obj.put("size", bytes.length);
            obj.put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP));
            return obj;
        } catch (Exception e) {
            activity.runOnUiThread(() ->
                    Toast.makeText(activity, "读取分享文件失败：" + e.getMessage(), Toast.LENGTH_SHORT).show()
            );
            return null;
        }
    }
}
