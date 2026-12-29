package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;

import com.termux.terminal.KittyPlaceholder;
import com.termux.terminal.TerminalBitmap;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** What {@link TerminalRenderer} draws of kitty graphics, on Robolectric's native graphics. */
@RunWith(RobolectricTestRunner.class)
// The SDK must be set: without the manifest of the module Robolectric picks one that predates
// its native graphics.
@Config(sdk = 28)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TerminalRendererGraphicsTest {

    private static final int TEXT_SIZE = 20;
    private static final int GREEN = 0xff00ff00;

    private static final class NullOutput extends TerminalOutput {
        @Override public void write(byte[] data, int offset, int count) {}
        @Override public void titleChanged(String oldTitle, String newTitle) {}
        @Override public void onCopyTextToClipboard(String text) {}
        @Override public void onPasteTextFromClipboard() {}
        @Override public void onBell() {}
        @Override public void onColorsChanged() {}
    }

    private TerminalRenderer mRenderer;
    private TerminalEmulator mTerminal;
    private int mFontAscent;

    @Before
    public void setUp() {
        mRenderer = new TerminalRenderer(TEXT_SIZE, Typeface.MONOSPACE);
        Paint paint = new Paint();
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(TEXT_SIZE);
        mFontAscent = (int) Math.ceil(paint.ascent());
        mTerminal = new TerminalEmulator(new NullOutput(), 20, 6,
            (int) Math.ceil(mRenderer.getFontWidth()), mRenderer.getFontLineSpacing(), 12, null);
    }

    private void enter(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        mTerminal.append(bytes, bytes.length);
    }

    private Bitmap render() {
        Bitmap bitmap = Bitmap.createBitmap((int) Math.ceil(20 * mRenderer.getFontWidth()),
            7 * mRenderer.getFontLineSpacing(), Bitmap.Config.ARGB_8888);
        mRenderer.render(mTerminal, new Canvas(bitmap), 0, -1, -1, -1, -1);
        return bitmap;
    }

    /** The color at the center of a cell. */
    private int cellColor(Bitmap bitmap, int row, int column) {
        int x = (int) ((column + 0.5f) * mRenderer.getFontWidth());
        int y = mRenderer.getFontLineSpacing() + mFontAscent + row * mRenderer.getFontLineSpacing() +
            mRenderer.getFontLineSpacing() / 2;
        return bitmap.getPixel(x, y);
    }

    /** A black image in one color, small however large its dimensions are. */
    private static byte[] jpegOf(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 50, out);
        bitmap.recycle();
        return out.toByteArray();
    }

    @Test
    public void imageTooLargeForTheCanvasIsNotDrawn() {
        // Not a PNG, so its size is only known once it is decoded
        int side = (int) Math.sqrt(TerminalBitmap.MAX_BITMAP_SIZE / 4.0) + 100;
        String image = Base64.getEncoder().encodeToString(jpegOf(side, side));
        for (int i = 0; i < image.length(); i += 4096) {
            int end = Math.min(image.length(), i + 4096);
            enter("\033_G" + (i == 0 ? "a=t,f=100,i=160,q=2," : "") + "m=" + (end < image.length() ? 1 : 0) + ";" +
                image.substring(i, end) + "\033\\");
        }
        assertTrue(mTerminal.getKittyImageDataLength(160) > 0);
        enter("\033_Ga=p,i=160,p=1,U=1,c=2,r=1,q=2\033\\");
        String placeholder = new String(Character.toChars(KittyPlaceholder.CODE_POINT));
        enter("\033[2;4H\033[38;5;160;58;5;1m" + placeholder + placeholder + "\033[0m");
        render();
        assertNull(mTerminal.getKittyImageBitmap(160));
    }

    @Test
    public void imageScaledTooLargeForTheCanvasIsNotPlaced() {
        String red = Base64.getEncoder().encodeToString(new byte[] {(byte) 255, 0, 0, (byte) 255});
        // 20 columns by 4095 rows of large cells
        mTerminal = new TerminalEmulator(new NullOutput(), 20, 6, 50, 100, 12, null);
        enter("\033_Ga=T,f=32,s=1,v=1,i=1,c=20,r=4095,q=2;" + red + "\033\\");
        assertEquals(' ', mTerminal.getScreen().getSelectedText(0, 0, 0, 0).concat(" ").charAt(0));
        // The same image at a size that fits is
        enter("\033_Ga=p,i=1,c=2,r=1,q=2\033\\");
        assertEquals('+', mTerminal.getScreen().getSelectedText(0, 0, 0, 0).charAt(0));
    }

    @Test
    public void relativePlacementOfVirtualPlacementFollowsItsPlaceholders() {
        String green = Base64.getEncoder().encodeToString(new byte[] {0, (byte) 255, 0, (byte) 255});
        String red = Base64.getEncoder().encodeToString(new byte[] {(byte) 255, 0, 0, (byte) 255});
        enter("\033_Ga=t,f=32,s=1,v=1,i=160,q=2;" + red + "\033\\");
        enter("\033_Ga=t,f=32,s=1,v=1,i=161,q=2;" + green + "\033\\");
        enter("\033_Ga=p,i=160,p=1,U=1,c=2,r=1,q=2\033\\");
        enter("\033_Ga=p,i=161,p=1,P=160,Q=1,H=1,V=1,c=1,r=1,q=2\033\\");

        // Not shown until the placeholders are.
        assertNotEquals(GREEN, cellColor(render(), 2, 4));

        String placeholder = new String(Character.toChars(KittyPlaceholder.CODE_POINT));
        String row0 = new String(Character.toChars(KittyPlaceholder.DIACRITICS[0]));
        enter("\033[2;4H\033[38;5;160;58;5;1m" + placeholder + row0 + placeholder + "\033[0m");
        Bitmap bitmap = render();
        assertEquals(0xffff0000, cellColor(bitmap, 1, 3));
        assertEquals(GREEN, cellColor(bitmap, 2, 4));

        // A line inserted above moves the placeholders and the placement with them.
        enter("\033[1;1H\033[L");
        bitmap = render();
        assertNotEquals(GREEN, cellColor(bitmap, 2, 4));
        assertEquals(GREEN, cellColor(bitmap, 3, 4));
    }
}
