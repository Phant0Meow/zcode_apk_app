package in.meow.zcode;

import android.net.Uri;
import android.os.Message;
import android.view.View;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;

/**
 * 主页面与弹出窗口共用的 WebChromeClient。只负责转发，具体怎么做由 MainActivity 决定。
 */
final class ShellWebChromeClient extends WebChromeClient {

    interface Host {
        void onProgress(WebView view, int progress);

        void onTitle(WebView view, String title);

        /** 网页要求开新窗口（target=_blank / window.open）。 */
        boolean onCreateWindow(WebView parent, Message resultMsg);

        void onCloseWindow(WebView window);

        /** 网页点了文件选择框（上传附件）。 */
        boolean onFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params);

        /** 网页申请设备权限（目前只用到麦克风：站点自带的语音输入）。 */
        void onPermissionRequest(PermissionRequest request);

        void onPermissionRequestCanceled(PermissionRequest request);

        /** 网页要求全屏（播放视频）。 */
        void onShowCustomView(View view, CustomViewCallback callback);

        void onHideCustomView();
    }

    private final Host host;

    ShellWebChromeClient(Host host) {
        this.host = host;
    }

    @Override
    public void onProgressChanged(WebView view, int newProgress) {
        host.onProgress(view, newProgress);
    }

    @Override
    public void onReceivedTitle(WebView view, String title) {
        host.onTitle(view, title);
    }

    @Override
    public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
        return host.onCreateWindow(view, resultMsg);
    }

    @Override
    public void onCloseWindow(WebView window) {
        host.onCloseWindow(window);
    }

    @Override
    public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback,
            FileChooserParams fileChooserParams) {
        return host.onFileChooser(webView, filePathCallback, fileChooserParams);
    }

    @Override
    public void onPermissionRequest(PermissionRequest request) {
        host.onPermissionRequest(request);
    }

    @Override
    public void onPermissionRequestCanceled(PermissionRequest request) {
        host.onPermissionRequestCanceled(request);
    }

    @Override
    public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
        callback.invoke(origin, false, false);
    }

    @Override
    public void onShowCustomView(View view, CustomViewCallback callback) {
        host.onShowCustomView(view, callback);
    }

    @Override
    public void onHideCustomView() {
        host.onHideCustomView();
    }
}
