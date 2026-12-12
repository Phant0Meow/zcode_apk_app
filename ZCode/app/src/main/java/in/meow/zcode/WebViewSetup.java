package in.meow.zcode;

import android.content.Context;
import android.graphics.Color;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * 统一创建并配置 WebView，主页面和弹出窗口走同一套设置，保证行为一致。
 * User-Agent 保持系统默认。
 */
final class WebViewSetup {
    /** 注入给网页的原生对象名（window.ZcodeShell）。 */
    static final String JS_BRIDGE = "ZcodeShell";

    private WebViewSetup() {}

    static WebView create(Context context, WebViewClient client, WebChromeClient chrome) {
        WebView webView = new WebView(context);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        // 站点的设置项依赖 localStorage
        s.setDomStorageEnabled(true);
        // 尊重页面的 viewport 声明，与 Chrome 行为一致
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        // target=_blank / window.open 交给 onCreateWindow 处理，否则会冲掉主页面或静默失效
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // 只加载站点本身，不需要访问本地文件
        s.setAllowFileAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setGeolocationEnabled(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.setWebViewClient(client);
        webView.setWebChromeClient(chrome);
        // 透明背景：露出外层的主题底色，加载过程中不会闪白
        webView.setBackgroundColor(Color.TRANSPARENT);
        return webView;
    }
}
