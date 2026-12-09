package com.workstation.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.WebView;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

public class LhyLightningBridge {
    private static final int MAX_INLINE_BYTES = 25 * 1024 * 1024;
    public static final int REQ_CODE_INITIAL_PERMS = 9101;
    public static final int REQ_CODE_GALLERY_PERM = 9102;
    private final Activity activity;
    private final WebView webView;
    private volatile String pendingShareJson = null;
    private volatile boolean pendingPickLatestGallery = false;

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
    public void downloadFile(final String url, final String fileName) {
        if (url == null || url.trim().isEmpty()) return;
        activity.runOnUiThread(() -> {
            try {
                String safeName = (fileName != null && !fileName.trim().isEmpty())
                        ? fileName.trim().replaceAll("[\\\\/:*?\"<>|]", "_")
                        : URLUtil.guessFileName(url, null, null);
                if (safeName == null || safeName.isEmpty()) safeName = "download_file";

                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null && !cookies.isEmpty()) {
                    req.addRequestHeader("Cookie", cookies);
                }
                String ua = webView.getSettings() != null ? webView.getSettings().getUserAgentString() : null;
                if (ua != null && !ua.isEmpty()) {
                    req.addRequestHeader("User-Agent", ua);
                }
                req.setTitle(safeName);
                req.setDescription("正在下载到 Download 目录…");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName);

                final DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) {
                    Toast.makeText(activity, "系统下载服务不可用", Toast.LENGTH_SHORT).show();
                    return;
                }
                final long downloadId = dm.enqueue(req);
                final String finalName = safeName;

                new Thread(() -> {
                    boolean running = true;
                    int lastPct = -1;
                    while (running) {
                        Cursor c = null;
                        try {
                            c = dm.query(new DownloadManager.Query().setFilterById(downloadId));
                            if (c == null || !c.moveToFirst()) {
                                running = false;
                                break;
                            }
                            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                            long downloaded = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                            long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));

                            if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED) {
                                int pct = (total > 0) ? (int) Math.min(99, (downloaded * 100L) / total) : (downloaded > 0 ? 50 : 10);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    final int reportPct = pct;
                                    webView.post(() -> webView.evaluateJavascript(
                                            "window.onLhyDownloadProgress && window.onLhyDownloadProgress("
                                                    + JSONObject.quote(finalName) + "," + reportPct + ");", null));
                                }
                            } else if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                running = false;
                                String uriStr = "";
                                try {
                                    Uri u = dm.getUriForDownloadedFile(downloadId);
                                    if (u != null) uriStr = u.toString();
                                } catch (Exception ignored) {}
                                if (uriStr.isEmpty()) {
                                    int idx = c.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI);
                                    if (idx >= 0) {
                                        String lu = c.getString(idx);
                                        if (lu != null) uriStr = lu;
                                    }
                                }
                                final String finalUri = uriStr.isEmpty() ? finalName : uriStr;
                                webView.post(() -> webView.evaluateJavascript(
                                        "window.onLhyDownloadDone && window.onLhyDownloadDone("
                                                + JSONObject.quote(finalName) + "," + JSONObject.quote(finalUri) + ");", null));
                            } else if (status == DownloadManager.STATUS_FAILED) {
                                running = false;
                                activity.runOnUiThread(() ->
                                        Toast.makeText(activity, "下载失败：" + finalName, Toast.LENGTH_SHORT).show());
                            }
                        } catch (Exception e) {
                            running = false;
                        } finally {
                            if (c != null) c.close();
                        }
                        if (running) {
                            try { Thread.sleep(250); } catch (InterruptedException ie) { running = false; }
                        }
                    }
                }).start();
            } catch (Exception e) {
                Toast.makeText(activity, "启动下载失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
    }

    @JavascriptInterface
    public void openFileLocation(final String uriOrName) {
        activity.runOnUiThread(() -> {
            try {
                Intent dlIntent = new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS);
                dlIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(dlIntent);
                return;
            } catch (Exception ignored) {}
            try {
                Uri dirUri = Uri.parse("content://com.android.externalstorage.documents/document/primary:Download");
                Intent dirIntent = new Intent(Intent.ACTION_VIEW);
                dirIntent.setDataAndType(dirUri, "vnd.android.document/directory");
                dirIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                activity.startActivity(dirIntent);
            } catch (Exception e) {
                Toast.makeText(activity, "文件已保存至系统 Download 目录", Toast.LENGTH_SHORT).show();
            }
        });
    }

    @JavascriptInterface
    public String listLocalDownloads() {
        JSONArray result = new JSONArray();
        Cursor cursor = null;
        try {
            Uri collection = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ? MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    : MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
            };
            String sortOrder = MediaStore.MediaColumns.DATE_MODIFIED + " DESC";
            cursor = activity.getContentResolver().query(collection, projection, null, null, sortOrder);
            if (cursor != null) {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                int nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
                int sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
                int dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED);
                int count = 0;
                while (cursor.moveToNext() && count < 100) {
                    String name = cursor.getString(nameCol);
                    if (name == null || name.isEmpty()) continue;
                    long id = cursor.getLong(idCol);
                    String contentUri = ContentUris.withAppendedId(collection, id).toString();
                    JSONObject obj = new JSONObject();
                    obj.put("name", name);
                    obj.put("size", cursor.getLong(sizeCol));
                    obj.put("mtime", cursor.getLong(dateCol) * 1000L);
                    obj.put("uri", contentUri);
                    result.put(obj);
                    count++;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                try { cursor.close(); } catch (Exception ignored) {}
            }
        }
        return result.toString();
    }

    public boolean hasGalleryPermission() {
        String perm = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return ContextCompat.checkSelfPermission(activity, perm) == PackageManager.PERMISSION_GRANTED;
    }

    public void requestInitialPermissionsIfNeeded() {
        SharedPreferences prefs = activity.getSharedPreferences("workstation_prefs", Context.MODE_PRIVATE);
        if (prefs.getBoolean("initial_perms_requested_v1", false)) return;
        ArrayList<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES);
            }
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        } else {
            if (ContextCompat.checkSelfPermission(activity, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                    && ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        prefs.edit().putBoolean("initial_perms_requested_v1", true).apply();
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(activity, needed.toArray(new String[0]), REQ_CODE_INITIAL_PERMS);
        }
    }

    public void onPermissionsResult(int requestCode, int[] grantResults) {
        if (requestCode == REQ_CODE_GALLERY_PERM && pendingPickLatestGallery) {
            pendingPickLatestGallery = false;
            if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                dispatchLatestGalleryImage();
            } else {
                Toast.makeText(activity, "未授予相册权限，无法读取首张图片", Toast.LENGTH_SHORT).show();
            }
        }
    }

    @JavascriptInterface
    public void pickLatestGalleryImage() {
        if (!hasGalleryPermission()) {
            pendingPickLatestGallery = true;
            String perm = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    ? Manifest.permission.READ_MEDIA_IMAGES
                    : Manifest.permission.READ_EXTERNAL_STORAGE;
            activity.runOnUiThread(() ->
                    ActivityCompat.requestPermissions(activity, new String[]{perm}, REQ_CODE_GALLERY_PERM));
            return;
        }
        dispatchLatestGalleryImage();
    }

    private void dispatchLatestGalleryImage() {
        new Thread(() -> {
            Cursor c = null;
            try {
                ContentResolver cr = activity.getContentResolver();
                String[] proj = new String[]{MediaStore.Images.Media._ID};
                String sort = MediaStore.Images.Media.DATE_ADDED + " DESC";
                c = cr.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, null, null, sort);
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(c.getColumnIndexOrThrow(MediaStore.Images.Media._ID));
                    Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
                    JSONObject obj = readUriToJson(uri);
                    if (obj != null) {
                        final String jsArg = JSONObject.quote(obj.toString());
                        webView.post(() -> webView.evaluateJavascript(
                                "window.onLhyGalleryImage && window.onLhyGalleryImage(" + jsArg + ");", null));
                        return;
                    }
                }
                activity.runOnUiThread(() ->
                        Toast.makeText(activity, "相册中未找到图片", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                activity.runOnUiThread(() ->
                        Toast.makeText(activity, "读取相册首张图片失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            } finally {
                if (c != null) c.close();
            }
        }).start();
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
