package com.termux.app.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.view.ContextThemeWrapper;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.GraphicsMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ChatChipsTest {
    private final List<String> loads = new ArrayList<>();

    private Context ctx() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.termux.R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private ChatChips chips() {
        return new ChatChips(ctx(), (id, cb) -> {
            loads.add(id);
            Bitmap b = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888);
            new Canvas(b).drawColor(0xFF4C8BF5);
            cb.onSuccess(b);
        });
    }

    private static Map<String, String> images(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    private static ChatChips.ChipSpan[] spans(android.text.Spannable t) {
        return t.getSpans(0, t.length(), ChatChips.ChipSpan.class);
    }

    @Test
    public void theTextStaysExactlyTheTokens() {
        String text = "see [Image #1] and [Image #12] now";
        CharSequence out = chips().render(text, images("[Image #1]", "abc"), null);
        assertEquals(text, out.toString());
        assertEquals(2, spans((android.text.Spannable) out).length);
        // No token: the very same text, no copy
        assertEquals("plain", chips().render("plain", images(), null));
        // Not a token
        assertEquals("[Image #x] [Image #]", chips().render("[Image #x] [Image #]", images(), null).toString());
        assertEquals(0, spans((android.text.Spannable) chips().render("[Image #x]", images(), null)).length);
    }

    @Test
    public void resolvedAndUnresolvedChipsKnowTheirImage() {
        android.text.Spannable out = (android.text.Spannable) chips().render(
            "[Image #1] [Image #2]", images("[Image #1]", "abc"), null);
        ChatChips.ChipSpan[] spans = spans(out);
        assertEquals(2, spans.length);
        for (ChatChips.ChipSpan s : spans) {
            if (s.number == 1) assertEquals("abc", s.imageId);
            else assertNull(s.imageId);
        }
    }

    @Test
    public void spansAreOnlyReappliedWhenTheMappingChanges() {
        ChatChips chips = chips();
        SpannableStringBuilder text = new SpannableStringBuilder("a [Image #1] b");
        Map<String, String> m = images("[Image #1]", "abc");
        assertTrue(chips.apply(text, m, null));
        ChatChips.ChipSpan first = spans(text)[0];
        assertFalse(chips.apply(text, m, null));
        assertEquals(first, spans(text)[0]);
        // The image arrives for a chip that had none
        SpannableStringBuilder t2 = new SpannableStringBuilder("[Image #1]");
        assertTrue(chips.apply(t2, images(), null));
        assertNull(spans(t2)[0].imageId);
        assertTrue(chips.apply(t2, m, null));
        assertEquals("abc", spans(t2)[0].imageId);
        // The thumbnail of an image is loaded once
        assertEquals(1, loads.size());
    }

    @Test
    public void deletingAPartOfAChipDeletesItAll() {
        ChatChips chips = chips();
        EditText input = new EditText(ctx());
        input.setText("ab [Image #7] cd");
        ChatChips.Composer composer = chips.attach(input, id -> { });
        composer.setImages(images("[Image #7]", "abc"));
        Editable e = input.getText();
        assertEquals(1, spans(e).length);

        // Backspace after the chip removes its "]"
        int end = e.toString().indexOf("]") + 1;
        e.delete(end - 1, end);
        assertEquals("ab  cd", e.toString());
        assertEquals(0, spans(e).length);

        // Deleting from the inside
        input.setText("ab [Image #7] cd");
        composer.setImages(images("[Image #8]", "x"));
        composer.setImages(images("[Image #7]", "abc"));
        e = input.getText();
        assertEquals(1, spans(e).length);
        e.delete(5, 8);
        assertEquals("ab  cd", e.toString());

        // Text around a whole chip survives and a whole-chip selection leaves nothing behind
        input.setText("x[Image #7]y");
        e = input.getText();
        assertEquals(1, spans(e).length);
        e.delete(1, 11);
        assertEquals("xy", e.toString());
        assertEquals(0, spans(e).length);
    }

    @Test
    public void typingATokenMakesAChipAndTheCaretStaysOutside() {
        EditText input = new EditText(ctx());
        chips().attach(input, id -> { });
        input.setText("go [Image #3]");
        assertEquals(1, spans(input.getText()).length);
        assertEquals("go [Image #3]", input.getText().toString());

        android.text.Spannable t = input.getText();
        assertArrayEq(new int[] {3, 3}, ChatChips.snapSelection(t, 5, 5));
        assertArrayEq(new int[] {13, 13}, ChatChips.snapSelection(t, 11, 11));
        assertArrayEq(new int[] {2, 2}, ChatChips.snapSelection(t, 2, 2));
        assertArrayEq(new int[] {13, 13}, ChatChips.snapSelection(t, 13, 13));
        // A range grows to hold the chip it cuts
        assertArrayEq(new int[] {0, 13}, ChatChips.snapSelection(t, 0, 7));
        assertArrayEq(new int[] {3, 13}, ChatChips.snapSelection(t, 5, 13));
    }

    private static void assertArrayEq(int[] want, int[] got) {
        assertEquals(want[0], got[0]);
        assertEquals(want[1], got[1]);
    }

    @Test
    public void aDraftWithAChipIsNotChangedBySettingImages() {
        EditText input = new EditText(ctx());
        ChatChips.Composer composer = chips().attach(input, id -> { });
        input.setText("[Image #1] look");
        composer.setImages(images("[Image #1]", "abc"));
        assertEquals("[Image #1] look", input.getText().toString());
        assertNotNull(spans(input.getText())[0].imageId);
    }

    @Test
    public void chipsAreParsedFromJson() throws Exception {
        JSONObject user = new JSONObject("{\"id\":\"u\",\"kind\":\"user\",\"text\":\"a [Image #1] b [Image #2]\","
            + "\"images\":[{\"id\":\"abc\",\"url\":\"/v1/images/abc\",\"mimeType\":\"image/png\"}],"
            + "\"chips\":[{\"marker\":\"[Image #1]\",\"image\":\"abc\"},{\"marker\":\"[Image #2]\",\"image\":null}]}");
        ChatModels.Item item = ChatModels.Item.fromJson(user);
        assertNotNull(item);
        assertEquals(2, item.chips.size());
        assertEquals("abc", item.chips.get(0).imageId);
        assertNull(item.chips.get(1).imageId);
        assertEquals(images("[Image #1]", "abc"), ChatModels.ImageChip.imagesByMarker(item.chips));

        // An older daemon sends none: generic chips, no thumbnails
        JSONObject old = new JSONObject("{\"id\":\"u\",\"kind\":\"user\",\"text\":\"a [Image #1]\"}");
        assertTrue(ChatModels.Item.fromJson(old).chips.isEmpty());
        assertTrue(ChatModels.ImageChip.listFromJson(null).isEmpty());
        assertEquals(Collections.emptyMap(), ChatModels.ImageChip.imagesByMarker(Collections.emptyList()));

        // The chips take part in the item's equality, so a bubble is redrawn when they arrive
        assertFalse(item.contentEquals(ChatModels.Item.fromJson(new JSONObject(
            user.toString().replaceAll("\"chips\":\\[.*]", "\"chips\":[]")))));

        JSONArray arr = new JSONArray("[{\"marker\":\"\"},{\"marker\":\"[Image #4]\"}]");
        List<ChatModels.ImageChip> parsed = ChatModels.ImageChip.listFromJson(arr);
        assertEquals(1, parsed.size());
        assertNull(parsed.get(0).imageId);
    }
}
