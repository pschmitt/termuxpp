package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;

import com.termux.terminal.KittyPlaceholder;
import com.termux.terminal.TerminalBitmap;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    public enum TypefaceStyle {
        NORMAL,
        ITALIC,
        BOLD,
        BOLD_ITALIC
    }

    final int mTextSize;
    final Typeface mTypeface;
    private final Typeface[] mTypefaceByStyle = new Typeface[4];
    private final Paint mTextPaint = new Paint();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;

    private final float[] asciiMeasures = new float[127];

    public TerminalRenderer(int textSize, Typeface typeface) {
        this(textSize, typeface, null, null, null);
    }

    public TerminalRenderer(int textSize, Typeface normalTypeface, Typeface italicTypeface,
                            Typeface boldTypeface, Typeface boldItalicTypeface) {
        mTextSize = textSize;
        mTypeface = normalTypeface != null ? normalTypeface : Typeface.MONOSPACE;
        mTypefaceByStyle[TypefaceStyle.NORMAL.ordinal()] = mTypeface;
        mTypefaceByStyle[TypefaceStyle.ITALIC.ordinal()] = italicTypeface;
        mTypefaceByStyle[TypefaceStyle.BOLD.ordinal()] = boldTypeface;
        mTypefaceByStyle[TypefaceStyle.BOLD_ITALIC.ordinal()] = boldItalicTypeface;

        mTextPaint.setTypeface(mTypeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    public Typeface getTypeface(TypefaceStyle style) {
        return mTypefaceByStyle[style.ordinal()];
    }

    private static final int KITTY_UNICODE_PLACEHOLDER = KittyPlaceholder.CODE_POINT;

    private static final class BitmapDrawOp {
        final Bitmap mBitmap;
        final Rect mSrcRect;
        final RectF mDestRect;
        final int mZIndex;

        BitmapDrawOp(Bitmap bitmap, Rect srcRect, RectF destRect, int zIndex) {
            mBitmap = bitmap;
            mSrcRect = srcRect;
            mDestRect = destRect;
            mZIndex = zIndex;
        }
    }

    private static final Comparator<BitmapDrawOp> BITMAP_Z_ORDER = (a, b) -> Integer.compare(a.mZIndex, b.mZIndex);

    /**
     * Kitty images with a z-index below this are drawn under the cells with a non-default
     * background color too; images with a negative z-index from it up are drawn over the
     * background colors but under the text.
     */
    private static final int KITTY_Z_INDEX__BELOW_BACKGROUNDS = Integer.MIN_VALUE / 2;

    /** {@link #drawTextRun} draws the backgrounds, the cursor and the text of a run. */
    private static final int DRAW_PASS__ALL = 0;
    /** {@link #drawTextRun} draws only the non-default backgrounds of a run. */
    private static final int DRAW_PASS__BACKGROUNDS = 1;
    /** {@link #drawTextRun} draws only the cursor and the text of a run. */
    private static final int DRAW_PASS__TEXT = 2;

    /** The current pass of drawing the text rows, one of the `DRAW_PASS__*` values. */
    private int mDrawPass = DRAW_PASS__ALL;

    private static void drawBitmapOps(Canvas canvas, List<BitmapDrawOp> ops) {
        if (ops == null) return;
        if (ops.size() > 1) Collections.sort(ops, BITMAP_Z_ORDER);
        for (BitmapDrawOp op : ops) {
            // The canvas of a view throws for a larger one
            if (op.mBitmap.getByteCount() > TerminalBitmap.MAX_BITMAP_SIZE) continue;
            canvas.drawBitmap(op.mBitmap, op.mSrcRect, op.mDestRect, null);
        }
    }

    /** The part of a kitty image a Unicode placeholder cell shows, or null if it shows none. */
    private BitmapDrawOp buildVirtualPlaceholderDrawOp(TerminalEmulator emulator, KittyPlaceholder.Cell cell,
                                                       float left, float top) {
        if (cell.imageId <= 0) return null;
        TerminalEmulator.KittyVirtualPlacement vp = emulator.getKittyVirtualPlacement(cell.imageId, cell.placementId);
        if (vp == null) return null;
        Bitmap bmp = emulator.getKittyImageBitmap(cell.imageId);
        if (bmp == null) return null;

        int imgSx = Math.max(0, vp.mSourceX);
        int imgSy = Math.max(0, vp.mSourceY);
        int imgSw = vp.mSourceWidth > 0 ? Math.min(vp.mSourceWidth, bmp.getWidth() - imgSx) : (bmp.getWidth() - imgSx);
        int imgSh = vp.mSourceHeight > 0 ? Math.min(vp.mSourceHeight, bmp.getHeight() - imgSy) : (bmp.getHeight() - imgSy);
        float[] src = new float[4];
        float[] dest = new float[4];
        if (!KittyPlaceholder.cellArea(imgSx, imgSy, imgSw, imgSh, vp.mCols, vp.mRows,
                mFontWidth, mFontLineSpacing, cell.row, cell.col, src, dest)) {
            return null;
        }
        Rect srcRect = new Rect((int) Math.floor(src[0]), (int) Math.floor(src[1]),
            (int) Math.ceil(src[2]), (int) Math.ceil(src[3]));
        float x = left + vp.mOffsetX;
        float y = top + vp.mOffsetY;
        RectF destRect = new RectF(x + dest[0], y + dest[1], x + dest[2], y + dest[3]);
        return new BitmapDrawOp(bmp, srcRect, destRect, vp.mZIndex);
    }

    /** Keep the top left of {@code origin} and the origin stored for {@code key}. */
    private static void mergePlaceholderOrigin(Map<String, int[]> origins, String key, int[] origin) {
        int[] existing = origins.get(key);
        if (existing == null) {
            origins.put(key, origin.clone());
        } else {
            existing[0] = Math.min(existing[0], origin[0]);
            existing[1] = Math.min(existing[1], origin[1]);
        }
    }

    /**
     * Draw a floating kitty placement relative to the placeholders of the virtual placement it
     * descends from, or nothing if they are not on the screen.
     */
    private BitmapDrawOp buildFloatingPlacementDrawOp(TerminalEmulator emulator,
                                                      TerminalEmulator.KittyFloatingPlacement placement,
                                                      TerminalEmulator.KittyPlaceholderOrigins origins) {
        int[] origin = emulator.resolveKittyFloatingOrigin(placement, origins);
        if (origin == null) return null;
        int[] geometry = emulator.getKittyFloatingPlacementGeometry(placement);
        if (geometry == null) return null;
        Bitmap bitmap = emulator.getKittyImageBitmap(placement.mImageId);
        if (bitmap == null) return null;
        Rect srcRect = new Rect(geometry[0], geometry[1], geometry[0] + geometry[2], geometry[1] + geometry[3]);
        float left = origin[1] * mFontWidth + placement.mOffsetX;
        float top = mFontLineSpacingAndAscent + origin[0] * mFontLineSpacing + placement.mOffsetY;
        return new BitmapDrawOp(bitmap, srcRect, new RectF(left, top, left + geometry[4], top + geometry[5]),
            placement.mZIndex);
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        List<TerminalEmulator.ImagePlacement> placements = mEmulator.getImagePlacements(topRow);
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int endRow = topRow + mEmulator.mRows;
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        List<BitmapDrawOp> backgroundBitmaps = null;
        List<BitmapDrawOp> foregroundBitmaps = null;
        // The top left cells of the placeholders of the virtual placements on the screen, which
        // position the floating placements, keyed by `imageId:placementId` and `imageId:*`.
        final Map<String, int[]> placeholderOrigins = mEmulator.hasKittyFloatingPlacements() ? new HashMap<>() : null;

        for (TerminalEmulator.ImagePlacement image : placements) {
            float left = image.column * mFontWidth + image.offsetX;
            float top = mFontLineSpacingAndAscent + image.row * mFontLineSpacing + image.offsetY;
            BitmapDrawOp op = new BitmapDrawOp(image.bitmap, image.source,
                new RectF(left, top, left + image.width, top + image.height), image.z);
            if (image.z < 0) {
                if (backgroundBitmaps == null) backgroundBitmaps = new ArrayList<>();
                backgroundBitmaps.add(op);
            } else {
                if (foregroundBitmaps == null) foregroundBitmaps = new ArrayList<>();
                foregroundBitmaps.add(op);
            }
        }

        float heightOffset = mFontLineSpacingAndAscent;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;
            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();
            int currentCharIndex = 0;
            // The placeholder cell to the left, whose row, column and image id a cell may inherit.
            KittyPlaceholder.Cell leftPlaceholder = null;
            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final long style = lineObject.getStyle(column);
                if (TextStyle.isTerminalBitmap(style)) {
                    leftPlaceholder = null;
                    TerminalBitmap tb = screen.getTerminalBitmap(style);
                    Bitmap bitmap = tb != null ? tb.getActiveBitmap() : null;
                    int runStartCol = column;
                    int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    int bitmapY = TextStyle.getTerminalBitmapY(style);
                    int bitmapStartX = TextStyle.getTerminalBitmapX(style);
                    int bitmapEndX = bitmapStartX;

                    column += 1;
                    currentCharIndex += charsForCodePoint;

                    // Batch contiguous cells belonging to the same bitmap row into one drawBitmap() op
                    // (adapted from upstream termux/termux-app#5375).
                    while (column < columns) {
                        long nextStyle = lineObject.getStyle(column);
                        if (!TextStyle.isTerminalBitmap(nextStyle)
                            || TextStyle.getTerminalBitmapNum(nextStyle) != bitmapNum
                            || TextStyle.getTerminalBitmapY(nextStyle) != bitmapY
                            || TextStyle.getTerminalBitmapX(nextStyle) != bitmapEndX + 1) {
                            break;
                        }
                        bitmapEndX += 1;
                        currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                        column += 1;
                    }

                    if (bitmap != null) {
                        int zIndex = tb.getKittyZIndex();
                        int offsetX = tb.getKittyOffsetX();
                        int offsetY = tb.getKittyOffsetY();
                        int runCells = column - runStartCol;
                        float left = runStartCol * mFontWidth + offsetX;
                        float top = heightOffset - mFontLineSpacing + offsetY;
                        Rect bitmapSrcRect = screen.getSixelRect(tb, bitmapStartX, bitmapEndX, bitmapY);
                        RectF bitmapDestRect = new RectF(left, top, left + runCells * mFontWidth, top + mFontLineSpacing);
                        BitmapDrawOp op = new BitmapDrawOp(bitmap, bitmapSrcRect, bitmapDestRect, zIndex);
                        if (zIndex < 0) {
                            if (backgroundBitmaps == null) backgroundBitmaps = new ArrayList<>();
                            backgroundBitmaps.add(op);
                        } else {
                            if (foregroundBitmaps == null) foregroundBitmaps = new ArrayList<>();
                            foregroundBitmaps.add(op);
                        }
                    }
                    continue;
                } else if (codePoint == KITTY_UNICODE_PLACEHOLDER) {
                    float left = column * mFontWidth;
                    float top = heightOffset - mFontLineSpacing;
                    KittyPlaceholder.Cell cell = KittyPlaceholder.decode(line, currentCharIndex, charsUsedInLine,
                        TextStyle.decodeForeColor(style), screen.getUnderlineColorAt(row, column), leftPlaceholder);
                    leftPlaceholder = cell;
                    if (placeholderOrigins != null && cell.imageId > 0) {
                        int[] origin = new int[] {row - topRow - cell.row, column - cell.col};
                        mergePlaceholderOrigin(placeholderOrigins, cell.imageId + ":" + cell.placementId, origin);
                        mergePlaceholderOrigin(placeholderOrigins, cell.imageId + ":*", origin);
                    }
                    BitmapDrawOp op = buildVirtualPlaceholderDrawOp(mEmulator, cell, left, top);
                    if (op != null) {
                        if (op.mZIndex < 0) {
                            if (backgroundBitmaps == null) backgroundBitmaps = new ArrayList<>();
                            backgroundBitmaps.add(op);
                        } else {
                            if (foregroundBitmaps == null) foregroundBitmaps = new ArrayList<>();
                            foregroundBitmaps.add(op);
                        }
                    }
                    column += 1;
                    currentCharIndex += charsForCodePoint;
                    while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                        currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                    }
                    continue;
                }
                leftPlaceholder = null;
                column += Math.max(1, WcWidth.width(codePoint));
                currentCharIndex += charsForCodePoint;
                while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                    currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                }
            }
        }

        if (placeholderOrigins != null && !placeholderOrigins.isEmpty()) {
            TerminalEmulator.KittyPlaceholderOrigins origins = (imageId, placementId) ->
                placeholderOrigins.get(imageId + ":" + (placementId == 0 ? "*" : placementId));
            for (TerminalEmulator.KittyFloatingPlacement placement : mEmulator.getKittyFloatingPlacements()) {
                BitmapDrawOp op = buildFloatingPlacementDrawOp(mEmulator, placement, origins);
                if (op == null) continue;
                if (op.mZIndex < 0) {
                    if (backgroundBitmaps == null) backgroundBitmaps = new ArrayList<>();
                    backgroundBitmaps.add(op);
                } else {
                    if (foregroundBitmaps == null) foregroundBitmaps = new ArrayList<>();
                    foregroundBitmaps.add(op);
                }
            }
        }

        // Images with a negative z-index go under the text: those far below zero also under the
        // non-default background colors of the cells, the others over them. The rows are drawn
        // in two passes, backgrounds and then text, only if there are images between them.
        List<BitmapDrawOp> belowTextBitmaps = null;
        if (backgroundBitmaps != null) {
            for (Iterator<BitmapDrawOp> it = backgroundBitmaps.iterator(); it.hasNext(); ) {
                BitmapDrawOp op = it.next();
                if (op.mZIndex >= KITTY_Z_INDEX__BELOW_BACKGROUNDS) {
                    if (belowTextBitmaps == null) belowTextBitmaps = new ArrayList<>();
                    belowTextBitmaps.add(op);
                    it.remove();
                }
            }
        }
        drawBitmapOps(canvas, backgroundBitmaps);

        final int[] drawPasses = belowTextBitmaps == null ?
            new int[] {DRAW_PASS__ALL} : new int[] {DRAW_PASS__BACKGROUNDS, DRAW_PASS__TEXT};
        for (int drawPass : drawPasses) {
            mDrawPass = drawPass;
            if (drawPass == DRAW_PASS__TEXT) drawBitmapOps(canvas, belowTextBitmaps);
            heightOffset = mFontLineSpacingAndAscent;
            for (int row = topRow; row < endRow; row++) {
                heightOffset += mFontLineSpacing;

                final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
                int selx1 = -1, selx2 = -1;
                if (row >= selectionY1 && row <= selectionY2) {
                    if (row == selectionY1) selx1 = selectionX1;
                    selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
                }

                TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
                final char[] line = lineObject.mText;
                final int charsUsedInLine = lineObject.getSpaceUsed();

                long lastRunStyle = 0;
                boolean lastRunInsideCursor = false;
                boolean lastRunInsideSelection = false;
                int lastRunStartColumn = -1;
                int lastRunStartIndex = 0;
                boolean lastRunFontWidthMismatch = false;
                int currentCharIndex = 0;
                float measuredWidthForRun = 0.f;

                for (int column = 0; column < columns; ) {
                    final char charAtIndex = line[currentCharIndex];
                    final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                    final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                    final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                    final long style = lineObject.getStyle(column);
                    if (TextStyle.isTerminalBitmap(style) || codePoint == KITTY_UNICODE_PLACEHOLDER) {
                        // The text run that is pending must be drawn before skipping the bitmap/placeholder cell.
                        if (lastRunStartColumn >= 0 && column > lastRunStartColumn) {
                            final int columnWidthSinceLastRun = column - lastRunStartColumn;
                            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                            boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                                lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                                cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                        }

                        column += 1;
                        currentCharIndex += charsForCodePoint;
                        if (codePoint == KITTY_UNICODE_PLACEHOLDER) {
                            while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                                currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                            }
                        }
                        // The next text run starts after the cell of the bitmap, both in columns and in
                        // the characters of the line.
                        measuredWidthForRun = 0.f;
                        lastRunStyle = 0;
                        lastRunInsideCursor = false;
                        lastRunInsideSelection = false;
                        lastRunStartColumn = column;
                        lastRunStartIndex = currentCharIndex;
                        lastRunFontWidthMismatch = false;
                        continue;
                    }
                    final int codePointWcWidth = WcWidth.width(codePoint);
                    final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                    final boolean insideSelection = column >= selx1 && column <= selx2;

                    // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                    // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                    // smileys which android font renders as wide.
                    // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                    final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                        currentCharIndex, charsForCodePoint);
                    final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                    if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                        if (column == 0 || column == lastRunStartColumn) {
                            // Skip first column as there is nothing to draw, just record the current style.
                        } else {
                            final int columnWidthSinceLastRun = column - lastRunStartColumn;
                            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                            int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                            boolean invertCursorTextColor = false;
                            if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                                invertCursorTextColor = true;
                            }
                            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                                lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                                cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                        }
                        measuredWidthForRun = 0.f;
                        lastRunStyle = style;
                        lastRunInsideCursor = insideCursor;
                        lastRunInsideSelection = insideSelection;
                        lastRunStartColumn = column;
                        lastRunStartIndex = currentCharIndex;
                        lastRunFontWidthMismatch = fontWidthMismatch;
                    }
                    measuredWidthForRun += measuredCodePointWidth;
                    column += codePointWcWidth;
                    currentCharIndex += charsForCodePoint;
                    while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
                        // Eat combining chars so that they are treated as part of the last non-combining code point,
                        // instead of e.g. being considered inside the cursor in the next run.
                        currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
                    }
                }

                final int columnWidthSinceLastRun = columns - lastRunStartColumn;
                final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                int cursorColor = lastRunInsideCursor ? mEmulator.mColors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR] : 0;
                boolean invertCursorTextColor = false;
                if (lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK) {
                    invertCursorTextColor = true;
                }
                if (columnWidthSinceLastRun > 0) {
                    drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                        measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                }
            }
        }
        mDrawPass = DRAW_PASS__ALL;

        drawBitmapOps(canvas, foregroundBitmaps);
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND] && mDrawPass != DRAW_PASS__TEXT) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (mDrawPass == DRAW_PASS__BACKGROUNDS) {
            if (savedMatrix) canvas.restore();
            return;
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.f;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= (((right - left) * 3) / 4.f);
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            prepareStyleOrFallback(bold, italic);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
            } else {
                canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, mTextPaint);
            }
            if (bold || italic) prepareStyleOrFallback(false, false);
        }

        if (savedMatrix) canvas.restore();
    }

    private void prepareStyleOrFallback(boolean bold, boolean italic) {
        Typeface italicTypeface = mTypefaceByStyle[TypefaceStyle.ITALIC.ordinal()];
        Typeface boldTypeface = mTypefaceByStyle[TypefaceStyle.BOLD.ordinal()];
        Typeface boldItalicTypeface = mTypefaceByStyle[TypefaceStyle.BOLD_ITALIC.ordinal()];

        if (bold && italic) {
            if (boldItalicTypeface != null) {
                mTextPaint.setTypeface(boldItalicTypeface);
                mTextPaint.setFakeBoldText(false);
                mTextPaint.setTextSkewX(0.f);
            } else if (italicTypeface != null) {
                mTextPaint.setTypeface(italicTypeface);
                mTextPaint.setFakeBoldText(true);
                mTextPaint.setTextSkewX(0.f);
            } else if (boldTypeface != null) {
                mTextPaint.setTypeface(boldTypeface);
                mTextPaint.setFakeBoldText(false);
                mTextPaint.setTextSkewX(-0.35f);
            } else {
                mTextPaint.setTypeface(mTypeface);
                mTextPaint.setFakeBoldText(true);
                mTextPaint.setTextSkewX(-0.35f);
            }
        } else if (italic) {
            if (italicTypeface != null) {
                mTextPaint.setTypeface(italicTypeface);
                mTextPaint.setTextSkewX(0.f);
            } else {
                mTextPaint.setTypeface(mTypeface);
                mTextPaint.setTextSkewX(-0.35f);
            }
            mTextPaint.setFakeBoldText(false);
        } else if (bold) {
            if (boldTypeface != null) {
                mTextPaint.setTypeface(boldTypeface);
                mTextPaint.setFakeBoldText(false);
            } else {
                mTextPaint.setTypeface(mTypeface);
                mTextPaint.setFakeBoldText(true);
            }
            mTextPaint.setTextSkewX(0.f);
        } else {
            mTextPaint.setTypeface(mTypeface);
            mTextPaint.setFakeBoldText(false);
            mTextPaint.setTextSkewX(0.f);
        }
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}
