package com.termux.terminal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KittyPlaceholderTest {

    /** A truecolor foreground as {@code TextStyle.decodeForeColor()} returns it. */
    private static final int ID_COLOR = 0xff000000 | 0x00012a;

    private static String placeholder(int... numbers) {
        StringBuilder text = new StringBuilder().appendCodePoint(KittyPlaceholder.CODE_POINT);
        for (int number : numbers) text.appendCodePoint(KittyPlaceholder.DIACRITICS[number]);
        return text.toString();
    }

    /** Decode a row the way the renderer walks it, cell by cell. */
    private static KittyPlaceholder.Cell[] decodeRow(String text, int foreColor) {
        return decodeRow(text, foreColor, 256);
    }

    private static KittyPlaceholder.Cell[] decodeRow(String text, int foreColor, int underlineColor) {
        char[] line = text.toCharArray();
        java.util.List<KittyPlaceholder.Cell> cells = new java.util.ArrayList<>();
        KittyPlaceholder.Cell left = null;
        for (int i = 0; i < line.length; ) {
            left = KittyPlaceholder.decode(line, i, line.length, foreColor, underlineColor, left);
            cells.add(left);
            i += 2;
            while (i < line.length && Character.getType(Character.codePointAt(line, i)) == Character.NON_SPACING_MARK) {
                i += Character.charCount(Character.codePointAt(line, i));
            }
        }
        return cells.toArray(new KittyPlaceholder.Cell[0]);
    }

    @Test
    public void cellsWithoutDiacriticsContinueTheRow() {
        // ratatui-image: diacritics for row 3, column 0 and id byte 1 on the first cell only.
        KittyPlaceholder.Cell[] cells = decodeRow(placeholder(3, 0, 1) + placeholder() + placeholder(), ID_COLOR);
        for (int col = 0; col < cells.length; col++) {
            assertEquals(3, cells[col].row);
            assertEquals(col, cells[col].col);
            assertEquals((1L << 24) | 0x12a, cells[col].imageId);
        }
    }

    @Test
    public void aCellWithOnlyARowContinuesThatRow() {
        KittyPlaceholder.Cell[] cells = decodeRow(placeholder(2, 4) + placeholder(2), ID_COLOR);
        assertEquals(2, cells[1].row);
        assertEquals(5, cells[1].col);
    }

    @Test
    public void nothingIsInheritedAcrossColours() {
        char[] line = (placeholder(3, 7) + placeholder()).toCharArray();
        KittyPlaceholder.Cell first = KittyPlaceholder.decode(line, 0, line.length, ID_COLOR, 256, null);
        KittyPlaceholder.Cell second = KittyPlaceholder.decode(line, line.length - 2, line.length, 0xff00ff00, 256, first);
        assertEquals(0, second.row);
        assertEquals(0, second.col);
    }

    @Test
    public void underlineColorSelectsThePlacementId() {
        KittyPlaceholder.Cell[] cells = decodeRow(placeholder(0, 0, 1), ID_COLOR, 0xff00002a);
        assertEquals(42, cells[0].placementId);
    }

    @Test
    public void placeholderInheritanceStopsWhenUnderlineColorChanges() {
        char[] line = (placeholder(3, 7) + placeholder()).toCharArray();
        KittyPlaceholder.Cell first = KittyPlaceholder.decode(line, 0, line.length, ID_COLOR, 0xff000001, null);
        KittyPlaceholder.Cell second = KittyPlaceholder.decode(line, line.length - 2, line.length,
            ID_COLOR, 0xff000002, first);
        assertEquals(0, second.row);
        assertEquals(0, second.col);
        assertEquals(2, second.placementId);
    }

    @Test
    public void explicitPlacementZeroDiffersFromAnOmittedUnderlineColorForInheritance() {
        char[] line = (placeholder(3, 7) + placeholder()).toCharArray();
        KittyPlaceholder.Cell first = KittyPlaceholder.decode(line, 0, line.length, ID_COLOR, 256, null);
        KittyPlaceholder.Cell second = KittyPlaceholder.decode(line, line.length - 2, line.length,
            ID_COLOR, 0, first);
        assertEquals(0, second.row);
        assertEquals(0, second.col);
    }

    @Test
    public void aPaletteColourGivesAnEightBitId() {
        char[] line = placeholder(0, 0).toCharArray();
        assertEquals(42, KittyPlaceholder.decode(line, 0, line.length, 42, 256, null).imageId);
    }

    @Test
    public void anImageWithoutASizeCoversTheCellsItNeeds() {
        float[] src = new float[4];
        float[] dest = new float[4];
        // 40x60 pixels at 10x20 per cell: 4 columns and 3 rows, at its own size.
        assertTrue(KittyPlaceholder.cellArea(0, 0, 40, 60, 0, 0, 10, 20, 2, 3, src, dest));
        assertArrayEquals(new float[]{30, 40, 40, 60}, src, 0.001f);
        assertArrayEquals(new float[]{0, 0, 10, 20}, dest, 0.001f);
        assertFalse(KittyPlaceholder.cellArea(0, 0, 40, 60, 0, 0, 10, 20, 3, 0, src, dest));
        assertFalse(KittyPlaceholder.cellArea(0, 0, 40, 60, 0, 0, 10, 20, 0, 4, src, dest));
    }

    @Test
    public void anImageIsFittedAndCentredInItsCells() {
        float[] src = new float[4];
        float[] dest = new float[4];
        // A 20x20 image in 4x1 cells of 10x20: scaled 1:1 and centred, so columns 1 and 2 only.
        assertFalse(KittyPlaceholder.cellArea(0, 0, 20, 20, 4, 1, 10, 20, 0, 0, src, dest));
        assertTrue(KittyPlaceholder.cellArea(0, 0, 20, 20, 4, 1, 10, 20, 0, 1, src, dest));
        assertArrayEquals(new float[]{0, 0, 10, 20}, src, 0.001f);
        assertTrue(KittyPlaceholder.cellArea(0, 0, 20, 20, 4, 1, 10, 20, 0, 2, src, dest));
        assertArrayEquals(new float[]{10, 0, 20, 20}, src, 0.001f);
        assertFalse(KittyPlaceholder.cellArea(0, 0, 20, 20, 4, 1, 10, 20, 0, 3, src, dest));
    }

    @Test
    public void aCellOnTheImageEdgeShowsOnlyThePartOverTheImage() {
        float[] src = new float[4];
        float[] dest = new float[4];
        // 25 pixels wide in three 10-pixel cells, centred: x 2.5 to 27.5 of the 30.
        assertTrue(KittyPlaceholder.cellArea(0, 0, 25, 20, 0, 0, 10, 20, 0, 0, src, dest));
        assertArrayEquals(new float[]{0, 0, 7.5f, 20}, src, 0.001f);
        assertArrayEquals(new float[]{2.5f, 0, 10, 20}, dest, 0.001f);
        assertTrue(KittyPlaceholder.cellArea(0, 0, 25, 20, 0, 0, 10, 20, 0, 2, src, dest));
        assertArrayEquals(new float[]{17.5f, 0, 25, 20}, src, 0.001f);
        assertArrayEquals(new float[]{0, 0, 7.5f, 20}, dest, 0.001f);
    }
}
