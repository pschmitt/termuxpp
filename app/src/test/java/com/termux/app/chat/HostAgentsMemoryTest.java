package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;

public class HostAgentsMemoryTest {
    private static final String URL = "unix:///tmp/a.sock";

    @Test
    public void failedRequestRemembersNothingAndRetriesOnce() {
        HostAgentsMemory memory = new HostAgentsMemory();
        assertTrue(memory.failed(URL));
        assertNull(memory.get(URL));
        assertFalse(memory.failed(URL));
        assertNull(memory.get(URL));
    }

    @Test
    public void notFoundIsRemembered() {
        HostAgentsMemory memory = new HostAgentsMemory();
        memory.notFound(URL);
        assertEquals(Collections.emptyList(), memory.get(URL));
    }

    @Test
    public void successRearmsTheRetry() {
        HostAgentsMemory memory = new HostAgentsMemory();
        assertTrue(memory.failed(URL));
        memory.loaded(URL, Collections.emptyList());
        assertTrue(memory.failed("other") && memory.failed(URL));
    }
}
