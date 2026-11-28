package dev.pschmitt.termux.api.apis;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import dev.pschmitt.termux.api.util.ResultReturner;
import dev.pschmitt.termux.shared.logger.Logger;

import java.io.PrintWriter;

public class ToastAPI {

    private static final String LOG_TAG = "ToastAPI";

    public static void onReceive(final Context context, Intent intent) {
        Logger.logDebug(LOG_TAG, "onReceive");

        final int durationExtra = intent.getBooleanExtra("short", false) ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG;
        // -a: the look of the app's own toasts (session titles), at the toast position setting.
        final boolean appStyle = "app".equals(intent.getStringExtra("style"));
        final int backgroundColor = getColorExtra(intent, "background", Color.GRAY);
        final int textColor = getColorExtra(intent, "text_color", Color.WHITE);
        final int gravity = getGravityExtra(intent, appStyle ? appToastGravity() : Gravity.CENTER);

        final Handler handler = new Handler();

        ResultReturner.returnData(context, intent, new ResultReturner.WithStringInput() {
            @Override
            public void writeResult(PrintWriter out) {
                handler.post(() -> {
                    Toast toast = Toast.makeText(appStyle ? appThemedContext(context) : context, inputString,
                        durationExtra);
                    View toastView = toast.getView();

                    // The app style keeps the system look unless a color is asked for.
                    if (!appStyle || intent.hasExtra("background")) {
                        Drawable background = toastView.getBackground();
                        background.setTint(backgroundColor);
                    }

                    if (!appStyle || intent.hasExtra("text_color")) {
                        TextView textView = toastView.findViewById(android.R.id.message);
                        textView.setTextColor(textColor);
                    }

                    toast.setGravity(gravity, 0, 0);
                    toast.show();
                });
            }
        });
    }

    protected static int getColorExtra(Intent intent, String extra, int defaultColor) {
        int color = defaultColor;

        if (intent.hasExtra(extra)) {
            String colorExtra = intent.getStringExtra(extra);

            try {
                color = Color.parseColor(colorExtra);
            } catch (IllegalArgumentException e) {
                Logger.logError(LOG_TAG, String.format("Failed to parse color '%s' for '%s'", colorExtra, extra));
            }
        }
        return color;
    }

    /**
     * The position: upstream's top, middle and bottom, or one of the nine positions of the toast position setting
     * (top-left ... bottom-right); {@code fallback} without a valid one.
     */
    protected static int getGravityExtra(Intent intent, int fallback) {
        String extraGravity = intent.getStringExtra("gravity");
        String value = extraGravity == null ? "" : extraGravity.trim().toLowerCase(java.util.Locale.ROOT);
        switch (value) {
            case "top": return Gravity.TOP;
            case "middle": return Gravity.CENTER;
            case "bottom": return Gravity.BOTTOM;
            // The positions of appearance.toast-position (TermuxPropertyConstants.MAP_TERMINAL_TOAST_POSITION).
            case "top-left": return Gravity.TOP | Gravity.LEFT;
            case "top-center": return Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            case "top-right": return Gravity.TOP | Gravity.RIGHT;
            case "center-left": return Gravity.CENTER_VERTICAL | Gravity.LEFT;
            case "center": return Gravity.CENTER;
            case "center-right": return Gravity.CENTER_VERTICAL | Gravity.RIGHT;
            case "bottom-left": return Gravity.BOTTOM | Gravity.LEFT;
            case "bottom-center": return Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            case "bottom-right": return Gravity.BOTTOM | Gravity.RIGHT;
            default: return fallback;
        }
    }

    /**
     * A context that draws like the terminal screen: its theme, in the app's night mode ({@code night-mode}), so
     * that an {@code -a} toast looks like the app's own toasts in day and night.
     */
    private static Context appThemedContext(Context context) {
        Context base = context.getApplicationContext();
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
        String nightMode = properties == null ? null : properties.getNightMode();
        if ("true".equals(nightMode) || "false".equals(nightMode)) {
            android.content.res.Configuration configuration =
                new android.content.res.Configuration(base.getResources().getConfiguration());
            configuration.uiMode = (configuration.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                | ("true".equals(nightMode) ? android.content.res.Configuration.UI_MODE_NIGHT_YES
                    : android.content.res.Configuration.UI_MODE_NIGHT_NO);
            base = base.createConfigurationContext(configuration);
        }
        int theme = base.getResources().getIdentifier("Theme.TermuxActivity.DayNight.NoActionBar", "style",
            base.getPackageName());
        return theme == 0 ? base : new android.view.ContextThemeWrapper(base, theme);
    }

    /** Where the app shows its own toasts ({@code appearance.toast-position}). */
    private static int appToastGravity() {
        TermuxAppSharedProperties properties = TermuxAppSharedProperties.getProperties();
        return properties != null ? properties.getTerminalToastGravity()
            : TermuxPropertyConstants.DEFAULT_TERMINAL_TOAST_GRAVITY;
    }

}
