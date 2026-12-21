package com.termux.app.chat;

import static org.junit.Assert.assertEquals;

import android.app.Activity;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class ChatUploadRowTest {
    @Test
    public void textNamesTheFilesAndTheSizes() {
        assertEquals("Uploading 2 images \u00b7 4.0 MB of 12 MB",
            ChatUploadRow.text(2, true, 4L * 1024 * 1024, 12L * 1024 * 1024));
        assertEquals("Uploading 1 file \u00b7 300 KB of 700 KB",
            ChatUploadRow.text(1, false, 300L * 1024, 700L * 1024));
    }

    @Test
    public void showsOnlyForLargeUploadsAndHidesAfter() {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        ChatUploadRow row = new ChatUploadRow(a, 0xFF15151B, 0xFFECECF1, 0xFFA3A3B2, 0xFFB49CFF);
        row.bind(1, true, 0, 100 * 1024);
        assertEquals(View.GONE, row.getVisibility());
        row.bind(3, true, 3L * 1024 * 1024, 12L * 1024 * 1024);
        assertEquals(View.VISIBLE, row.getVisibility());
        assertEquals(25, row.progress());
        assertEquals("Uploading 3 images \u00b7 3.0 MB of 12 MB", row.labelText());
        row.bind(0, false, -1, 0);
        assertEquals(View.GONE, row.getVisibility());
    }
}
