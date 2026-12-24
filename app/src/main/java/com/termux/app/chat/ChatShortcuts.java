package com.termux.app.chat;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.drawable.IconCompat;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TmuxProgramIcon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The conversations opened last, as shortcuts of the app's icon and as targets of the share sheet. They are
 * published when another conversation is opened, or its title changed, off the UI thread.
 */
final class ChatShortcuts {
    static final int MOST = 4;
    /** The category that {@code res/xml/shortcuts.xml} names in its {@code share-target}. */
    static final String CATEGORY = "dev.pschmitt.termux.category.CHAT";
    private static final String PREFIX = "chat:";

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "chat-shortcuts");
        t.setDaemon(true);
        return t;
    });

    /** What was published last: opening the same conversation again changes nothing. Main thread. */
    @Nullable private static String published;

    private ChatShortcuts() { }

    @NonNull
    static String idOf(@NonNull ChatModels.Session session) {
        return PREFIX + (session.host != null ? session.host : "") + "/" + session.id;
    }

    /** The session a shortcut's id names, of those known; null when it is none of them (any more). */
    @Nullable
    static ChatModels.Session find(@Nullable String shortcutId, @NonNull List<ChatModels.Session> sessions) {
        if (shortcutId == null) return null;
        for (ChatModels.Session s : sessions) if (idOf(s).equals(shortcutId)) return s;
        return null;
    }

    static void opened(@NonNull Context context, @NonNull ChatModels.Session session) {
        String id = idOf(session);
        String title = session.displayName();
        String signature = id + "\n" + title;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1 || signature.equals(published)) return;
        published = signature;
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                publish(app, session, id, title);
            } catch (RuntimeException ignored) {
                // The launcher's service refused (rate limit, locked user): the next conversation tries again
            }
        });
    }

    static void closed(@NonNull Context context, @NonNull ChatModels.Session session) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return;
        published = null;
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                ShortcutManagerCompat.removeLongLivedShortcuts(app, Collections.singletonList(idOf(session)));
            } catch (RuntimeException ignored) { }
        });
    }

    static void publish(@NonNull Context app, @NonNull ChatModels.Session session, @NonNull String id,
                        @NonNull String title) {
        Intent open = new Intent(Intent.ACTION_VIEW).setClass(app, TermuxActivity.class)
            .putExtra(TermuxActivity.EXTRA_AGENT_OPEN_CHAT, true)
            .putExtra(TermuxActivity.EXTRA_AGENT_CHAT_ID, session.id);
        String place = session.host != null && !session.host.isEmpty() ? title + " · " + session.host : title;
        // The newest is first: those before it move down one
        List<ShortcutInfoCompat> before = ShortcutManagerCompat.getDynamicShortcuts(app);
        ShortcutManagerCompat.pushDynamicShortcut(app, new ShortcutInfoCompat.Builder(app, id)
            .setShortLabel(title)
            .setLongLabel(place)
            .setIcon(icon(app, session))
            .setIntent(open)
            .setRank(0)
            .setLongLived(true)
            .setCategories(Collections.singleton(CATEGORY))
            .build());
        List<String> drop = surplus(before, id);
        if (!drop.isEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(app, drop);
    }

    /** The conversations that make way for {@code added}: all but the {@link #MOST} - 1 opened last. */
    @NonNull
    static List<String> surplus(@NonNull List<ShortcutInfoCompat> before, @NonNull String added) {
        List<ShortcutInfoCompat> others = new ArrayList<>();
        for (ShortcutInfoCompat s : before) {
            if (s.getId().startsWith(PREFIX) && !s.getId().equals(added)) others.add(s);
        }
        Collections.sort(others, (a, b) -> Integer.compare(a.getRank(), b.getRank()));
        List<String> drop = new ArrayList<>();
        for (int i = MOST - 1; i < others.size(); i++) drop.add(others.get(i).getId());
        return drop;
    }

    /** The agent's icon on a tint of its colour, as an adaptive icon. */
    @NonNull
    private static IconCompat icon(@NonNull Context app, @NonNull ChatModels.Session session) {
        TmuxProgramIcon program = TmuxProgramIcon.forCommand(session.agent);
        Integer color = session.agentColor();
        int tint = color != null ? color : ContextCompat.getColor(app, R.color.ui_on_surface);
        int size = Math.round(108 * app.getResources().getDisplayMetrics().density);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(ColorUtils.blendARGB(ContextCompat.getColor(app, R.color.ui_surface), tint, 0.2f));
        Drawable drawable = ContextCompat.getDrawable(app, program != null ? program.drawable : R.drawable.ui_ic_chat);
        if (drawable != null) {
            drawable = drawable.mutate();
            drawable.setTint(tint);
            int inset = Math.round(size * 0.34f);
            drawable.setBounds(inset, inset, size - inset, size - inset);
            drawable.draw(canvas);
        }
        return IconCompat.createWithAdaptiveBitmap(bitmap);
    }
}
