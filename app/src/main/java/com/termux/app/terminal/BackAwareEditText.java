package com.termux.app.terminal;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatEditText;

/**
 * A text field that sees the Back key before the soft keyboard does. Without it, the first Back only hides the
 * keyboard of a dialog and the second closes the dialog; with a listener, one Back closes it.
 */
public class BackAwareEditText extends AppCompatEditText {

    @Nullable private Runnable onBack;

    public BackAwareEditText(Context context) {
        super(context);
    }

    public BackAwareEditText(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public BackAwareEditText(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    /** What Back does, ahead of the keyboard: null leaves it to the keyboard. */
    public void setOnBack(@Nullable Runnable onBack) {
        this.onBack = onBack;
    }

    @Override
    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && onBack != null) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) onBack.run();
            return true;
        }
        return super.onKeyPreIme(keyCode, event);
    }
}
