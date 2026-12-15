package com.termux.boot;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.util.Log;

import java.io.File;

import dev.pschmitt.termux.shared.termux.TermuxConstants;

public class BootJobService extends JobService {

    public static final String SCRIPT_FILE_PATH = "dev.pschmitt.termux.boot.script_path";
    public static final String SCRIPT_ENVIRONMENT = "dev.pschmitt.termux.boot.script_environment";

    private static final String TAG = "termux";

    // Keep the Java namespace independent from the TermuxPP Android application ID.
    private static final String TERMUX_PACKAGE_NAME = "dev.pschmitt.termux";
    private static final String TERMUX_SERVICE = "com.termux.app.TermuxService";
    private static final String ACTION_EXECUTE = TERMUX_PACKAGE_NAME + ".service_execute";
    private static final String URI_SCHEME_SERVICE_EXECUTE = TERMUX_PACKAGE_NAME + ".file";
    private static final String EXTRA_EXECUTE_IN_BACKGROUND = TERMUX_PACKAGE_NAME + ".execute.background";
    private static final String EXTRA_ARGUMENTS = TERMUX_PACKAGE_NAME + ".execute.arguments";
    private static final String EXTRA_SHELL_NAME = TERMUX_PACKAGE_NAME + ".execute.shell_name";
    private static final String EXTRA_COMMAND_LABEL = TERMUX_PACKAGE_NAME + ".execute.command_label";

    @Override
    public boolean onStartJob(JobParameters params) {
        Log.i(TAG, "Executing job " + params.getJobId() + ".");

        PersistableBundle extras = params.getExtras();
        File script = new File(extras.getString(SCRIPT_FILE_PATH));
        execute(getApplicationContext(), script,
            BootScripts.Environment.of(extras.getString(SCRIPT_ENVIRONMENT)));

        return false; // offloaded to Termux; job is done
    }

    /**
     * Run {@code script} in the background through TermuxPP's service, as at boot: in {@code environment}, with
     * its output in its log ({@link BootScripts#logFile}).
     */
    public static void execute(Context context, File script, BootScripts.Environment environment) {
        File log = BootScripts.logFile(TermuxConstants.TERMUX_HOME_DIR_PATH, script.getName());
        Log.i(TAG, "Running boot script " + script + " (" + environment.id() + " environment), log: " + log);

        // The wrapper keeps the script's output in its log; the slim prefix's sh is Android's.
        File shell = new File(TermuxConstants.TERMUX_BIN_PREFIX_DIR_PATH, "sh");
        String shellPath = shell.isFile() ? shell.getAbsolutePath() : "/system/bin/sh";
        Uri shellUri = new Uri.Builder().scheme(URI_SCHEME_SERVICE_EXECUTE).path(shellPath).build();
        Intent executeIntent = new Intent(ACTION_EXECUTE, shellUri);
        executeIntent.setClassName(TERMUX_PACKAGE_NAME, TERMUX_SERVICE);
        executeIntent.putExtra(EXTRA_EXECUTE_IN_BACKGROUND, true);
        executeIntent.putExtra(EXTRA_ARGUMENTS, BootScripts.arguments(script, environment, log).toArray(new String[0]));
        executeIntent.putExtra(EXTRA_SHELL_NAME, "boot-" + script.getName());
        executeIntent.putExtra(EXTRA_COMMAND_LABEL, "Boot script " + script.getName());

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // https://developer.android.com/about/versions/oreo/background.html
            context.startForegroundService(executeIntent);
        } else {
            context.startService(executeIntent);
        }
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Log.i(TAG, "Execution of job " + params.getJobId() + " has been cancelled.");
        return false; // do not reschedule
    }
}
