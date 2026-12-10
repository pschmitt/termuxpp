package com.termux.app.intents;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.shell.command.ExecutionCommand.Runner;
import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;

/**
 * Runs a script from {@code ~/.config/termuxpp/intents} when another app broadcasts to TermuxPP, for example the
 * Home Assistant companion app's {@code command_broadcast_intent}. See {@link IntentScripts} for names and
 * authorization: a sender on {@code intents-allowed-packages} that shared its identity needs nothing else, any
 * other sender needs the token from {@code ~/.config/termuxpp/intents.token}.
 */
public class IntentScriptReceiver extends BroadcastReceiver {

    private static final String LOG_TAG = "IntentScriptReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        Bundle extras = intent.getExtras();
        String senderPackage = senderPackage();

        String scriptExtra = extras == null ? null : stringOf(extras.get(IntentScripts.EXTRA_SCRIPT));
        String name = IntentScripts.scriptName(action, scriptExtra);
        String from = senderPackage == null ? "an unidentified sender" : senderPackage;
        if (name == null) {
            Logger.logError(LOG_TAG, "Ignoring a broadcast from " + from + ": invalid or missing script name");
            return;
        }

        String token = extras == null ? null : stringOf(extras.get(IntentScripts.EXTRA_TOKEN));
        IntentScripts.Decision decision = IntentScripts.authorize(senderPackage, allowedPackages(context), token,
            IntentScripts.readToken(IntentScripts.homeFiles(IntentScripts.TOKEN_HOME_PATH)));
        if (!decision.allowed) {
            Logger.logError(LOG_TAG, "Refusing intent script \"" + name + "\" from " + from + ": "
                + (decision == IntentScripts.Decision.DISABLED
                ? "intent scripts are off (no " + IntentScripts.TOKEN_HOME_PATH + " and no "
                    + TermuxPropertyConstants.KEY_INTENTS_ALLOWED_PACKAGES + ")"
                : (token == null ? "no token" : "wrong token")
                    + (senderPackage == null ? "" : " and the sender is not allowed")));
            return;
        }

        Script script = find(name);
        if (script == null) {
            Logger.logError(LOG_TAG, "No intent script \"" + name + "\" in ~/" + IntentScripts.SCRIPTS_HOME_PATH);
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        script.file.setExecutable(true);

        List<String> arguments = new ArrayList<>();
        String executable;
        if (script.guest) {
            // nixpp login is the one entry from the native side into the guest.
            executable = TermuxNix.NIXPP_PATH;
            arguments.add("login");
        } else {
            executable = "/system/bin/sh";
        }
        arguments.add("-c");
        arguments.add(IntentScripts.wrapper(script.guest));
        arguments.add("tpp-intent");
        arguments.add(script.guest ? IntentScripts.SCRIPTS_HOME_PATH + "/" + name : script.file.getAbsolutePath());
        arguments.addAll(IntentScripts.environment(name, action, senderPackage, extras));

        Intent execution = new Intent(TERMUX_SERVICE.ACTION_SERVICE_EXECUTE,
            new Uri.Builder().scheme(TERMUX_SERVICE.URI_SCHEME_SERVICE_EXECUTE).path(executable).build());
        execution.setClassName(TermuxConstants.TERMUX_PACKAGE_NAME, TermuxConstants.TERMUX_APP.TERMUX_SERVICE_NAME);
        execution.putExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS, arguments.toArray(new String[0]));
        execution.putExtra(TERMUX_SERVICE.EXTRA_STDIN, IntentScripts.extrasJson(extras));
        execution.putExtra(TERMUX_SERVICE.EXTRA_RUNNER, Runner.APP_SHELL.getName());
        execution.putExtra(TERMUX_SERVICE.EXTRA_BACKGROUND, true);
        execution.putExtra(TERMUX_SERVICE.EXTRA_COMMAND_LABEL, "Intent script " + name);

        Logger.logInfo(LOG_TAG, "Running intent script \"" + name + "\"" + (script.guest ? " in the guest" : "")
            + " for " + from + " (" + decision.name().toLowerCase(java.util.Locale.ROOT) + ")");
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(execution);
            else context.startService(execution);
        } catch (Exception e) {
            Logger.logStackTraceWithMessage(LOG_TAG, "Failed to start intent script \"" + name + "\"", e);
        }
    }

    /** The sender's package if it shared its identity ({@code BroadcastOptions#setShareIdentityEnabled}). */
    @Nullable
    private String senderPackage() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null;
        try {
            return getSentFromPackage();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @NonNull
    private static Set<String> allowedPackages(@NonNull Context context) {
        TermuxSharedProperties properties = TermuxAppSharedProperties.getProperties();
        if (properties == null) properties = TermuxAppSharedProperties.init(context);
        return IntentScripts.parsePackages(properties == null ? null
            : properties.getPropertyValue(TermuxPropertyConstants.KEY_INTENTS_ALLOWED_PACKAGES, "", false));
    }

    @Nullable
    private static String stringOf(@Nullable Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static final class Script {
        final File file;
        final boolean guest;

        Script(File file, boolean guest) {
            this.file = file;
            this.guest = guest;
        }
    }

    /** The script in the guest's intents directory, else in the native one. */
    @Nullable
    private static Script find(@NonNull String name) {
        List<File> dirs = IntentScripts.homeFiles(IntentScripts.SCRIPTS_HOME_PATH);
        for (int index = 0; index < dirs.size(); index++) {
            File file = TermuxNix.resolveGuestPath(new File(dirs.get(index), name));
            // configPaths lists the guest's directory before the native one, and only when the guest is ready.
            if (file.isFile()) return new Script(file, dirs.size() > 1 && index == 0);
        }
        return null;
    }
}
