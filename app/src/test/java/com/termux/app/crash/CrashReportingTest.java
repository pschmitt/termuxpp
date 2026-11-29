package com.termux.app.crash;

import io.sentry.SentryEvent;
import io.sentry.protocol.SentryException;
import io.sentry.protocol.SentryStackFrame;
import io.sentry.protocol.SentryStackTrace;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class CrashReportingTest {
    @Test
    public void transportGateTracksBothConsentTransitions() {
        CrashReporting.ReportingTransportGate gate = new CrashReporting.ReportingTransportGate();

        assertFalse(gate.isConnected());
        gate.setEnabled(true);
        assertTrue(gate.isConnected());
        gate.setEnabled(false);
        assertFalse(gate.isConnected());
    }

    @Test
    public void eventScrubbingRemovesExtrasAndExceptionFrameVariables() {
        SentryEvent event = new SentryEvent();
        event.setExtras(new HashMap<>(Collections.singletonMap("terminal", "private output")));
        event.setServerName("private host");
        SentryStackFrame frame = new SentryStackFrame();
        frame.setVars(new HashMap<>(Collections.singletonMap("command", "private command")));
        frame.setContextLine("private source context");
        frame.setPreContext(Collections.singletonList("private preceding source"));
        frame.setPostContext(Collections.singletonList("private following source"));
        frame.setUnknown(new HashMap<>(Collections.singletonMap("custom", "private frame metadata")));
        SentryException exception = new SentryException();
        exception.setValue("private exception text");
        exception.setStacktrace(new SentryStackTrace(new ArrayList<>(Collections.singletonList(frame))));
        List<SentryException> exceptions = new ArrayList<>();
        exceptions.add(exception);
        event.setExceptions(exceptions);

        assertSame(event, CrashReporting.sanitizeFields(event));
        assertTrue(event.getExtras().isEmpty());
        assertNull(event.getServerName());
        assertNull(exception.getValue());
        assertNull(frame.getVars());
        assertNull(frame.getContextLine());
        assertNull(frame.getPreContext());
        assertNull(frame.getPostContext());
        assertNull(frame.getUnknown());
    }
}
