package in.meow.zcode;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

/**
 * 暴露给网页的原生对象（window.ZcodeShell）。只做三件事：
 * 网页报告自己的深浅色主题；网页把 blob 下载分块交给原生保存；网页报告某个链接想用的下载文件名。
 * 这里没有任何能读到已保存链接的方法。
 */
final class ShellBridge {

    interface Listener {
        /** mode 为 "dark" / "light" / ""（网页没表态）；cssBackground 形如 "rgb(22, 22, 22)"。 */
        void onPageTheme(WebView source, String mode, String cssBackground);

        /** 网页里一个带 download 属性的链接刚被点击：url 是它的完整地址，name 是想要的文件名。 */
        void onDownloadName(WebView source, String url, String name);

        /** source 是发起下载的那个窗口；原生只认 ZCode 站点页面发来的下载。 */
        void onBlobBegin(WebView source, String mime, long size, String name);

        void onBlobPart(WebView source, String base64);

        void onBlobEnd(WebView source);

        void onBlobFail(WebView source);
    }

    /**
     * 观察网页主题变化并上报。幂等：已装过监听的话只重新上报一次当前值。
     * ZCode 把当前主题写在 <html> 上：data-zcode-browser-theme-surface（页面加载后）或
     * data-zcode-bootstrap-theme（刚加载时），值是 dark / light。都没有时按背景色亮度判断。
     */
    static final String JS_THEME = "(function(){var S=window.ZcodeShell;if(!S)return;"
            + "var report=function(){try{"
            + "var h=document.documentElement,b=document.body;"
            + "var m=h?(h.getAttribute('data-zcode-browser-theme-surface')"
            + "||h.getAttribute('data-zcode-bootstrap-theme')):null;"
            + "if(m!=='dark'&&m!=='light')m=h&&h.classList.contains('dark')?'dark':'';"
            + "var pick=function(el){if(!el)return'';var c=getComputedStyle(el).backgroundColor;"
            + "return c&&c!=='rgba(0, 0, 0, 0)'&&c!=='transparent'?c:'';};"
            + "var bg=pick(b)||pick(h);"
            + "if(!m&&bg){var v=bg.match(/[\\d.]+/g);"
            + "if(v&&v.length===3){m=(0.2126*v[0]+0.7152*v[1]+0.0722*v[2])/255<0.4?'dark':'light';}}"
            + "S.onTheme(m,bg);}catch(e){}};"
            + "if(window.__zcodeThemeReport){window.__zcodeThemeReport();return;}"
            + "window.__zcodeThemeReport=report;"
            + "var timer=0,schedule=function(){if(timer)return;timer=setTimeout(function(){timer=0;report();},120);};"
            + "try{var obs=new MutationObserver(schedule);"
            + "var watch=function(el){if(el)obs.observe(el,{attributes:true});};"
            + "watch(document.documentElement);watch(document.body);"
            + "document.addEventListener('DOMContentLoaded',function(){watch(document.body);schedule();});"
            + "if(window.matchMedia){var mq=window.matchMedia('(prefers-color-scheme: dark)');"
            + "if(mq.addEventListener)mq.addEventListener('change',schedule);else if(mq.addListener)mq.addListener(schedule);}"
            + "}catch(e){}"
            + "report();})()";

    /**
     * 在网页里读出一个 blob: 链接的内容，按约 3MB 一块交给原生。blob 只存在于网页里，系统下载器打不开，
     * 所以必须由网页自己读出来。
     * b 是这个地址对应的 Blob 对象（地址被网页作废之前记下的），有它就不再依赖地址还有效；没有才按地址去取。
     * 读完或失败后调用 next()，让排着的下一个下载开始（同一时间只读一个，原生那边只留得住一个）。
     * 这个函数体既被下面的钩子在点击那一刻调用，也被原生在收到下载事件后调用，所以只有这一份。
     */
    static final String JS_READ_BLOB = "function(url,name,b){var S=window.ZcodeShell;if(!S)return;"
            + "var H=window.__zcodeDlHook,next=function(){if(H)H.next()};"
            + "var fail=function(){S.onBlobFail();next()};"
            + "try{var got=b?Promise.resolve(b):fetch(url).then(function(r){if(!r.ok)throw 0;return r.blob()});"
            + "got.then(function(o){S.onBlobBegin(o.type||'',o.size||0,o.name||name||'');"
            + "var CH=3*1024*1024,N=o.size||0;"
            + "function step(off){if(off>=N){S.onBlobEnd();next();return;}"
            + "var fr=new FileReader();"
            + "fr.onload=function(){var s=String(fr.result);S.onBlobPart(s.slice(s.indexOf(',')+1));step(off+CH)};"
            + "fr.onerror=function(){fail()};fr.readAsDataURL(o.slice(off,Math.min(off+CH,N)))}"
            + "step(0)}).catch(function(){fail()})}catch(e){fail()}}";

    /**
     * 记下“带 download 属性的链接想叫什么名字”。onDownloadStart 拿不到这个属性，只能在点击发生的那一刻记：
     * 一种是脚本自己建一个 a 再调 click()（ZCode 的下载都是这样，而且那个 a 常常只在点击的瞬间挂在页面上，
     * 点击事件到不了 document），一种是用户点页面上已有的链接。
     *
     * 对 blob: 链接还有更要紧的一件事：ZCode 点完会立刻 URL.revokeObjectURL() 作废这个地址，
     * 等原生收到下载事件再回头去读就晚了。所以钩子在点击的这一刻、默认动作之前就开始读（见 JS_READ_BLOB），
     * 原生那边收到下载事件时发现已经读过了，就不再重复。
     * 为了不赌“作废之前发起的读取还能不能成功”，钩子还顺手记下每个 blob: 地址对应的 Blob 对象
     * （只留最近二十来个、二十秒内创建的，点击时用掉就删），点击时手里直接有数据。
     * 连续点了好几个下载时排成队，一个读完再读下一个，不会悄悄丢掉后点的。
     * 幂等：装过就直接返回。记录出错绝不能影响网页自己的点击。
     */
    static final String JS_DOWNLOAD_NAMES = "(function(){var S=window.ZcodeShell;if(!S||window.__zcodeDlHook)return;"
            + "var H=window.__zcodeDlHook={names:Object.create(null),blobs:Object.create(null),seen:Object.create(null),"
            + "queue:[]};"
            + "H.read=" + JS_READ_BLOB + ";"
            + "H.start=function(url,name,b){if(H.busy){H.queue.push([url,name,b]);return}H.busy=1;H.read(url,name,b)};"
            + "H.next=function(){H.busy=0;var j=H.queue.shift();if(j)H.start(j[0],j[1],j[2])};"
            + "var make=URL.createObjectURL;"
            + "URL.createObjectURL=function(o){var u=make.apply(this,arguments);"
            + "try{if(o instanceof Blob){var k=Object.keys(H.blobs);if(k.length>=24)delete H.blobs[k[0]];"
            + "H.blobs[u]=o;setTimeout(function(){delete H.blobs[u]},20000)}}catch(e){}return u};"
            + "var record=function(a){try{"
            + "if(!a||a.tagName!=='A')return;"
            + "var n=a.getAttribute('download');if(!n)return;"
            + "var u=a.href;if(!u)return;H.names[u]=n;S.onDownloadName(u,n);"
            + "if(u.indexOf('blob:')===0&&!(u in H.seen)){"
            + "var k=Object.keys(H.seen);if(k.length>=64)delete H.seen[k[0]];"
            + "H.seen[u]=1;var b=H.blobs[u];delete H.blobs[u];H.start(u,n,b)}"
            + "}catch(e){}};"
            + "document.addEventListener('click',function(e){if(e.defaultPrevented)return;"
            + "var p=e.composedPath?e.composedPath():[];"
            + "for(var i=0;i<p.length;i++){if(p[i]&&p[i].tagName==='A'){record(p[i]);break;}}});"
            + "var proto=HTMLAnchorElement.prototype,click=proto.click;"
            + "Object.defineProperty(proto,'click',{value:function(){record(this);"
            + "return click.apply(this,arguments)},writable:true,configurable:true});"
            + "})()";

    /**
     * 原生收到 blob 下载事件时调用：点击那一刻已经读过这个地址的话就什么都不做，否则现在读
     * （钩子没看见那次点击的情况，比如网页用派发事件的方式触发的下载）。
     */
    static String jsReadBlob(String blobUrl, String fallbackName) {
        return "(function(){var H=window.__zcodeDlHook,u=" + JSONObject.quote(blobUrl) + ";"
                + "if(H){if(H.seen[u])return;"
                + "H.start(u," + JSONObject.quote(fallbackName) + ",H.blobs[u])}"
                + "else (" + JS_READ_BLOB + ")(u," + JSONObject.quote(fallbackName) + ",null)})()";
    }

    private final WebView webView;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    ShellBridge(WebView webView, Listener listener) {
        this.webView = webView;
        this.listener = listener;
    }

    @JavascriptInterface
    public void onTheme(final String mode, final String background) {
        // 网页的回调不在主线程
        main.post(() -> listener.onPageTheme(webView, clip(mode, 16), clip(background, 64)));
    }

    @JavascriptInterface
    public void onDownloadName(final String url, final String name) {
        if (name == null || name.isEmpty()) return;
        main.post(() -> listener.onDownloadName(webView, clip(url, 4096), clip(name, 255)));
    }

    @JavascriptInterface
    public void onBlobBegin(final String mime, final long size, final String name) {
        main.post(() -> listener.onBlobBegin(webView, clip(mime, 255), size, clip(name, 255)));
    }

    @JavascriptInterface
    public void onBlobPart(final String base64) {
        if (base64 == null) return;
        main.post(() -> listener.onBlobPart(webView, base64));
    }

    @JavascriptInterface
    public void onBlobEnd() {
        main.post(() -> listener.onBlobEnd(webView));
    }

    @JavascriptInterface
    public void onBlobFail() {
        main.post(() -> listener.onBlobFail(webView));
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() > max ? value.substring(0, max) : value;
    }
}
