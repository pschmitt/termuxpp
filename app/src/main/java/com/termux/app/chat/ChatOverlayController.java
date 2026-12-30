package com.termux.app.chat;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import android.content.ContentResolver;
import android.view.inputmethod.InputMethodManager;
import android.content.Intent;
import android.content.Context;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.BaseTransientBottomBar;
import com.google.android.material.snackbar.Snackbar;
import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;

import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Native Moshi-style Chat View overlay controller embedded in {@link TermuxActivity}.
 * Connects to {@code tpp-chatd} (local guest or mesh host), streams live transcript updates over SSE,
 * supports inline/attached images, and relays prompts and approvals to the active tmux pane.
 */
public final class ChatOverlayController implements ChatSurface {
    /** How long an answered card stays hidden when the daemon still shows the same dialog before it is offered again. */
    private static final long ANSWER_GRACE_MS = 3000L;

    private final TermuxActivity activity;
    private final FrameLayout hostFrame;
    @Nullable private ChatOverlayLayout overlay;
    @Nullable private ChatClient client;
    @Nullable private ChatClient.SessionSocket sessionSocket;
    @Nullable private ChatModels.Session activeSession;
    @Nullable private ChatAdapter adapter;
    @Nullable private RecyclerView recyclerView;
    @Nullable private LinearLayoutManager layoutManager;
    /** The header: avatar, title and meta line; its tap opens the conversation sheet. */
    @Nullable private ChatHeader header;
    /** The agents of each host (by endpoint), asked for the models they offer. */
    private final HostAgentsMemory hostAgentsByUrl = new HostAgentsMemory();
    @Nullable private LinearLayout approvalBar;
    /** What the card in {@link #approvalBar} shows, so that it is only rebuilt for another one. */
    @Nullable private String approvalShown;
    @Nullable private LinearLayout warningBar;
    @Nullable private ChatNoticeCard noticeCard;
    @Nullable private LinearLayout stagedAttachmentsRow;
    /** The list of panels and background tasks behind the header's button, while it is open. */
    @Nullable private ChatActivitySheet.ListSheet backgroundList;
    /** The conversation whose panels and tasks the header shows. */
    @Nullable private String backgroundKey;
    @Nullable private ChatPanels panels;
    @Nullable private ChatPanelPlace panelPlace;
    @NonNull private ChatPanels.Layout panelLayout = ChatPanels.Layout.SHEET;
    @Nullable private EditText composerInput;
    /** The @ file and / command suggestions above the field, and Codex's /skill to $skill translation. */
    @Nullable private ChatCompletionController completion;
    @Nullable private ChatComposerBar composerBar;
    /** The [Image #N] chips of the composer and the images the daemon resolved them to. */
    @Nullable private ChatChips.Composer composerChips;
    @Nullable private ChatChips chips;
    @Nullable private ChatNavPill scrollToBottomBtn;
    /** Whether the list follows its end or keeps the place that is being read. */
    @Nullable private ChatReadingPlace reading;
    /** Shown while scrolled away from the bottom: jumps to the last message you sent. */
    @Nullable private ChatNavPill lastPromptBtn;
    @Nullable private ChatNav.Fader latestFader;
    @Nullable private ChatNav.Fader promptFader;
    @Nullable private ChatNav.Fader railFader;
    @Nullable private PromptRailView promptRail;
    /** Adapter positions of your messages; recomputed when the adapter's data changes. */
    private int[] promptPositions = new int[0];
    private boolean promptsDirty = true;
    private boolean navUpdatePosted;
    /** The list was at the bottom at the last update. */
    private boolean navAtBottom = true;
    /** Message count when the list was last at the bottom: the "Latest" badge counts what came after. */
    private int messageBaseline;
    /** A prompt jump is laid out later; the pill reads the scroll position only after it. */
    private boolean promptJumpPending;
    /** The prompt jumped to when it cannot be scrolled to the top (the list ends first), else -1. */
    private int stickyPromptPos = -1;
    /** The first page of a conversation: this many items, more until it has this many of your prompts. */
    private static final int PAGE_ITEMS = 60;
    private static final int PAGE_PROMPTS = 3;
    /** The page that fills the gap after a long absence: the most the daemon sends. */
    private static final int GAP_ITEMS = 500;
    /** What is kept of a conversation that is not shown. */
    private static final int KEPT_ITEMS = 500;
    /** Older messages are asked for this many rows before the first one is reached. */
    private static final int OLDER_AHEAD_ROWS = 4;
    /** The conversation whose older messages are being loaded, else null. */
    @Nullable private String olderLoading;
    /** Loading them failed; the next scroll by hand tries again. */
    private boolean olderFailed;
    @Nullable private ChatHistoryNote historyNote;
    private boolean railArmed;
    private int pillTarget = -1;
    private int pillTotal = -1;
    private int bottomStackedPrompt;
    private final Runnable railIdle = () -> {
        railArmed = false;
        updateScrollToBottomButton();
    };
    /** Shown over the empty chat when no daemon answers or no agent was found: connects the hosts again. */
    @Nullable private TextView reconnectBtn;
    /**
     * The shown conversation is only a fallback: nothing matched the current terminal session when it was picked
     * (its host not connected yet, or its tmux report not there). A host connecting or the report arriving picks
     * again; the user choosing a conversation ends it.
     */
    private boolean fallbackPick;
    /** The conversations in the order the list shows them, from the last discovery: swipes switch from this. */
    @NonNull private List<ChatModels.Session> knownConversations = new ArrayList<>();
    /** What is loaded of recently shown and neighbouring conversations, so a switch shows them at once. */
    private final java.util.LinkedHashMap<String, ChatHistory> histories =
        new java.util.LinkedHashMap<String, ChatHistory>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ChatHistory> eldest) {
                return size() > 8;
            }
        };
    /** Whether the current session's host and pane were known when the fallback was picked. */
    private boolean fallbackHadContext;
    private final List<ChatPromptFile> stagedAttachments = new ArrayList<>();
    private final List<ChatModels.PendingAttachment> terminalPendingAttachments = new ArrayList<>();
    private final Map<String, String> sessionDrafts = new HashMap<>();
    /** How far the shown conversation's move to another host is; null while it does not move. */
    @Nullable private ChatMoving moving;
    @Nullable private ChatMoveBanner moveBanner;
    private final Map<String, String> terminalDrafts = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    @Nullable private Runnable pendingReconnect;
    private long lastByteOffset;
    private int reconnectAttempt;
    @Nullable private Typeface configuredTypeface;
    private float configuredFontSizeSp = 16f;
    @Nullable private String panelFontSpec;
    /** The font of {@link #panelFontSpec}; null for the terminal's, which is asked for each time. */
    @Nullable private Typeface panelTypeface;
    private float panelFontSizeSp = ChatPanelBodies.CODE_SP;
    @Nullable private Integer configuredAccentColor;
    @Nullable private Integer configuredUserBubbleColor;
    @Nullable private Integer configuredUserTextColor;
    @Nullable private String currentAgentState;
    @Nullable private String currentModalLabel;
    /** The approval dialog the daemon read from the pane; null with an older daemon or none open. */
    @Nullable private ChatModels.ApprovalDialog currentDialog;
    /**
     * Signature of the card the user just answered: while the daemon still reports that dialog, it is not shown
     * again. Cleared when the dialog changes or goes, or after {@link #ANSWER_GRACE_MS} (the answer did not arrive).
     */
    @Nullable private String answeredSignature;
    @Nullable private Runnable answerGraceCheck;
    @Nullable private String currentPaneError;
    @Nullable private String dismissedPaneError;
    /** The usage limit the shown conversation's agent hit (null while none holds) and the one the user closed. */
    @Nullable private ChatModels.LimitHit currentLimit;
    @Nullable private ChatModels.LimitHit dismissedLimit;
    private final ChatProtocol protocol = new ChatProtocol();
    @Nullable private String pendingDeliveryText;
    @Nullable private Runnable pendingDeliveryCheck;
    private boolean suppressDraftSync;
    private long lastLocalEditAtMs;
    private boolean visible;
    private final Map<String, ChatClient> clientsByUrl = new HashMap<>();
    private final Map<String, String> lastConnectedHosts = new java.util.LinkedHashMap<>();
    private boolean multipleHostsConnected;
    /** When usage was last asked of each endpoint (elapsed realtime): at most once a minute. */
    private final Map<String, Long> usageRequestedAt = new java.util.HashMap<>();
    private static final long USAGE_EVERY_MS = 60_000;
    @Nullable private String configuredUrl;
    @Nullable private String configuredToken;

    /** The live host lists changed: keep the conversations the view knows current, without asking the hosts. */
    private final ChatSessionHub.Listener hubListener = new ChatSessionHub.Listener() {
        @Override
        public void onSessionReplaced(@NonNull String endpointUrl, @NonNull String oldId, @NonNull String newId,
                                      @NonNull String paneId) {
            adoptReplacement(endpointUrl, oldId, newId);
        }

        @Override
        public void onSessionsChanged() {
            refreshConversations();
            updateAsking();
        }

        @Override
        public void onUsageChanged(@NonNull String endpointUrl) {
            if (visible) bindPace();
            if (visible && currentLimit != null) updateModalBanner();
        }
    };

    /** Whether the agent state shown comes from the daemon since this conversation was opened (not from a cache). */
    private boolean stateFresh;
    /** The daemon says the agent compacts the conversation: the header and the working row show working. */
    private boolean compacting;
    /** Replacements followed in a row without a successful load; bounds a chain of replaced ids. */
    private int replacementDepth;
    /** The conversation whose 404 on the stream already made us load it again once. */
    @Nullable private String streamReloadedFor;

    /** A host connected, or lost its connection: look again at the conversations. */
    @Override
    public void onHostsChanged() {
        refreshConversations();
    }

    private void refreshConversations() {
        if (!visible || configuredUrl == null) return;
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    if (!visible) return;
                    recordConnectedHosts(result);
                    if (activeSession == null && !result.sessions.isEmpty()) onHostConnected();
                }

                @Override
                public void onError(@NonNull String message) {
                }
            });
    }

    public ChatOverlayController(@NonNull TermuxActivity activity, @NonNull FrameLayout hostFrame) {
        ChatSessionHub.get().addListener(hubListener);
        outbox = ChatOutbox.get(activity);
        outbox.addListener(outboxListener);
        this.activity = activity;
        this.hostFrame = hostFrame;
    }

    public void applyTypography(@Nullable String fontSpec, float fontSizeSp) {
        configuredFontSizeSp = Math.max(11f, Math.min(28f, fontSizeSp));
        configuredTypeface = resolveFont(fontSpec);
        if (adapter != null) {
            adapter.setTypography(configuredTypeface, configuredFontSizeSp);
        }
        if (composerBar != null) composerBar.setTypography(configuredTypeface, configuredFontSizeSp);
        if (panels != null) panels.setTypography(configuredFontSizeSp);
        if (scrollToBottomBtn != null) scrollToBottomBtn.setFontSize(configuredFontSizeSp);
        if (lastPromptBtn != null) lastPromptBtn.setFontSize(configuredFontSizeSp);
        if (promptRail != null) promptRail.setFontSize(configuredFontSizeSp);
    }

    /**
     * The font and size of the panels' log, diff and file drawers ({@code sessions.chat.panels.*}): the terminal's
     * font unless another one is set (or that one cannot be read).
     */
    public void applyPanelTypography(@NonNull String fontSpec, float fontSizeSp) {
        if (!fontSpec.equals(panelFontSpec)) {
            panelFontSpec = fontSpec;
            panelTypeface = "terminal".equalsIgnoreCase(fontSpec) ? null : resolveFont(fontSpec);
        }
        panelFontSizeSp = fontSizeSp;
        applyPanelFont();
    }

    /** Where the panels' drawer sits ({@code sessions.chat.panels.layout}). */
    public void applyPanelLayout(@NonNull String layout) {
        panelLayout = ChatPanels.Layout.of(layout);
        if (panelPlace != null) panelPlace.setLayout(panelLayout);
    }

    private ChatComposerBar.Layout composerLayout = ChatComposerBar.Layout.TRADITIONAL;

    /** Where the composer's buttons are ({@code sessions.chat.composer.layout}). */
    public void applyComposerLayout(@NonNull String layout) {
        composerLayout = ChatComposerBar.Layout.of(layout);
        arrangeComposer();
    }

    private void arrangeComposer() {
        if (composerBar != null) composerBar.setLayout(composerLayout);
        if (header != null) header.setShowsModel(composerLayout == ChatComposerBar.Layout.COMPACT);
    }

    private void applyPanelFont() {
        if (panels != null) {
            panels.setCodeFont(panelTypeface != null ? panelTypeface : terminalTypeface(), panelFontSizeSp);
        }
    }

    /** The font the terminal draws with now: {@code appearance.font}, or the font.ttf of the configuration. */
    @NonNull
    private Typeface terminalTypeface() {
        Typeface face = activity.getTerminalView() == null ? null : activity.getTerminalView().getTerminalTypeface();
        return face != null ? face : Typeface.MONOSPACE;
    }

    public void applyColors(@Nullable Integer accentColor,
                            @Nullable Integer userBubbleColor,
                            @Nullable Integer userTextColor) {
        this.configuredAccentColor = accentColor;
        this.configuredUserBubbleColor = userBubbleColor;
        this.configuredUserTextColor = userTextColor;
        applyColorsToViews();
    }

    private void applyColorsToViews() {
        Integer effectiveBubble = configuredUserBubbleColor != null ? configuredUserBubbleColor : configuredAccentColor;
        if (adapter != null) {
            adapter.setAccentColor(configuredAccentColor);
            adapter.setUserBubbleColors(effectiveBubble, configuredUserTextColor);
        }
        updateComposerMode();
    }

    @Nullable
    private Typeface resolveFont(@Nullable String spec) {
        if (spec == null || spec.trim().isEmpty()) return null;
        String s = spec.trim();
        String lower = s.toLowerCase();
        if ("sans".equals(lower) || "sans-serif".equals(lower) || "default".equals(lower)) {
            return Typeface.SANS_SERIF;
        }
        if ("serif".equals(lower)) return Typeface.SERIF;
        if ("mono".equals(lower) || "monospace".equals(lower)) return Typeface.MONOSPACE;
        if ("terminal".equals(lower)) {
            return terminalTypeface();
        }
        String path = s.startsWith("~/")
            ? "/data/data/dev.pschmitt.termux/files/home/" + s.substring(2) : s;
        File f = new File(path);
        if (f.isFile() && f.canRead()) {
            try { return Typeface.createFromFile(f); } catch (Exception ignored) { }
        }
        return null;
    }

    @Override
    public int background() {
        return ContextCompat.getColor(activity, R.color.ui_surface);
    }

    @Override
    public boolean isVisible() {
        return visible;
    }

    /** Whether the view is shown with the conversation of a pane of a host. */
    @Override
    public boolean shows(@Nullable String host, @NonNull String paneId) {
        ChatModels.Session current = activeSession;
        return visible && current != null && !paneId.isEmpty() && paneId.equals(current.paneId)
            && java.util.Objects.equals(host, current.host);
    }

    @Override
    public void toggle(@NonNull String url, @Nullable String token, @Nullable String activeWindowId) {
        if (visible) {
            hide();
        } else {
            show(url, token, activeWindowId);
        }
    }

    public void show(@NonNull String url, @Nullable String token, @Nullable String activeWindowId) {
        showOverlay(url, token);
        attachToWindow(activeWindowId);
    }

    private void showOverlay(@NonNull String url, @Nullable String token) {
        ensureViews();
        ensureClient(url, token);
        visible = true;
        if (panels != null) panels.setHostVisible(true);
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        updateMenuButtonVisibility();
        activity.onChatViewVisibilityChanged(true);
        focusComposer();
    }

    private static boolean isSameConversation(@Nullable ChatModels.Session a, @NonNull ChatModels.Session b) {
        return a != null && a.id.equals(b.id) && java.util.Objects.equals(a.host, b.host);
    }

    /**
     * Switch to the next or previous conversation of all connected hosts, in the order of the conversations list
     * (by host, without the shown host first, so that the order stays the same while cycling) and wrapping around.
     * A closed Chat View opens on the conversation next to the one it would have opened on.
     */
    @Override
    public void switchConversation(@NonNull String url, @Nullable String token, @Nullable String activeWindowId,
                                   boolean forward) {
        boolean wasVisible = visible;
        showOverlay(url, token);
        if (wasVisible && !knownConversations.isEmpty()) {
            // Switch from the conversations the view already knows, refresh the list in the background.
            switchWithin(knownConversations, activeSession, forward, true);
            ChatClient.discoverAllSessions(url, token, false, new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    recordConnectedHosts(result);
                }

                @Override
                public void onError(@NonNull String message) {
                }
            });
            return;
        }
        if (!wasVisible) {
            stopStream();
            setStatus("Connecting…");
        }
        ChatClient.discoverAllSessions(url, token, false, new ChatClient.Callback<ChatClient.DiscoveryResult>() {
            @Override
            public void onSuccess(ChatClient.DiscoveryResult result) {
                recordConnectedHosts(result);
                List<ChatModels.Session> sessions = knownConversations;
                if (sessions.isEmpty()) {
                    springBack();
                    if (!wasVisible) attachToWindow(activeWindowId);
                    return;
                }
                ChatModels.Session current = wasVisible ? activeSession : pickSessionForWindow(sessions, activeWindowId);
                switchWithin(sessions, current, forward, wasVisible);
            }

            @Override
            public void onError(@NonNull String message) {
                springBack();
                if (!wasVisible) attachToWindow(activeWindowId);
            }
        });
    }

    private void switchWithin(@NonNull List<ChatModels.Session> sessions, @Nullable ChatModels.Session current,
                              boolean forward, boolean animate) {
        int index = -1;
        for (int i = 0; i < sessions.size(); i++) {
            if (isSameConversation(current, sessions.get(i))) {
                index = i;
                break;
            }
        }
        int count = sessions.size();
        int target = index < 0 ? (forward ? 0 : count - 1) : (index + (forward ? 1 : count - 1)) % count;
        if (animate && target == index) {
            springBack();
            return;
        }
        ChatModels.Session next = sessions.get(target);
        if (!animate || recyclerView == null) {
            loadSession(next);
            return;
        }
        // The next conversation comes in from the side it lies on: the list slides out the other way.
        View list = recyclerView;
        int width = Math.max(list.getWidth(), dp(200));
        list.animate().cancel();
        list.animate().translationX(forward ? -width : width).alpha(0f).setDuration(110)
            .setInterpolator(new android.view.animation.AccelerateInterpolator())
            .withEndAction(() -> {
                stopStream();
                loadSession(next);
                list.setTranslationX(forward ? width * 0.35f : -width * 0.35f);
                list.animate().translationX(0f).alpha(1f).setDuration(200)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
            }).start();
    }

    /** Return the message list to its place after a swipe that switches nothing. */
    private void springBack() {
        if (recyclerView == null) return;
        recyclerView.animate().cancel();
        recyclerView.animate().translationX(0f).alpha(1f).setDuration(180)
            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    @Override
    public void showForSession(@NonNull String url, @Nullable String token,
                               @Nullable String sessionId, @Nullable String activeWindowId) {
        ensureViews();
        ensureClient(url, token);
        visible = true;
        if (panels != null) panels.setHostVisible(true);
        if (overlay != null) overlay.setVisibility(View.VISIBLE);
        updateMenuButtonVisibility();
        activity.onChatViewVisibilityChanged(true);
        focusComposer();
        if (sessionId == null || sessionId.isEmpty() || client == null) {
            attachToWindow(activeWindowId);
            return;
        }
        stopStream();
        setStatus("Connecting…");
        ChatClient.discoverAllSessions(url, token, false, new ChatClient.Callback<ChatClient.DiscoveryResult>() {
            @Override
            public void onSuccess(ChatClient.DiscoveryResult result) {
                recordConnectedHosts(result);
                for (ChatModels.Session s : result.sessions) {
                    if (sessionId.equals(s.id)) {
                        loadSession(s);
                        return;
                    }
                }
                attachToWindow(activeWindowId);
            }

            @Override
            public void onError(@NonNull String message) {
                attachToWindow(activeWindowId);
            }
        });
    }

    private void updateMenuButtonVisibility() {
        if (header == null) return;
        boolean hasLeftSidebar = !TermuxPropertyConstants.SIDEBAR_OFF.equals(activity.getSidebarMode(false));
        header.setMenuVisible(hasLeftSidebar);
    }

    private void focusComposer() {
        if (composerInput == null) return;
        composerInput.post(() -> {
            if (!visible || composerInput == null) return;
            composerInput.requestFocus();
            composerInput.setSelection(composerInput.getText().length());
        });
    }

    public void hide() {
        hide(true);
    }

    /** Closes the completion list when one is open (the Back key closes it before it leaves the chat). */
    public boolean dismissCompletion() {
        return completion != null && completion.dismiss();
    }

    /**
     * The Back button or gesture: closes an open panel's sheet or completion list, else does what the setting says
     * (TermuxPropertyConstants.KEY_CHAT_BACK_BUTTON).
     */
    @Override
    public void back(@NonNull String action) {
        if (panels != null && panels.hideSheet()) return;
        if (dismissCompletion() || closeSearch()) return;
        if (TermuxPropertyConstants.CHAT_BACK_LEAVE.equals(action)) {
            leaveApp();
        } else if (TermuxPropertyConstants.CHAT_BACK_TERMINAL.equals(action) || configuredUrl == null) {
            hide();
        } else {
            openConversationsSheet(null, true);
        }
    }

    /** Leaves the app; the chat is still open when the user comes back. */
    private void leaveApp() {
        activity.moveTaskToBack(true);
    }

    @Override
    public void hideWithoutFocusing() {
        hide(false);
    }

    private void hide(boolean focusTmuxPane) {
        boolean wasVisible = visible;
        if (completion != null) completion.dismiss();
        transferDraftToTerminalIfEdited();
        if (focusTmuxPane && wasVisible && client != null && activeSession != null) {
            activity.switchToTermuxSessionForChat(
                activeSession.host, activeSession.windowId, activeSession.windowName);
            client.focusSession(activeSession.id, new ChatClient.Callback<Void>() {
                @Override public void onSuccess(Void result) { }
                @Override public void onError(@NonNull String message) { }
            });
        }
        visible = false;
        dismissBackgroundList();
        leaveConversation();
        stopStream();
        if (panels != null) panels.setHostVisible(false);
        if (overlay != null) overlay.setVisibility(View.GONE);
        if (wasVisible) activity.onChatViewVisibilityChanged(false);
    }

    private void saveCurrentDraft() {
        if (activeSession == null || composerInput == null) return;
        String text = composerInput.getText().toString();
        if (text.trim().isEmpty()) {
            sessionDrafts.remove(activeSession.id);
        } else {
            sessionDrafts.put(activeSession.id, text);
        }
    }

    private void transferDraftToTerminalIfEdited() {
        if (client == null || activeSession == null || composerInput == null) return;
        String draft = toAgentSyntax(draftText(composerInput.getText().toString()));
        String sid = activeSession.id;
        String fromTerm = terminalDrafts.get(sid);
        List<ChatPromptFile> localFiles = new ArrayList<>(stagedAttachments);
        if (draft.isEmpty() && localFiles.isEmpty()) {
            sessionDrafts.remove(sid);
            return;
        }
        if (localFiles.isEmpty() && draft.equals(fromTerm)) {
            setComposerTextProgrammatically("");
            sessionDrafts.remove(sid);
            updateComposerMode();
            return;
        }
        boolean clearFirst = fromTerm != null && !fromTerm.isEmpty();
        // The pane's draft the user saw here and edited: the daemon may clear it although
        // part of it was typed in the terminal.
        String replaces = clearFirst ? fromTerm : null;
        setComposerTextProgrammatically("");
        stagedAttachments.clear();
        refreshStagedAttachments();
        sessionDrafts.remove(sid);
        if (!draft.isEmpty()) terminalDrafts.put(sid, draft);
        updateComposerMode();
        if (!localFiles.isEmpty()) {
            uploadAndSend(sid, draft, localFiles, clearFirst, replaces, null);
        } else if (sessionSocket != null && sessionSocket.isOpen()) {
            sessionSocket.sendDraft(draft, clearFirst, replaces);
        } else {
            client.sendMessage(sid, draft, Collections.emptyList(), false, clearFirst, replaces, null, new ChatClient.Callback<Void>() {
                @Override
                public void onSuccess(Void result) { }
                @Override
                public void onError(@NonNull String message) { }
            });
        }
    }

    /**
     * The composer's text as a draft for the agent's input line: without the blanks in front and the line breaks
     * behind it, but with the spaces the user typed last. Empty when nothing but blanks was typed.
     */
    @NonNull
    static String draftText(@NonNull String composerText) {
        if (composerText.trim().isEmpty()) return "";
        int start = 0;
        while (start < composerText.length() && Character.isWhitespace(composerText.charAt(start))) start++;
        int end = composerText.length();
        while (end > start && (composerText.charAt(end - 1) == '\n' || composerText.charAt(end - 1) == '\r')) end--;
        return composerText.substring(start, end);
    }

    /** The prompt as the agent in the pane wants it: Codex's skills are {@code $name} where the field shows {@code /name}. */
    @NonNull
    private String toAgentSyntax(@NonNull String text) {
        return completion != null ? completion.toAgent(text) : text;
    }

    /** What the pane shows, as the field shows it. */
    @NonNull
    private String fromAgentSyntax(@NonNull String text) {
        return completion != null ? completion.fromAgent(text) : text;
    }

    /** Puts a conversation's draft (null: none) in the composer; the same text is left alone, with its cursor. */
    private void showDraft(@Nullable String draft) {
        if (composerInput == null) return;
        String text = draft != null ? fromAgentSyntax(draft) : "";
        if (!text.equals(composerInput.getText().toString())) setComposerTextProgrammatically(text);
    }

    /**
     * Whether a change of the pane's input line may replace the composer's text: only when the user has not
     * written something else here, that is when it is blank or still what the pane showed {@code before}.
     */
    static boolean takesPaneDraft(@NonNull String composerText, @NonNull String before) {
        String text = composerText.trim();
        return text.isEmpty() || text.equals(before.trim());
    }

    private void setComposerTextProgrammatically(@NonNull String text) {
        if (composerInput == null) return;
        if (completion != null) completion.dismiss();
        suppressDraftSync = true;
        composerInput.setText(text);
        if (!text.isEmpty()) {
            composerInput.setSelection(text.length());
        }
        suppressDraftSync = false;
    }

    /** A host's Chat View socket appeared (an ssh session connected): show its agents if nothing is shown yet. */
    @Override
    public void onHostConnected() {
        if (!visible) return;
        if (activeSession == null) attachToWindow(null);
        else if (fallbackPick) repickAfterFallback();
    }

    /** The current terminal session's tmux plugin reported its host and pane: pick again after a fallback. */
    @Override
    public void onCurrentPaneContextKnown() {
        if (visible && fallbackPick && !fallbackHadContext) repickAfterFallback();
    }

    /**
     * Pick again for the current terminal session and switch only if a conversation now matches it, so the
     * fallback keeps streaming meanwhile.
     */
    private void repickAfterFallback() {
        if (configuredUrl == null) return;
        fallbackHadContext = activity.getCurrentTmuxPaneContext() != null;
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    recordConnectedHosts(result);
                    if (!fallbackPick || !visible) return;
                    ChatModels.Session matched = pickSessionForWindow(result.sessions, null);
                    if (matched == null) return;
                    if (activeSession != null && matched.id.equals(activeSession.id)) {
                        fallbackPick = false;
                        return;
                    }
                    stopStream();
                    loadSession(matched);
                }

                @Override
                public void onError(@NonNull String message) {
                }
            });
    }

    /**
     * The user picked tmux window {@code windowId} (sidebar, switcher, palette): show its conversation, on the
     * host of the terminal session; a window without one leaves the shown conversation.
     */
    @Override
    public void onWindowSelected(@NonNull String windowId) {
        if (!visible || client == null || configuredUrl == null) return;
        String[] context = activity.getCurrentTmuxPaneContext();
        String host = context != null ? context[0] : activeSession != null ? activeSession.host : null;
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    if (!visible) return;
                    recordConnectedHosts(result);
                    ChatModels.Session next = ChatSessionResolver.pickForWindow(result.sessions, windowId, host, null);
                    if (next == null || isSameConversation(activeSession, next)) return;
                    loadSession(next);
                }

                @Override
                public void onError(@NonNull String message) {
                }
            });
    }

    /** The conversation the view is on, also while it is hidden. */
    @Nullable
    @Override
    public ChatModels.Session shownSession() {
        return activeSession;
    }

    /** Show a conversation picked in a sidebar. */
    @Override
    public void openConversation(@NonNull ChatModels.Session session) {
        if (!visible) return;
        loadSession(session);
    }

    /** The sheet that starts a conversation. */
    @Override
    public void newConversation() {
        dropShare();
        if (visible) openNewSessionSheet(knownConversations);
    }

    @Override
    public void onWindowChanged(@Nullable String activeWindowId) {
        if (!visible || client == null) return;
        attachToWindow(activeWindowId);
    }

    public void onFilePicked(@NonNull Uri uri) {
        ContentResolver cr = activity.getContentResolver();
        String picked = cr.getType(uri);
        String mime = picked == null || picked.isEmpty() ? "application/octet-stream" : picked;
        String filename = queryFilename(cr, uri);
        ParcelFileDescriptor fd;
        try {
            // Opened here, while the picker's read permission is certain to be held
            fd = cr.openFileDescriptor(uri, "r");
        } catch (Exception e) {
            fd = null;
        }
        if (fd == null) {
            Toast.makeText(activity, "Failed to read file", Toast.LENGTH_SHORT).show();
            return;
        }
        stageFile(fd, mime, filename);
    }

    /** Reads the file off the UI thread and stages it for the next prompt. */
    private void stageFile(@NonNull ParcelFileDescriptor opened, @NonNull String mime, @Nullable String filename) {
        // A camera photo is megabytes: read and shrink it off the UI thread
        new Thread(() -> {
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(opened);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                ChatUploadImage up = ChatUploadImage.forUpload(out.toByteArray(), mime,
                    filename == null ? "file" : filename, activity.isChatUploadsStripLocation());
                Bitmap thumb = up.mimeType.startsWith("image/") ? ChatClient.decodeDownsampled(up.bytes, 256) : null;
                ChatPromptFile item = new ChatPromptFile(up.bytes, up.mimeType, up.filename, thumb);
                activity.runOnUiThread(() -> {
                    stagedAttachments.add(item);
                    refreshStagedAttachments();
                    updateComposerMode();
                });
            } catch (Exception e) {
                activity.runOnUiThread(() ->
                    Toast.makeText(activity, "Failed to read file", Toast.LENGTH_SHORT).show());
            }
        }, "chat-pick-file").start();
    }

    /**
     * Images pasted into the composer or inserted by the keyboard become staged attachments, like picked photos.
     * The descriptor is opened here, while the keyboard's read permission is certain to be held; the copy and the
     * thumbnail decode run on a worker thread and the attachment appears when they are done.
     */
    private void stagePastedImages(@NonNull List<ChatComposerBar.PastedImage> images) {
        ContentResolver cr = activity.getContentResolver();
        List<ParcelFileDescriptor> fds = new ArrayList<>();
        List<String> mimes = new ArrayList<>();
        for (ChatComposerBar.PastedImage image : images) {
            try {
                ParcelFileDescriptor fd = cr.openFileDescriptor(image.uri, "r");
                if (fd == null) continue;
                fds.add(fd);
                mimes.add(image.mimeType.endsWith("/*") ? "image/png" : image.mimeType);
            } catch (Exception e) {
                Toast.makeText(activity, "Failed to read image", Toast.LENGTH_SHORT).show();
            }
        }
        if (fds.isEmpty()) return;
        new Thread(() -> {
            for (int i = 0; i < fds.size(); i++) {
                String mime = mimes.get(i);
                try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fds.get(i));
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    String ext = mime.substring(mime.indexOf('/') + 1);
                    ChatUploadImage up = ChatUploadImage.forUpload(out.toByteArray(), mime, "pasted-image-"
                        + System.currentTimeMillis() + "-" + i + "." + (ext.isEmpty() ? "png" : ext),
                        activity.isChatUploadsStripLocation());
                    Bitmap thumb = ChatClient.decodeDownsampled(up.bytes, 256);
                    ChatPromptFile item = new ChatPromptFile(up.bytes, up.mimeType, up.filename, thumb);
                    activity.runOnUiThread(() -> {
                        stagedAttachments.add(item);
                        refreshStagedAttachments();
                        updateComposerMode();
                    });
                } catch (Exception e) {
                    activity.runOnUiThread(() ->
                        Toast.makeText(activity, "Failed to read image", Toast.LENGTH_SHORT).show());
                }
            }
        }, "chat-paste-image").start();
    }

    /** Quotes {@code text} in the composer, after what is there, and opens the keyboard for the reply. */
    private void quote(@NonNull String text) {
        if (composerInput == null) return;
        editComposer(ChatQuote.into(composerInput.getText().toString(), text));
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(composerInput, InputMethodManager.SHOW_IMPLICIT);
    }

    /** A branch is being opened: a second tap would open a second one. */
    private boolean branching;

    /** Opens a conversation that has everything before the prompt, and puts the prompt in its composer to change. */
    private void editInNewChat(@NonNull String itemId, @NonNull String text) {
        ChatModels.Session from = activeSession;
        if (from == null || client == null || branching) return;
        branching = true;
        setStatus("Opening a new chat from here…");
        getClientFor(from.endpointUrl).branchSession(from.id, itemId, new ChatClient.Callback<ChatModels.Session>() {
            @Override
            public void onSuccess(ChatModels.Session opened) {
                branching = false;
                setStatus(null);
                // Another conversation was opened meanwhile: the new one is in the list
                if (activeSession == null || !activeSession.id.equals(from.id)) return;
                loadSession(opened.withEndpoint(from.host, from.endpointUrl));
                editComposer(text);
                Toast.makeText(activity, "The first chat stays. Files are not changed back.", Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(@NonNull String message) {
                branching = false;
                setStatus(null);
                Toast.makeText(activity, "Not possible: " + message, Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Another text in the composer, as if it was typed (it is the conversation's draft from here on). */
    private void editComposer(@NonNull String text) {
        if (composerInput == null) return;
        composerInput.setText(text);
        composerInput.requestFocus();
        composerInput.setSelection(composerInput.getText().length());
        updateComposerMode();
    }

    // ---- search in the conversation

    @Nullable private ChatSearchBar searchBar;
    @Nullable private java.util.regex.Pattern searchPattern;
    /** The messages with a match, oldest first, and the one the search stands on. */
    private List<String> searchHits = java.util.Collections.emptyList();
    @Nullable private String searchAt;
    /** A step to an older match waits for earlier messages. */
    private boolean searchOlder;

    private void openSearch() {
        if (searchBar == null || activeSession == null) return;
        searchBar.open();
    }

    /** Closes the search; false when none was open. */
    private boolean closeSearch() {
        if (searchBar == null || !searchBar.isOpen()) return false;
        searchBar.close();
        search("");
        if (composerInput != null) composerInput.requestFocus();
        return true;
    }

    /** Looks for another text, from the newest match on. */
    private void search(@NonNull String query) {
        searchPattern = ChatSearch.pattern(query);
        searchAt = null;
        searchOlder = false;
        findMatches();
        if (searchPattern == null) {
            showSearch();
        } else if (searchHits.isEmpty()) {
            searchEarlier();
        } else {
            goToMatch(searchHits.size() - 1);
        }
    }

    private void findMatches() {
        ChatHistory history = activeSession != null ? histories.get(activeSession.id) : null;
        searchHits = history == null || searchPattern == null ? java.util.Collections.emptyList()
            : ChatSearch.matches(history.items(), searchPattern);
    }

    private void searchStep(int step) {
        if (searchPattern == null) return;
        findMatches();
        int at = searchAt == null ? searchHits.size() : searchHits.indexOf(searchAt);
        int next = at + step;
        if (next >= 0 && next < searchHits.size()) goToMatch(next);
        else if (next < 0) searchEarlier();
        else showSearch();
    }

    /** Loads earlier messages until one has a match, or the conversation begins. */
    private void searchEarlier() {
        ChatHistory history = activeSession != null ? histories.get(activeSession.id) : null;
        searchOlder = history != null && history.hasOlder();
        olderFailed = false;
        if (searchOlder) loadOlder();
        showSearch();
    }

    /** Earlier messages came ({@code ok}) or could not be loaded while a search waited for them. */
    private void onSearchedEarlier(boolean ok) {
        if (!searchOlder) return;
        searchOlder = false;
        if (searchPattern == null || searchBar == null || !searchBar.isOpen()) return;
        findMatches();
        int at = searchAt == null ? searchHits.size() : searchHits.indexOf(searchAt);
        if (at > 0) goToMatch(at - 1);
        else if (ok) searchEarlier();
        else showSearch();
    }

    private void goToMatch(int index) {
        searchAt = searchHits.get(index);
        showSearch();
        if (adapter == null || layoutManager == null || recyclerView == null) return;
        int position = adapter.positionOfRow(searchAt);
        if (position < 0) return;
        recyclerView.stopScroll();
        if (reading != null) reading.hold();
        layoutManager.scrollToPositionWithOffset(position, dp(8));
        java.util.regex.Pattern pattern = searchPattern;
        // Once the row is laid out: a match far down in a long answer comes into view
        recyclerView.post(() -> {
            if (layoutManager == null || recyclerView == null) return;
            View row = layoutManager.findViewByPosition(position);
            if (row == null) return;
            int y = row.getTop() + ChatSearch.offsetIn(row, pattern);
            if (y > recyclerView.getHeight() / 3) recyclerView.scrollBy(0, y - recyclerView.getHeight() / 4);
            updateScrollToBottomButton();
        });
    }

    private void showSearch() {
        if (adapter != null) adapter.setSearch(searchPattern, searchAt);
        if (searchBar == null) return;
        ChatHistory history = activeSession != null ? histories.get(activeSession.id) : null;
        boolean more = history != null && history.hasOlder();
        int at = searchAt == null ? -1 : searchHits.indexOf(searchAt);
        String text;
        if (searchPattern == null) text = "";
        else if (searchOlder) text = "Searching…";
        else if (searchHits.isEmpty()) text = olderFailed ? "Offline" : "None";
        else text = (at + 1) + " of " + searchHits.size() + (more ? "+" : "");
        searchBar.setCount(text, searchPattern != null && !searchOlder && (at > 0 || more),
            at >= 0 && at < searchHits.size() - 1);
    }

    // ---- what other apps share

    /** Shared content that waits for its conversation; nothing of it is sent before you send it. */
    @Nullable private ChatShare pendingShare;
    private final List<ParcelFileDescriptor> pendingShareFiles = new ArrayList<>();
    private final List<String[]> pendingShareTypes = new ArrayList<>();
    private boolean choosingForShare;
    /** The share opened the Chat View, which shows no conversation yet. */
    private boolean shareFoundHidden;

    /** Another app shared something: into the conversation of the picked shortcut, else into the one you choose. */
    @Override
    public void receiveShare(@NonNull ChatShare share, @NonNull String url, @Nullable String token) {
        dropShare();
        ContentResolver cr = activity.getContentResolver();
        for (Uri uri : share.files) {
            try {
                // Opened now, while the read permission of the share is certain to be held
                ParcelFileDescriptor fd = cr.openFileDescriptor(uri, "r");
                if (fd == null) continue;
                pendingShareFiles.add(fd);
                String type = cr.getType(uri);
                pendingShareTypes.add(new String[] {type == null || type.isEmpty() ? "application/octet-stream" : type,
                    queryFilename(cr, uri)});
            } catch (Exception e) {
                Toast.makeText(activity, "Failed to read a shared file", Toast.LENGTH_SHORT).show();
            }
        }
        if (share.text.isEmpty() && pendingShareFiles.isEmpty()) return;
        pendingShare = share;
        shareFoundHidden = !visible;
        if (!visible) showOverlay(url, token);
        if (share.shortcutId == null) {
            chooseForShare();
            return;
        }
        setStatus("Connecting…");
        ChatClient.discoverAllSessions(url, token, false, new ChatClient.Callback<ChatClient.DiscoveryResult>() {
            @Override
            public void onSuccess(ChatClient.DiscoveryResult result) {
                recordConnectedHosts(result);
                if (pendingShare != share) return;
                setStatus(null);
                ChatModels.Session target = ChatShortcuts.find(share.shortcutId, result.sessions);
                if (target != null) {
                    loadSession(target);
                    takeShare();
                } else {
                    chooseForShare();
                }
            }

            @Override
            public void onError(@NonNull String message) {
                if (pendingShare == share) chooseForShare();
            }
        });
    }

    private void chooseForShare() {
        Toast.makeText(activity, "Choose a conversation", Toast.LENGTH_SHORT).show();
        choosingForShare = true;
        openConversationsSheet();
        choosingForShare = false;
        if (conversationsSheet == null) return;
        // Closed without a choice: the shown conversation does not get it by accident later
        conversationsSheet.setOnCancelListener(d -> {
            dropShare();
            if (shareFoundHidden) attachToWindow(null);
        });
    }

    private void dropShare() {
        pendingShare = null;
        for (ParcelFileDescriptor fd : pendingShareFiles) {
            try {
                fd.close();
            } catch (java.io.IOException ignored) { }
        }
        pendingShareFiles.clear();
        pendingShareTypes.clear();
    }

    /** Puts what was shared into the composer of the conversation that was just opened for it. */
    private void takeShare() {
        ChatShare share = pendingShare;
        if (share == null || composerInput == null) return;
        pendingShare = null;
        if (!share.text.isEmpty()) editComposer(ChatShare.into(composerInput.getText().toString(), share.text));
        for (int i = 0; i < pendingShareFiles.size(); i++) {
            stageFile(pendingShareFiles.get(i), pendingShareTypes.get(i)[0], pendingShareTypes.get(i)[1]);
        }
        pendingShareFiles.clear();
        pendingShareTypes.clear();
    }

    /** The app icon's "New conversation": the sheet that starts one, once the hosts are known. */
    @Override
    public void showNewConversation(@NonNull String url, @Nullable String token) {
        if (!visible) show(url, token, null);
        ChatClient.discoverAllSessions(url, token, false, new ChatClient.Callback<ChatClient.DiscoveryResult>() {
            @Override
            public void onSuccess(ChatClient.DiscoveryResult result) {
                recordConnectedHosts(result);
                newConversation();
            }

            @Override
            public void onError(@NonNull String message) {
                newConversation();
            }
        });
    }

    public void onVoiceText(@NonNull String spoken) {
        if (composerInput == null || spoken.trim().isEmpty()) return;
        String current = composerInput.getText().toString();
        String next = current.isEmpty() ? spoken.trim() : current + " " + spoken.trim();
        composerInput.setText(next);
        composerInput.setSelection(next.length());
        updateComposerMode();
    }

    private static String queryFilename(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) return name.trim();
            }
        } catch (Exception ignored) { }
        String last = uri.getLastPathSegment();
        return (last != null && !last.isEmpty()) ? last : "attachment";
    }

    @Override
    public void destroy() {
        dropShare();
        ChatSessionHub.get().removeListener(hubListener);
        outbox.removeListener(outboxListener);
        destroyed = true;
        mainHandler.removeCallbacks(waitingCheck);
        stopStream();
        for (ChatClient c : clientsByUrl.values()) {
            c.shutdown();
        }
        clientsByUrl.clear();
        client = null;
        // What was on its way from here is taken over
        outbox.releaseAll(this);
    }

    private void ensureClient(String url, @Nullable String token) {
        boolean sameToken = (token == null && configuredToken == null)
            || (token != null && token.equals(configuredToken));
        if (client != null && url.equals(configuredUrl) && sameToken) {
            return;
        }
        stopStream();
        if (!sameToken) {
            for (ChatClient c : clientsByUrl.values()) {
                c.shutdown();
            }
            clientsByUrl.clear();
        }
        configuredUrl = url;
        configuredToken = token;
        client = getClientFor(url);
        if (adapter != null) adapter.setClient(client);
    }

    @NonNull
    private ChatClient getClientFor(@Nullable String endpointUrl) {
        String resolved = (endpointUrl == null || endpointUrl.trim().isEmpty())
            ? (configuredUrl != null ? configuredUrl : "http://127.0.0.1:7502")
            : endpointUrl.trim();
        ChatClient existing = clientsByUrl.get(resolved);
        if (existing != null) return existing;
        ChatClient created = new ChatClient(resolved, configuredToken);
        clientsByUrl.put(resolved, created);
        return created;
    }

    private void updateMultiHostFlag(@NonNull List<ChatModels.Session> sessions) {
        String firstHost = null;
        boolean multi = false;
        for (ChatModels.Session s : sessions) {
            if (s.host == null || s.host.isEmpty()) continue;
            if (firstHost == null) {
                firstHost = s.host;
            } else if (!firstHost.equals(s.host)) {
                multi = true;
                break;
            }
        }
        multipleHostsConnected = multi;
    }

    private void recordConnectedHosts(@NonNull ChatClient.DiscoveryResult result) {
        knownConversations = ChatConversationsSheet.sorted(result.sessions, null);
        lastConnectedHosts.clear();
        lastConnectedHosts.putAll(result.connectedHosts);
        multipleHostsConnected = lastConnectedHosts.size() > 1;
        if (!multipleHostsConnected) {
            updateMultiHostFlag(result.sessions);
        }
        refreshActivity(result.sessions);
        updateAsking();
        followPaneIfGone(result);
    }

    /**
     * The shown conversation is not in its host's list, but its pane has another session: the daemon replaced the
     * id (this daemon may not tell). Follow it. With no session in the pane nothing changes here: a load or a
     * stream that fails with 404 says the conversation is gone.
     */
    private void followPaneIfGone(@NonNull ChatClient.DiscoveryResult result) {
        ChatModels.Session active = activeSession;
        if (active == null || !visible) return;
        ChatModels.Session anew = ChatSessionResolver.reachedAnew(result.sessions, active);
        if (anew != null) {
            loadSession(anew);
            return;
        }
        if (active.host != null && !active.host.isEmpty() && !result.connectedHosts.containsKey(active.host)) return;
        if (ChatSessionResolver.contains(result.sessions, active)) return;
        ChatModels.Session next = ChatSessionResolver.findByPane(result.sessions, active);
        if (next != null) followTo(active, next);
        else followMove(active);
    }

    /** The move of the shown conversation is over: it goes on on the other host, with what was being written here. */
    private boolean followMove(@NonNull ChatModels.Session stale) {
        if (moving == null || !isSameConversation(activeSession, stale)) return false;
        ChatModels.Session there = arrivedOf(stale, moving, ChatSessionHub.get().liveSessions());
        if (there == null) return false;
        saveCurrentDraft();
        histories.remove(stale.id);
        String draft = sessionDrafts.get(stale.id);
        if (draft != null) sessionDrafts.putIfAbsent(there.id, draft);
        loadSession(there);
        return true;
    }

    /** Switches from {@code stale} to {@code next}, its replacement, and moves what is kept per id along. */
    private void followTo(@NonNull ChatModels.Session stale, @NonNull ChatModels.Session next) {
        if (replacementDepth >= 4) return;
        replacementDepth++;
        // What is typed in the composer moves along: a new agent gets its real id a moment after it started
        saveCurrentDraft();
        moveSessionState(stale.id, next.id);
        loadSession(next.endpointUrl == null ? next.withEndpoint(stale.host, stale.endpointUrl) : next);
        if (!stale.id.equals(next.id)) sessionDrafts.remove(stale.id);
    }

    /** Per-id state of a replaced session: the cached page goes, drafts and list entries follow the new id. */
    private void moveSessionState(@NonNull String oldId, @NonNull String newId) {
        histories.remove(oldId);
        outbox.moveSession(oldId, newId);
        unanswered.move(oldId, newId);
        if (taking != null && taking.sessionId.equals(oldId)) taking.sessionId = newId;
        List<ChatPromptFile> files = takenFiles.remove(oldId);
        if (files != null) takenFiles.computeIfAbsent(newId, k -> new ArrayList<>()).addAll(files);
        String draft = sessionDrafts.remove(oldId);
        if (draft != null && !sessionDrafts.containsKey(newId)) sessionDrafts.put(newId, draft);
        String terminal = terminalDrafts.remove(oldId);
        if (terminal != null && !terminalDrafts.containsKey(newId)) terminalDrafts.put(newId, terminal);
        List<ChatModels.Session> renamed = new ArrayList<>(knownConversations.size());
        boolean haveNew = false;
        for (ChatModels.Session s : knownConversations) if (s.id.equals(newId)) haveNew = true;
        for (ChatModels.Session s : knownConversations) {
            if (s.id.equals(oldId)) {
                if (!haveNew) renamed.add(s.withId(newId));
            } else {
                renamed.add(s);
            }
        }
        knownConversations = renamed;
    }

    /** The {@code session.replaced} event, or a 404 body naming the replacement: {@code oldId} is {@code newId}. */
    private void adoptReplacement(@NonNull String endpointUrl, @NonNull String oldId, @NonNull String newId) {
        ChatModels.Session active = activeSession;
        if (active == null || !active.id.equals(oldId) || !endpointUrl.equals(active.endpointUrl)) {
            moveSessionState(oldId, newId);
            return;
        }
        followTo(active, active.withId(newId));
    }

    /** The model and tasks of the shown conversation change on the event stream, not in its own websocket. */
    private void refreshActivity(@NonNull List<ChatModels.Session> sessions) {
        ChatModels.Session active = activeSession;
        if (active == null) return;
        for (ChatModels.Session s : sessions) {
            if (!s.id.equals(active.id)
                || !java.util.Objects.equals(s.endpointUrl, active.endpointUrl)) continue;
            bindMove(active);
            if (!java.util.Objects.equals(s.title, active.title) || s.pinned != active.pinned
                || s.renamed != active.renamed
                || !java.util.Objects.equals(s.windowIndex, active.windowIndex)
                || !java.util.Objects.equals(s.tmuxSessionName, active.tmuxSessionName)) {
                // Named or pinned, here or on another device
                activeSession = s.withId(s.id);
                updateHeader(activeSession, currentAgentState, activeSession.prompt);
                return;
            }
            if (java.util.Objects.equals(s.model, active.model) && s.tasks.equals(active.tasks)
                && s.artifacts.equals(active.artifacts) && s.panels.equals(active.panels)
                && java.util.Objects.equals(s.permissionMode, active.permissionMode)
                && java.util.Objects.equals(s.effort, active.effort)
                && java.util.Objects.equals(s.limitHit, active.limitHit)
                && java.util.Objects.equals(s.tokens, active.tokens)
                && java.util.Objects.equals(s.hooks, active.hooks)) return;
            active.model = s.model;
            active.effort = s.effort;
            active.agentName = s.agentName;
            active.queueSize = s.queueSize;
            active.limitHit = s.limitHit;
            active.tokens = s.tokens;
            active.permissionMode = s.permissionMode;
            active.hooks = s.hooks;
            active.tasks = s.tasks;
            active.artifacts = s.artifacts;
            active.panels = s.panels;
            bindActivity(active);
            return;
        }
    }

    private void attachToWindow(@Nullable String windowId) {
        if (configuredUrl == null) return;
        stopStream();
        setStatus("Connecting…");
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    recordConnectedHosts(result);
                    List<ChatModels.Session> sessions = result.sessions;
                    if (sessions.isEmpty()) {
                        activity.recoverStaleChatHosts();
                        List<String> connecting = activity.getConnectingChatHosts();
                        showReconnect(connecting.isEmpty());
                        setStatus(connecting.isEmpty() ? "No active coding agent found"
                            : "Connecting to " + TextUtils.join(", ", connecting) + "…");
                        if (adapter != null) adapter.submitList(new ArrayList<>());
                        return;
                    }
                    ChatModels.Session matched = pickSessionForWindow(sessions, windowId);
                    loadSession(matched != null ? matched : sessions.get(0));
                    fallbackPick = matched == null;
                    fallbackHadContext = activity.getCurrentTmuxPaneContext() != null;
                }

                @Override
                public void onError(@NonNull String err) {
                    // Hosts still connecting (sessions.bookmarks, a host chosen in the new-session sheet): wait
                    // for them, onHostConnected attaches again once a socket is there.
                    activity.recoverStaleChatHosts();
                    List<String> connecting = activity.getConnectingChatHosts();
                    showReconnect(connecting.isEmpty());
                    setStatus(connecting.isEmpty() ? "Cannot reach the chat daemon (" + err + ")"
                        : "Connecting to " + TextUtils.join(", ", connecting) + "…");
                }
            });
    }

    /** Whether two host names are the same host: equal, or equal up to the first dot (fnuc, fnuc.lan). */
    static boolean sameHost(@Nullable String a, @Nullable String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        return ChatSessionResolver.sameHost(a, b);
    }

    @Nullable
    private ChatModels.Session pickSessionForWindow(@NonNull List<ChatModels.Session> sessions,
                                                    @Nullable String windowId) {
        String activeTermTitle = null;
        for (ChatConversationsSheet.TermuxSessionEntry entry : activity.getChatTermuxSessions()) {
            if (entry.active) {
                activeTermTitle = entry.title.toLowerCase();
                break;
            }
        }
        // The host and active pane of the current terminal session, from its tmux plugin: window and pane ids
        // are per tmux server, so they only count on the same host.
        String[] context = activity.getCurrentTmuxPaneContext();
        ChatModels.Session best = null;
        int bestScore = -1;
        for (ChatModels.Session s : sessions) {
            int score = 0;
            boolean sameHost = context != null && sameHost(context[0], s.host);
            if (sameHost && context[1] != null && context[1].equals(s.paneId)) score += 20;
            if (sameHost) score += 8;
            if (windowId != null && !windowId.isEmpty() && windowId.equals(s.windowId)
                && (context == null || sameHost)) {
                score += 10;
            }
            if (activeTermTitle != null && s.host != null && !s.host.isEmpty()
                && activeTermTitle.contains(s.host.toLowerCase())) {
                score += 5;
            }
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return bestScore > 0 ? best : null;
    }

    /** Prompts sent per conversation whose user message has not come back from the transcript yet. */
    private final Map<String, List<String>> unconfirmedPrompts = new HashMap<>();

    /** Keeps the prompts until they have arrived, and sends those of conversations that are not shown. */
    private final ChatOutbox outbox;

    /** A prompt sent from here, or left from before, and what this view knows of it. */
    private static final class SendAttempt {
        final ChatOutbox.Prompt prompt;
        /** Its bubble, null when it shows none. */
        @Nullable String bubbleId;
        /** The daemon of its conversation: another may be shown by the time an upload is through. */
        @Nullable ChatClient client;
        /** How often it was tried without a connection. */
        int tries;
        /** It waits for the connection and goes out by itself. */
        boolean waiting;
        /** Its answer comes over HTTP, also when another conversation is shown by then. */
        boolean overHttp;

        SendAttempt(@NonNull ChatOutbox.Prompt prompt) {
            this.prompt = prompt;
        }

        @NonNull
        List<ChatPromptFile> files() {
            return prompt.files != null ? prompt.files : Collections.emptyList();
        }
    }

    /** What is still answered to this view then is the outbox's business. */
    private boolean destroyed;

    /** The prompts in {@link #outbox} that this view knows, by their id. */
    private final Map<String, SendAttempt> attempts = new HashMap<>();

    private final ChatOutbox.Listener outboxListener = new ChatOutbox.Listener() {
        @Override
        public void onPromptChanged(@NonNull ChatOutbox.Prompt prompt) {
            SendAttempt a = attempts.get(prompt.id);
            if (a == null) {
                restorePrompts();
                return;
            }
            unanswered.remove(prompt.id);
            // Its conversation goes on on another host, and is shown already
            if (a.bubbleId != null && adapter != null && !adapter.holds(a.bubbleId)) restorePrompts();
            showState(a);
            sendWaiting();
        }

        @Override
        public void onPromptSent(@NonNull ChatOutbox.Prompt prompt) {
            SendAttempt a = attempts.remove(prompt.id);
            if (a == null) return;
            unanswered.remove(prompt.id);
            keepFiles(a);
            a.waiting = false;
            if (a.bubbleId == null) return;
            failedSends.remove(a.bubbleId);
            if (adapter != null) adapter.setFailure(a.bubbleId, null);
        }
    };

    /** The line under the bubble of a prompt that has not arrived, as the outbox has it. */
    private void showState(@NonNull SendAttempt a) {
        ChatOutbox.Prompt p = a.prompt;
        a.waiting = p.state == ChatOutbox.State.WAITING;
        if (a.bubbleId == null || adapter == null) return;
        failedSends.put(a.bubbleId, a);
        boolean unsure = p.state == ChatOutbox.State.DISPATCHED || p.state == ChatOutbox.State.UNSURE;
        String reason = !p.reason.isEmpty() ? p.reason
            : unsure ? "The host has not answered yet" : "There is no connection to the host";
        adapter.setFailure(a.bubbleId, new ChatAdapter.SendFailure(reason, unsure, a.waiting));
    }

    /** Shows the prompts of the open conversation that were left from before the app was closed. */
    private void restorePrompts() {
        ChatModels.Session session = activeSession;
        if (session == null || adapter == null) return;
        boolean restored = false;
        for (ChatOutbox.Prompt p : outbox.of(getClientFor(session.endpointUrl).endpoint(), session.host, session.id)) {
            SendAttempt a = attempts.get(p.id);
            if (a != null && (a.bubbleId == null || adapter.holds(a.bubbleId))) continue;
            if (p.files == null) {
                outbox.withFiles(p, this::restorePrompts);
                // The ones after it stay behind it
                break;
            }
            if (a == null) {
                a = new SendAttempt(p);
                a.client = getClientFor(session.endpointUrl);
                attempts.put(p.id, a);
            }
            List<Bitmap> images = new ArrayList<>();
            for (ChatPromptFile f : p.files) if (f.isImage() && f.thumb != null) images.add(f.thumb);
            a.bubbleId = adapter.restoreOptimistic(p.shown, images, ChatPromptFile.withoutPicture(p.files), p.writtenAtMs);
            if (a.bubbleId == null) continue;
            sharpenOwnImages(a.bubbleId, p.files);
            showState(a);
            restored = true;
        }
        if (restored) sendWaiting();
    }

    /** It arrived, or the user took it back. */
    private void forgetAttempt(@Nullable SendAttempt a) {
        if (a == null) return;
        attempts.remove(a.prompt.id);
        outbox.remove(a.prompt);
        if (uploading == a) {
            uploading = null;
            if (composerBar != null) composerBar.setUpload(0, false, -1, 0);
        }
    }

    /** What the daemon says about a prompt it typed: the agent has it, or only its composer does. */
    private void onReported(@Nullable SendAttempt a, boolean taken) {
        if (a == null) return;
        if (taken) {
            keepFiles(a);
            forgetAttempt(a);
        } else {
            outbox.setFailed(a.prompt, ChatOutbox.NOT_RECORDED, true);
        }
    }

    /** The transcript has the prompt of the bubble {@code bubbleId}. */
    private void onRecorded(@NonNull String bubbleId) {
        queuedFiles.remove(bubbleId);
        for (SendAttempt a : new ArrayList<>(attempts.values())) {
            if (!bubbleId.equals(a.bubbleId)) continue;
            unanswered.remove(a.prompt.id);
            failedSends.remove(bubbleId);
            forgetAttempt(a);
        }
    }

    /**
     * The shown conversation is left. Nobody hears the answers to what went out over its socket any more: the outbox
     * asks for them, and sends what waits.
     */
    private void leaveConversation() {
        if (activeSession == null) return;
        for (SendAttempt a : unanswered.of(activeSession.id)) if (!a.overHttp) outbox.release(a.prompt);
        outbox.setShown(this, null, null, null);
    }

    /** The prompt being sent now, until it is delivered or fails. */
    @Nullable private SendAttempt lastSend;
    /** Prompts whose answer has not come: asked for when the conversation's stream is back. */
    private final ChatUnansweredSends<SendAttempt> unanswered =
        new ChatUnansweredSends<>(new ChatUnansweredSends.Host<SendAttempt>() {
            @Override
            public void onSent(@NonNull SendAttempt a, @NonNull ChatClient.SendOutcome outcome) {
                if (a == lastSend) {
                    onSendReport(outcome.delivered, outcome.queued, outcome.steered, outcome.verified);
                }
                onReported(a, outcome.delivered || outcome.queued || outcome.steered);
                if ((outcome.delivered || outcome.queued || outcome.steered) && a.bubbleId != null) {
                    failedSends.remove(a.bubbleId);
                    if (adapter != null) adapter.setFailure(a.bubbleId, null);
                }
            }

            @Override
            public void onRefused(@NonNull SendAttempt a, @NonNull ChatClient.SendOutcome outcome) {
                handleSendFailure(ChatSendTracking.errorText(outcome.code, outcome.message), "modal_open".equals(outcome.code), a);
                if (outcome.mayHaveArrived && a.bubbleId != null && adapter != null) {
                    outbox.setFailed(a.prompt, ChatNoticeCard.sentenceCase(outcome.message), true);
                    adapter.setFailure(a.bubbleId, new ChatAdapter.SendFailure(
                        ChatNoticeCard.sentenceCase(outcome.message), true));
                }
            }

            @Override
            public void onNeverCame(@NonNull SendAttempt a) {
                if (a.bubbleId == null || adapter == null) return;
                if (a == lastSend) clearPendingDelivery();
                if (outbox.isRemembered(a.prompt)) {
                    // Like one that never left the phone
                    outbox.setWaiting(a.prompt);
                } else {
                    outbox.setFailed(a.prompt, "The host does not know what became of it", true);
                }
                showState(a);
                sendWaiting();
            }

            @Override
            public void onUnknown(@NonNull SendAttempt a) {
                outbox.setFailed(a.prompt, "The connection broke off", true);
            }
        });

    /** Prompts that did not reach the agent, by their bubble's id: the failure line's menu sends them again. */
    private final Map<String, SendAttempt> failedSends = new HashMap<>();
    /** The prompt whose files are being uploaded, or that is about to be sent: those waiting stay behind it. */
    @Nullable private SendAttempt uploading;
    private final Runnable waitingCheck = this::sendWaiting;

    /**
     * Sends the oldest prompt that waits for the connection, if this conversation has one. Called when its stream
     * shows that the connection is back, and now and then while one waits (the stream may not notice the loss).
     */
    private void sendWaiting() {
        mainHandler.removeCallbacks(waitingCheck);
        if (!visible || client == null || activeSession == null || adapter == null || failedSends.isEmpty()) return;
        SendAttempt next = null;
        for (SendAttempt a : failedSends.values()) {
            if (!a.waiting || !a.prompt.sessionId.equals(activeSession.id)) continue;
            if (a.bubbleId != null && outbox.ageMs(a.prompt) > ChatSendTracking.WAIT_MAX_MS && a != uploading) {
                outbox.setFailed(a.prompt, ChatOutbox.AWAY_TOO_LONG, false);
                a.waiting = false;
                adapter.setFailure(a.bubbleId, new ChatAdapter.SendFailure(ChatOutbox.AWAY_TOO_LONG, false));
                continue;
            }
            if (next == null || a.prompt.writtenAtMs < next.prompt.writtenAtMs) next = a;
        }
        // They would be refused; bindMove comes here again
        if (moving != null) return;
        // Without a stream there is no connection to try; its next onReady comes here again
        if (next == null || sessionSocket == null || !sessionSocket.isOpen()) return;
        if (uploading != null || pendingDeliveryText != null || outbox.isBehindAnother(next.prompt)
            || !outbox.take(next.prompt, this)) {
            // One after the other, in the order they were written
            mainHandler.postDelayed(waitingCheck, ChatSendTracking.waitDelayMs(0));
            return;
        }
        next.client = client;
        uploadAndSend(next.prompt.sessionId, next.prompt.text, next.files(), next.prompt.clearFirst,
            next.prompt.replaces, next);
        // For the ones behind it; it does nothing when none waits
        mainHandler.removeCallbacks(waitingCheck);
        mainHandler.postDelayed(waitingCheck, ChatSendTracking.waitDelayMs(next.tries));
    }

    /** Shows {@code items} for {@code sessionId}, plus that conversation's prompts not in them yet. */
    private void showItems(@NonNull String sessionId, @NonNull ChatHistory history) {
        if (adapter == null) return;
        List<ChatModels.Item> items = history.items();
        int fresh = history.freshFrom();
        // The adapter keeps this conversation's own unconfirmed bubbles (with their images) across the reload
        if (reading != null) reading.onReload(sessionId, () -> adapter.submitList(items, fresh));
        else adapter.submitList(items, fresh);
        updateHistoryNote();
        if (currentLimit != null) updateModalBanner();
        List<String> pending = unconfirmedPrompts.get(sessionId);
        if (pending == null) return;
        for (String text : new ArrayList<>(pending)) {
            if (ChatSendTracking.confirmedIn(history.freshItems(), text)) pending.remove(text);
        }
        if (pending.isEmpty()) unconfirmedPrompts.remove(sessionId);
    }

    private void loadSession(@NonNull ChatModels.Session session) {
        showReconnect(false);
        fallbackPick = false;
        ChatClient targetClient = getClientFor(session.endpointUrl);
        client = targetClient;
        if (adapter != null) adapter.setClient(targetClient);
        currentModalLabel = null;
        currentDialog = null;
        answeredSignature = null;
        cancelAnswerGraceCheck();
        if (adapter != null) {
            adapter.setQuestionCard(null);
            adapter.useSummariesOf(session.id);
        }
        currentPaneError = null;
        dismissedPaneError = null;
        updateModalBanner();
        saveCurrentDraft();
        boolean sameConversation = isSameConversation(activeSession, session);
        if (!sameConversation) {
            ChatHistory left = activeSession != null ? histories.get(activeSession.id) : null;
            if (left != null) left.trim(KEPT_ITEMS);
            olderLoading = null;
            olderFailed = false;
            keptDraft = null;
            // Nothing of the conversation left behind may reach this one: its stream, its delivery check
            leaveConversation();
            stopStream();
            clearPendingDelivery();
        }
        activeSession = session;
        if (visible) outbox.setShown(this, targetClient.endpoint(), session.host, session.id);
        // The composer is this conversation's from here on: what is typed while its page loads stays
        if (!sameConversation) {
            showDraft(sessionDrafts.get(session.id));
            List<ChatPromptFile> taken = takenFiles.remove(session.id);
            if (taken != null) {
                stagedAttachments.addAll(taken);
                refreshStagedAttachments();
                updateComposerMode();
            }
            closeSearch();
        }
        long editedAtLoad = lastLocalEditAtMs;
        // Opening a conversation withdraws its notification.
        if (!sameConversation) activity.refreshDaemonNotifications();
        if (!sameConversation && completion != null) completion.onSessionChanged();
        // The state of a conversation just opened is the daemon's once its page (or its stream) has answered
        stateFresh = false;
        if (!sameConversation) {
            streamReloadedFor = null;
            // The rail and the "new items" count belong to the conversation that was shown
            disarmRail();
            navAtBottom = true;
            compacting = false;
            if (adapter != null) adapter.setCompacting(false);
        }
        updateHeader(session, session.state, session.prompt);
        ChatHistory cached = histories.get(session.id);
        if (adapter != null && (cached != null || !sameConversation)) {
            // Shown at once (or emptied, never the previous conversation's messages); the fresh page replaces it.
            showItems(session.id, cached != null ? cached : new ChatHistory());
        }
        restorePrompts();
        fetchNewest(targetClient, session.id, new ChatClient.Callback<ChatModels.MessagesPage>() {
            @Override
            public void onSuccess(ChatModels.MessagesPage page) {
                // A faster switch moved on to another conversation meanwhile.
                if (activeSession == null || !activeSession.id.equals(session.id)) return;
                replacementDepth = 0;
                stateFresh = true;
                prefetchNeighbours(session);
                ChatModels.Session resolved = page.session.withEndpoint(session.host, session.endpointUrl);
                activeSession = resolved;
                ChatShortcuts.opened(activity, resolved);
                updateHeader(resolved, resolved.state, resolved.prompt);
                if (adapter != null) {
                    showItems(session.id, historyOf(session.id));
                    if (recyclerView != null && adapter.getItemCount() > 0) {
                        recyclerView.post(ChatOverlayController.this::updateScrollToBottomButton);
                    }
                }
                if (page.pendingPrompt != null && !page.pendingPrompt.isEmpty()) {
                    terminalDrafts.put(page.session.id, page.pendingPrompt);
                } else {
                    terminalDrafts.remove(page.session.id);
                }
                terminalPendingAttachments.clear();
                terminalPendingAttachments.addAll(page.pendingAttachments);
                refreshStagedAttachments();
                if (composerChips != null) {
                    composerChips.setImages(ChatModels.ImageChip.imagesByMarker(page.pendingChips));
                }
                if (composerInput != null) {
                    String draft = sessionDrafts.get(page.session.id);
                    if (draft == null || draft.isEmpty()) {
                        draft = page.pendingPrompt;
                    }
                    if (lastLocalEditAtMs == editedAtLoad) showDraft(draft);
                    updateComposerMode();
                }
                lastByteOffset = page.byteOffset;
                reconnectAttempt = 0;
                startStream(page.session.id, lastByteOffset);
            }

            @Override
            public void onError(@NonNull String message) {
                if (activeSession == null || !activeSession.id.equals(session.id)) return;
                // No fresh state: a cached page stays (offline), a working row does not
                stateFresh = false;
                updateWorkingRow(session.state);
                setStatus("Load failed: " + message);
                // The socket may be a stale file: connect that host again
                activity.recoverStaleChatHosts();
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                if (activeSession == null || !activeSession.id.equals(session.id)) return;
                handleSessionGone(session, ChatSessionResolver.replacedBy(body));
            }
        });
    }

    /**
     * The daemon does not know the shown conversation (404). Never keep its cached messages: follow the
     * replacement it names, else the session now in the same pane, else show that it is gone.
     */
    private void handleSessionGone(@NonNull ChatModels.Session stale, @Nullable String replacedBy) {
        stopStream();
        if (followMove(stale)) return;
        histories.remove(stale.id);
        stateFresh = false;
        updateWorkingRow(null);
        if (replacedBy != null && !replacedBy.equals(stale.id) && replacementDepth < 4) {
            setStatus("Not found \u2014 reconnecting");
            ChatModels.Session known = null;
            for (ChatModels.Session s : knownConversations) {
                if (s.id.equals(replacedBy) && ChatSessionResolver.sameHost(s.host, stale.host)) known = s;
            }
            followTo(stale, known != null ? known : stale.withId(replacedBy));
            return;
        }
        if (adapter != null) adapter.submitList(new ArrayList<>());
        setStatus("Not found \u2014 reconnecting");
        if (configuredUrl == null) {
            setStatus("Session not found");
            return;
        }
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    if (activeSession == null || !activeSession.id.equals(stale.id)) return;
                    recordConnectedHosts(result);
                    if (activeSession == null || !activeSession.id.equals(stale.id)) return;
                    ChatModels.Session next = ChatSessionResolver.findByPane(result.sessions, stale);
                    if (next != null && replacementDepth < 4) {
                        followTo(stale, next);
                        return;
                    }
                    if (ChatSessionResolver.contains(result.sessions, stale)) {
                        // The list still has it (a daemon that lists what it cannot serve): try once more
                        setStatus("Session not found");
                        return;
                    }
                    switchToNeighbourOrEmpty(stale, result.sessions);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (activeSession == null || !activeSession.id.equals(stale.id)) return;
                    setStatus("Session not found");
                }
            });
    }

    /** The conversation vanished: the one next to it in the list, or the empty state. */
    private void switchToNeighbourOrEmpty(@NonNull ChatModels.Session stale,
                                          @NonNull List<ChatModels.Session> sessions) {
        List<ChatModels.Session> remaining = new ArrayList<>();
        int index = 0;
        for (ChatModels.Session s : knownConversations) {
            if (isSameConversation(stale, s)) {
                index = remaining.size();
            } else {
                remaining.add(s);
            }
        }
        if (remaining.isEmpty()) remaining.addAll(sessions);
        knownConversations = remaining;
        replacementDepth = 0;
        switchAwayFromClosed(remaining, index);
    }

    @NonNull
    private ChatHistory historyOf(@NonNull String sessionId) {
        ChatHistory history = histories.get(sessionId);
        if (history == null) {
            history = new ChatHistory();
            histories.put(sessionId, history);
        }
        return history;
    }

    /**
     * The newest page of a conversation, merged into what is loaded of it. After a long absence the two may not
     * meet: then one larger page fills the gap, and when that is not enough the older messages are let go (they
     * load again on scrolling up).
     */
    private void fetchNewest(@NonNull ChatClient from, @NonNull String sessionId,
                             @NonNull ChatClient.Callback<ChatModels.MessagesPage> then) {
        from.fetchMessages(sessionId, PAGE_ITEMS, PAGE_PROMPTS, new ChatClient.Callback<ChatModels.MessagesPage>() {
            @Override
            public void onSuccess(ChatModels.MessagesPage page) {
                ChatHistory history = historyOf(sessionId);
                if (history.mergeNewest(page.items, page.nextCursor)) {
                    then.onSuccess(page);
                    return;
                }
                from.fetchMessages(sessionId, GAP_ITEMS, 0, page.nextCursor, page.items.get(0).id,
                    new ChatClient.Callback<ChatModels.MessagesPage>() {
                        @Override
                        public void onSuccess(ChatModels.MessagesPage gap) {
                            List<ChatModels.Item> joined = ChatHistory.joined(gap.items, page.items);
                            if (!history.mergeNewest(joined, gap.nextCursor)) {
                                history.startOver(joined, gap.nextCursor);
                            }
                            then.onSuccess(page);
                        }

                        @Override
                        public void onError(@NonNull String message) {
                            history.startOver(page.items, page.nextCursor);
                            then.onSuccess(page);
                        }
                    });
            }

            @Override
            public void onError(@NonNull String message) {
                then.onError(message);
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                then.onNotFound(body, message);
            }
        });
    }

    /** Loads the page before the loaded messages when the list is close to its first one. */
    private void maybeLoadOlder() {
        ChatModels.Session session = activeSession;
        if (session == null || client == null || adapter == null || layoutManager == null || recyclerView == null
            || olderLoading != null || olderFailed || promptJumpPending || recyclerView.isLayoutRequested()) return;
        ChatHistory history = histories.get(session.id);
        String firstId = history != null ? history.firstId() : null;
        if (firstId == null || !history.hasOlder()) return;
        int first = layoutManager.findFirstVisibleItemPosition();
        if (first < 0 || first > OLDER_AHEAD_ROWS) return;
        loadOlder();
    }

    /** Loads the page before the loaded messages, unless one is on its way. */
    private void loadOlder() {
        ChatModels.Session session = activeSession;
        if (session == null || client == null || olderLoading != null) return;
        ChatHistory history = histories.get(session.id);
        String firstId = history != null ? history.firstId() : null;
        if (firstId == null || !history.hasOlder()) return;
        olderLoading = session.id;
        updateHistoryNote();
        client.fetchMessages(session.id, PAGE_ITEMS, PAGE_PROMPTS, history.cursor(), firstId,
            new ChatClient.Callback<ChatModels.MessagesPage>() {
                /** Whether this is still what the shown conversation waits for. */
                private boolean done() {
                    if (activeSession == null || !session.id.equals(activeSession.id)
                        || !session.id.equals(olderLoading)) return false;
                    olderLoading = null;
                    return true;
                }

                @Override
                public void onSuccess(ChatModels.MessagesPage page) {
                    if (!done()) return;
                    if (histories.get(session.id) == history
                        && history.addOlder(firstId, page.items, page.nextCursor)) showOlder(page.items);
                    updateHistoryNote();
                    onSearchedEarlier(true);
                }

                @Override
                public void onGone(@NonNull String message) {
                    if (!done()) return;
                    // Another transcript by now: what is loaded does not belong to it
                    histories.remove(session.id);
                    closeSearch();
                    loadSession(activeSession);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (!done()) return;
                    olderFailed = true;
                    updateHistoryNote();
                    onSearchedEarlier(false);
                }
            });
    }

    private void showOlder(@NonNull List<ChatModels.Item> older) {
        if (adapter == null || older.isEmpty()) return;
        int messages = adapter.messageCount();
        int added = 0;
        if (reading != null) added = reading.onOlder(() -> adapter.prepend(older));
        else adapter.prepend(older);
        // Positions and counts from before the change; older messages are not new ones
        if (stickyPromptPos >= 0) stickyPromptPos += added;
        if (!navAtBottom) messageBaseline += adapter.messageCount() - messages;
        if (recyclerView != null) recyclerView.post(this::updateScrollToBottomButton);
    }

    private void updateHistoryNote() {
        if (historyNote == null || recyclerView == null) return;
        ChatHistory history = activeSession != null ? histories.get(activeSession.id) : null;
        String text = null;
        if (history != null && !history.isEmpty()) {
            if (!history.hasOlder()) text = ChatHistoryNote.START;
            else text = olderFailed ? ChatHistoryNote.FAILED : ChatHistoryNote.LOADING;
        }
        historyNote.set(recyclerView, text);
    }

    /** Load the message pages of the conversations next to this one into the cache, for the next swipe. */
    private void prefetchNeighbours(@NonNull ChatModels.Session session) {
        List<ChatModels.Session> list = knownConversations;
        int count = list.size();
        if (count < 2) return;
        int index = -1;
        for (int i = 0; i < count; i++) if (isSameConversation(session, list.get(i))) index = i;
        if (index < 0) return;
        for (int step : new int[] {1, count - 1}) {
            ChatModels.Session neighbour = list.get((index + step) % count);
            if (neighbour.id.equals(session.id)) continue;
            getClientFor(neighbour.endpointUrl).fetchMessages(neighbour.id, PAGE_ITEMS, PAGE_PROMPTS,
                new ChatClient.Callback<ChatModels.MessagesPage>() {
                    @Override
                    public void onSuccess(ChatModels.MessagesPage page) {
                        ChatHistory history = historyOf(neighbour.id);
                        if (!history.mergeNewest(page.items, page.nextCursor)) {
                            history.startOver(page.items, page.nextCursor);
                        }
                    }

                    @Override
                    public void onError(@NonNull String message) {
                    }
                });
        }
    }

    private void startStream(String sessionId, long byteOffset) {
        stopStream();
        if (client == null) return;
        final String streamSession = sessionId;
        sessionSocket = client.connectSessionSocket(sessionId, byteOffset, new ChatClient.StreamListener() {
            @Override
            public void onOpen() {
                reconnectAttempt = 0;
                if (header != null) header.setStatus(null);
                askProtocol();
            }

            @Override
            public void onReady(long offset) {
                sendWaiting();
                for (SendAttempt a : unanswered.of(streamSession)) {
                    // The outbox asks already, and says what it hears
                    if (!outbox.take(a.prompt, ChatOverlayController.this)) unanswered.remove(a.prompt.id);
                }
                if (client != null) unanswered.ask(client, streamSession);
                if (offset >= 0) lastByteOffset = Math.max(lastByteOffset, offset);
            }

            @Override
            public void onItem(@NonNull ChatModels.Item item, long offset) {
                // A socket closed by a switch may still deliver: its items belong to another conversation
                if (activeSession == null || !streamSession.equals(activeSession.id)) return;
                if (offset >= 0) lastByteOffset = Math.max(lastByteOffset, offset);
                if (item.kind == ChatModels.Kind.USER || item.kind == ChatModels.Kind.SHELL) {
                    if (item.kind == ChatModels.Kind.USER) clearPendingDelivery();
                    List<String> pending = unconfirmedPrompts.get(streamSession);
                    if (pending != null) {
                        pending.remove(ChatSendTracking.firstMatch(pending, item));
                        if (pending.isEmpty()) unconfirmedPrompts.remove(streamSession);
                    }
                }
                historyOf(streamSession).upsert(item);
                if (adapter == null) return;
                if (reading != null) reading.onItem(item, () -> adapter.upsert(item));
                else adapter.upsert(item);
                // The conversation may tell of the limit now, or have moved on from it
                if (currentLimit != null) updateModalBanner();
                if (recyclerView != null) {
                    recyclerView.post(ChatOverlayController.this::updateScrollToBottomButton);
                }
            }

            @Override
            public void onQueueSize(int queueSize) {
                if (adapter != null) adapter.setQueueSize(queueSize);
            }

            @Override
            public void onTakeBack(@Nullable ChatTakeBack takeBack) {
                if (adapter == null || activeSession == null || !streamSession.equals(activeSession.id)) return;
                adapter.setTakeBack(takeBack);
            }

            @Override
            public void onQueue(@Nullable List<String> queue, boolean holds) {
                if (adapter == null || activeSession == null || !streamSession.equals(activeSession.id)) return;
                if (reading != null) reading.onQueue(() -> adapter.setQueue(queue, holds));
                else adapter.setQueue(queue, holds);
            }

            @Override
            public void onCompacting(boolean isCompacting) {
                compacting = isCompacting;
                if (adapter != null) adapter.setCompacting(isCompacting);
                if (header != null) header.setCompacting(isCompacting);
            }

            @Override
            public void onState(@Nullable String state, @Nullable String prompt, @Nullable String modal,
                                @Nullable String paneError, @Nullable ChatModels.ApprovalDialog dialog,
                                boolean queued, boolean canBackground) {
                // A working agent, or one that shows queued prompts, has the
                // prompt: it reaches the transcript when the turn ends
                if ("working".equals(state) || queued) {
                    clearPendingDelivery();
                }
                stateFresh = true;
                if (adapter != null) {
                    adapter.setQueued(queued);
                    adapter.setCanBackground(canBackground);
                }
                currentModalLabel = modal;
                currentDialog = dialog;
                updateQuestionCard();
                if (paneError == null || paneError.isEmpty()) {
                    currentPaneError = null;
                    dismissedPaneError = null;
                } else if (!paneError.equals(dismissedPaneError)) {
                    currentPaneError = paneError;
                }
                updateModalBanner();
                if (activeSession != null) updateHeader(activeSession, state, prompt);
            }

            /** The prompt that the next {@link #onSent} or {@link #onError} is about, when the daemon says so. */
            @Nullable private SendAttempt answered;

            @Override
            public void onAnswered(@NonNull String operationId) {
                answered = unanswered.remove(operationId);
            }

            @Override
            public void onError(@Nullable String code, @NonNull String message) {
                SendAttempt a = answered;
                answered = null;
                handleSendFailure(ChatSendTracking.errorText(code, message), "modal_open".equals(code), a);
            }

            @Override
            public void onSent(boolean delivered, boolean queued, boolean steered, boolean verified) {
                SendAttempt a = answered;
                answered = null;
                // Not the report on an earlier prompt for the one that is on its way now
                if (a == null || a == lastSend) onSendReport(delivered, queued, steered, verified);
                // Without an id it may be about a draft: the transcript settles the prompt then
                onReported(a, delivered || queued || steered);
            }

            @Override
            public void onDraft(@NonNull String text, @NonNull List<ChatModels.PendingAttachment> attachments,
                                @NonNull List<ChatModels.ImageChip> draftChips) {
                if (activeSession == null || !activeSession.id.equals(sessionId)) return;
                if (composerChips != null) {
                    composerChips.setImages(ChatModels.ImageChip.imagesByMarker(draftChips));
                }
                String before = terminalDrafts.get(sessionId);
                if (text.isEmpty()) {
                    terminalDrafts.remove(sessionId);
                } else {
                    terminalDrafts.put(sessionId, text);
                }
                terminalPendingAttachments.clear();
                terminalPendingAttachments.addAll(attachments);
                refreshStagedAttachments();
                if (!visible || composerInput == null) return;
                if (SystemClock.uptimeMillis() - lastLocalEditAtMs < 1500) return;
                // The agent puts the prompts there first, then the daemon takes them out
                if (taking != null && taking.sessionId.equals(sessionId)) return;
                String current = composerInput.getText().toString();
                String shown = fromAgentSyntax(text);
                if (keptDraft != null && text.isEmpty()) {
                    boolean kept = keptDraft.equals(current);
                    keptDraft = null;
                    if (kept) return;
                }
                if (shown.equals(current)) return;
                if (!takesPaneDraft(current, before == null ? "" : fromAgentSyntax(before))) return;
                setComposerTextProgrammatically(shown);
                updateComposerMode();
            }

            @Override
            public void onDisconnected(@NonNull String reason) {
                if (!visible) return;
                ChatModels.Session shown = activeSession;
                if (shown != null && shown.id.equals(sessionId) && ChatSessionResolver.isNotFoundReason(reason)
                    && !sessionId.equals(streamReloadedFor)) {
                    // The daemon does not know it: let the load say whether it was replaced
                    streamReloadedFor = sessionId;
                    setStatus("Not found \u2014 reconnecting");
                    loadSession(shown);
                    return;
                }
                // The pane's state is unknown until the stream is back
                if (adapter != null) adapter.setCanBackground(false);
                if (reconnectAttempt > 0) {
                    // Not just a hiccup: no row may go on counting "Thinking…"
                    stateFresh = false;
                    updateWorkingRow(null);
                }
                setStatus("Reconnecting…");
                scheduleReconnect(sessionId);
            }
        });
    }

    private void scheduleReconnect(String sessionId) {
        cancelReconnect();
        long delayMs = Math.min(4000L, 500L << Math.min(reconnectAttempt, 3));
        reconnectAttempt++;
        pendingReconnect = () -> {
            if (!visible || activeSession == null || !activeSession.id.equals(sessionId)) return;
            startStream(sessionId, lastByteOffset);
        };
        mainHandler.postDelayed(pendingReconnect, delayMs);
    }

    private void cancelReconnect() {
        if (pendingReconnect != null) {
            mainHandler.removeCallbacks(pendingReconnect);
            pendingReconnect = null;
        }
        clearPendingDelivery();
    }

    private void schedulePendingDelivery(@NonNull String sentText) {
        clearPendingDelivery();
        pendingDeliveryText = sentText;
        pendingDeliveryCheck = () -> {
            String unconfirmed = pendingDeliveryText;
            pendingDeliveryCheck = null;
            if (!visible || unconfirmed == null) return;
            // An agent that is still working queues the prompt: it reaches the transcript (and clears this) only
            // when the current turn ends, so that is no sign of a lost prompt.
            if ("working".equals(currentAgentState)) return;
            if (markFailed(unconfirmed, "The agent has not recorded it yet. It may still arrive.", true)) {
                pendingDeliveryText = null;
                return;
            }
            showWarningBanner(
                "Prompt may not have been received by the agent",
                true,
                unconfirmed,
                false
            );
        };
        // Only a fallback for a daemon that sends no report: the report (onSendReport) settles it, and an upload
        // with images can take longer than a few seconds before the send even starts
        mainHandler.postDelayed(pendingDeliveryCheck, PENDING_DELIVERY_FALLBACK_MS);
    }

    /** Without a report from the daemon, how long a prompt may take to show in the transcript. */
    private static final long PENDING_DELIVERY_FALLBACK_MS = 30_000L;
    /** After a report that the composer took the prompt but nothing confirmed it yet. */
    private static final long PENDING_DELIVERY_AFTER_SEND_MS = 15_000L;

    /**
     * The daemon's report on the send. Delivered, queued or steering: the agent has the prompt, no warning. Taken
     * by the composer but not yet confirmed: wait for the transcript a while longer from now.
     */
    private void onSendReport(boolean delivered, boolean queued, boolean steered, boolean verified) {
        if (pendingDeliveryText == null) return;
        if (delivered || queued || steered) {
            clearPendingDelivery();
            return;
        }
        if (pendingDeliveryCheck != null) {
            mainHandler.removeCallbacks(pendingDeliveryCheck);
            mainHandler.postDelayed(pendingDeliveryCheck, PENDING_DELIVERY_AFTER_SEND_MS);
        }
    }

    private void clearPendingDelivery() {
        if (pendingDeliveryCheck != null) {
            mainHandler.removeCallbacks(pendingDeliveryCheck);
            pendingDeliveryCheck = null;
        }
        pendingDeliveryText = null;
        if (currentModalLabel == null && warningBar != null) {
            warningBar.setVisibility(View.GONE);
        }
    }

    /** {@code attempt}: the prompt that failed, null when only the one being delivered can be meant. */
    private void handleSendFailure(@NonNull String message, boolean isModal, @Nullable SendAttempt attempt) {
        if (attempt != null && uploading == attempt) uploading = null;
        // It waited, and was edited, deleted or sent by hand during this try
        if (attempt != null && attempt.waiting && failedSends.get(attempt.bubbleId) != attempt) return;
        String failedText = attempt != null ? attempt.prompt.shown : pendingDeliveryText;
        if (attempt == null || attempt == lastSend) clearPendingDelivery();
        if (failedText != null) {
            for (List<String> pending : unconfirmedPrompts.values()) pending.remove(failedText.trim());
        }
        // By its bubble: a prompt of images only has no text to find it by
        if (!isModal && attempt != null && attempt.bubbleId != null && adapter != null) {
            attempt.waiting = ChatSendTracking.neverLeft(message)
                && outbox.ageMs(attempt.prompt) <= ChatSendTracking.WAIT_MAX_MS;
            String reason = ChatNoticeCard.sentenceCase(ChatSendTracking.reasonOf(message));
            boolean unsure = ChatSendTracking.mayHaveArrived(message);
            // One that may have arrived is still on its way, until the daemon is asked
            if (attempt.waiting) outbox.setWaiting(attempt.prompt);
            else if (!unsure) outbox.setFailed(attempt.prompt, reason, false);
            else if (!isShown(attempt)) outbox.release(attempt.prompt);
            failedSends.put(attempt.bubbleId, attempt);
            adapter.setFailure(attempt.bubbleId, new ChatAdapter.SendFailure(reason, unsure, attempt.waiting));
            if (attempt.waiting) {
                mainHandler.removeCallbacks(waitingCheck);
                mainHandler.postDelayed(waitingCheck, ChatSendTracking.waitDelayMs(attempt.tries++));
            }
            return;
        }
        // A prompt that did not go through: a small line under its bubble, not a card over the conversation. A
        // menu open in the terminal still gets the card, which offers to close it.
        if (!isModal && failedText != null && !failedText.isEmpty()
            && markFailed(failedText, ChatNoticeCard.sentenceCase(ChatSendTracking.reasonOf(message)),
                ChatSendTracking.mayHaveArrived(message))) {
            return;
        }
        if (isModal && attempt != null && attempt.bubbleId != null && adapter != null && composerInput != null
            && !composerInput.getText().toString().trim().isEmpty()) {
            // No room for it in the composer: it stays where it is
            String reason = ChatNoticeCard.sentenceCase(message);
            failedSends.put(attempt.bubbleId, attempt);
            outbox.setFailed(attempt.prompt, reason, false);
            adapter.setFailure(attempt.bubbleId, new ChatAdapter.SendFailure(reason, false));
            showWarningBanner(message, true, null, false);
            return;
        }
        SendAttempt back = attempt != null ? attempt : lastSend;
        if (back != null && back.prompt.shown.equals(failedText)) {
            // Its text goes back into the composer, and its files with it
            unanswered.remove(back.prompt.id);
            if (stagedAttachments.isEmpty() && outbox.holds(back.prompt)) {
                stagedAttachments.addAll(back.files());
                refreshStagedAttachments();
            }
            forgetAttempt(back);
            if (adapter != null && back.bubbleId != null) adapter.removeOptimistic(back.bubbleId);
        }
        if (adapter != null && failedText != null && !failedText.isEmpty()) {
            adapter.removeLastOptimistic(failedText);
        }
        if (composerInput != null && failedText != null && !failedText.isEmpty()
            && composerInput.getText().toString().trim().isEmpty()) {
            setComposerTextProgrammatically(fromAgentSyntax(failedText));
            updateComposerMode();
        }
        showWarningBanner(
            isModal ? message : "Failed to send: " + message,
            isModal,
            null,
            !isModal
        );
    }

    private boolean isShown(@NonNull SendAttempt a) {
        return visible && activeSession != null && activeSession.id.equals(a.prompt.sessionId);
    }

    /** A daemon can be replaced while the app runs: asked again with every connection. */
    private void askProtocol() {
        final ChatClient asked = client;
        if (asked == null) return;
        askAgents();
        asked.fetchHealth(new ChatClient.Callback<org.json.JSONObject>() {
            @Override
            public void onSuccess(org.json.JSONObject health) {
                protocol.onHealth(asked, health);
                if (asked == client) updateModalBanner();
            }

            @Override
            public void onError(@NonNull String message) {
                // The connection's own errors are shown already
            }
        });
    }

    private void updateModalBanner() {
        if (currentModalLabel != null && !currentModalLabel.isEmpty() && !modalBannerShown(currentModalLabel, currentDialog)) {
            // The card at the end of the conversation is the dialog; no banner for it
            if (warningBar != null && pendingDeliveryText == null && currentPaneError == null) {
                warningBar.setVisibility(View.GONE);
            }
        } else if (currentModalLabel != null && !currentModalLabel.isEmpty()) {
            showWarningBanner(
                "Menu open in terminal (" + currentModalLabel + ")",
                true,
                null,
                false
            );
        } else if (currentPaneError != null && !currentPaneError.isEmpty()) {
            showWarningBanner(
                currentPaneError,
                false,
                null,
                true
            );
        } else if (currentLimit != null && !currentLimit.equals(dismissedLimit) && noticeCard != null
            && (ChatLimit.needsUser(currentLimit) || adapter == null || !adapter.endsWithUsageLimit()
                || limitWay() != null)) {
            ChatModels.LimitHit limit = currentLimit;
            noticeCard.setFontSize(configuredFontSizeSp);
            noticeCard.show(ChatNoticeCard.Kind.WARNING, ChatLimit.title(limit, System.currentTimeMillis(),
                java.util.TimeZone.getDefault()), ChatLimit.body(limit, limitWay()), limitActions(),
                () -> dismissedLimit = limit);
        } else if (pendingDeliveryText == null && noticeCard != null && protocol.shows(client)) {
            final ChatClient newer = client;
            noticeCard.setFontSize(configuredFontSizeSp);
            noticeCard.show(ChatNoticeCard.Kind.INFO, ChatProtocol.TITLE, protocol.body(), new ArrayList<>(),
                () -> protocol.dismiss(newer));
        } else if (pendingDeliveryText == null && warningBar != null) {
            warningBar.setVisibility(View.GONE);
        }
    }

    private void showWarningBanner(@NonNull String message, boolean showEsc,
                                   @Nullable String restoreDraftText, boolean isError) {
        if (noticeCard == null) return;
        ChatNoticeCard.Kind kind = isError ? ChatNoticeCard.Kind.ERROR : ChatNoticeCard.Kind.WARNING;
        String title;
        String body;
        if (isError && message.startsWith("Failed to send: ")) {
            title = "Couldn't send";
            body = message.substring("Failed to send: ".length());
        } else if (isError && ChatNoticeCard.retryTitleAndBody(message) != null) {
            // The agent retries by itself: a warning, not an error
            kind = ChatNoticeCard.Kind.WARNING;
            String[] tb = ChatNoticeCard.retryTitleAndBody(message);
            title = tb[0];
            body = tb[1];
        } else if (isError) {
            String[] tb = ChatNoticeCard.titleAndBody(message, "Agent error");
            title = tb[0];
            body = tb[1];
        } else {
            // "Menu open in terminal (Model)": the label goes to the details
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.*?)\\s*\\((.*)\\)$").matcher(message);
            if (m.matches()) {
                title = m.group(1);
                body = m.group(2);
            } else {
                title = message;
                body = null;
            }
        }
        List<ChatNoticeCard.Action> buttons = new ArrayList<>();
        if (showEsc) {
            buttons.add(new ChatNoticeCard.Action("Send Esc", true, () -> {
                sendApproval("escape");
                currentModalLabel = null;
                noticeCard.hide();
            }));
        }
        if (restoreDraftText != null && !restoreDraftText.isEmpty()) {
            buttons.add(new ChatNoticeCard.Action("Restore draft", !showEsc, () -> {
                if (adapter != null) adapter.removeLastOptimistic(restoreDraftText);
                if (composerInput != null) {
                    setComposerTextProgrammatically(restoreDraftText);
                    updateComposerMode();
                }
                clearPendingDelivery();
                noticeCard.hide();
            }));
        }
        buttons.add(new ChatNoticeCard.Action("Open terminal", false, this::hide));
        noticeCard.setFontSize(configuredFontSizeSp);
        noticeCard.show(kind, title, body, buttons, () -> {
            if (currentPaneError != null) {
                dismissedPaneError = currentPaneError;
                currentPaneError = null;
            }
        });
    }

    private void stopStream() {
        cancelReconnect();
        if (adapter != null) adapter.setCanBackground(false);
        if (sessionSocket != null) {
            sessionSocket.close();
            sessionSocket = null;
        }
    }

    /** Whether the list goes on to what arrives at its end. */
    private boolean followsEnd() {
        return reading == null || reading.follows();
    }

    private void updateScrollToBottomButton() {
        if (recyclerView == null || adapter == null || layoutManager == null) return;
        if (reading != null) reading.update();
        boolean canScrollDown = recyclerView.canScrollVertically(1);
        navAtBottom = !canScrollDown;
        int count = adapter.messageCount();
        if (!canScrollDown) messageBaseline = count;
        if (promptsDirty) {
            promptsDirty = false;
            promptPositions = adapter.userPositions();
            if (promptRail != null) promptRail.setPrompts(promptPositions, adapter.getItemCount());
        }
        if (scrollToBottomBtn != null && latestFader != null) {
            // A question that came while something else is being read must not go unnoticed
            scrollToBottomBtn.setCounter(adapter.questionCard() != null ? "question" : null);
            scrollToBottomBtn.setBadge(canScrollDown ? ChatNav.newItems(count, messageBaseline) : 0);
            latestFader.set(canScrollDown);
        }
        if (promptJumpPending) return;
        maybeLoadOlder();
        int first = layoutManager.findFirstVisibleItemPosition();
        boolean cutOff = first >= 0 && layoutManager.findFirstCompletelyVisibleItemPosition() != first;
        if (stickyPromptPos >= 0 && first >= stickyPromptPos) stickyPromptPos = -1;
        int ref = stickyPromptPos >= 0 ? stickyPromptPos : first;
        int target = ChatNav.nextTarget(promptPositions, ref, stickyPromptPos < 0 && cutOff);
        if (lastPromptBtn != null && promptFader != null) {
            int total = promptPositions.length;
            if (target != pillTarget || total != pillTotal) {
                pillTarget = target;
                pillTotal = total;
                if (target >= 0) lastPromptBtn.setCounter(ChatNav.counter(target, total));
            }
            // Not over the first line of an answer the list went to by itself
            promptFader.set(canScrollDown && target >= 0 && (reading == null || !reading.showsStart()));
        }
        if (promptRail != null && railFader != null) {
            if (!canScrollDown) railArmed = false;
            if (railArmed && stickyPromptPos < 0) promptRail.setCurrent(ChatNav.currentIndex(promptPositions, first));
            boolean show = ChatNav.railVisible(railArmed, promptPositions.length, canScrollDown);
            railFader.set(show);
            if (!show) promptRail.removeCallbacks(railIdle);
        }
    }

    /** Posts one navigation update for whatever the adapter changed (not one per change). */
    private void onAdapterDataChanged(boolean structural) {
        if (structural) promptsDirty = true;
        // At the bottom, what arrives is not "new": the list follows it
        if (navAtBottom && adapter != null) messageBaseline = adapter.messageCount();
        if (navUpdatePosted || recyclerView == null) return;
        navUpdatePosted = true;
        recyclerView.post(() -> {
            navUpdatePosted = false;
            updateScrollToBottomButton();
            updateStartView();
        });
    }

    @Nullable private ChatStartView startView;

    /** Prompts to begin with, while the conversation is known to be empty. */
    private void updateStartView() {
        if (startView == null || adapter == null) return;
        ChatModels.Session session = activeSession;
        boolean empty = session != null && stateFresh && adapter.getItemCount() == 0 && currentDialog == null
            && !"working".equals(currentAgentState);
        if (empty) {
            startView.bind(session.agentLabel(), session.cwd, ChatPrompts.offered(activity), configuredFontSizeSp);
        }
        startView.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    private void armRail() {
        railArmed = true;
        keepRail();
    }

    private void keepRail() {
        if (promptRail == null) return;
        promptRail.removeCallbacks(railIdle);
        promptRail.postDelayed(railIdle, ChatNav.RAIL_IDLE_MS);
    }

    /** Hides the rail now: scrolled to the bottom, a message sent, another conversation. */
    private void disarmRail() {
        railArmed = false;
        if (promptRail != null) promptRail.removeCallbacks(railIdle);
        stickyPromptPos = -1;
        if (railFader != null) railFader.set(false);
    }

    private void onPromptPillTap() {
        if (adapter == null || layoutManager == null || recyclerView == null) return;
        int first = layoutManager.findFirstVisibleItemPosition();
        boolean cutOff = first >= 0 && layoutManager.findFirstCompletelyVisibleItemPosition() != first;
        int ref = stickyPromptPos >= 0 ? stickyPromptPos : first;
        int target = ChatNav.nextTarget(promptPositions, ref, stickyPromptPos < 0 && cutOff);
        if (target < 0) return;
        jumpToPrompt(target);
        armRail();
    }

    /** The working row's command: its entry in the conversation, opened; the activity sheet when it has none. */
    private void revealRunningCommand() {
        if (adapter == null || layoutManager == null || recyclerView == null) return;
        int position = adapter.revealRunning();
        if (position < 0) {
            openActivitySheet();
            return;
        }
        recyclerView.stopScroll();
        if (reading != null) reading.hold();
        layoutManager.scrollToPositionWithOffset(position, dp(8));
    }

    /** Scroll so that your {@code index}th message is near the top. */
    private void jumpToPrompt(int index) {
        if (layoutManager == null || recyclerView == null || index < 0 || index >= promptPositions.length) return;
        final int position = promptPositions[index];
        recyclerView.stopScroll();
        if (reading != null) reading.hold();
        layoutManager.scrollToPositionWithOffset(position, dp(8));
        promptJumpPending = true;
        stickyPromptPos = position;
        if (promptRail != null) promptRail.setCurrent(index);
        recyclerView.post(() -> {
            promptJumpPending = false;
            if (layoutManager != null && layoutManager.findFirstVisibleItemPosition() >= position) {
                stickyPromptPos = -1;
            }
            updateScrollToBottomButton();
        });
    }

    private void scrollToLatest() {
        disarmRail();
        if (reading != null) reading.release();
        if (recyclerView != null && adapter != null && adapter.getItemCount() > 0) {
            recyclerView.smoothScrollToPosition(adapter.getItemCount() - 1);
        }
    }

    /** The "agent is working" row at the end of the list; keeps the list at the bottom when it was there. */
    private void updateWorkingRow(@Nullable String state) {
        if (adapter == null) return;
        boolean atBottom = followsEnd();
        boolean shown = adapter.showsWorkingRow();
        ChatModels.Session current = activeSession;
        // Only a state the daemon told us counts, and its own since-time only for the state it belongs to
        String effective = stateFresh ? state : null;
        long since = current != null && stateFresh && state != null && state.equals(current.state)
            ? current.stateSinceMs : 0;
        adapter.setAgentState(effective, currentDialog != null || "waiting".equals(effective), since);
        if (atBottom && recyclerView != null && adapter.showsWorkingRow() != shown) {
            recyclerView.scrollToPosition(Math.max(0, adapter.getItemCount() - 1));
        }
        if (recyclerView != null) recyclerView.post(this::updateScrollToBottomButton);
    }

    private void updateHeader(@NonNull ChatModels.Session session, @Nullable String state, @Nullable String prompt) {
        // A compaction is work, whatever the hooks say about the turn
        if (compacting && !"waiting".equals(state) && !"error".equals(state)) state = "working";
        announceAnswer(session, state);
        currentAgentState = state;
        updateWorkingRow(state);
        bindMove(session);
        updateComposerMode();
        if (header != null) {
            header.bind(session, state);
            if (composerBar != null) composerBar.bindAgent(session, !effortLevels(session).isEmpty());
            updateEffortSheet(session);
            header.setCompacting(compacting);
            updateAsking();
            bindPanels(session);
            bindLimit(session);
            bindPace();
            refreshUsage();
        }
        updateStartView();
        if (approvalBar != null) {
            ChatModels.ApprovalDialog dialog = currentDialog;
            boolean waiting = "waiting".equals(state) && dialog == null;
            approvalBar.setVisibility(waiting ? View.VISIBLE : View.GONE);
            if (waiting) bindApprovalBar(prompt);
        }
    }

    /** The conversation whose agent was at work when its state was last shown. */
    @Nullable private String workingFor;

    /** Tells a screen reader that the agent has answered. */
    private void announceAnswer(@NonNull ChatModels.Session session, @Nullable String state) {
        if (!stateFresh) return;
        boolean ended = session.id.equals(workingFor) && ("done".equals(state) || "idle".equals(state));
        workingFor = "working".equals(state) ? session.id : null;
        if (ended && adapter != null) {
            ChatFeel.say(overlay, () -> ChatFeel.answerSpoken(session.agentLabel(), adapter.lastAnswerText()));
        }
    }

    private int accentColor() {
        return configuredAccentColor != null ? configuredAccentColor
            : MaterialColors.getColor(hostFrame, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
    }

    /** The usage limit the agent hit, while it holds: an amber card above the composer; closing it is for this limit only. */
    private void bindLimit(@NonNull ChatModels.Session session) {
        ChatModels.LimitHit next = session.limitHit;
        if (java.util.Objects.equals(next, currentLimit)) return;
        currentLimit = next;
        if (next == null) dismissedLimit = null;
        updateModalBanner();
    }

    /** The account behind the conversation's agent; null without a host to ask. */
    @Nullable
    private ChatResetUse.Account accountOf(@NonNull ChatModels.Session session) {
        String endpoint = usageEndpoint(session);
        return endpoint == null ? null
            : new ChatResetUse.Account(session.host, endpoint, session.agentVariant(), session.agentLabel());
    }

    /** What can be done about the limit that the shown conversation is at. */
    @Nullable
    private ChatLimit.Way limitWay() {
        ChatModels.Session session = activeSession;
        ChatResetUse.Account account = session == null ? null : accountOf(session);
        if (account == null) return null;
        ChatClient.AgentUsage usage = activeUsage();
        return ChatLimit.way(session.agent, usage == null ? null : usage.resets,
            ChatResetUse.get(activity).pending(account) != null);
    }

    @NonNull
    private List<ChatNoticeCard.Action> limitActions() {
        List<ChatNoticeCard.Action> actions = new ArrayList<>();
        ChatLimit.Way way = limitWay();
        ChatModels.Session session = activeSession;
        if (way == ChatLimit.Way.TERMINAL) {
            actions.add(new ChatNoticeCard.Action("Open terminal", false, this::hide));
        } else if (way != null && session != null) {
            actions.add(new ChatNoticeCard.Action(activity.getString(way == ChatLimit.Way.OPEN
                ? R.string.ui_reset_look : R.string.ui_reset_saved), true, () -> askReset(session, true)));
        }
        return actions;
    }

    private void askReset(@NonNull ChatModels.Session session, boolean atLimit) {
        ChatResetUse.Account account = accountOf(session);
        if (account == null) return;
        Map<String, ChatClient.AgentUsage> usage = ChatSessionHub.get().usage(account.endpoint);
        ChatResetSheet.show(activity, accentColor(), account,
            usage == null ? null : usage.get(account.agentId), atLimit || session.limitHit != null, () -> {
                // The card may have something else to offer now
                if (visible && currentLimit != null) updateModalBanner();
            });
    }

    /** The host's own list knows it best: the page of messages and the answers to requests do not all carry it. */
    @Nullable
    private static ChatMoving movingOf(@NonNull ChatModels.Session session) {
        List<ChatModels.Session> live = session.endpointUrl == null ? null
            : ChatSessionHub.get().liveSessions(session.endpointUrl);
        if (live != null) for (ChatModels.Session s : live) if (s.id.equals(session.id)) return s.moving;
        return session.moving;
    }

    /** The conversation on the host it moves to, when this app shows that host; else null. */
    @Nullable
    static ChatModels.Session arrivedOf(@NonNull ChatModels.Session session, @NonNull ChatMoving moving,
                                        @NonNull Iterable<ChatModels.Session> all) {
        if (moving.arrived == null) return null;
        for (ChatModels.Session s : all) {
            // It can have the same ID on both
            if (s.id.equals(moving.arrived) && ChatSessionResolver.sameHost(s.host, moving.to)
                && !ChatSessionResolver.sameHost(s.host, session.host)) return s;
        }
        return null;
    }

    /** The shown conversation moves to another host, or does not any more: the banner, and what can be done here. */
    private void bindMove(@NonNull ChatModels.Session session) {
        ChatMoving before = moving;
        ChatMove move = ChatGateway.get().moveOf(session.host, session.endpointUrl, session.id);
        moving = movingOf(session);
        session.moving = moving;
        if (moveBanner != null) moveBanner.bind(moving, session.host,
            moving != null && arrivedOf(session, moving, ChatSessionHub.get().liveSessions()) != null, move, true);
        if (java.util.Objects.equals(before, moving)) return;
        updateComposerMode();
        // Prompts that waited for the end of a move that did not work out
        if (before != null && moving == null) sendWaiting();
    }

    private void openArrived() {
        ChatModels.Session session = activeSession;
        ChatModels.Session there = session == null || moving == null ? null
            : arrivedOf(session, moving, ChatSessionHub.get().liveSessions());
        if (there != null) loadSession(there);
    }

    /** Whether the conversation moves, which rules out what the user just tried; says so. */
    private boolean refusedByMove() {
        if (moving == null) return false;
        Toast.makeText(activity, activity.getString(R.string.ui_move_locked, moving.to), Toast.LENGTH_SHORT).show();
        return true;
    }

    /** Whether the move has got so far that not even an answer reaches the agent here; says so. */
    private boolean answersRefusedByMove() {
        return moving != null && !moving.takesAnswers() && refusedByMove();
    }

    private void bindActivity(@NonNull ChatModels.Session session) {
        if (header != null) header.bindActivity(session);
        if (composerBar != null) composerBar.bindAgent(session, !effortLevels(session).isEmpty());
        updateEffortSheet(session);
        bindPanels(session);
        bindLimit(session);
    }

    /** The conversation's panels; another conversation closes the open drawer and its stream. */
    private void bindPanels(@NonNull ChatModels.Session session) {
        if (panels == null) return;
        panels.setHostVisible(visible);
        String key = session.id + "@" + session.endpointUrl;
        if (!key.equals(backgroundKey)) dismissBackgroundList();
        backgroundKey = key;
        panels.bind(session.panels, key);
        updateBackground();
    }

    /** The header's button, the drawer's way back and the open list follow the panels and tasks. */
    private void updateBackground() {
        if (header == null || panels == null) return;
        ChatModels.Session session = activeSession;
        List<ChatModels.Task> tasks = session == null ? java.util.Collections.emptyList() : session.tasks;
        List<ChatModels.Panel> shown = panels.panels();
        header.setBackground(shown, tasks);
        panels.setTaskCount(tasks.size());
        if (backgroundList == null) return;
        if (backgroundList.isShowing()) backgroundList.update(shown, tasks);
        else backgroundList = null;
    }

    /** The header's button: closes the open panel, shows the only one, or else the list. */
    private void onBackgroundButton() {
        if (panels == null || activeSession == null) return;
        if (panels.openPaneId() != null) {
            panels.close();
        } else if (panels.panels().size() == 1 && activeSession.tasks.isEmpty()) {
            panels.open(panels.panels().get(0).paneId);
        } else {
            openActivitySheet();
        }
    }

    private void dismissBackgroundList() {
        if (backgroundList != null) backgroundList.dismiss();
        backgroundList = null;
    }

    /** How many other conversations wait for the user: the badge on the header's conversations button. */
    private void updateAsking() {
        if (header == null) return;
        List<ChatModels.Session> all = ChatSessionHub.get().allLiveSessions(false);
        if (all == null) all = knownConversations;
        int count = 0;
        ChatModels.Session active = activeSession;
        for (ChatModels.Session s : all) {
            boolean shown = active != null && s.id.equals(active.id)
                && java.util.Objects.equals(s.endpointUrl, active.endpointUrl);
            if (!shown && "waiting".equals(s.state)) count++;
        }
        header.setAsking(count);
    }

    private void openActivitySheet() {
        ChatModels.Session session = activeSession;
        ChatClient source = client;
        if (session == null || source == null || panels == null) return;
        dismissBackgroundList();
        backgroundList = ChatActivitySheet.show(activity, panels.panels(), session.tasks, accentColor(),
            new ChatActivitySheet.Actions() {
                @Override public void openPanel(@NonNull String paneId) {
                    if (panels != null) panels.open(paneId);
                }
                @Override public void openTask(@NonNull ChatModels.Task task) {
                    boolean more = activeSession != null
                        && activeSession.tasks.size() + activeSession.panels.size() > 1;
                    ChatActivitySheet.showTranscript(activity, source, session.id, task, accentColor(),
                        more ? ChatOverlayController.this::openActivitySheet : null);
                }
                @Override public void stopPanel(@NonNull String paneId) {
                    if (panels != null) panels.stopFromList(paneId);
                }
                @Override public void removePanel(@NonNull String paneId) {
                    if (panels != null) panels.removeFromList(paneId);
                }
            });
    }

    /** The endpoint whose daemon serves {@code session}; usage is kept per endpoint. */
    @Nullable
    private String usageEndpoint(@NonNull ChatModels.Session session) {
        if (session.endpointUrl != null) return session.endpointUrl;
        return client != null ? client.getBaseUrl() : null;
    }

    /** The usage of the active conversation's agent (by its variant id), if the daemon told. */
    @Nullable
    private ChatClient.AgentUsage activeUsage() {
        ChatModels.Session session = activeSession;
        String endpoint = session != null ? usageEndpoint(session) : null;
        Map<String, ChatClient.AgentUsage> usage = endpoint != null ? ChatSessionHub.get().usage(endpoint) : null;
        return usage != null ? usage.get(session.agentVariant()) : null;
    }

    /** The pace chip follows the usage we know; no pace (or an older daemon) hides it. */
    private void bindPace() {
        if (header != null) header.setPace(ChatUsagePace.paceOf(activeUsage()));
    }

    /**
     * Asks the daemon for the usage when nothing is known of the endpoint yet, or, without a live event stream
     * (which pushes changes), when the last answer is over a minute old. Only while the view is visible.
     */
    private void refreshUsage() {
        ChatModels.Session session = activeSession;
        ChatClient c = client;
        if (!visible || session == null || c == null) return;
        String endpoint = usageEndpoint(session);
        if (endpoint == null) return;
        ChatSessionHub hub = ChatSessionHub.get();
        long now = android.os.SystemClock.elapsedRealtime();
        Long last = usageRequestedAt.get(endpoint);
        if (last != null) {
            // Asked within the minute, or the event stream keeps what we have current
            if (now - last < USAGE_EVERY_MS) return;
            if (hub.usage(endpoint) != null && hub.isLive(endpoint)) return;
        }
        usageRequestedAt.put(endpoint, now);
        c.fetchUsage(new ChatClient.Callback<Map<String, ChatClient.AgentUsage>>() {
            @Override
            public void onSuccess(Map<String, ChatClient.AgentUsage> usage) {
                hub.putUsage(endpoint, usage);
                if (visible) bindPace();
            }

            @Override
            public void onError(@NonNull String message) {
                // The chip stays as it was; the next conversation change asks again after a minute
            }
        });
    }

    /** The sheet behind the header: model and mode rows, the usage inline, the hooks note. */
    private void openConversationSheet() {
        ChatModels.Session session = activeSession;
        ChatClient c = client;
        if (session == null || c == null) return;
        String endpoint = usageEndpoint(session);
        ChatConversationSheet.show(activity, session, accentColor(), activeUsage(), c::fetchUsage, usage -> {
            if (endpoint == null) return;
            usageRequestedAt.put(endpoint, android.os.SystemClock.elapsedRealtime());
            ChatSessionHub.get().putUsage(endpoint, usage);
            if (visible) bindPace();
        }, this::openModelSheet, this::openModeSheet, ChatConversationSheet.hubArtifacts(session),
            this::closeFromInfoSheet, this::openSearch, new ChatConversationSheet.Labels() {
                @Override public void onRename() { renameConversation(session); }
                @Override public void onPin(boolean pin) { labelConversation(session, null, pin); }
                @Override public boolean hasEfforts() { return !effortLevels(session).isEmpty(); }
                @Override public void onEffort() { openEffortSheet(); }
                @Override public boolean canShelve() { return ChatOverlayController.canShelve(session); }
                @Nullable @Override public ChatResetUse.Account account() { return accountOf(session); }
                @Override public void onReset() { askReset(session, false); }
                @Override public void onShelve() { shelveFromInfoSheet(session); }
                @Nullable @Override public ChatShelf.Choice move() {
                    return ChatMoveSheet.choice(activity, accentColor(), ChatMove.Subject.of(session));
                }
            });
    }

    /** Asks for a name for the conversation; an empty one gives it back the agent's title. */
    private void renameConversation(@NonNull ChatModels.Session session) {
        android.widget.EditText input = new android.widget.EditText(activity);
        input.setSingleLine();
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
            | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(200)});
        input.setHint("Name");
        input.setText(session.displayName());
        input.selectAll();
        FrameLayout frame = new FrameLayout(activity);
        frame.setPadding(dp(20), dp(8), dp(20), 0);
        frame.addView(input);
        com.google.android.material.dialog.MaterialAlertDialogBuilder builder =
            dev.pschmitt.termux.shared.interact.DialogUtils.builder(activity)
                .setTitle("Name this conversation")
                .setView(frame)
                .setPositiveButton("Save", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (!name.equals(session.displayName())) labelConversation(session, name, null);
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (session.renamed) {
            builder.setNeutralButton("Agent's title", (d, w) -> labelConversation(session, "", null));
        }
        androidx.appcompat.app.AlertDialog dialog = builder.create();
        input.setOnEditorActionListener((v, action, event) -> {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
            return true;
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
        input.requestFocus();
    }

    /** The name and the pin are kept on the conversation's host: every device that is connected shows them. */
    private void labelConversation(@NonNull ChatModels.Session session, @Nullable String title,
                                   @Nullable Boolean pinned) {
        getClientFor(session.endpointUrl).labelSession(session.id, title, pinned,
            new ChatClient.Callback<ChatModels.Session>() {
                @Override
                public void onSuccess(ChatModels.Session labelled) {
                    ChatModels.Session now = labelled.withEndpoint(session.host, session.endpointUrl);
                    if (pinned != null) {
                        Toast.makeText(activity, pinned ? "Pinned" : "Not pinned any more", Toast.LENGTH_SHORT).show();
                    }
                    List<ChatModels.Session> known = new ArrayList<>(knownConversations.size());
                    for (ChatModels.Session s : knownConversations) known.add(isSameConversation(s, now) ? now : s);
                    knownConversations = ChatConversationsSheet.sorted(known, null);
                    if (activeSession == null || !isSameConversation(activeSession, now)) return;
                    activeSession = now;
                    updateHeader(now, currentAgentState, now.prompt);
                }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(activity, (title != null ? "Not renamed: " : "Not pinned: ") + message,
                        Toast.LENGTH_LONG).show();
                }
            });
    }

    /**
     * "Close conversation" of the info sheet: the same close as swiping the row away in the conversations list
     * ({@link #closeConversation}, which moves the view on), with the same undo snackbar, shown on the overlay
     * because the sheet is gone.
     */
    private void closeFromInfoSheet(@NonNull ChatModels.Session session) {
        closeConversation(session, new ChatConversationsSheet.CloseCallback() {
            @Override
            public void onClosed(@NonNull ChatClient.CloseResult result) {
                undoStack.push(ChatConversationsSheet.rowTitle(session), result.resumable
                    ? new ChatConversationsSheet.UndoItem(session, result, null) : null);
                showUndoOnOverlay();
            }

            @Override
            public void onFailed(@NonNull String message) {
                // closeConversation toasts the reason
            }
        });
    }

    private void openModeSheet() {
        if (refusedByMove()) return;
        ChatModels.Session session = activeSession;
        ChatClient c = client;
        if (session == null || c == null) return;
        ChatModeSheet.show(activity, session.permissionMode, accentColor(), "missing".equals(session.hooks),
            (mode, callback) ->
            c.setPermissionMode(session.id, mode, new ChatClient.ModeCallback() {
                @Override
                public void onSwitched(@NonNull String reached) {
                    session.permissionMode = reached;
                    bindActivity(session);
                    callback.onSwitched(reached);
                }

                @Override
                public void onRefused(@NonNull String message, @Nullable String reachedMode) {
                    // The cycle may have stopped on another mode than the one before
                    if (reachedMode != null) {
                        session.permissionMode = reachedMode;
                        bindActivity(session);
                    }
                    callback.onRefused(message, reachedMode);
                }
            }));
    }

    private void openModelSheet() {
        if (refusedByMove()) return;
        ChatModels.Session session = activeSession;
        ChatClient c = client;
        if (session == null || c == null) return;
        String url = session.endpointUrl != null ? session.endpointUrl : c.getBaseUrl();
        List<ChatClient.HostAgent> known = hostAgentsByUrl.get(url);
        if (known != null) {
            showModelSheet(session, c, known);
            return;
        }
        // The host's own agent list says which models it offers; an older daemon has none (404).
        c.listAgents(new ChatClient.Callback<List<ChatClient.HostAgent>>() {
            @Override
            public void onSuccess(List<ChatClient.HostAgent> agents) {
                hostAgentsByUrl.loaded(url, agents);
                showModelSheet(session, c, agents);
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                hostAgentsByUrl.notFound(url);
                showModelSheet(session, c, java.util.Collections.emptyList());
            }

            @Override
            public void onError(@NonNull String message) {
                // Not remembered (a timeout says nothing about the host): the next open asks again.
                showModelSheet(session, c, java.util.Collections.emptyList());
            }
        });
    }

    /** The reasoning efforts the conversation's model takes; empty until its host has told them. */
    @NonNull
    private List<String> effortLevels(@NonNull ChatModels.Session session) {
        ChatClient c = client;
        String url = session.endpointUrl != null ? session.endpointUrl : c != null ? c.getBaseUrl() : null;
        List<ChatClient.HostAgent> agents = url != null ? hostAgentsByUrl.get(url) : null;
        if (agents == null) return java.util.Collections.emptyList();
        ChatClient.HostAgent agent = ChatClient.agentFor(agents, session.agentVariant(), session.agent);
        return agent == null ? java.util.Collections.emptyList() : ChatEffort.levels(agent.models, session.model);
    }

    /** When each host was last asked for its agents ({@link android.os.SystemClock#elapsedRealtime}). */
    private final Map<String, Long> agentsAskedAt = new HashMap<>();
    private static final long AGENTS_EVERY_MS = 10 * 60_000L;

    /**
     * Asks the shown conversation's host which models and efforts its agents have, with a connection and not more
     * than every ten minutes: a newer daemon may know more.
     */
    private void askAgents() {
        ChatClient c = client;
        ChatModels.Session session = activeSession;
        if (c == null || session == null) return;
        String url = session.endpointUrl != null ? session.endpointUrl : c.getBaseUrl();
        long now = android.os.SystemClock.elapsedRealtime();
        Long last = agentsAskedAt.get(url);
        if (last != null && now - last < AGENTS_EVERY_MS) return;
        agentsAskedAt.put(url, now);
        c.listAgents(new ChatClient.Callback<List<ChatClient.HostAgent>>() {
            @Override
            public void onSuccess(List<ChatClient.HostAgent> agents) {
                hostAgentsByUrl.loaded(url, agents);
                ChatModels.Session active = activeSession;
                if (active != null && composerBar != null) {
                    composerBar.bindAgent(active, !effortLevels(active).isEmpty());
                }
            }

            @Override
            public void onError(@NonNull String message) {
                // The next connection asks again
                agentsAskedAt.remove(url);
            }
        });
    }

    /** The effort sheet while it is open, and the conversation it is for. */
    @Nullable private ChatEffortSheet effortSheet;
    @Nullable private String effortSheetFor;

    private void openEffortSheet() {
        if (refusedByMove()) return;
        ChatModels.Session session = activeSession;
        ChatClient c = client;
        if (session == null || c == null) return;
        List<String> levels = effortLevels(session);
        if (levels.isEmpty()) return;
        ChatEffortSheet sheet = ChatEffortSheet.show(activity, session.agent, ChatEffort.now(session), levels,
            currentAgentState, accentColor(), (level, done) ->
                c.setEffort(session.id, level, new ChatClient.Callback<Void>() {
                    @Override
                    public void onSuccess(Void result) {
                        done.onDone(null);
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        done.onDone(message);
                    }
                }));
        effortSheet = sheet;
        effortSheetFor = session.id;
        sheet.dialog.setOnDismissListener(d -> {
            if (effortSheet == sheet) effortSheet = null;
        });
    }

    private void updateEffortSheet(@NonNull ChatModels.Session session) {
        if (effortSheet != null && session.id.equals(effortSheetFor)) {
            effortSheet.update(ChatEffort.now(session), currentAgentState);
        }
    }

    private void showModelSheet(@NonNull ChatModels.Session session, @NonNull ChatClient c,
                                @NonNull List<ChatClient.HostAgent> agents) {
        if (!visible || activeSession == null || !activeSession.id.equals(session.id)) return;
        ChatClient.HostAgent agent = ChatClient.agentFor(agents, session.agentVariant(), session.agent);
        List<ChatModels.ModelOption> models = agent != null ? agent.models : java.util.Collections.emptyList();
        ChatModelSheet.show(activity, session.model, models, accentColor(), model ->
            c.setModel(session.id, model, new ChatClient.Callback<Void>() {
                @Override
                public void onSuccess(Void result) {
                    Toast.makeText(activity, "Model switch requested: " + model, Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(activity, "Could not switch the model: " + message, Toast.LENGTH_LONG).show();
                }
            }));
    }

    /**
     * The card above the composer for an agent that waits while the daemon read no dialog: its message and
     * Deny / Allow / Esc. A dialog is a card at the end of the conversation instead ({@link #updateQuestionCard}).
     */
    private void bindApprovalBar(@Nullable String prompt) {
        if (approvalBar == null || adapter == null) return;
        String message = prompt != null && !prompt.isEmpty() ? prompt : "The agent is waiting for an approval";
        String key = configuredFontSizeSp + " " + message;
        if (approvalBar.getChildCount() > 0 && key.equals(approvalShown)) return;
        approvalShown = key;
        // A panel's sheet or the list would hide it
        dismissBackgroundList();
        if (panels != null) panels.hideSheet();
        approvalBar.removeAllViews();
        ChatQuestionCard card = adapter.newQuestionCard(approvalBar);
        card.bindUnread(message, this::sendApproval);
        approvalBar.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * The question or approval the daemon read from the pane as the last row of the conversation. The card is
     * rebound only when the dialog changed; a card that appears scrolls into view when the list was at the end.
     */
    private void updateQuestionCard() {
        if (adapter == null) return;
        ChatModels.ApprovalDialog dialog = currentDialog;
        ChatQuestionModel next = null;
        if (dialog != null) {
            ChatQuestionModel parsed = ChatQuestionModel.from(dialog);
            if (!parsed.signature.equals(answeredSignature)) {
                // Another dialog than the one answered: the answer arrived
                answeredSignature = null;
                cancelAnswerGraceCheck();
                next = parsed;
            }
        } else {
            answeredSignature = null;
            cancelAnswerGraceCheck();
        }
        boolean atBottom = followsEnd();
        ChatQuestionModel before = adapter.questionCard();
        if (!adapter.setQuestionCard(next)) return;
        // A panel's sheet would hide the question
        if (next != null && panels != null
            && (before == null || !before.text.equals(next.text) || !before.command.equals(next.command))) {
            dismissBackgroundList();
            panels.hideSheet();
        }
        // Not again when only its warning came later
        if (next != null && stateFresh && activeSession != null
            && (before == null || !before.text.equals(next.text) || !before.command.equals(next.command))) {
            String agent = activeSession.agentLabel();
            ChatFeel.say(overlay, () -> ChatFeel.dialogSpoken(agent, dialog));
        }
        if (next != null && atBottom && recyclerView != null) {
            scrollToQuestionCard();
        }
        if (recyclerView != null) recyclerView.post(this::updateScrollToBottomButton);
    }

    /** Scrolls to the card: its end shows; a card taller than the list shows its top. */
    private void scrollToQuestionCard() {
        if (recyclerView == null || layoutManager == null || adapter == null) return;
        int last = adapter.getItemCount() - 1;
        if (adapter.showsWorkingRow()) last--;
        final int position = Math.max(0, last);
        recyclerView.scrollToPosition(position);
        recyclerView.post(() -> {
            if (recyclerView == null || layoutManager == null) return;
            View card = layoutManager.findViewByPosition(position);
            if (card != null && card.getTop() < 0) recyclerView.scrollBy(0, card.getTop() - dp(8));
            updateScrollToBottomButton();
        });
    }

    private void cancelAnswerGraceCheck() {
        if (answerGraceCheck != null) {
            mainHandler.removeCallbacks(answerGraceCheck);
            answerGraceCheck = null;
        }
    }

    /** The user answered the card: its line goes into the conversation, the card goes. */
    private void cardAnswered(@NonNull String summary) {
        ChatQuestionModel shown = adapter != null ? adapter.questionCard() : null;
        if (adapter == null || shown == null) return;
        ChatFeel.answered(overlay, summary);
        answeredSignature = shown.signature;
        adapter.setQuestionCard(null);
        adapter.addSummary(summary);
        if (recyclerView != null && followsEnd()) {
            recyclerView.scrollToPosition(Math.max(0, adapter.getItemCount() - 1));
        }
        cancelAnswerGraceCheck();
        answerGraceCheck = this::cardAnswerFailed;
        mainHandler.postDelayed(answerGraceCheck, ANSWER_GRACE_MS);
        updateComposerMode();
    }

    /** The daemon still shows the dialog after an answer (or refused it): the card comes back, the line goes. */
    private void cardAnswerFailed() {
        answerGraceCheck = null;
        if (answeredSignature == null) return;
        if (currentDialog != null && ChatQuestionModel.from(currentDialog).signature.equals(answeredSignature)) {
            if (adapter != null) adapter.removeLastSummary();
            answeredSignature = null;
            updateQuestionCard();
            updateComposerMode();
        } else {
            answeredSignature = null;
        }
    }

    private final ChatQuestionCard.Listener questionCardListener = new ChatQuestionCard.Listener() {
        @Override
        public void onOption(@NonNull String key, @NonNull String summary) {
            cardAnswered(summary);
            respond("option:" + key, null, ChatOverlayController.this::cardAnswerFailed);
        }

        @Override
        public void onOptions(@NonNull List<String> keys, @NonNull String summary) {
            cardAnswered(summary);
            for (String key : keys) respond("option:" + key, null, ChatOverlayController.this::cardAnswerFailed);
        }

        @Override
        public void onAnswers(@NonNull JSONArray answers, @NonNull String summary) {
            cardAnswered(summary);
            respondAnswers(answers, ChatOverlayController.this::cardAnswerFailed);
        }

        @Override
        public void onOther(int question) {
            updateComposerMode();
            if (question >= 0) {
                if (panelPlace != null) panelPlace.showInput();
                focusComposer();
            }
        }

        @Override
        public void onEscape() {
            cardAnswered("Dismissed");
            respond("escape", null, ChatOverlayController.this::cardAnswerFailed);
        }
    };

    /** True while a question (not an approval) is open: the composer answers it. */
    private boolean questionCardOpen() {
        return composerAnswersQuestion(currentDialog, answeredSignature);
    }

    /** The "Menu open in terminal" banner is for menus the app cannot render: not for a dialog the card shows. */
    static boolean modalBannerShown(@Nullable String modalLabel, @Nullable ChatModels.ApprovalDialog dialog) {
        return modalLabel != null && !modalLabel.isEmpty() && dialog == null;
    }

    /**
     * The composer answers a question card that is open and not yet answered; an approval, and whether to switch the
     * model, is answered on its card.
     */
    static boolean composerAnswersQuestion(@Nullable ChatModels.ApprovalDialog dialog,
                                           @Nullable String answeredSignature) {
        return dialog != null && answeredSignature == null && !dialog.modelChange
            && !ChatQuestionModel.isApproval(dialog);
    }

    private void showReconnect(boolean show) {
        if (reconnectBtn != null) reconnectBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /**
     * Connect again: every bookmarked host whose forwarded socket does not answer gets a new connecting session
     * ({@link TermuxActivity#connectChatHost}), then the Chat View attaches as each one comes up.
     */
    private void reconnect() {
        if (configuredUrl == null) return;
        showReconnect(false);
        setStatus("Reconnecting…");
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    connectMissing(result.connectedHosts.keySet());
                }

                @Override
                public void onError(@NonNull String message) {
                    connectMissing(java.util.Collections.emptySet());
                }
            });
    }

    private void connectMissing(@NonNull java.util.Set<String> liveEndpoints) {
        for (String host : activity.getBookmarkChatHosts()) {
            boolean live = false;
            for (String endpoint : liveEndpoints)
                if (endpoint.endsWith("/tpp-chatd-" + host + ".sock")) live = true;
            if (live) continue;
            activity.connectChatHost(host, url -> {
                if (url != null && visible && activeSession == null) attachToWindow(null);
            });
        }
        attachToWindow(null);
    }

    private void setStatus(String text) {
        if (header != null) header.setStatus(text);
    }

    private void openConversationsSheet() {
        openConversationsSheet(null);
    }

    @Override
    public void openConversationsSheet(@Nullable String styleOverride) {
        openConversationsSheet(styleOverride, false);
    }

    /** The open conversations sheet, so that asking again does not open a second one. */
    @Nullable private androidx.appcompat.app.AppCompatDialog conversationsSheet;

    /**
     * Opens the list at once with the conversations known now; the hosts' answers update it in place.
     *
     * @param byBack Back opened the list: Back in it leaves the app instead of returning to the chat.
     */
    private void openConversationsSheet(@Nullable String styleOverride, boolean byBack) {
        if (configuredUrl == null) return;
        if (conversationsSheet != null && conversationsSheet.isShowing()) return;
        if (!choosingForShare) dropShare();
        String style = (styleOverride != null && !styleOverride.trim().isEmpty())
            ? styleOverride.trim()
            : activity.getChatConversationsStyle();
        ChatConversationsSource source = new ChatConversationsSource(hubLiveSource);
        conversationsSheet = ChatConversationsSheet.show(
            activity,
            ChatConversationsSource.initial(hubLiveSource, knownConversations),
            activeSession != null ? activeSession.id : null,
            activeSession != null ? activeSession.host : null,
            activity.isChatMergeSessionsEnabled(),
            activity.getChatTermuxSessions(),
            configuredAccentColor,
            style,
            new ChatConversationsSheet.Listener() {
                @Override
                public void onSelect(@NonNull ChatModels.Session session) {
                    loadSession(session);
                    takeShare();
                }

                @Override
                public void onNewSession() {
                    openNewSessionSheet(knownConversations);
                }

                @Override
                public void onSelectTermuxSession(@NonNull String handle) {
                    hideWithoutFocusing();
                    activity.switchToTermuxSessionByHandle(handle);
                }

                @Override
                public void onSwitchSession() {
                    activity.showSessionSwitcher();
                }

                @Override
                public void onReturnToTerminal() {
                    hide();
                }

                @Override
                public boolean onBack() {
                    if (byBack) leaveApp();
                    return byBack;
                }

                @Override
                public void onCloseSession(@NonNull ChatModels.Session session,
                                           @NonNull ChatConversationsSheet.CloseCallback callback) {
                    closeConversation(session, callback);
                }

                @Override
                public boolean canShelve(@NonNull ChatModels.Session session) {
                    return ChatOverlayController.canShelve(session);
                }

                @Override
                public void onShelveSession(@NonNull ChatModels.Session session,
                                            @NonNull java.util.function.Consumer<ChatShelf.Item> done) {
                    shelveConversation(session, done);
                }

                @Override
                public void onUnshelve(@NonNull ChatShelf.Item item,
                                       @NonNull ChatConversationsSheet.ResumeCallback callback) {
                    unshelve(item, callback);
                }

                @Override
                public void onRemoveShelved(@NonNull ChatShelf.Item item) {
                    removeFromShelf(item);
                }

                @Override
                public void onMoveSession(@NonNull ChatReorder.Result move,
                                          @NonNull ChatConversationsSheet.MoveCallback callback) {
                    moveConversation(move, callback);
                }

                @NonNull
                @Override
                public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() {
                    return undoStack;
                }

                @Override
                public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) {
                    undoAll(items);
                }

                @Override
                public void onUndoHandoff() {
                    showUndoOnOverlay();
                }

                @NonNull
                @Override
                public ChatConversationsSheet.LiveSource liveSource() {
                    return source;
                }
            });
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    recordConnectedHosts(result);
                    source.onAnswer(result);
                }

                @Override
                public void onError(@NonNull String message) {
                    source.onFailed();
                    if (conversationsSheet != null && conversationsSheet.isShowing()) {
                        Toast.makeText(activity, "Error: " + message, Toast.LENGTH_SHORT).show();
                    }
                }
            });
    }

    /** The conversations sheet follows the session hub while it is open. */
    private final ChatConversationsSheet.LiveSource hubLiveSource = new ChatConversationsSheet.LiveSource() {
        @NonNull
        @Override
        public Map<String, List<ChatModels.Session>> snapshot() {
            ChatSessionHub hub = ChatSessionHub.get();
            Map<String, List<ChatModels.Session>> live = new java.util.LinkedHashMap<>();
            for (String url : hub.endpoints()) {
                List<ChatModels.Session> sessions = hub.liveSessions(url);
                if (sessions != null) live.put(url, sessions);
            }
            return live;
        }

        @NonNull
        @Override
        public List<ChatShelf.Item> shelf() {
            return ChatSessionHub.get().shelves();
        }

        @NonNull
        @Override
        public Runnable subscribe(@NonNull Runnable onChanged) {
            ChatSessionHub.Listener l = new ChatSessionHub.Listener() {
                @Override
                public void onSessionsChanged() {
                    onChanged.run();
                }
            };
            ChatSessionHub.get().addListener(l);
            return () -> ChatSessionHub.get().removeListener(l);
        }
    };

    /** Tokens of closed conversations that were the shown one: undoing the close shows it again. */
    private final java.util.Set<String> closedActiveTokens = new java.util.HashSet<>();
    @Nullable private CoordinatorLayout undoHost;
    /** The closes the "Closed" snackbar can undo; it outlives the conversations sheet. */
    private final ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack = new ChatUndoStack<>();

    /**
     * Closes a conversation on its host. When it is the shown one, the view moves on to the conversation that
     * takes its place in the list (the next, else the previous), or to the empty state.
     */
    private void closeConversation(@NonNull ChatModels.Session session,
                                   @NonNull ChatConversationsSheet.CloseCallback callback) {
        boolean wasActive = isSameConversation(activeSession, session);
        getClientFor(session.endpointUrl).closeSession(session.id, new ChatClient.Callback<ChatClient.CloseResult>() {
            @Override
            public void onSuccess(ChatClient.CloseResult result) {
                goneFromList(session, wasActive, result.token);
                callback.onClosed(result);
            }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, "Could not close: " + message, Toast.LENGTH_LONG).show();
                callback.onFailed(message);
            }
        });
    }

    /** The conversation has no window any more: the list and the view go on without it. */
    private void goneFromList(@NonNull ChatModels.Session session, boolean wasActive, @Nullable String undoKey) {
        List<ChatModels.Session> remaining = new ArrayList<>();
        int index = -1;
        for (ChatModels.Session s : knownConversations) {
            if (isSameConversation(session, s)) {
                index = remaining.size();
            } else {
                remaining.add(s);
            }
        }
        knownConversations = remaining;
        ChatShortcuts.closed(activity, session);
        if (!wasActive) return;
        if (undoKey != null) closedActiveTokens.add(undoKey);
        switchAwayFromClosed(remaining, Math.max(0, index));
    }

    private static boolean canShelve(@NonNull ChatModels.Session session) {
        return session.moving == null && ChatSessionHub.get().shelf(session.endpointUrl) != null;
    }

    /**
     * Closes a conversation like {@link #closeConversation} and keeps it on its host's shelf. Asks first when the
     * agent is busy, waits for an answer or has something running, as its host tells it now.
     */
    private void shelveConversation(@NonNull ChatModels.Session session,
                                    @NonNull java.util.function.Consumer<ChatShelf.Item> done) {
        ChatModels.Session now = session;
        List<ChatModels.Session> live = session.endpointUrl == null ? null
            : ChatSessionHub.get().liveSessions(session.endpointUrl);
        if (live != null) for (ChatModels.Session s : live) if (s.id.equals(session.id)) now = s;
        ChatShelf.Doubt doubt = ChatShelf.doubt(now);
        if (doubt == ChatShelf.Doubt.NONE) {
            shelveNow(session, done);
            return;
        }
        dev.pschmitt.termux.shared.interact.DialogUtils.builder(activity)
            .setTitle(R.string.ui_shelf_ask_title)
            .setMessage(ChatShelf.question(doubt))
            .setPositiveButton(R.string.ui_shelf_shelve, (d, w) -> shelveNow(session, done))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void shelveNow(@NonNull ChatModels.Session session,
                           @NonNull java.util.function.Consumer<ChatShelf.Item> done) {
        boolean wasActive = isSameConversation(activeSession, session);
        getClientFor(session.endpointUrl).shelveSession(session.id, new ChatClient.Callback<ChatShelf.Item>() {
            @Override
            public void onSuccess(ChatShelf.Item answered) {
                ChatShelf.Item item = answered.withEndpoint(session.host, session.endpointUrl);
                goneFromList(session, wasActive, item.key());
                done.accept(item);
            }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, activity.getString(R.string.ui_shelf_failed, message), Toast.LENGTH_LONG).show();
            }
        });
    }

    /** "Shelve" of the info sheet; the undo shows on the overlay because the sheet is gone. */
    private void shelveFromInfoSheet(@NonNull ChatModels.Session session) {
        shelveConversation(session, item -> {
            undoStack.pushShelved(ChatConversationsSheet.rowTitle(session),
                new ChatConversationsSheet.UndoItem(session, item, null));
            showUndoOnOverlay();
        });
    }

    /** Conversations of the shelf that are being opened, by {@link ChatShelf.Item#key}. */
    private final java.util.Set<String> unshelving = new java.util.HashSet<>();

    /** Opens a conversation of the shelf and shows it; {@code opened} or {@code failed} runs then. */
    @Override
    public void unshelve(@NonNull ChatShelf.Item item, @NonNull Runnable opened, @NonNull Runnable failed) {
        unshelve(item, new ChatConversationsSheet.ResumeCallback() {
            @Override
            public void onResumed(@NonNull ChatModels.Session session) {
                opened.run();
            }

            @Override
            public void onFailed(@NonNull String message) {
                failed.run();
            }
        });
    }

    void unshelve(@NonNull ChatShelf.Item item, @NonNull ChatConversationsSheet.ResumeCallback callback) {
        // Two lists can show the same shelf: it is opened once
        if (!unshelving.add(item.key())) return;
        getClientFor(item.endpointUrl).resumeShelved(item.id, new ChatClient.Callback<ChatModels.Session>() {
            @Override
            public void onSuccess(ChatModels.Session created) {
                unshelving.remove(item.key());
                closedActiveTokens.remove(item.key());
                ChatModels.Session resumed = created.withEndpoint(item.host, item.endpointUrl);
                callback.onResumed(resumed);
                if (visible) loadSession(resumed);
                refreshKnownConversations();
            }

            @Override
            public void onError(@NonNull String message) {
                unshelving.remove(item.key());
                Toast.makeText(activity, activity.getString(R.string.ui_shelf_open_failed, message),
                    Toast.LENGTH_LONG).show();
                callback.onFailed(message);
            }
        });
    }

    /** Asks, and takes a conversation off the shelf without opening it. The lists follow their host. */
    @Override
    public void removeFromShelf(@NonNull ChatShelf.Item item) {
        dev.pschmitt.termux.shared.interact.DialogUtils.builder(activity)
            .setTitle(R.string.ui_shelf_remove_title)
            .setMessage(activity.getString(R.string.ui_shelf_remove_text, item.title))
            .setPositiveButton(R.string.ui_shelf_remove_button, (d, w) ->
                getClientFor(item.endpointUrl).removeShelved(item.id, new ChatClient.Callback<Void>() {
                    @Override
                    public void onSuccess(Void nothing) {
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        Toast.makeText(activity, activity.getString(R.string.ui_shelf_remove_failed, message),
                            Toast.LENGTH_LONG).show();
                    }
                }))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    /** Asks the hosts for their conversations again. */
    private void refreshKnownConversations() {
        if (configuredUrl == null) return;
        ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
            new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                @Override
                public void onSuccess(ChatClient.DiscoveryResult result) {
                    recordConnectedHosts(result);
                }

                @Override
                public void onError(@NonNull String message) {
                }
            });
    }

    /**
     * The conversations list was reordered: the known conversations take the new order at once (what switching to
     * the next or previous conversation follows), the host moves the tmux window, and the list is refreshed from
     * the hosts afterwards. When the host refuses, the old order comes back with the reason in a toast.
     */
    private void moveConversation(@NonNull ChatReorder.Result move,
                                  @NonNull ChatConversationsSheet.MoveCallback callback) {
        List<ChatModels.Session> previousKnown = knownConversations;
        ChatModels.Session previousActive = activeSession;
        showOrder(move.sessions);
        ChatModels.Session target = null;
        for (ChatModels.Session s : move.sessions) {
            if (s.id.equals(move.move.sessionId) && java.util.Objects.equals(s.host, move.move.host)) target = s;
        }
        if (target == null) return;
        String body;
        try {
            body = move.move.body().toString();
        } catch (org.json.JSONException e) {
            return;
        }
        getClientFor(target.endpointUrl).moveSession(target.id, body, new ChatClient.Callback<Boolean>() {
            @Override
            public void onSuccess(Boolean moved) {
                callback.onMoved();
                if (configuredUrl == null) return;
                ChatClient.discoverAllSessions(configuredUrl, configuredToken, false,
                    new ChatClient.Callback<ChatClient.DiscoveryResult>() {
                        @Override
                        public void onSuccess(ChatClient.DiscoveryResult result) {
                            recordConnectedHosts(result);
                        }

                        @Override
                        public void onError(@NonNull String message) {
                        }
                    });
            }

            @Override
            public void onError(@NonNull String message) {
                knownConversations = previousKnown;
                if (previousActive != null && activeSession != null && isSameConversation(previousActive, activeSession)) {
                    activeSession = previousActive;
                }
                Toast.makeText(activity, "Could not move: " + message, Toast.LENGTH_LONG).show();
                callback.onFailed(message);
            }
        });
    }

    /** The known conversations (and the shown one) with the window indices of {@code moved}, in list order. */
    private void showOrder(@NonNull List<ChatModels.Session> moved) {
        List<ChatModels.Session> updated = new ArrayList<>(knownConversations.size());
        for (ChatModels.Session known : knownConversations) {
            ChatModels.Session replacement = known;
            for (ChatModels.Session m : moved) {
                if (isSameConversation(m, known)) {
                    replacement = m;
                    break;
                }
            }
            updated.add(replacement);
        }
        knownConversations = ChatConversationsSheet.sorted(updated, null);
        if (activeSession != null) {
            for (ChatModels.Session m : moved) {
                if (isSameConversation(m, activeSession) && m.windowIndex != activeSession.windowIndex) {
                    activeSession = activeSession.withWindowIndex(m.windowIndex);
                    break;
                }
            }
        }
    }

    private void switchAwayFromClosed(@NonNull List<ChatModels.Session> remaining, int index) {
        stopStream();
        if (remaining.isEmpty()) {
            activeSession = null;
            moving = null;
            if (moveBanner != null) moveBanner.bind(null, null, false, null, true);
            updateComposerMode();
            if (panels != null) panels.bind(java.util.Collections.emptyList(), null);
            dismissBackgroundList();
            updateBackground();
            showReconnect(true);
            setStatus("No active coding agent found");
            if (adapter != null) adapter.submitList(new ArrayList<>());
            return;
        }
        loadSession(remaining.get(Math.min(index, remaining.size() - 1)));
    }

    /** Reopens the closed conversations one after the other, and tells the user which ones did not come back. */
    private void undoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) {
        resumeNext(items, 0, new ArrayList<>(), new ArrayList<>(), new String[] {null});
    }

    private void resumeNext(@NonNull List<ChatConversationsSheet.UndoItem> items, int index,
                            @NonNull List<String> reopened, @NonNull List<String> failed,
                            @NonNull String[] firstError) {
        if (index >= items.size()) {
            if (!failed.isEmpty()) {
                Toast.makeText(activity, ChatUndoStack.failureMessage(failed, firstError[0]), Toast.LENGTH_LONG).show();
            }
            if (reopened.size() == 1) {
                Toast.makeText(activity, "Reopened " + reopened.get(0), Toast.LENGTH_SHORT).show();
            } else if (reopened.size() > 1) {
                Toast.makeText(activity, "Reopened " + reopened.size() + " conversations", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        ChatConversationsSheet.UndoItem item = items.get(index);
        resumeConversation(item, new ChatClient.Callback<ChatModels.Session>() {
            @Override
            public void onSuccess(ChatModels.Session resumed) {
                // Without a sheet there is no row coming back, so the toast says it.
                if (item.callback == null) reopened.add(ChatConversationsSheet.rowTitle(resumed));
                resumeNext(items, index + 1, reopened, failed, firstError);
            }

            @Override
            public void onError(@NonNull String message) {
                if (firstError[0] == null) firstError[0] = message;
                failed.add(ChatConversationsSheet.rowTitle(item.session));
                resumeNext(items, index + 1, reopened, failed, firstError);
            }
        });
    }

    /** Reopens a closed or shelved conversation; the one shown when it was closed comes back to the screen. */
    private void resumeConversation(@NonNull ChatConversationsSheet.UndoItem item,
                                    @NonNull ChatClient.Callback<ChatModels.Session> done) {
        ChatModels.Session session = item.session;
        String key = item.shelved != null ? item.shelved.key() : item.closed != null ? item.closed.token : null;
        if (key == null) {
            done.onError("not resumable");
            return;
        }
        ChatClient.Callback<ChatModels.Session> opened = new ChatClient.Callback<ChatModels.Session>() {
            @Override
            public void onSuccess(ChatModels.Session created) {
                ChatModels.Session resumed = created.withEndpoint(session.host, session.endpointUrl);
                boolean wasActive = closedActiveTokens.remove(key);
                if (item.callback != null) item.callback.onResumed(resumed);
                if (wasActive) loadSession(resumed);
                done.onSuccess(resumed);
                refreshKnownConversations();
            }

            @Override
            public void onError(@NonNull String message) {
                if (item.callback != null) item.callback.onFailed(message);
                done.onError(message);
            }
        };
        ChatClient host = getClientFor(session.endpointUrl);
        if (item.shelved != null) host.resumeShelved(item.shelved.id, opened);
        else host.resumeSession(key, opened);
    }

    /**
     * The "Closed X, Undo" snackbar for when the conversations sheet went away before it ran out, or a close
     * finished after that. It lives on a CoordinatorLayout laid over the Chat View (which lets touches through),
     * at the bottom of the screen, so that it can be swiped away. A snackbar that shows is replaced, which
     * restarts the timer.
     */
    private void showUndoOnOverlay() {
        if (undoStack.isEmpty()) return;
        CoordinatorLayout coordinator = undoHost;
        if (coordinator == null) {
            coordinator = new CoordinatorLayout(activity);
            hostFrame.addView(coordinator, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            undoHost = coordinator;
        }
        CoordinatorLayout host = coordinator;
        int fg = ContextCompat.getColor(activity, R.color.ui_on_surface);
        int shelf = ContextCompat.getColor(activity, R.color.ui_session_shelf);
        int accent = configuredAccentColor != null
            ? configuredAccentColor
            : MaterialColors.getColor(hostFrame, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        Snackbar bar = ChatUndoSnackbar.show(host, undoStack, () -> undoAll(undoStack.undoAll()), fg, accent, shelf);
        bar.addCallback(new BaseTransientBottomBar.BaseCallback<Snackbar>() {
            @Override
            public void onDismissed(Snackbar transientBottomBar, int event) {
                // A replacement (consecutive) keeps the host for the next snackbar.
                if (event == DISMISS_EVENT_CONSECUTIVE) return;
                if (undoHost == host) undoHost = null;
                hostFrame.removeView(host);
            }
        });
    }

    /** The open sheet that starts a conversation, so that asking again does not open a second one. */
    @Nullable private android.app.Dialog newSessionSheet;

    private void openNewSessionSheet(@NonNull List<ChatModels.Session> existingSessions) {
        if (client == null || (newSessionSheet != null && newSessionSheet.isShowing())) return;
        String defaultAgent = activeSession != null ? activeSession.agentVariant() : "claude";
        String defaultCwd = activeSession != null && !activeSession.cwd.isEmpty() ? activeSession.cwd : "~";
        String activeHost = activeSession != null ? activeSession.host : null;
        String activeEndpoint = activeSession != null ? activeSession.endpointUrl : client.getBaseUrl();
        newSessionSheet = ChatNewSessionSheet.show(activity, client, this::getClientFor,
            (host, done) -> activity.connectChatHost(host, done::onResult),
            activity.getChatAgentsJson(), activity.getChatHostsJson(),
            lastConnectedHosts,
            activeHost, activeEndpoint,
            defaultAgent, defaultCwd, existingSessions,
            configuredAccentColor, new ChatNewSessionSheet.Listener() {
            @Override
            public void onTerminal(@Nullable ChatNewSessionSheet.HostOption host, @NonNull String cwd) {
                if (host == null) activity.openTerminalOnPhone();
                else activity.openTerminalOn(host.name, getClientFor(host.endpointUrl), cwd);
            }

            @Override
            public void onResumed(@NonNull ChatNewSessionSheet.HostOption host, @NonNull ChatModels.Session session) {
                loadSession(session.withEndpoint(host.name, host.endpointUrl));
                takeShare();
            }

            @Nullable
            @Override
            public String tmuxSession(@NonNull ChatNewSessionSheet.HostOption host) {
                return activeSession != null && host.name.equalsIgnoreCase(activeSession.host)
                    && !activeSession.tmuxSession.isEmpty() ? activeSession.tmuxSession : null;
            }

            @Override
            public void onCreate(@NonNull ChatNewSessionSheet.HostOption host,
                                 @NonNull ChatNewSessionSheet.AgentOption agent, @NonNull String cwd,
                                 @Nullable String model) {
                ChatClient targetClient = getClientFor(host.endpointUrl);
                String targetTmux = tmuxSession(host);
                setStatus("Starting " + agent.label + " on " + host.name + "…");
                targetClient.createSession(agent.kind, agent.command, cwd, targetTmux, agent.id, model,
                    new ChatClient.Callback<ChatModels.Session>() {
                        @Override
                        public void onSuccess(ChatModels.Session created) {
                            loadSession(created.withEndpoint(host.name, host.endpointUrl));
                            takeShare();
                        }

                        @Override
                        public void onError(@NonNull String message) {
                            setStatus(null);
                            Toast.makeText(activity, "Failed to start " + agent.label + " on " + host.name + ": " + message,
                                Toast.LENGTH_LONG).show();
                        }
                    });
            }
            });
    }

    private void sendComposer() {
        if (client == null || activeSession == null || composerInput == null) return;
        String text = composerInput.getText().toString().trim();
        if (text.isEmpty() && stagedAttachments.isEmpty()) return;
        if (questionCardOpen()) {
            answerQuestionWithComposer(text);
            return;
        }
        if (refusedByMove()) return;
        if (currentDialog != null && answeredSignature == null) {
            Toast.makeText(activity, currentDialog.modelChange ? "Answer the question first" : "Allow or deny the request first",
                Toast.LENGTH_SHORT).show();
            return;
        }
        if (currentModalLabel != null && !currentModalLabel.isEmpty()) {
            showWarningBanner(
                "Close the menu in the terminal first (" + currentModalLabel + ")",
                true,
                null,
                false
            );
            return;
        }
        ChatFeel.confirm(composerInput);
        String sid = activeSession.id;
        String fromTerm = terminalDrafts.remove(sid);
        // From here on the text is the agent's syntax: the transcript, the pane's draft and the daemon use it
        text = toAgentSyntax(text);
        SendPlan plan = planSend(toAgentSyntax(composerInput.getText().toString()), fromTerm,
            !stagedAttachments.isEmpty());
        boolean clearFirst = plan.clearFirst;
        sessionDrafts.remove(sid);
        setComposerTextProgrammatically("");
        List<ChatPromptFile> toUpload = new ArrayList<>(stagedAttachments);
        stagedAttachments.clear();
        refreshStagedAttachments();
        updateComposerMode();
        // The prompt's images from the phone's own copies: the composer's previews at once, sharp copies decoded
        // off the UI thread right after; nothing waits for the host
        List<Bitmap> ownImages = new ArrayList<>();
        for (ChatPromptFile a : toUpload) {
            if (!a.isImage() || a.thumb == null) continue;
            ownImages.add(a.thumb);
        }
        String bubbleId = null;
        if (adapter != null && (!text.isEmpty() || !toUpload.isEmpty())) {
            if (!text.isEmpty()) unconfirmedPrompts.computeIfAbsent(sid, k -> new ArrayList<>()).add(text.trim());
            String ownId = adapter.addOptimisticUser(text, ownImages, ChatPromptFile.withoutPicture(toUpload));
            bubbleId = ownId;
            if (ownId != null) sharpenOwnImages(ownId, toUpload);
            disarmRail();
            if (reading != null) reading.toEnd();
        }
        lastSend = newAttempt(null, sid, text, plan, toUpload);
        lastSend.bubbleId = bubbleId;
        schedulePendingDelivery(text);
        uploadAndSend(sid, plan.text, toUpload, clearFirst, plan.replaces, lastSend);
    }

    /** Writes the prompt down before anything is done for it; {@code operationId}: null for a new one. */
    @NonNull
    private SendAttempt newAttempt(@Nullable String operationId, @NonNull String sessionId, @NonNull String shown,
                                   @NonNull SendPlan plan, @NonNull List<ChatPromptFile> files) {
        SendAttempt a = new SendAttempt(outbox.add(operationId, client.endpoint(),
            activeSession != null ? activeSession.host : null, sessionId, shown, plan.text, files, plan.clearFirst, plan.replaces, this));
        a.client = client;
        attempts.put(a.prompt.id, a);
        return a;
    }

    /** Decodes the images of a bubble that shows the composer's small previews so far. */
    private void sharpenOwnImages(@NonNull String bubbleId, @NonNull List<ChatPromptFile> files) {
        ChatAdapter target = adapter;
        List<byte[]> images = new ArrayList<>();
        for (ChatPromptFile f : files) if (f.isImage() && f.thumb != null) images.add(f.bytes);
        if (target == null || images.isEmpty()) return;
        new Thread(() -> {
            List<Bitmap> sharp = new ArrayList<>();
            for (byte[] b : images) sharp.add(ChatClient.decodeDownsampled(b, ChatAdapter.THUMB_WIDTH));
            activity.runOnUiThread(() -> target.upgradeOwnImages(bubbleId, sharp));
        }, "chat-own-images").start();
    }

    /** The menu behind a failed prompt's line. */
    private void onFailedPrompt(@NonNull View anchor, @NonNull String itemId, @NonNull String text,
                                @NonNull ChatAdapter.SendFailure failure) {
        ChatFailedPromptMenu.show(activity, anchor, failure, new ChatFailedPromptMenu.Listener() {
            @Override
            public void onRetry() {
                retryFailedPrompt(itemId, text);
            }

            @Override
            public void onEdit() {
                SendAttempt a = failedSends.remove(itemId);
                if (a != null) unanswered.remove(a.prompt.id);
                forgetAttempt(a);
                if (adapter != null) adapter.removeOptimistic(itemId);
                forgetUnconfirmed(text);
                putInComposer(text, a != null ? a.files() : Collections.emptyList());
            }

            @Override
            public void onDelete() {
                deleteFailedPrompt(itemId, text);
            }

            @Override
            public void onOpenTerminal() {
                hide();
            }
        });
    }

    /** A prompt to edit, in the agent's syntax: below what is written already, and with its files. */
    private void putInComposer(@NonNull String text, @NonNull List<ChatPromptFile> files) {
        if (composerInput == null) return;
        setComposerTextProgrammatically(
            ChatTakeBack.below(composerInput.getText().toString(), fromAgentSyntax(text)));
        if (!files.isEmpty()) {
            stagedAttachments.addAll(files);
            refreshStagedAttachments();
        }
        updateComposerMode();
        composerInput.requestFocus();
        composerInput.setSelection(composerInput.getText().length());
    }

    /** The files of prompts the agent has but has not recorded, by their bubble: one may be taken back to edit it. */
    private final Map<String, List<ChatPromptFile>> queuedFiles = new java.util.LinkedHashMap<>();
    private static final long QUEUED_FILES_MAX_BYTES = 64L << 20;

    private void keepFiles(@NonNull SendAttempt a) {
        if (a.bubbleId == null || a.files().isEmpty() || adapter == null || !adapter.holds(a.bubbleId)) return;
        queuedFiles.put(a.bubbleId, a.files());
        long size = 0;
        for (List<ChatPromptFile> files : queuedFiles.values()) for (ChatPromptFile f : files) size += f.bytes.length;
        java.util.Iterator<List<ChatPromptFile>> oldest = queuedFiles.values().iterator();
        while (size > QUEUED_FILES_MAX_BYTES && oldest.hasNext()) {
            for (ChatPromptFile f : oldest.next()) size -= f.bytes.length;
            oldest.remove();
        }
    }

    /** Prompts on their way out of an agent's queue. */
    private static final class Taking {
        /** Its conversation, which may get another id meanwhile. */
        @NonNull String sessionId;
        @NonNull ChatClient client;

        Taking(@NonNull String sessionId, @NonNull ChatClient client) {
            this.sessionId = sessionId;
            this.client = client;
        }
    }

    @Nullable private Taking taking;
    /** Files of prompts taken back while another conversation was shown, for when theirs is. */
    private final Map<String, List<ChatPromptFile>> takenFiles = new HashMap<>();

    /** "Edit" under a queued prompt: out of the agent's queue and into the composer. {@code queueId}: null for all. */
    private void takeBack(@Nullable String queueId, @NonNull List<ChatModels.Item> bubbles) {
        if (client == null || activeSession == null || composerInput == null || taking != null) return;
        if (refusedByMove()) return;
        if (questionCardOpen() || currentDialog != null) {
            Toast.makeText(activity, "Answer the question first", Toast.LENGTH_SHORT).show();
            return;
        }
        List<ChatTakeBack.Waiting> waiting = new ArrayList<>();
        for (ChatModels.Item item : bubbles) {
            List<ChatPromptFile> files = queuedFiles.get(item.id);
            waiting.add(new ChatTakeBack.Waiting(item.id, item.text, !ChatAdapter.isFromQueue(item.id),
                item.images.size(), files != null ? files : Collections.emptyList()));
        }
        Taking now = new Taking(activeSession.id, client);
        taking = now;
        if (adapter != null) adapter.setTaking(true);
        ChatTakeBack.request(() -> {
            // The host may be reached another way by now
            if (client != null && activeSession != null && activeSession.id.equals(now.sessionId)) now.client = client;
            return now.client;
        }, () -> now.sessionId, queueId, new ChatTakeBack.Done() {
            @Override
            public void onGiven(@NonNull List<String> prompts) {
                finish();
                List<String> gone = new ArrayList<>();
                for (ChatTakeBack.Waiting w : waiting) {
                    gone.add(w.bubbleId);
                    queuedFiles.remove(w.bubbleId);
                    if (w.ours) forgetUnconfirmed(w.text);
                }
                if (adapter != null) adapter.takenBack(gone);
                ChatTakeBack.Given given = ChatTakeBack.given(prompts, waiting);
                if (activeSession != null && activeSession.id.equals(now.sessionId) && composerInput != null) {
                    putInComposer(given.text, given.files);
                    // Kept as well should the page be loaded again, and when the terminal's composer, where the agent
                    // had put the prompts, is empty again
                    saveCurrentDraft();
                    keptDraft = composerInput.getText().toString();
                } else {
                    String draft = sessionDrafts.get(now.sessionId);
                    String text = ChatTakeBack.below(draft != null ? draft : "", given.text);
                    if (!text.isEmpty()) sessionDrafts.put(now.sessionId, text);
                    if (!given.files.isEmpty()) {
                        takenFiles.computeIfAbsent(now.sessionId, k -> new ArrayList<>()).addAll(given.files);
                    }
                }
                if (given.lostImages > 0) {
                    Toast.makeText(activity, given.lostImages > 1
                        ? given.lostImages + " images could not be brought back. Attach them again."
                        : "An image could not be brought back. Attach it again.", Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onRefused(@NonNull String reason) {
                finish();
                // Should they stand in the terminal's composer, they show here like any draft there
                if (activeSession != null && activeSession.id.equals(now.sessionId) && composerInput != null
                    && composerInput.getText().toString().trim().isEmpty()) {
                    showDraft(terminalDrafts.get(now.sessionId));
                    updateComposerMode();
                }
                Toast.makeText(activity, "Not taken back: " + reason, Toast.LENGTH_LONG).show();
            }

            private void finish() {
                taking = null;
                if (adapter != null) adapter.setTaking(false);
            }
        });
    }

    /** Drops a prompt that did not reach the agent, also from the phone's storage: it is not sent any more. */
    private void deleteFailedPrompt(@NonNull String itemId, @NonNull String text) {
        SendAttempt a = failedSends.remove(itemId);
        if (a != null) unanswered.remove(a.prompt.id);
        forgetAttempt(a);
        forgetUnconfirmed(text);
        if (adapter != null) adapter.removeOptimistic(itemId);
    }

    /** Sends a failed prompt again, with its attachments: the old bubble makes way for a new one. */
    private void retryFailedPrompt(@NonNull String itemId, @NonNull String text) {
        if (client == null || activeSession == null || adapter == null) return;
        SendAttempt old = failedSends.get(itemId);
        if (old != null && !old.prompt.sessionId.equals(activeSession.id)) return;
        failedSends.remove(itemId);
        String shown = old != null ? old.prompt.shown : text;
        String sent = old != null ? old.prompt.text : text;
        List<ChatPromptFile> files = old != null ? old.files() : new ArrayList<>();
        String sid = activeSession.id;
        List<Bitmap> own = adapter.ownImagesOf(itemId);
        adapter.removeOptimistic(itemId);
        forgetUnconfirmed(text);
        if (!shown.isEmpty()) unconfirmedPrompts.computeIfAbsent(sid, k -> new ArrayList<>()).add(shown.trim());
        // The terminal's composer as it is now, not as it was at the first try: text in it that this send does not
        // name is somebody's draft to the daemon, which then refuses every retry
        String fromTerm = terminalDrafts.remove(sid);
        SendPlan plan = planSend(sent, fromTerm, !files.isEmpty());
        if (plan.replaces != null && composerInput != null) {
            // Cleared in the terminal, but still here to be sent next
            keptDraft = composerInput.getText().toString();
        }
        // Without an answer to the first try the daemon may have typed it: the same id, and it is not typed again.
        // After an answer the user wants it typed again.
        boolean noAnswer = old != null && (unanswered.remove(old.prompt.id) != null
            || old.prompt.state == ChatOutbox.State.DISPATCHED || old.prompt.state == ChatOutbox.State.WAITING);
        forgetAttempt(old);
        SendAttempt a = newAttempt(noAnswer ? old.prompt.id : null, sid, shown, plan, files);
        a.bubbleId = adapter.addOptimisticUser(shown, own, ChatPromptFile.withoutPicture(files));
        if (reading != null) reading.toEnd();
        lastSend = a;
        schedulePendingDelivery(shown);
        uploadAndSend(sid, plan.text, files, plan.clearFirst, plan.replaces, a);
    }

    /** What the composer held when a retry had the same text cleared in the terminal; it stays in the composer. */
    @Nullable private String keptDraft;

    /** Opens the images of a prompt the agent has not recorded: the files it was sent with, else what the bubble shows. */
    private void openOwnImages(@NonNull String itemId, int index) {
        SendAttempt a = failedSends.get(itemId);
        if (a == null && lastSend != null && itemId.equals(lastSend.bubbleId)) a = lastSend;
        List<byte[]> files = new ArrayList<>();
        if (a != null) {
            for (ChatPromptFile file : a.files()) {
                // The same ones the bubble shows, so the index fits
                if (file.isImage() && file.thumb != null) {
                    files.add(file.bytes);
                }
            }
        }
        if (index >= files.size()) {
            files.clear();
            List<Bitmap> shown = adapter != null ? adapter.ownImagesOf(itemId) : new ArrayList<>();
            for (Bitmap b : shown) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 92, out);
                files.add(out.toByteArray());
            }
        }
        if (index < files.size()) ChatImageViewerDialog.showLocal(activity, files, index);
    }

    private void forgetUnconfirmed(@NonNull String text) {
        for (List<String> pending : unconfirmedPrompts.values()) pending.remove(text.trim());
    }

    /**
     * Marks the bubble of {@code text} as not delivered, the attempt kept for "Send again". False when there is no
     * such bubble (then the caller says it another way).
     */
    private boolean markFailed(@Nullable String text, @NonNull String reason, boolean unsure) {
        if (adapter == null || text == null) return false;
        String id = adapter.markLastOptimisticFailed(text, reason, unsure);
        if (id == null) return false;
        SendAttempt a = lastSend;
        if (a != null && a.prompt.shown.trim().equals(text.trim())) {
            failedSends.put(id, a);
            // "Not yet" is no answer: it may still be uploading, or on its way
            if (!unsure) {
                unanswered.remove(a.prompt.id);
                outbox.setFailed(a.prompt, reason, false);
            }
        }
        return true;
    }

    /**
     * The composer answers the open question with what was typed (the picker's "type your own answer"), staged
     * images included. The images are uploaded first and go the way a normal send delivers them: their paths on
     * the host, one per line, then the text. The daemon takes the answer as a {@code keys} response; when the
     * picker lists its "Type something." row the row is chosen first.
     */
    private void answerQuestionWithComposer(@NonNull String text) {
        ChatClient c = client;
        ChatModels.Session session = activeSession;
        ChatQuestionModel shown = adapter != null ? adapter.questionCard() : null;
        if (c == null || session == null || composerInput == null) return;
        String sid = session.id;
        String otherKey = shown != null ? shown.otherKey : null;
        List<ChatPromptFile> toUpload = new ArrayList<>(stagedAttachments);
        sessionDrafts.remove(sid);
        setComposerTextProgrammatically("");
        stagedAttachments.clear();
        refreshStagedAttachments();
        updateComposerMode();
        uploadForAnswer(c, sid, toUpload, 0, new ArrayList<>(), paths -> {
            if (paths == null) {
                // The upload failed: what was typed and staged is back in the composer
                if (composerInput != null && composerInput.getText().toString().trim().isEmpty()) {
                    setComposerTextProgrammatically(text);
                }
                stagedAttachments.addAll(toUpload);
                refreshStagedAttachments();
                updateComposerMode();
                return;
            }
            String payload = ChatQuestionModel.freeText(text, paths);
            ChatQuestionModel card = adapter != null ? adapter.questionCard() : null;
            if (card != null && !card.questions.isEmpty() && card == shown) {
                // A structured card: the text answers one question; the card waits for Answer unless this
                // was the last one open
                boolean complete = card.setOther(card.composerTarget(), payload);
                if (complete && card.allAnswered()) {
                    String summary = card.answersSummary();
                    JSONArray answers = card.answersPayload();
                    cardAnswered(summary);
                    respondAnswers(answers, this::cardAnswerFailed);
                } else {
                    adapter.refreshQuestionCard();
                    updateComposerMode();
                }
                return;
            }
            String shownText = !text.isEmpty() ? text : paths.size() == 1 ? "1 image" : paths.size() + " images";
            cardAnswered("Answered: " + ChatQuestionModel.clip(shownText, 80));
            if (otherKey != null) {
                respond("option:" + otherKey, null, this::cardAnswerFailed);
                // The picker opens its text field first
                mainHandler.postDelayed(() -> respond("keys", payload, this::cardAnswerFailed), 350L);
            } else {
                respond("keys", payload, this::cardAnswerFailed);
            }
        });
    }

    private void uploadForAnswer(@NonNull ChatClient c, @NonNull String sid, @NonNull List<ChatPromptFile> files,
                                 int index, @NonNull List<String> paths,
                                 @NonNull java.util.function.Consumer<List<String>> done) {
        if (index >= files.size()) {
            done.accept(paths);
            return;
        }
        ChatPromptFile file = files.get(index);
        c.uploadFileWithPath(sid, file.mimeType, file.filename, file.bytes, new ChatClient.Callback<String[]>() {
            @Override
            public void onSuccess(String[] result) {
                if (!result[1].isEmpty()) paths.add(result[1]);
                uploadForAnswer(c, sid, files, index + 1, paths, done);
            }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, "File upload failed: " + message, Toast.LENGTH_SHORT).show();
                done.accept(null);
            }
        });
    }

    /** What goes to the daemon when the user sends: the text and whether the agent's composer is cleared first. */
    static final class SendPlan {
        final String text;
        final boolean clearFirst;
        /** The pane's draft this send replaces (the user edited it here), for the daemon's check. */
        @Nullable final String replaces;

        SendPlan(@NonNull String text, boolean clearFirst, @Nullable String replaces) {
            this.text = text;
            this.clearFirst = clearFirst;
            this.replaces = replaces;
        }
    }

    /**
     * Decides the payload of a send. {@code paneDraft} is the last draft the agent's composer reported (null or
     * empty if none), {@code hasStaged} whether files staged in the app still have to be uploaded.
     *
     * <p>When the composer still shows what the pane showed, apart from blanks at the ends, the draft is already
     * in the agent's composer, with any image it pasted there as {@code [Image #N]}. The text goes out exactly
     * as the pane has it and without {@code clearFirst}: clearing would wipe the image tokens (the daemon can
     * only retype its own text) and the daemon just presses Enter for a send that matches. Otherwise the app
     * has edited the text, or has files of its own to add: the pane's draft is cleared first, and
     * {@code replaces} names it, so the daemon clears it although part was typed in the terminal, and turns
     * the {@code [Image #N]} chips of the edited text back into their image paths.
     */
    @NonNull
    static SendPlan planSend(@NonNull String composerText, @Nullable String paneDraft, boolean hasStaged) {
        String text = composerText.trim();
        boolean hasPaneDraft = paneDraft != null && !paneDraft.isEmpty();
        if (hasPaneDraft && !hasStaged && text.equals(paneDraft.trim())) {
            return new SendPlan(paneDraft, false, null);
        }
        return new SendPlan(text, hasPaneDraft, hasPaneDraft ? paneDraft : null);
    }

    private void uploadAndSend(String sessionId, String text, List<ChatPromptFile> files, boolean clearFirst,
                               @Nullable String replaces, @Nullable SendAttempt attempt) {
        // Without an attempt it is a draft for the terminal's composer
        final ChatClient client = attempt != null && attempt.client != null ? attempt.client : this.client;
        if (client == null) return;
        if (attempt != null) uploading = attempt;
        boolean images = true;
        for (ChatPromptFile a : files) images &= a.isImage();
        final boolean allImages = images;
        ChatPromptUploads.run(client, sessionId, files, new ChatPromptUploads.Listener() {
            @Override
            public boolean goesOn() {
                if (destroyed) return false;
                if (attempt == null || !attempt.waiting || failedSends.get(attempt.bubbleId) == attempt) return true;
                // Edited, deleted or sent by hand meanwhile
                if (uploading == attempt) {
                    uploading = null;
                    if (composerBar != null) composerBar.setUpload(0, false, -1, 0);
                }
                return false;
            }

            @Override
            public void onProgress(long sent, long all) {
                if (composerBar != null) composerBar.setUpload(files.size(), allImages, sent, all);
            }

            @Override
            public void onDone(@NonNull List<String> ids) {
                if (composerBar != null) composerBar.setUpload(0, false, -1, 0);
                sendUploaded(client, sessionId, text, ids, clearFirst, replaces, attempt);
            }

            @Override
            public void onFailed(@NonNull String message) {
                if (composerBar != null) composerBar.setUpload(0, false, -1, 0);
                if (attempt != null) {
                    handleSendFailure(ChatSendTracking.UPLOAD_FAILED + message, false, attempt);
                } else {
                    Toast.makeText(activity, "File upload failed: " + message, Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

    /** The second half of {@link #uploadAndSend}: the files are on the host, the prompt goes out. */
    private void sendUploaded(@NonNull ChatClient client, String sessionId, String text, List<String> uploadedIds,
                              boolean clearFirst, @Nullable String replaces, @Nullable SendAttempt attempt) {
        if (attempt == null) {
            client.sendMessage(sessionId, text, uploadedIds, false, clearFirst, replaces, null,
                new ChatClient.Callback<Void>() {
                @Override
                public void onSuccess(Void result) { }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(activity, "Send failed: " + message, Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        if (attempt.waiting) {
            // The connection is back: from here on it is a prompt like any other
            attempt.waiting = false;
            failedSends.remove(attempt.bubbleId);
            if (adapter != null && attempt.bubbleId != null) adapter.setFailure(attempt.bubbleId, null);
            if (!attempt.prompt.shown.isEmpty()) {
                unconfirmedPrompts.computeIfAbsent(sessionId, k -> new ArrayList<>()).add(attempt.prompt.shown.trim());
            }
            lastSend = attempt;
            schedulePendingDelivery(attempt.prompt.shown);
        }
        // The ones behind it wait until it has gone
        outbox.dispatch(attempt.prompt, () -> {
            if (uploading == attempt) uploading = null;
            if (destroyed) return;
            sendPrompt(client, attempt, uploadedIds);
        });
    }

    private void sendPrompt(@NonNull ChatClient client, @NonNull SendAttempt attempt, @NonNull List<String> uploadedIds) {
        final ChatOutbox.Prompt p = attempt.prompt;
        unanswered.add(p.id, p.sessionId, attempt);
        // The socket is the shown conversation's: a prompt whose upload outlasted a switch must not go there
        if (sessionSocket != null && sessionSocket.isOpen() && isShown(attempt)) {
            attempt.overHttp = false;
            sessionSocket.sendMessage(p.text, uploadedIds, p.clearFirst, p.replaces, p.id);
            return;
        }
        attempt.overHttp = true;
        final boolean[] taken = new boolean[1];
        client.sendReportListener = (delivered, queued, steered, verified) -> {
            taken[0] = delivered || queued || steered;
            if (attempt == lastSend) onSendReport(delivered, queued, steered, verified);
        };
        client.sendMessage(p.sessionId, p.text, uploadedIds, true, p.clearFirst, p.replaces, p.id,
            new ChatClient.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                if (!destroyed && unanswered.remove(p.id) != null) onReported(attempt, taken[0]);
            }

            @Override
            public void onError(@NonNull String message) {
                if (destroyed) return;
                attempt.overHttp = false;
                // Taken back by the user, or settled by a question for it
                if (!unanswered.contains(p.id)) return;
                if (!ChatSendTracking.mayHaveArrived(message)) unanswered.remove(p.id);
                handleSendFailure(message, message.contains("Interactive menu"), attempt);
            }
        });
    }

    /**
     * The composer's "Send to background" button: the daemon sends Ctrl+B to the agent. The button goes when
     * the stream says the hint is gone, so a failure only gets a toast. It asks nothing first, as before.
     */
    private void runInBackground() {
        if (client == null || activeSession == null || refusedByMove()) return;
        client.sendResponse(activeSession.id, "background", null, null, new ChatClient.Callback<Void>() {
            @Override
            public void onSuccess(Void result) { }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, "Could not run in background: " + message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void sendApproval(String action) {
        if ("approve".equals(action)) ChatFeel.confirm(overlay);
        else ChatFeel.reject(overlay);
        respond(action, null, () -> { });
    }

    /** The dialog on screen, which an answer is for. */
    @Nullable
    private String currentDialogId() {
        return currentDialog != null ? currentDialog.id : null;
    }

    /** Answers the dialog the agent shows; {@code onFailure} runs when the daemon refused (not for a socket). */
    private void respond(@NonNull String action, @Nullable String text, @NonNull Runnable onFailure) {
        if (client == null || activeSession == null) return;
        if (answersRefusedByMove()) {
            onFailure.run();
            return;
        }
        if (sessionSocket != null && sessionSocket.isOpen()) {
            sessionSocket.sendResponse(action, text, currentDialogId());
            if (approvalBar != null) approvalBar.setVisibility(View.GONE);
            return;
        }
        client.sendResponse(activeSession.id, action, text, currentDialogId(), new ChatClient.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                if (approvalBar != null) approvalBar.setVisibility(View.GONE);
            }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, "Action failed: " + message, Toast.LENGTH_SHORT).show();
                onFailure.run();
            }
        });
    }

    /** Answers all questions of a structured dialog at once; {@code onFailure} as for {@link #respond}. */
    private void respondAnswers(@NonNull JSONArray answers, @NonNull Runnable onFailure) {
        if (client == null || activeSession == null) return;
        if (answersRefusedByMove()) {
            onFailure.run();
            return;
        }
        if (sessionSocket != null && sessionSocket.isOpen()) {
            sessionSocket.sendAnswers(answers, currentDialogId());
            if (approvalBar != null) approvalBar.setVisibility(View.GONE);
            return;
        }
        client.sendAnswers(activeSession.id, answers, currentDialogId(), new ChatClient.Callback<Void>() {
            @Override
            public void onSuccess(Void result) {
                if (approvalBar != null) approvalBar.setVisibility(View.GONE);
            }

            @Override
            public void onError(@NonNull String message) {
                Toast.makeText(activity, "Action failed: " + message, Toast.LENGTH_SHORT).show();
                onFailure.run();
            }
        });
    }

    private void refreshStagedAttachments() {
        if (stagedAttachmentsRow == null) return;
        stagedAttachmentsRow.removeAllViews();
        boolean any = !stagedAttachments.isEmpty() || !terminalPendingAttachments.isEmpty();
        stagedAttachmentsRow.setVisibility(any ? View.VISIBLE : View.GONE);
        if (!any) return;
        int fg = ContextCompat.getColor(activity, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(activity, R.color.ui_on_surface_variant);
        int shelf = ContextCompat.getColor(activity, R.color.ui_session_shelf);

        for (int rIdx = 0; rIdx < terminalPendingAttachments.size(); rIdx++) {
            final int removeIdx = rIdx;
            ChatModels.PendingAttachment remote = terminalPendingAttachments.get(rIdx);
            if (remote.imageUrl != null && client != null) {
                FrameLayout wrap = new FrameLayout(activity);
                ImageView iv = new ImageView(activity);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setClipToOutline(true);
                GradientDrawable frame = new GradientDrawable();
                frame.setCornerRadius(dp(10));
                frame.setColor(shelf);
                iv.setBackground(frame);
                FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM | Gravity.START);
                iv.setContentDescription("Preview image " + (removeIdx + 1));
                iv.setOnClickListener(v -> ChatImageViewerDialog.show(activity, client, remote.imageUrl));
                wrap.addView(iv, ivLp);

                wrap.addView(makeRemoveBadge(v -> removeRemoteAttachment(removeIdx)));

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(64));
                lp.setMarginEnd(dp(6));
                stagedAttachmentsRow.addView(wrap, lp);
                client.loadBitmap(remote.imageUrl, 240, new ChatClient.Callback<Bitmap>() {
                    @Override
                    public void onSuccess(Bitmap result) { iv.setImageBitmap(result); }
                    @Override
                    public void onError(@NonNull String message) { }
                });
            } else {
                LinearLayout chip = new LinearLayout(activity);
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setPadding(dp(10), dp(6), dp(6), dp(6));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(14));
                bg.setColor(shelf);
                bg.setStroke(dp(1), ColorUtils.setAlphaComponent(muted, 48));
                chip.setBackground(bg);

                ImageView icon = new ImageView(activity);
                boolean isImg = remote.mimeType != null && remote.mimeType.startsWith("image/");
                icon.setImageResource(isImg ? R.drawable.ui_ic_photo_library : R.drawable.ui_ic_program_files);
                icon.setImageTintList(ColorStateList.valueOf(0xFF7AA2F7));
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(15), dp(15));
                iconLp.setMarginEnd(dp(6));
                chip.addView(icon, iconLp);

                TextView label = new TextView(activity);
                label.setText(remote.label);
                label.setTextColor(fg);
                label.setTextSize(12);
                label.setSingleLine();
                label.setMaxWidth(dp(190));
                label.setEllipsize(TextUtils.TruncateAt.END);
                chip.addView(label);

                TextView rm = makeInlineRemoveBtn(muted, v -> removeRemoteAttachment(removeIdx));
                chip.addView(rm);

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(8));
                stagedAttachmentsRow.addView(chip, lp);
            }
        }

        for (int i = 0; i < stagedAttachments.size(); i++) {
            final int idx = i;
            ChatPromptFile item = stagedAttachments.get(i);
            if (item.thumb != null) {
                // The images among the staged files, in order: the preview pages through them
                List<byte[]> images = new ArrayList<>();
                int number = 0;
                for (int j = 0; j < stagedAttachments.size(); j++) {
                    ChatPromptFile other = stagedAttachments.get(j);
                    if (other.thumb == null) continue;
                    images.add(other.bytes);
                    if (j <= idx) number++;
                }
                final int imageIndex = number - 1;
                FrameLayout wrap = ChatStagedThumb.create(activity, item.thumb, number,
                    () -> ChatImageViewerDialog.showLocal(activity, images, imageIndex),
                    () -> {
                        stagedAttachments.remove(idx);
                        refreshStagedAttachments();
                        updateComposerMode();
                    });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(64));
                lp.setMarginEnd(dp(6));
                stagedAttachmentsRow.addView(wrap, lp);
            } else {
                LinearLayout chip = new LinearLayout(activity);
                chip.setGravity(Gravity.CENTER_VERTICAL);
                chip.setPadding(dp(10), dp(6), dp(6), dp(6));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(14));
                bg.setColor(shelf);
                bg.setStroke(dp(1), ColorUtils.setAlphaComponent(muted, 48));
                chip.setBackground(bg);

                ImageView icon = new ImageView(activity);
                icon.setImageResource(R.drawable.ui_ic_program_files);
                icon.setImageTintList(ColorStateList.valueOf(fg));
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(16), dp(16));
                iconLp.setMarginEnd(dp(6));
                chip.addView(icon, iconLp);

                TextView label = new TextView(activity);
                label.setText(item.filename);
                label.setTextColor(fg);
                label.setTextSize(12);
                label.setSingleLine();
                label.setMaxWidth(dp(160));
                label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                chip.addView(label);

                TextView rm = makeInlineRemoveBtn(muted, v -> {
                    stagedAttachments.remove(idx);
                    refreshStagedAttachments();
                    updateComposerMode();
                });
                chip.addView(rm);

                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(8));
                stagedAttachmentsRow.addView(chip, lp);
            }
        }
    }

    private View makeRemoveBadge(View.OnClickListener onClick) {
        TextView badge = new TextView(activity);
        badge.setText("×");
        badge.setTextColor(0xFFFFFFFF);
        badge.setTextSize(13);
        badge.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xDD181820);
        bg.setStroke(dp(1), 0x88FFFFFF);
        badge.setBackground(bg);
        badge.setOnClickListener(onClick);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP | Gravity.END);
        badge.setLayoutParams(lp);
        return badge;
    }

    private TextView makeInlineRemoveBtn(int muted, View.OnClickListener onClick) {
        TextView rm = new TextView(activity);
        rm.setText("×");
        rm.setTextColor(muted);
        rm.setTextSize(14);
        rm.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        rm.setGravity(Gravity.CENTER);
        rm.setPadding(dp(8), 0, dp(4), 0);
        rm.setOnClickListener(onClick);
        return rm;
    }

    private void removeRemoteAttachment(int index) {
        if (index < 0 || index >= terminalPendingAttachments.size()) return;
        ChatModels.PendingAttachment removed = terminalPendingAttachments.remove(index);
        refreshStagedAttachments();
        if (activeSession == null || composerInput == null) return;
        String current = composerInput.getText().toString();
        String updated = stripAttachmentToken(current, removed.label);
        if (!updated.equals(current)) {
            setComposerTextProgrammatically(updated);
            updateComposerMode();
        }
        String sid = activeSession.id;
        updated = toAgentSyntax(updated);
        if (sessionSocket != null && sessionSocket.isOpen()) {
            sessionSocket.sendDraft(updated, true);
        } else if (client != null) {
            client.sendMessage(sid, updated, Collections.emptyList(), false, true, new ChatClient.Callback<Void>() {
                @Override public void onSuccess(Void result) { }
                @Override public void onError(@NonNull String message) { }
            });
        }
    }

    private static String stripAttachmentToken(String text, String label) {
        if (text.isEmpty() || label.isEmpty()) return text;
        String bracketed = "[" + label + "]";
        String out = text.replace(bracketed, "");
        StringBuilder cleaned = new StringBuilder();
        for (String line : out.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("/") && trimmed.endsWith(label)) continue;
            if (cleaned.length() > 0) cleaned.append('\n');
            cleaned.append(line);
        }
        return cleaned.toString().trim();
    }

    private boolean isComposing() {
        boolean hasText = composerInput != null && !composerInput.getText().toString().trim().isEmpty();
        return hasText || !stagedAttachments.isEmpty();
    }

    private void updateComposerMode() {
        if (composerBar == null) return;
        ChatModels.Session session = activeSession;
        composerBar.setQuestionOpen(questionCardOpen());
        ChatQuestionModel shownCard = adapter != null ? adapter.questionCard() : null;
        String target = null;
        if (shownCard != null && shownCard.questions.size() > 1) {
            String header = shownCard.questions.get(shownCard.composerTarget()).header;
            target = header.isEmpty() ? "Question" : header;
        }
        composerBar.setQuestionTarget(target);
        composerBar.setAgentLabel(session != null ? session.agentLabel() : null);
        Integer agent = session != null ? session.agentColor() : null;
        if (panelPlace != null) panelPlace.setComposing(isComposing());
        boolean locked = moving != null && !(moving.takesAnswers() && questionCardOpen());
        composerBar.setLocked(locked ? moving.hint() : null);
        // What is written waits; meanwhile the button can stop the agent, as long as its host lets it
        composerBar.update(isComposing() && !locked, "working".equals(currentAgentState)
            && (moving == null || moving.takesAnswers()), agent != null ? agent : accentColor());
    }

    private void stopActiveAgent() {
        if (activeSession == null || answersRefusedByMove()) return;
        String sid = activeSession.id;
        if (sessionSocket != null && sessionSocket.isOpen()) {
            sessionSocket.sendResponse("escape", null, null);
            Toast.makeText(activity, "Stopping agent…", Toast.LENGTH_SHORT).show();
            return;
        }
        if (client != null) {
            client.sendResponse(sid, "escape", null, null, new ChatClient.Callback<Void>() {
                @Override
                public void onSuccess(Void result) {
                    Toast.makeText(activity, "Stopping agent…", Toast.LENGTH_SHORT).show();
                }

                @Override
                public void onError(@NonNull String message) {
                    Toast.makeText(activity, "Stop failed: " + message, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    private void hideSoftKeyboard() {
        if (composerInput == null) return;
        composerInput.clearFocus();
        android.view.inputmethod.InputMethodManager imm =
            (android.view.inputmethod.InputMethodManager) activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(composerInput.getWindowToken(), 0);
        }
    }

    private void ensureViews() {
        if (overlay != null) return;
        int surface = ContextCompat.getColor(activity, R.color.ui_surface);
        int shelf = ContextCompat.getColor(activity, R.color.ui_session_shelf);
        int fg = ContextCompat.getColor(activity, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(activity, R.color.ui_on_surface_variant);
        int accent = MaterialColors.getColor(hostFrame, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);

        overlay = new ChatOverlayLayout(activity);
        overlay.setBackgroundColor(surface);
        overlay.setClickable(true);
        overlay.setVisibility(View.GONE);

        header = new ChatHeader(activity, surface, accent, new ChatHeader.Listener() {
                @Override public void onMenu() {
                    activity.openSidebar(false);
                }
                @Override public void onDetails() { openConversationSheet(); }
                @Override public void onTerminal() { hide(); }
                @Override public void onBackground() { onBackgroundButton(); }
            });
        overlay.addView(header.view(), new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateMenuButtonVisibility();
        searchBar = new ChatSearchBar(activity, configuredAccentColor, new ChatSearchBar.Listener() {
            @Override public void onQuery(@NonNull String query) { search(query); }
            @Override public void onOlder() { searchStep(-1); }
            @Override public void onNewer() { searchStep(1); }
            @Override public void onClose() { closeSearch(); }
        });
        overlay.addView(searchBar.view, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        moveBanner = new ChatMoveBanner(activity, surface, fg, muted, this::openArrived);
        overlay.addView(moveBanner.root, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Message list + floating scroll-to-bottom button
        FrameLayout listFrame = new FrameLayout(activity);
        recyclerView = new RecyclerView(activity);
        layoutManager = new LinearLayoutManager(activity);
        layoutManager.setStackFromEnd(true);
        recyclerView.setLayoutManager(layoutManager);
        recyclerView.setClipToPadding(false);
        adapter = new ChatAdapter(
            activity,
            (urls, idx) -> {
                if (client != null) ChatImageViewerDialog.show(activity, client, urls, idx);
            },
            pathOrUrl -> {
                if (client != null && activeSession != null) {
                    ChatFilePreviewDialog.show(activity, client, activeSession.id, pathOrUrl);
                }
            });
        adapter.setOwnImageClickListener(this::openOwnImages);
        adapter.setRecordedListener(this::onRecorded);
        adapter.setFullItemLoader((preview, callback) -> {
            if (client != null && activeSession != null) client.fetchItem(activeSession.id, preview.id, callback);
            // Not at once: rows ask for it while they are drawn
            else mainHandler.post(() -> callback.onError("No conversation"));
        });
        adapter.setTypography(configuredTypeface, configuredFontSizeSp);
        adapter.setQuestionCardListener(questionCardListener);
        adapter.setRunListener(new ChatWorkingIndicator.RunListener() {
            @Override public void onSendToBackground() { runInBackground(); }
            @Override public void onOpenRunning() { revealRunningCommand(); }
        });
        adapter.setFailedPromptListener(new ChatAdapter.FailedPromptListener() {
            @Override
            public void onFailedPrompt(@NonNull View anchor, @NonNull String itemId, @NonNull String text,
                                       @NonNull ChatAdapter.SendFailure failure) {
                ChatOverlayController.this.onFailedPrompt(anchor, itemId, text, failure);
            }

            @Override
            public void onRetryPrompt(@NonNull String itemId, @NonNull String text) {
                retryFailedPrompt(itemId, text);
            }

            @Override
            public void onDeletePrompt(@NonNull String itemId, @NonNull String text) {
                deleteFailedPrompt(itemId, text);
            }
        });
        adapter.setTakeBackListener(this::takeBack);
        adapter.setMessageListener(new ChatAdapter.MessageListener() {
            @Override
            public void onQuote(@NonNull String text) {
                quote(text);
            }

            @Override
            public void onShare(@NonNull String text) {
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
                activity.startActivity(Intent.createChooser(send, null));
            }

            @Override
            public void onEdit(@NonNull String itemId, @NonNull String text) {
                editInNewChat(itemId, text);
            }

            @Override
            public void onSavePrompt(@NonNull String text) {
                if (!ChatPrompts.save(activity, fromAgentSyntax(text))) return;
                Toast.makeText(activity, "Saved: new chats offer it", Toast.LENGTH_SHORT).show();
            }
        });
        recyclerView.setAdapter(adapter);
        historyNote = new ChatHistoryNote(muted,
            android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 12,
                activity.getResources().getDisplayMetrics()), dp(10));
        recyclerView.addItemDecoration(historyNote);
        reading = new ChatReadingPlace(recyclerView, layoutManager, adapter, activity::isChatLongAnswersFromStart,
            this::updateScrollToBottomButton);
        recyclerView.addOnItemTouchListener(new ConversationSwipeListener());
        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                // Your own scrolling replaces where the last prompt jump ended
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    stickyPromptPos = -1;
                    olderFailed = false;
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                updateScrollToBottomButton();
                if (dy < -dp(3) && rv.getScrollState() == RecyclerView.SCROLL_STATE_DRAGGING) {
                    hideSoftKeyboard();
                }
            }
        });
        listFrame.addView(recyclerView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        startView = new ChatStartView(activity, new ChatStartView.Listener() {
            @Override
            public void onPrompt(@NonNull String prompt) {
                editComposer(prompt);
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(composerInput, InputMethodManager.SHOW_IMPLICIT);
            }

            @Override
            public void onRemove(@NonNull String prompt) {
                ChatPrompts.remove(activity, prompt);
                Toast.makeText(activity, "Removed", Toast.LENGTH_SHORT).show();
                updateStartView();
            }
        });
        startView.setVisibility(View.GONE);
        listFrame.addView(startView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // The two pills: "Latest" at the bottom (the arrow, with a badge for what arrived meanwhile) and
        // "Your prompt" at the top, walking back through your messages. Both are 44dp buttons around a 36dp pill.
        int outline = ContextCompat.getColor(activity, R.color.ui_divider);
        int navAccent = configuredAccentColor != null ? configuredAccentColor : accent;
        String scrollPlace = activity.getChatScrollToBottomButton();
        String lastPromptPlace = activity.getChatLastPromptButton();
        boolean lastPromptAtBottom = TermuxPropertyConstants.CHAT_LAST_PROMPT_BUTTON_BOTTOM.equals(lastPromptPlace);
        boolean latestOff = TermuxPropertyConstants.CHAT_SCROLL_TO_BOTTOM_OFF.equals(scrollPlace);
        boolean promptOff = TermuxPropertyConstants.CHAT_LAST_PROMPT_BUTTON_OFF.equals(lastPromptPlace);
        int scrollGravity = TermuxPropertyConstants.CHAT_SCROLL_TO_BOTTOM_LEFT.equals(scrollPlace) ? Gravity.START
            : TermuxPropertyConstants.CHAT_SCROLL_TO_BOTTOM_RIGHT.equals(scrollPlace) ? Gravity.END
            : Gravity.CENTER_HORIZONTAL;
        scrollToBottomBtn = null;
        if (!latestOff) {
            scrollToBottomBtn = new ChatNavPill(activity, R.drawable.ui_ic_arrow_down, "Latest",
                "Scroll to the latest message", configuredFontSizeSp, shelf, outline, fg, muted, navAccent);
            scrollToBottomBtn.setVisibility(View.GONE);
            scrollToBottomBtn.setOnClickListener(v -> scrollToLatest());
            latestFader = new ChatNav.Fader(scrollToBottomBtn);
            FrameLayout.LayoutParams stbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | scrollGravity);
            // 6dp + the pill's own 4dp: 10dp from the bottom edge
            stbLp.bottomMargin = dp(6);
            if (scrollGravity == Gravity.START) stbLp.setMarginStart(dp(8));
            if (scrollGravity == Gravity.END) stbLp.setMarginEnd(dp(8));
            listFrame.addView(scrollToBottomBtn, stbLp);
        }

        lastPromptBtn = null;
        bottomStackedPrompt = 0;
        if (!promptOff) {
            lastPromptBtn = new ChatNavPill(activity, R.drawable.ui_ic_arrow_up, "Your prompt",
                "Jump to your previous prompt", configuredFontSizeSp, shelf, outline, fg, muted, navAccent);
            lastPromptBtn.setVisibility(View.GONE);
            lastPromptBtn.setOnClickListener(v -> onPromptPillTap());
            promptFader = new ChatNav.Fader(lastPromptBtn);
            // sessions.chat.last-prompt-button: top (where the prompt lands), bottom (stacked above the
            // "Latest" pill, at its side), or off.
            FrameLayout.LayoutParams lpLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                lastPromptAtBottom ? Gravity.BOTTOM | scrollGravity : Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            if (lastPromptAtBottom) {
                lpLp.bottomMargin = dp(latestOff ? 6 : 52);
                if (scrollGravity == Gravity.START) lpLp.setMarginStart(dp(8));
                if (scrollGravity == Gravity.END) lpLp.setMarginEnd(dp(8));
                bottomStackedPrompt = latestOff ? 44 : 90;
            } else {
                lpLp.topMargin = dp(6);
            }
            listFrame.addView(lastPromptBtn, lpLp);
        }

        // The prompt rail: after a tap on the pill, a strip on the right edge with a tick per prompt. Clear of
        // the pill above and of the bottom pills below.
        promptRail = null;
        railFader = null;
        if (!promptOff) {
            promptRail = new PromptRailView(activity, navAccent, muted, configuredFontSizeSp);
            promptRail.setListener(new PromptRailView.Listener() {
                @Override public void onRailTouched() {
                    keepRail();
                }

                @Override public void onPromptPicked(int index) {
                    jumpToPrompt(index);
                }
            });
            promptRail.setVisibility(View.GONE);
            railFader = new ChatNav.Fader(promptRail);
            FrameLayout.LayoutParams railLp = new FrameLayout.LayoutParams(dp(96),
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
            railLp.topMargin = dp(52);
            railLp.bottomMargin = dp(Math.max(56, bottomStackedPrompt + 8));
            listFrame.addView(promptRail, railLp);
        }
        adapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override public void onChanged() {
                onAdapterDataChanged(true);
            }

            @Override public void onItemRangeInserted(int positionStart, int itemCount) {
                onAdapterDataChanged(true);
            }

            @Override public void onItemRangeRemoved(int positionStart, int itemCount) {
                onAdapterDataChanged(true);
            }

            @Override public void onItemRangeMoved(int fromPosition, int toPosition, int itemCount) {
                onAdapterDataChanged(true);
            }

            @Override public void onItemRangeChanged(int positionStart, int itemCount) {
                onAdapterDataChanged(false);
            }
        });

        reconnectBtn = new TextView(activity);
        reconnectBtn.setText("\u21bb  Reconnect");
        reconnectBtn.setTextColor(Color.WHITE);
        reconnectBtn.setTextSize(17f);
        reconnectBtn.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        reconnectBtn.setGravity(Gravity.CENTER);
        reconnectBtn.setPadding(dp(28), 0, dp(28), 0);
        reconnectBtn.setElevation(dp(4));
        reconnectBtn.setContentDescription("Reconnect to the chat hosts");
        reconnectBtn.setVisibility(View.GONE);
        GradientDrawable rcBg = new GradientDrawable();
        rcBg.setCornerRadius(dp(28));
        rcBg.setColor(configuredAccentColor != null ? configuredAccentColor : accent);
        reconnectBtn.setBackground(rcBg);
        reconnectBtn.setOnClickListener(v -> reconnect());
        listFrame.addView(reconnectBtn, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(56), Gravity.CENTER));

        overlay.addView(listFrame, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // A gap between the last message (or the working row) and the composer; messages scroll on behind it
        overlay.setMessages(listFrame, recyclerView, dp(14));

        // Modal / send-error / delivery-warning notice: a card above the composer
        noticeCard = new ChatNoticeCard(activity, surface, fg,
            MaterialColors.getColor(hostFrame, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary));
        warningBar = noticeCard.root;
        LinearLayout.LayoutParams noticeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        noticeLp.setMargins(dp(12), dp(6), dp(12), dp(6));
        // Messages are behind the cards: a tap on one stays on it
        warningBar.setClickable(true);
        overlay.addView(warningBar, noticeLp);

        // An approval without a dialog: the frame of the card that bindApprovalBar puts in
        approvalBar = new LinearLayout(activity);
        approvalBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams approvalLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        approvalLp.setMargins(dp(12), dp(6), dp(12), dp(6));
        // Messages are behind the card: a tap on it stays on it
        approvalBar.setClickable(true);
        overlay.addView(approvalBar, approvalLp);

        // Staged attachments strip
        stagedAttachmentsRow = new LinearLayout(activity);
        stagedAttachmentsRow.setOrientation(LinearLayout.HORIZONTAL);
        stagedAttachmentsRow.setGravity(Gravity.CENTER_VERTICAL);
        stagedAttachmentsRow.setPadding(dp(12), dp(6), dp(12), dp(2));
        stagedAttachmentsRow.setVisibility(View.GONE);
        overlay.addView(stagedAttachmentsRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // The composer: one rounded pill [+ | text field | mic | send] over the messages, the staged
        // attachments strip above it. Swiping up from the composer bar opens the Conversations bottom sheet.
        LinearLayout composer = new LinearLayout(activity) {
            private float downX;
            private float downY;
            private boolean swipedUp;

            @Override
            public boolean onInterceptTouchEvent(android.view.MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        // On the screen: the composer itself moves with the keyboard
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        swipedUp = false;
                        break;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (!swipedUp) {
                            float dx = ev.getRawX() - downX;
                            float dy = ev.getRawY() - downY;
                            boolean inputScrolls = composerInput != null
                                && (composerInput.canScrollVertically(1) || composerInput.canScrollVertically(-1));
                            if (!inputScrolls && dy < -dp(38) && Math.abs(dy) > Math.abs(dx) * 1.4f) {
                                swipedUp = true;
                                openConversationsSheet();
                                return true;
                            }
                        }
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        swipedUp = false;
                        break;
                }
                return super.onInterceptTouchEvent(ev);
            }

            /** What the pill covers is the composer's; beside it a touch goes on to the messages. */
            @android.annotation.SuppressLint("ClickableViewAccessibility")
            @Override
            public boolean onTouchEvent(android.view.MotionEvent ev) {
                return composerBar != null && composerBar.covers(ev.getX() - composerBar.pill.getLeft(),
                    ev.getY() - composerBar.pill.getTop()) || super.onTouchEvent(ev);
            }
        };
        composer.setGravity(Gravity.BOTTOM);

        composerBar = new ChatComposerBar(activity, surface, fg, muted,
            configuredAccentColor != null ? configuredAccentColor : accent, new ChatComposerBar.Listener() {
            @Override public void onAttach() { openAttachmentSheet(); }
            @Override public void onNewConversation() { newConversation(); }
            @Override public void onVoice() { activity.launchChatVoiceInput(); }
            @Override public void onSend() {
                sendComposer();
                if (panelPlace != null) panelPlace.fold();
            }
            @Override public void onStop() { stopActiveAgent(); }
            @Override public void onModel() { openModelSheet(); }
            @Override public void onEffort() { openEffortSheet(); }
        });
        arrangeComposer();
        composerInput = composerBar.input;
        composerBar.setImagesPastedListener(this::stagePastedImages);
        chips = new ChatChips(activity, (id, cb) -> {
            if (client == null) cb.onError("no client");
            else client.loadBitmap("/v1/images/" + id, 160, cb);
        });
        composerChips = chips.attach(composerInput, id -> {
            if (client != null) ChatImageViewerDialog.show(activity, client, "/v1/images/" + id);
        });
        composerBar.setTypography(configuredTypeface, configuredFontSizeSp);
        // Panels (logs the agent follows, diffs, images, files, progress): the header's button leads to them,
        // the open panel's drawer is, where the layout puts it. The drawer follows the overlay's height, which the keyboard shrinks
        panels = new ChatPanels(activity, surface, fg, muted,
            configuredAccentColor != null ? configuredAccentColor : accent, () -> client);
        panels.setTypography(configuredFontSizeSp);
        applyPanelFont();
        panels.setPanelsListener(this::updateBackground);
        panels.setBackAction(this::openActivitySheet);
        overlay.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (panels != null) panels.setOverlayHeightPx(b - t);
        });
        completion = new ChatCompletionController(activity, composerBar, surface, fg, muted,
            new ChatCompletionController.Host() {
                @Override public ChatClient client() { return client; }
                @Override public ChatModels.Session session() { return activeSession; }
                @Override public int accentColor() {
                    Integer agent = activeSession != null ? activeSession.agentColor() : null;
                    return agent != null ? agent : ChatOverlayController.this.accentColor();
                }
            });
        composerBar.setSelectionListener(() -> {
            if (!suppressDraftSync && completion != null) completion.onChanged();
        });
        composerInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                updateComposerMode();
                if (!suppressDraftSync && visible && activeSession != null) {
                    lastLocalEditAtMs = SystemClock.uptimeMillis();
                }
                if (!suppressDraftSync && completion != null) completion.onChanged();
            }
        });
        composer.addView(composerBar.pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));

        overlay.addView(composer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panelPlace = new ChatPanelPlace(overlay, header, listFrame, composer, composerBar, panels);
        panelPlace.setLayout(panelLayout);

        hostFrame.addView(overlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        applyColorsToViews();
    }

    private void openAttachmentSheet() {
        if (composerBar == null) return;
        ChatAttachMenu.show(activity, composerBar.attachBtn, new ChatAttachMenu.Listener() {
            @Override
            public void onTakePhoto() {
                activity.launchChatCameraCapture();
            }

            @Override
            public void onChoosePhoto() {
                activity.launchChatImagePicker();
            }

            @Override
            public void onAttachFile() {
                activity.launchChatFilePicker();
            }
        });
    }

    /**
     * Runs the action bound to a horizontal swipe over the messages (gestures.chat.swipe.*). It only claims a
     * gesture once the finger has moved far enough and clearly more sideways than up or down, before the
     * list starts to scroll, and never one that began in a view which can still scroll that way (a wide code
     * block) or that was held long enough to start selecting text. Taps and vertical scrolls are left alone.
     */
    private final class ConversationSwipeListener implements RecyclerView.OnItemTouchListener {
        private float downX;
        private float downY;
        private boolean tracking;
        private boolean claimed;

        @Override
        public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull android.view.MotionEvent e) {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    tracking = true;
                    claimed = false;
                    break;
                case android.view.MotionEvent.ACTION_POINTER_DOWN:
                    tracking = false;
                    break;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (!tracking || claimed) break;
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    float slop = android.view.ViewConfiguration.get(activity).getScaledTouchSlop();
                    if (e.getEventTime() - e.getDownTime() > android.view.ViewConfiguration.getLongPressTimeout()
                        || (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > slop)) {
                        tracking = false;
                    } else if (Math.abs(dx) > dp(40) && Math.abs(dx) > Math.abs(dy) * 2f) {
                        boolean right = dx > 0;
                        if (activity.getChatSwipeAction(right) == TerminalGestureAction.NONE
                            || startsInScrollableChild(rv, downX, downY, right)) {
                            tracking = false;
                            break;
                        }
                        claimed = true;
                        if (rv.getParent() != null) rv.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    tracking = false;
                    break;
                default:
                    break;
            }
            return false;
        }

        @Override
        public void onTouchEvent(@NonNull RecyclerView rv, @NonNull android.view.MotionEvent e) {
            if (!claimed) return;
            int action = e.getActionMasked();
            float dx = e.getX() - downX;
            if (action == android.view.MotionEvent.ACTION_MOVE) {
                // The list follows the finger, a little behind it, and fades as it goes.
                rv.animate().cancel();
                rv.setTranslationX(dx * 0.6f);
                rv.setAlpha(1f - Math.min(0.5f, Math.abs(dx) / Math.max(1f, rv.getWidth())));
            } else if (action == android.view.MotionEvent.ACTION_UP) {
                claimed = false;
                if (Math.abs(dx) <= dp(72) || !activity.performChatSwipe(dx > 0)) springBack();
            } else if (action == android.view.MotionEvent.ACTION_CANCEL) {
                claimed = false;
                springBack();
            }
        }

        @Override
        public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        }

        /** Whether the view under the point, or a parent up to the list, can still scroll sideways in the direction. */
        private boolean startsInScrollableChild(@NonNull View parent, float x, float y, boolean fingerMovesRight) {
            if (!(parent instanceof ViewGroup)) return false;
            ViewGroup group = (ViewGroup) parent;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float cx = x + group.getScrollX() - child.getLeft();
                float cy = y + group.getScrollY() - child.getTop();
                if (child.getVisibility() != View.VISIBLE || cx < 0 || cy < 0
                    || cx >= child.getWidth() || cy >= child.getHeight()) {
                    continue;
                }
                // A finger moving right scrolls the content to the left, toward negative offsets.
                if (child.canScrollHorizontally(fingerMovesRight ? -1 : 1)) return true;
                return startsInScrollableChild(child, cx, cy, fingerMovesRight);
            }
            return false;
        }
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
