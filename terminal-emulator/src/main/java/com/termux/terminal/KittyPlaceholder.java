package com.termux.terminal;

import java.util.HashMap;
import java.util.Map;

/**
 * Kitty graphics Unicode placeholders: cells of `U+10EEEE` that show a part of an image with a
 * virtual placement (`U=1`). Programs use them where they cannot place an image at a position
 * themselves, most of all inside tmux, which passes the placeholder cells through like text.
 *
 * - https://sw.kovidgoyal.net/kitty/graphics-protocol/#unicode-placeholders
 */
public final class KittyPlaceholder {

    public static final int CODE_POINT = 0x10EEEE;

    /** The combining characters that encode the numbers `0`, `1`, ... for the row, column and image id. */
    public static final int[] DIACRITICS = {
        0x0305, 0x030D, 0x030E, 0x0310, 0x0312, 0x033D, 0x033E, 0x033F, 0x0346, 0x034A,
        0x034B, 0x034C, 0x0350, 0x0351, 0x0352, 0x0357, 0x035B, 0x0363, 0x0364, 0x0365,
        0x0366, 0x0367, 0x0368, 0x0369, 0x036A, 0x036B, 0x036C, 0x036D, 0x036E, 0x036F,
        0x0483, 0x0484, 0x0485, 0x0486, 0x0487, 0x0592, 0x0593, 0x0594, 0x0595, 0x0597,
        0x0598, 0x0599, 0x059C, 0x059D, 0x059E, 0x059F, 0x05A0, 0x05A1, 0x05A8, 0x05A9,
        0x05AB, 0x05AC, 0x05AF, 0x05C4, 0x0610, 0x0611, 0x0612, 0x0613, 0x0614, 0x0615,
        0x0616, 0x0617, 0x0657, 0x0658, 0x0659, 0x065A, 0x065B, 0x065D, 0x065E, 0x06D6,
        0x06D7, 0x06D8, 0x06D9, 0x06DA, 0x06DB, 0x06DC, 0x06DF, 0x06E0, 0x06E1, 0x06E2,
        0x06E4, 0x06E7, 0x06E8, 0x06EB, 0x06EC, 0x0730, 0x0732, 0x0733, 0x0735, 0x0736,
        0x073A, 0x073D, 0x073F, 0x0740, 0x0741, 0x0743, 0x0745, 0x0747, 0x0749, 0x074A,
        0x07EB, 0x07EC, 0x07ED, 0x07EE, 0x07EF, 0x07F0, 0x07F1, 0x07F3, 0x0816, 0x0817,
        0x0818, 0x0819, 0x081B, 0x081C, 0x081D, 0x081E, 0x081F, 0x0820, 0x0821, 0x0822,
        0x0823, 0x0825, 0x0826, 0x0827, 0x0829, 0x082A, 0x082B, 0x082C, 0x082D, 0x0951,
        0x0953, 0x0954, 0x0F82, 0x0F83, 0x0F86, 0x0F87, 0x135D, 0x135E, 0x135F, 0x17DD,
        0x193A, 0x1A17, 0x1A75, 0x1A76, 0x1A77, 0x1A78, 0x1A79, 0x1A7A, 0x1A7B, 0x1A7C,
        0x1B6B, 0x1B6D, 0x1B6E, 0x1B6F, 0x1B70, 0x1B71, 0x1B72, 0x1B73, 0x1CD0, 0x1CD1,
        0x1CD2, 0x1CDA, 0x1CDB, 0x1CE0, 0x1DC0, 0x1DC1, 0x1DC3, 0x1DC4, 0x1DC5, 0x1DC6,
        0x1DC7, 0x1DC8, 0x1DC9, 0x1DCB, 0x1DCC, 0x1DD1, 0x1DD2, 0x1DD3, 0x1DD4, 0x1DD5,
        0x1DD6, 0x1DD7, 0x1DD8, 0x1DD9, 0x1DDA, 0x1DDB, 0x1DDC, 0x1DDD, 0x1DDE, 0x1DDF,
        0x1DE0, 0x1DE1, 0x1DE2, 0x1DE3, 0x1DE4, 0x1DE5, 0x1DE6, 0x1DFE, 0x20D0, 0x20D1,
        0x20D4, 0x20D5, 0x20D6, 0x20D7, 0x20DB, 0x20DC, 0x20E1, 0x20E7, 0x20E9, 0x20F0,
        0x2CEF, 0x2CF0, 0x2CF1, 0x2DE0, 0x2DE1, 0x2DE2, 0x2DE3, 0x2DE4, 0x2DE5, 0x2DE6,
        0x2DE7, 0x2DE8, 0x2DE9, 0x2DEA, 0x2DEB, 0x2DEC, 0x2DED, 0x2DEE, 0x2DEF, 0x2DF0,
        0x2DF1, 0x2DF2, 0x2DF3, 0x2DF4, 0x2DF5, 0x2DF6, 0x2DF7, 0x2DF8, 0x2DF9, 0x2DFA,
        0x2DFB, 0x2DFC, 0x2DFD, 0x2DFE, 0x2DFF, 0xA66F, 0xA67C, 0xA67D, 0xA6F0, 0xA6F1,
        0xA8E0, 0xA8E1, 0xA8E2, 0xA8E3, 0xA8E4, 0xA8E5, 0xA8E6, 0xA8E7, 0xA8E8, 0xA8E9,
        0xA8EA, 0xA8EB, 0xA8EC, 0xA8ED, 0xA8EE, 0xA8EF, 0xA8F0, 0xA8F1, 0xAAB0, 0xAAB2,
        0xAAB3, 0xAAB7, 0xAAB8, 0xAABE, 0xAABF, 0xAAC1, 0xFE20, 0xFE21, 0xFE22, 0xFE23,
        0xFE24, 0xFE25, 0xFE26, 0x10A0F, 0x10A38, 0x1D185, 0x1D186, 0x1D187, 0x1D188,
        0x1D189, 0x1D1AA, 0x1D1AB, 0x1D1AC, 0x1D1AD, 0x1D242, 0x1D243, 0x1D244
    };

    private static final Map<Integer, Integer> DIACRITIC_TO_NUMBER = new HashMap<>();
    static {
        for (int i = 0; i < DIACRITICS.length; i++) {
            DIACRITIC_TO_NUMBER.put(DIACRITICS[i], i);
        }
    }

    /** A decoded placeholder cell. */
    public static final class Cell {
        /** The image id, from the foreground colour and the third diacritic. */
        public final long imageId;
        /** The row and column of the image this cell shows. */
        public final int row;
        public final int col;
        /** The foreground colour and the most significant byte of the image id, for the next cell. */
        public final int foreColor;
        public final int idMsb;
        /** The Kitty placement id, encoded in the cell's underline color. */
        public final long placementId;
        /** The underline color used to validate inheritance from the cell to the left. */
        public final int underlineColor;

        Cell(long imageId, int row, int col, int foreColor, int idMsb, long placementId, int underlineColor) {
            this.imageId = imageId;
            this.row = row;
            this.col = col;
            this.foreColor = foreColor;
            this.idMsb = idMsb;
            this.placementId = placementId;
            this.underlineColor = underlineColor;
        }
    }

    private KittyPlaceholder() {}

    /**
     * Decode the placeholder at {@code line[start]}. Its combining characters give the row, the
     * column and the most significant byte of the image id; the foreground colour the rest of the
     * id (24 bits, or 8 bits for a 256-colour index).
     *
     * A missing diacritic is inherited from the placeholder cell directly to the left with the same
     * foreground and underline colors: a cell without any continues that row in the next column,
     * which is how programs write a whole row with diacritics on its first cell only. Otherwise it
     * is `0`.
     *
     * @param foreColor The cell's foreground color as {@code TextStyle.decodeForeColor()} gives it.
     * @param underlineColor The cell's underline color.
     * @param left The placeholder cell to the left, or null if that cell is not one.
     */
    public static Cell decode(char[] line, int start, int charsUsed, int foreColor, int underlineColor, Cell left) {
        int[] numbers = {-1, -1, -1};
        int index = start + Character.charCount(Character.codePointAt(line, start));
        for (int n = 0; n < numbers.length && index < charsUsed; n++) {
            int codePoint = Character.codePointAt(line, index);
            Integer number = DIACRITIC_TO_NUMBER.get(codePoint);
            if (number == null) break;
            numbers[n] = number;
            index += Character.charCount(codePoint);
        }
        int row = numbers[0];
        int col = numbers[1];
        int idMsb = numbers[2];
        if (left != null && left.foreColor == foreColor && left.underlineColor == underlineColor) {
            if (row < 0) {
                row = left.row;
                col = left.col + 1;
                idMsb = left.idMsb;
            } else if (col < 0) {
                if (row == left.row) {
                    col = left.col + 1;
                    idMsb = left.idMsb;
                }
            } else if (idMsb < 0 && row == left.row && col == left.col + 1) {
                idMsb = left.idMsb;
            }
        }
        row = Math.max(0, row);
        col = Math.max(0, col);
        idMsb = Math.max(0, idMsb);
        long low = ((foreColor & 0xff000000) == 0xff000000) ? (foreColor & 0x00ffffffL) : (foreColor & 0xffL);
        long placementId = (underlineColor & 0xff000000) == 0xff000000
            ? underlineColor & 0x00ffffffL
            : underlineColor < 256 ? underlineColor : 0;
        return new Cell(((long) idMsb << 24) | low, row, col, foreColor, idMsb, placementId, underlineColor);
    }

    /**
     * The part of an image one placeholder cell shows. The placement covers {@code cols} by
     * {@code rows} cells; when neither is given, as many as the image needs at its own size, and
     * when one is given, the other follows from the aspect ratio. The image is scaled to fit that
     * area, keeping its aspect ratio, and centred in it.
     *
     * @param src Set to the left, top, right and bottom of the part of the image, in its pixels.
     * @param dest Set to where that part goes, relative to the cell's top left corner.
     * @return Whether the cell shows any of the image.
     */
    public static boolean cellArea(int sx, int sy, int sw, int sh, int cols, int rows,
                            float cellWidth, float cellHeight, int row, int col,
                            float[] src, float[] dest) {
        if (sw <= 0 || sh <= 0 || cellWidth <= 0 || cellHeight <= 0) return false;
        if (cols <= 0 && rows <= 0) {
            cols = (int) Math.ceil(sw / cellWidth);
            rows = (int) Math.ceil(sh / cellHeight);
        } else if (rows <= 0) {
            rows = (int) Math.ceil(cols * cellWidth * sh / sw / cellHeight);
        } else if (cols <= 0) {
            cols = (int) Math.ceil(rows * cellHeight * sw / sh / cellWidth);
        }
        cols = Math.max(1, cols);
        rows = Math.max(1, rows);
        if (row >= rows || col >= cols) return false;

        float boxWidth = cols * cellWidth;
        float boxHeight = rows * cellHeight;
        float scale = Math.min(boxWidth / sw, boxHeight / sh);
        float imageLeft = (boxWidth - sw * scale) / 2;
        float imageTop = (boxHeight - sh * scale) / 2;
        float cellLeft = col * cellWidth;
        float cellTop = row * cellHeight;
        float left = Math.max(cellLeft, imageLeft);
        float top = Math.max(cellTop, imageTop);
        float right = Math.min(cellLeft + cellWidth, imageLeft + sw * scale);
        float bottom = Math.min(cellTop + cellHeight, imageTop + sh * scale);
        if (right <= left || bottom <= top) return false;

        src[0] = sx + (left - imageLeft) / scale;
        src[1] = sy + (top - imageTop) / scale;
        src[2] = sx + (right - imageLeft) / scale;
        src[3] = sy + (bottom - imageTop) / scale;
        dest[0] = left - cellLeft;
        dest[1] = top - cellTop;
        dest[2] = right - cellLeft;
        dest[3] = bottom - cellTop;
        return true;
    }
}
