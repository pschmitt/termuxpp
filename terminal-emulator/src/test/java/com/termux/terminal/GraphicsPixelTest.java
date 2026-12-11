package com.termux.terminal;

import android.graphics.Bitmap;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * The pixels of kitty graphics and sixel images, which need real android bitmaps, so these tests
 * run on Robolectric with its native graphics.
 */
@RunWith(RobolectricTestRunner.class)
// The SDK must be set: without the manifest of the module Robolectric picks one that predates
// its native graphics.
@Config(sdk = 28)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GraphicsPixelTest {

    private static final int RED = 0xffff0000;
    private static final int GREEN = 0xff00ff00;
    private static final int BLUE = 0xff0000ff;

    private TerminalTestCase.MockTerminalOutput mOutput;
    private TerminalEmulator mTerminal;

    @Before
    public void setUp() {
        mOutput = new TerminalTestCase.MockTerminalOutput();
        mTerminal = new TerminalEmulator(mOutput, 20, 6, TerminalTestCase.INITIAL_CELL_WIDTH_PIXELS,
            TerminalTestCase.INITIAL_CELL_HEIGHT_PIXELS, 12, null);
    }

    private String enter(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        mTerminal.append(bytes, bytes.length);
        return mOutput.getOutputAndClear();
    }

    /** Base64 of RGBA pixels given as ARGB colors. */
    private static String rgba(int... colors) {
        byte[] data = new byte[colors.length * 4];
        for (int i = 0; i < colors.length; i++) {
            data[i * 4] = (byte) (colors[i] >> 16);
            data[i * 4 + 1] = (byte) (colors[i] >> 8);
            data[i * 4 + 2] = (byte) colors[i];
            data[i * 4 + 3] = (byte) (colors[i] >>> 24);
        }
        return Base64.getEncoder().encodeToString(data);
    }

    /** The current frame of a kitty image after making frame {@code frame} the current one. */
    private Bitmap frame(long imageId, int frame) {
        enter("\033_Ga=a,i=" + imageId + ",c=" + frame + ",q=2\033\\");
        Bitmap bitmap = mTerminal.getKittyImageBitmap(imageId);
        assertNotNull(bitmap);
        return bitmap;
    }

    @Test
    public void frameEditsComposeAndBackground() {
        enter("\033_Ga=t,f=32,s=2,v=2,i=150,q=2;" + rgba(RED, RED, RED, RED) + "\033\\");

        // Editing frame 1 changes only the pixel drawn, it does not start from an empty canvas.
        assertEquals("\033_Gi=150;OK\033\\",
            enter("\033_Ga=f,i=150,r=1,x=1,y=1,s=1,v=1,f=32;" + rgba(GREEN) + "\033\\"));
        Bitmap first = frame(150, 1);
        assertEquals(RED, first.getPixel(0, 0));
        assertEquals(GREEN, first.getPixel(1, 1));

        // A new frame without a base frame starts from the background color, RGBA in `Y`.
        assertEquals("\033_Gi=150;OK\033\\",
            enter("\033_Ga=f,i=150,x=1,y=0,s=1,v=1,f=32,Y=65535;" + rgba(GREEN) + "\033\\"));
        Bitmap second = frame(150, 2);
        assertEquals(BLUE, second.getPixel(0, 0));
        assertEquals(GREEN, second.getPixel(1, 0));
        assertEquals(BLUE, second.getPixel(1, 1));

        // Compose: the source rectangle is at `X`,`Y` of frame `r`, the destination at `x`,`y` of
        // frame `c`.
        assertEquals("\033_Gi=150;OK\033\\",
            enter("\033_Ga=c,i=150,r=2,c=1,X=1,Y=0,x=0,y=1,w=1,h=1\033\\"));
        first = frame(150, 1);
        assertEquals(GREEN, first.getPixel(0, 1));
        assertEquals(RED, first.getPixel(1, 0));

        // A new frame based on frame 1 (`c=1`) copies it.
        enter("\033_Ga=f,i=150,c=1,x=1,y=0,s=1,v=1,f=32,q=2;" + rgba(BLUE) + "\033\\");
        Bitmap third = frame(150, 3);
        assertEquals(RED, third.getPixel(0, 0));
        assertEquals(BLUE, third.getPixel(1, 0));
        assertEquals(GREEN, third.getPixel(1, 1));
    }

    @Test
    public void composeWithReplaceDoesNotBlend() {
        enter("\033_Ga=t,f=32,s=2,v=1,i=151,q=2;" + rgba(RED, 0x00000000) + "\033\\");
        // Blending a transparent pixel over red leaves red, `C=1` replaces it.
        enter("\033_Ga=c,i=151,r=1,c=1,X=1,Y=0,x=0,y=0,w=1,h=1,q=2\033\\");
        assertEquals(RED, frame(151, 1).getPixel(0, 0));
        enter("\033_Ga=c,i=151,r=1,c=1,X=1,Y=0,x=0,y=0,w=1,h=1,C=1,q=2\033\\");
        assertEquals(0, frame(151, 1).getPixel(0, 0));
    }

    /** The bitmap of the image whose top left is in the cell {@code (column, row)}. */
    private Bitmap sixelAt(int column, int row) {
        TerminalBuffer screen = mTerminal.getScreen();
        long style = screen.getStyleAt(row, column);
        assertEquals(true, TextStyle.isTerminalBitmap(style));
        return screen.getTerminalBitmap(style).getBitmap();
    }

    @Test
    public void sixelBackgroundSelect() {
        // A 2x12 image of which only the top band of 6 rows is drawn, in red.
        String sixel = "\"1;1;2;12#1;2;100;0;0#1~~\033\\";
        enter("\033P0;0;0q" + sixel);
        Bitmap opaque = sixelAt(0, 0);
        assertEquals(RED, opaque.getPixel(0, 0));
        // Color register 0 fills the pixels the image does not set.
        assertEquals(0xff, opaque.getPixel(0, 8) >>> 24);

        enter("\033[1;5H\033P0;1;0q" + sixel);
        Bitmap transparent = sixelAt(4, 0);
        assertEquals(RED, transparent.getPixel(0, 0));
        assertEquals(0, transparent.getPixel(0, 8) >>> 24);
    }

    @Test
    public void sixelPixelAspectRatio() {
        // One column of 6 red pixels, each drawn 2 pixels high for the 2:1 aspect ratio.
        enter("\033P0;1;0q\"2;1#1;2;100;0;0#1~\033\\");
        Bitmap bitmap = sixelAt(0, 0);
        assertEquals(RED, bitmap.getPixel(0, 11));
        assertEquals(0, bitmap.getPixel(0, 12) >>> 24);
    }

    @Test
    public void sixelHlsColor() {
        // HLS hue 120 is red on DEC terminals.
        enter("\033P0;1;0q#1;1;120;50;100#1~\033\\");
        assertEquals(RED, sixelAt(0, 0).getPixel(0, 0));
    }

    @Test
    public void sixelDisplayModeAndCursorRight() {
        // 14x16 pixels: 2 columns and 2 rows of the 13x15 cells.
        String sixel = "\033P0;1;0q\"1;1;14;16#1;2;100;0;0#1!14~-!14~-!14~\033\\";

        enter("\033[3;3H" + sixel);
        assertEquals(4, mTerminal.getCursorRow());
        assertEquals(2, mTerminal.getCursorCol());

        // `?8452` leaves the cursor right of the image, on its last row.
        enter("\033[?8452h\033[1;1H" + sixel);
        assertEquals(1, mTerminal.getCursorRow());
        assertEquals(2, mTerminal.getCursorCol());

        // `?80` (DECSDM) draws the image at the top left and does not move the cursor.
        enter("\033[?8452l\033[?80h\033[2J\033[4;6H" + sixel);
        assertEquals(3, mTerminal.getCursorRow());
        assertEquals(5, mTerminal.getCursorCol());
        assertEquals(RED, sixelAt(0, 0).getPixel(0, 0));
    }

    @Test
    public void relativePlacementFollowsThePlaceholdersOfItsVirtualParent() {
        enter("\033_Ga=t,f=32,s=2,v=2,i=160,q=2;" + rgba(RED, RED, RED, RED) + "\033\\");
        enter("\033_Ga=t,f=32,s=1,v=1,i=161,q=2;" + rgba(GREEN) + "\033\\");
        enter("\033_Ga=p,i=160,p=1,U=1,c=2,r=1,q=2\033\\");
        assertEquals("\033_Gi=161,p=1;OK\033\\", enter("\033_Ga=p,i=161,p=1,P=160,Q=1,H=1,V=1,c=1,r=1\033\\"));
        // A placement relative to that one is placed relative to the same placeholders.
        assertEquals("\033_Gi=161,p=2;OK\033\\", enter("\033_Ga=p,i=161,p=2,P=161,Q=1,H=2\033\\"));

        TerminalEmulator.KittyFloatingPlacement child = null;
        TerminalEmulator.KittyFloatingPlacement grandchild = null;
        for (TerminalEmulator.KittyFloatingPlacement placement : mTerminal.getKittyFloatingPlacements()) {
            if (placement.mPlacementId == 1) child = placement;
            if (placement.mPlacementId == 2) grandchild = placement;
        }
        assertNotNull(child);
        assertNotNull(grandchild);
        TerminalEmulator.KittyPlaceholderOrigins origins = mTerminal.getScreen()::findKittyPlaceholderOrigin;

        // Without placeholders on the screen the placements are not shown.
        assertNull(mTerminal.resolveKittyFloatingOrigin(child, origins));

        String placeholder = new String(Character.toChars(KittyPlaceholder.CODE_POINT));
        String row0 = new String(Character.toChars(KittyPlaceholder.DIACRITICS[0]));
        enter("\033[2;4H\033[38;5;160;58;5;1m" + placeholder + row0 + placeholder + "\033[0m");
        assertArrayEquals(new int[] {2, 4}, mTerminal.resolveKittyFloatingOrigin(child, origins));
        assertArrayEquals(new int[] {2, 6}, mTerminal.resolveKittyFloatingOrigin(grandchild, origins));
        // The size is that of `c=1,r=1`.
        assertArrayEquals(new int[] {0, 0, 1, 1, 13, 15}, mTerminal.getKittyFloatingPlacementGeometry(child));

        // The placements follow the placeholders when they move.
        enter("\033[1;1H\033[L");
        assertArrayEquals(new int[] {3, 4}, mTerminal.resolveKittyFloatingOrigin(child, origins));
        assertArrayEquals(new int[] {3, 6}, mTerminal.resolveKittyFloatingOrigin(grandchild, origins));

        // A delete by cell finds them where they are shown, and their relative placements go with them.
        assertEquals("\033_Gi=161;OK\033\\", enter("\033_Ga=d,d=p,x=5,y=4,i=161\033\\"));
        assertEquals(0, mTerminal.getKittyFloatingPlacements().size());
    }

    @Test
    public void deletingTheVirtualParentDeletesItsRelativePlacements() {
        enter("\033_Ga=t,f=32,s=1,v=1,i=170,q=2;" + rgba(RED) + "\033\\");
        enter("\033_Ga=t,f=32,s=1,v=1,i=171,q=2;" + rgba(GREEN) + "\033\\");
        enter("\033_Ga=p,i=170,p=1,U=1,q=2\033\\");
        enter("\033_Ga=p,i=171,p=1,P=170,Q=1,q=2\033\\");
        assertEquals(1, mTerminal.getKittyFloatingPlacements().size());

        enter("\033_Ga=d,d=I,i=170,q=2\033\\");
        assertEquals(0, mTerminal.getKittyFloatingPlacements().size());
        // Nothing references the child's image now, but `d=I` was only for the parent's.
        assertEquals(4, mTerminal.getKittyImageDataLength(171));
    }
}
