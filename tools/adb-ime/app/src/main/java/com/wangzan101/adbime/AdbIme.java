package com.wangzan101.adbime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.view.View;
import android.widget.TextView;

/**
 * 极简输入法:界面上没有键盘,只接收 adb 广播把文字提交到当前输入框。
 *
 *   adb shell am broadcast -a ADB_INPUT_TEXT --es msg '提醒我出门带伞'
 *   adb shell am broadcast -a ADB_INPUT_CLEAR
 *   adb shell am broadcast -a ADB_INPUT_ENTER
 *
 * 中文不需要 adb shell input text(它对非 ASCII 会抛 NPE),广播的 extra 是完整 UTF-8,
 * 由 commitText 直接送进输入连接。用完 adb shell ime set 切回原输入法即可。
 */
public class AdbIme extends InputMethodService {
    public static final String ACTION_TEXT = "ADB_INPUT_TEXT";
    public static final String ACTION_CLEAR = "ADB_INPUT_CLEAR";
    public static final String ACTION_ENTER = "ADB_INPUT_ENTER";
    public static final String EXTRA_MSG = "msg";

    private boolean registered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (action == null) return;
            if (ACTION_TEXT.equals(action)) {
                String msg = intent.getStringExtra(EXTRA_MSG);
                if (msg == null || msg.isEmpty()) return;
                commit(msg);
            } else if (ACTION_CLEAR.equals(action)) {
                clear();
            } else if (ACTION_ENTER.equals(action)) {
                pressEnter();
            }
        }
    };

    private void commit(String text) {
        // 全角符号原样提交;输入连接为空时直接忽略(没有输入框聚焦)
        android.view.inputmethod.InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.commitText(text, 1);
    }

    private void clear() {
        android.view.inputmethod.InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        CharSequence before = ic.getTextBeforeCursor(512, 0);
        if (before != null && before.length() > 0) {
            ic.deleteSurroundingText(before.length(), 0);
        }
    }

    private void pressEnter() {
        android.view.inputmethod.InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        ic.sendKeyEvent(new android.view.KeyEvent(
                android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER));
        ic.sendKeyEvent(new android.view.KeyEvent(
                android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_TEXT);
        filter.addAction(ACTION_CLEAR);
        filter.addAction(ACTION_ENTER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        registered = true;
    }

    @Override
    public void onDestroy() {
        if (registered) {
            try {
                unregisterReceiver(receiver);
            } catch (IllegalArgumentException ignored) {
            }
            registered = false;
        }
        super.onDestroy();
    }

    @Override
    public View onCreateInputView() {
        TextView hint = new TextView(this);
        hint.setText("ADB 输入中：文字由电脑发来");
        hint.setTextSize(14f);
        hint.setPadding(32, 32, 32, 32);
        return hint;
    }
}
