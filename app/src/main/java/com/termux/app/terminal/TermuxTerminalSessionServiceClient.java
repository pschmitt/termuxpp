package com.termux.app.terminal;

import android.app.Service;

import androidx.annotation.NonNull;

import com.termux.app.TermuxService;
import dev.pschmitt.termux.shared.termux.shell.command.runner.terminal.TermuxSession;
import dev.pschmitt.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import com.termux.terminal.TerminalNotification;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

/** The {@link TerminalSessionClient} implementation that may require a {@link Service} for its interface methods. */
public class TermuxTerminalSessionServiceClient extends TermuxTerminalSessionClientBase {

    private static final String LOG_TAG = "TermuxTerminalSessionServiceClient";

    private final TermuxService mService;

    public TermuxTerminalSessionServiceClient(TermuxService service) {
        this.mService = service;
    }

    @Override
    public void onTmuxWindowsReport(@NonNull TerminalSession session, String report) {
        mService.onTmuxWindowsReport(session, report);
    }

    @Override
    public void onDesktopNotification(@NonNull TerminalSession session, @NonNull TerminalNotification notification) {
        mService.onDesktopNotification(session, notification);
    }

    @Override
    public void onSessionFinished(@NonNull TerminalSession session) {
        mService.finishSessionClosedByCommand(session);
    }

    @Override
    public void setTerminalShellPid(@NonNull TerminalSession terminalSession, int pid) {
        TermuxSession termuxSession = mService.getTermuxSessionForTerminalSession(terminalSession);
        if (termuxSession != null)
            termuxSession.getExecutionCommand().mPid = pid;
    }

}
