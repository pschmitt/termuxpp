package com.termux.app.terminal;

import android.app.Activity;
import android.view.KeyEvent;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class BackAwareEditTextTest {

    @Test
    public void backClosesBeforeTheKeyboardSeesIt() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        BackAwareEditText field = new BackAwareEditText(activity);
        int[] closed = {0};
        field.setOnBack(() -> closed[0]++);

        assertTrue(field.onKeyPreIme(KeyEvent.KEYCODE_BACK, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)));
        assertEquals("a press closes on release", 0, closed[0]);
        assertTrue(field.onKeyPreIme(KeyEvent.KEYCODE_BACK, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)));
        assertEquals(1, closed[0]);
        assertFalse(field.onKeyPreIme(KeyEvent.KEYCODE_A, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)));
        assertEquals(1, closed[0]);

        field.setOnBack(null);
        assertFalse(field.onKeyPreIme(KeyEvent.KEYCODE_BACK, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)));
    }
}
