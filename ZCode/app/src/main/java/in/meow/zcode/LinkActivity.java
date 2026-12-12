package in.meow.zcode;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 粘贴 / 修改 ZCode 链接的界面。
 * 第一次打开 App 时出现（那时还没有链接）；之后唯一的入口是桌面长按图标菜单里的「修改链接」。
 * 这里不接受任何由别的 App 塞进来的内容：输入框里一开始只有已经保存的链接，新链接只能由用户自己粘贴或输入。
 */
public class LinkActivity extends Activity {

    private EditText input;
    private TextView error;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_link);

        // 内容铺到屏幕边缘，状态栏/导航栏/键盘/刘海的位置用内边距让开（和主界面同一个做法）
        View root = findViewById(R.id.link_root);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        input = findViewById(R.id.link_input);
        error = findViewById(R.id.link_error);
        String current = LinkStore.get(this);
        ((TextView) findViewById(R.id.link_title)).setText(current == null
                ? R.string.link_title_first : R.string.link_title_edit);
        ((TextView) findViewById(R.id.link_message)).setText(current == null
                ? R.string.link_msg_first : R.string.link_msg_edit);
        if (current != null && input.getText().length() == 0) input.setText(current);

        findViewById(R.id.link_paste).setOnClickListener(v -> pasteFromClipboard());
        findViewById(R.id.link_save).setOnClickListener(v -> saveAndOpen());
    }

    private void pasteFromClipboard() {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, R.string.link_clipboard_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        String url = LinkStore.normalize(text == null ? null : text.toString());
        if (url == null) {
            Toast.makeText(this, R.string.link_clipboard_invalid, Toast.LENGTH_SHORT).show();
            return;
        }
        input.setText(url);
        input.setSelection(url.length());
        error.setVisibility(View.GONE);
    }

    private void saveAndOpen() {
        String url = LinkStore.normalize(input.getText().toString());
        if (url == null) {
            error.setVisibility(View.VISIBLE);
            return;
        }
        LinkStore.set(this, url);
        // 主界面是 singleTask：已经在运行的话会回到前台并发现链接变了，没在运行就新开一个
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }
}
