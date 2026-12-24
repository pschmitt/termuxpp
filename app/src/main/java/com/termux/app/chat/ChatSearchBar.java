package com.termux.app.chat;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.PanelLook;

/** The search row under the chat's header: the text, "2 of 5", older and newer match, close. */
final class ChatSearchBar {
    interface Listener {
        void onQuery(@NonNull String query);
        void onOlder();
        void onNewer();
        void onClose();
    }

    final LinearLayout view;
    final EditText input;
    final TextView count;
    private final View older;
    private final View newer;

    ChatSearchBar(@NonNull Context context, @Nullable Integer accent, @NonNull Listener listener) {
        PanelLook look = new PanelLook(context, accent);
        view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setBackgroundColor(look.panel);
        view.setPadding(look.dp(14), 0, look.dp(4), 0);
        view.setVisibility(View.GONE);

        input = new EditText(context) {
            @Override
            public boolean onKeyPreIme(int key, KeyEvent event) {
                if (key == KeyEvent.KEYCODE_ESCAPE && event.getAction() == KeyEvent.ACTION_UP) {
                    listener.onClose();
                    return true;
                }
                return super.onKeyPreIme(key, event);
            }
        };
        input.setBackground(null);
        input.setHint("Search in conversation");
        input.setHintTextColor(look.dim);
        input.setTextColor(look.fg);
        input.setTextSize(16);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setPadding(0, 0, look.dp(8), 0);
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int c, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int c) { }
            @Override public void afterTextChanged(Editable s) {
                listener.onQuery(s.toString());
            }
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
            listener.onOlder();
            return true;
        });
        view.addView(input, new LinearLayout.LayoutParams(0, look.dp(48), 1));

        count = look.text(13, look.muted, false);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.addView(count);
        older = look.iconButton(R.drawable.ui_ic_arrow_up, "Older match", look.fg, 0);
        older.setOnClickListener(v -> listener.onOlder());
        newer = look.iconButton(R.drawable.ui_ic_arrow_down, "Newer match", look.fg, 0);
        newer.setOnClickListener(v -> listener.onNewer());
        View close = look.iconButton(R.drawable.ui_ic_close, "Close search", look.fg, 0);
        close.setOnClickListener(v -> listener.onClose());
        for (View button : new View[] {older, newer, close}) {
            view.addView(button, new LinearLayout.LayoutParams(look.dp(44), look.dp(44)));
        }
        setCount("", false, false);
    }

    boolean isOpen() {
        return view.getVisibility() == View.VISIBLE;
    }

    void open() {
        view.setVisibility(View.VISIBLE);
        input.requestFocus();
        input.post(() -> {
            InputMethodManager imm = (InputMethodManager) input.getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    void close() {
        view.setVisibility(View.GONE);
        input.setText("");
    }

    void setCount(@NonNull String text, boolean canOlder, boolean canNewer) {
        if (!text.contentEquals(count.getText())) count.setText(text);
        enable(older, canOlder);
        enable(newer, canNewer);
    }

    private static void enable(@NonNull View button, boolean on) {
        button.setEnabled(on);
        button.setAlpha(on ? 1f : 0.35f);
    }
}
