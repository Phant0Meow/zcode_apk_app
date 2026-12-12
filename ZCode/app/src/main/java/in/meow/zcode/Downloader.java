package in.meow.zcode;

import android.app.DownloadManager;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.URLUtil;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * 网页里的文件下载，分两种：
 * <ul>
 *   <li>直链：交给系统下载器，带上站点的 cookie；</li>
 *   <li>blob 链接：由网页读出内容分块传过来，这里落到「下载」目录。</li>
 * </ul>
 */
final class Downloader {
    private static final String TAG = "ZCode";
    private static final long MAX_BLOB_BYTES = 512L * 1024 * 1024;
    private static final long BLOB_IDLE_TIMEOUT_MS = 30_000;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ZCode-Downloader");
        thread.setDaemon(true);
        return thread;
    });
    /** 当前正在写的 blob 下载；同一时间只处理一个。 */
    private BlobSession session;
    /** 网页中途不传了（比如页面被关掉）时，把没写完的文件收掉。在构造函数里初始化。 */
    private final Runnable blobIdleTimeout;

    private static final class BlobSession {
        OutputStream out;
        Uri uri;
        File file;
        String name;
    }

    Downloader(Context context) {
        this.context = context.getApplicationContext();
        this.blobIdleTimeout = () -> runIo(() -> {
            if (session != null) abort(session, this.context.getString(R.string.download_failed));
        });
    }

    // ---------- 直链 ----------

    /**
     * @param wantedName 网页用 download 属性指定的文件名；没有就按响应头和地址猜
     * @param siteHost   网页所在站点的主机名；下载它的地址时带上 WebView 里的 cookie
     */
    void enqueueHttp(String url, String userAgent, String contentDisposition, String mimeType,
            String wantedName, String siteHost) {
        // guessFileName 对以 / 结尾的地址会给回 null
        String name = safeFileName(wantedName != null ? wantedName
                : URLUtil.guessFileName(url, contentDisposition, mimeType), "download");
        try {
            DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager == null) throw new IllegalStateException("no DownloadManager");
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setTitle(name);
            request.setDescription(context.getString(R.string.download_desc));
            if (userAgent != null && !userAgent.isEmpty()) request.addRequestHeader("User-Agent", userAgent);
            if (siteHost != null && siteHost.equalsIgnoreCase(LinkStore.hostOf(url))) {
                // 系统下载器不带 WebView 的登录态，站点的 cookie 得手动带上
                String cookie = CookieManager.getInstance().getCookie(url);
                if (cookie != null && !cookie.isEmpty()) request.addRequestHeader("Cookie", cookie);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            } else {
                // 旧系统写公共「下载」目录需要存储权限，这里退而放到应用自己的外部目录
                request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name);
            }
            manager.enqueue(request);
            toast(context.getString(R.string.download_started, name));
        } catch (Exception e) {
            Log.w(TAG, "download failed", e);
            toast(context.getString(R.string.download_failed));
        }
    }

    // ---------- blob / data ----------

    void beginBlob(String mime, long size, String name) {
        runIo(() -> {
            if (session != null) abort(session, null);
            if (size > MAX_BLOB_BYTES) {
                toast(context.getString(R.string.download_too_large));
                return;
            }
            BlobSession s = new BlobSession();
            try {
                s.name = open(s, mime.isEmpty() ? "application/octet-stream" : mime, name);
                session = s;
                armIdleTimeout();
            } catch (Exception e) {
                Log.w(TAG, "cannot create download file", e);
                abort(s, context.getString(R.string.download_failed));
            }
        });
    }

    void blobPart(String base64) {
        runIo(() -> {
            BlobSession s = session;
            if (s == null) return;
            try {
                byte[] chunk = Base64.decode(base64, Base64.DEFAULT);
                s.out.write(chunk);
                armIdleTimeout();
            } catch (Exception e) {
                Log.w(TAG, "download write failed", e);
                abort(s, context.getString(R.string.download_failed));
            }
        });
    }

    void blobEnd() {
        runIo(() -> {
            BlobSession s = session;
            if (s == null) return;
            session = null;
            main.removeCallbacks(blobIdleTimeout);
            try {
                s.out.flush();
                s.out.close();
                if (s.uri != null) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0L);
                    context.getContentResolver().update(s.uri, values, null, null);
                }
                toast(context.getString(R.string.download_saved, s.name));
            } catch (Exception e) {
                Log.w(TAG, "download finish failed", e);
                abort(s, context.getString(R.string.download_failed));
            }
        });
    }

    /** 网页那边读不出内容（地址已被作废等）。文件都还没建也要说一声，不能让下载悄悄没影。 */
    void blobFail() {
        runIo(() -> {
            BlobSession s = session;
            session = null;
            if (s != null) abort(s, context.getString(R.string.download_failed));
            else toast(context.getString(R.string.download_failed));
        });
    }

    /**
     * data: 链接（浏览器把内容直接编码在地址里的下载）。
     *
     * @param wantedName 网页用 download 属性指定的文件名，没有就为 null
     */
    void saveDataUrl(String dataUrl, String wantedName) {
        String name = safeFileName(wantedName, "download");
        int comma = dataUrl.indexOf(',');
        String head = comma > 5 ? dataUrl.substring(5, comma) : "";
        boolean base64 = head.contains(";base64");
        String mime = head.split(";")[0].trim();
        String payload = comma < 0 ? "" : dataUrl.substring(comma + 1);
        if (base64) {
            beginBlob(mime, payload.length(), name);
            blobPart(payload);
            blobEnd();
        } else {
            byte[] bytes = Uri.decode(payload).getBytes(StandardCharsets.UTF_8);
            runIo(() -> {
                BlobSession s = new BlobSession();
                try {
                    s.name = open(s, mime.isEmpty() ? "text/plain" : mime, name);
                    s.out.write(bytes);
                    s.out.close();
                    if (s.uri != null) markReady(s.uri);
                    toast(context.getString(R.string.download_saved, s.name));
                } catch (Exception e) {
                    abort(s, context.getString(R.string.download_failed));
                }
            });
        }
    }

    void shutdown() {
        io.shutdown();
    }

    // ---------- 内部：只在 io 线程里跑 ----------

    /** 新建目标文件并打开输出流，返回最终文件名。 */
    private String open(BlobSession s, String mime, String name) throws IOException {
        String fileName = safeFileName(name, "download");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1L);
            s.uri = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (s.uri == null) throw new IOException("MediaStore insert failed");
            s.out = context.getContentResolver().openOutputStream(s.uri);
        } else {
            File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = new File(context.getFilesDir(), "downloads");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            File file = new File(dir, fileName);
            for (int i = 1; file.exists(); i++) file = new File(dir, withSuffix(fileName, " (" + i + ")"));
            s.file = file;
            s.out = new FileOutputStream(file);
            fileName = file.getName();
        }
        if (s.out == null) throw new IOException("cannot open output");
        return fileName;
    }

    private void markReady(Uri uri) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0L);
        context.getContentResolver().update(uri, values, null, null);
    }

    private void abort(BlobSession s, String message) {
        if (session == s) session = null;
        main.removeCallbacks(blobIdleTimeout);
        try {
            if (s.out != null) s.out.close();
        } catch (IOException ignored) {
            // 关闭失败无所谓，文件马上要删
        }
        if (s.uri != null) context.getContentResolver().delete(s.uri, null, null);
        if (s.file != null) s.file.delete();
        if (message != null) toast(message);
    }

    private void armIdleTimeout() {
        main.removeCallbacks(blobIdleTimeout);
        main.postDelayed(blobIdleTimeout, BLOB_IDLE_TIMEOUT_MS);
    }

    private void runIo(Runnable task) {
        try {
            io.execute(task);
        } catch (RejectedExecutionException ignored) {
            // Activity 已销毁，下载线程已关闭
        }
    }

    private void toast(String message) {
        main.post(() -> android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show());
    }

    /** 去掉路径分隔符等危险字符，限制长度。 */
    static String safeFileName(String raw, String fallback) {
        String name = raw == null ? "" : raw.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) name = fallback;
        if (name.length() > 120) name = name.substring(0, 120);
        return name;
    }

    /** "a.zip" → "a (1).zip"；没有扩展名就直接接在后面。 */
    private static String withSuffix(String name, String suffix) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) + suffix + name.substring(dot) : name + suffix;
    }
}
