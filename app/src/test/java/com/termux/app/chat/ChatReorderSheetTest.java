package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The conversations sheet's rows reordered by long press and drag and by the TalkBack actions. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatReorderSheetTest {
    private static ChatModels.Session session(String id, int index) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"" + id + "\",\"agent\":\"claude\","
            + "\"tmuxSession\":\"$1\",\"windowId\":\"@" + index + "\",\"windowIndex\":" + index
            + ",\"windowName\":\"" + id + "\",\"paneId\":\"%" + index + "\",\"cwd\":\"/home/me/" + id + "\"}"));
    }

    private static final class Env {
        BottomSheetDialog dialog;
        final List<ChatReorder.Result> moves = new ArrayList<>();
        final List<ChatConversationsSheet.MoveCallback> callbacks = new ArrayList<>();

        List<ChatSwipeRow> rows() {
            List<ChatSwipeRow> rows = new ArrayList<>();
            collect(dialog.getWindow().getDecorView(), rows);
            return rows;
        }

        String order() {
            StringBuilder out = new StringBuilder();
            for (ChatSwipeRow row : rows()) out.append(out.length() == 0 ? "" : ",").append(title(row));
            return out.toString();
        }

        String tags() {
            StringBuilder out = new StringBuilder();
            for (ChatSwipeRow row : rows()) out.append(out.length() == 0 ? "" : ",").append(tag(row));
            return out.toString();
        }
    }

    private static void collect(View v, List<ChatSwipeRow> out) {
        if (v instanceof ChatSwipeRow) {
            out.add((ChatSwipeRow) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private static void texts(View v, List<String> out) {
        if (v instanceof TextView) out.add(((TextView) v).getText().toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
    }

    private static String title(ChatSwipeRow row) {
        List<String> t = new ArrayList<>();
        texts(row.contentView(), t);
        return t.get(0);
    }

    private static String tag(ChatSwipeRow row) {
        List<String> t = new ArrayList<>();
        texts(row.contentView(), t);
        for (String s : t) if (s.startsWith("#")) return s;
        return "";
    }

    private static Env open(int count) throws Exception {
        Context base = Robolectric.buildActivity(Activity.class).setup().get();
        Context activity = new ContextThemeWrapper(base, R.style.Theme_TermuxApp_DayNight_NoActionBar);
        List<ChatModels.Session> sessions = new ArrayList<>();
        for (int i = 0; i < count; i++) sessions.add(session(String.valueOf((char) ('a' + i)), i + 1));
        Env env = new Env();
        ChatUndoStack<ChatConversationsSheet.UndoItem> stack = new ChatUndoStack<>();
        ChatConversationsSheet.show(activity, new View(activity), sessions, "a", null, false,
            Collections.emptyList(), null, "bottom", new ChatConversationsSheet.Listener() {
                @Override public void onSelect(@NonNull ChatModels.Session s) { }
                @Override public void onNewSession() { }
                @Override public void onSelectTermuxSession(@NonNull String handle) { }
                @Override public void onSwitchSession() { }
                @Override public void onReturnToTerminal() { }
                @Override public void onCloseSession(@NonNull ChatModels.Session s,
                                                     @NonNull ChatConversationsSheet.CloseCallback cb) { }
                @Override public void onMoveSession(@NonNull ChatReorder.Result move,
                                                    @NonNull ChatConversationsSheet.MoveCallback cb) {
                    env.moves.add(move);
                    env.callbacks.add(cb);
                }
                @NonNull @Override public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() {
                    return stack;
                }
                @Override public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) { }
                @Override public void onUndoHandoff() { }
            });
        env.dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(env.dialog);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        View decor = env.dialog.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2200, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 1080, 2200);
        return env;
    }

    private static boolean hasAction(ChatSwipeRow row, String label) {
        return actionId(row, label) != 0;
    }

    private static int actionId(ChatSwipeRow row, String label) {
        AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
        for (AccessibilityNodeInfo.AccessibilityAction a : info.getActionList()) {
            if (label.contentEquals(a.getLabel() == null ? "" : a.getLabel())) return a.getId();
        }
        return 0;
    }

    private static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private static MotionEvent touch(long down, int action, float y) {
        return MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 100f, y, 0);
    }

    @Test
    public void accessibilityActionsMoveARowAndAFailureBringsItBack() throws Exception {
        Env env = open(3);
        assertEquals("a,b,c", env.order());
        assertEquals("#1,#2,#3", env.tags());
        List<ChatSwipeRow> rows = env.rows();
        // The first row cannot go up, the last cannot go down.
        assertFalse(hasAction(rows.get(0), "Move up"));
        assertTrue(hasAction(rows.get(0), "Move down"));
        assertTrue(hasAction(rows.get(2), "Move up"));
        assertFalse(hasAction(rows.get(2), "Move down"));

        assertTrue(rows.get(0).performAccessibilityAction(actionId(rows.get(0), "Move down"), null));
        assertEquals("b,a,c", env.order());
        assertEquals("#1,#2,#3", env.tags());
        assertEquals(1, env.moves.size());
        ChatReorder.Result move = env.moves.get(0);
        assertEquals("a", move.move.sessionId);
        assertEquals("b", move.move.anchorId);
        assertFalse(move.move.before);
        // The actions follow the new order: "a" is in the middle now.
        List<ChatSwipeRow> after = env.rows();
        assertEquals("a", title(after.get(1)));
        assertTrue(hasAction(after.get(1), "Move up") && hasAction(after.get(1), "Move down"));
        assertFalse(hasAction(after.get(0), "Move up"));

        // The host refused: the rows go back, with their old window indices.
        env.callbacks.get(0).onFailed("nope");
        assertEquals("a,b,c", env.order());
        assertEquals("#1,#2,#3", env.tags());
        assertFalse(hasAction(env.rows().get(0), "Move up"));
    }

    @Test
    public void longPressAndDragMovesARowWithinItsHost() throws Exception {
        Env env = open(3);
        ChatSwipeRow first = env.rows().get(0);
        float step = first.getHeight() + 7f;
        assertTrue("laid out", step > 40f);
        long down = SystemClock.uptimeMillis();
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_DOWN, 500f));
        // Nothing is lifted before the long press timeout, and a tap would not be one.
        assertFalse(first.isLifted());
        idle(ViewConfiguration.getLongPressTimeout() + 50);
        assertTrue(first.isLifted());
        assertEquals("a,b,c", env.order());
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_MOVE, 500f + step * 0.8f));
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_MOVE, 500f + step * 2.4f));
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_UP, 500f + step * 2.4f));
        idle(600);
        assertFalse(first.isLifted());
        assertEquals("b,c,a", env.order());
        assertEquals(1, env.moves.size());
        assertEquals("a", env.moves.get(0).move.sessionId);
        assertEquals("c", env.moves.get(0).move.anchorId);
        assertFalse(env.moves.get(0).move.before);
        assertEquals("#1,#2,#3", env.tags());
        // Nothing is left of the drag: no offset, scale or elevation.
        for (ChatSwipeRow row : env.rows()) {
            assertEquals(0f, row.getTranslationY(), 0f);
            assertEquals(1f, row.getScaleX(), 0f);
            assertEquals(0f, row.contentView().getElevation(), 0f);
        }
    }

    @Test
    public void aDropWhereItStartedAndAnEarlyReleaseAreNoMoves() throws Exception {
        Env env = open(3);
        ChatSwipeRow first = env.rows().get(0);
        long down = SystemClock.uptimeMillis();
        // Released before the long press: a plain touch, nothing lifted.
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_DOWN, 500f));
        idle(100);
        first.dispatchTouchEvent(touch(down, MotionEvent.ACTION_UP, 500f));
        idle(ViewConfiguration.getLongPressTimeout() + 100);
        assertFalse(first.isLifted());

        // Lifted and put back down on the same place.
        long down2 = SystemClock.uptimeMillis();
        first.dispatchTouchEvent(touch(down2, MotionEvent.ACTION_DOWN, 500f));
        idle(ViewConfiguration.getLongPressTimeout() + 50);
        assertTrue(first.isLifted());
        first.dispatchTouchEvent(touch(down2, MotionEvent.ACTION_MOVE, 520f));
        first.dispatchTouchEvent(touch(down2, MotionEvent.ACTION_UP, 505f));
        idle(600);
        assertEquals("a,b,c", env.order());
        assertTrue(env.moves.isEmpty());
    }
}
