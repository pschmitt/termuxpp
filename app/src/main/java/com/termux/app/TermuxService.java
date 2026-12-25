package com.termux.app;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.crash.CrashReporting;
import com.termux.app.event.SystemEventReceiver;
import com.termux.app.nativecli.NativeCliInstaller;
import com.termux.app.nativecli.NativeCliUpdater;
import com.termux.app.terminal.TermuxTerminalSessionActivityClient;
import com.termux.app.terminal.TermuxTerminalSessionServiceClient;
import com.termux.app.terminal.GestureCommandLaunch;
import com.termux.app.terminal.SessionReorder;
import dev.pschmitt.termux.shared.termux.extrakeys.TerminalKeySequence;
import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;
import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;
import dev.pschmitt.termux.shared.termux.plugins.TermuxPluginUtils;
import dev.pschmitt.termux.shared.data.IntentUtils;
import dev.pschmitt.termux.shared.net.uri.UriUtils;
import dev.pschmitt.termux.shared.errors.Errno;
import dev.pschmitt.termux.shared.shell.ShellUtils;
import dev.pschmitt.termux.shared.shell.command.runner.app.AppShell;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.shell.command.environment.TermuxShellEnvironment;
import dev.pschmitt.termux.shared.termux.shell.TermuxShellUtils;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_ACTIVITY;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import dev.pschmitt.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import dev.pschmitt.termux.shared.termux.shell.TermuxShellManager;
import dev.pschmitt.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import dev.pschmitt.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.notification.NotificationUtils;
import dev.pschmitt.termux.shared.android.PermissionUtils;
import dev.pschmitt.termux.shared.data.DataUtils;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand.Runner;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand.ShellCreateMode;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalNotification;
import com.termux.app.chat.ChatClient;
import com.termux.app.chat.ChatHostProbe;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import com.termux.app.chat.ChatModels;
import com.termux.app.chat.ChatOutbox;
import com.termux.app.chat.ChatSessionHub;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A service holding a list of {@link TermuxSession} in {@link TermuxShellManager#mTermuxSessions} and background {@link AppShell}
 * in {@link TermuxShellManager#mTermuxTasks}, showing a foreground notification while running so that it is not terminated.
 * The user interacts with the session through {@link TermuxActivity}, but this service may outlive
 * the activity when the user or the system disposes of the activity. In that case the user may
 * restart {@link TermuxActivity} later to yet again access the sessions.
 * <p/>
 * In order to keep both terminal sessions and spawned processes (who may outlive the terminal sessions) alive as long
 * as wanted by the user this service is a foreground service, {@link Service#startForeground(int, Notification)}.
 * <p/>
 * Optionally may hold a wake and a wifi lock, in which case that is shown in the notification - see
 * {@link #buildNotification()}.
 */
public final class TermuxService extends Service implements AppShell.AppShellClient, TermuxSession.TermuxSessionClient {

    /** This service is only bound from inside the same process and never uses IPC. */
    class LocalBinder extends Binder {
        public final TermuxService service = TermuxService.this;
    }

    private final IBinder mBinder = new LocalBinder();

    private final Handler mHandler = new Handler();

    @Nullable private NetworkStatePublisher networkStatePublisher;
    @Nullable private PermissionStatePublisher permissionStatePublisher;


    /** The full implementation of the {@link TerminalSessionClient} interface to be used by {@link TerminalSession}
     * that holds activity references for activity related functions.
     * Note that the service may often outlive the activity, so need to clear this reference.
     */
    private TermuxTerminalSessionActivityClient mTermuxTerminalSessionActivityClient;
    private final TmuxWindows tmuxWindows = new TmuxWindows(mHandler, () -> {
        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.termuxSessionListNotifyUpdated();
    });
    static final String AGENT_NOTIFICATION_CHANNEL_ID = "termuxpp_agent_notification_channel";
    private final TerminalNotifications terminalNotifications = new TerminalNotifications(this,
        new TerminalNotifications.Host() {
            @Override
            public TerminalSession session(String handle) {
                return handle == null ? null : getTerminalSessionForHandle(handle);
            }

            @Override
            public boolean isOnScreen(@NonNull TerminalSession session) {
                return mTermuxTerminalSessionActivityClient != null
                    && mTermuxTerminalSessionActivityClient.isOnScreen(session);
            }
        });
    private static final int AGENT_NOTIFICATION_ID = 1341;
    @Nullable private AgentLiveNotification agentLiveNotification;
    private final AgentNotifications agentNotifications = new AgentNotifications(new AgentNotifications.Poster() {
        @Override
        public void post(String terminal, JSONObject window, String state) {
            postAgentNotification(terminal, window, state);
        }

        @Override
        public void cancel(String terminal, String windowId) {
            NotificationManager manager = NotificationUtils.getNotificationManager(TermuxService.this);
            if (manager != null) manager.cancel(agentNotificationTag(terminal, windowId), AGENT_NOTIFICATION_ID);
        }
    });

    /** What alerted, shared by the Live Update and the daemon's notifications. */
    private final AgentAlerts agentAlerts = new AgentAlerts();
    private static final String CHAT_HUB_OWNER = "service";
    private boolean chatHubStarted;
    /** Agent notifications from the daemons' event streams; a window they cover is not notified from reports. */
    private final DaemonAgentNotifications daemonNotifications = new DaemonAgentNotifications(
        new DaemonAgentNotifications.Poster() {
            @Override
            public void post(String endpoint, ChatModels.Session session, String state, boolean alert) {
                postDaemonAgentNotification(endpoint, session, state, alert);
            }

            @Override
            public void cancel(String endpoint, String paneId) {
                String tag = daemonNotificationTag(endpoint, paneId);
                if (AgentNotificationActionReceiver.isTimingOut(tag)) return;
                NotificationManager manager = NotificationUtils.getNotificationManager(TermuxService.this);
                if (manager != null) manager.cancel(tag, AGENT_NOTIFICATION_ID);
            }
        }, agentAlerts);
    private final ChatSessionHub.Listener chatHubListener = new ChatSessionHub.Listener() {
        @Override
        public void onSessionsChanged() {
            refreshDaemonNotifications();
            updateChatSizeKeeper();
        }
    };

    /** The basic implementation of the {@link TerminalSessionClient} interface to be used by {@link TerminalSession}
     * that does not hold activity references and only a service reference.
     */
    private final TermuxTerminalSessionServiceClient mTermuxTerminalSessionServiceClient = new TermuxTerminalSessionServiceClient(this);

    /**
     * Termux app shared properties manager, loaded from termux.properties
     */
    private TermuxAppSharedProperties mProperties;

    /**
     * Termux app shell manager
     */
    private TermuxShellManager mShellManager;

    /** The wake lock, and with wake-lock-wifi the Wi-Fi lock, are acquired and released together. */
    private PowerManager.WakeLock mWakeLock;
    private WifiManager.WifiLock mWifiLock;
    /** When the wake lock was acquired (wall clock, for the notification's timer). */
    private long mWakeLockSince;
    /** Releases the wake lock after wake-lock-timeout minutes. */
    private final Runnable mWakeLockTimeout = () -> {
        Logger.logInfo(LOG_TAG, "Releasing the wake lock after wake-lock-timeout");
        actionReleaseWakeLock(true);
    };

    /** If the user has executed the {@link TERMUX_SERVICE#ACTION_STOP_SERVICE} intent. */
    boolean mWantsToStop = false;

    private SessionCommandServer sessionCommandServer;
    private int sessionCommandServerAttempts;
    private final Runnable retrySessionCommandServer = this::startSessionCommandServer;
    private boolean legacySessionCliRemoved;
    private final Set<String> closingSessions = new HashSet<>();
    /** The background shortcuts that run, by task: their end is reported with a toast. */
    private final java.util.Map<AppShell, String> backgroundShortcuts = new java.util.HashMap<>();

    private static final String LOG_TAG = "TermuxService";
    private static final int SESSION_COMMAND_SERVER_MAX_ATTEMPTS = 10;
    private static final long SESSION_COMMAND_SERVER_RETRY_DELAY_MS = 1000;
    private static final long SESSION_COMMAND_SERVER_SLOW_RETRY_DELAY_MS = 10_000;

    @Override
    public void onCreate() {
        Logger.logVerbose(LOG_TAG, "onCreate");

        // Get Termux app SharedProperties without loading from disk since TermuxApplication handles
        // load and TermuxActivity handles reloads
        mProperties = TermuxAppSharedProperties.getProperties();

        mShellManager = TermuxShellManager.getShellManager();

        runStartForeground();
        startSessionCommandServer();
        removeLegacySessionCli();
        NativeCliUpdater.installAsync(this);

        SystemEventReceiver.registerPackageUpdateEvents(this);

        // Lets the guest supervisor follow Wi-Fi for services.<name>.allowedSsids.
        networkStatePublisher = new NetworkStatePublisher(this);
        networkStatePublisher.start();
        // Lets termuxpp-setup-permissions report the grants without Shizuku.
        permissionStatePublisher = new PermissionStatePublisher(this);
        permissionStatePublisher.start();
        NixppRuntimeRecovery.startWatchdog(this);
        ChatSessionHub.get().addListener(chatHubListener);
        ChatOutbox.start(this);
        refreshDaemonNotifications();

        mBackgroundSaver = createBackgroundSaver();
        mConnectionWatchdog = createConnectionWatchdog();
        registerNetworkWatch();
        // Hosts that a previous run left suspended; the activity that binds next reports itself visible.
        mBackgroundSaver.recoverPersisted();
        mBackgroundSaver.onHidden();
    }

    private final BackgroundSessions mBackgroundSessions = new BackgroundSessions();
    private BackgroundSaver mBackgroundSaver;
    private BackgroundSaver.Store mBackgroundStore;
    private ConnectionWatchdog mConnectionWatchdog;
    @Nullable private android.net.ConnectivityManager.NetworkCallback mNetworkWatch;

    private static final String BACKGROUND_PREFS = "background_saver";
    private static final String BACKGROUND_PREF_SUSPENDED = "suspended_hosts";

    @NonNull
    private BackgroundSaver createBackgroundSaver() {
        android.content.SharedPreferences prefs = getSharedPreferences(BACKGROUND_PREFS, MODE_PRIVATE);
        BackgroundSaver.Scheduler scheduler = new BackgroundSaver.Scheduler() {
            @Override
            public void postDelayed(@NonNull Runnable runnable, long delayMs) {
                mHandler.postDelayed(runnable, delayMs);
            }

            @Override
            public void cancel(@NonNull Runnable runnable) {
                mHandler.removeCallbacks(runnable);
            }
        };
        BackgroundSaver.Sessions sessions = new BackgroundSaver.Sessions() {
            @Override
            public void setOutputPaused(boolean paused) {
                mBackgroundSessions.setOutputPaused(paused);
            }

            @NonNull
            @Override
            public List<String> hosts() {
                return mBackgroundSessions.hosts();
            }
        };
        BackgroundSaver.Daemon daemon = new BackgroundSaver.Daemon() {
            @Override
            public void suspend(@NonNull String host, @NonNull BackgroundSaver.SuspendReply reply) {
                hostClient(host).suspendClients(new ChatClient.Callback<List<String>>() {
                    @Override
                    public void onSuccess(List<String> ttys) {
                        reply.onSuspended(ttys.size());
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        reply.onFailed();
                    }

                    @Override
                    public void onNotFound(@NonNull String body, @NonNull String message) {
                        reply.onUnsupported();
                    }
                });
            }

            @Override
            public void resume(@NonNull String host, @NonNull Runnable done) {
                hostClient(host).resumeClients(new ChatClient.Callback<List<String>>() {
                    @Override
                    public void onSuccess(List<String> ttys) {
                        done.run();
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        done.run();
                    }
                });
            }
        };
        BackgroundSaver.Store store = mBackgroundStore = new BackgroundSaver.Store() {
            @NonNull
            @Override
            public java.util.Set<String> load() {
                return new java.util.LinkedHashSet<>(prefs.getStringSet(BACKGROUND_PREF_SUSPENDED,
                    java.util.Collections.emptySet()));
            }

            @Override
            public void save(@NonNull java.util.Set<String> hosts) {
                prefs.edit().putStringSet(BACKGROUND_PREF_SUSPENDED, hosts).apply();
            }
        };
        return new BackgroundSaver(scheduler, sessions, daemon, store,
            () -> mProperties != null ? mProperties.getBackgroundPauseOutputAfterSeconds()
                : TermuxPropertyConstants.DEFAULT_IVALUE_BACKGROUND_PAUSE_OUTPUT_AFTER,
            () -> mProperties != null ? mProperties.getBackgroundSuspendTmuxAfterSeconds()
                : TermuxPropertyConstants.DEFAULT_IVALUE_BACKGROUND_SUSPEND_TMUX_AFTER);
    }

    /**
     * The watchdog for the ssh connections of the ssh::tmux sessions: probes a host's forwarded daemon socket and
     * ends its ssh when nothing answers (see {@link ConnectionWatchdog}).
     */
    @NonNull
    private ConnectionWatchdog createConnectionWatchdog() {
        BackgroundSaver.Scheduler scheduler = new BackgroundSaver.Scheduler() {
            @Override
            public void postDelayed(@NonNull Runnable runnable, long delayMs) {
                mHandler.postDelayed(runnable, delayMs);
            }

            @Override
            public void cancel(@NonNull Runnable runnable) {
                mHandler.removeCallbacks(runnable);
            }
        };
        BackgroundSaver.Sessions sessions = new BackgroundSaver.Sessions() {
            @Override
            public void setOutputPaused(boolean paused) { }

            @NonNull
            @Override
            public List<String> hosts() {
                return mBackgroundSessions.hosts();
            }
        };
        ConnectionWatchdog.Prober prober = (host, alive) -> {
            // A suspended host is probed with the resume call that the app makes for it anyway
            boolean resume = mBackgroundStore != null && mBackgroundStore.load().contains(host);
            hostClient(host).setReadTimeoutMs(ConnectionWatchdog.PROBE_TIMEOUT_MS)
                .probe(resume, new ChatClient.Callback<Boolean>() {
                    @Override
                    public void onSuccess(Boolean result) {
                        alive.accept(result);
                    }

                    @Override
                    public void onError(@NonNull String message) {
                        alive.accept(true);
                    }
                });
        };
        ConnectionWatchdog.Killer killer = new ConnectionWatchdog.Killer() {
            @Override
            public void killSsh(@NonNull String host) {
                endSsh(host);
            }

            @Override
            public void reconnect(@NonNull String host) {
                reconnectIfGivenUp(host);
            }
        };
        android.net.ConnectivityManager connectivity =
            (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        return new ConnectionWatchdog(scheduler, sessions, prober, killer,
            message -> Logger.logInfo(LOG_TAG, message),
            () -> android.os.Build.VERSION.SDK_INT < 23 || connectivity == null
                || connectivity.getActiveNetwork() != null);
    }

    /** Ends the ssh of {@code host}'s sessions, so that their retry loop connects again. */
    private void endSsh(@NonNull String host) {
        Map<Integer, String> shells = mBackgroundSessions.shells(host);
        // The retry loop must get rid of its messages, also with the app in the background
        mBackgroundSessions.setReading(host, true);
        mHandler.postDelayed(() -> mBackgroundSessions.setReading(host, false), ConnectionWatchdog.RECONNECT_MS);
        new Thread(() -> {
            java.util.Collection<Integer> ended = SshProcesses.terminateSsh(shells, hostSocket(host));
            if (ended.isEmpty()) Logger.logWarn(LOG_TAG, "Found no ssh in the sessions of " + host);
            else Logger.logInfo(LOG_TAG, "Ended ssh " + ended + " of the sessions of " + host);
        }, "termuxpp-ssh-watchdog").start();
    }

    /**
     * Connects {@code host} again when its {@code ssh::tmux} gave up, which it does after half a minute without a
     * network. The Chat View does that as well, but only while it is open.
     */
    private void reconnectIfGivenUp(@NonNull String host) {
        Map<Integer, String> shells = mBackgroundSessions.shells(host);
        java.io.File socket = hostSocket(host);
        new Thread(() -> {
            if (!SshProcesses.commandsFailed(shells)) return;
            ChatHostProbe.Result probe = ChatHostProbe.probe(socket, ConnectionWatchdog.PROBE_TIMEOUT_MS);
            if (probe != ChatHostProbe.Result.REFUSED && probe != ChatHostProbe.Result.NO_FILE) return;
            mHandler.post(() -> {
                // Meanwhile replaced, closed, or connected by the Chat View
                if (!mBackgroundSessions.shells(host).equals(shells)) return;
                if (probe == ChatHostProbe.Result.REFUSED && !socket.delete())
                    Logger.logDebug(LOG_TAG, "Could not remove stale chat socket " + socket);
                if (!mBackgroundSessions.startAgain(host)) return;
                Logger.logInfo(LOG_TAG, "The session of " + host + " had given up, connecting again");
                mBackgroundSessions.setReading(host, true);
                mHandler.postDelayed(() -> mBackgroundSessions.setReading(host, false), ConnectionWatchdog.RECONNECT_MS);
            });
        }, "termuxpp-ssh-reconnect").start();
    }

    /** Tells the watchdog when the default network changes: a new network or none (not every capability change). */
    private void registerNetworkWatch() {
        android.net.ConnectivityManager connectivity =
            (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivity == null) return;
        mNetworkWatch = new android.net.ConnectivityManager.NetworkCallback() {
            private android.net.Network current;

            @Override
            public void onAvailable(@NonNull android.net.Network network) {
                if (network.equals(current)) return;
                current = network;
                mHandler.post(() -> mConnectionWatchdog.onNetworkChanged());
            }

            @Override
            public void onLost(@NonNull android.net.Network network) {
                if (network.equals(current)) current = null;
                mHandler.post(() -> mConnectionWatchdog.onNetworkChanged());
            }
        };
        try {
            if (android.os.Build.VERSION.SDK_INT >= 24) connectivity.registerDefaultNetworkCallback(mNetworkWatch);
            else connectivity.registerNetworkCallback(new android.net.NetworkRequest.Builder()
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), mNetworkWatch);
        } catch (RuntimeException e) {
            Logger.logWarn(LOG_TAG, "Cannot follow network changes: " + e.getMessage());
            mNetworkWatch = null;
        }
    }

    /** Keeps the terminal behind the Chat View from sizing the tmux windows of other terminals. */
    private final ChatSizeKeeper mChatSizeKeeper = new ChatSizeKeeper(new BackgroundSaver.Scheduler() {
        @Override
        public void postDelayed(@NonNull Runnable runnable, long delayMs) {
            mHandler.postDelayed(runnable, delayMs);
        }

        @Override
        public void cancel(@NonNull Runnable runnable) {
            mHandler.removeCallbacks(runnable);
        }
    }, (endpoint, ignore, reply) -> new ChatClient(endpoint, null).setIgnoreClientSize(ignore,
        new ChatClient.Callback<List<String>>() {
            @Override
            public void onSuccess(List<String> ttys) {
                reply.onDone(ttys.size());
            }

            @Override
            public void onError(@NonNull String message) {
                reply.onDone(-1);
            }
        }));

    /** The Chat View covers the terminal, or the terminal is shown again. */
    public void onChatViewVisibilityChanged(boolean visible) {
        updateChatSizeKeeper();
        mChatSizeKeeper.onChatVisible(visible);
    }

    private void updateChatSizeKeeper() {
        ChatSessionHub hub = ChatSessionHub.get();
        List<String> live = new ArrayList<>();
        for (String endpoint : hub.endpoints()) if (hub.isLive(endpoint)) live.add(endpoint);
        mChatSizeKeeper.onLiveEndpoints(live);
    }

    /** The client of {@code host}'s daemon, over the socket the phone's ssh forwards. */
    @NonNull
    private static ChatClient hostClient(@NonNull String host) {
        return new ChatClient("unix://" + hostSocket(host).getAbsolutePath(), null);
    }

    @NonNull
    private static java.io.File hostSocket(@NonNull String host) {
        return new java.io.File(TermuxConstants.TERMUX_TMP_PREFIX_DIR_PATH, "tpp-chatd-" + host + ".sock");
    }

    /**
     * The app's activity became visible or stopped being visible: starts or cancels the background battery saving
     * (see {@link BackgroundSaver}).
     */
    public void onAppVisibilityChanged(boolean visible) {
        if (mBackgroundSaver == null) return;
        if (visible) {
            mBackgroundSaver.onVisible();
            if (mConnectionWatchdog != null) mConnectionWatchdog.onVisible();
        } else mBackgroundSaver.onHidden();
    }

    /**
     * Listen for {@code tpp}. The name may still be taken briefly, by the listener of a service instance that
     * this process just destroyed: retry every second, then every ten seconds for as long as the service
     * runs, since without the listener every {@code tpp} command fails.
     */
    private void startSessionCommandServer() {
        sessionCommandServerAttempts++;
        try {
            sessionCommandServer = new SessionCommandServer(this);
            if (sessionCommandServerAttempts > 1)
                Logger.logInfo(LOG_TAG, "Session command listener started after " + sessionCommandServerAttempts + " attempts");
            sessionCommandServerAttempts = 0;
        } catch (IOException e) {
            if (sessionCommandServerAttempts == SESSION_COMMAND_SERVER_MAX_ATTEMPTS)
                Logger.logWarn(LOG_TAG, "Could not start the session command listener, still trying: " + e.getMessage());
            mHandler.postDelayed(retrySessionCommandServer, sessionCommandServerAttempts < SESSION_COMMAND_SERVER_MAX_ATTEMPTS
                ? SESSION_COMMAND_SERVER_RETRY_DELAY_MS : SESSION_COMMAND_SERVER_SLOW_RETRY_DELAY_MS);
        }
    }

    /** Republish the permission state, e.g. after returning from a permission prompt. */
    public void refreshPermissionState() {
        if (permissionStatePublisher != null) permissionStatePublisher.refreshSoon();
    }

    @SuppressLint("Wakelock")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Logger.logDebug(LOG_TAG, "onStartCommand");

        // Run again in case service is already started and onCreate() is not called
        runStartForeground();

        String action = null;
        if (intent != null) {
            Logger.logVerboseExtended(LOG_TAG, "Intent Received:\n" + IntentUtils.getIntentString(intent));
            action = intent.getAction();
        }

        if (action != null) {
            switch (action) {
                case TERMUX_SERVICE.ACTION_STOP_SERVICE:
                    Logger.logDebug(LOG_TAG, "ACTION_STOP_SERVICE intent received");
                    actionStopService();
                    break;
                case TERMUX_SERVICE.ACTION_KILL:
                    Logger.logInfo(LOG_TAG, "ACTION_KILL intent received");
                    actionKill(intent);
                    break;
                case TERMUX_SERVICE.ACTION_WAKE_LOCK:
                    Logger.logDebug(LOG_TAG, "ACTION_WAKE_LOCK intent received");
                    actionAcquireWakeLock();
                    break;
                case TERMUX_SERVICE.ACTION_WAKE_UNLOCK:
                    Logger.logDebug(LOG_TAG, "ACTION_WAKE_UNLOCK intent received");
                    actionReleaseWakeLock(true);
                    break;
                case TERMUX_SERVICE.ACTION_SERVICE_EXECUTE:
                    Logger.logDebug(LOG_TAG, "ACTION_SERVICE_EXECUTE intent received");
                    actionServiceExecute(intent);
                    break;
                case TerminalNotifications.ACTION_BUTTON:
                case TerminalNotifications.ACTION_ACTIVATE:
                case TerminalNotifications.ACTION_DELETED:
                    terminalNotifications.onServiceIntent(intent);
                    break;
                default:
                    Logger.logError(LOG_TAG, "Invalid action: \"" + action + "\"");
                    break;
            }
        }

        // If this service really do get killed, there is no point restarting it automatically - let the user do on next
        // start of {@link Term):
        return Service.START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        Logger.logVerbose(LOG_TAG, "onDestroy");

        if (networkStatePublisher != null) {
            networkStatePublisher.stop();
            networkStatePublisher = null;
        }
        if (permissionStatePublisher != null) {
            permissionStatePublisher.stop();
            permissionStatePublisher = null;
        }
        if (agentLiveNotification != null) {
            agentLiveNotification.cancel();
            agentLiveNotification = null;
        }
        if (mNetworkWatch != null) {
            try {
                ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                    .unregisterNetworkCallback(mNetworkWatch);
            } catch (RuntimeException ignored) { }
            mNetworkWatch = null;
        }
        ChatSessionHub.get().removeListener(chatHubListener);
        if (chatHubStarted) ChatSessionHub.get().stop(CHAT_HUB_OWNER);
        chatHubStarted = false;
        for (String endpoint : daemonNotifications.endpoints()) daemonNotifications.forget(endpoint);
        NixppRuntimeRecovery.stopWatchdog();

        mHandler.removeCallbacks(retrySessionCommandServer);
        if (sessionCommandServer != null) {
            try {
                sessionCommandServer.close();
            } catch (IOException e) {
                Logger.logWarn(LOG_TAG, "Could not close the session command listener: " + e.getMessage());
            }
        }

        TermuxShellUtils.clearTermuxTMPDIR(true);

        actionReleaseWakeLock(false);
        if (!mWantsToStop)
            killAllTermuxExecutionCommands();

        TermuxShellManager.onAppExit(this);

        SystemEventReceiver.unregisterPackageUpdateEvents(this);

        runStopForeground();
    }

    @Override
    public IBinder onBind(Intent intent) {
        Logger.logVerbose(LOG_TAG, "onBind");
        return mBinder;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Logger.logVerbose(LOG_TAG, "onUnbind");

        // Since we cannot rely on {@link TermuxActivity.onDestroy()} to always complete,
        // we unset clients here as well if it failed, so that we do not leave service and session
        // clients with references to the activity.
        if (mTermuxTerminalSessionActivityClient != null)
            unsetTermuxTerminalSessionClient();
        return false;
    }

    /** Make service run in foreground mode. */
    private void runStartForeground() {
        setupNotificationChannel();
        startForeground(TermuxConstants.TERMUX_APP_NOTIFICATION_ID, buildNotification());
    }

    /** Make service leave foreground mode. */
    private void runStopForeground() {
        stopForeground(true);
    }

    /** Request to stop service. */
    private void requestStopService() {
        Logger.logDebug(LOG_TAG, "Requesting to stop service");
        runStopForeground();
        stopSelf();
    }

    /** Stop all shells like the exit action, then kill the whole app process. */
    private void actionKill(Intent intent) {
        boolean restart = intent != null && intent.getBooleanExtra(TERMUX_SERVICE.EXTRA_KILL_RESTART, false);
        if (restart) scheduleRelaunch();
        actionStopService();
        TermuxShellUtils.clearTermuxTMPDIR(true);
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    /** Ask AlarmManager to relaunch the main activity shortly after the process has died. */
    private void scheduleRelaunch() {
        try {
            Intent launch = new Intent(this, TermuxActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 0, launch,
                android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            if (am != null) am.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 1500, pi);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to schedule relaunch after kill", e);
        }
    }

    /** Process action to stop service. */
    private void actionStopService() {
        mWantsToStop = true;
        killAllTermuxExecutionCommands();
        requestStopService();
    }

    /** Kill all TermuxSessions and TermuxTasks by sending SIGKILL to their processes.
     *
     * For TermuxSessions, all sessions will be killed, whether user manually exited Termux or if
     * onDestroy() was directly called because of unintended shutdown. The processing of results
     * will only be done if user manually exited termux or if the session was started by a plugin
     * which **expects** the result back via a pending intent.
     *
     * For TermuxTasks, only tasks that were started by a plugin which **expects** the result
     * back via a pending intent will be killed, whether user manually exited Termux or if
     * onDestroy() was directly called because of unintended shutdown. The processing of results
     * will always be done for the tasks that are killed. The remaining processes will keep on
     * running until the termux app process is killed by android, like by OOM, so we let them run
     * as long as they can.
     *
     * Some plugin execution commands may not have been processed and added to mTermuxSessions and
     * mTermuxTasks lists before the service is killed, so we maintain a separate
     * mPendingPluginExecutionCommands list for those, so that we can notify the pending intent
     * creators that execution was cancelled.
     *
     * Note that if user didn't manually exit Termux and if onDestroy() was directly called because
     * of unintended shutdown, like android deciding to kill the service, then there will be no
     * guarantee that onDestroy() will be allowed to finish and termux app process may be killed before
     * it has finished. This means that in those cases some results may not be sent back to their
     * creators for plugin commands but we still try to process whatever results can be processed
     * despite the unreliable behaviour of onDestroy().
     *
     * Note that if don't kill the processes started by plugins which **expect** the result back
     * and notify their creators that they have been killed, then they may get stuck waiting for
     * the results forever like in case of commands started by Termux:Tasker or RUN_COMMAND intent,
     * since once TermuxService has been killed, no result will be sent back. They may still get
     * stuck if termux app process gets killed, so for this case reasonable timeout values should
     * be used, like in Tasker for the Termux:Tasker actions.
     *
     * We make copies of each list since items are removed inside the loop.
     */
    private synchronized void killAllTermuxExecutionCommands() {
        boolean processResult;

        Logger.logDebug(LOG_TAG, "Killing TermuxSessions=" + mShellManager.mTermuxSessions.size() +
            ", TermuxTasks=" + mShellManager.mTermuxTasks.size() +
            ", PendingPluginExecutionCommands=" + mShellManager.mPendingPluginExecutionCommands.size());

        List<TermuxSession> termuxSessions = new ArrayList<>(mShellManager.mTermuxSessions);
        List<AppShell> termuxTasks = new ArrayList<>(mShellManager.mTermuxTasks);
        List<ExecutionCommand> pendingPluginExecutionCommands = new ArrayList<>(mShellManager.mPendingPluginExecutionCommands);

        for (int i = 0; i < termuxSessions.size(); i++) {
            ExecutionCommand executionCommand = termuxSessions.get(i).getExecutionCommand();
            processResult = mWantsToStop || executionCommand.isPluginExecutionCommandWithPendingResult();
            termuxSessions.get(i).killIfExecuting(this, processResult);
            if (!processResult)
                mShellManager.mTermuxSessions.remove(termuxSessions.get(i));
        }


        for (int i = 0; i < termuxTasks.size(); i++) {
            ExecutionCommand executionCommand = termuxTasks.get(i).getExecutionCommand();
            if (executionCommand.isPluginExecutionCommandWithPendingResult())
                termuxTasks.get(i).killIfExecuting(this, true);
            else
                mShellManager.mTermuxTasks.remove(termuxTasks.get(i));
        }

        for (int i = 0; i < pendingPluginExecutionCommands.size(); i++) {
            ExecutionCommand executionCommand = pendingPluginExecutionCommands.get(i);
            if (!executionCommand.shouldNotProcessResults() && executionCommand.isPluginExecutionCommandWithPendingResult()) {
                if (executionCommand.setStateFailed(Errno.ERRNO_CANCELLED.getCode(), this.getString(dev.pschmitt.termux.shared.R.string.error_execution_cancelled))) {
                    TermuxPluginUtils.processPluginExecutionCommandResult(this, LOG_TAG, executionCommand);
                }
            }
        }
    }



    /** Process action to acquire Power and Wi-Fi WakeLocks. */
    @SuppressLint({"WakelockTimeout", "BatteryLife"})
    private void actionAcquireWakeLock() {
        if (mWakeLock != null) {
            Logger.logDebug(LOG_TAG, "Ignoring acquiring WakeLocks since they are already held");
            return;
        }

        Logger.logDebug(LOG_TAG, "Acquiring WakeLocks");

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TermuxConstants.TERMUX_APP_NAME.toLowerCase() + ":service-wakelock");
        mWakeLock.acquire();
        mWakeLockSince = System.currentTimeMillis();

        // The high-performance Wi-Fi lock keeps the radio out of power save, which costs battery
        // for as long as it is held: only with wake-lock-wifi.
        if (mProperties != null && mProperties.shouldWakeLockHoldWifi()) {
            // http://tools.android.com/tech-docs/lint-in-studio-2-3#TOC-WifiManager-Leak
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            mWifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, TermuxConstants.TERMUX_APP_NAME.toLowerCase());
            mWifiLock.acquire();
        }

        int timeoutMinutes = mProperties == null ? 0 : mProperties.getWakeLockTimeoutMinutes();
        mHandler.removeCallbacks(mWakeLockTimeout);
        if (timeoutMinutes > 0) mHandler.postDelayed(mWakeLockTimeout, timeoutMinutes * 60_000L);

        if (!PermissionUtils.checkIfBatteryOptimizationsDisabled(this)) {
            PermissionUtils.requestDisableBatteryOptimizations(this);
        }

        updateNotification();

        Logger.logDebug(LOG_TAG, "WakeLocks acquired successfully");

    }

    /** Whether the wake lock is held, for the terminal menu. */
    public boolean isWakeLockHeld() {
        return mWakeLock != null;
    }

    /** Acquire or release the wake lock, like the notification's button. */
    public void toggleWakeLock() {
        if (mWakeLock == null) actionAcquireWakeLock();
        else actionReleaseWakeLock(true);
    }

    /** Process action to release Power and Wi-Fi WakeLocks. */
    private void actionReleaseWakeLock(boolean updateNotification) {
        if (mWakeLock == null && mWifiLock == null) {
            Logger.logDebug(LOG_TAG, "Ignoring releasing WakeLocks since none are already held");
            return;
        }

        Logger.logDebug(LOG_TAG, "Releasing WakeLocks");

        mHandler.removeCallbacks(mWakeLockTimeout);
        if (mWakeLock != null) {
            mWakeLock.release();
            mWakeLock = null;
        }

        if (mWifiLock != null) {
            mWifiLock.release();
            mWifiLock = null;
        }

        if (updateNotification)
            updateNotification();

        Logger.logDebug(LOG_TAG, "WakeLocks released successfully");
    }

    /** Process {@link TERMUX_SERVICE#ACTION_SERVICE_EXECUTE} intent to execute a shell command in
     * a foreground TermuxSession or in a background TermuxTask. */
    private void actionServiceExecute(Intent intent) {
        if (intent == null) {
            Logger.logError(LOG_TAG, "Ignoring null intent to actionServiceExecute");
            return;
        }

        ExecutionCommand executionCommand = new ExecutionCommand(TermuxShellManager.getNextShellId());

        executionCommand.executableUri = intent.getData();
        executionCommand.isPluginExecutionCommand = true;

        // If EXTRA_RUNNER is passed, use that, otherwise check EXTRA_BACKGROUND and default to Runner.TERMINAL_SESSION
        executionCommand.runner = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RUNNER,
            (intent.getBooleanExtra(TERMUX_SERVICE.EXTRA_BACKGROUND, false) ? Runner.APP_SHELL.getName() : Runner.TERMINAL_SESSION.getName()));
        if (Runner.runnerOf(executionCommand.runner) == null) {
            String errmsg = this.getString(R.string.error_termux_service_invalid_execution_command_runner, executionCommand.runner);
            executionCommand.setStateFailed(Errno.ERRNO_FAILED.getCode(), errmsg);
            TermuxPluginUtils.processPluginExecutionCommandError(this, LOG_TAG, executionCommand, false);
            return;
        }

        if (executionCommand.executableUri != null) {
            Logger.logVerbose(LOG_TAG, "uri: \"" + executionCommand.executableUri + "\", path: \"" + executionCommand.executableUri.getPath() + "\", fragment: \"" + executionCommand.executableUri.getFragment() + "\"");

            // Get full path including fragment (anything after last "#")
            executionCommand.executable = UriUtils.getUriFilePathWithFragment(executionCommand.executableUri);
            executionCommand.arguments = IntentUtils.getStringArrayExtraIfSet(intent, TERMUX_SERVICE.EXTRA_ARGUMENTS, null);
            if (Runner.APP_SHELL.equalsRunner(executionCommand.runner))
                executionCommand.stdin = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_STDIN, null);
            executionCommand.backgroundCustomLogLevel = IntentUtils.getIntegerExtraIfSet(intent, TERMUX_SERVICE.EXTRA_BACKGROUND_CUSTOM_LOG_LEVEL, null);
        }

        executionCommand.workingDirectory = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_WORKDIR, null);
        executionCommand.isFailsafe = intent.getBooleanExtra(TERMUX_ACTIVITY.EXTRA_FAILSAFE_SESSION, false);
        executionCommand.sessionAction = intent.getStringExtra(TERMUX_SERVICE.EXTRA_SESSION_ACTION);
        executionCommand.shellName = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_SHELL_NAME, null);
        executionCommand.shellCreateMode = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_SHELL_CREATE_MODE, null);
        executionCommand.commandLabel = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_COMMAND_LABEL, "Execution Intent Command");
        executionCommand.commandDescription = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_COMMAND_DESCRIPTION, null);
        executionCommand.commandHelp = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_COMMAND_HELP, null);
        executionCommand.pluginAPIHelp = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_PLUGIN_API_HELP, null);
        executionCommand.resultConfig.resultPendingIntent = intent.getParcelableExtra(TERMUX_SERVICE.EXTRA_PENDING_INTENT);
        executionCommand.resultConfig.resultDirectoryPath = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RESULT_DIRECTORY, null);
        if (executionCommand.resultConfig.resultDirectoryPath != null) {
            executionCommand.resultConfig.resultSingleFile = intent.getBooleanExtra(TERMUX_SERVICE.EXTRA_RESULT_SINGLE_FILE, false);
            executionCommand.resultConfig.resultFileBasename = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RESULT_FILE_BASENAME, null);
            executionCommand.resultConfig.resultFileOutputFormat = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RESULT_FILE_OUTPUT_FORMAT, null);
            executionCommand.resultConfig.resultFileErrorFormat = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RESULT_FILE_ERROR_FORMAT, null);
            executionCommand.resultConfig.resultFilesSuffix = IntentUtils.getStringExtraIfSet(intent, TERMUX_SERVICE.EXTRA_RESULT_FILES_SUFFIX, null);
        }

        if (executionCommand.shellCreateMode == null)
            executionCommand.shellCreateMode = ShellCreateMode.ALWAYS.getMode();

        // Add the execution command to pending plugin execution commands list
        mShellManager.mPendingPluginExecutionCommands.add(executionCommand);

        if (Runner.APP_SHELL.equalsRunner(executionCommand.runner))
            executeTermuxTaskCommand(executionCommand);
        else if (Runner.TERMINAL_SESSION.equalsRunner(executionCommand.runner))
            executeTermuxSessionCommand(executionCommand);
        else {
            String errmsg = getString(R.string.error_termux_service_unsupported_execution_command_runner, executionCommand.runner);
            executionCommand.setStateFailed(Errno.ERRNO_FAILED.getCode(), errmsg);
            TermuxPluginUtils.processPluginExecutionCommandError(this, LOG_TAG, executionCommand, false);
        }
    }





    /** Execute a shell command in background TermuxTask. */
    private void executeTermuxTaskCommand(ExecutionCommand executionCommand) {
        if (executionCommand == null) return;

        Logger.logDebug(LOG_TAG, "Executing background \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxTask command");

        // Transform executable path to shell/session name, e.g. "/bin/do-something.sh" => "do-something.sh".
        if (executionCommand.shellName == null && executionCommand.executable != null)
            executionCommand.shellName = ShellUtils.getExecutableBasename(executionCommand.executable);

        AppShell newTermuxTask = null;
        ShellCreateMode shellCreateMode = processShellCreateMode(executionCommand);
        if (shellCreateMode == null) return;
        if (ShellCreateMode.NO_SHELL_WITH_NAME.equals(shellCreateMode)) {
            newTermuxTask = getTermuxTaskForShellName(executionCommand.shellName);
            if (newTermuxTask != null)
                Logger.logVerbose(LOG_TAG, "Existing TermuxTask with \"" + executionCommand.shellName + "\" shell name found for shell create mode \"" + shellCreateMode.getMode() + "\"");
            else
                Logger.logVerbose(LOG_TAG, "No existing TermuxTask with \"" + executionCommand.shellName + "\" shell name found for shell create mode \"" + shellCreateMode.getMode() + "\"");
        }

        if (newTermuxTask == null)
            newTermuxTask = createTermuxTask(executionCommand);
    }

    /** Create a TermuxTask. */
    @Nullable
    public AppShell createTermuxTask(String executablePath, String[] arguments, String stdin, String workingDirectory) {
        return createTermuxTask(new ExecutionCommand(TermuxShellManager.getNextShellId(), executablePath,
            arguments, stdin, workingDirectory, Runner.APP_SHELL.getName(), false));
    }

    /** Create a TermuxTask. */
    @Nullable
    public synchronized AppShell createTermuxTask(ExecutionCommand executionCommand) {
        if (executionCommand == null) return null;

        Logger.logDebug(LOG_TAG, "Creating \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxTask");

        if (!Runner.APP_SHELL.equalsRunner(executionCommand.runner)) {
            Logger.logDebug(LOG_TAG, "Ignoring wrong runner \"" + executionCommand.runner + "\" command passed to createTermuxTask()");
            return null;
        }

        executionCommand.setShellCommandShellEnvironment = true;

        if (Logger.getLogLevel() >= Logger.LOG_LEVEL_VERBOSE)
            Logger.logVerboseExtended(LOG_TAG, executionCommand.toString());

        AppShell newTermuxTask = AppShell.execute(this, executionCommand, this,
            new TermuxShellEnvironment(), null,false);
        if (newTermuxTask == null) {
            Logger.logError(LOG_TAG, "Failed to execute new TermuxTask command for:\n" + executionCommand.getCommandIdAndLabelLogString());
            // If the execution command was started for a plugin, then process the error
            if (executionCommand.isPluginExecutionCommand)
                TermuxPluginUtils.processPluginExecutionCommandError(this, LOG_TAG, executionCommand, false);
            else {
                Logger.logError(LOG_TAG, "Set log level to debug or higher to see error in logs");
                Logger.logErrorPrivateExtended(LOG_TAG, executionCommand.toString());
            }
            return null;
        }

        mShellManager.mTermuxTasks.add(newTermuxTask);

        // Remove the execution command from the pending plugin execution commands list since it has
        // now been processed
        if (executionCommand.isPluginExecutionCommand)
            mShellManager.mPendingPluginExecutionCommands.remove(executionCommand);

        updateNotification();

        return newTermuxTask;
    }

    /** Callback received when a TermuxTask finishes. */
    @Override
    public void onAppShellExited(final AppShell termuxTask) {
        mHandler.post(() -> {
            if (termuxTask != null) {
                ExecutionCommand executionCommand = termuxTask.getExecutionCommand();

                Logger.logVerbose(LOG_TAG, "The onTermuxTaskExited() callback called for \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxTask command");

                // If the execution command was started for a plugin, then process the results
                if (executionCommand != null && executionCommand.isPluginExecutionCommand)
                    TermuxPluginUtils.processPluginExecutionCommandResult(this, LOG_TAG, executionCommand);

                String shortcut = backgroundShortcuts.remove(termuxTask);
                if (shortcut != null && executionCommand != null) {
                    Integer exitCode = executionCommand.resultData.exitCode;
                    if (exitCode != null && exitCode == 0)
                        Logger.showToast(this, getString(R.string.shortcut_task_done, shortcut), false);
                    else
                        Logger.showToast(this, getString(R.string.shortcut_task_failed, shortcut,
                            exitCode == null ? "?" : String.valueOf(exitCode)), true);
                }

                mShellManager.mTermuxTasks.remove(termuxTask);
            }

            updateNotification();
        });
    }





    /** Execute a shell command in a foreground {@link TermuxSession}. */
    private void executeTermuxSessionCommand(ExecutionCommand executionCommand) {
        if (executionCommand == null) return;

        Logger.logDebug(LOG_TAG, "Executing foreground \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxSession command");

        // Transform executable path to shell/session name, e.g. "/bin/do-something.sh" => "do-something.sh".
        if (executionCommand.shellName == null && executionCommand.executable != null)
            executionCommand.shellName = ShellUtils.getExecutableBasename(executionCommand.executable);

        TermuxSession newTermuxSession = null;
        ShellCreateMode shellCreateMode = processShellCreateMode(executionCommand);
        if (shellCreateMode == null) return;
        if (ShellCreateMode.NO_SHELL_WITH_NAME.equals(shellCreateMode)) {
            newTermuxSession = getTermuxSessionForShellName(executionCommand.shellName);
            if (newTermuxSession != null)
                Logger.logVerbose(LOG_TAG, "Existing TermuxSession with \"" + executionCommand.shellName + "\" shell name found for shell create mode \"" + shellCreateMode.getMode() + "\"");
            else
                Logger.logVerbose(LOG_TAG, "No existing TermuxSession with \"" + executionCommand.shellName + "\" shell name found for shell create mode \"" + shellCreateMode.getMode() + "\"");
        }

        if (newTermuxSession == null)
            newTermuxSession = createTermuxSession(executionCommand);
        if (newTermuxSession == null) return;

        handleSessionAction(DataUtils.getIntFromString(executionCommand.sessionAction,
            TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY),
            newTermuxSession.getTerminalSession());
    }

    /** Start user-configured gesture shell text in a new visible session without logging it. */
    public void executeGestureCommand(@Nullable String command, @NonNull GestureCommandContext context) {
        executeCommandInNewSession(command, context, "Gesture command", false, true);
    }

    /**
     * Run a shortcut ({@code ~/.config/termuxpp/shortcuts/NAME}): in a new session named after it, or, for a
     * background one, as a task without a session that reports its end with a toast.
     */
    public void executeShortcut(@NonNull Shortcuts.Shortcut shortcut) {
        executeShortcut(shortcut, shortcut.background, java.util.Collections.emptyList());
    }

    /** Run a shortcut in the background or in a session, whatever it asks for, with {@code arguments}. */
    public void executeShortcut(@NonNull Shortcuts.Shortcut shortcut, boolean background,
                                @NonNull List<String> arguments) {
        Shortcuts.makeExecutable(shortcut);
        String shellCommand = shortcut.launchCommand(arguments);
        if (!background) {
            executeCommandInNewSession(shellCommand, shortcut.context(), shortcut.displayName, true, shortcut.shellAfter);
            return;
        }
        mHandler.post(() -> {
            if (mWantsToStop) return;
            GestureCommandLaunch launch = GestureCommandLaunch.createBackground(shellCommand, shortcut.context(),
                TermuxNix.shouldEnterGuest(mProperties), TermuxNix.isProvisioned(), TermuxNix.NIXPP_PATH,
                TermuxConstants.TERMUX_PREFIX_DIR_PATH, mProperties.getNixUser());
            if (launch == null) {
                Logger.showToast(this, "The Nix environment is not provisioned", true);
                return;
            }
            ExecutionCommand command = new ExecutionCommand(TermuxShellManager.getNextShellId(), launch.executable,
                launch.arguments, null, null, Runner.APP_SHELL.getName(), false);
            command.shellName = shortcut.name;
            command.commandLabel = shortcut.displayName;
            command.redactArgumentsInLogs = true;
            AppShell task = createTermuxTask(command);
            if (task == null) {
                Logger.showToast(this, getString(R.string.shortcut_task_failed_to_start, shortcut.displayName), true);
                return;
            }
            backgroundShortcuts.put(task, shortcut.displayName);
            Logger.showToast(this, getString(R.string.shortcut_task_started, shortcut.displayName), false);
        });
    }

    /** Start {@code command} in a new visible session, in the shell of {@code context}, and switch to it. */
    private void executeCommandInNewSession(@Nullable String command, @NonNull GestureCommandContext context,
                                            @NonNull String name, boolean shortcut, boolean shellAfter) {
        if (command == null || command.trim().isEmpty() || mWantsToStop) return;
        mHandler.post(() -> {
            if (mWantsToStop) return;

            boolean nixIsProvisioned = TermuxNix.isProvisioned();
            boolean sessionStartsInNix = TermuxNix.shouldEnterGuest(mProperties);
            GestureCommandLaunch launch = shortcut
                ? GestureCommandLaunch.createShortcut(command, context, sessionStartsInNix, nixIsProvisioned,
                    TermuxNix.NIXPP_PATH, TermuxConstants.TERMUX_PREFIX_DIR_PATH, mProperties.getNixUser(), shellAfter)
                : GestureCommandLaunch.create(command, context, sessionStartsInNix, nixIsProvisioned,
                    TermuxNix.NIXPP_PATH, TermuxConstants.TERMUX_PREFIX_DIR_PATH, mProperties.getNixUser());
            if (launch == null) {
                if (context == GestureCommandContext.NIX && !nixIsProvisioned)
                    Logger.showToast(this, "The Nix environment is not provisioned", true);
                return;
            }

            ExecutionCommand executionCommand = new ExecutionCommand(TermuxShellManager.getNextShellId(),
                launch.executable, launch.arguments, null, null, Runner.TERMINAL_SESSION.getName(), false);
            executionCommand.shellName = name;
            executionCommand.commandLabel = name;
            executionCommand.redactArgumentsInLogs = true;
            executionCommand.shellCreateMode = ShellCreateMode.ALWAYS.getMode();
            executionCommand.sessionAction = String.valueOf(
                TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY);

            TermuxSession session = createTermuxSession(executionCommand);
            if (session != null)
                handleSessionAction(TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY,
                    session.getTerminalSession());
        });
    }

    /**
     * The first session of an app start with {@code sessions.startup-command}; a plain session when the command
     * cannot be launched (no Nix guest yet). Only this one session runs the command.
     */
    @Nullable
    public TermuxSession createStartupSession(@NonNull String command, @Nullable String workingDirectory) {
        return createStartupSession(command, workingDirectory, null);
    }

    /**
     * Like {@link #createStartupSession(String, String)}, named {@code sessionName}: used for the
     * bookmarked sessions of {@code sessions.bookmarks} and the Chat View's host connections.
     */
    @Nullable
    public TermuxSession createStartupSession(@NonNull String command, @Nullable String workingDirectory,
                                              @Nullable String sessionName) {
        GestureCommandLaunch launch = GestureCommandLaunch.createStartup(command, GestureCommandContext.SESSION,
            TermuxNix.shouldEnterGuest(mProperties), TermuxNix.isProvisioned(), TermuxNix.NIXPP_PATH,
            TermuxConstants.TERMUX_PREFIX_DIR_PATH, mProperties.getNixUser());
        if (launch == null) return createTermuxSession(null, null, null, workingDirectory, false, null);
        ExecutionCommand executionCommand = new ExecutionCommand(TermuxShellManager.getNextShellId(),
            launch.executable, launch.arguments, null, workingDirectory, Runner.TERMINAL_SESSION.getName(), false);
        executionCommand.commandLabel = "Startup command";
        executionCommand.redactArgumentsInLogs = true;
        executionCommand.shellName = sessionName;
        TermuxSession session = createTermuxSession(executionCommand);
        // A session that runs tmux over ssh may have its output paused in the background; others never
        if (session != null) {
            TerminalSession terminal = session.getTerminalSession();
            mBackgroundSessions.register(terminal.mHandle, command, new BackgroundSessions.Pausable() {
                @Override
                public void setOutputPaused(boolean paused) {
                    terminal.setOutputPaused(paused);
                }

                @Override
                public int shellPid() {
                    return terminal.getPid();
                }

                @Override
                public void startAgain(@NonNull String host) {
                    TermuxSession again = createStartupSession(command, workingDirectory, sessionName);
                    if (again == null) return;
                    TerminalSession started = again.getTerminalSession();
                    registerChatHostSession(host, started);
                    com.termux.terminal.TerminalEmulator size = terminal.getEmulator();
                    // The process starts with its first size; no view may show it for a while
                    if (started.getEmulator() == null)
                        started.updateSize(size != null ? size.mColumns : 80, size != null ? size.mRows : 24, 0, 0);
                }
            });
        }
        return session;
    }

    /**
     * Create a {@link TermuxSession}.
     * Currently called by {@link TermuxTerminalSessionActivityClient#addNewSession(boolean, String)} to add a new {@link TermuxSession}.
     */
    @Nullable
    public TermuxSession createTermuxSession(String executablePath, String[] arguments, String stdin,
                                             String workingDirectory, boolean isFailSafe, String sessionName) {
        ExecutionCommand executionCommand = new ExecutionCommand(TermuxShellManager.getNextShellId(),
            executablePath, arguments, stdin, workingDirectory, Runner.TERMINAL_SESSION.getName(), isFailSafe);
        executionCommand.shellName = sessionName;
        return createTermuxSession(executionCommand);
    }

    /** Create a {@link TermuxSession}. */
    @Nullable
    public synchronized TermuxSession createTermuxSession(ExecutionCommand executionCommand) {
        if (executionCommand == null) return null;
        removeLegacySessionCli();
        NativeCliUpdater.installAsync(this);

        Logger.logDebug(LOG_TAG, "Creating \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxSession");

        if (!Runner.TERMINAL_SESSION.equalsRunner(executionCommand.runner)) {
            Logger.logDebug(LOG_TAG, "Ignoring wrong runner \"" + executionCommand.runner + "\" command passed to createTermuxSession()");
            return null;
        }

        executionCommand.setShellCommandShellEnvironment = true;
        executionCommand.terminalTranscriptRows = mProperties.getTerminalTranscriptRows();
        executionCommand.useLibghostty = mProperties.shouldUseLibghostty();

        if (Logger.getLogLevel() >= Logger.LOG_LEVEL_VERBOSE)
            Logger.logVerboseExtended(LOG_TAG, executionCommand.toString());

        // If the execution command was started for a plugin, only then will the stdout be set
        // Otherwise if command was manually started by the user like by adding a new terminal session,
        // then no need to set stdout
        TermuxSession newTermuxSession = TermuxSession.execute(this, executionCommand, getTermuxTerminalSessionClient(),
            this, new TermuxShellEnvironment(), null, executionCommand.isPluginExecutionCommand);
        if (newTermuxSession == null) {
            Logger.logError(LOG_TAG, "Failed to execute new TermuxSession command for:\n" + executionCommand.getCommandIdAndLabelLogString());
            // If the execution command was started for a plugin, then process the error
            if (executionCommand.isPluginExecutionCommand)
                TermuxPluginUtils.processPluginExecutionCommandError(this, LOG_TAG, executionCommand, false);
            else {
                Logger.logError(LOG_TAG, "Set log level to debug or higher to see error in logs");
                Logger.logErrorPrivateExtended(LOG_TAG, executionCommand.toString());
            }
            return null;
        }

        mShellManager.mTermuxSessions.add(newTermuxSession);

        // Remove the execution command from the pending plugin execution commands list since it has
        // now been processed
        if (executionCommand.isPluginExecutionCommand)
            mShellManager.mPendingPluginExecutionCommands.remove(executionCommand);

        // Notify {@link TermuxSessionsListViewController} that sessions list has been updated if
        // activity in is foreground
        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.termuxSessionListNotifyUpdated();

        updateNotification();

        // No need to recreate the activity since it likely just started and theme should already have applied
        TermuxActivity.updateTermuxActivityStyling(this, false);

        return newTermuxSession;
    }

    /** Remove a TermuxSession. */
    public synchronized int removeTermuxSession(TerminalSession sessionToRemove) {
        int index = getIndexOfSession(sessionToRemove);
        tmuxWindows.remove(sessionToRemove.mHandle);
        agentNotifications.forget(sessionToRemove.mHandle);
        closingSessions.remove(sessionToRemove.mHandle);

        if (index >= 0)
            mShellManager.mTermuxSessions.get(index).finish();

        return index;
    }

    /** The ssh sessions started per host for the Chat View; here, not in the activity, so a restart keeps them. */
    private final java.util.Map<String, TerminalSession> mChatHostSessions = new java.util.HashMap<>();
    private final java.util.Map<String, Long> mChatHostStarted = new java.util.HashMap<>();

    /** Remembers the session started to connect {@code host}. */
    public synchronized void registerChatHostSession(@NonNull String host, @NonNull TerminalSession session) {
        mChatHostSessions.put(host, session);
        mBackgroundSessions.setHost(session.mHandle, host);
        mChatHostStarted.put(host, android.os.SystemClock.uptimeMillis());
    }

    @Nullable
    public synchronized TerminalSession getChatHostSession(@NonNull String host) {
        TerminalSession session = mChatHostSessions.get(host);
        return session != null && session.isRunning() ? session : null;
    }

    /** Whether the session for {@code host} is running and was started less than {@code windowMs} ago. */
    public synchronized boolean isChatHostConnecting(@NonNull String host, long windowMs) {
        Long started = mChatHostStarted.get(host);
        return getChatHostSession(host) != null && started != null
            && android.os.SystemClock.uptimeMillis() - started < windowMs;
    }

    /** Forgets the host sessions that ended with {@code session}; returns their hosts. */
    @NonNull
    private synchronized List<String> forgetChatHostSession(@NonNull TerminalSession session) {
        List<String> hosts = new ArrayList<>();
        for (java.util.Iterator<java.util.Map.Entry<String, TerminalSession>> it = mChatHostSessions.entrySet().iterator();
             it.hasNext(); ) {
            java.util.Map.Entry<String, TerminalSession> e = it.next();
            if (e.getValue() == session) {
                hosts.add(e.getKey());
                mChatHostStarted.remove(e.getKey());
                it.remove();
            }
        }
        return hosts;
    }

    /** Callback received when a {@link TermuxSession} finishes. */
    @Override
    public void onTermuxSessionExited(final TermuxSession termuxSession) {
        if (termuxSession != null) {
            mBackgroundSessions.unregister(termuxSession.getTerminalSession().mHandle);
            // A host session that ended: that host is not connected any more
            for (String host : forgetChatHostSession(termuxSession.getTerminalSession())) {
                if (mTermuxTerminalSessionActivityClient != null)
                    mTermuxTerminalSessionActivityClient.onChatHostSessionExited(host);
            }
            ExecutionCommand executionCommand = termuxSession.getExecutionCommand();

            Logger.logVerbose(LOG_TAG, "The onTermuxSessionExited() callback called for \"" + executionCommand.getCommandIdAndLabelLogString() + "\" TermuxSession command");

            // If the execution command was started for a plugin, then process the results
            if (executionCommand != null && executionCommand.isPluginExecutionCommand)
                TermuxPluginUtils.processPluginExecutionCommandResult(this, LOG_TAG, executionCommand);

            mShellManager.mTermuxSessions.remove(termuxSession);
            termuxSession.getTerminalSession().closeEmulator();

            // Notify {@link TermuxSessionsListViewController} that sessions list has been updated if
            // activity in is foreground
            if (mTermuxTerminalSessionActivityClient != null)
                mTermuxTerminalSessionActivityClient.termuxSessionListNotifyUpdated();
        }

        updateNotification();
    }





    private ShellCreateMode processShellCreateMode(@NonNull ExecutionCommand executionCommand) {
        if (ShellCreateMode.ALWAYS.equalsMode(executionCommand.shellCreateMode))
            return ShellCreateMode.ALWAYS; // Default
        else if (ShellCreateMode.NO_SHELL_WITH_NAME.equalsMode(executionCommand.shellCreateMode))
            if (DataUtils.isNullOrEmpty(executionCommand.shellName)) {
                TermuxPluginUtils.setAndProcessPluginExecutionCommandError(this, LOG_TAG, executionCommand, false,
                    getString(R.string.error_termux_service_execution_command_shell_name_unset, executionCommand.shellCreateMode));
                return null;
            } else {
               return ShellCreateMode.NO_SHELL_WITH_NAME;
            }
        else {
            TermuxPluginUtils.setAndProcessPluginExecutionCommandError(this, LOG_TAG, executionCommand, false,
                getString(R.string.error_termux_service_unsupported_execution_command_shell_create_mode, executionCommand.shellCreateMode));
            return null;
        }
    }

    /**
     * Removes the files that earlier app versions wrote for the Java/Python {@code tpp-session}: the
     * launcher script, the {@code tpp-session} script and its plugin copy, and the completions. The
     * command is now {@code tpp session} in the native {@code tpp} binary, which {@link NativeCliUpdater}
     * installs. That installer leaves a path it did not create
     * alone, so the old files must go first. Only regular files that carry the marks of the old
     * installation are removed; anything the user put there stays.
     */
    private void removeLegacySessionCli() {
        if (legacySessionCliRemoved) return;
        File prefix = new File(TermuxConstants.TERMUX_PREFIX_DIR_PATH);
        if (!new File(prefix, "bin").isDirectory()) return;
        String[][] legacy = {
            {"bin/tpp-session", "libexec/tpp/session-launcher"},
            {"libexec/tpp/plugins/session", "libexec/tpp/session-launcher"},
            {"libexec/tpp/session-launcher", "Native tpp-session backend"},
            {"share/bash-completion/completions/tpp-session", "tpp-session"},
            {"share/fish/vendor_completions.d/tpp-session.fish", "tpp-session"},
            {"share/zsh/site-functions/_tpp-session", "tpp-session"},
        };
        // Paths that the native installer recorded are its own files (the new completions have the
        // same names and similar text as the old ones), never leftovers.
        JSONObject recorded = null;
        try {
            File state = new File(prefix, NativeCliInstaller.STATE_FILE);
            if (state.isFile())
                recorded = new JSONObject(new String(Files.readAllBytes(state.toPath()), StandardCharsets.UTF_8))
                    .optJSONObject("files");
        } catch (IOException | JSONException e) {
            Logger.logWarn(LOG_TAG, "Could not read the native install record: " + e.getMessage());
        }
        for (String[] entry : legacy) {
            File file = new File(prefix, entry[0]);
            try {
                if (recorded != null && recorded.has(entry[0])) continue;
                if (!isLegacySessionFile(file, entry[1])) continue;
                if (!file.delete()) Logger.logWarn(LOG_TAG, "Could not remove the old " + file);
            } catch (IOException e) {
                Logger.logWarn(LOG_TAG, "Could not check the old " + file + ": " + e.getMessage());
            }
        }
        legacySessionCliRemoved = true;
    }

    /** True for a regular file, never a link, whose first 64 KiB contain {@code mark}. */
    private static boolean isLegacySessionFile(File file, String mark) throws IOException {
        if (!file.isFile() || Files.isSymbolicLink(file.toPath())) return false;
        byte[] head = new byte[64 * 1024];
        int length = 0;
        try (InputStream source = new FileInputStream(file)) {
            int count;
            while (length < head.length && (count = source.read(head, length, head.length - length)) != -1)
                length += count;
        }
        return new String(head, 0, length, StandardCharsets.ISO_8859_1).contains(mark);
    }

    /**
     * {@code tpp ui}: show, hide or toggle a surface of the terminal screen, or close all of them. Hiding and
     * closing succeed without a terminal screen (nothing is open then, or only Settings).
     */
    /**
     * `tpp ime`: {@code ["ime"]} reports the keyboard inputs, {@code ["ime", NAME, OP]} sets a
     * runtime override (on, off, toggle) or drops it (reset) and lets the keyboard ask again.
     */
    private Object imeCommand(JSONArray args) throws JSONException {
        if (args.length() == 3) {
            String name = args.getString(1);
            String operation = args.getString(2);
            if (!com.termux.app.terminal.KeyboardInputOverrides.isName(name))
                throw new IllegalArgumentException("Unknown keyboard input: " + name);
            Boolean value;
            switch (operation) {
                case "on": value = true; break;
                case "off": value = false; break;
                case "toggle": value = !imeEnabled(name); break;
                case "reset": value = null; break;
                default: throw new IllegalArgumentException("Unknown ime operation: " + operation);
            }
            com.termux.app.terminal.KeyboardInputOverrides.set(name, value);
            if (mTermuxTerminalSessionActivityClient != null)
                mTermuxTerminalSessionActivityClient.restartKeyboardInput();
        } else if (args.length() != 1) {
            throw new IllegalArgumentException("Invalid ime command arguments");
        }
        JSONObject result = new JSONObject();
        for (String name : com.termux.app.terminal.KeyboardInputOverrides.NAMES) {
            Boolean override = com.termux.app.terminal.KeyboardInputOverrides.get(name);
            result.put(name, new JSONObject()
                .put("enabled", imeEnabled(name))
                .put("configured", imeConfigured(name))
                .put("override", override == null ? JSONObject.NULL : override));
        }
        return result;
    }

    /**
     * `tpp voice`: {@code ["voice", OP]} or {@code ["voice", OP, LANGUAGE]} starts, stops or toggles
     * voice input for the current session (see {@link com.termux.app.terminal.VoiceDictation}). It
     * returns at once; the transcript is pasted into the session when the recognizer is done.
     */
    private Object voiceCommand(JSONArray args) throws JSONException {
        if (args.length() < 2 || args.length() > 3) throw new IllegalArgumentException("Invalid voice command arguments");
        String operation = args.getString(1);
        if (!"start".equals(operation) && !"stop".equals(operation) && !"toggle".equals(operation))
            throw new IllegalArgumentException("Unknown voice operation: " + operation);
        String language = args.length() == 3 && !args.isNull(2) ? args.getString(2) : null;
        if (mTermuxTerminalSessionActivityClient == null)
            throw new IllegalStateException("Voice input needs the TermuxPP terminal screen in the foreground");
        boolean listening = mTermuxTerminalSessionActivityClient.controlVoiceInput(operation, language);
        return new JSONObject().put("listening", listening);
    }

    /**
     * `tpp action`: {@code ["action", "list"]} names the actions, {@code ["action", NAME]} runs one in the
     * visible terminal screen, as a gesture bound to it would. {@code send-keys} takes its keys and
     * {@code run-command} its command and optionally the context, as further words.
     */
    private Object actionCommand(JSONArray args) throws JSONException {
        if (args.length() < 2 || args.length() > 4) throw new IllegalArgumentException("Invalid action command arguments");
        String name = args.getString(1);
        if ("list".equals(name)) {
            JSONArray result = new JSONArray();
            for (TerminalGestureAction action : TerminalGestureAction.values())
                if (action != TerminalGestureAction.NONE)
                    result.put(new JSONObject().put("name", action.getValue()).put("label", action.getLabel()));
            return result;
        }
        TerminalGestureAction action = TerminalGestureAction.parse(name);
        if (action == null || action == TerminalGestureAction.NONE)
            throw new IllegalArgumentException("Unknown action: " + name);
        TerminalKeySequence keys = null;
        String command = null;
        GestureCommandContext context = GestureCommandContext.SESSION;
        if (action == TerminalGestureAction.SEND_KEYS) {
            if (args.length() != 3) throw new IllegalArgumentException("send-keys needs keys, like CTRL l");
            String error = TerminalKeySequence.getError(args.getString(2));
            if (error != null) throw new IllegalArgumentException("Invalid keys: " + error);
            keys = TerminalKeySequence.parse(args.getString(2));
        } else if (action == TerminalGestureAction.RUN_COMMAND) {
            if (args.length() < 3 || args.getString(2).trim().isEmpty())
                throw new IllegalArgumentException("run-command needs a command");
            command = args.getString(2);
            if (args.length() == 4) {
                GestureCommandContext parsed = GestureCommandContext.parse(args.getString(3));
                if (parsed == null) throw new IllegalArgumentException("Unknown context: " + args.getString(3));
                context = parsed;
            } else if (mProperties != null) {
                context = mProperties.getGestureCommandContext();
            }
        } else if (args.length() != 2) {
            throw new IllegalArgumentException(name + " takes no arguments");
        }
        if (mTermuxTerminalSessionActivityClient == null)
            throw new IllegalStateException("Actions need the TermuxPP terminal screen in the foreground");
        mTermuxTerminalSessionActivityClient.performAction(action, keys, command, context);
        return new JSONObject().put("action", action.getValue());
    }

    private boolean imeConfigured(String name) {
        return com.termux.app.terminal.KeyboardInputOverrides.VOICE.equals(name)
            ? mProperties.isKeyboardVoiceInputEnabled() : mProperties.isKeyboardImageInputEnabled();
    }

    private boolean imeEnabled(String name) {
        return com.termux.app.terminal.KeyboardInputOverrides.resolve(name, imeConfigured(name));
    }

    private void controlTerminalUi(TerminalUiRequest request) {
        boolean closing = "clear".equals(request.action) || "hide".equals(request.operation);
        if (mTermuxTerminalSessionActivityClient == null) {
            if (!closing) throw new IllegalStateException("Cannot open " + request.action + " from the current TermuxPP screen");
            if ("clear".equals(request.action) || "settings".equals(request.action))
                com.termux.app.activities.SettingsActivity.finishOpen();
            return;
        }
        if (!mTermuxTerminalSessionActivityClient.controlTerminalUi(request.action, request.operation,
                request.query, request.right, request.fullscreen))
            throw new IllegalStateException("Cannot open " + request.action + " from the current TermuxPP screen");
    }

    private void openTerminalUi(String action, @Nullable String query) {
        if (mTermuxTerminalSessionActivityClient == null
            || !mTermuxTerminalSessionActivityClient.openTerminalUi(action, query))
            throw new IllegalStateException("Cannot open " + action + " from the current TermuxPP screen");
    }

    public JSONArray getTmuxWindows(TerminalSession session) {
        return session.isRunning() ? tmuxWindows.get(session.mHandle) : new JSONArray();
    }

    /**
     * The host and the active pane that the tmux plugin of a terminal reported (version 3), for opening
     * the files that the terminal shows.
     *
     * @return {host, pane ID}, or null.
     */
    @Nullable
    public String[] getTmuxPaneContext(@Nullable TerminalSession session) {
        if (session == null || !session.isRunning()) return null;
        TmuxWindows.PaneContext context = tmuxWindows.getContext(session.mHandle);
        return context == null ? null : new String[] {context.host, context.paneId};
    }

    boolean hasZellijTabs(TerminalSession session) {
        return session != null && tmuxWindows.isZellij(session.mHandle);
    }

    /** The tmux window next to the shown one of a session, or null without one. */
    @Nullable
    String getAdjacentTmuxWindow(TerminalSession session, boolean forward) {
        return session.isRunning() ? tmuxWindows.adjacent(session.mHandle, forward) : null;
    }

    TmuxWindows.Selection selectTmuxWindow(TerminalSession session, String windowId) {
        if (!session.isRunning()) return TmuxWindows.Selection.UNAVAILABLE;
        boolean zellij = tmuxWindows.isZellij(session.mHandle);
        TerminalEmulator emulator = session.getEmulator();
        if (zellij && (emulator == null || !emulator.hasZellijControl(windowId)))
            return TmuxWindows.Selection.UNAVAILABLE;
        TmuxWindows.Selection selection = tmuxWindows.select(session.mHandle, windowId);
        // The plugin's tmux takes the choice as keys typed into the terminal, wherever tmux runs.
        if (selection == TmuxWindows.Selection.SWITCH_REQUESTED) {
            if (zellij) emulator.clickZellijControl(windowId);
            else if (tmuxWindows.isReported(session.mHandle))
                session.write(TmuxWindows.SELECT_KEYS + windowId.substring(1) + "\r");
        }
        return selection;
    }

    /** Create a window in a session's tmux, unless one is already on its way. */
    void createTmuxWindow(TerminalSession session) {
        if (!session.isRunning()) return;
        boolean zellij = tmuxWindows.isZellij(session.mHandle);
        TerminalEmulator emulator = session.getEmulator();
        if (zellij && (emulator == null || !emulator.hasZellijControl(TmuxWindows.NEW_WINDOW))) return;
        if (!tmuxWindows.create(session.mHandle)) return;
        if (zellij) emulator.clickZellijControl(TmuxWindows.NEW_WINDOW);
        else if (tmuxWindows.isReported(session.mHandle)) session.write(TmuxWindows.SELECT_KEYS + "\r");
    }

    /**
     * A desktop notification that a program in a session sent (OSC 9, 99 or 777), a request to close one, or an
     * OSC 99 {@code p=alive} query. See {@link TerminalNotifications}.
     */
    public void onDesktopNotification(TerminalSession session, TerminalNotification notification) {
        if (mProperties != null && !mProperties.areTerminalDesktopNotificationsEnabled()
            && notification.kind == TerminalNotification.Kind.SHOW) return;
        if (notification.kind == TerminalNotification.Kind.SHOW && isCoveredAgentNotification(session, notification))
            return;
        terminalNotifications.onNotification(session, notification);
    }

    /**
     * An agent's own terminal notification from a tmux session whose host the daemon covers: the app already
     * notifies about that agent (daemon source or Live Update), so this one would be a duplicate. The OSC does
     * not name its pane, so the match is the host plus the agent wording of the notification.
     */
    private boolean isCoveredAgentNotification(TerminalSession session, TerminalNotification notification) {
        TmuxWindows.PaneContext context = tmuxWindows.getContext(session.mHandle);
        return context != null && daemonNotifications.coversHost(context.host)
            && TerminalNotifications.looksLikeAgentNotification(notification.title, notification.body);
    }

    /** A program's notification was tapped and opened its session. */
    void onTerminalNotificationOpened(@Nullable String tag) {
        terminalNotifications.activated(tag, 0);
    }

    /** A window report of the TermuxPP tmux plugin in a session's output, or null when its client has gone. */
    public void onTmuxWindowsReport(TerminalSession session, @Nullable String report) {
        tmuxWindows.report(session.mHandle, report);
        refreshAgentNotifications(session);
    }

    /**
     * Notify about the agents in a terminal's tmux windows that need you, and withdraw the notifications of
     * windows that no longer do or that are on screen. Called after each report and when the terminal shown
     * changes.
     */
    public void refreshAgentNotifications(@Nullable TerminalSession session) {
        if (session == null) return;
        JSONArray windows = getTmuxWindows(session);
        refreshReportNotifications(session, windows);
        if (agentLiveNotification == null) {
            agentLiveNotification = new AgentLiveNotification(this, agentAlerts, new AgentLiveNotification.Attention() {
                @Override
                public boolean wanted(@NonNull String terminal, @NonNull String windowId, @NonNull String state) {
                    return isAttentionWanted(terminal, windowId, state);
                }

                @Override
                public String host(@NonNull String terminal) {
                    TmuxWindows.PaneContext context = tmuxWindows.getContext(terminal);
                    return context == null ? null : context.host;
                }

                @Override
                public boolean shownElsewhere(@NonNull String terminal, @NonNull String windowId, @NonNull String state) {
                    return daemonNotifications.shows(host(terminal), windowId, state);
                }
            });
        }
        boolean liveEnabled = mProperties == null || mProperties.isAgentLiveNotificationsEnabled();
        String chatUrl = mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL;
        String chatToken = mProperties != null ? mProperties.getChatToken() : null;
        agentLiveNotification.update(session.mHandle, windows, liveEnabled, chatUrl, chatToken);
        // What the Live Update shows is that window's notification: the daemon source posts no second one.
        refreshDaemonNotifications();
    }

    /** Whether a window's state may alert: the setting names it, and the window is not on screen. */
    private boolean isAttentionWanted(String terminal, String windowId, String state) {
        String mode = mProperties == null ? TermuxPropertyConstants.DEFAULT_AGENT_NOTIFICATIONS
            : mProperties.getAgentNotificationsMode();
        if (!AgentNotifications.statesFor(mode).contains(state)) return false;
        TerminalSession session = getTerminalSessionForHandle(terminal);
        TmuxWindows.PaneContext context = tmuxWindows.getContext(terminal);
        for (ChatModels.Session known : knownSessions())
            if (context != null && windowId.equals(known.windowId) && DaemonAgentNotifications.hostKey(context.host)
                .equals(DaemonAgentNotifications.hostKey(known.host))) return !isDaemonSessionOnScreen(known);
        return session == null || mTermuxTerminalSessionActivityClient == null
            || !mTermuxTerminalSessionActivityClient.isOnScreen(session)
            || !AgentNotifications.isActiveWindow(getTmuxWindows(session), windowId);
    }

    private static List<ChatModels.Session> knownSessions() {
        List<ChatModels.Session> live = ChatSessionHub.get().allLiveSessions(true);
        return live != null ? live : java.util.Collections.emptyList();
    }

    /** The channel of what needs the user. */
    static void setupAgentChannel(Context context) {
        NotificationUtils.setupNotificationChannel(context, AGENT_NOTIFICATION_CHANNEL_ID,
            context.getString(R.string.notification_channel_agents), NotificationManager.IMPORTANCE_HIGH);
    }

    /** Whether the Live Update shows this conversation in this state, so that it is the notification for it. */
    private boolean isShownByLiveUpdate(ChatModels.Session session) {
        AgentLiveNotification.Snapshot shown = agentLiveNotification == null ? null : agentLiveNotification.posted();
        if (shown == null || !shown.windowId.equals(session.windowId) || !shown.state.equals(session.state))
            return false;
        TmuxWindows.PaneContext context = tmuxWindows.getContext(shown.terminal);
        return context != null && session.host != null
            && DaemonAgentNotifications.hostKey(context.host).equals(DaemonAgentNotifications.hostKey(session.host));
    }

    /** The terminal report source: windows that a daemon stream covers are left to {@link #daemonNotifications}. */
    private void refreshReportNotifications(TerminalSession session, JSONArray windows) {
        String mode = mProperties == null ? TermuxPropertyConstants.DEFAULT_AGENT_NOTIFICATIONS
            : mProperties.getAgentNotificationsMode();
        boolean onScreen = mTermuxTerminalSessionActivityClient != null
            && mTermuxTerminalSessionActivityClient.isOnScreen(session);
        TmuxWindows.PaneContext context = tmuxWindows.getContext(session.mHandle);
        Predicate<String> covered = context == null ? id -> false : id -> daemonNotifications.covers(context.host, id);
        agentNotifications.update(session.mHandle, windows, AgentNotifications.statesFor(mode), onScreen, covered);
    }

    /**
     * Notify about the agents that the hosts' daemons report on their event streams, even when no terminal is
     * attached to the host, and withdraw what no longer applies. Called when a stream's sessions change and when
     * what is on screen changes. The streams (one per host, shared with the Chat View) only run while the
     * {@code sessions.agent-notifications} mode is not {@code off}.
     */
    public void refreshDaemonNotifications() {
        String mode = mProperties == null ? TermuxPropertyConstants.DEFAULT_AGENT_NOTIFICATIONS
            : mProperties.getAgentNotificationsMode();
        Set<String> notify = AgentNotifications.statesFor(mode);
        ChatSessionHub hub = ChatSessionHub.get();
        boolean changed = false;
        if (notify.isEmpty()) {
            if (chatHubStarted) hub.stop(CHAT_HUB_OWNER);
            chatHubStarted = false;
            changed = daemonNotifications.forgetAll();
        } else {
            if (!chatHubStarted) {
                chatHubStarted = true;
                hub.start(CHAT_HUB_OWNER,
                    mProperties != null ? mProperties.getChatUrl() : TermuxPropertyConstants.DEFAULT_CHAT_URL,
                    mProperties != null ? mProperties.getChatToken() : null);
            }
            Set<String> present = hub.endpoints();
            for (String endpoint : present) {
                List<ChatModels.Session> live = hub.liveSessions(endpoint);
                changed |= live == null ? daemonNotifications.lost(endpoint)
                    : daemonNotifications.update(endpoint, live, notify, this::isDaemonSessionOnScreen,
                        this::isShownByLiveUpdate);
            }
            for (String endpoint : daemonNotifications.endpoints())
                if (!present.contains(endpoint)) changed |= daemonNotifications.forget(endpoint);
        }
        if (!changed) return;
        for (TermuxSession termuxSession : getTermuxSessions()) {
            TerminalSession session = termuxSession.getTerminalSession();
            refreshReportNotifications(session, getTmuxWindows(session));
        }
    }

    /** A conversation is on screen in the Chat View, or as the active tmux window of a terminal on screen. */
    private boolean isDaemonSessionOnScreen(ChatModels.Session session) {
        TermuxTerminalSessionActivityClient client = mTermuxTerminalSessionActivityClient;
        if (client == null) return false;
        if (client.isChatConversationOnScreen(session.host, session.paneId)) return true;
        // The Chat View covers the terminal.
        if (client.isChatViewShowing() || session.host == null) return false;
        for (TermuxSession termuxSession : getTermuxSessions()) {
            TerminalSession terminal = termuxSession.getTerminalSession();
            if (!client.isOnScreen(terminal)) continue;
            TmuxWindows.PaneContext context = tmuxWindows.getContext(terminal.mHandle);
            if (context != null && DaemonAgentNotifications.hostKey(session.host).equals(
                    DaemonAgentNotifications.hostKey(context.host))
                && AgentNotifications.isActiveWindow(getTmuxWindows(terminal), session.windowId)) return true;
        }
        return false;
    }

    private static String daemonNotificationTag(String endpoint, String paneId) {
        return "agent-daemon:" + endpoint + ":" + paneId;
    }

    /** The line a notification shows when the daemon has no words for the state. */
    private static int stateTextFor(@NonNull String state) {
        switch (state) {
            case "waiting": return R.string.notification_agent_waiting_text;
            case "error": return R.string.notification_agent_error_text;
            default: return R.string.notification_agent_done_text;
        }
    }

    private void postDaemonAgentNotification(String endpoint, ChatModels.Session session, String state,
                                             boolean alert) {
        NotificationManager manager = NotificationUtils.getNotificationManager(this);
        if (manager == null) return;
        NotificationUtils.setupNotificationChannel(this, AGENT_NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_agents), NotificationManager.IMPORTANCE_HIGH);
        AgentNotificationContent content = AgentNotificationContent.of(session, state, null);
        String name = session.displayName();
        String title;
        if (content.kind == AgentNotificationContent.Kind.QUESTION) {
            title = getString(R.string.notification_agent_asks, name);
        } else {
            int stateText;
            switch (state) {
                case "waiting": stateText = R.string.notification_agent_waiting; break;
                case "error": stateText = R.string.notification_agent_error; break;
                default: stateText = R.string.notification_agent_done; break;
            }
            title = getString(stateText, name);
        }
        // What happened, never the user's prompt (the conversation's title is its first prompt)
        String text = content.text != null ? content.text : getString(stateTextFor(state));
        String tag = daemonNotificationTag(endpoint, session.paneId);
        // Opens the Chat View on the conversation, with no terminal: the host may have none attached.
        Intent open = TermuxActivity.newInstance(this)
            .putExtra(TermuxActivity.EXTRA_AGENT_OPEN_CHAT, true)
            .putExtra(TermuxActivity.EXTRA_AGENT_CHAT_ID, session.id)
            .putExtra(TermuxActivity.EXTRA_AGENT_WINDOW, session.windowId);
        PendingIntent contentIntent = PendingIntent.getActivity(this, tag.hashCode(), open,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = NotificationUtils.geNotificationBuilder(this, AGENT_NOTIFICATION_CHANNEL_ID,
            Notification.PRIORITY_HIGH, title, text, content.text != null ? content.fullText() : text, contentIntent, null,
            NotificationUtils.NOTIFICATION_MODE_ALL);
        if (builder == null) return;
        // Which agent where: "Claude · fnuc"
        builder.setSubText(AgentNotificationContent.agentLabel(session.agent)
            + (session.host != null && !session.host.isEmpty() ? " · " + session.host : ""));
        builder.setSmallIcon(R.drawable.ic_service_notification);
        builder.setColor(0xFF607D8B);
        builder.setAutoCancel(true);
        builder.setShowWhen(true);
        builder.setGroup(AGENT_NOTIFICATION_CHANNEL_ID);
        builder.setOnlyAlertOnce(!alert);
        // "Only once" does not cover the first post of one that the Live Update alerted for
        if (!alert && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            builder.setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
        // The answers go through the daemon, as in the Live Update.
        String token = mProperties != null ? mProperties.getChatToken() : null;
        Intent action = new Intent(this, AgentNotificationActionReceiver.class)
            .putExtra(AgentNotificationActionReceiver.EXTRA_SESSION_ID, session.id)
            .putExtra(AgentNotificationActionReceiver.EXTRA_WINDOW_ID, session.windowId)
            .putExtra(AgentNotificationActionReceiver.EXTRA_AGENT, session.agent)
            .putExtra(AgentNotificationActionReceiver.EXTRA_CHAT_URL, endpoint)
            .putExtra(AgentNotificationActionReceiver.EXTRA_NOTIFICATION_TAG, tag);
        if (token != null) action.putExtra(AgentNotificationActionReceiver.EXTRA_CHAT_TOKEN, token);
        AgentNotificationActions.add(this, builder, content, action, tag.hashCode() + 1, contentIntent);
        AgentNotificationActionReceiver.replaced(tag);
        manager.notify(tag, AGENT_NOTIFICATION_ID, builder.build());
    }

    private static String agentNotificationTag(String terminal, String windowId) {
        return "agent:" + terminal + ":" + windowId;
    }

    private void postAgentNotification(String terminal, JSONObject window, String state) {
        NotificationManager manager = NotificationUtils.getNotificationManager(this);
        if (manager == null) return;
        NotificationUtils.setupNotificationChannel(this, AGENT_NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_agents), NotificationManager.IMPORTANCE_HIGH);
        String windowId = window.optString("id");
        int stateText;
        switch (state) {
            case "waiting": stateText = R.string.notification_agent_waiting; break;
            case "error": stateText = R.string.notification_agent_error; break;
            default: stateText = R.string.notification_agent_done; break;
        }
        String title = getString(stateText, window.optString("name", windowId));
        String prompt = AgentNotificationContent.strip(window.optString("agentPrompt", null));
        Intent open = TermuxActivity.newInstance(this)
            .putExtra(TermuxActivity.EXTRA_AGENT_SESSION, terminal)
            .putExtra(TermuxActivity.EXTRA_AGENT_WINDOW, windowId);
        PendingIntent contentIntent = PendingIntent.getActivity(this, agentNotificationTag(terminal, windowId).hashCode(),
            open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder builder = NotificationUtils.geNotificationBuilder(this, AGENT_NOTIFICATION_CHANNEL_ID,
            Notification.PRIORITY_HIGH, title, prompt, prompt, contentIntent, null,
            NotificationUtils.NOTIFICATION_MODE_ALL);
        if (builder == null) return;
        TerminalSession session = getTerminalSessionForHandle(terminal);
        if (session != null && session.getTitle() != null) builder.setSubText(session.getTitle());
        builder.setSmallIcon(R.drawable.ic_service_notification);
        builder.setColor(0xFF607D8B);
        builder.setAutoCancel(true);
        builder.setShowWhen(true);
        builder.setGroup(AGENT_NOTIFICATION_CHANNEL_ID);
        manager.notify(agentNotificationTag(terminal, windowId), AGENT_NOTIFICATION_ID, builder.build());
    }

    /** Called on a socket thread: hand the helper of an attachment its chosen window as soon as there is one. */
    Object awaitTmuxSelection(JSONArray args) throws JSONException, InterruptedException {
        if (args.length() != 2) throw new IllegalArgumentException("Invalid tmux wait arguments");
        String token = args.getString(1);
        if (!token.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid attachment token");
        String id = tmuxWindows.awaitSelection(token, SessionCommandServer.WAIT_MS);
        return id == null ? JSONObject.NULL : id;
    }

    /** Most lines {@code tpp ui picker} takes. */
    static final int MAX_PICKER_LINES = 20000;

    /**
     * {@code tpp ui picker}: show the lines and wait, on the calling connection thread, for the choice. Returns
     * the chosen line, or {@code null} when the picker closed without one.
     */
    Object awaitPicker(JSONArray args) throws JSONException, InterruptedException {
        if (args.length() != 2) throw new IllegalArgumentException("Invalid picker arguments");
        JSONObject options = args.getJSONObject(1);
        JSONArray items = options.getJSONArray("items");
        if (items.length() == 0) throw new IllegalArgumentException("No lines to pick from");
        if (items.length() > MAX_PICKER_LINES)
            throw new IllegalArgumentException("Too many lines to pick from (at most " + MAX_PICKER_LINES + ")");
        java.util.List<String> lines = new java.util.ArrayList<>(items.length());
        for (int i = 0; i < items.length(); i++) lines.add(items.getString(i));
        String title = options.has("title") ? options.getString("title") : null;
        String query = options.has("query") ? options.getString("query") : null;
        Boolean fullscreen = null;
        if (options.has("fullscreen")) {
            Object value = options.get("fullscreen");
            if (!(value instanceof Boolean)) throw new IllegalArgumentException("Invalid picker arguments");
            fullscreen = (Boolean) value;
        }
        Boolean fullscreenChoice = fullscreen;

        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        Object[] outcome = {JSONObject.NULL};
        String[] failure = {null};
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        main.post(() -> {
            if (mTermuxTerminalSessionActivityClient == null || !mTermuxTerminalSessionActivityClient.showPicker(
                    title, lines, query, fullscreenChoice, line -> {
                        outcome[0] = line == null ? JSONObject.NULL : line;
                        done.countDown();
                    })) {
                failure[0] = "Cannot open the picker from the current TermuxPP screen";
                done.countDown();
            }
        });
        if (!done.await(30, java.util.concurrent.TimeUnit.MINUTES)) {
            main.post(() -> {
                if (mTermuxTerminalSessionActivityClient != null) mTermuxTerminalSessionActivityClient.dismissPalette();
            });
            throw new IllegalStateException("Nothing was picked in 30 minutes");
        }
        if (failure[0] != null) throw new IllegalStateException(failure[0]);
        return outcome[0];
    }

    /** Called on the main thread by the app-UID session socket. */
    /**
     * {@code tpp shortcuts}: {@code ["shortcuts", "list"]} or
     * {@code ["shortcuts", "run", {"name": ..., "background": true|false (optional), "args": [...]}]} or
     * {@code ["shortcuts", "cat", NAME]} (the script's text).
     */
    private Object shortcutsCommand(JSONArray args) throws JSONException {
        String operation = args.length() > 1 ? args.getString(1) : "";
        if ("list".equals(operation) && args.length() == 2) {
            JSONArray result = new JSONArray();
            for (Shortcuts.Shortcut shortcut : Shortcuts.list()) {
                result.put(new JSONObject()
                    .put("name", shortcut.name)
                    .put("display_name", shortcut.displayName)
                    .put("description", shortcut.description == null ? JSONObject.NULL : shortcut.description)
                    .put("icon", shortcut.icon == null ? JSONObject.NULL : shortcut.icon)
                    .put("background", shortcut.background)
                    .put("shell_after", shortcut.shellAfter)
                    .put("guest", shortcut.guest)
                    .put("home_path", shortcut.homePath)
                    .put("path", shortcut.file.getAbsolutePath()));
            }
            return result;
        }
        if ("run".equals(operation) && args.length() == 3) {
            JSONObject options = args.getJSONObject(2);
            String name = options.getString("name");
            Shortcuts.Shortcut shortcut = Shortcuts.find(name);
            if (shortcut == null) throw new IllegalArgumentException("No shortcut named " + name);
            boolean background = options.has("background") ? options.getBoolean("background") : shortcut.background;
            List<String> arguments = new ArrayList<>();
            JSONArray given = options.optJSONArray("args");
            if (given != null) for (int i = 0; i < given.length(); i++) arguments.add(given.getString(i));
            executeShortcut(shortcut, background, arguments);
            return new JSONObject().put("name", shortcut.name).put("background", background);
        }
        if ("cat".equals(operation) && args.length() == 3) {
            String name = args.getString(2);
            Shortcuts.Shortcut shortcut = Shortcuts.find(name);
            if (shortcut == null) throw new IllegalArgumentException("No shortcut named " + name);
            // The reply is a line of at most 1 MiB; a script that big is not a shortcut.
            if (shortcut.file.length() > 512 * 1024) throw new IllegalArgumentException(name + " is too large to show");
            try (java.io.InputStream in = new java.io.FileInputStream(shortcut.file)) {
                java.io.ByteArrayOutputStream text = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                for (int n; (n = in.read(chunk)) > 0; ) text.write(chunk, 0, n);
                return new String(text.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("Cannot read " + name + ": " + e.getMessage());
            }
        }
        throw new IllegalArgumentException("Invalid shortcuts command arguments");
    }

    /**
     * {@code tpp boot}: {@code ["boot", "list"]}, {@code ["boot", "run", NAME]}, {@code ["boot", "cat", NAME]} or
     * {@code ["boot", "log", NAME, {"max": BYTES, "offset": BYTES (optional), "previous": true|false (optional)}]}
     * ({@code {"text", "size", "path", "exit"}}: the log from {@code offset}, at most its last {@code max} bytes).
     */
    private Object bootCommand(JSONArray args) throws JSONException {
        String home = TermuxConstants.TERMUX_HOME_DIR_PATH;
        String operation = args.length() > 1 ? args.getString(1) : "";
        if ("list".equals(operation) && args.length() == 2) {
            JSONArray result = new JSONArray();
            for (java.io.File script : com.termux.boot.BootScripts.list(home)) {
                java.io.File log = com.termux.boot.BootScripts.logFile(home, script.getName());
                Integer exit = com.termux.boot.BootScripts.exitStatus(log);
                result.put(new JSONObject()
                    .put("name", script.getName())
                    .put("path", script.getAbsolutePath())
                    .put("environment", com.termux.boot.BootScripts.environment(script).id())
                    .put("log", log.getAbsolutePath())
                    .put("last_run", log.isFile() ? log.lastModified() : JSONObject.NULL)
                    .put("last_run_local", localTime(log.isFile() ? log.lastModified() : 0))
                    .put("running", exit != null && exit < 0)
                    .put("exit", exit == null || exit < 0 ? JSONObject.NULL : exit));
            }
            return result;
        }
        if (("run".equals(operation) || "cat".equals(operation) || "log".equals(operation)) && args.length() >= 3) {
            String name = args.getString(2);
            java.io.File script = com.termux.boot.BootScripts.find(home, name);
            if (script == null) throw new IllegalArgumentException("No boot script named " + name);
            if ("run".equals(operation) && args.length() == 3) {
                com.termux.boot.BootScripts.Environment environment = com.termux.boot.BootScripts.environment(script);
                com.termux.boot.BootJobService.execute(this, script, environment);
                return new JSONObject().put("name", name).put("environment", environment.id())
                    .put("log", com.termux.boot.BootScripts.logFile(home, name).getAbsolutePath());
            }
            if ("cat".equals(operation) && args.length() == 3) {
                // The reply is a line of at most 1 MiB.
                if (script.length() > 512 * 1024) throw new IllegalArgumentException(name + " is too large to show");
                return com.termux.boot.BootScripts.tail(script, 0, 512 * 1024);
            }
            if ("log".equals(operation) && args.length() == 4) {
                JSONObject options = args.getJSONObject(3);
                java.io.File log = com.termux.boot.BootScripts.logFile(home, name);
                if (options.optBoolean("previous")) log = new java.io.File(log.getPath() + ".1");
                int max = Math.max(1, Math.min(options.optInt("max", 512 * 1024), 512 * 1024));
                Integer exit = com.termux.boot.BootScripts.exitStatus(log);
                long size = log.length();
                return new JSONObject()
                    .put("path", log.getAbsolutePath())
                    .put("size", size)
                    .put("text", com.termux.boot.BootScripts.tail(log, options.optLong("offset", 0), max, size))
                    .put("running", exit != null && exit < 0)
                    .put("exit", exit == null || exit < 0 ? JSONObject.NULL : exit);
            }
        }
        throw new IllegalArgumentException("Invalid boot command arguments");
    }

    /**
     * {@code tpp timers}: {@code ["timers", "list"]}, {@code ["timers", "run", NAME]}, {@code ["timers", "reload"]}
     * or {@code ["timers", "log", NAME, MAX_BYTES]} (the newest output of its runs).
     */
    /** Epoch millis as local {@code yyyy-MM-dd HH:mm:ss}, {@code null} for 0. */
    private static Object localTime(long millis) {
        if (millis == 0) return JSONObject.NULL;
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT)
            .format(java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()));
    }

    private Object timersCommand(JSONArray args) throws JSONException {
        String operation = args.length() > 1 ? args.getString(1) : "";
        if ("list".equals(operation) && args.length() == 2) {
            JSONArray result = new JSONArray();
            long now = System.currentTimeMillis();
            java.util.Map<String, com.termux.app.timers.TimerState.Item> items =
                com.termux.app.timers.TimerState.items();
            for (com.termux.app.timers.Timers.Entry entry : com.termux.app.timers.Timers.scan().values()) {
                JSONObject json = new JSONObject()
                    .put("name", entry.name)
                    .put("guest", entry.guest)
                    .put("home_path", entry.homePath)
                    .put("path", entry.file.getAbsolutePath())
                    .put("valid", entry.timer != null)
                    .put("error", entry.error == null ? JSONObject.NULL : entry.error);
                com.termux.app.timers.TimerFile timer = entry.timer;
                if (timer != null) {
                    json.put("enabled", timer.enabled)
                        .put("description", timer.description == null ? JSONObject.NULL : timer.description)
                        .put("schedule", timer.schedule.text)
                        .put("kind", timer.schedule.kind.name().toLowerCase(java.util.Locale.ROOT))
                        .put("persistent", timer.persistent)
                        .put("exact", timer.exact)
                        .put("conditions", timer.hasConditions())
                        .put("command", timer.command)
                        .put("timeout", timer.timeout.getSeconds());
                }
                com.termux.app.timers.TimerState.Item item;
                synchronized (com.termux.app.timers.TimerState.class) {
                    item = items.get(entry.name);
                }
                if (item != null) {
                    json.put("next", item.next == 0 ? JSONObject.NULL : item.next)
                        .put("next_local", localTime(item.next))
                        .put("last_start_local", localTime(item.lastStart))
                        .put("last_start", item.lastStart == 0 ? JSONObject.NULL : item.lastStart)
                        .put("last_end", item.lastEnd == 0 ? JSONObject.NULL : item.lastEnd)
                        .put("last_exit", item.lastExit == null ? JSONObject.NULL : item.lastExit)
                        .put("last_trigger", item.lastTrigger == null ? JSONObject.NULL : item.lastTrigger)
                        .put("running", item.isRunning(now));
                }
                result.put(json);
            }
            return result;
        }
        if ("run".equals(operation) && args.length() == 3) {
            String name = args.getString(2);
            com.termux.app.timers.TimerRunner.Outcome outcome = com.termux.app.timers.TimerRunner.fire(this, name,
                System.currentTimeMillis(), com.termux.app.timers.Timers.Trigger.MANUAL);
            switch (outcome) {
                case NOT_FOUND: throw new IllegalArgumentException("No valid timer named " + name);
                case SKIPPED_RUNNING: throw new IllegalArgumentException(name + " is still running (Overlap=skip)");
                case FAILED: throw new IllegalArgumentException("Could not start " + name + "; see tpp timers log " + name);
                default: return new JSONObject().put("name", name).put("started", true);
            }
        }
        if ("reload".equals(operation) && args.length() == 2) {
            com.termux.app.timers.TimerScheduler.Summary summary =
                com.termux.app.timers.TimerScheduler.rescheduleAll(this, "tpp timers reload");
            return new JSONObject().put("timers", summary.timers).put("armed", summary.armed)
                .put("invalid", summary.invalid).put("ran", summary.ran);
        }
        if ("log".equals(operation) && args.length() == 4) {
            // The reply is a line of at most 1 MiB.
            int max = Math.max(1, Math.min(args.getInt(3), 512 * 1024));
            return com.termux.app.timers.TimerState.readLog(args.getString(2), max);
        }
        throw new IllegalArgumentException("Invalid timers command arguments");
    }

    Object runSessionCommand(JSONArray args) throws JSONException, ErrnoException {
        String command = args.getString(0);
        if ("tmux-windows".equals(command) && (args.length() == 3 || args.length() == 4)) {
            TerminalSession terminal = getTerminalSessionForHandle(args.getString(1));
            if (terminal == null || !terminal.isRunning()) throw new IllegalArgumentException("Terminal session has ended");
            return tmuxWindows.update(terminal.mHandle, args);
        }
        if ("new".equals(command) && args.length() == 3)
            return createSessionFromCommand(args.isNull(1) ? null : args.getString(1), args.getJSONArray(2));
        if ("reload-settings".equals(command) && args.length() == 1) {
            mProperties.loadTermuxPropertiesFromDisk();
            CrashReporting.refresh(this);
            // Also marks the reload as pending: a stopped activity has no receiver and would miss it.
            TermuxActivity.onPropertiesEditedFromSettings(this);
            return JSONObject.NULL;
        }
        if ("switcher".equals(command) && args.length() == 1) {
            openTerminalUi("session-switcher", null);
            return JSONObject.NULL;
        }
        if ("ui".equals(command)) {
            controlTerminalUi(TerminalUiRequest.parse(args));
            return JSONObject.NULL;
        }
        if ("shortcuts".equals(command)) return shortcutsCommand(args);
        if ("boot".equals(command)) return bootCommand(args);
        if ("timers".equals(command)) return timersCommand(args);
        if ("ime".equals(command)) return imeCommand(args);
        if ("voice".equals(command)) return voiceCommand(args);
        if ("action".equals(command)) return actionCommand(args);
        List<TermuxSession> sessions = getTermuxSessions();
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this);
        String current = preferences == null ? null : preferences.getCurrentSession();
        TerminalSession selected = mTermuxTerminalSessionActivityClient == null
            ? (current == null ? null : getTerminalSessionForHandle(current))
            : mTermuxTerminalSessionActivityClient.getCurrentSession();
        if (selected == null && !sessions.isEmpty())
            selected = sessions.get(sessions.size() - 1).getTerminalSession();

        if ("list".equals(command) && args.length() == 1) {
            JSONArray result = new JSONArray();
            for (int i = 0; i < sessions.size(); i++) {
                TerminalSession terminal = sessions.get(i).getTerminalSession();
                result.put(new JSONObject()
                    .put("id", terminal.mHandle)
                    .put("position", i + 1)
                    .put("name", terminal.mSessionName == null ? "" : terminal.mSessionName)
                    .put("title", terminal.getTitle() == null ? "" : terminal.getTitle())
                    .put("running", terminal.isRunning())
                    .put("current", terminal == selected));
            }
            return result;
        }

        int expected = "rename".equals(command) || "move".equals(command) ? 3 : 2;
        if (args.length() != expected) throw new IllegalArgumentException("Invalid session command arguments");
        TerminalSession terminal = getTerminalSessionForHandle(args.getString(1));
        if (terminal == null) throw new IllegalArgumentException("Session ID not found");
        int index = getIndexOfSession(terminal);

        switch (command) {
            case "focus":
                selectSessionFromCommand(terminal);
                break;
            case "rename":
                String name = args.getString(2);
                if (name.codePoints().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Names cannot contain control characters");
                terminal.mSessionName = name;
                sessions.get(index).getExecutionCommand().shellName = name;
                break;
            case "move":
                int position = args.getInt(2);
                if (position < 1 || position > sessions.size())
                    throw new IllegalArgumentException("Position must be between 1 and " + sessions.size());
                sessions.add(position - 1, sessions.remove(index));
                if (mTermuxTerminalSessionActivityClient != null && selected != null)
                    mTermuxTerminalSessionActivityClient.checkAndScrollToSession(selected);
                break;
            case "close":
                if (terminal.getPid() > 0) {
                    signalSession(terminal, OsConstants.SIGHUP);
                    closingSessions.add(terminal.mHandle);
                } else if (terminal.isRunning()) {
                    throw new IllegalStateException("Session shell has not started");
                } else {
                    dismissSessionFromCommand(terminal);
                }
                break;
            case "kill":
                signalSession(terminal, OsConstants.SIGKILL);
                break;
            default:
                throw new IllegalArgumentException("Unknown session command");
        }
        if (mTermuxTerminalSessionActivityClient != null)
            mTermuxTerminalSessionActivityClient.termuxSessionListNotifyUpdated();
        return JSONObject.NULL;
    }

    private String createSessionFromCommand(@Nullable String name, JSONArray argv) throws JSONException {
        if (mWantsToStop) throw new IllegalStateException("TermuxPP is stopping");
        if (name != null && name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Names cannot contain control characters");

        String executable = null;
        List<String> arguments = new ArrayList<>();
        if (argv.length() != 0) {
            if (argv.getString(0).isEmpty())
                throw new IllegalArgumentException("Expected a command after --");
            if (TermuxNix.shouldEnterGuest(mProperties)) {
                executable = TermuxNix.NIXPP_PATH;
                java.util.Collections.addAll(arguments, TermuxNix.loginArguments(TermuxNix.user(mProperties)));
                arguments.add("--");
            } else {
                executable = TermuxConstants.TERMUX_PREFIX_DIR_PATH + "/bin/sh";
                java.util.Collections.addAll(arguments, "-c", "exec \"$@\"", "tpp");
            }
            for (int i = 0; i < argv.length(); i++) {
                String arg = argv.getString(i);
                if (arg.indexOf(0) >= 0)
                    throw new IllegalArgumentException("Command arguments cannot contain NUL");
                arguments.add(arg);
            }
        }

        ExecutionCommand execution = new ExecutionCommand(TermuxShellManager.getNextShellId(),
            executable, arguments.toArray(new String[0]), null, null, Runner.TERMINAL_SESSION.getName(), false);
        execution.shellName = name;
        execution.redactArgumentsInLogs = true;
        TermuxSession session = createTermuxSession(execution);
        if (session == null) throw new IllegalStateException("Could not create a new terminal session");
        TerminalSession terminal = session.getTerminalSession();
        handleSessionAction(TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY, terminal);
        return terminal.mHandle;
    }

    public boolean finishSessionClosedByCommand(TerminalSession terminal) {
        if (!closingSessions.remove(terminal.mHandle)) return false;
        dismissSessionFromCommand(terminal);
        return true;
    }

    private void dismissSessionFromCommand(TerminalSession terminal) {
        TermuxTerminalSessionActivityClient activityClient = mTermuxTerminalSessionActivityClient;
        if (activityClient != null && terminal == activityClient.getCurrentSession()) {
            activityClient.removeFinishedSession(terminal);
            return;
        }
        int index = removeTermuxSession(terminal);
        if (index < 0 || activityClient != null) return;

        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this);
        if (preferences == null || !terminal.mHandle.equals(preferences.getCurrentSession())) return;
        TermuxSession next = getTermuxSession(Math.min(index, getTermuxSessionsSize() - 1));
        preferences.setCurrentSession(next == null ? null : next.getTerminalSession().mHandle);
    }

    private void selectSessionFromCommand(TerminalSession terminal) {
        handleSessionAction(TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_DONT_OPEN_ACTIVITY, terminal);
    }

    private void signalSession(TerminalSession terminal, int signal) throws ErrnoException {
        int pid = terminal.getPid();
        if (pid <= 0) throw new IllegalStateException("Session has no running shell");
        Os.kill(pid, signal);
    }

    /** Process session action for new session. */
    private void handleSessionAction(int sessionAction, TerminalSession newTerminalSession) {
        Logger.logDebug(LOG_TAG, "Processing sessionAction \"" + sessionAction + "\" for session \"" + newTerminalSession.mSessionName + "\"");

        switch (sessionAction) {
            case TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY:
                setCurrentStoredTerminalSession(newTerminalSession);
                if (mTermuxTerminalSessionActivityClient != null)
                    mTermuxTerminalSessionActivityClient.setCurrentSession(newTerminalSession);
                startTermuxActivity();
                break;
            case TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_KEEP_CURRENT_SESSION_AND_OPEN_ACTIVITY:
                if (getTermuxSessionsSize() == 1)
                    setCurrentStoredTerminalSession(newTerminalSession);
                startTermuxActivity();
                break;
            case TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_DONT_OPEN_ACTIVITY:
                setCurrentStoredTerminalSession(newTerminalSession);
                if (mTermuxTerminalSessionActivityClient != null)
                    mTermuxTerminalSessionActivityClient.setCurrentSession(newTerminalSession);
                break;
            case TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_KEEP_CURRENT_SESSION_AND_DONT_OPEN_ACTIVITY:
                if (getTermuxSessionsSize() == 1)
                    setCurrentStoredTerminalSession(newTerminalSession);
                break;
            default:
                Logger.logError(LOG_TAG, "Invalid sessionAction: \"" + sessionAction + "\". Force using default sessionAction.");
                handleSessionAction(TERMUX_SERVICE.VALUE_EXTRA_SESSION_ACTION_SWITCH_TO_NEW_SESSION_AND_OPEN_ACTIVITY, newTerminalSession);
                break;
        }
    }

    /** Launch the {@link }TermuxActivity} to bring it to foreground. */
    private void startTermuxActivity() {
        // For android >= 10, apps require Display over other apps permission to start foreground activities
        // from background (services). If it is not granted, then TermuxSessions that are started will
        // show in Termux notification but will not run until user manually clicks the notification.
        if (PermissionUtils.validateDisplayOverOtherAppsPermissionForPostAndroid10(this, true)) {
            TermuxActivity.startTermuxActivity(this);
        } else {
            TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this);
            if (preferences == null) return;
            if (preferences.arePluginErrorNotificationsEnabled(false))
                Logger.showToast(this, this.getString(R.string.error_display_over_other_apps_permission_not_granted_to_start_terminal), true);
        }
    }





    /** If {@link TermuxActivity} has not bound to the {@link TermuxService} yet or is destroyed, then
     * interface functions requiring the activity should not be available to the terminal sessions,
     * so we just return the {@link #mTermuxTerminalSessionServiceClient}. Once {@link TermuxActivity} bind
     * callback is received, it should call {@link #setTermuxTerminalSessionClient} to set the
     * {@link TermuxService#mTermuxTerminalSessionActivityClient} so that further terminal sessions are directly
     * passed the {@link TermuxTerminalSessionActivityClient} object which fully implements the
     * {@link TerminalSessionClient} interface.
     *
     * @return Returns the {@link TermuxTerminalSessionActivityClient} if {@link TermuxActivity} has bound with
     * {@link TermuxService}, otherwise {@link TermuxTerminalSessionServiceClient}.
     */
    public synchronized TermuxTerminalSessionClientBase getTermuxTerminalSessionClient() {
        if (mTermuxTerminalSessionActivityClient != null)
            return mTermuxTerminalSessionActivityClient;
        else
            return mTermuxTerminalSessionServiceClient;
    }

    /** This should be called when {@link TermuxActivity#onServiceConnected} is called to set the
     * {@link TermuxService#mTermuxTerminalSessionActivityClient} variable and update the {@link TerminalSession}
     * and {@link TerminalEmulator} clients in case they were passed {@link TermuxTerminalSessionServiceClient}
     * earlier.
     *
     * @param termuxTerminalSessionActivityClient The {@link TermuxTerminalSessionActivityClient} object that fully
     * implements the {@link TerminalSessionClient} interface.
     */
    public synchronized void setTermuxTerminalSessionClient(TermuxTerminalSessionActivityClient termuxTerminalSessionActivityClient) {
        mTermuxTerminalSessionActivityClient = termuxTerminalSessionActivityClient;

        for (int i = 0; i < mShellManager.mTermuxSessions.size(); i++)
            mShellManager.mTermuxSessions.get(i).getTerminalSession().updateTerminalSessionClient(mTermuxTerminalSessionActivityClient);
    }

    /** This should be called when {@link TermuxActivity} has been destroyed and in {@link #onUnbind(Intent)}
     * so that the {@link TermuxService} and {@link TerminalSession} and {@link TerminalEmulator}
     * clients do not hold an activity references.
     */
    public synchronized void unsetTermuxTerminalSessionClient() {
        unsetTermuxTerminalSessionClient(null);
    }

    /**
     * Like {@link #unsetTermuxTerminalSessionClient()}, but only if {@code client} is still the
     * current one. A destroyed activity must not take the sessions away from a newer one that has
     * already connected (recreation, relaunch): its terminal would stop updating, finished sessions
     * would not be reported to it, and its session list would miss changes and crash.
     *
     * @param client The client of the caller, or {@code null} to unset whatever client is set.
     */
    public synchronized void unsetTermuxTerminalSessionClient(@Nullable TermuxTerminalSessionActivityClient client) {
        if (client != null && client != mTermuxTerminalSessionActivityClient) {
            Logger.logDebug(LOG_TAG, "Not unsetting the session client of a destroyed activity: a newer one is set");
            return;
        }
        for (int i = 0; i < mShellManager.mTermuxSessions.size(); i++)
            mShellManager.mTermuxSessions.get(i).getTerminalSession().updateTerminalSessionClient(mTermuxTerminalSessionServiceClient);

        mTermuxTerminalSessionActivityClient = null;
    }





    private Notification buildNotification() {
        Resources res = getResources();

        // Set pending intent to be launched when notification is clicked
        Intent notificationIntent = TermuxActivity.newInstance(this);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, notificationIntent, 0);


        // Set notification text
        int sessionCount = getTermuxSessionsSize();
        int taskCount = mShellManager.mTermuxTasks.size();
        String notificationText = sessionCount + " session" + (sessionCount == 1 ? "" : "s");
        if (taskCount > 0) {
            notificationText += ", " + taskCount + " task" + (taskCount == 1 ? "" : "s");
        }

        final boolean wakeLockHeld = mWakeLock != null;
        if (wakeLockHeld) notificationText += " (wake lock held)";


        // Set notification priority
        // If holding a wake or wifi lock consider the notification of high priority since it's using power,
        // otherwise use a low priority
        int priority = (wakeLockHeld) ? Notification.PRIORITY_HIGH : Notification.PRIORITY_LOW;


        // Build the notification
        Notification.Builder builder =  NotificationUtils.geNotificationBuilder(this,
            TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID, priority,
            TermuxConstants.TERMUX_APP_NAME, notificationText, null,
            contentIntent, null, NotificationUtils.NOTIFICATION_MODE_SILENT);
        if (builder == null)  return null;

        // While a wake lock is held, a timer shows for how long, so a forgotten one stands out.
        // The system runs it: the notification is not updated for it.
        if (wakeLockHeld) {
            builder.setWhen(mWakeLockSince);
            builder.setShowWhen(true);
            builder.setUsesChronometer(true);
        } else {
            builder.setShowWhen(false);
        }

        // Set notification icon
        builder.setSmallIcon(R.drawable.ic_service_notification);

        // Set background color for small notification icon
        builder.setColor(0xFF607D8B);

        // TermuxSessions are always ongoing
        builder.setOngoing(true);


        // Set Exit button action
        Intent exitIntent = new Intent(this, TermuxService.class).setAction(TERMUX_SERVICE.ACTION_STOP_SERVICE);
        builder.addAction(android.R.drawable.ic_delete, res.getString(R.string.notification_action_exit), PendingIntent.getService(this, 0, exitIntent, 0));


        // Set Wakelock button actions
        String newWakeAction = wakeLockHeld ? TERMUX_SERVICE.ACTION_WAKE_UNLOCK : TERMUX_SERVICE.ACTION_WAKE_LOCK;
        Intent toggleWakeLockIntent = new Intent(this, TermuxService.class).setAction(newWakeAction);
        String actionTitle = res.getString(wakeLockHeld ? R.string.notification_action_wake_unlock : R.string.notification_action_wake_lock);
        int actionIcon = wakeLockHeld ? android.R.drawable.ic_lock_idle_lock : android.R.drawable.ic_lock_lock;
        builder.addAction(actionIcon, actionTitle, PendingIntent.getService(this, 0, toggleWakeLockIntent, 0));


        return builder.build();
    }

    private void setupNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;

        NotificationUtils.setupNotificationChannel(this, TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_ID,
            TermuxConstants.TERMUX_APP_NOTIFICATION_CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
    }

    /** Update the shown foreground service notification after making any changes that affect it. */
    private synchronized void updateNotification() {
        if (mWakeLock == null && mShellManager.mTermuxSessions.isEmpty() && mShellManager.mTermuxTasks.isEmpty()) {
            // Exit if we are updating after the user disabled all locks with no sessions or tasks running.
            requestStopService();
        } else {
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(TermuxConstants.TERMUX_APP_NOTIFICATION_ID, buildNotification());
        }
    }





    private void setCurrentStoredTerminalSession(TerminalSession terminalSession) {
        if (terminalSession == null) return;
        // Make the newly created session the current one to be displayed
        TermuxAppSharedPreferences preferences = TermuxAppSharedPreferences.build(this);
        if (preferences == null) return;
        preferences.setCurrentSession(terminalSession.mHandle);
    }

    public synchronized boolean isTermuxSessionsEmpty() {
        return mShellManager.mTermuxSessions.isEmpty();
    }

    public synchronized int getTermuxSessionsSize() {
        return mShellManager.mTermuxSessions.size();
    }

    public synchronized List<TermuxSession> getTermuxSessions() {
        return mShellManager.mTermuxSessions;
    }

    /**
     * Move a session to another position of the session list, shifting those in between. The list order is
     * what the sidebar shows and what the next and previous session actions follow.
     *
     * @return Whether the order changed.
     */
    public synchronized boolean moveTermuxSession(int from, int to) {
        return SessionReorder.move(mShellManager.mTermuxSessions, from, to);
    }

    @Nullable
    public synchronized TermuxSession getTermuxSession(int index) {
        if (index >= 0 && index < mShellManager.mTermuxSessions.size())
            return mShellManager.mTermuxSessions.get(index);
        else
            return null;
    }

    @Nullable
    public synchronized TermuxSession getTermuxSessionForTerminalSession(TerminalSession terminalSession) {
        if (terminalSession == null) return null;

        for (int i = 0; i < mShellManager.mTermuxSessions.size(); i++) {
            if (mShellManager.mTermuxSessions.get(i).getTerminalSession().equals(terminalSession))
                return mShellManager.mTermuxSessions.get(i);
        }

        return null;
    }

    public synchronized TermuxSession getLastTermuxSession() {
        return mShellManager.mTermuxSessions.isEmpty() ? null : mShellManager.mTermuxSessions.get(mShellManager.mTermuxSessions.size() - 1);
    }

    public synchronized int getIndexOfSession(TerminalSession terminalSession) {
        if (terminalSession == null) return -1;

        for (int i = 0; i < mShellManager.mTermuxSessions.size(); i++) {
            if (mShellManager.mTermuxSessions.get(i).getTerminalSession().equals(terminalSession))
                return i;
        }
        return -1;
    }

    public synchronized TerminalSession getTerminalSessionForHandle(String sessionHandle) {
        TerminalSession terminalSession;
        for (int i = 0, len = mShellManager.mTermuxSessions.size(); i < len; i++) {
            terminalSession = mShellManager.mTermuxSessions.get(i).getTerminalSession();
            if (terminalSession.mHandle.equals(sessionHandle))
                return terminalSession;
        }
        return null;
    }

    public synchronized AppShell getTermuxTaskForShellName(String name) {
        if (DataUtils.isNullOrEmpty(name)) return null;
        AppShell appShell;
        for (int i = 0, len = mShellManager.mTermuxTasks.size(); i < len; i++) {
            appShell = mShellManager.mTermuxTasks.get(i);
            String shellName = appShell.getExecutionCommand().shellName;
            if (shellName != null && shellName.equals(name))
                return appShell;
        }
        return null;
    }

    public synchronized TermuxSession getTermuxSessionForShellName(String name) {
        if (DataUtils.isNullOrEmpty(name)) return null;
        TermuxSession termuxSession;
        for (int i = 0, len = mShellManager.mTermuxSessions.size(); i < len; i++) {
            termuxSession = mShellManager.mTermuxSessions.get(i);
            String shellName = termuxSession.getExecutionCommand().shellName;
            if (shellName != null && shellName.equals(name))
                return termuxSession;
        }
        return null;
    }



    public boolean wantsToStop() {
        return mWantsToStop;
    }

}
