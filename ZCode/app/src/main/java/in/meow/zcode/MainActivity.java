package in.meow.zcode;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebChromeClient.CustomViewCallback;
import android.webkit.WebChromeClient.FileChooserParams;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ZCode 的主界面：一个全屏 WebView 加上几层辅助 UI（进度条、重连面板、弹出窗口、全屏视频）。
 * 打开的就是用户保存的专属链接（见 LinkStore）；还没有链接时先请用户粘贴一次（见 LinkActivity）。
 *
 * 壳负责的事：
 * <ul>
 *   <li>断网 / 5xx / 超时的自动重试；</li>
 *   <li>文件上传（相册、文档）、文件下载；</li>
 *   <li>当前页面里的跳转（包括 ZCode 网页登录时跳到 z.ai / 智谱的登录页）留在 App 内，
 *       ZCode 页面弹出的站外新窗口交给系统浏览器；</li>
 *   <li>状态栏/导航栏/键盘/刘海的边距，并跟随网页的深浅色主题。</li>
 * </ul>
 */
public class MainActivity extends Activity
        implements ShellWebViewClient.Host, ShellWebChromeClient.Host, ShellBridge.Listener {

    private static final String TAG = "ZCode";
    private static final int REQ_FILE = 0x5d01;
    private static final int REQ_PERM = 0x5d02;
    private static final int MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT;

    /** 自己发起的加载迟迟没有开始（服务器不回包）多久算超时。 */
    private static final long PRE_START_TIMEOUT_MS = 30_000L;
    /** 页面开始加载后多久没有任何进展，就提示用户可以手动重载。 */
    private static final long STALL_AFTER_MS = 40_000L;
    private static final long STALL_POLL_MS = 5_000L;
    /** 加载失败后 WebView 还会提交一次错误页，这段时间内的 onPageStarted 不算加载成功。 */
    private static final long IGNORE_START_WINDOW_MS = 1_500L;
    /**
     * 新窗口创建后先藏着，等这么久还没有真正的导航就把窗口显示出来。
     * 站外链接一开窗就会被拦下交给系统浏览器，窗口随即关掉，不会闪一下空窗口；
     * 而先 window.open() 开一个空窗口、再给它赋地址的写法，以及 window.open('about:blank') 之后
     * 由原页面往里写内容的窗口，都不会有加载事件，只能靠时间来显示。
     * 时长取得比较宽：应用启动后第一次开窗口明显慢（实测冷启动时从开窗到收掉要 200ms 左右，热了以后只要 20~30ms）。
     */
    private static final long POPUP_REVEAL_DELAY_MS = 500L;
    /** 网页报告“下载文件名”的回调可能比下载事件晚到一瞬：没等到记录时先缓这么久再放弃。 */
    private static final long DOWNLOAD_NAME_GRACE_MS = 300L;
    /** 5xx 重试到这个次数还没好，说明不是几秒钟的抖动，提示语换成“可能要更久”。 */
    private static final int LONG_OUTAGE_RETRIES = 12;

    private static final String STATE_URL = "url";
    /** 存档时在用的链接：之后在长按菜单里换过链接的话，存档里那个旧地址就不能再恢复。 */
    private static final String STATE_HOME = "home";
    private static final String STATE_DARK = "dark";
    private static final String STATE_BG = "bg";

    private enum FailKind {
        NETWORK(true), SERVER(true), TIMEOUT(true),
        LINK(false), SECURITY(false);

        /** 这类失败值不值得不停地自动重试。 */
        final boolean autoRetry;

        FailKind(boolean autoRetry) {
            this.autoRetry = autoRetry;
        }
    }

    // ---------- 视图 ----------
    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private FrameLayout webSlot;
    private FrameLayout popupContainer;
    private FrameLayout fullscreenLayer;
    private View popupLayer;
    private View popupBar;
    private View errorPanel;
    private View errorSpinner;
    private View stallBanner;
    private TextView errorTitle;
    private TextView errorMessage;
    private TextView errorCount;
    private TextView errorRetry;
    private TextView popupTitle;
    private TextView popupClose;
    private TextView stallTitle;
    private TextView stallMsg;
    private TextView stallReload;
    private ImageView errorIcon;
    private ProgressBar progress;

    // ---------- WebView ----------
    private WebView web;
    private WebView popupWeb;
    private boolean popupVisible;
    private WebChromeClient.CustomViewCallback fullscreenCallback;

    // ---------- 状态 ----------
    private Downloader downloader;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private UiTheme ui;
    /** 网页报告的主题；null 表示还不知道，此时用 ZCode 的默认深色。 */
    private Boolean pageDark;
    private Integer pageBg;
    private String currentUrl;
    private boolean resumed;
    /** 当前在用的链接（用户保存的专属链接）和它的主机名；链接为 null 表示还没设置过。 */
    private String homeUrl;
    private String homeHost;
    /** 保存的链接实际落地的地址（站点可能把它重定向一次）；判断“主页 404”时两个地址都算。 */
    private String homeDocumentUrl;
    /** 下一次真正开始的页面加载是不是保存的链接这一次。 */
    private boolean expectingHomeDocument;
    /** 这次打开期间已经请用户去粘贴过链接了；用户没粘贴就返回，那就直接退出，不反复追问。 */
    private boolean setupRequested;

    private boolean recovering;
    private boolean autoRetry;
    private int retryAttempts;
    private String retryUrl;
    private long ignorePageStartsUntil;
    private boolean clearHistoryOnFinish;

    private boolean preStartPending;
    private String preStartUrl;
    private boolean loading;
    private long lastActivityAt;

    private ValueCallback<Uri[]> pendingFileCallback;
    private PermissionRequest pendingPermission;
    /** 已关闭、等着销毁的弹出窗口 WebView。 */
    private final List<WebView> zombies = new ArrayList<>();
    /** 网页里刚点过的“带 download 属性的链接”：地址 → 想要的文件名。只留最近十几条。 */
    private final LinkedHashMap<String, String> downloadNames = new LinkedHashMap<>(16, 0.75f) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 16;
        }
    };

    private final Runnable retryRunnable = new Runnable() {
        @Override
        public void run() {
            // 刚失败后的那一小段时间里，WebView 还会提交自己的错误页。等它过去再重试，
            // 否则真正的加载成功会被当成错误页忽略掉，面板就永远盖着了。
            long wait = ignorePageStartsUntil - SystemClock.uptimeMillis();
            if (wait > 0) {
                handler.postDelayed(this, wait + 50);
                return;
            }
            retryAttempts++;
            updateRetryCount();
            startLoad(retryUrl == null ? homeUrl : retryUrl, true);
        }
    };

    private final Runnable stallPoll = new Runnable() {
        @Override
        public void run() {
            if (!loading || !resumed) return;
            if (SystemClock.uptimeMillis() - lastActivityAt >= STALL_AFTER_MS) {
                stallBanner.setVisibility(View.VISIBLE);
                return;
            }
            handler.postDelayed(this, STALL_POLL_MS);
        }
    };

    private final Runnable preStartTimeout = () -> {
        if (!preStartPending) return;
        preStartPending = false;
        if (!isSite(preStartUrl)) {
            // 站外页面不归壳管：连接出了问题让 WebView 显示它自己的错误页，不重试也不盖面板
            loading = false;
            handler.removeCallbacks(stallPoll);
            return;
        }
        fail(preStartUrl, FailKind.TIMEOUT, 0, "");
    };

    private final Runnable popupReveal = this::revealPopup;

    // =====================================================================
    // 生命周期
    // =====================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setupWindow();

        setContentView(R.layout.activity_main);
        bindViews();
        if (BuildConfig.WEB_DEBUG) WebView.setWebContentsDebuggingEnabled(true);
        downloader = new Downloader(this);
        homeUrl = LinkStore.get(this);
        homeHost = LinkStore.hostOf(homeUrl);

        if (savedInstanceState != null && homeUrl != null && homeUrl.equals(savedInstanceState.getString(STATE_HOME))) {
            pageDark = savedInstanceState.containsKey(STATE_DARK) ? savedInstanceState.getBoolean(STATE_DARK) : null;
            pageBg = savedInstanceState.containsKey(STATE_BG) ? savedInstanceState.getInt(STATE_BG) : null;
            // 只在同一站点内恢复上次停留的地址
            String last = savedInstanceState.getString(STATE_URL);
            currentUrl = homeHost.equals(LinkStore.hostOf(last)) ? last : null;
        }
        applyUiTheme();
        if (homeUrl != null) {
            installWebView(savedInstanceState);
            registerNetworkCallback();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        String link = LinkStore.get(this);
        if (link == null) {
            // 第一次打开：请用户粘贴一次链接。如果是从粘贴界面按返回出来的（仍然没有链接），就退出
            if (setupRequested) {
                finish();
                return;
            }
            setupRequested = true;
            handler.post(this::openLinkEditor);
            return;
        }
        if (!link.equals(homeUrl)) {
            // 在桌面长按菜单里改了链接：换一个新的 WebView 从新链接打开，旧页面的主题也不沿用
            homeUrl = link;
            homeHost = LinkStore.hostOf(link);
            homeDocumentUrl = null;
            pageDark = null;
            pageBg = null;
            currentUrl = null;
            applyUiTheme();
            installWebView(null);
            registerNetworkCallback();
            return;
        }
        applyUiTheme();
        syncPageTheme();
        if (loading) scheduleStallCheck();
        if (recovering && autoRetry) {
            handler.removeCallbacks(retryRunnable);
            handler.postDelayed(retryRunnable, 500);
        }
    }

    private void openLinkEditor() {
        startActivity(new Intent(this, LinkActivity.class));
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(retryRunnable);
        // 站点的登录 cookie 尽快落盘，避免刚登录就被系统回收进程后丢失
        try {
            CookieManager.getInstance().flush();
        } catch (RuntimeException ignored) {
            // WebView 已不可用时无所谓
        }
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_URL, currentUrl);
        outState.putString(STATE_HOME, homeUrl);
        if (pageDark != null) outState.putBoolean(STATE_DARK, pageDark);
        if (pageBg != null) outState.putInt(STATE_BG, pageBg);
    }

    @Override
    protected void onDestroy() {
        if (networkCallback != null) {
            try {
                connectivity.unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException ignored) {
                // 系统已自行注销
            }
            networkCallback = null;
        }
        handler.removeCallbacksAndMessages(null);
        closePopup();
        for (WebView zombie : zombies) destroyWebView(zombie);
        zombies.clear();
        WebView old = web;
        web = null;
        if (old != null) {
            webSlot.removeView(old);
            destroyWebView(old);
        }
        if (fullscreenCallback != null) fullscreenCallback.onCustomViewHidden();
        if (downloader != null) downloader.shutdown();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // 折叠/展开、旋转、切深色模式都不重建 Activity，网页状态不丢；这里只需重新对齐颜色
        applyUiTheme();
        syncPageTheme();
    }

    @Override
    public void onBackPressed() {
        if (fullscreenCallback != null) {
            exitFullscreen();
            return;
        }
        if (popupWeb != null) {
            if (popupWeb.canGoBack()) popupWeb.goBack();
            else closePopup();
            return;
        }
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        if (web != null && !isSite(currentUrl)) {
            // 站外页面已经退无可退（比如它是用「替换」而不是「跳转」过来的）：回 ZCode 的链接
            startLoad(homeUrl, false);
            return;
        }
        // 已经是网页的第一页：退到后台而不是销毁，回来时页面状态还在
        moveTaskToBack(true);
    }

    // =====================================================================
    // 窗口、边距、系统栏
    // =====================================================================

    private void setupWindow() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 内容铺到屏幕边缘，状态栏/导航栏/键盘/刘海的位置由 setupInsets 用内边距让开
            window.setDecorFitsSystemWindows(false);
            window.getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(window.getAttributes());
        }
    }

    private void setupInsets() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (fullscreenCallback != null) {
                v.setPadding(0, 0, 0, 0);
            } else {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            }
            // 让过了内边距，就不再把边距传给 WebView，免得网页自己再让一遍
            return WindowInsets.CONSUMED;
        });
        root.requestApplyInsets();
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        webSlot = findViewById(R.id.web_slot);
        progress = findViewById(R.id.progress);
        popupLayer = findViewById(R.id.popup_layer);
        popupBar = findViewById(R.id.popup_bar);
        popupContainer = findViewById(R.id.popup_container);
        popupTitle = findViewById(R.id.popup_title);
        popupClose = findViewById(R.id.popup_close);
        popupClose.setOnClickListener(v -> closePopup());
        fullscreenLayer = findViewById(R.id.fullscreen_layer);
        stallBanner = findViewById(R.id.stall_banner);
        stallTitle = findViewById(R.id.stall_title);
        stallMsg = findViewById(R.id.stall_msg);
        stallReload = findViewById(R.id.stall_reload);
        stallReload.setOnClickListener(v -> reloadCurrent());
        errorPanel = findViewById(R.id.error_panel);
        errorIcon = findViewById(R.id.error_icon);
        errorTitle = findViewById(R.id.error_title);
        errorMessage = findViewById(R.id.error_message);
        errorCount = findViewById(R.id.error_count);
        errorSpinner = findViewById(R.id.error_spinner);
        errorRetry = findViewById(R.id.error_retry);
        errorRetry.setOnClickListener(v -> {
            if (web == null) {
                recreate();           // 系统 WebView 当时不可用：整个 Activity 重来一遍
            } else {
                retryRunnable.run();
            }
        });
    }

    /** 壳自身的颜色全部按当前主题重设一遍。 */
    private void applyUiTheme() {
        ui = UiTheme.resolve(pageDark, pageBg);
        root.setBackgroundColor(ui.bg);
        popupLayer.setBackgroundColor(ui.bg);
        popupBar.setBackgroundColor(ui.surface);
        errorPanel.setBackgroundColor(ui.bg);
        errorIcon.setColorFilter(ui.fg);
        errorTitle.setTextColor(ui.fg);
        errorMessage.setTextColor(ui.fg);
        errorCount.setTextColor(ui.muted);
        popupTitle.setTextColor(ui.fg);
        popupClose.setTextColor(ui.fg);
        stallTitle.setTextColor(ui.fg);
        stallMsg.setTextColor(ui.muted);
        stallReload.setTextColor(ui.fg);
        stallBanner.setBackground(roundRect(ui.surface, 0));
        errorRetry.setBackground(roundRect(ui.surface, 44));
        errorRetry.setTextColor(ui.fg);
        progress.setProgressTintList(ColorStateList.valueOf(ui.fg));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        ((ProgressBar) errorSpinner).setIndeterminateTintList(ColorStateList.valueOf(ui.fg));
        applySystemBars();
    }

    private void applySystemBars() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(ui.lightBars ? 0 : mask, mask);
            }
        } else {
            // 旧系统不走全面屏：直接把系统栏涂成网页底色，效果一样
            window.setStatusBarColor(ui.bg);
            window.setNavigationBarColor(ui.bg);
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                light |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            window.getDecorView().setSystemUiVisibility(ui.lightBars ? 0 : light);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 系统默认会给透明导航栏垫一层对比色，这里自己管了，关掉
            window.setNavigationBarContrastEnforced(false);
        }
    }

    private GradientDrawable roundRect(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(color);
        drawable.setCornerRadius(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, radiusDp / 2f,
                getResources().getDisplayMetrics()));
        return drawable;
    }

    // =====================================================================
    // WebView 的创建与加载
    // =====================================================================

    private WebView createWebView(boolean popup) {
        WebView webView = WebViewSetup.create(this,
                new ShellWebViewClient(this, popup), new ShellWebChromeClient(this));
        webView.addJavascriptInterface(new ShellBridge(webView, this), WebViewSetup.JS_BRIDGE);
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                onDownload(webView, url, userAgent, contentDisposition, mimeType));
        return webView;
    }

    private void installWebView(Bundle state) {
        // 全屏视频的那个视图属于旧 WebView，先收掉再换
        if (fullscreenCallback != null) exitFullscreen();
        WebView old = web;
        web = null;
        if (old != null) {
            webSlot.removeView(old);
            destroyWebView(old);
        }
        closePopup();
        handler.removeCallbacks(preStartTimeout);
        handler.removeCallbacks(retryRunnable);
        handler.removeCallbacks(stallPoll);
        preStartPending = false;
        recovering = false;
        autoRetry = false;
        loading = false;
        hideError();
        hideStallBanner();
        setupInsets();

        try {
            web = createWebView(false);
        } catch (RuntimeException | LinkageError e) {
            // 极少数设备缺系统 WebView 组件
            Log.e(TAG, "cannot create WebView", e);
            showWebViewUnavailable();
            return;
        }
        webSlot.addView(web, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        if (state != null) {
            // 进程被系统回收后重建：直接重新打开上次停留的地址。页面内的状态（草稿等）本来就不在存档里，
            // 与其依赖 restoreState 的隐式重载，不如自己加载一次，顺便把历史栈清干净。
            clearHistoryOnFinish = true;
        }
        startLoad(currentUrl == null ? homeUrl : currentUrl, false);
    }

    private static void destroyWebView(WebView webView) {
        try {
            webView.stopLoading();
            if (webView.getParent() instanceof ViewGroup) {
                ((ViewGroup) webView.getParent()).removeView(webView);
            }
            webView.destroy();
        } catch (RuntimeException ignored) {
            // 渲染进程已不在时 destroy 可能抛，忽略即可
        }
    }

    /** 打开一个地址。retry=true 表示是自动重连中的一次尝试（保留面板和计数）。 */
    private void startLoad(String url, boolean retry) {
        if (web == null) return;
        handler.removeCallbacks(preStartTimeout);
        if (!retry) {
            hideError();
            recovering = false;
            autoRetry = false;
            retryAttempts = 0;
            closePopup();
            hideStallBanner();
            handler.removeCallbacks(stallPoll);
            loading = false;
        }
        preStartUrl = url;
        preStartPending = true;
        expectingHomeDocument = url != null && url.equals(homeUrl);
        handler.postDelayed(preStartTimeout, PRE_START_TIMEOUT_MS);
        web.loadUrl(url);
    }

    private void reloadCurrent() {
        startLoad(currentUrl == null ? homeUrl : currentUrl, false);
    }

    // =====================================================================
    // 加载失败与自动重试
    // =====================================================================

    @Override
    public void onMainFrameFailed(WebView view, String url, int statusCode, int errorCode, CharSequence description) {
        if (view != web) return;           // 弹出窗口里的失败让网页自己显示
        if (!isSite(url)) return;          // 外站页面不归壳管
        String detail = description == null ? "" : description.toString();
        if (statusCode != 0) {
            if (statusCode == 401 || statusCode == 403
                    || (statusCode == 404 && (url.equals(homeUrl) || url.equals(homeDocumentUrl)))) {
                // 服务器不认这个地址：多半是链接已经更换或失效了
                fail(url, FailKind.LINK, statusCode, "");
            } else if (statusCode == 502 || statusCode == 503 || statusCode == 504) {
                // 网关/服务临时不可用，一般很快恢复
                fail(url, FailKind.SERVER, statusCode, "");
            }
            // 其余状态码是网页自己的事，交给 WebView 原样显示
            return;
        }
        // 服务器要 HTTP 认证，而这个壳不带任何账号密码：同样按链接问题提示
        boolean linkProblem = errorCode == WebViewClient.ERROR_AUTHENTICATION
                || errorCode == WebViewClient.ERROR_PROXY_AUTHENTICATION
                || errorCode == WebViewClient.ERROR_UNSUPPORTED_AUTH_SCHEME;
        boolean security = errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE
                || detail.contains("ERR_CERT_") || detail.contains("ERR_SSL_");
        if (linkProblem) {
            fail(url, FailKind.LINK, 401, "");
        } else if (security) {
            fail(url, FailKind.SECURITY, -errorCode, detail);
        } else if (errorCode == WebViewClient.ERROR_TIMEOUT || detail.contains("TIMED_OUT")) {
            fail(url, FailKind.TIMEOUT, 0, "");
        } else {
            fail(url, FailKind.NETWORK, 0, "");
        }
    }

    private void fail(String url, FailKind kind, int code, String detail) {
        expectingHomeDocument = false;
        handler.removeCallbacks(preStartTimeout);
        preStartPending = false;
        handler.removeCallbacks(retryRunnable);
        handler.removeCallbacks(stallPoll);
        loading = false;
        hideStallBanner();
        ignorePageStartsUntil = SystemClock.uptimeMillis() + IGNORE_START_WINDOW_MS;
        if (web != null) web.stopLoading();

        retryUrl = retryTarget(url);
        recovering = true;
        autoRetry = kind.autoRetry;
        showError(kind, code, detail);
        if (autoRetry) scheduleRetry();
    }

    private void scheduleRetry() {
        handler.removeCallbacks(retryRunnable);
        if (!resumed) return;              // 不在前台时先不重试，回来再说
        // 1.5s、2s、2.5s … 封顶 5s：服务临时不可用一般只持续几秒到几十秒
        long delay = Math.min(5_000L, 1_000L + 500L * (retryAttempts + 1));
        handler.postDelayed(retryRunnable, delay);
    }

    /** 重试要打开的地址：不在本站的地址不能复用，一律回到保存的链接。 */
    private String retryTarget(String url) {
        return url != null && !url.isEmpty() && homeHost.equals(LinkStore.hostOf(url)) ? url : homeUrl;
    }

    private void showError(FailKind kind, int code, String detail) {
        String title;
        String message;
        switch (kind) {
            case SERVER:
                title = getString(R.string.err_server_title, code);
                // 重试了这么多次还没好，就不是“几秒钟的抖动”了，别再让人干等
                message = getString(retryAttempts >= LONG_OUTAGE_RETRIES
                        ? R.string.err_server_long_msg : R.string.err_server_msg);
                break;
            case TIMEOUT:
                title = getString(R.string.err_timeout_title);
                message = getString(R.string.err_timeout_msg);
                break;
            case LINK:
                title = getString(R.string.err_link_title, code);
                message = getString(R.string.err_link_msg);
                break;
            case SECURITY:
                title = getString(R.string.err_security_title);
                message = detail;
                break;
            default:
                title = getString(R.string.err_network_title);
                message = getString(R.string.err_network_msg);
        }
        if (!kind.autoRetry) {
            message += "\n\n" + getString(R.string.err_manual_hint);
        }
        errorTitle.setText(title);
        errorMessage.setText(message);
        errorSpinner.setVisibility(kind.autoRetry ? View.VISIBLE : View.GONE);
        updateRetryCount();
        errorPanel.setVisibility(View.VISIBLE);
    }

    private void updateRetryCount() {
        errorCount.setText(retryAttempts == 0 ? "" : getString(R.string.err_retry_count, retryAttempts));
    }

    private void hideError() {
        errorPanel.setVisibility(View.GONE);
    }

    private void showWebViewUnavailable() {
        recovering = false;
        autoRetry = false;
        retryUrl = homeUrl;
        errorTitle.setText(R.string.err_webview_title);
        errorMessage.setText(getString(R.string.err_webview_msg) + "\n\n" + getString(R.string.err_manual_hint));
        errorCount.setText("");
        errorSpinner.setVisibility(View.GONE);
        errorPanel.setVisibility(View.VISIBLE);
    }

    // =====================================================================
    // ShellWebViewClient.Host
    // =====================================================================

    @Override
    public boolean interceptNavigation(WebView view, String url, boolean popup) {
        if (popup && view != popupWeb) return true;   // 已经关掉的旧窗口还在回调，拦下即可
        String scheme = schemeOf(url);
        switch (scheme) {
            case "http":
            case "https":
                if (isSite(url)) {
                    if (popup) revealPopup();
                    return false;
                }
                if (popup && isSitePage(web)) {
                    // ZCode 自己的页面要在站外新窗口里打开的地址：交给系统浏览器。
                    // 先把新窗口收掉再去开浏览器（开浏览器慢），免得那个还藏着的空窗口到点闪出来
                    closePopup();
                    openInBrowser(Uri.parse(url));
                    return true;
                }
                // 其余的站外地址在 App 里跟着走。ZCode 网页登录时会自己整页跳到 z.ai / 智谱的登录页，
                // 登录完再跳回来：这一趟必须留在 App 里，登录结果才会存进 App 自己的网页存储；
                // 中途甩给系统浏览器的话，登录完只会停在浏览器里，App 这边还是没登录。
                // 登录页自己再开的窗口同理。按返回键可以一路退回 ZCode。
                if (popup) revealPopup();
                return false;
            case "about":
            case "blob":
            case "data":
            case "javascript":
                return false;
            case "intent":
                // 不执行网页塞进来的 intent://，避免被拿去调起任意组件
                if (popup) closePopup();
                return true;
            default:
                // mailto: / tel: 之类交给系统里对应的应用
                if (popup) closePopup();
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (ActivityNotFoundException | SecurityException e) {
                    toast(R.string.no_app_for_link);
                }
                return true;
        }
    }

    @Override
    public void onPageStarted(WebView view, String url, boolean popup) {
        installDownloadHook(view);
        if (popup) {
            if (view != popupWeb) return;
            // about:blank 不用管：窗口创建时已经排了一个“到点就显示”的任务
            if (url != null && !url.startsWith("about:")) revealPopup();
            return;
        }
        if (SystemClock.uptimeMillis() < ignorePageStartsUntil) return;
        currentUrl = url;
        // 站点把保存的链接重定向到别的地址（比如按语言跳到 /en/…）时，落地地址也当作主页看；
        // 重定向可能有好几跳，这里每次都记最新的，等这次加载结束再停止记录
        if (expectingHomeDocument && isSite(url)) homeDocumentUrl = url;
        preStartPending = false;
        handler.removeCallbacks(preStartTimeout);
        loading = true;
        lastActivityAt = SystemClock.uptimeMillis();
        hideStallBanner();
        scheduleStallCheck();
        if (recovering) {
            // 服务器回来了
            recovering = false;
            autoRetry = false;
            retryAttempts = 0;
            handler.removeCallbacks(retryRunnable);
            hideError();
            // 失败的加载在历史栈里留了几条空记录，清掉，免得按返回键时一条条重放
            clearHistoryOnFinish = true;
        }
    }

    @Override
    public void onPageFinished(WebView view, String url, boolean popup) {
        installDownloadHook(view);
        if (popup || view != web) return;
        if (SystemClock.uptimeMillis() < ignorePageStartsUntil) return;   // 那是错误页提交完了
        expectingHomeDocument = false;
        loading = false;
        handler.removeCallbacks(stallPoll);
        hideStallBanner();
        if (clearHistoryOnFinish) {
            clearHistoryOnFinish = false;
            web.clearHistory();
        }
        syncPageTheme();
    }

    @Override
    public void onLoadActivity(WebView view) {
        if (view == web) lastActivityAt = SystemClock.uptimeMillis();
    }

    @Override
    public void onRendererGone(WebView view) {
        if (view == popupWeb) {
            closePopup();
            return;
        }
        if (view != web || isFinishing()) return;
        // 渲染进程崩溃了：这个 WebView 不能再用，换一个新的重新打开当前页
        Log.w(TAG, "rebuilding WebView after renderer crash");
        toast("页面渲染进程已重启，正在重新加载");
        installWebView(null);
    }

    private void scheduleStallCheck() {
        handler.removeCallbacks(stallPoll);
        if (resumed) handler.postDelayed(stallPoll, STALL_POLL_MS);
    }

    private void hideStallBanner() {
        stallBanner.setVisibility(View.GONE);
    }

    // =====================================================================
    // ShellWebChromeClient.Host
    // =====================================================================

    @Override
    public void onProgress(WebView view, int newProgress) {
        if (view != web) return;
        progress.setProgress(newProgress);
        progress.setVisibility(newProgress >= 100 ? View.INVISIBLE : View.VISIBLE);
        lastActivityAt = SystemClock.uptimeMillis();
        // 页面可能先变得能操作、后才加载完：加载期间反复试着装钩子（装过了是空操作），别等到加载结束
        if (newProgress < 100) installDownloadHook(view);
    }

    @Override
    public void onTitle(WebView view, String title) {
        if (view == popupWeb && title != null && !title.isEmpty()) popupTitle.setText(title);
    }

    @Override
    public boolean onCreateWindow(WebView parent, Message resultMsg) {
        // 先开一个藏着的窗口接住这次请求，看到真实地址后再决定是留在 App 内还是交给系统浏览器。
        // 延后一拍再建，避免在 WebView 自己的回调里销毁/创建 WebView。
        handler.post(() -> createPopup(resultMsg));
        return true;
    }

    private void createPopup(Message resultMsg) {
        WebView popup;
        try {
            popup = createWebView(true);
        } catch (RuntimeException | LinkageError e) {
            Log.w(TAG, "cannot create popup WebView", e);
            return;
        }
        closePopup();
        popupWeb = popup;
        popupVisible = false;
        popupTitle.setText(R.string.app_name);
        popupContainer.addView(popup, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popup);
        resultMsg.sendToTarget();
        // 不丢弃：页面手里还握着这个窗口，可能马上往里写内容或让它跳转（浏览器也不会替页面关掉新窗口）
        handler.removeCallbacks(popupReveal);
        handler.postDelayed(popupReveal, POPUP_REVEAL_DELAY_MS);
    }

    private void revealPopup() {
        if (popupWeb == null || popupVisible) return;
        popupVisible = true;
        popupLayer.setVisibility(View.VISIBLE);
    }

    private void closePopup() {
        handler.removeCallbacks(popupReveal);
        WebView popup = popupWeb;
        popupWeb = null;
        popupVisible = false;
        popupLayer.setVisibility(View.GONE);
        popupContainer.removeAllViews();
        if (popup == null) return;
        // 这个方法常常是在 WebView 自己的回调里被调用的，销毁推后一拍；记下来，Activity 销毁时兜底清理
        zombies.add(popup);
        handler.post(() -> {
            zombies.remove(popup);
            destroyWebView(popup);
        });
    }

    @Override
    public void onCloseWindow(WebView window) {
        if (window == popupWeb) closePopup();
    }

    @Override
    public boolean onFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
        // 同一时刻只能挂一个选择请求，先把没回音的那个取消掉，否则之后的上传都点不动
        if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
        pendingFileCallback = callback;
        try {
            Intent chooser = Intent.createChooser(fileChooserIntent(params), getString(R.string.pick_file));
            startActivityForResult(chooser, REQ_FILE);
        } catch (ActivityNotFoundException | SecurityException e) {
            pendingFileCallback = null;
            callback.onReceiveValue(null);
            toast(R.string.no_file_picker);
        }
        return true;
    }

    /** 系统的文件/相册选择器：带上网页声明的类型（如 image/*）和是否可多选，不需要任何存储权限。 */
    private static Intent fileChooserIntent(FileChooserParams params) {
        Set<String> mimes = new LinkedHashSet<>();
        String[] accept = params.getAcceptTypes();
        if (accept != null) {
            for (String type : accept) {
                String mime = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
                if (mime.startsWith(".")) {
                    // ".pdf" 这种写法先换成 MIME 类型
                    String mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(mime.substring(1));
                    mime = mapped == null ? "" : mapped;
                }
                if (mime.contains("/")) mimes.add(mime);
            }
        }
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (mimes.size() == 1) {
            intent.setType(mimes.iterator().next());
        } else {
            intent.setType("*/*");
            if (!mimes.isEmpty()) intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toArray(new String[0]));
        }
        if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return intent;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || pendingFileCallback == null) return;
        ValueCallback<Uri[]> callback = pendingFileCallback;
        pendingFileCallback = null;
        List<Uri> uris = new ArrayList<>();
        if (resultCode == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
            }
            if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
        }
        // 用户取消时必须回 null，网页的文件输入框才会复位
        callback.onReceiveValue(uris.isEmpty() ? null : uris.toArray(new Uri[0]));
    }

    @Override
    public void onPermissionRequest(PermissionRequest request) {
        boolean ours = false;
        try {
            ours = homeHost != null && homeHost.equals(LinkStore.hostOf(request.getOrigin().toString()));
        } catch (RuntimeException ignored) {
            // 拿不到来源就当不是本站
        }
        boolean wantsAudio = false;
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) wantsAudio = true;
        }
        if (!ours || !wantsAudio) {
            // 只放行本站的麦克风（语音输入）；摄像头等没有声明权限，一律拒绝
            denyQuietly(request);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            // 以前授权过：直接放行，不用再绕系统一圈
            request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
            return;
        }
        if (pendingPermission != null) denyQuietly(pendingPermission);
        pendingPermission = request;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_PERM);
    }

    @Override
    public void onPermissionRequestCanceled(PermissionRequest request) {
        if (request == pendingPermission) pendingPermission = null;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM || pendingPermission == null) return;
        PermissionRequest request = pendingPermission;
        pendingPermission = null;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
        } else {
            denyQuietly(request);
        }
    }

    private static void denyQuietly(PermissionRequest request) {
        try {
            request.deny();
        } catch (RuntimeException ignored) {
            // 请求已经失效
        }
    }

    @Override
    public void onShowCustomView(View view, CustomViewCallback callback) {
        if (fullscreenCallback != null) {
            callback.onCustomViewHidden();
            return;
        }
        fullscreenCallback = callback;
        fullscreenLayer.addView(view, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        fullscreenLayer.setVisibility(View.VISIBLE);
        setSystemBarsHidden(true);
        root.requestApplyInsets();
    }

    @Override
    public void onHideCustomView() {
        exitFullscreen();
    }

    private void exitFullscreen() {
        if (fullscreenCallback == null) return;
        WebChromeClient.CustomViewCallback callback = fullscreenCallback;
        fullscreenCallback = null;
        fullscreenLayer.removeAllViews();
        fullscreenLayer.setVisibility(View.GONE);
        callback.onCustomViewHidden();
        setSystemBarsHidden(false);
        root.requestApplyInsets();
    }

    private void setSystemBarsHidden(boolean hidden) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller == null) return;
            if (hidden) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.systemBars());
            } else {
                controller.show(WindowInsets.Type.systemBars());
            }
        } else {
            int flags = hidden
                    ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                    : 0;
            getWindow().getDecorView().setSystemUiVisibility(flags);
            if (!hidden) applySystemBars();
        }
    }

    // =====================================================================
    // ShellBridge.Listener（网页 → 原生）
    // =====================================================================

    @Override
    public void onPageTheme(WebView source, String mode, String cssBackground) {
        if (source != web) return;
        // 连接失败时 WebView 会显示自己的错误页，那时网页报的不是站点主题，不采纳
        if (recovering) return;
        if ("dark".equals(mode)) pageDark = Boolean.TRUE;
        else if ("light".equals(mode)) pageDark = Boolean.FALSE;
        pageBg = UiTheme.parseColor(cssBackground);
        if (pageDark == null && pageBg == null) return;
        applyUiTheme();
    }

    /** 请网页现在上报一次主题（刚加载完、从后台回来、系统切了深浅色时）。 */
    private void syncPageTheme() {
        if (web == null || currentUrl == null) return;
        web.evaluateJavascript(ShellBridge.JS_THEME, null);
    }

    // 下载相关的回调都带着来源窗口：站外页面（只可能是登录时路过的）一律不理，不给它往手机里写文件的机会

    @Override
    public void onBlobBegin(WebView source, String mime, long size, String name) {
        if (!isSitePage(source)) return;
        downloader.beginBlob(mime, size, name);
    }

    @Override
    public void onBlobPart(WebView source, String base64) {
        if (!isSitePage(source)) return;
        downloader.blobPart(base64);
    }

    @Override
    public void onBlobEnd(WebView source) {
        if (!isSitePage(source)) return;
        downloader.blobEnd();
    }

    @Override
    public void onBlobFail(WebView source) {
        if (!isSitePage(source)) return;
        downloader.blobFail();
    }

    @Override
    public void onDownloadName(WebView source, String url, String name) {
        if (url != null && name != null && !name.isEmpty() && isSitePage(source)) downloadNames.put(url, name);
    }

    private void onDownload(WebView source, String url, String userAgent, String contentDisposition,
            String mimeType) {
        Log.i(TAG, "download " + url);
        if (!isSitePage(source)) {
            Log.w(TAG, "download ignored: not on the ZCode site");
            return;
        }
        // 新窗口里点出来的下载不会留下页面：交出去以后把这个空窗口关掉
        // （blob 还得靠这个窗口里的网页读出来，先留着）
        if (source == popupWeb && !url.startsWith("blob:")) closePopup();
        String fallback = Downloader.safeFileName(
                URLUtil.guessFileName(url, contentDisposition, mimeType), "download");
        if (url.startsWith("blob:")) {
            // blob 只存在于网页里，得由网页自己读出来；它想要的文件名也是网页在点击那一刻记下的
            source.evaluateJavascript(ShellBridge.jsReadBlob(url, fallback), null);
        } else if (url.startsWith("data:") || isHttp(url)) {
            // 网页报告文件名的回调可能比这个事件晚到一瞬：已经有记录就马上开始，没有就稍等再看一眼
            String wanted = downloadNames.get(url);
            if (wanted == null) {
                handler.postDelayed(() -> saveFromUrl(url, userAgent, contentDisposition, mimeType,
                        downloadNames.remove(url)), DOWNLOAD_NAME_GRACE_MS);
            } else {
                downloadNames.remove(url);
                saveFromUrl(url, userAgent, contentDisposition, mimeType, wanted);
            }
        } else {
            toast(R.string.download_failed);
        }
    }

    /** wantedName 是网页用 download 属性指定的文件名，没有就为 null（按响应头和地址猜）。 */
    private void saveFromUrl(String url, String userAgent, String contentDisposition, String mimeType,
            String wantedName) {
        if (url.startsWith("data:")) {
            downloader.saveDataUrl(url, wantedName);
        } else {
            downloader.enqueueHttp(url, userAgent, contentDisposition, mimeType, wantedName, homeHost);
        }
    }

    /** 把“记下链接 download 文件名”的钩子装进这个 WebView 当前的文档。脚本幂等，重复调用没有副作用。 */
    private void installDownloadHook(WebView view) {
        // 已经换掉的旧窗口不会再有需要记名的下载，而且可能已经销毁了
        if (view == web || view == popupWeb) view.evaluateJavascript(ShellBridge.JS_DOWNLOAD_NAMES, null);
    }

    // =====================================================================
    // 网络恢复
    // =====================================================================

    private void registerNetworkCallback() {
        if (networkCallback != null) return;   // 已经在监听了
        connectivity = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivity == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                // 断网恢复后不必等下一个重试间隔，马上再试一次
                handler.post(() -> {
                    if (resumed && recovering && autoRetry) retryRunnable.run();
                });
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException e) {
            Log.w(TAG, "cannot watch network changes", e);
            networkCallback = null;
        }
    }

    // =====================================================================
    // 小工具
    // =====================================================================

    private static String schemeOf(String url) {
        if (url == null) return "";
        int colon = url.indexOf(':');
        return colon < 0 ? "" : url.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    private static boolean isHttp(String url) {
        String scheme = schemeOf(url);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    /** 是不是网页所在的站点（和保存的链接同一个主机）。 */
    private boolean isSite(String url) {
        return homeHost != null && homeHost.equals(LinkStore.hostOf(url));
    }

    /** 这个 WebView 当前显示的是不是 ZCode 站点的页面。 */
    private boolean isSitePage(WebView view) {
        return view != null && isSite(view.getUrl());
    }

    private void openInBrowser(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            // 让浏览器开在它自己的任务里，别叠在 ZCode 的任务上（有的浏览器默认会叠上来）
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            toast(R.string.no_app_for_link);
        }
    }

    private void toast(int resId) {
        toast(getString(resId));
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
