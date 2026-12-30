package com.termux.app.chat;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.annotation.RequiresApi;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.activities.SettingsActivity;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.tmuxharness.shell.Around;
import dev.pschmitt.tmuxharness.shell.HarnessShell;
import dev.pschmitt.tmuxharness.shell.Message;
import dev.pschmitt.tmuxharness.shell.Server;
import dev.pschmitt.tmuxharness.shell.Shared;
import dev.pschmitt.tmuxharness.shell.SignIn;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * The Chat View as the page of the {@link ChatGateway}'s server, in a WebView ({@code sessions.chat.engine: web}). The
 * module {@code shell} of tmux-harness, which its own app is built of too, has the WebView and all that a browser would
 * do around it; here is what makes it a part of TermuxPP: which conversation it opens, the terminals of the phone,
 * sidebars, Back and settings. Notifications, the list in the sidebar and the native Chat View's waiting prompts go on
 * without it.
 *
 * <p>Only the paired server's page is ever shown, over HTTPS, and it reaches neither a shell nor a file: what it may ask
 * for is in {@link Around}, and a terminal is only brought to the front.
 */
@RequiresApi(Build.VERSION_CODES.Q)
public final class ChatPageController implements ChatSurface {
    private static final String PREFERENCES = "chat_page";
    /** Prompts wait in the page, which has to be there to send them. */
    private static final String WAITING = "waiting";
    /** The address that the page was at last. */
    private static final String LAST = "last";
    /** How long a conversation is looked for that no host has told of yet. */
    private static final long LOOK_FOR_MS = 15_000;
    /** How often a hidden page is asked whether it is done, once the native Chat View has taken over. */
    private static final long ASK_MS = 20_000;

    /** Why the page cannot be shown here; 0: it can. */
    public static int problem() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return R.string.ui_chat_page_old_android;
        ChatGateway.Account account = ChatGateway.get().account();
        if (account == null) return R.string.ui_chat_page_not_connected;
        if (Server.Companion.parse(account.url) == null) return R.string.ui_chat_page_no_https;
        return HarnessShell.works() ? 0 : R.string.ui_chat_page_old_webview;
    }

    /** What is to be opened as soon as its host is known. */
    private static final class Wanted {
        /** A conversation, on whatever host; or null: the one of a tmux window. */
        @Nullable final String id;
        @Nullable final String window;
        @Nullable final String host;
        @Nullable final String pane;
        long until;

        Wanted(@Nullable String id, @Nullable String window, @Nullable String host, @Nullable String pane) {
            this.id = id;
            this.window = window;
            this.host = host;
            this.pane = pane;
        }
    }

    private final TermuxActivity activity;
    private final FrameLayout hostFrame;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** For what both views do the same way, such as the shelf. */
    private final ChatOverlayController nativeChat;
    private final FrameLayout frame;
    @Nullable private HarnessShell shell;
    @Nullable private Server server;
    @Nullable private Wanted wanted;
    /** The page has its list open since Back asked for it. */
    private boolean listAsked;
    private boolean visible;
    private boolean destroyed;
    @NonNull private String wishes = "{}";
    @Nullable private String lastUrl;
    /** The page's colours, once it has said them. */
    @Nullable private Message.Look look;
    @NonNull private Insets bars = Insets.NONE;
    @Nullable private Boolean under;

    private final ChatSessionHub.Listener hubListener = new ChatSessionHub.Listener() {
        @Override
        public void onSessionsChanged() {
            lookForWanted();
        }

        @Override
        public void onSessionReplaced(@NonNull String endpointUrl, @NonNull String oldId, @NonNull String newId,
                                      @NonNull String paneId) {
            // The page follows by itself
        }
    };

    public ChatPageController(@NonNull TermuxActivity activity, @NonNull FrameLayout hostFrame,
                              @NonNull ChatOverlayController nativeChat) {
        this.activity = activity;
        this.hostFrame = hostFrame;
        this.nativeChat = nativeChat;
        frame = new FrameLayout(activity);
        frame.setVisibility(View.GONE);
        // The activity makes room for the keyboard, and for the bars unless the page does
        frame.setOnApplyWindowInsetsListener((v, insets) -> reachesUnderBars() ? insets : android.view.WindowInsets.CONSUMED);
        hostFrame.addView(frame, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT));
        ChatSessionHub.get().addListener(hubListener);
        // What was written in the native Chat View goes on being sent
        ChatOutbox.get(activity);
    }

    // ---- The page ----

    /** Brings the page in, if it is not there; with another server than before a new one. */
    @Nullable
    private HarnessShell page() {
        if (destroyed) return null;
        ChatGateway.Account account = ChatGateway.get().account();
        Server now = account == null ? null : Server.Companion.parse(account.url);
        if (shell != null && now != null && now.equals(server)) return shell;
        drop();
        if (now == null || !HarnessShell.works()) return null;
        if (!now.equals(server)) {
            String last = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString(LAST, null);
            lastUrl = now.owns(last) ? last : null;
        }
        server = now;
        shell = new HarnessShell(activity, frame, now, new Here());
        setBars(bars);
        shell.start(null, lastUrl);
        return shell;
    }

    private void drop() {
        HarnessShell old = shell;
        shell = null;
        listAsked = false;
        if (old != null) old.destroy();
    }

    private final class Here extends Around {
        @NonNull
        @Override
        public SignIn.Client getClient() {
            return SignIn.Client.TERMUXPP;
        }

        /** The edge is the sidebar's, unless there is none. */
        @Override
        public boolean getEdge() {
            return TermuxPropertyConstants.SIDEBAR_OFF.equals(activity.getSidebarMode(false));
        }

        @Override
        public boolean getNotes() {
            return activity.areAgentNotificationsOn();
        }

        @Override
        public boolean getRings() {
            return true;
        }

        @Override
        public boolean getTerminals() {
            return true;
        }

        @Override
        public String getWishes() {
            return wishes;
        }

        @Override
        public String getOther() {
            return activity.getString(R.string.ui_chat_page_native);
        }

        @Override
        public void other() {
            activity.showNativeChat();
        }

        @Override
        public void at(@NonNull String url) {
            boolean moved = !url.equals(lastUrl);
            lastUrl = url;
            if (!moved) return;
            activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putString(LAST, url).apply();
            ChatModels.Session shown = shownSession();
            if (shown != null) ChatShortcuts.opened(activity, shown);
            // Its notification is not needed any more
            if (visible) activity.refreshDaemonNotifications();
        }

        @Override
        public void look(@NonNull Message.Look now) {
            look = now;
            if (visible) activity.paintWindow();
        }

        @Override
        public void bell(boolean on) {
            HarnessShell page = shell;
            if (page != null) page.tellBell(getNotes(), activity.getString(R.string.ui_chat_page_bell));
        }

        @Override
        public void options() {
            activity.startActivity(new Intent(activity, SettingsActivity.class));
        }

        @Override
        public boolean terminal(@NonNull String host, @NonNull String window) {
            return activity.showTmuxWindow(ChatGateway.get().labelOf(host), window);
        }

        @Override
        public void leave() {
            // back() says itself where to go
            hideWithoutFocusing();
        }

        @Override
        public void waiting(int prompts) {
            activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
                .putBoolean(WAITING, prompts > 0).apply();
        }

        @Override
        public void gone() {
            drop();
            if (visible) page();
        }
    }

    /** What the settings say of the page's look and ways, for {@code lib/wishes.svelte.ts}. */
    @NonNull
    static String wishes(@Nullable String font, float fontSizeSp, @NonNull String composer, @Nullable Integer accent,
                         @Nullable Integer bubble, @Nullable Integer bubbleText, boolean stripLocation, boolean swipe) {
        try {
            JSONObject all = new JSONObject();
            all.put("theme", "termuxpp");
            all.put("textSize", Math.round(fontSizeSp / TermuxPropertyConstants.DEFAULT_CHAT_FONT_SIZE * 100));
            all.put("promptBox", composer);
            all.put("font", fontKind(font));
            all.put("accent", color(accent));
            all.put("bubble", color(bubble != null ? bubble : accent));
            all.put("bubbleText", color(bubbleText));
            all.put("cleanPhotos", stripLocation);
            all.put("swipeSides", swipe);
            return all.toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    /** The page has no file of the phone: a font of one's own is the page's usual one there. */
    @NonNull
    private static String fontKind(@Nullable String font) {
        String kind = font == null ? "" : font.trim().toLowerCase(java.util.Locale.ROOT);
        if (kind.equals("serif")) return "serif";
        return kind.equals("mono") || kind.equals("monospace") || kind.equals("terminal") ? "mono" : "sans";
    }

    @NonNull
    private static Object color(@Nullable Integer color) {
        return color == null ? JSONObject.NULL : String.format(java.util.Locale.ROOT, "#%06x", color & 0xffffff);
    }

    public void applyWishes(@Nullable String font, float fontSizeSp, @NonNull String composer, @Nullable Integer accent,
                            @Nullable Integer bubble, @Nullable Integer bubbleText, boolean stripLocation, boolean swipe) {
        wishes = wishes(font, fontSizeSp, composer, accent, bubble, bubbleText, stripLocation, swipe);
        if (shell != null) shell.tellApp();
    }

    public void onResume() {
        if (shell != null) shell.resume();
    }

    public void onPause() {
        if (shell != null) shell.pause();
    }

    /** The browser comes back from a sign-in; false when the address is something else. */
    public boolean signedIn(@Nullable Uri address) {
        if (address == null || !SignIn.Client.TERMUXPP.getScheme().equals(address.getScheme())) return false;
        if (shell != null) shell.signedIn(address.toString());
        return true;
    }

    // ---- Ids ----

    /** What the page calls a conversation, or null while its host is not known to the gateway. */
    @Nullable
    private static String idOf(@NonNull ChatModels.Session session) {
        String host = ChatGateway.get().nameOf(session.host, session.endpointUrl);
        return host == null ? null : pageId(host, session.id);
    }

    @NonNull
    static String pageId(@NonNull String host, @NonNull String id) {
        return host.isEmpty() ? id : host + "/" + id;
    }

    /** {@code {host, id}} of what the page calls a conversation. */
    @NonNull
    static String[] split(@NonNull String pageId) {
        int slash = pageId.indexOf('/');
        return slash < 0 ? new String[] {"", pageId}
            : new String[] {pageId.substring(0, slash), pageId.substring(slash + 1)};
    }

    @Nullable
    @Override
    public ChatModels.Session shownSession() {
        String shown = HarnessShell.talkIn(lastUrl);
        if (shown == null) return null;
        String[] parts = split(shown);
        String label = ChatGateway.get().labelOf(parts[0]);
        for (ChatModels.Session s : sessions()) {
            if (s.id.equals(parts[1]) && ChatSessionResolver.sameHost(label, s.host)) return s;
        }
        return null;
    }

    @NonNull
    private static List<ChatModels.Session> sessions() {
        List<ChatModels.Session> all = ChatSessionHub.get().allLiveSessions(false);
        return all != null ? all : Collections.emptyList();
    }

    // ---- What to show ----

    /** From this version on the WebView tells the page how large the bars are ({@code safe-area-inset-*}). */
    @Override
    public boolean reachesUnderBars() {
        if (under == null) {
            PackageInfo web = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ? null : WebView.getCurrentWebViewPackage();
            under = web != null && majorOf(web.versionName) >= 144;
        }
        return under;
    }

    static int majorOf(@Nullable String version) {
        try {
            return version == null ? 0 : Integer.parseInt(version.split("\\.", 2)[0]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** For what is there in place of the page; that one learns it from the WebView. */
    @Override
    public void setBars(@NonNull Insets bars) {
        this.bars = bars;
        if (shell != null) shell.pad(bars.left, bars.top, bars.right, bars.bottom);
    }

    @Override
    public int background() {
        return look != null ? look.getColor() : ContextCompat.getColor(activity, R.color.ui_surface);
    }

    @Override
    public boolean isVisible() {
        return visible;
    }

    @Override
    public boolean shows(@Nullable String host, @NonNull String paneId) {
        if (!visible || paneId.isEmpty()) return false;
        ChatModels.Session shown = shownSession();
        return shown != null && paneId.equals(shown.paneId) && ChatSessionResolver.sameHost(host, shown.host);
    }

    private boolean show() {
        HarnessShell page = page();
        if (page == null) return false;
        if (visible) return true;
        visible = true;
        frame.setVisibility(View.VISIBLE);
        // Above a native view that was made later
        frame.bringToFront();
        page.setVisible(true);
        page.resume();
        activity.onChatViewVisibilityChanged(true);
        page.focus();
        lookForWanted();
        return true;
    }

    @Override
    public void toggle(@NonNull String url, @Nullable String token, @Nullable String activeWindowId) {
        if (visible) {
            ChatModels.Session shown = shownSession();
            hideWithoutFocusing();
            if (shown != null && !activity.showTmuxWindow(shown.host, shown.windowId))
                activity.switchToTermuxSessionForChat(shown.host, shown.windowId, shown.windowName);
        } else if (show()) {
            followTerminal(activeWindowId);
        }
    }

    /** The conversation of the terminal's window, if it has one; else the page stays where it was. */
    private void followTerminal(@Nullable String windowId) {
        String[] context = activity.getCurrentTmuxPaneContext();
        if (windowId == null && context == null) return;
        want(new Wanted(null, windowId, context != null ? context[0] : null, context != null ? context[1] : null));
    }

    @Override
    public void showForSession(@NonNull String url, @Nullable String token, @Nullable String sessionId,
                               @Nullable String activeWindowId) {
        if (!show()) return;
        if (sessionId == null || sessionId.isEmpty()) followTerminal(activeWindowId);
        else want(new Wanted(sessionId, activeWindowId, null, null));
    }

    /** What the native Chat View showed before the page took over. */
    public void takeOver(@Nullable ChatModels.Session shown) {
        if (shown != null) wanted = new Wanted(shown.id, null, null, null);
    }

    private void want(@NonNull Wanted what) {
        wanted = what;
        lookForWanted();
    }

    private void lookForWanted() {
        Wanted what = wanted;
        if (what == null || !visible) return;
        if (what.until == 0) what.until = SystemClock.uptimeMillis() + LOOK_FOR_MS;
        if (SystemClock.uptimeMillis() > what.until) {
            wanted = null;
            return;
        }
        ChatModels.Session found = find(sessions(), what.id, what.window, what.host, what.pane);
        if (found != null && open(found, what.id != null)) wanted = null;
    }

    /** By its id, else by its pane, else by its window. Panes and windows are only told apart with their host. */
    @Nullable
    static ChatModels.Session find(@NonNull List<ChatModels.Session> sessions, @Nullable String id,
                                   @Nullable String window, @Nullable String host, @Nullable String pane) {
        if (id != null) {
            for (ChatModels.Session s : sessions) if (id.equals(s.id)) return s;
            return null;
        }
        if (window != null) return ChatSessionResolver.pickForWindow(sessions, window, host, pane);
        if (host == null || pane == null) return null;
        for (ChatModels.Session s : sessions) {
            if (pane.equals(s.paneId) && ChatSessionResolver.sameHost(host, s.host)) return s;
        }
        return null;
    }

    /** False while the gateway has not told of its host. */
    /** @param asked for this one, so that nothing of the page stays over it; otherwise one that is shown is left as it is. */
    private boolean open(@NonNull ChatModels.Session session, boolean asked) {
        String id = idOf(session);
        if (id == null || shell == null) return false;
        if (asked || !id.equals(HarnessShell.talkIn(lastUrl))) shell.open(id);
        return true;
    }

    @Override
    public void openConversation(@NonNull ChatModels.Session session) {
        if (visible && !open(session, true)) want(new Wanted(session.id, null, null, null));
    }

    @Override
    public void switchConversation(@NonNull String url, @Nullable String token, @Nullable String activeWindowId,
                                   boolean forward) {
        boolean wasVisible = visible;
        if (!show()) return;
        List<ChatModels.Session> all = sessions();
        if (all.isEmpty()) return;
        ChatModels.Session from = shownSession();
        if (!wasVisible) {
            String[] context = activity.getCurrentTmuxPaneContext();
            ChatModels.Session here = find(all, null, activeWindowId, context != null ? context[0] : null,
                context != null ? context[1] : null);
            if (here != null) from = here;
        }
        openConversation(all.get(next(from == null ? -1 : all.indexOf(from), all.size(), forward)));
    }

    static int next(int index, int count, boolean forward) {
        if (index < 0) return forward ? 0 : count - 1;
        return (index + (forward ? 1 : count - 1)) % count;
    }

    @Override
    public void newConversation() {
        if (shell != null) shell.open(null);
    }

    @Override
    public void showNewConversation(@NonNull String url, @Nullable String token) {
        if (show()) newConversation();
    }

    /** The page has one list, which comes from the left. */
    @Override
    public void openConversationsSheet(@Nullable String styleOverride) {
        if (shell != null) shell.menu();
    }

    @Override
    public void receiveShare(@NonNull ChatShare share, @NonNull String url, @Nullable String token) {
        if (!show() || shell == null) return;
        ChatModels.Session target = ChatShortcuts.find(share.shortcutId, sessions());
        String to = target == null ? null : idOf(target);
        shell.share(() -> Shared.of(activity, share.text, share.files), () -> to);
    }

    @Override
    public void unshelve(@NonNull ChatShelf.Item item, @NonNull Runnable opened, @NonNull Runnable failed) {
        nativeChat.unshelve(item, new ChatConversationsSheet.ResumeCallback() {
            @Override
            public void onResumed(@NonNull ChatModels.Session session) {
                opened.run();
                openConversation(session);
            }

            @Override
            public void onFailed(@NonNull String message) {
                failed.run();
            }
        });
    }

    @Override
    public void removeFromShelf(@NonNull ChatShelf.Item item) {
        nativeChat.removeFromShelf(item);
    }

    @Override
    public void onHostsChanged() {
        lookForWanted();
    }

    @Override
    public void onHostConnected() {
        lookForWanted();
    }

    @Override
    public void onCurrentPaneContextKnown() {
        if (visible && wanted != null && wanted.id == null) followTerminal(wanted.window);
    }

    @Override
    public void onWindowSelected(@NonNull String windowId) {
        if (!visible) return;
        ChatModels.Session shown = shownSession();
        String[] context = activity.getCurrentTmuxPaneContext();
        String host = context != null ? context[0] : shown != null ? shown.host : null;
        ChatModels.Session next = find(sessions(), null, windowId, host, null);
        if (next != null) openConversation(next);
    }

    @Override
    public void onWindowChanged(@Nullable String activeWindowId) {
        if (visible) followTerminal(activeWindowId);
    }

    // ---- Leaving ----

    /** First what is open in the page, then what the setting says. Back in the list that Back opened leaves the app. */
    @Override
    public void back(@NonNull String action) {
        HarnessShell page = shell;
        if (page == null) {
            hideWithoutFocusing();
            return;
        }
        if (page.getListOpen()) {
            activity.moveTaskToBack(true);
            return;
        }
        page.back(() -> {
            if (!visible) return;
            if (TermuxPropertyConstants.CHAT_BACK_TERMINAL.equals(action)) toggle("", null, null);
            else if (TermuxPropertyConstants.CHAT_BACK_LEAVE.equals(action) || !page.menu()) activity.moveTaskToBack(true);
        });
    }

    @Override
    public void hideWithoutFocusing() {
        boolean wasVisible = visible;
        visible = false;
        wanted = null;
        if (shell != null) {
            shell.pause();
            shell.setVisible(false);
        }
        frame.setVisibility(View.GONE);
        if (wasVisible) activity.onChatViewVisibilityChanged(false);
    }

    /**
     * The native Chat View is in charge again: prompts that wait in the page are sent before it goes. A draft stays in
     * the page's storage, for when it comes back.
     */
    public void finish() {
        hideWithoutFocusing();
        if (page() == null) return;
        if (shell != null) shell.setVisible(false);
        main.postDelayed(askWhetherDone, ASK_MS);
    }

    /** Whether {@link #finish} has something to do, also after the app was ended. */
    public static boolean isUnfinished(@NonNull Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getBoolean(WAITING, false);
    }

    private final Runnable askWhetherDone = new Runnable() {
        @Override
        public void run() {
            if (destroyed || visible) return;
            if (!isUnfinished(activity)) {
                drop();
                return;
            }
            main.postDelayed(this, ASK_MS);
        }
    };

    @Override
    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        main.removeCallbacksAndMessages(null);
        ChatSessionHub.get().removeListener(hubListener);
        drop();
        hostFrame.removeView(frame);
    }
}
