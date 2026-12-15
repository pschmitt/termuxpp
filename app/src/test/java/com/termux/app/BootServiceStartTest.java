package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import dev.pschmitt.termux.shared.termux.settings.properties.TermuxConfigSchema;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxYamlConfig;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

@RunWith(RobolectricTestRunner.class)
public class BootServiceStartTest {
    private final Application application = RuntimeEnvironment.getApplication();

    @Test public void theSettingIsOnByDefault() {
        assertTrue(TermuxPropertyConstants.TERMUX_DEFAULT_TRUE_BOOLEAN_BEHAVIOUR_PROPERTIES_LIST
            .contains(TermuxPropertyConstants.KEY_START_AT_BOOT));
        assertTrue(BootServiceStart.isEnabled(null));
    }

    @Test public void theSettingIsPowerStartAtBootInConfigYaml() {
        assertEquals("power.start-at-boot", TermuxConfigSchema.pathFor(TermuxPropertyConstants.KEY_START_AT_BOOT));
        Properties off = TermuxYamlConfig.read("power:\n  start-at-boot: false\n", null);
        assertEquals("false", off.getProperty(TermuxPropertyConstants.KEY_START_AT_BOOT));
    }

    @Test public void enabledStartsTheServiceOnce() {
        AtomicInteger starts = new AtomicInteger();
        assertTrue(BootServiceStart.startIfEnabled(application, "test", null, context -> starts.incrementAndGet()));
        assertEquals(1, starts.get());
    }

    @Test public void anAppUpdateStartsTheServiceThroughTheReceiver() {
        // The receiver's start goes through the real service start, which Robolectric records.
        assertTrue(BootServiceStart.startIfEnabled(application, "package replaced"));
        android.content.Intent started = org.robolectric.Shadows.shadowOf(application).getNextStartedService();
        assertEquals(TermuxService.class.getName(), started.getComponent().getClassName());
        assertEquals(null, started.getAction());
    }

    @Test public void aRefusedStartIsReportedNotThrown() {
        assertFalse(BootServiceStart.startIfEnabled(application, "test", null, context -> {
            throw new IllegalStateException("not allowed to start service");
        }));
    }
}
