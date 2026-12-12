package in.meow.zcode;

import android.content.Context;
import android.net.Uri;

import java.util.Locale;

/**
 * 用户的 ZCode 专属链接。第一次由用户粘贴，然后存在应用私有数据里（不放进安装包），
 * 以后每次打开直接进；要换链接，从桌面长按图标菜单进「修改链接」。
 */
final class LinkStore {
    private static final String PREFS = "link";
    private static final String KEY_URL = "url";

    private LinkStore() {}

    /** 已经保存过的链接；没保存过或格式不对，返回 null。 */
    static String get(Context context) {
        return normalize(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, null));
    }

    static void set(Context context, String url) {
        // 用 commit 同步落盘：保存完马上就要让主界面读到新链接
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, normalize(url)).commit();
    }

    /**
     * 去掉粘贴时首尾带上的空白，以及聊天软件折行时插进来的换行和制表符；地址中间真正的空格按网址规则写成 %20。
     * 不是 http(s) 地址、或者没有主机名，返回 null。
     */
    static String normalize(String raw) {
        if (raw == null) return null;
        String url = raw.replaceAll("^[\\s\\u00A0]+|[\\s\\u00A0]+$", "")
                .replaceAll("[\\r\\n\\t]", "").replace(" ", "%20");
        String scheme = url.length() > 4096 ? null : Uri.parse(url).getScheme();
        boolean http = scheme != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
        return http && hostOf(url) != null ? url : null;
    }

    /** 链接指向的主机名（小写）；取不到返回 null。 */
    static String hostOf(String url) {
        if (url == null) return null;
        try {
            String host = Uri.parse(url).getHost();
            return host == null || host.isEmpty() ? null : host.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
