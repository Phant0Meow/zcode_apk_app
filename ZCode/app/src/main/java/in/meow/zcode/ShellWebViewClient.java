package in.meow.zcode;

import android.graphics.Bitmap;
import android.net.http.SslError;
import android.util.Log;
import android.webkit.HttpAuthHandler;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 主页面与弹出窗口共用的 WebViewClient：导航策略、加载失败上报。
 */
final class ShellWebViewClient extends WebViewClient {

    interface Host {
        /** 主框架要导航到 url；返回 true 表示壳已接管，WebView 不要再加载。 */
        boolean interceptNavigation(WebView view, String url, boolean popup);

        void onPageStarted(WebView view, String url, boolean popup);

        void onPageFinished(WebView view, String url, boolean popup);

        /** 有子资源开始加载，用来判断页面是否还在动。 */
        void onLoadActivity(WebView view);

        /**
         * 主框架加载失败。statusCode 是 HTTP 状态码（网络层失败时为 0），
         * errorCode 是 WebViewClient.ERROR_*（HTTP 错误时为 0）。
         */
        void onMainFrameFailed(WebView view, String url, int statusCode, int errorCode, CharSequence description);

        /** WebView 的渲染进程挂了，必须销毁并重建。 */
        void onRendererGone(WebView view);
    }

    private static final String TAG = "ZCode";

    private final Host host;
    private final boolean popup;

    ShellWebViewClient(Host host, boolean popup) {
        this.host = host;
        this.popup = popup;
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
        // iframe 里的导航不归壳管，否则会把内嵌页面错误地甩到外部浏览器
        if (!request.isForMainFrame()) return false;
        return host.interceptNavigation(view, request.getUrl().toString(), popup);
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
        host.onPageStarted(view, url, popup);
    }

    @Override
    public void onPageFinished(WebView view, String url) {
        host.onPageFinished(view, url, popup);
    }

    @Override
    public void onLoadResource(WebView view, String url) {
        host.onLoadActivity(view);
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        if (!request.isForMainFrame()) return;
        int code = error.getErrorCode();
        String description = String.valueOf(error.getDescription());
        Log.w(TAG, "main frame failed " + code + " " + description + " <- " + request.getUrl());
        host.onMainFrameFailed(view, request.getUrl().toString(), 0, code, description);
    }

    @Override
    public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
        // WebView 的 onReceivedError 不覆盖 HTTP 5xx，服务不可用时的 502 只会走到这里
        if (!request.isForMainFrame()) return;
        int status = errorResponse.getStatusCode();
        Log.w(TAG, "main frame HTTP " + status + " <- " + request.getUrl());
        host.onMainFrameFailed(view, request.getUrl().toString(), status, 0, "");
    }

    /** 这个壳不带任何账号密码；服务器如果要 HTTP 认证，只能作罢（随后会按 401 报给用户）。 */
    @Override
    public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler, String hostName, String realm) {
        handler.cancel();
    }

    @Override
    public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
        // 证书有问题一律不加载，不做任何放行
        handler.cancel();
    }

    @Override
    public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
        Log.w(TAG, "webview renderer gone (crashed=" + detail.didCrash() + ")");
        host.onRendererGone(view);
        return true;
    }
}
