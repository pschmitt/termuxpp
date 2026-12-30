package com.termux.app.terminal;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import dev.pschmitt.termux.shared.termux.settings.properties.TerminalGestureAction;
import dev.pschmitt.termux.shared.interact.DialogUtils;
import dev.pschmitt.termux.shared.interact.ShareUtils;
import dev.pschmitt.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import dev.pschmitt.termux.shared.termux.interact.TextInputDialogUtils;
import com.termux.app.TermuxActivity;
import dev.pschmitt.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import com.termux.app.TermuxService;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.terminal.io.BellHandler;
import dev.pschmitt.termux.shared.logger.Logger;
import com.termux.terminal.TerminalColors;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.TextStyle;

import java.util.Arrays;
import java.util.List;

/** The {@link TerminalSessionClient} implementation that may require an {@link Activity} for its interface methods. */
public class TermuxTerminalSessionActivityClient extends TermuxTerminalSessionClientBase {

    /** Which background title changes get a toast: not a spinner's frames, at most one per session in 10 s. */
    private final TitleChangeToasts mTitleToasts = new TitleChangeToasts();

    private final TermuxActivity mActivity;
    private String appearanceColors;
    private String appearanceFont;
    private boolean pendingPaletteReset;

    private static final int MAX_SESSIONS = 8;

    private SoundPool mBellSoundPool;

    private int mBellSoundId;

    private static final String LOG_TAG = "TermuxTerminalSessionActivityClient";

    public TermuxTerminalSessionActivityClient(TermuxActivity activity) {
        this.mActivity = activity;
    }

    /**
     * Should be called when mActivity.onCreate() is called
     */
    public void onCreate() {
        // Set terminal fonts and colors
        checkForFontAndColors(false);
    }

    /**
     * Should be called when mActivity.onStart() is called
     */
    public void onStart() {
        // The service has connected, but data may have changed since we were last in the foreground.
        // Get the session stored in shared preferences stored by {@link #onStop} if its valid,
        // otherwise get the last session currently running.
        if (mActivity.getTermuxService() != null) {
            setCurrentSession(getCurrentStoredSessionOrLast());
            termuxSessionListNotifyUpdated();
        }

        // The current terminal session may have changed while being away, force
        // a refresh of the displayed terminal.
        mActivity.getTerminalView().onScreenUpdated();
    }

    /**
     * Should be called when mActivity.onResume() is called
     */
    public void onResume() {
        boolean colorsChanged = !TerminalAppearance.Setting.COLORS.selection(mActivity).equals(appearanceColors);
        boolean fontChanged = !TerminalAppearance.Setting.FONT.selection(mActivity).equals(appearanceFont);
        if (colorsChanged || fontChanged) checkForFontAndColors(colorsChanged);
        // Just initialize the mBellSoundPool and load the sound, otherwise bell might not run
        // the first time bell key is pressed and play() is called, since sound may not be loaded
        // quickly enough before the call to play(). https://stackoverflow.com/questions/35435625
        loadBellSoundPool();
    }

    /**
     * Should be called when mActivity.onStop() is called
     */
    public void onStop() {
        // Store current session in shared preferences so that it can be restored later in
        // {@link #onStart} if needed.
        setCurrentStoredSession();

        // Release mBellSoundPool resources, specially to prevent exceptions like the following to be thrown
        // java.util.concurrent.TimeoutException: android.media.SoundPool.finalize() timed out after 10 seconds
        // Bell is not played in background anyways
        // Related: https://stackoverflow.com/a/28708351/14686958
        releaseBellSoundPool();
    }

    /**
     * Should be called when mActivity.reloadActivityStyling() is called
     */
    public void onReloadActivityStyling() {
        // Set terminal fonts and colors
        checkForFontAndColors(true);
    }



    @Override
    public void onTextChanged(@NonNull TerminalSession changedSession) {
        if (!mActivity.isVisible()) return;

        if (mActivity.getCurrentSession() == changedSession) mActivity.getTerminalView().onScreenUpdated();
    }

    @Override
    public void onTitleChanged(@NonNull TerminalSession updatedSession) {
        if (!mActivity.isVisible()) return;

        if (updatedSession != mActivity.getCurrentSession()) {
            // Only show toast for other sessions than the current one, since the user
            // probably consciously caused the title change to change in the current session
            // and don't want an annoying toast for that. Spinner frames and quick repeats do not
            // count: a title animation would make the toast flash.
            if (mActivity.getProperties().shouldShowTitleChangeToasts()
                && mTitleToasts.shouldToast(updatedSession.mHandle, updatedSession.getTitle(),
                    android.os.SystemClock.elapsedRealtime()))
                mActivity.showToast(toToastTitle(updatedSession), true);
        } else {
            mTitleToasts.remember(updatedSession.mHandle, updatedSession.getTitle());
        }

        mActivity.onTerminalSessionTitleChanged();
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession finishedSession) {
        mTitleToasts.forget(finishedSession.mHandle);
        TermuxService service = mActivity.getTermuxService();

        if (service == null || service.wantsToStop()) {
            // The service wants to stop as soon as possible.
            mActivity.finishActivityIfNotFinishing();
            return;
        }

        if (service.finishSessionClosedByCommand(finishedSession)) return;
        int index = service.getIndexOfSession(finishedSession);

        // For plugin commands that expect the result back, we should immediately close the session
        // and send the result back instead of waiting fo the user to press enter.
        // The plugin can handle/show errors itself.
        boolean isPluginExecutionCommandWithPendingResult = false;
        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null) {
            isPluginExecutionCommandWithPendingResult = termuxSession.getExecutionCommand().isPluginExecutionCommandWithPendingResult();
            if (isPluginExecutionCommandWithPendingResult)
                Logger.logVerbose(LOG_TAG, "The \"" + finishedSession.mSessionName + "\" session will be force finished automatically since result in pending.");
        }

        if (mActivity.isVisible() && finishedSession != mActivity.getCurrentSession()) {
            // Show toast for non-current sessions that exit.
            // Verify that session was not removed before we got told about it finishing:
            if (index >= 0)
                mActivity.showToast(toToastTitle(finishedSession) + " - exited", true);
        }

        if (mActivity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            // On Android TV devices we need to use older behaviour because we may
            // not be able to have multiple launcher icons.
            if (service.getTermuxSessionsSize() > 1 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        } else {
            // Once we have a separate launcher icon for the failsafe session, it
            // should be safe to auto-close session on exit code '0' or '130'.
            if (finishedSession.getExitStatus() == 0 || finishedSession.getExitStatus() == 130 || isPluginExecutionCommandWithPendingResult) {
                removeFinishedSession(finishedSession);
            }
        }
    }

    @Override
    public void onDesktopNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) {
        TermuxService service = mActivity.getTermuxService();
        if (service != null) service.onDesktopNotification(session, notification);
    }

    @Override
    public void onTmuxWindowsReport(@NonNull TerminalSession session, String report) {
        TermuxService service = mActivity.getTermuxService();
        if (service != null) service.onTmuxWindowsReport(session, report);
        if (session == mActivity.getCurrentSession() && mActivity.getCurrentTmuxPaneContext() != null)
            mActivity.onCurrentPaneContextKnown();
    }

    @Override
    public void onCopyTextToClipboard(@NonNull TerminalSession session, String text) {
        if (!mActivity.isVisible()) return;

        ShareUtils.copyTextToClipboard(mActivity, text);
    }

    @Override
    public void onPasteTextFromClipboard(@Nullable TerminalSession session) {
        if (!mActivity.isVisible()) return;

        // An image (a copied screenshot) is delivered to the session's program instead of text.
        String[] imageType = new String[1];
        android.net.Uri image = TerminalImagePaste.clipboardImage(mActivity, imageType);
        TerminalSession target = session != null ? session : mActivity.getCurrentSession();
        if (image != null && target != null) {
            TerminalImagePaste.paste(mActivity, target, image, imageType[0], null);
            return;
        }

        String text = ShareUtils.getTextStringFromClipboardIfSet(mActivity, true);
        if (text != null)
            mActivity.getTerminalView().mEmulator.paste(text);
    }

    @Override
    public void onBell(@NonNull TerminalSession session) {
        if (!mActivity.isVisible()) return;

        switch (mActivity.getProperties().getBellBehaviour()) {
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_VIBRATE:
                BellHandler.getInstance(mActivity).doBell();
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_BEEP:
                loadBellSoundPool();
                if (mBellSoundPool != null)
                    mBellSoundPool.play(mBellSoundId, 1.f, 1.f, 1, 0, 1.f);
                break;
            case TermuxPropertyConstants.IVALUE_BELL_BEHAVIOUR_IGNORE:
                // Ignore the bell character.
                break;
        }
    }

    @Override
    public void onColorsChanged(@NonNull TerminalSession changedSession) {
        if (mActivity.getCurrentSession() == changedSession)
            updateBackgroundColor();
    }

    @Override
    public void onTerminalCursorStateChange(boolean enabled) {
        // Do not start cursor blinking thread if activity is not visible
        if (enabled && !mActivity.isVisible()) {
            Logger.logVerbose(LOG_TAG, "Ignoring call to start cursor blinking since activity is not visible");
            return;
        }

        // If cursor is to enabled now, then start cursor blinking if blinking is enabled
        // otherwise stop cursor blinking
        mActivity.getTerminalView().setTerminalCursorBlinkerState(enabled, false);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        
        TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }


    /**
     * Should be called when mActivity.onResetTerminalSession() is called
     */
    public void onResetTerminalSession() {
        // Ensure blinker starts again after reset if cursor blinking was disabled before reset like
        // with "tput civis" which would have called onTerminalCursorStateChange()
        mActivity.getTerminalView().setTerminalCursorBlinkerState(true, true);
    }



    @Override
    public Integer getTerminalCursorStyle() {
        return mActivity.getProperties().getTerminalCursorStyle();
    }



    /** Load mBellSoundPool */
    private synchronized void loadBellSoundPool() {
        if (mBellSoundPool == null) {
            mBellSoundPool = new SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
                new AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build()).build();

            try {
                mBellSoundId = mBellSoundPool.load(mActivity, dev.pschmitt.termux.shared.R.raw.bell, 1);
            } catch (Exception e){
                // Catch java.lang.RuntimeException: Unable to resume activity {com.termux/com.termux.app.TermuxActivity}: android.content.res.Resources$NotFoundException: File res/raw/bell.ogg from drawable resource ID
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to load bell sound pool", e);
            }
        }
    }

    /** Release mBellSoundPool resources */
    private synchronized void releaseBellSoundPool() {
        if (mBellSoundPool != null) {
            mBellSoundPool.release();
            mBellSoundPool = null;
        }
    }



    public boolean openTerminalUi(String action, String query) {
        return mActivity.openTerminalUi(action, query);
    }

    public boolean showPicker(String title, java.util.List<String> lines, String query, Boolean fullscreen,
                              com.termux.app.CommandPalette.Picked result) {
        return mActivity.showPicker(title, lines, query, fullscreen, result);
    }

    public void dismissPalette() {
        mActivity.dismissPalette();
    }

    /** Lets the keyboard ask again what the terminal accepts (`tpp ime`). */
    public void restartKeyboardInput() {
        if (mActivity.getTermuxTerminalViewClient() != null)
            mActivity.getTermuxTerminalViewClient().restartKeyboardInput();
    }

    /**
     * `tpp voice`: starts, stops or toggles voice input for the current session.
     *
     * @return Whether it listens (or waits for the microphone permission) afterwards.
     */
    public boolean controlVoiceInput(@NonNull String operation, @Nullable String language) {
        if (mActivity.getTermuxTerminalViewClient() == null) return false;
        VoiceDictation dictation = mActivity.getTermuxTerminalViewClient().getVoiceDictation();
        switch (operation) {
            case "start": return dictation.start(language);
            case "stop": dictation.stop(); return false;
            default:
                if (!dictation.isListening()) return dictation.start(language);
                dictation.stop();
                return false;
        }
    }

    /** Run an action of {@code tpp action} in the terminal screen. */
    public void performAction(@NonNull TerminalGestureAction action,
                              @Nullable dev.pschmitt.termux.shared.termux.extrakeys.TerminalKeySequence keys,
                              @Nullable String command,
                              @NonNull dev.pschmitt.termux.shared.termux.settings.properties.GestureCommandContext context) {
        if (mActivity.getTermuxTerminalViewClient() == null)
            throw new IllegalStateException("Actions need the TermuxPP terminal screen in the foreground");
        mActivity.getTermuxTerminalViewClient().performGestureAction(action, keys, command, context);
    }

    public boolean controlTerminalUi(String action, String operation, String query, boolean right,
                                     Boolean fullscreen) {
        return mActivity.controlTerminalUi(action, operation, query, right, fullscreen);
    }

    public TerminalSession getCurrentSession() {
        return mActivity.getCurrentSession();
    }

    /** Whether a session is the one on screen. */
    public boolean isOnScreen(TerminalSession session) {
        return mActivity.isVisible() && session == mActivity.getCurrentSession();
    }

    /** Whether the Chat View is on screen with the conversation of a pane of a host. */
    public boolean isChatConversationOnScreen(@Nullable String host, @NonNull String paneId) {
        return mActivity.isChatConversationOnScreen(host, paneId);
    }

    /** Whether the Chat View is on screen, covering the terminal. */
    public boolean isChatViewShowing() {
        return mActivity.isChatViewShowing();
    }

    /** Try switching to session. */
    public void setCurrentSession(TerminalSession session) {
        if (session == null) return;

        if (mActivity.getTerminalView().attachSession(session)) {
            mActivity.updateSidebars();
            // notify about switched session if not already displaying the session
            notifyOfSessionChange();
            mActivity.onTerminalSessionSwitched();
        }
        // Coming on screen withdraws the notification of its active tmux window's agent.
        TermuxService service = mActivity.getTermuxService();
        if (service != null) service.refreshAgentNotifications(session);

        // We call the following even when the session is already being displayed since config may
        // be stale, like current session not selected or scrolled to.
        checkAndScrollToSession(session);
        updateBackgroundColor();
    }

    /** Switch to {@code session} and bring its terminal to the front, also from under an open Chat View. */
    public void showSession(TerminalSession session) {
        if (session == null) return;
        mActivity.hideChatView();
        setCurrentSession(session);
    }

    void notifyOfSessionChange() {
        if (!mActivity.isVisible()) return;

        if (!mActivity.getProperties().areTerminalSessionChangeToastsDisabled()) {
            TerminalSession session = mActivity.getCurrentSession();
            mActivity.showToast(toToastTitle(session), false);
        }
    }

    public void switchToSession(boolean forward) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        int size = service.getTermuxSessionsSize();
        if (size == 1) {
            if (mActivity.getProperties().shouldCreateSessionOnSingleSessionSwitch()) {
                addNewSession(false, null);
            }
            return;
        }

        TerminalSession currentTerminalSession = mActivity.getCurrentSession();
        int index = service.getIndexOfSession(currentTerminalSession);
        if (forward) {
            if (++index >= size) index = 0;
        } else {
            if (--index < 0) index = size - 1;
        }

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    public void switchToSession(int index) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        TermuxSession termuxSession = service.getTermuxSession(index);
        if (termuxSession != null)
            setCurrentSession(termuxSession.getTerminalSession());
    }

    @SuppressLint("InflateParams")
    public void renameSession(final TerminalSession sessionToRename) {
        if (sessionToRename == null) return;

        String initialName = TextUtils.isEmpty(sessionToRename.mSessionName)
            ? sessionToRename.getTitle() : sessionToRename.mSessionName;
        TextInputDialogUtils.textInput(mActivity, R.string.title_rename_session, initialName, R.string.action_rename_session_confirm, text -> {
            renameSession(sessionToRename, text);
            termuxSessionListNotifyUpdated();
        }, -1, null, -1, null, null);
    }

    /** The ssh session that connected a Chat View host ended. */
    public void onChatHostSessionExited(@NonNull String host) {
        mActivity.onChatHostSessionExited(host);
    }

    private void renameSession(TerminalSession sessionToRename, String text) {
        if (sessionToRename == null) return;
        sessionToRename.mSessionName = text;
        TermuxService service = mActivity.getTermuxService();
        if (service != null) {
            TermuxSession termuxSession = service.getTermuxSessionForTerminalSession(sessionToRename);
            if (termuxSession != null)
                termuxSession.getExecutionCommand().shellName = text;
        }
    }

    public void addNewSession(boolean isFailSafe, String sessionName) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        if (service.getTermuxSessionsSize() >= MAX_SESSIONS) {
            DialogUtils.builder(mActivity, R.drawable.ui_ic_warning, false).setTitle(R.string.title_max_terminals_reached).setMessage(R.string.msg_max_terminals_reached)
                .setPositiveButton(android.R.string.ok, null).show();
        } else {
            TerminalSession currentSession = mActivity.getCurrentSession();

            String workingDirectory;
            if (currentSession == null) {
                workingDirectory = mActivity.getProperties().getDefaultWorkingDirectory();
            } else {
                workingDirectory = currentSession.getCwd();
            }

            TermuxSession newTermuxSession = service.createTermuxSession(null, null, null, workingDirectory, isFailSafe, sessionName);
            if (newTermuxSession == null) return;

            TerminalSession newTerminalSession = newTermuxSession.getTerminalSession();
            setCurrentSession(newTerminalSession);

            mActivity.getDrawer().closeDrawers();
        }
    }

    /** The first session of an app start, running {@code sessions.startup-command}. */
    public void addStartupSession(@NonNull String command) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;
        TermuxSession session = service.createStartupSession(command,
            mActivity.getProperties().getDefaultWorkingDirectory());
        if (session == null) {
            // Never leave the app without a terminal.
            addNewSession(false, null);
            return;
        }
        setCurrentSession(session.getTerminalSession());
        mActivity.getDrawer().closeDrawers();
    }

    public void setCurrentStoredSession() {
        TerminalSession currentSession = mActivity.getCurrentSession();
        if (currentSession != null)
            mActivity.getPreferences().setCurrentSession(currentSession.mHandle);
        else
            mActivity.getPreferences().setCurrentSession(null);
    }

    /** The current session as stored or the last one if that does not exist. */
    public TerminalSession getCurrentStoredSessionOrLast() {
        TerminalSession stored = getCurrentStoredSession();

        if (stored != null) {
            // If a stored session is in the list of currently running sessions, then return it
            return stored;
        } else {
            // Else return the last session currently running
            TermuxService service = mActivity.getTermuxService();
            if (service == null) return null;

            TermuxSession termuxSession = service.getLastTermuxSession();
            if (termuxSession != null)
                return termuxSession.getTerminalSession();
            else
                return null;
        }
    }

    private TerminalSession getCurrentStoredSession() {
        String sessionHandle = mActivity.getPreferences().getCurrentSession();

        // If no session is stored in shared preferences
        if (sessionHandle == null)
            return null;

        // Check if the session handle found matches one of the currently running sessions
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        return service.getTerminalSessionForHandle(sessionHandle);
    }

    public void removeFinishedSession(TerminalSession finishedSession) {
        // Return pressed with finished session - remove it.
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        int index = service.removeTermuxSession(finishedSession);

        int size = service.getTermuxSessionsSize();
        if (size == 0) {
            // There are no sessions to show, so finish the activity.
            mActivity.finishActivityIfNotFinishing();
        } else {
            if (index >= size) {
                index = size - 1;
            }
            TermuxSession termuxSession = service.getTermuxSession(index);
            if (termuxSession != null)
                setCurrentSession(termuxSession.getTerminalSession());
        }
    }

    public void termuxSessionListNotifyUpdated() {
        mActivity.termuxSessionListNotifyUpdated();
    }

    public void checkAndScrollToSession(TerminalSession session) {
        if (!mActivity.isVisible()) return;
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return;
        mActivity.checkSidebarSession(indexOfSession, true);
    }


    String toToastTitle(TerminalSession session) {
        TermuxService service = mActivity.getTermuxService();
        if (service == null) return null;

        final int indexOfSession = service.getIndexOfSession(session);
        if (indexOfSession < 0) return null;
        StringBuilder toastTitle = new StringBuilder("[" + (indexOfSession + 1) + "]");
        if (!TextUtils.isEmpty(session.mSessionName)) {
            toastTitle.append(" ").append(session.mSessionName);
        }
        String title = session.getTitle();
        if (!TextUtils.isEmpty(title)) {
            // Space to "[${NR}] or newline after session name:
            toastTitle.append(session.mSessionName == null ? " " : "\n");
            toastTitle.append(title);
        }
        return toastTitle.toString();
    }


    private void checkForFontAndColors(boolean resetColors) {
        appearanceColors = TerminalAppearance.Setting.COLORS.selection(mActivity);
        appearanceFont = TerminalAppearance.Setting.FONT.selection(mActivity);
        List<String> paths = TerminalAppearance.configPaths();

        int[] colors = TerminalAppearance.loadColors(mActivity, appearanceColors, paths).mDefaultColors;
        int[] defaults = TerminalColors.COLOR_SCHEME.mDefaultColors;
        pendingPaletteReset |= resetColors || !Arrays.equals(colors, defaults);
        System.arraycopy(colors, 0, defaults, 0, colors.length);
        applyPaletteToSessions();

        Typeface normal = TerminalAppearance.loadFont(mActivity, appearanceFont, paths);
        boolean useFiles = TerminalAppearance.CONFIG.equals(appearanceFont);
        Typeface italic = useFiles ? TerminalAppearance.loadConfigFont(paths, "font-italic.ttf") : null;
        Typeface bold = useFiles ? TerminalAppearance.loadConfigFont(paths, "font-bold.ttf") : null;
        Typeface boldItalic = useFiles ? TerminalAppearance.loadConfigFont(paths, "font-bold-italic.ttf") : null;
        mActivity.getTerminalView().setTypeface(normal, italic, bold, boldItalic);
        mActivity.applyExtraKeysFont(normal);
    }

    public void applyPaletteToSessions() {
        TermuxService service = mActivity.getTermuxService();
        if (!pendingPaletteReset || service == null) return;

        for (TermuxSession session : service.getTermuxSessions()) {
            TerminalEmulator emulator = session.getTerminalSession().getEmulator();
            if (emulator != null) emulator.mColors.reset();
        }
        pendingPaletteReset = false;
        updateBackgroundColor();
    }

    public void updateBackgroundColor() {
        if (mActivity.isVisible()) mActivity.paintWindow();
    }

    /** The background of the current terminal, or null while there is none. */
    @Nullable
    public Integer getBackgroundColor() {
        TerminalSession session = mActivity.getCurrentSession();
        return session == null || session.getEmulator() == null ? null
            : session.getEmulator().mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND];
    }

}
