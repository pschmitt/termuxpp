package com.termux.app;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxSharedProperties;

/**
 * Starts {@link TermuxService} as a foreground service when the device has booted and after the app was updated
 * ({@code power.start-at-boot}, on by default; installing an update kills the service and the app's process).
 *
 * <p>Without a foreground service the app process that a boot receiver or boot script woke up becomes a cached
 * process, which Android's cached apps freezer freezes: programs started from it, such as the sshd of the Nix
 * guest, still listen, but a connection is accepted and then never served until the app is opened.
 *
 * <p>The service needs no foreground service type: the app targets an SDK level below 34, which is the first one
 * that requires a declared type, and starting a foreground service from {@code BOOT_COMPLETED} is exempt from the
 * background start restrictions. The service starts without an action, so it neither runs a command nor opens a
 * terminal session.
 */
public final class BootServiceStart {
    private static final String LOG_TAG = "BootServiceStart";

    /** Starts the service; replaceable so the gating can be tested without a real service. */
    interface Starter {
        void start(@NonNull Context context);
    }

    /** Whether the setting asks for the service at boot. A missing property store keeps the default, on. */
    static boolean isEnabled(@Nullable TermuxSharedProperties properties) {
        return properties == null || properties.shouldStartAtBoot();
    }

    public static boolean startIfEnabled(@NonNull Context context, @NonNull String reason) {
        return startIfEnabled(context, reason, TermuxAppSharedProperties.getProperties(), BootServiceStart::startService);
    }

    static boolean startIfEnabled(@NonNull Context context, @NonNull String reason,
                                  @Nullable TermuxSharedProperties properties, @NonNull Starter starter) {
        if (!isEnabled(properties)) {
            Logger.logInfo(LOG_TAG, "Not starting the service (" + reason + "): power.start-at-boot is off");
            return false;
        }
        try {
            starter.start(context);
            Logger.logInfo(LOG_TAG, "Starting the service (" + reason + ")");
            return true;
        } catch (RuntimeException error) {
            // E.g. a foreground service start restriction on a newer Android. Opening the app starts it.
            Logger.logError(LOG_TAG, "Unable to start the service (" + reason + "): " + error.getClass().getSimpleName());
            return false;
        }
    }

    private static void startService(Context context) {
        Intent intent = new Intent(context, TermuxService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent);
        else context.startService(intent);
    }

    private BootServiceStart() {}
}
