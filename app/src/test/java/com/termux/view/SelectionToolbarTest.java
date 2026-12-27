package com.termux.view;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ActionMode;
import android.view.InputDevice;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.view.textselection.TextSelectionCursorController;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.time.Duration;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** When touches hide the floating toolbar of a text selection. Here for the resources, which the handles need. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class SelectionToolbarTest {

    private final Context mContext = RuntimeEnvironment.getApplication();
    private final Toolbar mToolbar = new Toolbar();
    private final int mSlop = ViewConfiguration.get(mContext).getScaledTouchSlop();
    private TerminalView mView;
    private long mDownTime;

    @Before
    public void setUp() {
        mView = new TerminalView(mContext, null);
        mView.setTerminalViewClient(ReflectionHelpers.createNullProxy(TerminalViewClient.class));
        mView.mEmulator = new TerminalEmulator(new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) {}
            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
        }, 20, 6, 12, 24, 100, null);
        mView.setTextSize(20);
        mView.setFocusableInTouchMode(true);
        mView.layout(0, 0, 400, 400);
        ReflectionHelpers.setField(mView, "mTextSelectionCursorController", new Selection(mView, mToolbar));
    }

    private void touch(int action, float x) {
        if (action == MotionEvent.ACTION_DOWN) mDownTime = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(mDownTime, SystemClock.uptimeMillis(), action, x, 100, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        mView.onTouchEvent(event);
        event.recycle();
    }

    private static void idle() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    }

    private void longPress() {
        touch(MotionEvent.ACTION_DOWN, 100);
        idle();
        assertTrue(mView.isSelectingText());
    }

    @Test
    public void theLongPressThatSelectsLeavesTheToolbar() {
        longPress();
        touch(MotionEvent.ACTION_MOVE, 101);
        touch(MotionEvent.ACTION_MOVE, 100 + 3 * mSlop);
        assertEquals(0, mToolbar.hidden);
        touch(MotionEvent.ACTION_UP, 100 + 3 * mSlop);
    }

    @Test
    public void onlyADragHidesIt() {
        longPress();
        touch(MotionEvent.ACTION_UP, 100);
        touch(MotionEvent.ACTION_DOWN, 100);
        touch(MotionEvent.ACTION_MOVE, 101);
        assertEquals(0, mToolbar.hidden);
        touch(MotionEvent.ACTION_MOVE, 100 + 3 * mSlop);
        assertEquals(1, mToolbar.hidden);
    }

    /** A selection without its handles, which need a window. */
    private static final class Selection extends TextSelectionCursorController {
        private final ActionMode mMode;
        private boolean mActive;

        Selection(TerminalView view, ActionMode mode) {
            super(view);
            mMode = mode;
        }

        @Override public void show(MotionEvent event) { mActive = true; }
        @Override public boolean isActive() { return mActive; }
        @Override public ActionMode getActionMode() { return mActive ? mMode : null; }
    }

    private static final class Toolbar extends ActionMode {
        int hidden;

        @Override public void hide(long duration) {
            if (duration != 0) hidden++;
        }
        @Override public void setTitle(CharSequence title) {}
        @Override public void setTitle(int resId) {}
        @Override public void setSubtitle(CharSequence subtitle) {}
        @Override public void setSubtitle(int resId) {}
        @Override public void setCustomView(View view) {}
        @Override public void invalidate() {}
        @Override public void finish() {}
        @Override public Menu getMenu() { return null; }
        @Override public CharSequence getTitle() { return null; }
        @Override public CharSequence getSubtitle() { return null; }
        @Override public View getCustomView() { return null; }
        @Override public MenuInflater getMenuInflater() { return null; }
    }
}
