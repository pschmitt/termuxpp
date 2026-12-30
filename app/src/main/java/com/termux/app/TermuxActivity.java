package com.termux.app;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.text.TextUtils;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.ContextMenu;
import android.view.ContextMenu.ContextMenuInfo;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.R;
import com.termux.app.api.file.FileReceiverActivity;
import com.termux.app.crash.CrashReporting;
import com.termux.app.settings.AppAccent;
import com.termux.app.terminal.ExtraKeysBubble;
import com.termux.app.terminal.GesturePill;
import com.termux.app.terminal.ProcessInfo;
import com.termux.app.terminal.TerminalAppearance;
import com.termux.app.terminal.ReportIssueRequest;
import com.termux.app.terminal.TerminalContextMenu;
import com.termux.app.terminal.TermuxActivityRootView;
import com.termux.app.terminal.TermuxContextMenuSheet;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatHostProbe;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatOverlayController;
import com.termux.app.chat.ChatPageController;
import com.termux.app.chat.ChatSurface;
import com.termux.app.chat.ChatSessionHub;
import com.termux.app.chat.ChatShelf;
import com.termux.app.terminal.TmuxAgentStateIcon;
import com.termux.app.terminal.TmuxProgramIcon;
import com.termux.app.terminal.io.ExtraKeysSwipeDetector;
import com.termux.app.terminal.io.ExtraKeysSwipeViewPager;
import com.termux.app.terminal.io.TermuxTerminalExtraKeys;
import dev.pschmitt.termux.shared.activities.ReportActivity;
import dev.pschmitt.termux.shared.activity.ActivityUtils;
import dev.pschmitt.termux.shared.activity.media.AppCompatActivityUtils;
import dev.pschmitt.termux.shared.data.IntentUtils;
import dev.pschmitt.termux.shared.interact.DialogUtils;
import dev.pschmitt.termux.shared.android.PermissionUtils;
import dev.pschmitt.termux.shared.data.DataUtils;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY;
import com.termux.app.activities.SettingsActivity;
import dev.pschmitt.termux.shared.termux.crash.TermuxCrashUtils;
import dev.pschmitt.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import dev.pschmitt.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import com.termux.app.terminal.SessionsListView;
import com.termux.app.terminal.TermuxSessionsListViewController;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.app.terminal.TermuxTerminalViewClient;
import dev.pschmitt.termux.shared.termux.extrakeys.ExtraKeysView;
import dev.pschmitt.termux.shared.termux.interact.TextInputDialogUtils;
import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.TermuxUtils;
import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.theme.TermuxThemeUtils;
import dev.pschmitt.termux.shared.theme.NightMode;
import dev.pschmitt.termux.shared.view.KeyboardUtils;
import dev.pschmitt.termux.shared.view.ViewUtils;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.viewpager.widget.ViewPager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/**
 * A terminal emulator activity.
 * <p/>
 * See
 * <ul>
 * <li>http://www.mongrel-phones.com.au/default/how_to_make_a_local_service_and_bind_to_it_in_android</li>
 * <li>https://code.google.com/p/android/issues/detail?id=6426</li>
 * </ul>
 * about memory leaks.
 */
public final class TermuxActivity extends AppCompatActivity implements ServiceConnection {

    /**
     * The connection to the {@link TermuxService}. Requested in {@link #onCreate(Bundle)} with a call to
     * {@link #bindService(Intent, ServiceConnection, int)}, and obtained and stored in
     * {@link #onServiceConnected(ComponentName, IBinder)}.
     */
    TermuxService mTermuxService;

    /**
     * The {@link TerminalView} shown in  {@link TermuxActivity} that displays the terminal.
     */
    TerminalView mTerminalView;

    /**
     *  The {@link TerminalViewClient} interface implementation to allow for communication between
     *  {@link TerminalView} and {@link TermuxActivity}.
     */
    TermuxTerminalViewClient mTermuxTerminalViewClient;

    /**
     *  The {@link TerminalSessionClient} interface implementation to allow for communication between
     *  {@link TerminalSession} and {@link TermuxActivity}.
     */
    TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;

    /**
     * Termux app shared preferences manager.
     */
    private TermuxAppSharedPreferences mPreferences;

    /**
     * Termux app SharedProperties loaded from termux.properties
     */
    private TermuxAppSharedProperties mProperties;

    /**
     * The root view of the {@link TermuxActivity}.
     */
    TermuxActivityRootView mTermuxActivityRootView;

    /**
     * The space at the bottom of {@link @mTermuxActivityRootView} of the {@link TermuxActivity}.
     */
    View mTermuxActivityBottomSpaceView;

    /**
     * The terminal extra keys view.
     */
    ExtraKeysView mExtraKeysView;

    /**
     * The client for the {@link #mExtraKeysView}.
     */
    TermuxTerminalExtraKeys mTermuxTerminalExtraKeys;

    /**
     * The termux sessions list controller.
     */
    private Sidebar leftSidebar;
    private Sidebar rightSidebar;

    /**
     * The {@link TermuxActivity} broadcast receiver for various things like terminal style configuration changes.
     */
    private final BroadcastReceiver mTermuxActivityBroadcastReceiver = new TermuxActivityBroadcastReceiver();

    /**
     * The last toast shown, used cancel current toast before showing new in {@link #showToast(String, boolean)}.
     */
    Toast mLastToast;

    /**
     * If between onResume() and onStop(). Note that only one session is in the foreground of the terminal view at the
     * time, so if the session causing a change is not in the foreground it should probably be treated as background.
     */
    private boolean mIsVisible;

    /** Extras of an agent notification's intent: the session handle and the tmux window to show. */
    static final String EXTRA_AGENT_SESSION = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.agent_session";
    static final String EXTRA_AGENT_WINDOW = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.agent_window";
    public static final String EXTRA_AGENT_OPEN_CHAT = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.agent_open_chat";
    public static final String EXTRA_AGENT_CHAT_ID = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.agent_chat_id";
    /** The app icon's "New chat" shortcut (res/xml/shortcuts.xml). */
    static final String EXTRA_AGENT_NEW_CHAT = TermuxConstants.TERMUX_PACKAGE_NAME + ".app.agent_new_chat";
    private static final int REQUEST_CHAT_IMAGE_PICK = 4107;
    private static final int REQUEST_CHAT_FILE_PICK = 4108;
    private static final int REQUEST_CHAT_VOICE_INPUT = 4109;
    private static final int REQUEST_CHAT_CAMERA_CAPTURE = 4110;
    private static final int REQUEST_CHAT_CAMERA_PERMISSION = 4116;
    @Nullable private android.net.Uri pendingChatCameraUri;
    /** The Chat View in use: {@link #nativeChat} or {@link #pageChat}. */
    @Nullable private ChatSurface chatOverlay;
    @Nullable private ChatOverlayController nativeChat;
    @Nullable private ChatPageController pageChat;
    /** Chosen where the page could not be shown, until the app is opened anew. */
    private boolean nativeChatForNow;
    /** The setting asks for the page, and it was said why it is not shown. */
    private boolean toldNoChatPage;
    private boolean unfinishedChatPagePosted;

    /**
     * If onResume() was called after onCreate().
     */
    private boolean mIsOnResumeAfterOnCreate = false;

    /**
     * If activity was restarted like due to call to {@link #recreate()} after receiving
     * {@link TERMUX_ACTIVITY#ACTION_RELOAD_STYLE}, system dark night mode was changed or activity
     * was killed by android.
     */
    private boolean mIsActivityRecreated = false;

    /**
     * The {@link TermuxActivity} is in an invalid state and must not be run.
     */
    private boolean mIsInvalidState;

    private int mNavBarHeight;
    /** What the system's bars cover, see {@link #setBars}. */
    @NonNull private Insets mBars = Insets.NONE;

    /** Whether the soft keyboard is visible, from the window insets (extra-keys-auto-hide). */
    private boolean mSoftKeyboardVisible;

    private float mTerminalToolbarDefaultHeight;


    private static final String ARG_TERMINAL_TOOLBAR_TEXT_INPUT = "terminal_toolbar_text_input";
    private static final String ARG_ACTIVITY_RECREATED = "activity_recreated";

    private static final String LOG_TAG = "TermuxActivity";

    /** The terminal context menu bottom sheet while it is showing. */
    private android.app.Dialog mContextSheetDialog;

    private AlertDialog sessionSwitcher;
    private AlertDialog tmuxSwitcher;
    private CommandPalette palette;
    private final Set<String> collapsedTmuxSessions = new HashSet<>();
    private SidebarKeyboard sidebarKeyboard;
    private String appAccent;
    private static boolean pendingPropertiesReload;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        Logger.logDebug(LOG_TAG, "onCreate");
        mIsOnResumeAfterOnCreate = true;

        if (savedInstanceState != null)
            mIsActivityRecreated = savedInstanceState.getBoolean(ARG_ACTIVITY_RECREATED, false);

        // Delete ReportInfo serialized object files from cache older than 14 days
        ReportActivity.deleteReportInfoFilesOlderThanXDays(this, 14, false);

        // Load Termux app SharedProperties from disk
        mProperties = TermuxAppSharedProperties.getProperties();
        reloadProperties();

        setActivityTheme();

        super.onCreate(savedInstanceState);

        appAccent = AppAccent.get(this);
        AppAccent.apply(this, appAccent);
        setContentView(R.layout.activity_termux);
        reachUnderBars();
        configureSessionShelf();

        // Load termux shared preferences
        // This will also fail if TermuxConstants.TERMUX_PACKAGE_NAME does not equal applicationId
        mPreferences = TermuxAppSharedPreferences.build(this, true);
        if (mPreferences == null) {
            // An AlertDialog should have shown to kill the app, so we don't continue running activity code
            mIsInvalidState = true;
            return;
        }

        setMargins();

        mTermuxActivityRootView = findViewById(R.id.activity_termux_root_view);
        mTermuxActivityRootView.setActivity(this);
        mTermuxActivityBottomSpaceView = findViewById(R.id.activity_termux_bottom_space_view);
        mTermuxActivityRootView.setOnApplyWindowInsetsListener(new TermuxActivityRootView.WindowInsetsListener());

        View content = findViewById(android.R.id.content);
        content.setOnApplyWindowInsetsListener((v, insets) -> {
            mNavBarHeight = insets.getSystemWindowInsetBottom();
            return insets;
        });
        // extra-keys-auto-hide: the keyboard showing or hiding resizes the window. The root
        // insets carry its real state; the insets a view receives may be consumed already.
        content.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(content);
            if (rootInsets == null) return;
            boolean keyboard = rootInsets.isVisible(WindowInsetsCompat.Type.ime());
            if (keyboard != mSoftKeyboardVisible) {
                mSoftKeyboardVisible = keyboard;
                // The keyboard opening is activity: the extra keys hidden for inactivity come back.
                if (keyboard) onExtraKeysActivity();
                applyTerminalToolbarVisibility();
            }
        });

        if (mProperties.isUsingFullScreen()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }

        setTermuxTerminalViewAndClients();

        setTerminalToolbarView(savedInstanceState);

        registerForContextMenu(mTerminalView);
        mTerminalView.setContextMenuPresenter(view -> showTerminalContextSheet());

        FileReceiverActivity.updateFileReceiverActivityComponentsState(this);

        try {
            // Start the {@link TermuxService} and make it run regardless of who is bound to it
            Intent serviceIntent = new Intent(this, TermuxService.class);
            startService(serviceIntent);

            // Attempt to bind to the service, this will call the {@link #onServiceConnected(ComponentName, IBinder)}
            // callback if it succeeds.
            if (!bindService(serviceIntent, this, 0))
                throw new RuntimeException("bindService() failed");
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG,"TermuxActivity failed to start TermuxService", e);
            Logger.showToast(this,
                getString(e.getMessage() != null && e.getMessage().contains("app is in background") ?
                    R.string.error_termux_service_start_failed_bg : R.string.error_termux_service_start_failed_general),
                true);
            mIsInvalidState = true;
            return;
        }

        // Send the {@link TermuxConstants#BROADCAST_TERMUX_OPENED} broadcast to notify apps that Termux
        // app has been opened.
        TermuxUtils.sendTermuxOpenedBroadcast(this);
    }

    @Override
    public void onStart() {
        super.onStart();

        Logger.logDebug(LOG_TAG, "onStart");

        if (mIsInvalidState) return;

        mIsVisible = true;
        if (mTermuxService != null) mTermuxService.onAppVisibilityChanged(true);
        refreshDaemonNotifications();
        // The live agent session lists of the connected hosts, for the Chat View and the palette.
        ChatSessionHub.get().start(ChatSessionHub.ON_SCREEN,
            mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL,
            mProperties != null ? mProperties.getChatToken() : null);
        // Back on screen: the extra keys show and the inactivity timer starts over.
        onExtraKeysActivity();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onStart();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onStart();

        if (mPreferences.isTerminalMarginAdjustmentEnabled())
            addTermuxActivityRootViewGlobalLayoutListener();

        registerTermuxActivityBroadcastReceiver();
        // Once the start is over
        if (ChatPageController.isUnfinished(this) && !unfinishedChatPagePosted) {
            unfinishedChatPagePosted = true;
            getWindow().getDecorView().postDelayed(this::finishChatPage, 3000);
        }
    }

    @Override
    public void onResume() {
        super.onResume();

        Logger.logVerbose(LOG_TAG, "onResume");

        if (mIsInvalidState) return;
        if (!AppAccent.get(this).equals(appAccent)) {
            recreate();
            return;
        }
        if (pendingPropertiesReload) {
            reloadActivityStyling(true);
            return;
        }

        if (pageChat != null) pageChat.onResume();

        // Returning from a permission prompt or settings page: let the guest see the result.
        if (mTermuxService != null) mTermuxService.refreshPermissionState();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onResume();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onResume();

        // Check if a crash happened on last run of the app or if a plugin crashed and show a
        // notification with the crash details if it did
        TermuxCrashUtils.notifyAppCrashFromCrashLogFile(this, LOG_TAG);

        // Settings > Report issue brings the terminal back and asks it to run the usual Report issue flow, which
        // reports the current session. It asks for consent first and the request only exists for a short time.
        if (mTermuxTerminalViewClient != null && getCurrentSession() != null && ReportIssueRequest.consume())
            mTermuxTerminalViewClient.reportIssueFromTranscript();

        mIsOnResumeAfterOnCreate = false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (pageChat != null) pageChat.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();

        Logger.logDebug(LOG_TAG, "onStop");

        if (mIsInvalidState) return;

        mIsVisible = false;
        if (mTermuxService != null) mTermuxService.onAppVisibilityChanged(false);
        ChatSessionHub.get().stop(ChatSessionHub.ON_SCREEN);
        getWindow().getDecorView().removeCallbacks(mHideIdleExtraKeys);

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onStop();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onStop();

        removeTermuxActivityRootViewGlobalLayoutListener();

        unregisterTermuxActivityBroadcastReceiver();
        getDrawer().closeDrawers();
    }

    @Override
    public void onDestroy() {
        ChatSessionHub.get().removeListener(sidebarHubListener);
        getWindow().getDecorView().removeCallbacks(refreshSidebars);
        if (tmuxSwitcher != null) tmuxSwitcher.dismiss();
        if (nativeChat != null) nativeChat.destroy();
        if (pageChat != null) pageChat.destroy();
        if (mContextSheetDialog != null) mContextSheetDialog.dismiss();
        leftSidebar.dismissDialogs();
        rightSidebar.dismissDialogs();
        super.onDestroy();

        Logger.logDebug(LOG_TAG, "onDestroy");

        if (mIsInvalidState) return;

        if (mTermuxService != null) {
            // Do not leave service and session clients with references to activity, but only
            // ours: a newer activity may already have connected (recreation, relaunch).
            mTermuxService.unsetTermuxTerminalSessionClient(mTermuxTerminalSessionActivityClient);
            mTermuxService = null;
        }

        try {
            unbindService(this);
        } catch (Exception e) {
            // ignore.
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle savedInstanceState) {
        Logger.logVerbose(LOG_TAG, "onSaveInstanceState");

        super.onSaveInstanceState(savedInstanceState);
        saveTerminalToolbarTextInput(savedInstanceState);
        savedInstanceState.putBoolean(ARG_ACTIVITY_RECREATED, true);
    }





    /**
     * Part of the {@link ServiceConnection} interface. The service is bound with
     * {@link #bindService(Intent, ServiceConnection, int)} in {@link #onCreate(Bundle)} which will cause a call to this
     * callback method.
     */
    @Override
    public void onServiceConnected(ComponentName componentName, IBinder service) {
        Logger.logDebug(LOG_TAG, "onServiceConnected");

        mTermuxService = ((TermuxService.LocalBinder) service).service;
        // Visible before the service was bound: the saving that its start assumed is over
        if (mIsVisible) mTermuxService.onAppVisibilityChanged(true);
        mTermuxService.onChatViewVisibilityChanged(chatOverlay != null && chatOverlay.isVisible());
        mTermuxTerminalSessionActivityClient.applyPaletteToSessions();

        setTermuxSessionsListView();

        final Intent intent = getIntent();
        setIntent(null);

        if (mTermuxService.isTermuxSessionsEmpty()) {
            if (mIsVisible) {
                TermuxInstaller.setupBootstrapIfNeeded(TermuxActivity.this, () -> {
                    if (mTermuxService == null) return; // Activity might have been destroyed.
                    try {
                        boolean launchFailsafe = false;
                        if (intent != null && intent.getExtras() != null) {
                            launchFailsafe = intent.getExtras().getBoolean(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false);
                        }
                        // The startup command is for this first session only, and never for a failsafe one.
                        String startup = mProperties.getStartupCommand();
                        List<TermuxSharedProperties.SessionBookmark> autostart = new ArrayList<>();
                        if (!launchFailsafe)
                            for (TermuxSharedProperties.SessionBookmark bookmark : mProperties.getSessionBookmarks())
                                if (bookmark.autostart) autostart.add(bookmark);
                        if (!launchFailsafe && startup != null)
                            mTermuxTerminalSessionActivityClient.addStartupSession(startup);
                        else if (autostart.isEmpty())
                            mTermuxTerminalSessionActivityClient.addNewSession(launchFailsafe, null);
                        // sessions.bookmarks with autostart; without a startup command the first is shown.
                        for (int i = 0; i < autostart.size(); i++)
                            openSessionBookmark(autostart.get(i), i == 0 && startup == null);
                        if (!launchFailsafe && mProperties.isStartupViewChat())
                            getWindow().getDecorView().post(() -> openChatViewForSession(null, null));
                    } catch (WindowManager.BadTokenException e) {
                        // Activity finished - ignore.
                    }
                });
            } else {
                // The service connected while not in foreground - just bail out.
                finishActivityIfNotFinishing();
            }
        } else {
            // If termux was started from launcher "New session" shortcut and activity is recreated,
            // then the original intent will be re-delivered, resulting in a new session being re-added
            // each time.
            if (!mIsActivityRecreated && intent != null && Intent.ACTION_RUN.equals(intent.getAction())) {
                // Android 7.1 app shortcut from res/xml/shortcuts.xml.
                boolean isFailSafe = intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false);
                mTermuxTerminalSessionActivityClient.addNewSession(isFailSafe, null);
            } else {
                mTermuxTerminalSessionActivityClient.setCurrentSession(mTermuxTerminalSessionActivityClient.getCurrentStoredSessionOrLast());
            }
        }

        // Update the {@link TerminalSession} and {@link TerminalEmulator} clients.
        mTermuxService.setTermuxTerminalSessionClient(mTermuxTerminalSessionActivityClient);
        openAgentWindow(intent);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // A browser hands over the sign-in of the Chat View's page
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            if (pageChat != null) pageChat.signedIn(intent.getData());
            return;
        }
        mTookNewIntent = true;
        // Not bound yet: onServiceConnected takes it
        if (mTermuxService == null) setIntent(intent);
        openAgentWindow(intent);
    }

    /** What another app shared, or the "New chat" shortcut. Not again when the activity is recreated or reopened. */
    private boolean openShareOrNewChat(@NonNull Intent intent) {
        com.termux.app.chat.ChatShare share = com.termux.app.chat.ChatShare.from(intent, getPackageName());
        boolean newChat = intent.getBooleanExtra(EXTRA_AGENT_NEW_CHAT, false);
        if (share == null && !newChat) return false;
        if (mIsActivityRecreated && !mTookNewIntent
            || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return true;
        ChatSurface overlay = prepareChatOverlay();
        if (overlay == null) return true;
        String url = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String token = mProperties != null ? mProperties.getChatToken() : null;
        if (share != null) overlay.receiveShare(share, url, token);
        else overlay.showNewConversation(url, token);
        return true;
    }

    /** An intent came to the running activity: it is new, also when the activity was recreated before. */
    private boolean mTookNewIntent;

    /** Show the session and tmux window of a tapped agent notification. */
    private void openAgentWindow(@Nullable Intent intent) {
        if (intent == null || mTermuxService == null) return;
        if (openShareOrNewChat(intent)) return;
        String handle = intent.getStringExtra(EXTRA_AGENT_SESSION);
        String window = intent.getStringExtra(EXTRA_AGENT_WINDOW);
        boolean openChat = intent.getBooleanExtra(EXTRA_AGENT_OPEN_CHAT, false);
        String chatId = intent.getStringExtra(EXTRA_AGENT_CHAT_ID);
        if (handle == null) {
            // A notification from a daemon's event stream names a conversation, not a terminal.
            if (openChat && chatId != null) openChatViewForSession(chatId, window);
            return;
        }
        TerminalSession session = mTermuxService.getTerminalSessionForHandle(handle);
        // A program's notification (OSC 99) was tapped: report it once, not again when the activity is
        // recreated with the same intent.
        String notificationTag = intent.getStringExtra(TerminalNotifications.EXTRA_TAG);
        if (notificationTag != null) {
            intent.removeExtra(TerminalNotifications.EXTRA_TAG);
            mTermuxService.onTerminalNotificationOpened(notificationTag);
        }
        if (session != null) {
            // onStart, which follows when the app was in the background, restores the stored session.
            mTermuxTerminalSessionActivityClient.setCurrentSession(session);
            mTermuxTerminalSessionActivityClient.setCurrentStoredSession();
            // When opening straight into Chat View, do not switch the active tmux window yet;
            // the window and pane will be focused only if the user switches from Chat -> Terminal.
            if (window != null && !openChat) mTermuxService.selectTmuxWindow(session, window);
        }
        if (openChat) {
            openChatViewForSession(chatId, window);
        }
    }

    /** How long a host's ssh session counts as still connecting. */
    private static final long CHAT_HOST_CONNECT_MS = 45_000;
    private static final int CHAT_PROBE_TIMEOUT_MS = 1500;
    /** Least time between two automatic reconnects of a host with a stale socket ({@code uptimeMillis}). */
    private static final long CHAT_RECONNECT_BACKOFF_MS = 60_000;
    private final java.util.Map<String, Long> mChatReconnectAt = new java.util.HashMap<>();
    /** Hosts whose session the user closed: not connected again until asked to. */
    private final java.util.Set<String> mChatHostsClosed = new java.util.HashSet<>();
    /** Hosts this app connected (bookmarks, the Chat View): the only ones it connects again by itself. */
    private final java.util.Set<String> mChatHostsKnown = new java.util.HashSet<>();

    /** The path of the Chat View socket the ssh configuration forwards for {@code host}. */
    @NonNull
    private static java.io.File chatSocketFor(@NonNull String host) {
        return new java.io.File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH, "tpp-chatd-" + host + ".sock");
    }

    /** The colour of the bookmark a session named {@code name} was opened from, or {@code null}. */
    @Nullable
    public Integer getSessionBookmarkColor(@Nullable String name) {
        TermuxSharedProperties.SessionBookmark bookmark = mProperties != null ? mProperties.getSessionBookmark(name) : null;
        return bookmark != null ? bookmark.color : null;
    }

    /** The hosts of the bookmarks that connect one ({@code sessions.bookmarks} entries with a host). */
    @NonNull
    public List<String> getBookmarkChatHosts() {
        List<String> hosts = new ArrayList<>();
        for (TermuxSharedProperties.SessionBookmark bookmark : getSessionBookmarks())
            if (bookmark.host != null && bookmark.autostart && !hosts.contains(bookmark.host)) hosts.add(bookmark.host);
        return hosts;
    }

    /** The hosts whose connecting session this activity started and whose chat socket is not there yet. */
    @NonNull
    public List<String> getConnectingChatHosts() {
        List<String> hosts = new ArrayList<>();
        if (mTermuxService == null) return hosts;
        java.io.File[] files = new java.io.File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH).listFiles(
            (dir, name) -> name.startsWith("tpp-chatd-") && name.endsWith(".sock"));
        java.util.Set<String> candidates = new java.util.LinkedHashSet<>(getBookmarkChatHosts());
        if (files != null) for (java.io.File f : files)
            candidates.add(f.getName().substring("tpp-chatd-".length(), f.getName().length() - ".sock".length()));
        // The socket file may be stale, so a running session decides, not the file
        for (String host : candidates) if (isChatHostConnecting(host)) hosts.add(host);
        return hosts;
    }

    /** The bookmarked sessions of {@code sessions.bookmarks}, for the command palette. */
    @NonNull
    public List<TermuxSharedProperties.SessionBookmark> getSessionBookmarks() {
        return mProperties != null ? mProperties.getSessionBookmarks() : new ArrayList<>();
    }

    /**
     * Open a bookmarked session. One that connects a host goes through {@link #startChatHostSession}, so the Chat
     * View knows the host is connecting and does not open a second connection.
     */
    @Nullable
    public TerminalSession openSessionBookmark(@NonNull TermuxSharedProperties.SessionBookmark bookmark, boolean show) {
        if (mTermuxService == null) return null;
        if (bookmark.host != null) {
            mChatHostsClosed.remove(bookmark.host);
            startChatHostSession(bookmark.host, bookmark.command, bookmark.name, show, null);
            return null;
        }
        TermuxSession session = mTermuxService.createStartupSession(bookmark.command,
            mProperties.getDefaultWorkingDirectory(), bookmark.name);
        if (session == null) return null;
        if (show) mTermuxTerminalSessionActivityClient.setCurrentSession(session.getTerminalSession());
        else startInBackground(session.getTerminalSession());
        return session.getTerminalSession();
    }

    /**
     * Start a session that is not shown. A session's process starts when a terminal view first sizes it, so one
     * that is never shown would wait until it is: give it the shown terminal's size (80x24 before that has one)
     * once the current layout is done. Showing it later resizes it as usual.
     */
    private void startInBackground(@NonNull TerminalSession session) {
        getWindow().getDecorView().post(() -> {
            if (session.getEmulator() != null) return;
            TerminalSession current = getCurrentSession();
            com.termux.terminal.TerminalEmulator shown = current != null ? current.getEmulator() : null;
            int columns = shown != null ? shown.mColumns : 80;
            int rows = shown != null ? shown.mRows : 24;
            session.updateSize(columns, rows, 0, 0);
        });
    }

    /**
     * Start a session connecting {@code host}: the host's bookmark when there is one, else
     * {@code sessions.chat.connect-command} (default {@code ssh HOST}). {@code done} gets true when the host is
     * connected or being connected, false when nothing could be started.
     */
    private void startChatHostSession(@NonNull String host, boolean show, @Nullable java.util.function.Consumer<Boolean> done) {
        if (mProperties == null) {
            if (done != null) done.accept(false);
            return;
        }
        for (TermuxSharedProperties.SessionBookmark bookmark : mProperties.getSessionBookmarks())
            if (host.equals(bookmark.host)) {
                startChatHostSession(host, bookmark.command, bookmark.name, show, done);
                return;
            }
        String command = mProperties.getChatConnectCommand(host);
        if (command == null) {
            if (done != null) done.accept(false);
            return;
        }
        startChatHostSession(host, command, host, show, done);
    }

    /**
     * Connect {@code host} by running {@code command} (in the login shell, which takes over when it ends). The
     * socket is probed first, off the main thread: one that answers means the host is connected, and no second
     * session is started (nor its socket deleted); a session still connecting is waited for; only a socket nobody
     * listens on is deleted as stale. See {@link ChatHostProbe#decide}. It becomes the current session only
     * when {@code show} is set.
     */
    private void startChatHostSession(@NonNull String host, @NonNull String command, @NonNull String name,
                                      boolean show, @Nullable java.util.function.Consumer<Boolean> done) {
        if (mTermuxService == null || !TermuxSharedProperties.isSafeSshHost(host)) {
            if (done != null) done.accept(false);
            return;
        }
        java.io.File socket = chatSocketFor(host);
        new Thread(() -> {
            ChatHostProbe.Result probe = ChatHostProbe.probe(socket, CHAT_PROBE_TIMEOUT_MS);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || mTermuxService == null) return;
                ChatHostProbe.Action action = ChatHostProbe.decide(probe, isChatHostConnecting(host));
                TerminalSession running = mTermuxService.getChatHostSession(host);
                switch (action) {
                    case CONNECTED:
                        if (chatOverlay != null) chatOverlay.onHostConnected();
                        // fall through
                    case WAIT:
                        if (show && running != null) mTermuxTerminalSessionActivityClient.setCurrentSession(running);
                        if (done != null) done.accept(true);
                        return;
                    case DELETE_STALE_AND_START:
                        if (!socket.delete()) Logger.logDebug(LOG_TAG, "Could not remove stale chat socket " + socket);
                        break;
                    default:
                        break;
                }
                TermuxSession session = mTermuxService.createStartupSession(command,
                    mProperties.getDefaultWorkingDirectory(), name);
                if (session == null) {
                    if (done != null) done.accept(false);
                    return;
                }
                TerminalSession terminalSession = session.getTerminalSession();
                mTermuxService.registerChatHostSession(host, terminalSession);
                mChatHostsKnown.add(host);
                if (show) mTermuxTerminalSessionActivityClient.setCurrentSession(terminalSession);
                else startInBackground(terminalSession);
                // A Chat View that is waiting for a host picks it up once its socket answers.
                waitForChatSocket(host, CHAT_HOST_CONNECT_MS, endpoint -> {
                    if (chatOverlay != null) chatOverlay.onHostConnected();
                });
                if (done != null) done.accept(true);
            });
        }, "chat-host-probe").start();
    }

    /**
     * The session that connected {@code host} ended. Its ssh runs in a login shell that takes over when ssh ends,
     * so the session only ends when the user closes it: do not connect again (a dropped connection leaves the
     * shell and is recovered by {@link #recoverStaleChatHosts}). A socket nobody listens on any more goes away.
     */
    public void onChatHostSessionExited(@NonNull String host) {
        mChatHostsClosed.add(host);
        java.io.File socket = chatSocketFor(host);
        new Thread(() -> {
            if (ChatHostProbe.probe(socket, CHAT_PROBE_TIMEOUT_MS) == ChatHostProbe.Result.REFUSED
                && !socket.delete()) Logger.logDebug(LOG_TAG, "Could not remove stale chat socket " + socket);
            runOnUiThread(() -> {
                if (chatOverlay != null) chatOverlay.onHostsChanged();
            });
        }, "chat-host-closed").start();
    }

    /**
     * Looks for chat sockets that are there but that nobody listens on, and connects those hosts again (at most
     * once a minute per host). Cheap when there are none. Call when a host cannot be reached.
     */
    public void recoverStaleChatHosts() {
        java.io.File[] files = new java.io.File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH).listFiles(
            (dir, name) -> name.startsWith("tpp-chatd-") && name.endsWith(".sock"));
        if (files == null) return;
        for (java.io.File f : files)
            recoverChatHost(f.getName().substring("tpp-chatd-".length(), f.getName().length() - ".sock".length()), false);
    }

    private void recoverChatHost(@NonNull String host, boolean sessionEnded) {
        if (mTermuxService == null || !TermuxSharedProperties.isSafeSshHost(host)) return;
        // Only hosts this app connected, and not those the user closed: a socket some other ssh left behind
        // (say an alias of a host) is not a host to open a session for.
        if (mChatHostsClosed.contains(host)) return;
        if (!mChatHostsKnown.contains(host) && !getBookmarkChatHosts().contains(host)) return;
        java.io.File socket = chatSocketFor(host);
        new Thread(() -> {
            ChatHostProbe.Result probe = ChatHostProbe.probe(socket, CHAT_PROBE_TIMEOUT_MS);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || mTermuxService == null) return;
                if (chatOverlay != null && sessionEnded) chatOverlay.onHostsChanged();
                if (probe != ChatHostProbe.Result.REFUSED || isChatHostConnecting(host)) return;
                Long last = mChatReconnectAt.get(host);
                long now = android.os.SystemClock.uptimeMillis();
                if (last != null && now - last < CHAT_RECONNECT_BACKOFF_MS) return;
                mChatReconnectAt.put(host, now);
                // startChatHostSession probes again, deletes the stale file and starts ssh
                startChatHostSession(host, false, null);
                if (chatOverlay != null) chatOverlay.onHostsChanged();
            });
        }, "chat-host-recover").start();
    }

    /** Receives the endpoint URL of a host's Chat View socket, or {@code null} when it did not appear in time. */
    public interface ChatHostConnectCallback {
        void onResult(@Nullable String endpointUrl);
    }

    /**
     * Connect the Chat View to {@code host}: open an ssh session to it in the background (unless the host is
     * connected or a session is running) and report the forwarded socket once it answers.
     */
    public void connectChatHost(@NonNull String host, @NonNull ChatHostConnectCallback callback) {
        if (!TermuxSharedProperties.isSafeSshHost(host)) {
            callback.onResult(null);
            return;
        }
        mChatHostsClosed.remove(host);
        startChatHostSession(host, false, ok -> {
            if (!ok) callback.onResult(null);
            else waitForChatSocket(host, 30_000, callback);
        });
    }

    /** Show the terminal instead of the Chat View, if that is open. */
    public void hideChatView() {
        if (chatOverlay != null && chatOverlay.isVisible()) chatOverlay.hideWithoutFocusing();
    }

    /** A new session on the phone, from the Chat View. */
    public void openTerminalOnPhone() {
        if (chatOverlay != null) chatOverlay.hideWithoutFocusing();
        mTermuxTerminalSessionActivityClient.addNewSession(false, null);
    }

    /**
     * A terminal in {@code cwd} on {@code host}, from the Chat View: a window in the tmux that a terminal here is
     * attached to, else a session of its own over ssh (also when the host's daemon cannot open windows yet).
     */
    public void openTerminalOn(@NonNull String host, @NonNull ChatClient client, @NonNull String cwd) {
        TerminalSession attached = null;
        String pane = null;
        for (int i = 0; mTermuxService != null && i < mTermuxService.getTermuxSessionsSize(); i++) {
            TermuxSession termuxSession = mTermuxService.getTermuxSession(i);
            TerminalSession session = termuxSession == null ? null : termuxSession.getTerminalSession();
            String[] context = mTermuxService.getTmuxPaneContext(session);
            if (context == null || !SidebarModel.sameHost(context[0], host)) continue;
            // The shown terminal wins over others attached to the same host
            if (attached != null && session != getCurrentSession()) continue;
            attached = session;
            pane = context[1];
        }
        if (attached == null) {
            openSshTerminal(host, cwd);
            return;
        }
        TerminalSession target = attached;
        client.createWindow(cwd, pane, new ChatClient.Callback<String>() {
            @Override
            public void onSuccess(String windowId) {
                if (isFinishing() || isDestroyed() || mTermuxService == null) return;
                if (!target.isRunning()) {
                    openSshTerminal(host, cwd);
                    return;
                }
                // tmux already shows the window in every terminal attached to that session
                if (chatOverlay != null) chatOverlay.hideWithoutFocusing();
                mTermuxTerminalSessionActivityClient.setCurrentSession(target);
            }

            @Override
            public void onNotFound(@NonNull String body, @NonNull String message) {
                if (!isFinishing() && !isDestroyed()) openSshTerminal(host, cwd);
            }

            @Override
            public void onError(@NonNull String message) {
                if (!isFinishing() && !isDestroyed()) Toast.makeText(TermuxActivity.this,
                    getString(R.string.ui_new_terminal_failed, host, message), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void openSshTerminal(@NonNull String host, @NonNull String cwd) {
        if (mTermuxService == null) return;
        TermuxSession session = TermuxSharedProperties.isSafeSshHost(host) ? mTermuxService.createStartupSession(
            SshTerminal.command(host, cwd), mProperties.getDefaultWorkingDirectory(), host) : null;
        if (session == null) {
            Toast.makeText(this, getString(R.string.ui_new_not_connected, host), Toast.LENGTH_LONG).show();
            return;
        }
        if (chatOverlay != null) chatOverlay.hideWithoutFocusing();
        mTermuxTerminalSessionActivityClient.setCurrentSession(session.getTerminalSession());
    }

    /** Whether an ssh session started for {@code host} is still running and within its connect time. */
    private boolean isChatHostConnecting(@NonNull String host) {
        return mTermuxService != null && mTermuxService.isChatHostConnecting(host, CHAT_HOST_CONNECT_MS);
    }

    /** Waits until the socket of {@code host} answers (not just exists: a file may be left from before). */
    private void waitForChatSocket(@NonNull String host, long timeoutMs, @NonNull ChatHostConnectCallback callback) {
        java.io.File socket = chatSocketFor(host);
        long deadline = android.os.SystemClock.uptimeMillis() + timeoutMs;
        new Thread(() -> {
            boolean answers = false;
            while (!answers && android.os.SystemClock.uptimeMillis() < deadline && !isFinishing() && !isDestroyed()) {
                answers = ChatHostProbe.probe(socket, CHAT_PROBE_TIMEOUT_MS) == ChatHostProbe.Result.ANSWERS;
                if (!answers) {
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            boolean found = answers;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                callback.onResult(found ? "unix://" + socket.getAbsolutePath() : null);
            });
        }, "chat-host-wait").start();
    }

    /** The agent conversations of every connected chat daemon, for the command palette. */
    public void discoverChatConversations(@NonNull ChatClient.Callback<ChatClient.DiscoveryResult> callback) {
        String url = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String token = mProperties != null ? mProperties.getChatToken() : null;
        ChatClient.discoverAllSessions(url, token, true, callback);
    }

    /** Whether the Chat View is on screen and shows the conversation of a pane of a host. */
    public boolean isChatConversationOnScreen(@Nullable String host, @NonNull String paneId) {
        return mIsVisible && chatOverlay != null && chatOverlay.shows(host, paneId);
    }

    /** Whether the Chat View is on screen, covering the terminal. */
    public boolean isChatViewShowing() {
        return mIsVisible && chatOverlay != null && chatOverlay.isVisible();
    }

    /** What is on screen changed (the Chat View's conversation, or the app came back): withdraw notifications. */
    public void refreshDaemonNotifications() {
        if (mTermuxService != null) mTermuxService.refreshDaemonNotifications();
    }

    public void openChatViewForSession(@Nullable String chatSessionId, @Nullable String windowId) {
        if (mIsInvalidState || isFinishing() || isDestroyed()) return;
        ChatSurface overlay = prepareChatOverlay();
        if (overlay == null) return;
        String url = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String token = mProperties != null ? mProperties.getChatToken() : null;
        overlay.showForSession(url, token, chatSessionId, windowId);
    }

    @Override
    public void onServiceDisconnected(ComponentName name) {
        Logger.logDebug(LOG_TAG, "onServiceDisconnected");

        // Respect being stopped from the {@link TermuxService} notification action.
        finishActivityIfNotFinishing();
    }






    private void reloadProperties() {
        mProperties.loadTermuxPropertiesFromDisk();
        CrashReporting.refresh(this);
        pendingPropertiesReload = false;
        refreshDaemonNotifications();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onReloadProperties();
    }



    private void setActivityTheme() {
        // Update NightMode.APP_NIGHT_MODE
        TermuxThemeUtils.setAppNightMode(mProperties.getNightMode());

        // Set activity night mode. If NightMode.SYSTEM is set, then android will automatically
        // trigger recreation of activity when uiMode/dark mode configuration is changed so that
        // day or night theme takes affect.
        AppCompatActivityUtils.setNightMode(this, NightMode.getAppNightMode().getName(), true);
    }

    /** The terminal's margins. The Chat View reaches the edges: under it the terminal has them itself, and keeps its size. */
    private void setMargins() {
        RelativeLayout relativeLayout = findViewById(R.id.activity_termux_root_relative_layout);
        View terminal = findViewById(R.id.terminal_view);
        int horizontal = (int) ViewUtils.dpToPx(this, mProperties.getTerminalMarginHorizontal());
        int vertical = (int) ViewUtils.dpToPx(this, mProperties.getTerminalMarginVertical());
        if (isChatShown()) {
            ViewUtils.setLayoutMarginsInPixels(relativeLayout, 0, 0, 0, 0);
            ViewUtils.setLayoutMarginsInPixels(terminal, horizontal + mBars.left, vertical + mBars.top,
                horizontal + mBars.right, vertical + mBars.bottom);
        } else {
            ViewUtils.setLayoutMarginsInPixels(relativeLayout, horizontal, vertical, horizontal, vertical);
            ViewUtils.setLayoutMarginsInPixels(terminal, 0, 0, 0, 0);
        }
    }

    private boolean isChatShown() {
        return chatOverlay != null && chatOverlay.isVisible();
    }

    /** Whether what is shown goes on under the system's bars, and keeps what matters clear of them itself. */
    public boolean reachesUnderBars() {
        return isChatShown() && chatOverlay.reachesUnderBars();
    }

    /** What the system's bars cover of the window's content; nothing while its root view keeps clear of them. */
    public void setBars(@NonNull Insets bars) {
        if (bars.equals(mBars)) return;
        mBars = bars;
        setMargins();
        if (chatOverlay != null) chatOverlay.setBars(bars);
        if (leftSidebar != null) leftSidebar.setBars(bars);
        if (rightSidebar != null) rightSidebar.setBars(bars);
    }

    /**
     * The window reaches under the system's bars, which show its background: the theme's translucent bars do that as
     * well, but always have white icons, and a shade of their own on some versions.
     */
    @SuppressWarnings("deprecation")
    private void reachUnderBars() {
        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
            | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT);
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        View decor = window.getDecorView();
        decor.setSystemUiVisibility(decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** The window's background, which is that of the system's bars too: the Chat View's while it is shown, else the terminal's. */
    public void paintWindow() {
        Integer color = isChatShown() ? Integer.valueOf(chatOverlay.background())
            : mTermuxTerminalSessionActivityClient == null ? null : mTermuxTerminalSessionActivityClient.getBackgroundColor();
        if (color == null) return;
        View decor = getWindow().getDecorView();
        decor.setBackgroundColor(color);
        boolean light = ColorUtils.calculateLuminance(color) > 0.5;
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), decor);
        bars.setAppearanceLightStatusBars(light);
        bars.setAppearanceLightNavigationBars(light);
    }



    public void addTermuxActivityRootViewGlobalLayoutListener() {
        getTermuxActivityRootView().getViewTreeObserver().addOnGlobalLayoutListener(getTermuxActivityRootView());
    }

    public void removeTermuxActivityRootViewGlobalLayoutListener() {
        if (getTermuxActivityRootView() != null)
            getTermuxActivityRootView().getViewTreeObserver().removeOnGlobalLayoutListener(getTermuxActivityRootView());
    }



    private void setTermuxTerminalViewAndClients() {
        // Set termux terminal view and session clients
        mTermuxTerminalSessionActivityClient = new TermuxTerminalSessionActivityClient(this);
        mTermuxTerminalViewClient = new TermuxTerminalViewClient(this, mTermuxTerminalSessionActivityClient);

        // Set termux terminal view
        mTerminalView = findViewById(R.id.terminal_view);
        mTerminalView.setTerminalViewClient(mTermuxTerminalViewClient);

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onCreate();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onCreate();
    }

    private void setTermuxSessionsListView() {
        leftSidebar.bindSessions();
        rightSidebar.bindSessions();
        updateSidebars();
    }

    public void checkSidebarSession(int position, boolean scroll) {
        leftSidebar.checkSession(position, scroll);
        rightSidebar.checkSession(position, scroll);
    }

    private void setTerminalToolbarView(Bundle savedInstanceState) {
        mTermuxTerminalExtraKeys = new TermuxTerminalExtraKeys(this, mTerminalView,
            mTermuxTerminalViewClient, mTermuxTerminalSessionActivityClient);

        final ViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        applyTerminalToolbarVisibility();

        ViewGroup.LayoutParams layoutParams = terminalToolbarViewPager.getLayoutParams();
        mTerminalToolbarDefaultHeight = layoutParams.height;

        setTerminalToolbarHeight();

        String savedTextInput = null;
        if (savedInstanceState != null)
            savedTextInput = savedInstanceState.getString(ARG_TERMINAL_TOOLBAR_TEXT_INPUT);

        terminalToolbarViewPager.setAdapter(new TerminalToolbarViewPager.PageAdapter(this, savedTextInput));
        terminalToolbarViewPager.addOnPageChangeListener(new TerminalToolbarViewPager.OnPageChangeListener(this, terminalToolbarViewPager));

        // The actions of the swipes on the extra keys row. They are read on each swipe, so that a
        // reloaded termux.properties applies at once.
        if (terminalToolbarViewPager instanceof ExtraKeysSwipeViewPager) {
            ((ExtraKeysSwipeViewPager) terminalToolbarViewPager).setListener(new ExtraKeysSwipeViewPager.Listener() {
                private TerminalGestureAction action(ExtraKeysSwipeDetector.Direction direction, boolean longSwipe) {
                    if (mProperties == null) return TerminalGestureAction.NONE;
                    return mProperties.getExtraKeysSwipeAction(direction == ExtraKeysSwipeDetector.Direction.RIGHT, longSwipe);
                }

                @Override
                public int getRowWeightPercent() {
                    return mProperties == null ? 0 : mProperties.getExtraKeysRowWeight();
                }

                @Override
                public int getLongSwipePercent() {
                    return mProperties == null ? TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_LONG_SWIPE_DISTANCE
                        : mProperties.getExtraKeysLongSwipeDistance();
                }

                @Override
                public boolean hasSwipe(@NonNull ExtraKeysSwipeDetector.Direction direction) {
                    // With no action configured the swipe is left alone: no animation, nothing consumed.
                    return action(direction, false) != TerminalGestureAction.NONE;
                }

                @Override
                public boolean hasLongSwipe(@NonNull ExtraKeysSwipeDetector.Direction direction) {
                    return action(direction, true) != TerminalGestureAction.NONE;
                }

                @Nullable
                @Override
                public GesturePill getSwipePill(@NonNull ExtraKeysSwipeDetector.Direction direction, boolean longSwipe) {
                    TerminalGestureAction action = action(direction, longSwipe);
                    return action == TerminalGestureAction.NONE || mTermuxTerminalViewClient == null
                        ? null : mTermuxTerminalViewClient.gesturePill(action);
                }

                @Override
                public void onSwipePreview(@Nullable GesturePill pill, boolean armed) {
                    if (mTermuxTerminalViewClient != null) mTermuxTerminalViewClient.previewGesture(pill, armed);
                }

                @Override
                public boolean isFeedbackEnabled() {
                    return mProperties != null && mProperties.areGestureAnimationsEnabled();
                }

                @Override
                public void onSwipe(@NonNull ExtraKeysSwipeDetector.Direction direction, boolean longSwipe) {
                    if (mTermuxTerminalViewClient == null || mProperties == null) return;
                    boolean right = direction == ExtraKeysSwipeDetector.Direction.RIGHT;
                    TerminalGestureAction action = mProperties.getExtraKeysSwipeAction(right, longSwipe);
                    if (action == TerminalGestureAction.NONE) return;
                    mTermuxTerminalViewClient.showGestureFeedback(action);
                    mTermuxTerminalViewClient.performGestureAction(action,
                        mProperties.getExtraKeysSwipeKeys(right, longSwipe), mProperties.getExtraKeysSwipeCommand(right, longSwipe),
                        mProperties.getGestureCommandContext());
                }
            });
        }
    }

    private void setTerminalToolbarHeight() {
        final ViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null) return;

        ViewGroup.LayoutParams layoutParams = terminalToolbarViewPager.getLayoutParams();
        layoutParams.height = Math.round(mTerminalToolbarDefaultHeight *
            (mTermuxTerminalExtraKeys.getExtraKeysInfo() == null ? 0 : mTermuxTerminalExtraKeys.getExtraKeysInfo().getMatrix().length) *
            mProperties.getExtraKeysRowScaleFactor());
        terminalToolbarViewPager.setLayoutParams(layoutParams);
    }

    private ExtraKeysBubble mExtraKeysBubble;

    /** Minimize the extra keys into the floating bubble, which brings them back when tapped. */
    public void minimizeTerminalToolbar() {
        mPreferences.setExtraKeysMinimized(true);
        setTerminalToolbarVisible(false, false);
    }

    /** A tap on the bubble: the extra keys come back, with the keyboard when they only show along with it. */
    private void restoreFromBubble() {
        mPreferences.setExtraKeysMinimized(false);
        setTerminalToolbarVisible(true, false);
        if (mProperties != null && mProperties.shouldExtraKeysAutoHide() && !mSoftKeyboardVisible
            && !KeyboardUtils.areDisableSoftKeyboardFlagsSet(this))
            KeyboardUtils.showSoftKeyboard(this, mTerminalView);
        updateExtraKeysBubble();
    }

    private void updateExtraKeysBubble() {
        if (mExtraKeysBubble == null) {
            View bubble = findViewById(R.id.extra_keys_bubble);
            if (bubble == null || mPreferences == null) return;
            mExtraKeysBubble = new ExtraKeysBubble(bubble, new ExtraKeysBubble.Place() {
                @Override public float getX() { return mPreferences.getExtraKeysBubbleX(); }
                @Override public float getY() { return mPreferences.getExtraKeysBubbleY(); }
                @Override public void set(float x, float y) { mPreferences.setExtraKeysBubblePosition(x, y); }
            }, this::restoreFromBubble);
        }
        DrawerLayout drawer = getDrawer();
        boolean sidebar = drawer != null && (drawer.isDrawerVisible(Gravity.START) || drawer.isDrawerVisible(Gravity.END));
        View toolbar = getTerminalToolbarViewPager();
        boolean toolbarShown = toolbar != null && toolbar.getVisibility() == View.VISIBLE;
        mExtraKeysBubble.setVisible(mPreferences.isExtraKeysMinimized() && !toolbarShown && !sidebar && !isChatViewVisible());
    }

    public void toggleTerminalToolbar() {
        // Hidden for inactivity only: toggling brings them back instead of switching them off.
        if (mExtraKeysIdleHidden && isTerminalToolbarVisible()) {
            onExtraKeysActivity();
            return;
        }
        setTerminalToolbarVisible(!isTerminalToolbarVisible(), true);
    }

    /** Whether the extra keys are hidden for inactivity ({@code extra-keys.hide-after}) until the next activity. */
    private boolean mExtraKeysIdleHidden;
    private final Runnable mHideIdleExtraKeys = () -> {
        mExtraKeysIdleHidden = true;
        applyTerminalToolbarVisibility();
    };

    /**
     * A touch on the extra keys, typing or the keyboard opening: shows the extra keys again if they were hidden
     * for inactivity and starts the {@code extra-keys.hide-after} timer over.
     */
    public void onExtraKeysActivity() {
        View root = getWindow().getDecorView();
        root.removeCallbacks(mHideIdleExtraKeys);
        if (mExtraKeysIdleHidden) {
            mExtraKeysIdleHidden = false;
            applyTerminalToolbarVisibility();
        }
        int seconds = mProperties == null ? 0 : mProperties.getExtraKeysHideAfter();
        if (seconds > 0 && mIsVisible) root.postDelayed(mHideIdleExtraKeys, seconds * 1000L);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            View toolbar = getTerminalToolbarViewPager();
            if (toolbar != null && toolbar.getVisibility() == View.VISIBLE) {
                int[] location = new int[2];
                toolbar.getLocationOnScreen(location);
                if (event.getRawY() >= location[1] && event.getRawY() < location[1] + toolbar.getHeight())
                    onExtraKeysActivity();
            }
        }
        return super.dispatchTouchEvent(event);
    }

    /** Whether the extra keys toolbar is shown, as remembered across restarts. */
    public boolean isTerminalToolbarVisible() {
        return mPreferences.shouldShowTerminalToolbar();
    }

    /**
     * Shows or hides the extra keys toolbar and remembers the choice.
     *
     * @param toast Whether to confirm the change with a toast. Gesture actions show their own feedback.
     */
    public void setTerminalToolbarVisible(boolean showNow, boolean toast) {
        final ViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null) return;
        if (showNow) onExtraKeysActivity();

        mPreferences.setShowTerminalToolbar(showNow);
        if (toast)
            Logger.showToast(this, (showNow ? getString(R.string.msg_enabling_terminal_toolbar) : getString(R.string.msg_disabling_terminal_toolbar)), true);
        boolean shown = applyTerminalToolbarVisibility();
        if (shown && isTerminalToolbarTextInputViewSelected()) {
            // Focus the text input view if just revealed.
            findViewById(R.id.terminal_toolbar_text_input).requestFocus();
        }
    }

    /**
     * Show the extra keys toolbar if the user enabled it and, with extra-keys-auto-hide, only while
     * the soft keyboard is visible: then the toolbar hides and appears together with the keyboard.
     *
     * @return Whether the toolbar is shown now.
     */
    private boolean applyTerminalToolbarVisibility() {
        final ViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null) return false;
        boolean shown = !isChatViewVisible() && mPreferences.shouldShowTerminalToolbar() && !mExtraKeysIdleHidden
            && (mProperties == null || !mProperties.shouldExtraKeysAutoHide() || mSoftKeyboardVisible);
        int visibility = shown ? View.VISIBLE : View.GONE;
        if (terminalToolbarViewPager.getVisibility() != visibility) terminalToolbarViewPager.setVisibility(visibility);
        // The extra keys back on screen end the minimized state; a hidden toolbar leaves it as it is.
        if (shown && mPreferences.isExtraKeysMinimized()) mPreferences.setExtraKeysMinimized(false);
        updateExtraKeysBubble();
        return shown;
    }

    private void saveTerminalToolbarTextInput(Bundle savedInstanceState) {
        if (savedInstanceState == null) return;

        final EditText textInputView = findViewById(R.id.terminal_toolbar_text_input);
        if (textInputView != null) {
            String textInput = textInputView.getText().toString();
            if (!textInput.isEmpty()) savedInstanceState.putString(ARG_TERMINAL_TOOLBAR_TEXT_INPUT, textInput);
        }
    }



    @Override
    public void onBackPressed() {
        boolean sidebar = getDrawer().isDrawerVisible(Gravity.END) || getDrawer().isDrawerVisible(Gravity.START);
        if (isChatViewVisible() && !sidebar) {
            chatOverlay.back(mProperties.getChatBackButton());
            return;
        }
        if (getDrawer().isDrawerVisible(Gravity.END)) {
            rightSidebar.back();
        } else if (getDrawer().isDrawerVisible(Gravity.START)) {
            leftSidebar.back();
        } else {
            finishActivityIfNotFinishing();
        }
    }

    public void finishActivityIfNotFinishing() {
        // prevent duplicate calls to finish() if called from multiple places
        if (!TermuxActivity.this.isFinishing()) {
            finish();
        }
    }

    /** Show a toast and dismiss the last one if still visible. */
    public void showToast(String text, boolean longDuration) {
        if (text == null || text.isEmpty()) return;
        if (mLastToast != null) mLastToast.cancel();
        mLastToast = Toast.makeText(TermuxActivity.this, text, longDuration ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT);
        mLastToast.setGravity(mProperties.getTerminalToastGravity(), 0, 0);
        mLastToast.show();
    }



    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenuInfo menuInfo) {
        TerminalSession currentSession = getCurrentSession();
        if (currentSession == null) return;

        TerminalContextMenu.populateMenu(menu, getResources(), getContextMenuState(currentSession));
    }

    /** Hook system menu to show context menu instead. */
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        mTerminalView.showContextMenu();
        return false;
    }

    private TerminalContextMenu.State getContextMenuState(@NonNull TerminalSession session) {
        return new TerminalContextMenu.State(mTerminalView.isAutoFillEnabled(),
            !DataUtils.isNullOrEmpty(mTerminalView.getStoredSelectedText()),
            session.getPid(), session.isRunning(), mPreferences.shouldKeepScreenOn(), isWakeLockHeld(),
            null, null, null, 0, 0, -1);
    }

    private boolean isWakeLockHeld() {
        return mTermuxService != null && mTermuxService.isWakeLockHeld();
    }

    /** The state for the sheet, which also shows which session it acts on and how many URLs it found. */
    private TerminalContextMenu.State getContextSheetState(@NonNull TerminalSession session) {
        int pid = session.isRunning() ? session.getPid() : -1;
        String cwd = ProcessInfo.readCwd(pid);
        if (cwd != null) cwd = ProcessInfo.displayCwd(cwd, TermuxNix.RUNTIME_DIR_PATH + "/root");
        int number = 0;
        int count = 0;
        if (mTermuxService != null) {
            number = mTermuxService.getIndexOfSession(session) + 1;
            count = mTermuxService.getTermuxSessionsSize();
        }
        Map<String, String> urls = mTermuxTerminalViewClient.collectUrlItems(session);
        return new TerminalContextMenu.State(mTerminalView.isAutoFillEnabled(),
            !DataUtils.isNullOrEmpty(mTerminalView.getStoredSelectedText()),
            session.getPid(), session.isRunning(), mPreferences.shouldKeepScreenOn(), isWakeLockHeld(),
            session.mSessionName, ProcessInfo.readName(pid), cwd, number, count,
            urls == null ? -1 : urls.size());
    }

    /**
     * Present the terminal context menu as a grouped bottom sheet. Falls back to the system
     * context menu (see {@link #onCreateContextMenu}) when there is no session or the sheet fails.
     */
    private boolean showTerminalContextSheet() {
        if (mContextSheetDialog != null && mContextSheetDialog.isShowing()) return true;
        TerminalSession currentSession = getCurrentSession();
        if (currentSession == null || isFinishing() || isDestroyed()) return false;

        TerminalContextMenu.State state = getContextSheetState(currentSession);
        return showContextSheet(TerminalContextMenu.populateSheet(new TermuxContextMenuSheet(this), getResources(), state),
            state, currentSession);
    }

    /**
     * Show a sheet of the terminal menu. A tile that opens a sheet of choices (Share, Autofill) shows that sheet
     * once this one is gone, and the stored selected text is only released when the last sheet closes.
     */
    private boolean showContextSheet(@NonNull TermuxContextMenuSheet sheet, @NonNull TerminalContextMenu.State state,
                                     @NonNull TerminalSession session) {
        try {
            mContextSheetDialog = sheet.show(chosenItemId -> {
                mContextSheetDialog = null;
                if (chosenItemId == TerminalContextMenu.SHARE_MENU || chosenItemId == TerminalContextMenu.AUTOFILL_MENU) {
                    TermuxContextMenuSheet choices = TerminalContextMenu.populateChoiceSheet(chosenItemId,
                        new TermuxContextMenuSheet(this), getResources(), state,
                        mTerminalView.getStoredSelectedText(), getCurrentTranscript());
                    if (choices != null && !isFinishing() && !isDestroyed() && showContextSheet(choices, state, session)) return;
                }
                // Same order as the system menu: run the chosen action, then release the stored selected text.
                if (chosenItemId == TerminalContextMenu.KILL_PROCESS) {
                    if (session.isRunning()) showKillSessionDialog(session);
                } else if (chosenItemId >= 0) {
                    handleContextMenuAction(chosenItemId);
                }
                mTerminalView.onContextMenuClosed(null);
            });
            return true;
        } catch (RuntimeException e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to show context menu sheet", e);
            return false;
        }
    }

    /** The transcript of the current session, or null if there is none. */
    @Nullable
    private String getCurrentTranscript() {
        TerminalSession session = getCurrentSession();
        if (session == null || session.getEmulator() == null) return null;
        return session.getEmulator().getScreen().getTranscriptText();
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        if (handleContextMenuAction(item.getItemId())) return true;
        return super.onContextItemSelected(item);
    }

    private boolean handleContextMenuAction(int itemId) {
        TerminalSession session = getCurrentSession();

        switch (itemId) {
            case TerminalContextMenu.SELECT_URL:
                mTermuxTerminalViewClient.showUrlSelection();
                return true;
            case TerminalContextMenu.SHARE_TRANSCRIPT:
                mTermuxTerminalViewClient.shareSessionTranscript();
                return true;
            case TerminalContextMenu.SHARE_SELECTED_TEXT:
                mTermuxTerminalViewClient.shareSelectedText();
                return true;
            case TerminalContextMenu.AUTOFILL_USERNAME:
                mTerminalView.requestAutoFillUsername();
                return true;
            case TerminalContextMenu.AUTOFILL_PASSWORD:
                mTerminalView.requestAutoFillPassword();
                return true;
            case TerminalContextMenu.RESET_TERMINAL:
                onResetTerminalSession(session);
                return true;
            case TerminalContextMenu.KILL_PROCESS:
                showKillSessionDialog(session);
                return true;
            // Only reached if the sheet of choices could not be shown: do the most common choice.
            case TerminalContextMenu.SHARE_MENU:
                mTermuxTerminalViewClient.shareSelectedText();
                return true;
            case TerminalContextMenu.AUTOFILL_MENU:
                mTerminalView.requestAutoFillPassword();
                return true;
            case TerminalContextMenu.KILL_PROCESS_NOW:
                if (session != null) session.finishIfRunning();
                return true;
            case TerminalContextMenu.TOGGLE_KEEP_SCREEN_ON:
                toggleKeepScreenOn();
                return true;
            case TerminalContextMenu.TOGGLE_WAKE_LOCK:
                if (mTermuxService != null) mTermuxService.toggleWakeLock();
                return true;
            case TerminalContextMenu.SETTINGS:
                ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class));
                return true;
            default:
                return false;
        }
    }

    @Override
    public void onContextMenuClosed(Menu menu) {
        super.onContextMenuClosed(menu);
        // onContextMenuClosed() is triggered twice if back button is pressed to dismiss instead of tap for some reason
        mTerminalView.onContextMenuClosed(menu);
    }

    private void showKillSessionDialog(TerminalSession session) {
        if (session == null) return;

        DialogUtils.builder(this, R.drawable.ui_ic_delete, true)
            .setTitle(R.string.title_confirm_kill_process)
            .setMessage(R.string.msg_confirm_kill_process)
            .setPositiveButton(R.string.action_kill_session, (dialog, id) -> {
                dialog.dismiss();
                session.finishIfRunning();
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void onResetTerminalSession(TerminalSession session) {
        if (session != null) {
            session.reset();
            showToast(getResources().getString(R.string.msg_terminal_reset), true);

            if (mTermuxTerminalSessionActivityClient != null)
                mTermuxTerminalSessionActivityClient.onResetTerminalSession();
        }
    }

    private void toggleKeepScreenOn() {
        if (mTerminalView.getKeepScreenOn()) {
            mTerminalView.setKeepScreenOn(false);
            mPreferences.setKeepScreenOn(false);
        } else {
            mTerminalView.setKeepScreenOn(true);
            mPreferences.setKeepScreenOn(true);
        }
    }



    /**
     * For processes to access primary external storage (/sdcard, /storage/emulated/0, ~/storage/shared),
     * termux needs to be granted legacy WRITE_EXTERNAL_STORAGE or MANAGE_EXTERNAL_STORAGE permissions
     * if targeting targetSdkVersion 30 (android 11) and running on sdk 30 (android 11) and higher.
     */
    public void requestStoragePermission(boolean isPermissionCallback) {
        new Thread() {
            @Override
            public void run() {
                // Do not ask for permission again
                int requestCode = isPermissionCallback ? -1 : PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION;

                // If permission is granted, then also setup storage symlinks.
                if(PermissionUtils.checkAndRequestLegacyOrManageExternalStoragePermission(
                    TermuxActivity.this, requestCode, !isPermissionCallback)) {
                    if (isPermissionCallback)
                        Logger.logInfoAndShowToast(TermuxActivity.this, LOG_TAG,
                            getString(dev.pschmitt.termux.shared.R.string.msg_storage_permission_granted_on_request));

                    TermuxInstaller.setupStorageSymlinks(TermuxActivity.this);
                } else {
                    if (isPermissionCallback)
                        Logger.logInfoAndShowToast(TermuxActivity.this, LOG_TAG,
                            getString(dev.pschmitt.termux.shared.R.string.msg_storage_permission_not_granted_on_request));
                }
            }
        }.start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Logger.logVerbose(LOG_TAG, "onActivityResult: requestCode: " + requestCode + ", resultCode: "  + resultCode + ", data: "  + IntentUtils.getIntentString(data));
        if (requestCode == PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION) {
            requestStoragePermission(true);
        }
        if ((requestCode == REQUEST_CHAT_IMAGE_PICK || requestCode == REQUEST_CHAT_FILE_PICK)
            && resultCode == RESULT_OK && data != null && nativeChat != null) {
            android.content.ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    android.net.Uri uri = clip.getItemAt(i).getUri();
                    if (uri != null) nativeChat.onFilePicked(uri);
                }
            } else if (data.getData() != null) {
                nativeChat.onFilePicked(data.getData());
            }
        }
        if (requestCode == REQUEST_CHAT_CAMERA_CAPTURE && resultCode == RESULT_OK && nativeChat != null) {
            android.net.Uri captured = pendingChatCameraUri;
            pendingChatCameraUri = null;
            if (captured != null) nativeChat.onFilePicked(captured);
        }
        if (requestCode == REQUEST_CHAT_VOICE_INPUT && resultCode == RESULT_OK && data != null && nativeChat != null) {
            java.util.ArrayList<String> results = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty() && results.get(0) != null) {
                nativeChat.onVoiceText(results.get(0));
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        Logger.logVerbose(LOG_TAG, "onRequestPermissionsResult: requestCode: " + requestCode + ", permissions: "  + Arrays.toString(permissions) + ", grantResults: "  + Arrays.toString(grantResults));
        if (requestCode == PermissionUtils.REQUEST_GRANT_STORAGE_PERMISSION) {
            requestStoragePermission(true);
        }
        if (requestCode == REQUEST_CHAT_CAMERA_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                launchChatCameraCapture();
            } else {
                android.widget.Toast.makeText(this, "Camera permission denied", android.widget.Toast.LENGTH_SHORT).show();
            }
        }
        if (requestCode == com.termux.app.terminal.VoiceDictation.REQUEST_RECORD_AUDIO && mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.getVoiceDictation().onRequestPermissionsResult(requestCode, grantResults);
    }



    public int getNavBarHeight() {
        return mNavBarHeight;
    }

    public TermuxActivityRootView getTermuxActivityRootView() {
        return mTermuxActivityRootView;
    }

    public View getTermuxActivityBottomSpaceView() {
        return mTermuxActivityBottomSpaceView;
    }

    public ExtraKeysView getExtraKeysView() {
        return mExtraKeysView;
    }

    public TermuxTerminalExtraKeys getTermuxTerminalExtraKeys() {
        return mTermuxTerminalExtraKeys;
    }

    public void applyExtraKeysFont(Typeface terminalTypeface) {
        HostLooks.setFont(terminalTypeface);
        if (mExtraKeysView != null && "terminal".equals(mProperties.getExtraKeysFont()))
            mExtraKeysView.setKeyTypeface(TerminalAppearance.withWeight(terminalTypeface,
                mProperties.getExtraKeysFontWeight()));
    }

    public void setExtraKeysView(ExtraKeysView extraKeysView) {
        mExtraKeysView = extraKeysView;
    }

    public boolean openSidebar(boolean right) {
        DrawerLayout drawer = getDrawer();
        int side = right ? Gravity.END : Gravity.START;
        if (drawer.getDrawerLockMode(side) == DrawerLayout.LOCK_MODE_LOCKED_CLOSED) return false;
        if (TermuxPropertyConstants.SIDEBAR_CONVERSATIONS.equals(getSidebarMode(right))) {
            chatOverlay.openConversationsSheet(right ? "sidebar-right" : "sidebar-left");
            return true;
        }
        slideSidebarIn(side);
        return true;
    }

    /** Opens the drawer on {@code side}, after the keyboard is out of the way. */
    public void slideSidebarIn(int side) {
        sidebarKeyboard.thenOpen(() -> getDrawer().openDrawer(side));
    }

    /** Whether the sidebar on this side only leads to the conversations sheet, which deals with the keyboard itself. */
    private boolean opensConversationsSheet(boolean right) {
        return isChatViewVisible() && chatOverlay != null
            && TermuxPropertyConstants.SIDEBAR_CONVERSATIONS.equals(getSidebarMode(right));
    }

    public boolean openTerminalUi(String action, @Nullable String query) {
        return openTerminalUi(action, query, false);
    }

    /**
     * Show, hide or toggle a surface for {@code tpp ui}: {@code op} is show, hide or toggle; {@code clear}
     * closes everything. Hiding what is not shown succeeds.
     *
     * @return false when the surface should show but cannot from the current screen.
     */
    public boolean controlTerminalUi(String action, String op, @Nullable String query, boolean right,
                                     @Nullable Boolean fullscreen) {
        if ("clear".equals(action)) {
            closeAllTerminalUi();
            return true;
        }
        boolean shown = isTerminalUiShown(action, right);
        boolean show = "show".equals(op) || ("toggle".equals(op) && !shown);
        if (!show) {
            hideTerminalUi(action, right);
            return true;
        }
        return openTerminalUi(action, query, right, fullscreen);
    }

    /** Whether {@code tpp ui ACTION} is showing now. */
    private boolean isTerminalUiShown(String action, boolean right) {
        switch (action) {
            case "settings": return SettingsActivity.isOpen();
            case "more": return mContextSheetDialog != null && mContextSheetDialog.isShowing();
            case "palette": return palette != null && palette.isShowingPalette();
            case "shortcuts": return palette != null && palette.isShowingShortcuts();
            case "session-switcher": return sessionSwitcher != null && sessionSwitcher.isShowing();
            case "tmux-switcher": return tmuxSwitcher != null && tmuxSwitcher.isShowing();
            case "sidebar": return getDrawer().isDrawerOpen(right ? Gravity.END : Gravity.START);
            default: throw new IllegalArgumentException("Unknown terminal UI action: " + action);
        }
    }

    private void hideTerminalUi(String action, boolean right) {
        switch (action) {
            case "settings": SettingsActivity.finishOpen(); break;
            case "more": if (mContextSheetDialog != null) mContextSheetDialog.dismiss(); break;
            case "palette": if (palette != null && palette.isShowingPalette()) palette.dismiss(); break;
            case "shortcuts": if (palette != null && palette.isShowingShortcuts()) palette.dismiss(); break;
            case "session-switcher": dismissSessionSwitcher(); break;
            case "tmux-switcher": if (tmuxSwitcher != null) tmuxSwitcher.dismiss(); break;
            case "sidebar": getDrawer().closeDrawer(right ? Gravity.END : Gravity.START); break;
            default: throw new IllegalArgumentException("Unknown terminal UI action: " + action);
        }
    }

    /** {@code tpp ui clear}: back to the bare terminal. */
    public void closeAllTerminalUi() {
        SettingsActivity.finishOpen();
        getDrawer().closeDrawers();
        if (palette != null) palette.dismiss();
        dismissSessionSwitcher();
        if (tmuxSwitcher != null) tmuxSwitcher.dismiss();
        if (chatOverlay == pageChat) hideChatView();
        else if (chatOverlay != null) chatOverlay.destroy();
        if (mContextSheetDialog != null) mContextSheetDialog.dismiss();
    }

    /** Open the command palette, optionally with {@code query} already typed. */
    public boolean showPalette(@Nullable String query) {
        return showPalette(query, null);
    }

    /** {@code fullscreen} overrides the palette's setting; {@code null} keeps it. */
    public boolean showPalette(@Nullable String query, @Nullable Boolean fullscreen) {
        if (!mIsVisible || isFinishing() || isDestroyed() || mTermuxService == null) return false;
        if (palette == null) palette = new CommandPalette(this);
        return palette.show(query, mProperties.isPickerFullscreen(TermuxPropertyConstants.KEY_PALETTE_FULLSCREEN, fullscreen));
    }

    /** The shortcuts picker; {@code fullscreen} overrides its setting, {@code null} keeps it. */
    public boolean showShortcuts(@Nullable String query, @Nullable Boolean fullscreen) {
        if (!mIsVisible || isFinishing() || isDestroyed() || mTermuxService == null) return false;
        if (palette == null) palette = new CommandPalette(this);
        return palette.showShortcuts(query,
            mProperties.isPickerFullscreen(TermuxPropertyConstants.KEY_SHORTCUTS_FULLSCREEN, fullscreen));
    }

    /** {@code tpp ui picker}: show {@code lines} to pick one; {@code result} gets it or {@code null}. */
    public boolean showPicker(@Nullable String title, List<String> lines, @Nullable String query,
                              @Nullable Boolean fullscreen, CommandPalette.Picked result) {
        if (!mIsVisible || isFinishing() || isDestroyed() || mTermuxService == null) return false;
        if (palette == null) palette = new CommandPalette(this);
        return palette.showPicker(title, lines, query,
            mProperties.isPickerFullscreen(TermuxPropertyConstants.KEY_UI_PICKER_FULLSCREEN, fullscreen), result);
    }

    /** Close an open {@code tpp ui picker}, which then reports no choice. */
    public void dismissPalette() {
        if (palette != null) palette.dismiss();
    }

    /** Switch to tmux window {@code id} of {@code session}, as a picker row does. */
    void selectTmuxWindow(TerminalSession session, String id) {
        selectTmuxWindow(session, id, null);
    }

    /** Switch the current session's tmux attachment to the next or previous window. */
    public void switchTmuxWindow(boolean forward) {
        TerminalSession session = getCurrentSession();
        if (session == null || mTermuxService == null) return;
        String id = mTermuxService.getAdjacentTmuxWindow(session, forward);
        if (id != null) {
            requestTmuxWindowSwitch(session, id);
            if (chatOverlay != null && chatOverlay.isVisible()) chatOverlay.onWindowSelected(id);
            return;
        }
        int windows = mTermuxService.getTmuxWindows(session).length();
        if (windows == 0)
            mTermuxTerminalViewClient.performGestureAction(mProperties.getTmuxWindowFallbackAction(forward));
        else if (windows == 1 && mProperties.shouldCreateTmuxWindowOnSingleWindowSwitch())
            mTermuxService.createTmuxWindow(session);
    }

    /** Create a window in the current session's tmux. */
    public void createTmuxWindow() {
        TerminalSession session = getCurrentSession();
        if (session == null || mTermuxService == null) return;
        if (mTermuxService.getTmuxWindows(session).length() == 0)
            Toast.makeText(this, R.string.ui_tmux_attachment_unavailable, Toast.LENGTH_SHORT).show();
        else
            mTermuxService.createTmuxWindow(session);
    }

    public boolean openTerminalUi(String action, @Nullable String query, boolean right) {
        return openTerminalUi(action, query, right, null);
    }

    /** {@code fullscreen} overrides the setting of a picker ({@code tpp ui ... --fullscreen}). */
    public boolean openTerminalUi(String action, @Nullable String query, boolean right, @Nullable Boolean fullscreen) {
        if (!mIsVisible || isFinishing() || isDestroyed()) return false;
        switch (action) {
            case "more":
                return mTerminalView.showContextMenu();
            case "settings":
                Intent intent = new Intent(this, SettingsActivity.class);
                if (query != null) intent.putExtra(SettingsActivity.EXTRA_SEARCH_QUERY, query);
                return ActivityUtils.startActivity(this, intent) == null;
            case "tmux-switcher":
                return showTmuxSwitcher(getCurrentSession(), fullscreen);
            case "session-switcher":
                return showSessionSwitcher(fullscreen);
            case "sidebar":
                return openSidebar(right);
            case "palette":
                return showPalette(query, fullscreen);
            case "shortcuts":
                return showShortcuts(query, fullscreen);
            default:
                throw new IllegalArgumentException("Unknown terminal UI action: " + action);
        }
    }

    public boolean showSessionSwitcher() {
        return showSessionSwitcher(null);
    }

    public boolean showSessionSwitcher(@Nullable Boolean fullscreenOverride) {
        boolean fullscreen = mProperties.isPickerFullscreen(
            TermuxPropertyConstants.KEY_SESSION_SWITCHER_FULLSCREEN, fullscreenOverride);
        if (!mIsVisible || mTermuxService == null || isFinishing()
            || getDrawer().getDrawerLockMode(Gravity.START) == DrawerLayout.LOCK_MODE_LOCKED_CLOSED) return false;
        if (sessionSwitcher != null && sessionSwitcher.isShowing()) return true;

        // The picker reuses the sidebar's rows: numbered badges, the current session filled, and its tmux
        // windows in the configured sidebar layout and style.
        LinearLayout list = new LinearLayout(this);
        ScrollView content = pickerContent(list);
        boolean nested = TermuxPropertyConstants.TMUX_SIDEBAR_NESTED.equals(tmuxSidebarLayout());
        View currentRow = null;
        for (int index = 0; index < mTermuxService.getTermuxSessionsSize(); index++) {
            TermuxSession termuxSession = mTermuxService.getTermuxSession(index);
            TerminalSession session = termuxSession == null ? null : termuxSession.getTerminalSession();
            if (session == null) continue;
            View row = getLayoutInflater().inflate(R.layout.item_terminal_sessions_list, list, false);
            TermuxSessionsListViewController.bindSessionSummary(this, row, session, index + 1, isTmuxSidebarRounded());
            if (session == getCurrentSession()) {
                row.setActivated(true);
                currentRow = row;
            }
            row.findViewById(R.id.session_header).setOnClickListener(view -> {
                dismissSessionSwitcher();
                if (chatOverlay != null && chatOverlay.isVisible()) {
                    chatOverlay.hideWithoutFocusing();
                }
                if (mTermuxService != null && mTermuxService.getTermuxSessionForTerminalSession(session) != null)
                    mTermuxTerminalSessionActivityClient.setCurrentSession(session);
            });

            LinearLayout windowsView = row.findViewById(R.id.session_tmux_windows);
            JSONArray windows = mTermuxService.getTmuxWindows(session);
            if (windows.length() > 0) {
                windowsView.setVisibility(View.VISIBLE);
                if (nested && !collapsedTmuxSessions.contains(session.mHandle)) {
                    addTmuxWindows(windowsView, session, windows, true, () -> sessionSwitcher);
                } else {
                    addTmuxHeading(windowsView, getString(mTermuxService.hasZellijTabs(session)
                        ? R.string.ui_zellij_sidebar_drill : R.string.ui_tmux_sidebar_drill), view -> {
                        dismissSessionSwitcher();
                        showTmuxSwitcher(session);
                    });
                }
            }
            list.addView(row);
        }
        scrollPickerTo(content, currentRow);

        sessionSwitcher = pickerBuilder(fullscreen)
            .setTitle(R.string.ui_session_switcher_title)
            .setView(content)
            .setPositiveButton(R.string.action_new_session, (dialog, which) ->
                mTermuxTerminalSessionActivityClient.addNewSession(false, null))
            .setNegativeButton(R.string.action_open_settings, (dialog, which) ->
                ActivityUtils.startActivity(this, new Intent(this, SettingsActivity.class)))
            .setNeutralButton(R.string.action_toggle_soft_keyboard, (dialog, which) -> {
                dialog.dismiss();
                getWindow().getDecorView().post(() -> mTermuxTerminalViewClient.onToggleSoftKeyboardRequest());
            })
            .create();
        sessionSwitcher.setOnDismissListener(dialog -> sessionSwitcher = null);
        sessionSwitcher.show();
        placePicker(sessionSwitcher, fullscreen);
        return true;
    }

    private void dismissSessionSwitcher() {
        if (sessionSwitcher != null) sessionSwitcher.dismiss();
    }

    private String pickerPosition() {
        return (String) mProperties.getInternalPropertyValue(TermuxPropertyConstants.KEY_TERMINAL_PICKER_POSITION, true);
    }

    /**
     * A dialog builder for the pickers. Material dialogs pad their window with a large transparent inset above
     * and below the card; away from the middle of the screen that would leave a gap, so those pickers keep a
     * small one.
     */
    MaterialAlertDialogBuilder pickerBuilder() {
        return pickerBuilder(false);
    }

    /** A full-screen picker has no inset and square corners: it is a screen, not a card. */
    MaterialAlertDialogBuilder pickerBuilder(boolean fullscreen) {
        MaterialAlertDialogBuilder builder = DialogUtils.builder(this);
        if (fullscreen) {
            builder.setBackgroundInsetStart(0).setBackgroundInsetEnd(0)
                .setBackgroundInsetTop(0).setBackgroundInsetBottom(0);
            if (builder.getBackground() instanceof com.google.android.material.shape.MaterialShapeDrawable)
                ((com.google.android.material.shape.MaterialShapeDrawable) builder.getBackground())
                    .setShapeAppearanceModel(new com.google.android.material.shape.ShapeAppearanceModel());
        } else if (!TermuxPropertyConstants.PICKER_POSITION_CENTER.equals(pickerPosition())) {
            builder.setBackgroundInsetTop(sidebarDp(16)).setBackgroundInsetBottom(sidebarDp(16));
        }
        return builder;
    }

    /**
     * Move a picker to where {@code terminal-picker-position} wants it: the top of the screen, the middle of
     * the screen (the dialog's own place), or the middle of the terminal view, which the keyboard shrinks.
     */
    void placePicker(AlertDialog dialog) {
        placePicker(dialog, false);
    }

    /** A full-screen picker fills the window, and shrinks above the keyboard instead of moving. */
    void placePicker(AlertDialog dialog, boolean fullscreen) {
        Window window = dialog.getWindow();
        if (window == null) return;
        if (fullscreen) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode((window.getAttributes().softInputMode
                & ~WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST) | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            // The content takes all the height, so that the buttons sit at the bottom of the screen.
            View panel = window.findViewById(androidx.appcompat.R.id.customPanel);
            if (panel != null && panel.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams layout = (LinearLayout.LayoutParams) panel.getLayoutParams();
                layout.height = 0;
                layout.weight = 1;
                panel.setLayoutParams(layout);
                // The dialog's panels wrap their content: stretch them up to the window.
                View content = window.findViewById(android.R.id.content);
                for (android.view.ViewParent parent = panel.getParent(); parent instanceof View && parent != content;
                     parent = parent.getParent()) {
                    ViewGroup.LayoutParams params = ((View) parent).getLayoutParams();
                    if (params == null) continue;
                    params.height = ViewGroup.LayoutParams.MATCH_PARENT;
                    ((View) parent).setLayoutParams(params);
                }
            }
            // Full screen reaches under the system bars: keep the title and the buttons clear of them.
            View root = window.findViewById(android.R.id.content);
            if (root != null) {
                androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
                    androidx.core.graphics.Insets bars = insets.getInsets(
                        androidx.core.view.WindowInsetsCompat.Type.systemBars()
                            | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return insets;
                });
                androidx.core.view.ViewCompat.requestApplyInsets(root);
            }
            return;
        }
        String position = pickerPosition();
        if (TermuxPropertyConstants.PICKER_POSITION_CENTER.equals(position)) return;

        WindowManager.LayoutParams params = window.getAttributes();
        params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        params.y = 0;
        window.setAttributes(params);
        if (!TermuxPropertyConstants.PICKER_POSITION_TERMINAL.equals(position)) return;

        // The dialog's height is only known once it is laid out, and changes with its content: move it then, by
        // the distance between where it is and where it should be on screen, so system bars need no special case.
        View decor = window.getDecorView();
        decor.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (!dialog.isShowing() || mTerminalView == null) return;
            int[] terminal = new int[2];
            int[] current = new int[2];
            mTerminalView.getLocationOnScreen(terminal);
            decor.getLocationOnScreen(current);
            int wanted = terminal[1] + Math.max(0, (mTerminalView.getHeight() - decor.getHeight()) / 2);
            int shift = wanted - current[1];
            if (Math.abs(shift) <= 1) return;
            WindowManager.LayoutParams moved = window.getAttributes();
            moved.y = Math.max(0, moved.y + shift);
            window.setAttributes(moved);
        });
    }

    /** A scrolling list for a picker dialog, padded like the sidebar so its rows line up the same way. */
    private ScrollView pickerContent(LinearLayout list) {
        ScrollView scroll = new ScrollView(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPaddingRelative(0, sidebarDp(4), 0, sidebarDp(8));
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** Bring the chosen row into view when a long picker opens, with a little of the row before it visible. */
    private void scrollPickerTo(ScrollView scroll, @Nullable View row) {
        if (row == null) return;
        scroll.post(() -> {
            int top = 0;
            for (View view = row; view != null && view != scroll; view = (View) view.getParent())
                top += view.getTop();
            scroll.scrollTo(0, Math.max(0, top - sidebarDp(48)));
        });
    }

    /** Whether the sidebars mark the current session and tmux window with a filled accent pill rather than an outline. */
    public boolean isTmuxSidebarRounded() {
        return TermuxPropertyConstants.TMUX_SIDEBAR_ROUNDED.equals(mProperties.getInternalPropertyValue(
            TermuxPropertyConstants.KEY_TERMINAL_TMUX_SIDEBAR_STYLE, true));
    }

    private String tmuxSidebarLayout() {
        return (String) mProperties.getInternalPropertyValue(
            TermuxPropertyConstants.KEY_TERMINAL_TMUX_SIDEBAR_LAYOUT, true);
    }

    public void updateSidebars() {
        leftSidebar.update();
        rightSidebar.update();
    }

    public void bindTmuxWindows(LinearLayout container, @Nullable TerminalSession session, boolean right) {
        Sidebar sidebar = right ? rightSidebar : leftSidebar;
        container.removeAllViews();
        String layout = tmuxSidebarLayout();
        JSONArray windows = !sidebar.showTmuxWindows() || session == null || mTermuxService == null
            ? new JSONArray() : mTermuxService.getTmuxWindows(session);
        boolean visible = windows.length() > 0 && !layout.equals(TermuxPropertyConstants.TMUX_SIDEBAR_MODES);
        container.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) return;

        if (layout.equals(TermuxPropertyConstants.TMUX_SIDEBAR_DRILL_DOWN)) {
            addTmuxHeading(container, getString(mTermuxService.hasZellijTabs(session)
                    ? R.string.ui_zellij_sidebar_drill : R.string.ui_tmux_sidebar_drill), view -> {
                sidebar.drilledSession = session;
                sidebar.update();
            });
            return;
        }

        boolean collapsed = collapsedTmuxSessions.contains(session.mHandle);
        container.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        if (!collapsed) addTmuxWindows(container, session, windows, true, null);
    }

    public int tmuxWindowVisibilityAction(TerminalSession session, boolean right) {
        Sidebar sidebar = right ? rightSidebar : leftSidebar;
        if (sidebar.modern != null || !sidebar.showTmuxWindows() || mTermuxService == null
            || mTermuxService.getTmuxWindows(session).length() == 0
            || !TermuxPropertyConstants.TMUX_SIDEBAR_NESTED.equals(tmuxSidebarLayout())) return 0;
        return collapsedTmuxSessions.contains(session.mHandle)
            ? R.string.ui_tmux_sidebar_expand : R.string.ui_tmux_sidebar_collapse;
    }

    public void toggleTmuxWindows(TerminalSession session, boolean right) {
        if (tmuxWindowVisibilityAction(session, right) == 0) return;
        if (!collapsedTmuxSessions.remove(session.mHandle)) collapsedTmuxSessions.add(session.mHandle);
        termuxSessionListNotifyUpdated();
    }

    private void addTmuxHeading(LinearLayout container, String label, @Nullable View.OnClickListener onClick) {
        TextView heading = createTmuxRow(label);
        heading.setOnClickListener(onClick);
        heading.setClickable(onClick != null);
        container.addView(heading, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private interface PickerReference {
        AlertDialog get();
    }

    /**
     * Add the window rows of a tmux attachment in the configured sidebar style.
     *
     * @param guide Whether a guide line runs along the rows, to show they belong to the session above.
     * @param picker The picker containing these rows, if any.
     * @return The row of the active window, if there is one.
     */
    @Nullable
    private View addTmuxWindows(LinearLayout container, TerminalSession session, JSONArray windows,
                                boolean guide, @Nullable PickerReference picker) {
        boolean rounded = isTmuxSidebarRounded();
        int foreground = ContextCompat.getColor(this, R.color.ui_on_surface);
        int muted = ContextCompat.getColor(this, R.color.ui_on_surface_variant);
        int accent = MaterialColors.getColor(container, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary);
        int onAccent = MaterialColors.getColor(container, dev.pschmitt.termux.shared.R.attr.termuxUiOnPrimary);
        int shelf = ContextCompat.getColor(this, R.color.ui_session_shelf);

        LinearLayout group = new LinearLayout(this);
        container.addView(group, new LinearLayout.LayoutParams(-1, -2));
        if (guide) {
            View line = new View(this);
            line.setBackgroundColor(ColorUtils.setAlphaComponent(foreground, 30));
            group.addView(line, new LinearLayout.LayoutParams(sidebarDp(1), -1));
        }
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPaddingRelative(sidebarDp(guide ? 12 : 0), sidebarDp(2), 0, sidebarDp(4));
        View activeRow = null;
        group.addView(rows, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        for (int i = 0; i < windows.length(); i++) {
            JSONObject window = windows.optJSONObject(i);
            boolean active = window.optBoolean("active");
            String id = window.optString("id");
            String label = window.optString("label");
            String[] parts = label.split("  ", 2);

            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(sidebarDp(14), 0, sidebarDp(14), 0);
            applyTmuxRipple(row);
            int textColor = active ? rounded ? onAccent : foreground : muted;
            if (active) {
                GradientDrawable fill = new GradientDrawable();
                fill.setCornerRadius(sidebarDp(rounded ? 24 : 12));
                fill.setColor(rounded ? accent : ColorUtils.setAlphaComponent(foreground, 18));
                if (!rounded) fill.setStroke(sidebarDp(1), ColorUtils.setAlphaComponent(foreground, 34));
                row.setBackground(new RippleDrawable(ColorStateList.valueOf(
                    MaterialColors.getColor(row, dev.pschmitt.termux.shared.R.attr.termuxUiRipple)), fill, null));
            }
            if (parts.length == 2) {
                TextView number = tmuxWindowText(parts[0], active && !rounded ? accent : textColor, active);
                row.addView(number, new LinearLayout.LayoutParams(sidebarDp(24), -2));
            }
            TmuxProgramIcon program = TmuxProgramIcon.forCommand(window.optString("program", null));
            if (program != null) {
                ImageView icon = new ImageView(this);
                icon.setImageResource(program.drawable);
                // Brand colours would clash with the filled accent pill, so it keeps one colour.
                icon.setImageTintList(ColorStateList.valueOf(active && rounded ? textColor
                    : TmuxProgramIcon.tint(program, textColor, shelf)));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams iconLayout = new LinearLayout.LayoutParams(sidebarDp(16), sidebarDp(16));
                iconLayout.setMarginEnd(sidebarDp(10));
                row.addView(icon, iconLayout);
            }
            String name = parts.length == 2 ? parts[1] : label;
            TextView title = tmuxWindowText(name, textColor, active);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            TmuxAgentStateIcon agentState = TmuxAgentStateIcon.forState(window.optString("agent", null));
            if (agentState != null) {
                ImageView badge = new ImageView(this);
                badge.setImageResource(agentState.drawable);
                badge.setImageTintList(ColorStateList.valueOf(active && rounded ? textColor
                    : TmuxAgentStateIcon.tint(agentState, textColor, shelf)));
                badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams badgeLayout = new LinearLayout.LayoutParams(sidebarDp(16), sidebarDp(16));
                badgeLayout.setMarginStart(sidebarDp(8));
                row.addView(badge, badgeLayout);
            }
            if (active) {
                View dot = new View(this);
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(rounded ? onAccent : accent);
                dot.setBackground(circle);
                LinearLayout.LayoutParams dotLayout = new LinearLayout.LayoutParams(sidebarDp(7), sidebarDp(7));
                dotLayout.setMarginStart(sidebarDp(8));
                row.addView(dot, dotLayout);
            }
            LinearLayout.LayoutParams rowLayout = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, sidebarDp(48));
            rowLayout.bottomMargin = sidebarDp(2);
            rows.addView(row, rowLayout);
            String description = active ? getString(R.string.ui_tmux_active_window, label) : label;
            if (agentState != null) description = description + ", " + getString(agentState.label);
            row.setContentDescription(description);
            row.setOnClickListener(view -> selectTmuxWindow(session, id, picker == null ? null : picker.get()));
            if (active) activeRow = row;
        }
        return activeRow;
    }

    private TextView tmuxWindowText(String text, int color, boolean active) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(12);
        view.setTypeface(Typeface.MONOSPACE, active ? Typeface.BOLD : Typeface.NORMAL);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private int sidebarDp(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private TextView createTmuxRow(String label) {
        TextView row = new TextView(this);
        row.setText(label);
        row.setTextAppearance(R.style.TextAppearance_TermuxPP_Body);
        applyTmuxRipple(row);
        int inset = Math.round(12 * getResources().getDisplayMetrics().density);
        row.setPaddingRelative(inset, 0, inset, 0);
        row.setMinHeight(getResources().getDimensionPixelSize(R.dimen.ui_touch_target));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setEllipsize(TextUtils.TruncateAt.END);
        row.setMaxLines(1);
        return row;
    }

    private void applyTmuxRipple(View view) {
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true))
            view.setBackgroundResource(background.resourceId);
    }

    public boolean showTmuxSwitcher(@Nullable TerminalSession session) {
        return showTmuxSwitcher(session, null);
    }

    public boolean showTmuxSwitcher(@Nullable TerminalSession session, @Nullable Boolean fullscreenOverride) {
        boolean fullscreen = mProperties.isPickerFullscreen(
            TermuxPropertyConstants.KEY_TMUX_SWITCHER_FULLSCREEN, fullscreenOverride);
        if (session == null || mTermuxService == null || !mIsVisible || isFinishing()) return false;
        if (tmuxSwitcher != null && tmuxSwitcher.isShowing()) return true;
        JSONArray windows = mTermuxService.getTmuxWindows(session);
        if (windows.length() == 0) return false;

        // Just the windows, as rows like the sidebar's in its subtle or rounded style.
        LinearLayout list = new LinearLayout(this);
        ScrollView content = pickerContent(list);
        list.setPaddingRelative(sidebarDp(12), sidebarDp(12), sidebarDp(12), sidebarDp(8));
        View activeRow = addTmuxWindows(list, session, windows, false, () -> tmuxSwitcher);
        if (mTermuxService.hasZellijTabs(session)) {
            addTmuxHeading(list, getString(R.string.ui_zellij_new_tab), view -> {
                if (tmuxSwitcher != null) tmuxSwitcher.dismiss();
                if (mTermuxService != null) mTermuxService.createTmuxWindow(session);
            });
        }
        scrollPickerTo(content, activeRow);

        tmuxSwitcher = pickerBuilder(fullscreen)
            .setView(content)
            .create();
        tmuxSwitcher.setOnDismissListener(dialog -> tmuxSwitcher = null);
        tmuxSwitcher.show();
        placePicker(tmuxSwitcher, fullscreen);
        return true;
    }

    private void selectTmuxWindow(TerminalSession session, String id, @Nullable AlertDialog picker) {
        if (picker != null) picker.dismiss();
        DrawerLayout drawer = getDrawer();
        drawer.closeDrawers();
        drawer.post(() -> {
            requestTmuxWindowSwitch(session, id);
            if (chatOverlay != null && chatOverlay.isVisible()) chatOverlay.onWindowSelected(id);
        });
    }

    public void toggleChatView() {
        ChatSurface overlay = prepareChatOverlay();
        if (overlay == null) return;
        String url = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String token = mProperties != null ? mProperties.getChatToken() : null;
        overlay.toggle(url, token, getActiveTmuxWindowId());
    }

    /** Switch the Chat View to the next or previous agent conversation, opening it if it is closed. */
    public void switchChatConversation(boolean forward) {
        ChatSurface overlay = prepareChatOverlay();
        if (overlay == null) return;
        String url = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String token = mProperties != null ? mProperties.getChatToken() : null;
        overlay.switchConversation(url, token, getActiveTmuxWindowId(), forward);
    }

    /** The action of a swipe over the Chat View messages, finger moving right or left. */
    @NonNull
    public TerminalGestureAction getChatSwipeAction(boolean right) {
        if (mProperties == null) {
            return right ? TermuxPropertyConstants.DEFAULT_CHAT_SWIPE_RIGHT_ACTION
                : TermuxPropertyConstants.DEFAULT_CHAT_SWIPE_LEFT_ACTION;
        }
        return mProperties.getChatSwipeAction(right);
    }

    /** Runs the action bound to a swipe over the Chat View messages. */
    /** Run the chat swipe's action; whether it switches the conversation (which animates the list itself). */
    public boolean performChatSwipe(boolean right) {
        if (mProperties == null || mTermuxTerminalViewClient == null) return false;
        TerminalGestureAction action = mProperties.getChatSwipeAction(right);
        if (action == TerminalGestureAction.NONE) return false;
        mTermuxTerminalViewClient.performGestureAction(action, mProperties.getChatSwipeKeys(right),
            mProperties.getChatSwipeCommand(right), mProperties.getGestureCommandContext());
        return action == TerminalGestureAction.NEXT_CONVERSATION || action == TerminalGestureAction.PREVIOUS_CONVERSATION;
    }

    @Nullable
    private String getActiveTmuxWindowId() {
        String activeWindowId = null;
        TerminalSession session = getCurrentSession();
        if (session != null && mTermuxService != null) {
            JSONArray windows = mTermuxService.getTmuxWindows(session);
            for (int i = 0; i < windows.length(); i++) {
                JSONObject w = windows.optJSONObject(i);
                if (w != null && w.optBoolean("active")) {
                    activeWindowId = w.optString("id", null);
                    break;
                }
            }
        }
        return activeWindowId;
    }

    /** Gives the Chat View the fonts and colors of the settings. */
    private void applyChatAppearance() {
        if (mProperties == null) return;
        if (nativeChat != null) {
            nativeChat.applyTypography(mProperties.getChatFont(), mProperties.getChatFontSize());
            nativeChat.applyComposerLayout(mProperties.getChatComposerLayout());
            nativeChat.applyPanelLayout(mProperties.getChatPanelLayout());
            nativeChat.applyPanelTypography(mProperties.getChatPanelFont(), mProperties.getChatPanelFontSize());
            nativeChat.applyColors(mProperties.getChatAccentColor(),
                mProperties.getChatUserBubbleColor(), mProperties.getChatUserTextColor());
        }
        if (pageChat != null) {
            pageChat.applyWishes(mProperties.getChatFont(), mProperties.getChatFontSize(),
                mProperties.getChatComposerLayout(), mProperties.getChatAccentColor(),
                mProperties.getChatUserBubbleColor(), mProperties.getChatUserTextColor(),
                mProperties.isChatUploadsStripLocation(),
                // The page knows these two only
                mProperties.getChatSwipeAction(false) == TermuxPropertyConstants.DEFAULT_CHAT_SWIPE_LEFT_ACTION
                    || mProperties.getChatSwipeAction(true) == TermuxPropertyConstants.DEFAULT_CHAT_SWIPE_RIGHT_ACTION);
        }
    }

    /** Whether {@code sessions.chat.engine} asks for the page, and it can be shown. */
    private boolean usesChatPage() {
        if (mProperties == null || nativeChatForNow || !mProperties.isChatEngineWeb()) return false;
        int problem = ChatPageController.problem();
        if (problem == 0) return true;
        if (!toldNoChatPage) Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
        toldNoChatPage = true;
        return false;
    }

    /** The Chat View with the typography and colors of the settings, or null if it cannot be shown now. */
    @Nullable
    private ChatSurface prepareChatOverlay() {
        if (mIsInvalidState || isFinishing() || isDestroyed()) return null;
        android.widget.FrameLayout frame = findViewById(R.id.terminal_content_frame);
        if (frame == null) return null;
        if (nativeChat == null) nativeChat = new ChatOverlayController(this, frame);
        ChatSurface wanted = nativeChat;
        if (usesChatPage()) {
            if (pageChat == null) pageChat = new ChatPageController(this, frame, nativeChat);
            wanted = pageChat;
        }
        ChatSurface before = chatOverlay;
        chatOverlay = wanted;
        applyChatAppearance();
        if (before != null && before != wanted) {
            // The native one gives a draft to the agent's own input line as it closes, where the page finds it
            if (before == pageChat) {
                pageChat.finish();
            } else {
                pageChat.takeOver(nativeChat.shownSession());
                before.hideWithoutFocusing();
            }
        }
        return chatOverlay;
    }

    /** Prompts wait in the page since the app ran last: they go out without anybody opening the Chat View. */
    private void finishChatPage() {
        if (mIsInvalidState || isFinishing() || isDestroyed() || pageChat != null
            || !ChatPageController.isUnfinished(this) || ChatPageController.problem() != 0) return;
        android.widget.FrameLayout frame = findViewById(R.id.terminal_content_frame);
        if (frame == null) return;
        if (nativeChat == null) nativeChat = new ChatOverlayController(this, frame);
        pageChat = new ChatPageController(this, frame, nativeChat);
        pageChat.finish();
    }

    /** From the page, when it cannot be shown: the native Chat View until the app is opened anew. */
    public void showNativeChat() {
        nativeChatForNow = true;
        if (chatOverlay != null) chatOverlay.hideWithoutFocusing();
        openChatViewForSession(null, getActiveTmuxWindowId());
    }

    public boolean areAgentNotificationsOn() {
        return mProperties != null && !TermuxPropertyConstants.AGENT_NOTIFICATIONS_OFF.equals(mProperties.getAgentNotificationsMode());
    }

    /**
     * Shows the terminal that is attached to the tmux of {@code host} where the window is, with that window; false
     * when there is none here.
     */
    public boolean showTmuxWindow(@Nullable String host, @NonNull String windowId) {
        if (mTermuxService == null || host == null || windowId.isEmpty()) return false;
        TerminalSession found = null;
        for (int i = 0; i < mTermuxService.getTermuxSessionsSize(); i++) {
            TermuxSession termuxSession = mTermuxService.getTermuxSession(i);
            TerminalSession session = termuxSession == null ? null : termuxSession.getTerminalSession();
            String[] context = mTermuxService.getTmuxPaneContext(session);
            if (context == null || !SidebarModel.sameHost(context[0], host)) continue;
            JSONArray windows = mTermuxService.getTmuxWindows(session);
            for (int w = 0; w < windows.length(); w++) {
                JSONObject window = windows.optJSONObject(w);
                if (window == null || !windowId.equals(window.optString("id"))) continue;
                // The one in front wins over others with the same window
                if (found == null || session == getCurrentSession()) found = session;
            }
        }
        if (found == null) return false;
        hideChatView();
        if (found != getCurrentSession()) mTermuxTerminalSessionActivityClient.setCurrentSession(found);
        mTermuxService.selectTmuxWindow(found, windowId);
        return true;
    }

    public boolean isChatViewVisible() {
        return chatOverlay != null && chatOverlay.isVisible();
    }

    public boolean isChatUploadsStripLocation() {
        return mProperties == null || mProperties.isChatUploadsStripLocation();
    }

    public boolean isChatLongAnswersFromStart() {
        return mProperties == null || mProperties.isChatLongAnswersFromStart();
    }

    public boolean isChatMergeSessionsEnabled() {
        return mProperties == null || mProperties.isChatMergeSessionsEnabled();
    }

    @Nullable
    public String getChatAgentsJson() {
        return mProperties != null ? mProperties.getChatAgentsJson() : null;
    }

    @NonNull
    public String getChatScrollToBottomButton() {
        return mProperties != null ? mProperties.getChatScrollToBottomButton()
            : TermuxPropertyConstants.DEFAULT_CHAT_SCROLL_TO_BOTTOM_BUTTON;
    }

    @NonNull
    public String getChatLastPromptButton() {
        return mProperties != null ? mProperties.getChatLastPromptButton()
            : TermuxPropertyConstants.DEFAULT_CHAT_LAST_PROMPT_BUTTON;
    }

    public String getChatHostsJson() {
        return mProperties != null ? mProperties.getChatHostsJson() : null;
    }

    @NonNull
    public String getChatConversationsStyle() {
        return mProperties != null
            ? mProperties.getChatConversationsStyle()
            : TermuxPropertyConstants.DEFAULT_CHAT_CONVERSATIONS_STYLE;
    }

    /** The sidebar at an edge of what is shown now, the terminal or the Chat View; see {@link TermuxSharedProperties#getSidebar}. */
    @NonNull
    public String getSidebarMode(boolean right) {
        if (mProperties != null) return mProperties.getSidebar(isChatViewVisible(), right);
        return right ? TermuxPropertyConstants.DEFAULT_SIDEBAR_RIGHT : TermuxPropertyConstants.DEFAULT_SIDEBAR_LEFT;
    }

    @NonNull
    public java.util.List<com.termux.app.chat.ChatConversationsSheet.TermuxSessionEntry> getChatTermuxSessions() {
        java.util.List<com.termux.app.chat.ChatConversationsSheet.TermuxSessionEntry> out = new java.util.ArrayList<>();
        if (mTermuxService == null) return out;
        TerminalSession current = getCurrentSession();
        int count = mTermuxService.getTermuxSessionsSize();
        for (int i = 0; i < count; i++) {
            TermuxSession ts = mTermuxService.getTermuxSession(i);
            TerminalSession s = ts == null ? null : ts.getTerminalSession();
            if (s == null) continue;
            String title = s.getTitle();
            if (title == null || title.trim().isEmpty()) {
                title = "Session " + (i + 1);
            }
            out.add(new com.termux.app.chat.ChatConversationsSheet.TermuxSessionEntry(
                s.mHandle, i + 1, title, s == current));
        }
        return out;
    }

    public void switchToTermuxSessionByHandle(@NonNull String handle) {
        if (mTermuxService == null || mTermuxTerminalSessionActivityClient == null) return;
        TerminalSession target = mTermuxService.getTerminalSessionForHandle(handle);
        if (target != null) {
            mTermuxTerminalSessionActivityClient.setCurrentSession(target);
        }
    }

    /**
     * Switches to the TermuxPP terminal session corresponding to a Chat View conversation's
     * remote host / tmux window so returning to Terminal lands in the exact session and window.
     */
    public void switchToTermuxSessionForChat(@Nullable String host,
                                             @Nullable String windowId,
                                             @Nullable String windowName) {
        if (mTermuxService == null || mTermuxTerminalSessionActivityClient == null) return;
        String hostLower = (host != null && !host.trim().isEmpty()) ? host.trim().toLowerCase() : null;
        int count = mTermuxService.getTermuxSessionsSize();
        TerminalSession best = null;
        int bestScore = 0;
        for (int i = 0; i < count; i++) {
            TermuxSession ts = mTermuxService.getTermuxSession(i);
            TerminalSession s = ts == null ? null : ts.getTerminalSession();
            if (s == null) continue;
            int score = 0;
            String title = s.getTitle();
            if (hostLower != null && title != null && title.toLowerCase().contains(hostLower)) {
                score += 10;
            }
            if (windowId != null && !windowId.isEmpty()) {
                JSONArray windows = mTermuxService.getTmuxWindows(s);
                for (int w = 0; w < windows.length(); w++) {
                    JSONObject win = windows.optJSONObject(w);
                    if (win == null) continue;
                    if (windowId.equals(win.optString("id"))) {
                        String wn = win.optString("name", "");
                        if (windowName != null && !windowName.isEmpty() && windowName.equals(wn)) {
                            score += 8;
                        } else {
                            score += 3;
                        }
                        break;
                    }
                }
            }
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        if (best != null && best != getCurrentSession()) {
            mTermuxTerminalSessionActivityClient.setCurrentSession(best);
        }
    }

    /** The current session's host and pane became known: an open Chat View may pick a better conversation. */
    public void onCurrentPaneContextKnown() {
        if (chatOverlay != null && chatOverlay.isVisible()) chatOverlay.onCurrentPaneContextKnown();
    }

    /** An open Chat View follows the terminal: it shows the conversation of the new session's host and pane. */
    public void onTerminalSessionSwitched() {
        if (chatOverlay != null && chatOverlay.isVisible()) chatOverlay.onWindowChanged(null);
    }

    /** The host and active pane the current session's tmux plugin reported (report version 3), or null. */
    @Nullable
    public String[] getCurrentTmuxPaneContext() {
        return mTermuxService != null ? mTermuxService.getTmuxPaneContext(getCurrentSession()) : null;
    }

    public void onChatViewVisibilityChanged(boolean visible) {
        if (mTermuxService != null) mTermuxService.onChatViewVisibilityChanged(visible);
        refreshDaemonNotifications();
        applyTerminalToolbarVisibility();
        setMargins();
        paintWindow();
        if (mTermuxActivityRootView != null) mTermuxActivityRootView.requestApplyInsets();
        if (mTerminalView != null) {
            mTerminalView.setSizeUpdatesSuspended(visible);
            mTerminalView.setCovered(visible);
            mTerminalView.setFocusable(!visible);
            mTerminalView.setFocusableInTouchMode(!visible);
            if (visible) {
                mTerminalView.clearFocus();
            } else {
                mTerminalView.requestFocus();
            }
        }
        updateSidebarLocks();
        updateSidebars();
    }

    public void launchChatCameraCapture() {
        // The app declares CAMERA (for the API), so Android refuses ACTION_IMAGE_CAPTURE until it is granted
        if (checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQUEST_CHAT_CAMERA_PERMISSION);
            return;
        }
        try {
            java.io.File dir = new java.io.File(getCacheDir(), "chat_captures");
            if (!dir.exists()) dir.mkdirs();
            java.io.File outFile = new java.io.File(dir, "photo-" + System.currentTimeMillis() + ".jpg");
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(
                this, getPackageName() + ".chat.fileprovider", outFile);
            pendingChatCameraUri = uri;
            Intent intent = com.termux.app.chat.ChatAttachMenu.cameraIntent(uri);
            startActivityForResult(intent, REQUEST_CHAT_CAMERA_CAPTURE);
        } catch (Exception e) {
            pendingChatCameraUri = null;
            launchChatImagePicker();
        }
    }

    public void launchChatImagePicker() {
        Intent intent = com.termux.app.chat.ChatAttachMenu.photosIntent(android.os.Build.VERSION.SDK_INT);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            startActivityForResult(intent, REQUEST_CHAT_IMAGE_PICK);
        } else {
            startActivityForResult(Intent.createChooser(intent, "Choose photos"), REQUEST_CHAT_IMAGE_PICK);
        }
    }

    public void launchChatFilePicker() {
        startActivityForResult(com.termux.app.chat.ChatAttachMenu.filesIntent(), REQUEST_CHAT_FILE_PICK);
    }

    public void launchChatVoiceInput() {
        Intent intent = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        try {
            startActivityForResult(intent, REQUEST_CHAT_VOICE_INPUT);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(this, "Voice input unavailable", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void requestTmuxWindowSwitch(TerminalSession session, String id) {
        if (!mIsVisible || isFinishing() || isDestroyed() || mTermuxService == null) return;
        long started = SystemClock.elapsedRealtime();
        TmuxWindows.Selection selection = mTermuxService.selectTmuxWindow(session, id);
        if (selection == TmuxWindows.Selection.UNAVAILABLE) {
            Toast.makeText(this, R.string.ui_tmux_attachment_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selection == TmuxWindows.Selection.SWITCH_REQUESTED)
            Logger.logDebug(LOG_TAG, "tmux switch dispatched in " + (SystemClock.elapsedRealtime() - started) + " ms");
        if (session != getCurrentSession()) mTermuxTerminalSessionActivityClient.setCurrentSession(session);
    }

    private final class Sidebar {
        final View panel;
        final SessionsListView sessions;
        final boolean right;
        @Nullable TermuxSessionsListViewController adapter;
        @Nullable TerminalSession drilledSession;
        boolean tmuxMode;
        String lastLayout;
        /** The classic content of the drawer. */
        final View classic;
        /** The list or rail, instead of the classic content. */
        @Nullable SidebarView modern;
        /** The content is behind what it shows; it is brought up to date when the drawer opens. */
        boolean stale = true;
        /** A choice in the sidebar closes it: what it shows stays as it is while it slides away. */
        boolean leaving;
        /** What the system's bars cover of it. */
        @NonNull Insets bars = Insets.NONE;

        Sidebar(View panel, boolean right) {
            this.panel = panel;
            this.right = right;
            classic = panel.findViewById(R.id.classic_sidebar);
            sessions = panel.findViewById(R.id.terminal_sessions_list);
            classic.setBackgroundResource(right ? R.drawable.ui_tmux_right_shelf : R.drawable.ui_session_shelf);
            panel.findViewById(R.id.settings_button).setOnClickListener(v ->
                ActivityUtils.startActivity(TermuxActivity.this, new Intent(TermuxActivity.this, SettingsActivity.class)));

            View create = panel.findViewById(R.id.new_session_button);
            create.setOnClickListener(v -> mTermuxTerminalSessionActivityClient.addNewSession(false, null));
            create.setOnLongClickListener(v -> {
                askNewSessionName();
                return true;
            });
            View keyboard = panel.findViewById(R.id.toggle_keyboard_button);
            keyboard.setOnClickListener(v -> {
                sidebarKeyboard.forget();
                mTermuxTerminalViewClient.onToggleSoftKeyboardRequest();
                getDrawer().closeDrawers();
            });
            keyboard.setOnLongClickListener(v -> {
                toggleTerminalToolbar();
                return true;
            });
            View chat = panel.findViewById(R.id.toggle_chat_button);
            if (chat != null) {
                chat.setOnClickListener(v -> {
                    getDrawer().closeDrawers();
                    toggleChatView();
                });
            }
        }

        /** The sidebar reaches the edges of the screen as well then, but its content does not. */
        void setBars(@NonNull Insets bars) {
            if (bars.equals(this.bars)) return;
            this.bars = bars;
            panel.setPadding(bars.left, 0, bars.right, 0);
            classic.setPadding(0, bars.top, 0, bars.bottom);
            if (modern != null) modern.setBars(bars);
        }

        void bindSessions() {
            adapter = new TermuxSessionsListViewController(TermuxActivity.this,
                mTermuxService.getTermuxSessions(), sessions, right);
            sessions.setAdapter(adapter);
            sessions.setOnItemClickListener(adapter);
            sessions.setOnItemLongClickListener(adapter);
            sessions.setReorderListener(adapter);
        }

        void dismissDialogs() {
            if (adapter != null) adapter.dismissDialogs();
        }

        void checkSession(int position, boolean scroll) {
            sessions.setItemChecked(position, true);
            if (!scroll) return;
            // Allow the list to lay out newly added sessions before scrolling.
            sessions.postDelayed(() -> {
                if (sessions.getCheckedItemPosition() == position) sessions.smoothScrollToPosition(position);
            }, 1000);
        }

        void back() {
            if (modern == null && (drilledSession != null || tmuxMode)) {
                drilledSession = null;
                tmuxMode = false;
                update();
            } else {
                getDrawer().closeDrawer(panel);
            }
        }

        boolean showTmuxWindows() {
            return sidebarSetting(right ? TermuxPropertyConstants.KEY_SIDEBAR_RIGHT_TMUX_WINDOWS
                : TermuxPropertyConstants.KEY_SIDEBAR_LEFT_TMUX_WINDOWS);
        }

        boolean showSessions() {
            return sidebarSetting(right ? TermuxPropertyConstants.KEY_SIDEBAR_RIGHT_SESSIONS
                : TermuxPropertyConstants.KEY_SIDEBAR_LEFT_SESSIONS);
        }

        void updateSessionTitle() {
            // A tmux-only drawer displays window labels from tmux. Rebuilding its rows for an
            // unrelated terminal title can detach the row that Android is dispatching a tap to.
            if (modern != null || !showTmuxWindows() || showSessions()) update();
        }

        /** Put the content of the chosen design into the drawer. */
        private void applyDesign() {
            String mode = getSidebarMode(right);
            boolean rail = TermuxPropertyConstants.SIDEBAR_RAIL.equals(mode);
            boolean list = TermuxPropertyConstants.SIDEBAR_LIST.equals(mode);
            // The Chat View has an accent of its own, for its sidebar too
            Integer accent = isChatViewVisible() && mProperties != null ? mProperties.getChatAccentColor() : null;
            if (modern != null && ((!rail && !list) || modern.isRail() != rail || !modern.hasAccent(accent))) {
                ((ViewGroup) panel).removeView(modern);
                modern = null;
            }
            if ((rail || list) && modern == null) {
                modern = new SidebarView(TermuxActivity.this, rail, right, accent, sidebarListener);
                modern.setBars(this.bars);
                ((ViewGroup) panel).addView(modern, new android.widget.FrameLayout.LayoutParams(-1, -1));
                stale = true;
            }
            classic.setVisibility(modern == null ? View.VISIBLE : View.GONE);
            int width = modern == null ? getResources().getDimensionPixelSize(R.dimen.ui_drawer_width)
                : sidebarDp(SidebarView.widthDp(rail, getResources().getConfiguration().screenWidthDp));
            ViewGroup.LayoutParams params = panel.getLayoutParams();
            if (params.width == width) return;
            params.width = width;
            panel.setLayoutParams(params);
        }

        boolean isShown() {
            return getDrawer().isDrawerVisible(panel);
        }

        /** Bring the list or rail up to date if it is open; otherwise that waits until it opens. */
        void refresh() {
            if (modern == null) return;
            stale = true;
            if (isShown() && !leaving) bindModern();
        }

        void bindModern() {
            if (modern == null || !stale) return;
            stale = false;
            modern.bind(buildSidebarModel());
        }

        void onClosed() {
            leaving = false;
            applyDesign();
            if (modern != null) modern.reset();
        }

        void update() {
            // The design may change with the view that a tap in the sidebar opens: not while it slides away
            if (!isShown()) applyDesign();
            if (modern != null) {
                getDrawer().setDrawerTitle(right ? Gravity.END : Gravity.START, getString(R.string.ui_sidebar_title));
                refresh();
                return;
            }
            boolean showSessions = showSessions();
            boolean showTmux = showTmuxWindows();
            boolean showCreate = sidebarSetting(right ? TermuxPropertyConstants.KEY_SIDEBAR_RIGHT_NEW_SESSION
                : TermuxPropertyConstants.KEY_SIDEBAR_LEFT_NEW_SESSION);
            boolean showKeyboard = sidebarSetting(right ? TermuxPropertyConstants.KEY_SIDEBAR_RIGHT_KEYBOARD
                : TermuxPropertyConstants.KEY_SIDEBAR_LEFT_KEYBOARD);
            boolean showChat = sidebarSetting(right ? TermuxPropertyConstants.KEY_SIDEBAR_RIGHT_CHAT
                : TermuxPropertyConstants.KEY_SIDEBAR_LEFT_CHAT);
            View keyboard = panel.findViewById(R.id.toggle_keyboard_button);
            keyboard.setVisibility(showKeyboard ? View.VISIBLE : View.GONE);
            LinearLayout.LayoutParams keyboardParams = (LinearLayout.LayoutParams) keyboard.getLayoutParams();
            int keyboardMargin = showCreate ? sidebarDp(8) : 0;
            if (keyboardParams.getMarginStart() != keyboardMargin) {
                keyboardParams.setMarginStart(keyboardMargin);
                keyboard.setLayoutParams(keyboardParams);
            }
            View chat = panel.findViewById(R.id.toggle_chat_button);
            if (chat != null) {
                chat.setVisibility(showChat ? View.VISIBLE : View.GONE);
                LinearLayout.LayoutParams chatParams = (LinearLayout.LayoutParams) chat.getLayoutParams();
                int chatMargin = (showCreate || showKeyboard) ? sidebarDp(8) : 0;
                if (chatParams.getMarginStart() != chatMargin) {
                    chatParams.setMarginStart(chatMargin);
                    chat.setLayoutParams(chatParams);
                }
            }
            panel.findViewById(R.id.new_session_button).setVisibility(showCreate ? View.VISIBLE : View.GONE);
            panel.findViewById(R.id.sidebar_actions).setVisibility(
                showCreate || showKeyboard || showChat ? View.VISIBLE : View.GONE);

            int windowTitle = mTermuxService != null && mTermuxService.hasZellijTabs(getCurrentSession())
                ? R.string.ui_zellij_tabs : R.string.ui_tmux_switcher_title;
            int title = showTmux && !showSessions ? windowTitle : R.string.ui_drawer_title;
            ((TextView) panel.findViewById(R.id.sidebar_title)).setText(title);
            getDrawer().setDrawerTitle(right ? Gravity.END : Gravity.START, getString(title));
            String layout = tmuxSidebarLayout();
            if (!layout.equals(lastLayout) || !showTmux || !showSessions) {
                lastLayout = layout;
                drilledSession = null;
                tmuxMode = false;
            }

            List<TerminalSession> attachments = new ArrayList<>();
            if (showSessions && showTmux && mTermuxService != null) {
                for (int i = 0; i < mTermuxService.getTermuxSessionsSize(); i++) {
                    TerminalSession terminal = mTermuxService.getTermuxSession(i).getTerminalSession();
                    if (terminal != null && mTermuxService.getTmuxWindows(terminal).length() > 0)
                        attachments.add(terminal);
                }
            }
            if (!attachments.contains(drilledSession)) drilledSession = null;
            if (attachments.isEmpty()) tmuxMode = false;

            boolean modes = layout.equals(TermuxPropertyConstants.TMUX_SIDEBAR_MODES) && !attachments.isEmpty();
            boolean currentWindowsOnly = showTmux && !showSessions;
            boolean showWindows = currentWindowsOnly || drilledSession != null || tmuxMode;
            TextView navigation = panel.findViewById(R.id.tmux_sidebar_navigation);
            navigation.setVisibility(modes || drilledSession != null ? View.VISIBLE : View.GONE);
            navigation.setText(drilledSession != null ? R.string.ui_tmux_sidebar_back
                : tmuxMode ? R.string.ui_tmux_sidebar_sessions : windowTitle);
            navigation.setOnClickListener(view -> {
                if (drilledSession != null) drilledSession = null;
                else tmuxMode = !tmuxMode;
                update();
            });

            sessions.setVisibility(showSessions && !showWindows ? View.VISIBLE : View.GONE);
            View windowPanel = panel.findViewById(R.id.tmux_sidebar_panel);
            View empty = panel.findViewById(R.id.tmux_sidebar_empty);
            LinearLayout rows = panel.findViewById(R.id.tmux_sidebar_groups);
            rows.removeAllViews();
            windowPanel.setVisibility(showWindows ? View.VISIBLE : View.GONE);
            empty.setVisibility(View.GONE);
            panel.findViewById(R.id.sidebar_spacer).setVisibility(showSessions || showWindows ? View.GONE : View.VISIBLE);
            if (!showWindows || mTermuxService == null) return;

            if (currentWindowsOnly) {
                TerminalSession session = getCurrentSession();
                JSONArray windows = session == null ? new JSONArray() : mTermuxService.getTmuxWindows(session);
                if (windows.length() > 0) {
                    addTmuxWindows(rows, session, windows, false, null);
                } else {
                    windowPanel.setVisibility(View.GONE);
                    empty.setVisibility(View.VISIBLE);
                }
                return;
            }

            for (TerminalSession terminal : attachments) {
                if (drilledSession != null && terminal != drilledSession) continue;
                String label = terminal.mSessionName;
                if (TextUtils.isEmpty(label)) label = terminal.getTitle();
                if (TextUtils.isEmpty(label)) label = getString(R.string.ui_session_unnamed,
                    mTermuxService.getIndexOfSession(terminal) + 1);
                addTmuxHeading(rows, label, null);
                addTmuxWindows(rows, terminal, mTermuxService.getTmuxWindows(terminal), true, null);
            }
        }
    }

    private final SidebarView.Listener sidebarListener = new SidebarView.Listener() {
        @Override
        public void onRow(@NonNull SidebarModel.Row row) {
            TerminalSession terminal = row.terminal == null || mTermuxService == null ? null
                : mTermuxService.getTerminalSessionForHandle(row.terminal);
            boolean chat = isChatViewVisible();
            if (row.chat != null && (chat || terminal == null)) {
                closeSidebars();
                if (chat) chatOverlay.openConversation(row.chat);
                else openChatViewForSession(row.chat.id, row.windowId);
                return;
            }
            if (terminal == null) return;
            // A window without an agent has nothing to show in the Chat View
            if (chat && !row.agent) {
                closeSidebars();
                chatOverlay.hideWithoutFocusing();
            }
            if (row.windowId != null) selectTmuxWindow(terminal, row.windowId);
            else onTerminal(row.terminal);
        }

        @Override
        public void onAllow(@NonNull SidebarModel.Row row, @NonNull ChatModels.QuickOption option,
                            @NonNull Runnable failed) {
            ChatModels.Session session = row.chat;
            if (session == null || !isStillAsking(session)) {
                Toast.makeText(TermuxActivity.this, R.string.ui_sidebar_answer_changed, Toast.LENGTH_SHORT).show();
                failed.run();
                return;
            }
            String url = session.endpointUrl != null ? session.endpointUrl
                : mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
            ChatClient client = sidebarClients.computeIfAbsent(url,
                u -> new ChatClient(u, mProperties != null ? mProperties.getChatToken() : null));
            AgentNotificationActionReceiver.send(client, session.id, option.action, option.value, option.dialogId,
                new ChatClient.Callback<Void>() {
                    @Override public void onSuccess(Void result) { }

                    @Override
                    public void onError(@NonNull String message) {
                        if (isFinishing() || isDestroyed()) return;
                        Toast.makeText(TermuxActivity.this, getString(R.string.ui_sidebar_answer_failed, message),
                            Toast.LENGTH_LONG).show();
                        failed.run();
                    }
                });
        }

        /** Whether the agent still asks what the sidebar shows: its daemon may have reported the next question already. */
        private boolean isStillAsking(@NonNull ChatModels.Session session) {
            for (ChatModels.Session now : liveAgents())
                if (now.id.equals(session.id) && java.util.Objects.equals(now.endpointUrl, session.endpointUrl))
                    return SidebarModel.questionOf(now).equals(SidebarModel.questionOf(session));
            return false;
        }

        @Override
        public void onTerminal(@NonNull String handle) {
            closeSidebars();
            switchToTermuxSessionByHandle(handle);
        }

        @Override
        public void onTerminalActions(@NonNull String handle) {
            TerminalSession session = mTermuxService == null ? null : mTermuxService.getTerminalSessionForHandle(handle);
            if (session != null && leftSidebar.adapter != null)
                leftSidebar.adapter.showActions(mTermuxService.getIndexOfSession(session));
        }

        @Override
        public void onNewSession(boolean named) {
            closeSidebars();
            if (isChatViewVisible()) chatOverlay.hideWithoutFocusing();
            if (named) askNewSessionName();
            else mTermuxTerminalSessionActivityClient.addNewSession(false, null);
        }

        @Override
        public void onNewWindow(@NonNull String handle) {
            TerminalSession session = mTermuxService == null ? null : mTermuxService.getTerminalSessionForHandle(handle);
            if (session == null) return;
            closeSidebars();
            if (session != getCurrentSession()) mTermuxTerminalSessionActivityClient.setCurrentSession(session);
            mTermuxService.createTmuxWindow(session);
        }

        @Override
        public void onNewConversation() {
            closeSidebars();
            if (isChatViewVisible()) chatOverlay.newConversation();
        }

        @Override
        public void onUnshelve(@NonNull ChatShelf.Item item, @NonNull Runnable failed) {
            // The sidebar goes once the conversation is there; until then its row says that it is being opened
            chatOverlay.unshelve(item, () -> TermuxActivity.this.closeSidebars(), failed);
        }

        @Override
        public void onRemoveShelved(@NonNull ChatShelf.Item item) {
            chatOverlay.removeFromShelf(item);
        }

        @Override
        public void onSettings() {
            ActivityUtils.startActivity(TermuxActivity.this, new Intent(TermuxActivity.this, SettingsActivity.class));
        }

        @Override
        public void onShowChat(boolean chat) {
            closeSidebars();
            if (chat != isChatViewVisible()) toggleChatView();
        }
    };

    private void closeSidebars() {
        for (Sidebar sidebar : new Sidebar[] {leftSidebar, rightSidebar}) sidebar.leaving = sidebar.isShown();
        getDrawer().closeDrawers();
    }

    private final java.util.Map<String, ChatClient> sidebarClients = new java.util.HashMap<>();
    private boolean sidebarRefreshPending;
    private final Runnable refreshSidebars = () -> {
        sidebarRefreshPending = false;
        leftSidebar.refresh();
        rightSidebar.refresh();
    };
    /** An agent's progress reaches an open sidebar, a few times a second at most; a closed one is only marked. */
    private final ChatSessionHub.Listener sidebarHubListener = () -> {
        if (!leftSidebar.isShown() && !rightSidebar.isShown()) {
            refreshSidebars.run();
        } else if (!sidebarRefreshPending) {
            sidebarRefreshPending = true;
            getWindow().getDecorView().postDelayed(refreshSidebars, 150);
        }
    };

    @NonNull
    private static List<ChatModels.Session> liveAgents() {
        List<ChatModels.Session> agents = new ArrayList<>();
        ChatSessionHub hub = ChatSessionHub.get();
        for (String endpoint : hub.endpoints()) {
            List<ChatModels.Session> live = hub.liveSessions(endpoint);
            if (live != null) agents.addAll(live);
        }
        return agents;
    }

    @NonNull
    private SidebarModel buildSidebarModel() {
        List<SidebarModel.Terminal> terminals = new ArrayList<>();
        TerminalSession current = getCurrentSession();
        for (int i = 0; mTermuxService != null && i < mTermuxService.getTermuxSessionsSize(); i++) {
            TermuxSession termuxSession = mTermuxService.getTermuxSession(i);
            TerminalSession session = termuxSession == null ? null : termuxSession.getTerminalSession();
            if (session == null) continue;
            String[] context = mTermuxService.getTmuxPaneContext(session);
            terminals.add(new SidebarModel.Terminal(session.mHandle, i + 1, session.mSessionName, session.getTitle(),
                session == current, context == null ? null : context[0], mTermuxService.getTmuxWindows(session),
                getSessionBookmarkColor(session.mSessionName)));
        }
        boolean chat = isChatViewVisible();
        java.util.Set<String> liveHosts = new java.util.HashSet<>();
        ChatSessionHub hub = ChatSessionHub.get();
        for (String endpoint : hub.endpoints()) {
            String host = hub.liveHost(endpoint);
            if (host != null) liveHosts.add(host);
        }
        return SidebarModel.build(terminals, liveAgents(), liveHosts, chat, chat ? chatOverlay.shownSession() : null,
            getString(R.string.ui_session_unnamed)).withShelf(chat ? hub.shelves() : java.util.Collections.emptyList());
    }

    private void askNewSessionName() {
        TextInputDialogUtils.textInput(this, R.string.title_create_named_session, null,
            R.string.action_create_named_session_confirm, text -> mTermuxTerminalSessionActivityClient.addNewSession(false, text),
            R.string.action_new_session_failsafe, text -> mTermuxTerminalSessionActivityClient.addNewSession(true, text),
            -1, null, null);
    }

    private boolean sidebarSetting(String key) {
        return (boolean) mProperties.getInternalPropertyValue(key, true);
    }

    /** The terminal selects text: a swipe from the edge must not open a sidebar. */
    private boolean mSidebarCopyMode;

    public void setSidebarCopyMode(boolean copyMode) {
        mSidebarCopyMode = copyMode;
        updateSidebarLocks();
    }

    private void updateSidebarLocks() {
        DrawerLayout drawer = getDrawer();
        if (drawer == null) return;
        boolean copyMode = mSidebarCopyMode && !isChatViewVisible();
        for (boolean right : new boolean[] {false, true}) {
            int side = right ? Gravity.END : Gravity.START;
            int lockMode = copyMode || TermuxPropertyConstants.SIDEBAR_OFF.equals(getSidebarMode(right))
                ? DrawerLayout.LOCK_MODE_LOCKED_CLOSED : DrawerLayout.LOCK_MODE_UNLOCKED;
            if (drawer.getDrawerLockMode(side) != lockMode) drawer.setDrawerLockMode(lockMode, side);
        }
    }

    private void configureSessionShelf() {
        DrawerLayout drawer = getDrawer();
        drawer.setScrimColor(ContextCompat.getColor(this, R.color.ui_session_shelf_scrim));
        leftSidebar = new Sidebar(findViewById(R.id.left_drawer), false);
        rightSidebar = new Sidebar(findViewById(R.id.right_tmux_drawer), true);
        ChatSessionHub.get().addListener(sidebarHubListener);
        updateSidebarLocks();
        updateSidebars();
        float revealOffset = 12f * getResources().getDisplayMetrics().density;
        sidebarKeyboard = new SidebarKeyboard(drawer, new SidebarKeyboard.Keyboard() {
            @Override
            public boolean isInTheWay() {
                if (!(boolean) mProperties.getInternalPropertyValue(
                    TermuxPropertyConstants.KEY_HIDE_SOFT_KEYBOARD_ON_SIDEBAR, true)) return false;
                WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(drawer);
                return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
            }

            @Override
            public void hide() {
                KeyboardUtils.hideSoftKeyboard(TermuxActivity.this, drawer);
            }

            @Override
            public void restore() {
                if (!mIsVisible || !hasWindowFocus() || isFinishing()
                    || KeyboardUtils.areDisableSoftKeyboardFlagsSet(TermuxActivity.this)) return;

                View input = getCurrentFocus();
                if (input == null || !input.onCheckIsTextEditor()) {
                    input = mTerminalView;
                    if (!input.requestFocus()) return;
                }
                KeyboardUtils.showSoftKeyboard(TermuxActivity.this, input);
            }
        });
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            /** A finger is pulling a sidebar in; the keyboard goes with the first movement. */
            private boolean pullingIn;

            @Override
            public void onDrawerSlide(@NonNull View panel, float offset) {
                if (pullingIn && offset > 0) {
                    pullingIn = false;
                    if (!opensConversationsSheet(panel == rightSidebar.panel)) sidebarKeyboard.hide();
                }
                Sidebar sidebar = panel == rightSidebar.panel ? rightSidebar : leftSidebar;
                if (sidebar.modern != null) {
                    if (offset > 0 && !sidebar.leaving) sidebar.bindModern();
                    return;
                }
                boolean animated = Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                    || ValueAnimator.areAnimatorsEnabled();
                float direction = panel.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 1f : -1f;
                if (sidebar.right) direction = -direction;
                float remaining = 1f - offset;
                sidebar.sessions.setTranslationX(animated ? direction * revealOffset * remaining * remaining : 0f);
            }

            @Override
            public void onDrawerStateChanged(int newState) {
                updateExtraKeysBubble();
                pullingIn = newState == DrawerLayout.STATE_DRAGGING
                    && !drawer.isDrawerOpen(Gravity.START) && !drawer.isDrawerOpen(Gravity.END);
                // Also after a pull that was let go of too early, which closes nothing
                if (newState == DrawerLayout.STATE_IDLE) keyboardAfterSidebar();
            }

            @Override
            public void onDrawerOpened(@NonNull View panel) {
                Sidebar opened = panel == rightSidebar.panel ? rightSidebar : leftSidebar;
                if (opened.leaving) {
                    // Caught while it slid away and pulled open again
                    opened.leaving = false;
                    opened.refresh();
                }
                boolean isRight = panel == rightSidebar.panel;
                if (opensConversationsSheet(isRight)) {
                    drawer.closeDrawer(panel);
                    chatOverlay.openConversationsSheet(isRight ? "sidebar-right" : "sidebar-left");
                    return;
                }
                sidebarKeyboard.hide();
            }

            @Override
            public void onDrawerClosed(@NonNull View panel) {
                (panel == rightSidebar.panel ? rightSidebar : leftSidebar).onClosed();
                keyboardAfterSidebar();
            }

            private void keyboardAfterSidebar() {
                if (!drawer.isDrawerVisible(Gravity.START) && !drawer.isDrawerVisible(Gravity.END))
                    sidebarKeyboard.onSidebarGone();
            }
        });
    }

    public DrawerLayout getDrawer() {
        return (DrawerLayout) findViewById(R.id.drawer_layout);
    }


    public ViewPager getTerminalToolbarViewPager() {
        return (ViewPager) findViewById(R.id.terminal_toolbar_view_pager);
    }

    public float getTerminalToolbarDefaultHeight() {
        return mTerminalToolbarDefaultHeight;
    }

    public boolean isTerminalViewSelected() {
        return getTerminalToolbarViewPager().getCurrentItem() == 0;
    }

    /**
     * Switches the visible terminal toolbar to its text input, or back to the extra keys if the
     * text input is selected. Does nothing while the toolbar is hidden.
     */
    public void toggleTerminalToolbarTextInput() {
        final ViewPager terminalToolbarViewPager = getTerminalToolbarViewPager();
        if (terminalToolbarViewPager == null || terminalToolbarViewPager.getVisibility() != View.VISIBLE) return;
        terminalToolbarViewPager.setCurrentItem(isTerminalToolbarTextInputViewSelected() ? 0 : 1, true);
    }

    public boolean isTerminalToolbarTextInputViewSelected() {
        return getTerminalToolbarViewPager().getCurrentItem() == 1;
    }


    public void termuxSessionListNotifyUpdated() {
        updateSidebarLocks();
        updateSidebars();
        notifySessionAdapters();
    }

    public void onTerminalSessionTitleChanged() {
        leftSidebar.updateSessionTitle();
        rightSidebar.updateSessionTitle();
        notifySessionAdapters();
    }

    private void notifySessionAdapters() {
        if (leftSidebar.adapter != null) leftSidebar.adapter.notifyDataSetChanged();
        if (rightSidebar.adapter != null) rightSidebar.adapter.notifyDataSetChanged();
    }

    public boolean isVisible() {
        return mIsVisible;
    }

    public boolean isOnResumeAfterOnCreate() {
        return mIsOnResumeAfterOnCreate;
    }

    public boolean isActivityRecreated() {
        return mIsActivityRecreated;
    }



    public TermuxService getTermuxService() {
        return mTermuxService;
    }

    public TerminalView getTerminalView() {
        return mTerminalView;
    }

    public TermuxTerminalViewClient getTermuxTerminalViewClient() {
        return mTermuxTerminalViewClient;
    }

    public TermuxTerminalSessionActivityClient getTermuxTerminalSessionClient() {
        return mTermuxTerminalSessionActivityClient;
    }

    @Nullable
    public TerminalSession getCurrentSession() {
        if (mTerminalView != null)
            return mTerminalView.getCurrentSession();
        else
            return null;
    }

    public TermuxAppSharedPreferences getPreferences() {
        return mPreferences;
    }

    public TermuxAppSharedProperties getProperties() {
        return mProperties;
    }




    /** Whether a settings reload waits for the activity to be shown again, for tests. */
    static boolean isPropertiesReloadPending() {
        return pendingPropertiesReload;
    }

    public static void onPropertiesEditedFromSettings(Context context) {
        // Settings can stop the terminal activity, which temporarily unregisters its receiver.
        pendingPropertiesReload = true;
        Intent intent = new Intent(TERMUX_ACTIVITY.ACTION_RELOAD_STYLE);
        intent.setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }

    public static void updateTermuxActivityStyling(Context context, boolean recreateActivity) {
        // Make sure that terminal styling is always applied.
        Intent stylingIntent = new Intent(TERMUX_ACTIVITY.ACTION_RELOAD_STYLE);
        stylingIntent.putExtra(TERMUX_ACTIVITY.EXTRA_RECREATE_ACTIVITY, recreateActivity);
        context.sendBroadcast(stylingIntent);
    }

    private void registerTermuxActivityBroadcastReceiver() {
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_NOTIFY_APP_CRASH);
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_RELOAD_STYLE);
        intentFilter.addAction(TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS);

        registerReceiver(mTermuxActivityBroadcastReceiver, intentFilter);
    }

    private void unregisterTermuxActivityBroadcastReceiver() {
        unregisterReceiver(mTermuxActivityBroadcastReceiver);
    }

    private void fixTermuxActivityBroadcastReceiverIntent(Intent intent) {
        if (intent == null) return;

        String extraReloadStyle = intent.getStringExtra(TERMUX_ACTIVITY.EXTRA_RELOAD_STYLE);
        if ("storage".equals(extraReloadStyle)) {
            intent.removeExtra(TERMUX_ACTIVITY.EXTRA_RELOAD_STYLE);
            intent.setAction(TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS);
        }
    }

    class TermuxActivityBroadcastReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;

            // Apply a reload that arrives in the background when the activity is shown again.
            if (!mIsVisible && TERMUX_ACTIVITY.ACTION_RELOAD_STYLE.equals(intent.getAction()))
                pendingPropertiesReload = true;

            if (mIsVisible) {
                fixTermuxActivityBroadcastReceiverIntent(intent);

                switch (intent.getAction()) {
                    case TERMUX_ACTIVITY.ACTION_NOTIFY_APP_CRASH:
                        Logger.logDebug(LOG_TAG, "Received intent to notify app crash");
                        TermuxCrashUtils.notifyAppCrashFromCrashLogFile(context, LOG_TAG);
                        return;
                    case TERMUX_ACTIVITY.ACTION_RELOAD_STYLE:
                        Logger.logDebug(LOG_TAG, "Received intent to reload styling");
                        reloadActivityStyling(intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_RECREATE_ACTIVITY, true));
                        return;
                    case TERMUX_ACTIVITY.ACTION_REQUEST_PERMISSIONS:
                        Logger.logDebug(LOG_TAG, "Received intent to request storage permissions");
                        requestStoragePermission(false);
                        return;
                    default:
                }
            }
        }
    }

    private void reloadActivityStyling(boolean recreateActivity) {
        if (mProperties != null) {
            reloadProperties();

            if (mExtraKeysView != null) {
                mExtraKeysView.setButtonTextAllCaps(mProperties.shouldExtraKeysTextBeAllCaps());
                mExtraKeysView.setAppearance(mProperties.getExtraKeysTheme(), mProperties.getExtraKeysRowBackgroundColor(),
                    mProperties.getExtraKeysButtonActiveTextColor(),
                    mProperties.getExtraKeysButtonActiveBackgroundColor(),
                    mProperties.getExtraKeysButtonCornerRadius());
                mExtraKeysView.setKeyAnimation(mProperties.getExtraKeysAnimation());
                mExtraKeysView.setKeyWeightPercent(mProperties.getExtraKeysKeyWeight());
                mExtraKeysView.setKeyTypeface(TerminalAppearance.loadExtraKeysFont(
                    this, mProperties.getExtraKeysFont(), mProperties.getExtraKeysFontWeight()));
                mExtraKeysView.reload(mTermuxTerminalExtraKeys.getExtraKeysInfo(), mTerminalToolbarDefaultHeight);
            }

            // Update NightMode.APP_NIGHT_MODE
            TermuxThemeUtils.setAppNightMode(mProperties.getNightMode());
        }

        setMargins();
        setTerminalToolbarHeight();
        applyTerminalToolbarVisibility();
        // extra-keys.hide-after may have changed: start its timer over.
        onExtraKeysActivity();

        FileReceiverActivity.updateFileReceiverActivityComponentsState(this);
        termuxSessionListNotifyUpdated();

        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.onReloadActivityStyling();
        // After the terminal has its font: the panels use it too
        toldNoChatPage = false;
        if (chatOverlay != null) prepareChatOverlay();

        if (mTermuxTerminalViewClient != null)
            mTermuxTerminalViewClient.onReloadActivityStyling();

        // To change the activity and drawer theme, activity needs to be recreated.
        // It will destroy the activity, including all stored variables and views, and onCreate()
        // will be called again. Extra keys input text, terminal sessions and transcripts will be preserved.
        if (recreateActivity) {
            Logger.logDebug(LOG_TAG, "Recreating activity");
            TermuxActivity.this.recreate();
        }
    }



    public static void startTermuxActivity(@NonNull final Context context) {
        ActivityUtils.startActivity(context, newInstance(context));
    }

    public static Intent newInstance(@NonNull final Context context) {
        Intent intent = new Intent(context, TermuxActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

}
