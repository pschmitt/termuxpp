package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;

import com.termux.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;

import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class ChatAttachMenuTest {
    private static View byLabel(View v, String label) {
        if (label.contentEquals(v.getContentDescription() == null ? "" : v.getContentDescription())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = byLabel(g.getChildAt(i), label);
                if (r != null) return r;
            }
        }
        return null;
    }

    @Test
    public void rowsLeadToTheirActionsAndDismissFirst() {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        a.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<String> log = new ArrayList<>();
        View card = ChatAttachMenu.build(a, new ChatAttachMenu.Listener() {
            @Override public void onTakePhoto() { log.add("camera"); }
            @Override public void onChoosePhoto() { log.add("photos"); }
            @Override public void onAttachFile() { log.add("files"); }
        }, () -> log.add("dismiss"));
        float density = a.getResources().getDisplayMetrics().density;
        for (String label : new String[] {"Camera", "Photos", "Files"}) {
            View row = byLabel(card, label);
            assertTrue(label, row != null && row.isClickable());
            assertEquals(Math.round(52 * density), row.getLayoutParams().height);
            row.performClick();
        }
        assertEquals("[dismiss, camera, dismiss, photos, dismiss, files]", log.toString());
    }

    @Test
    public void intentsAreTheCameraThePhotoPickerAndTheDocumentPicker() {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        Uri out = Uri.parse("content://x/photo.jpg");
        a.startActivity(ChatAttachMenu.cameraIntent(out));
        Intent camera = Shadows.shadowOf(a).getNextStartedActivity();
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, camera.getAction());
        assertEquals(out, camera.getParcelableExtra(MediaStore.EXTRA_OUTPUT));

        // The photo picker is only there from Android 13; the test's SDK decides which one it gets
        a.startActivity(ChatAttachMenu.photosIntent(android.os.Build.VERSION.SDK_INT));
        Intent photos = Shadows.shadowOf(a).getNextStartedActivity();
        assertEquals(android.os.Build.VERSION.SDK_INT >= 33 ? MediaStore.ACTION_PICK_IMAGES : Intent.ACTION_GET_CONTENT,
            photos.getAction());
        assertEquals("image/*", photos.getType());
        a.startActivity(ChatAttachMenu.photosIntent(30));
        Intent legacy = Shadows.shadowOf(a).getNextStartedActivity();
        assertEquals(Intent.ACTION_GET_CONTENT, legacy.getAction());
        assertEquals("image/*", legacy.getType());

        a.startActivity(ChatAttachMenu.filesIntent());
        Intent files = Shadows.shadowOf(a).getNextStartedActivity();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, files.getAction());
        assertEquals("*/*", files.getType());
        assertTrue(files.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
    }
}
