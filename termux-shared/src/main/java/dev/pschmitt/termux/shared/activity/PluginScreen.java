package dev.pschmitt.termux.shared.activity;

import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.material.color.MaterialColors;

import dev.pschmitt.termux.shared.R;

/** Shared parts of the plugin screens (widget, API, Tasker): status lines. */
public final class PluginScreen {

    private PluginScreen() {
    }

    /**
     * Show whether a requirement is met: {@code status} reads {@code okText} in the accent, or
     * {@code neededText} in the error color with {@code action} shown to fix it.
     */
    public static void setStatus(@NonNull TextView status, @NonNull View action, boolean ok,
                                 @NonNull CharSequence okText, @NonNull CharSequence neededText) {
        status.setText(ok ? okText : neededText);
        status.setTextColor(ok
            ? MaterialColors.getColor(status, R.attr.termuxUiPrimary)
            : MaterialColors.getColor(status, com.google.android.material.R.attr.colorError));
        action.setVisibility(ok ? View.GONE : View.VISIBLE);
    }
}
