package com.termux.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.StatusBarNotification;
import android.util.LruCache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.notification.NotificationUtils;
import dev.pschmitt.termux.shared.termux.TermuxConstants;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shows the desktop notifications that programs in terminal sessions send (OSC 99 as kitty does, OSC 9, OSC 777)
 * as Android notifications, and reports back to the program what happens to them: activation and buttons with
 * {@code a=report}, closing with {@code c=1}, and which are still shown ({@code p=alive}). Main thread.
 */
final class TerminalNotifications {

    interface Host {
        @Nullable TerminalSession session(@Nullable String handle);

        boolean isOnScreen(@NonNull TerminalSession session);
    }

    private static final String LOG_TAG = "TerminalNotifications";

    /** One channel for normal and critical notifications, one for low urgency. */
    static final String CHANNEL_ID = "termuxpp_terminal_notification_channel";
    static final String LOW_CHANNEL_ID = "termuxpp_terminal_notification_low_channel";
    static final int NOTIFICATION_ID = 1343;

    /** Service actions of the notifications' intents: a button, a tap without focus, and a dismissal. */
    static final String ACTION_BUTTON = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.terminal_notification_button";
    static final String ACTION_ACTIVATE = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.terminal_notification_activate";
    static final String ACTION_DELETED = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.terminal_notification_deleted";
    /** The tag of the notification an intent is about. */
    static final String EXTRA_TAG = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.terminal_notification_tag";
    /** The one-based number of the pressed button. */
    static final String EXTRA_BUTTON = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.terminal_notification_button";

    /** Material icons of the app ({@code ic_NAME_black_24dp}) for kitty's well-known and freedesktop's names. */
    private static final Map<String, String> SYMBOLS = new HashMap<>();
    static {
        SYMBOLS.put("error", "error");
        SYMBOLS.put("dialog-error", "error");
        SYMBOLS.put("warn", "warning");
        SYMBOLS.put("warning", "warning");
        SYMBOLS.put("dialog-warning", "warning");
        SYMBOLS.put("info", "info");
        SYMBOLS.put("dialog-information", "info");
        SYMBOLS.put("question", "help");
        SYMBOLS.put("dialog-question", "help");
        SYMBOLS.put("help", "help_outline");
        SYMBOLS.put("help-browser", "help_outline");
        SYMBOLS.put("file-manager", "folder");
        SYMBOLS.put("system-file-manager", "folder");
        SYMBOLS.put("system-monitor", "memory");
        SYMBOLS.put("utilities-system-monitor", "memory");
        SYMBOLS.put("text-editor", "edit");
        SYMBOLS.put("accessories-text-editor", "edit");
    }

    /** What a shown notification needs for its reports. */
    private static final class Shown {
        final String handle;
        /** The id the reports name, {@code 0} for an unidentified notification. */
        final String reportId;
        final boolean report;
        final boolean closeReport;

        Shown(String handle, String reportId, boolean report, boolean closeReport) {
            this.handle = handle;
            this.reportId = reportId;
            this.report = report;
            this.closeReport = closeReport;
        }
    }

    private final Service service;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    /** The shown notifications, oldest first; a user's swipe of one without c=1 is not heard, so bounded. */
    private final Map<String, Shown> shown = new LinkedHashMap<String, Shown>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Shown> eldest) {
            return size() > 256;
        }
    };
    /** Transmitted icon data by its {@code g} key, for as long as the app runs. */
    private final LruCache<String, byte[]> iconCache = new LruCache<String, byte[]>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, byte[] value) {
            return value.length;
        }
    };
    /** Tells the notifications without an OSC 99 id apart, so that none replaces another. */
    private int unidentified;

    TerminalNotifications(Service service, Host host) {
        this.service = service;
        this.host = host;
    }

    /**
     * Whether a terminal notification is what a coding agent sends itself ("Claude Code" / "Claude is waiting for
     * your input", Codex, OpenCode, Antigravity). The app notifies about those from the host daemon, so they are
     * duplicates there. Anything else (a build that finished, {@code notify-send}) is not.
     */
    static boolean looksLikeAgentNotification(@Nullable String title, @Nullable String body) {
        String t = title == null ? "" : title.toLowerCase(Locale.ROOT);
        String b = body == null ? "" : body.toLowerCase(Locale.ROOT);
        for (String name : new String[] {"claude", "codex", "opencode", "antigravity", "agy"}) {
            if (t.equals(name) || t.startsWith(name + " ") || t.startsWith(name + ":")) return true;
        }
        String all = t + "\n" + b;
        return all.contains("waiting for your input") || all.contains("needs your permission")
            || all.contains("needs your attention") || all.contains("is waiting for you");
    }

    static String tag(String handle, String id) {
        return "osc:" + handle + ":" + id;
    }

    /** Handle a notification, close or alive request of a session. */
    void onNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) {
        NotificationManager manager = NotificationUtils.getNotificationManager(service);
        if (manager == null) return;
        switch (notification.kind) {
            case CLOSE:
                close(manager, tag(session.mHandle, notification.id));
                return;
            case ALIVE:
                answerAlive(manager, session, notification.id);
                return;
            default:
                show(manager, session, notification);
        }
    }

    private void close(NotificationManager manager, String tag) {
        manager.cancel(tag, NOTIFICATION_ID);
        closed(tag);
    }

    /** A notification went away: report it with c=1. */
    private void closed(String tag) {
        Shown entry = shown.remove(tag);
        if (entry != null && entry.closeReport) write(entry.handle, "i=" + entry.reportId + ":p=close;");
    }

    private void answerAlive(NotificationManager manager, TerminalSession session, @Nullable String queryId) {
        StringBuilder ids = new StringBuilder();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            String prefix = tag(session.mHandle, "");
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                String tag = active.getTag();
                if (active.getId() != NOTIFICATION_ID || tag == null || !tag.startsWith(prefix)) continue;
                String id = tag.substring(prefix.length());
                if (!TerminalNotification.isIdentifier(id)) continue; // unidentified ones are "#n"
                if (ids.length() > 0) ids.append(',');
                ids.append(id);
            }
        }
        write(session, "i=" + (queryId == null ? "0" : queryId) + ":p=alive;" + ids);
    }

    private void show(NotificationManager manager, TerminalSession session, TerminalNotification notification) {
        if (!TerminalNotification.OCCASION_ALWAYS.equals(notification.occasion) && host.isOnScreen(session)) return;

        boolean low = notification.urgency == TerminalNotification.URGENCY_LOW;
        String channel = low ? LOW_CHANNEL_ID : CHANNEL_ID;
        NotificationUtils.setupNotificationChannel(service, channel,
            service.getString(low ? R.string.notification_channel_terminal_low : R.string.notification_channel_terminal),
            low ? NotificationManager.IMPORTANCE_LOW : NotificationManager.IMPORTANCE_HIGH);

        String handle = session.mHandle;
        String tag = tag(handle, notification.id != null ? notification.id : "#" + (++unidentified));
        String reportId = notification.id != null ? notification.id : "0";

        PendingIntent contentIntent = null;
        if (notification.focus) {
            Intent open = TermuxActivity.newInstance(service)
                .putExtra(TermuxActivity.EXTRA_AGENT_SESSION, handle)
                .putExtra(EXTRA_TAG, tag);
            contentIntent = PendingIntent.getActivity(service, tag.hashCode(), open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        } else if (notification.report || notification.closeReport) {
            contentIntent = serviceIntent(ACTION_ACTIVATE, tag, 0);
        }
        PendingIntent deleteIntent = notification.closeReport ? serviceIntent(ACTION_DELETED, tag, 0) : null;

        String sound = notification.sound == null ? "system" : notification.sound.toLowerCase(Locale.ROOT);
        int tone = toneFor(sound);
        boolean silent = sound.equals("silent") || tone != 0;
        Notification.Builder builder = NotificationUtils.geNotificationBuilder(service, channel,
            low ? Notification.PRIORITY_LOW : Notification.PRIORITY_HIGH, notification.title, notification.body,
            notification.body, contentIntent, deleteIntent,
            silent ? NotificationUtils.NOTIFICATION_MODE_SILENT : NotificationUtils.NOTIFICATION_MODE_ALL);
        if (builder == null) return;
        String subText = notification.appName != null ? notification.appName : session.getTitle();
        if (subText != null && !subText.isEmpty()) builder.setSubText(subText);
        builder.setAutoCancel(true);
        builder.setShowWhen(true);
        builder.setGroup(channel);
        // A silent child of a group whose summary alerts does not alert; there is no summary here.
        if (silent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            builder.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
        String category = categoryFor(notification.types);
        if (category != null) builder.setCategory(category);
        if (notification.expireMs > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            builder.setTimeoutAfter(notification.expireMs);
        setIcons(builder, notification);
        for (int i = 0; i < notification.buttons.size(); i++) {
            builder.addAction(new Notification.Action.Builder(R.drawable.ic_service_notification,
                notification.buttons.get(i), serviceIntent(ACTION_BUTTON, tag, i + 1)).build());
        }

        // A replaced notification is not closed: its close is not reported.
        shown.put(tag, new Shown(handle, reportId, notification.report, notification.closeReport));
        Shown entry = shown.get(tag);
        manager.notify(tag, NOTIFICATION_ID, builder.build());
        if (tone != 0 && !low) playTone(manager, channel, tone);
        // Android sends no delete intent when a notification times out (and some devices keep it
        // longer): close it here, which also reports it.
        if (notification.expireMs > 0)
            handler.postDelayed(() -> {
                if (shown.get(tag) == entry) close(manager, tag);
            }, notification.expireMs);
    }

    private PendingIntent serviceIntent(String action, String tag, int button) {
        Intent intent = new Intent(service, TermuxService.class).setAction(action).putExtra(EXTRA_TAG, tag);
        if (button > 0) intent.putExtra(EXTRA_BUTTON, button);
        return PendingIntent.getService(service, (action + tag + button).hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** A service intent of a notification: a button, a tap without focus, or a dismissal. */
    void onServiceIntent(@NonNull Intent intent) {
        String tag = intent.getStringExtra(EXTRA_TAG);
        if (tag == null) return;
        String action = intent.getAction();
        if (ACTION_DELETED.equals(action)) {
            closed(tag);
            return;
        }
        NotificationManager manager = NotificationUtils.getNotificationManager(service);
        // A button press does not remove the notification by itself.
        if (manager != null) manager.cancel(tag, NOTIFICATION_ID);
        activated(tag, ACTION_BUTTON.equals(action) ? intent.getIntExtra(EXTRA_BUTTON, 0) : 0);
    }

    /** The notification {@code tag} was tapped (button 0) or one of its buttons pressed, which closes it. */
    void activated(@Nullable String tag, int button) {
        if (tag == null) return;
        Shown entry = shown.get(tag);
        if (entry != null && entry.report)
            write(entry.handle, "i=" + entry.reportId + ";" + (button > 0 ? String.valueOf(button) : ""));
        closed(tag);
    }

    private void write(String handle, String report) {
        write(host.session(handle), report);
    }

    private static void write(@Nullable TerminalSession session, String report) {
        if (session == null || !session.isRunning()) return;
        session.write("\033]99;" + report + "\033\\");
    }

    /** An Android category for freedesktop notification types such as {@code email.arrived}. */
    @Nullable
    static String categoryFor(List<String> types) {
        for (String type : types) {
            String kind = type.toLowerCase(Locale.ROOT);
            int dot = kind.indexOf('.');
            if (dot > 0) kind = kind.substring(0, dot);
            switch (kind) {
                case "email": return Notification.CATEGORY_EMAIL;
                case "im": return Notification.CATEGORY_MESSAGE;
                case "call": return Notification.CATEGORY_CALL;
                case "transfer": return Notification.CATEGORY_PROGRESS;
                case "device":
                case "network":
                case "presence": return Notification.CATEGORY_STATUS;
                default:
            }
        }
        return null;
    }

    /** A tone for kitty's named sounds, 0 for the channel's own sound ({@code system} and unknown names). */
    static int toneFor(String sound) {
        switch (sound) {
            case "error": return ToneGenerator.TONE_SUP_ERROR;
            case "warn":
            case "warning": return ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD;
            case "info": return ToneGenerator.TONE_PROP_ACK;
            case "question": return ToneGenerator.TONE_PROP_PROMPT;
            default: return 0;
        }
    }

    /** Play a named sound instead of the channel's, unless Do not disturb or the channel silences it. */
    private void playTone(NotificationManager manager, String channel, int tone) {
        if (manager.getCurrentInterruptionFilter() > NotificationManager.INTERRUPTION_FILTER_ALL) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel c = manager.getNotificationChannel(channel);
            if (c == null || c.getImportance() < NotificationManager.IMPORTANCE_DEFAULT || c.getSound() == null) return;
        }
        try {
            ToneGenerator generator = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80);
            generator.startTone(tone, 400);
            handler.postDelayed(generator::release, 600);
        } catch (RuntimeException e) {
            Logger.logWarn(LOG_TAG, "Could not play notification sound: " + e.getMessage());
        }
    }

    /**
     * Pick the icons. An application icon ({@code N}) becomes the small icon. The notification icon is the first
     * {@code n} name found (a symbol of the app or an installed app's icon), else the transmitted or cached data,
     * else an icon for the application name ({@code f}). A symbol is the small icon when there is no application
     * icon; pictures are the large icon.
     */
    private void setIcons(Notification.Builder builder, TerminalNotification notification) {
        int appSymbol = 0;
        Bitmap appPicture = null;
        for (String name : notification.appIconNames) {
            if ((appSymbol = symbol(name)) != 0) break;
            if ((appPicture = appIcon(name)) != null) break;
        }
        int symbol = 0;
        Bitmap picture = null;
        for (String name : notification.iconNames) {
            if ((symbol = symbol(name)) != 0) break;
            if ((picture = appIcon(name)) != null) break;
        }
        if (symbol == 0 && picture == null) {
            byte[] data = notification.iconData;
            if (data != null && notification.iconCacheKey != null) iconCache.put(notification.iconCacheKey, data);
            if (data == null && notification.iconCacheKey != null) data = iconCache.get(notification.iconCacheKey);
            if (data != null) picture = decode(data);
        }
        if (symbol == 0 && picture == null && notification.appName != null) {
            symbol = symbol(notification.appName);
            if (symbol == 0) picture = appIcon(notification.appName);
        }

        if (appSymbol != 0) {
            builder.setSmallIcon(appSymbol);
            if (symbol != 0) picture = render(symbol);
        } else if (symbol != 0) {
            builder.setSmallIcon(symbol);
        } else {
            builder.setSmallIcon(R.drawable.ic_service_notification);
        }
        // An installed app's icon is in colour, which a small icon cannot show.
        if (picture == null) picture = appPicture;
        if (picture != null) builder.setLargeIcon(picture);
    }

    /** The app's Material icon for a name, or 0. */
    private int symbol(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        String material = SYMBOLS.get(key);
        if (material == null) {
            if (!key.matches("[a-z0-9_-]{1,64}")) return 0;
            material = key.replace('-', '_');
        }
        // String.format keeps the resource shrinker from removing the icons, as in NotificationAPI.
        //noinspection DiscouragedApi
        return service.getResources().getIdentifier(String.format("ic_%1s_black_24dp", material), "drawable",
            service.getPackageName());
    }

    /** The icon of an installed app whose package name is {@code name}, or null. */
    @Nullable
    private Bitmap appIcon(String name) {
        if (!name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) return null;
        try {
            return render(service.getPackageManager().getApplicationIcon(name), 0);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    @Nullable
    private Bitmap render(int symbol) {
        Drawable drawable = service.getDrawable(symbol);
        return drawable == null ? null : render(drawable, 0xFF607D8B);
    }

    private static Bitmap render(Drawable drawable, int tint) {
        int size = 192;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Drawable copy = drawable.mutate();
        if (tint != 0) copy.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        copy.setBounds(0, 0, size, size);
        copy.draw(new Canvas(bitmap));
        return bitmap;
    }

    /** Decode a transmitted PNG, JPEG or GIF, scaled down to at most 256 pixels a side. */
    @Nullable
    private static Bitmap decode(byte[] data) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 256) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }
}
