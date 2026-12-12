package in.meow.zcode;

import android.graphics.Color;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 壳自身的配色（状态栏、重连面板、弹出窗口标题栏等），跟随网页当前的深浅色主题，
 * 而不是跟随系统——网页可以和系统主题不一致。
 */
final class UiTheme {
    /** 网页没表态时用 ZCode 的默认深色（它的主题默认就是深色）。 */
    static final int DEFAULT_DARK_BG = 0xFF161616;
    static final int DEFAULT_LIGHT_BG = 0xFFF8F8F8;

    /** 底色：优先用网页实际的背景色。 */
    final int bg;
    /** 文字/图标色：按底色亮度取黑或白。 */
    final int fg;
    /** 弱化的文字色。 */
    final int muted;
    /** 比底色略高一层，用作按钮和提示条的底。 */
    final int surface;
    /** 状态栏/导航栏的图标是否应为浅色（深色背景下为 true）。 */
    final boolean lightBars;

    private UiTheme(int bg, int fg) {
        this.bg = bg;
        this.fg = fg;
        lightBars = luminance(bg) < 0.4;
        muted = blend(fg, bg, 0.68f);
        surface = blend(fg, bg, 0.12f);
    }

    /** pageDark / pageBg 为 null 表示网页还没报告过，此时用默认深色。 */
    static UiTheme resolve(Boolean pageDark, Integer pageBg) {
        boolean dark = pageDark == null || pageDark;
        int bg = pageBg != null ? pageBg : (dark ? DEFAULT_DARK_BG : DEFAULT_LIGHT_BG);
        return new UiTheme(bg, dark ? 0xFFFFFFFF : 0xFF000000);
    }

    private static final Pattern RGB = Pattern.compile("^\\s*rgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})");
    private static final Pattern HEX = Pattern.compile("^#[0-9a-fA-F]{6}$");

    /** "rgb(21, 21, 23)" / "#151517" → 颜色整数；认不出来返回 null。 */
    static Integer parseColor(String css) {
        if (css == null || css.length() > 64) return null;
        Matcher m = RGB.matcher(css);
        if (m.find()) {
            return Color.rgb(channel(m.group(1)), channel(m.group(2)), channel(m.group(3)));
        }
        return HEX.matcher(css).matches() ? Color.parseColor(css) : null;
    }

    private static int channel(String value) {
        return Math.max(0, Math.min(255, Integer.parseInt(value)));
    }

    private static double luminance(int color) {
        return 0.2126 * channel(Color.red(color)) + 0.7152 * channel(Color.green(color)) + 0.0722 * channel(Color.blue(color));
    }

    private static double channel(int c) {
        double s = c / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** fg 以 amount 的比例叠在 bg 上。 */
    private static int blend(int fg, int bg, float amount) {
        return Color.argb(255,
                Math.round(Color.red(fg) * amount + Color.red(bg) * (1 - amount)),
                Math.round(Color.green(fg) * amount + Color.green(bg) * (1 - amount)),
                Math.round(Color.blue(fg) * amount + Color.blue(bg) * (1 - amount)));
    }
}
