package com.termux.app.chat;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.coordinatorlayout.widget.CoordinatorLayout;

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

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Renders the conversations sheet with the "Closed 2 conversations" snackbar, made-up data. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatUndoSnackbarScreenshotTest {
    private static ChatModels.Session session(String id, String name, int index) throws Exception {
        return ChatModels.Session.fromJson(new JSONObject("{\"id\":\"" + id + "\",\"agent\":\"claude\","
            + "\"tmuxSession\":\"main\",\"windowId\":\"@" + index + "\",\"windowIndex\":" + index
            + ",\"windowName\":\"" + name + "\",\"paneId\":\"%" + index + "\",\"cwd\":\"/home/me/" + name + "\"}"));
    }

    @Test
    public void sheetWithSnackbarAtTheBottom() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setTheme(R.style.Theme_TermuxApp_DayNight_NoActionBar);
        View anchor = new View(activity);
        List<ChatModels.Session> sessions = new ArrayList<>();
        sessions.add(session("a", "api-server", 1));
        sessions.add(session("b", "docs", 2));
        sessions.add(session("c", "frontend", 3));
        ChatUndoStack<ChatConversationsSheet.UndoItem> stack = new ChatUndoStack<>();
        ChatConversationsSheet.show(activity, anchor, sessions, "a", null, false, Collections.emptyList(), null,
            "bottom", new ChatConversationsSheet.Listener() {
                @Override public void onSelect(@NonNull ChatModels.Session s) { }
                @Override public void onNewSession() { }
                @Override public void onSelectTermuxSession(@NonNull String handle) { }
                @Override public void onSwitchSession() { }
                @Override public void onReturnToTerminal() { }
                @Override public void onCloseSession(@NonNull ChatModels.Session s,
                                                     @NonNull ChatConversationsSheet.CloseCallback cb) { }
                @Override public void onMoveSession(@NonNull ChatReorder.Result move,
                                                    @NonNull ChatConversationsSheet.MoveCallback cb) { }
                @NonNull @Override public ChatUndoStack<ChatConversationsSheet.UndoItem> undoStack() {
                    return stack;
                }
                @Override public void onUndoAll(@NonNull List<ChatConversationsSheet.UndoItem> items) { }
                @Override public void onUndoHandoff() { }
            });
        BottomSheetDialog dialog = (BottomSheetDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        CoordinatorLayout coordinator = dialog.findViewById(com.google.android.material.R.id.coordinator);
        assertNotNull(coordinator);
        stack.push("docs", null);
        stack.push("frontend", null);
        ChatUndoSnackbar.show(coordinator, stack, () -> { }, 0xFFE0E0E0, 0xFF80B0FF, 0xFF2A2A30);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        View decor = dialog.getWindow().getDecorView();
        int w = 1080;
        int h = 2200;
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, w, h);
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(bmp));
        File out = new File(System.getProperty("java.io.tmpdir"), "undo-snackbar.png");
        try (FileOutputStream os = new FileOutputStream(out)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
        assertTrue(out.length() > 0);
        System.out.println("SCREENSHOT=" + out);
    }
}
