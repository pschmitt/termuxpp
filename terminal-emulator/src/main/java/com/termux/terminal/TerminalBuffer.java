package com.termux.terminal;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;

import android.graphics.Bitmap;
import android.graphics.Rect;

import android.os.SystemClock;

/**
 * A circular buffer of {@link TerminalRow}:s which keeps notes about what is visible on a logical screen and the scroll
 * history.
 * <p>
 * See {@link #externalToInternalRow(int)} for how to map from logical screen rows to array indices.
 */
public final class TerminalBuffer {

    public static final String LOG_TAG = "TerminalBuffer";



    private TerminalSessionClient mClient;

    TerminalRow[] mLines;
    /** The length of {@link #mLines}. */
    int mTotalRows;
    /** The number of rows and columns visible on the screen. */
    int mScreenRows, mColumns;
    /** The number of rows kept in history. */
    private int mActiveTranscriptRows = 0;
    /** The index in the circular buffer where the visible screen starts. */
    private int mScreenFirstRow = 0;
    interface SnapshotLoader {
        void load(int externalRow);
    }
    private SnapshotLoader mSnapshotLoader;


    /**
     * The {@link TerminalSixel} if a sixel command is being processed, from which the final
     * {@link TerminalBitmap} is created.
     */
    private TerminalSixel mTerminalSixel;


    /** The map for bitmap number to the {@link TerminalBitmap} loaded in the terminal. */
    private final HashMap<Integer, TerminalBitmap> mTerminalBitmaps;

    /** The time since last garbage collection for all the {@link TerminalBitmap} that are loaded in the terminal. */
    private long mTerminalBitmapsLastGC;

    /**
     * The bitmap number start for {@link #mTerminalBitmaps} keys.
     *
     * The bitmap number and coordinates are encoded in the `long` {@link TerminalRow#mStyle} for
     * the `TerminalRow` character of a column by
     * {@link TerminalBitmap#buildOrThrow(TerminalBuffer, int, Bitmap, int, int, int, int)} by
     * getting encoded value from {@link TextStyle#encodeTerminalBitmap(int, int, int)}.
     * The `TerminalRenderer.render()` then checks during rendering terminal output whether a
     * character at a row/coloumn index is a bitmap instead of text by calling
     * `TextStyle.isTerminalBitmap()`.
     */
    public static final int TERMINAL_BITMAP__NUM_START = 0;

    /**
     * The bitmap number end for {@link #mTerminalBitmaps} keys.
     */
    public static final int TERMINAL_BITMAP__NUM_END = Integer.MAX_VALUE;

    /** The max number of spans that {@link #getHyperlinkSpans()} returns. */
    public static final int MAX_HYPERLINK_SPANS = 2000;

    /** The max number of rows that are joined to get the label of a hyperlink. */
    private static final int MAX_HYPERLINK_LABEL_ROWS = 64;

    /** The `OSC 8` hyperlinks that the cells of {@link #mLines} refer to by id. */
    private final TerminalHyperlinkRegistry mHyperlinks = new TerminalHyperlinkRegistry();
    /** The last link for which {@link #internHyperlink(TerminalHyperlink)} was called, and its id (`0` if it did not fit). */
    private TerminalHyperlink mLastInternedHyperlink;
    private int mLastInternedHyperlinkId;
    /** Number of times a full table is not pruned again, so that a flood of links does not rescan all cells for each of them. */
    private int mHyperlinkPruneBackoff;




    public TerminalBuffer(int columns, int totalRows, int screenRows) {
        this(null, columns, totalRows, screenRows);
    }

    /**
     * Create a transcript screen.
     *
     * @param client    the {@link TerminalSessionClient}.
     * @param columns    the width of the screen in characters.
     * @param totalRows  the height of the entire text area, in rows of text.
     * @param screenRows the height of just the screen, not including the transcript that holds lines that have scrolled off
     *                   the top of the screen.
     */
    public TerminalBuffer(TerminalSessionClient client, int columns, int totalRows, int screenRows) {
        mClient = client;

        mColumns = columns;
        mTotalRows = totalRows;
        mScreenRows = screenRows;
        mLines = new TerminalRow[totalRows];

        blockSet(0, 0, columns, screenRows, ' ', TextStyle.NORMAL);
        mTerminalBitmaps = new HashMap<>();
        mTerminalBitmapsLastGC = SystemClock.uptimeMillis();
    }



    public TerminalSessionClient getClient() {
        return mClient;
    }


    public String getTranscriptText() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows).trim();
    }

    public String getTranscriptTextWithoutJoinedLines() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows, false).trim();
    }

    public String getTranscriptTextWithFullLinesJoined() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows, true, true).trim();
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2) {
        return getSelectedText(selX1, selY1, selX2, selY2, true);
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines) {
        return getSelectedText(selX1, selY1, selX2, selY2, joinBackLines, false);
    }

    public String getSelectedText(int selX1, int selY1, int selX2, int selY2, boolean joinBackLines, boolean joinFullLines) {
        final StringBuilder builder = new StringBuilder();
        final int columns = mColumns;

        if (selY1 < -getActiveTranscriptRows()) selY1 = -getActiveTranscriptRows();
        if (selY2 >= mScreenRows) selY2 = mScreenRows - 1;

        for (int row = selY1; row <= selY2; row++) {
            int x1 = (row == selY1) ? selX1 : 0;
            int x2;
            if (row == selY2) {
                x2 = selX2 + 1;
                if (x2 > columns) x2 = columns;
            } else {
                x2 = columns;
            }
            TerminalRow lineObject = allocateFullLineIfNecessary(externalToInternalRow(row));
            int x1Index = lineObject.findStartOfColumn(x1);
            int x2Index = (x2 < mColumns) ? lineObject.findStartOfColumn(x2) : lineObject.getSpaceUsed();
            if (x2Index == x1Index) {
                // Selected the start of a wide character.
                x2Index = lineObject.findStartOfColumn(x2 + 1);
            }
            char[] line = lineObject.mText;
            int lastPrintingCharIndex = -1;
            int i;
            boolean rowLineWrap = getLineWrap(row);
            if (rowLineWrap && x2 == columns) {
                // If the line was wrapped, we shouldn't lose trailing space:
                lastPrintingCharIndex = x2Index - 1;
            } else {
                for (i = x1Index; i < x2Index; ++i) {
                    char c = line[i];
                    if (c != ' ') lastPrintingCharIndex = i;
                }
            }

            int len = lastPrintingCharIndex - x1Index + 1;
            if (lastPrintingCharIndex != -1 && len > 0)
                builder.append(line, x1Index, len);

            boolean lineFillsWidth = lastPrintingCharIndex == x2Index - 1;
            if ((!joinBackLines || !rowLineWrap) && (!joinFullLines || !lineFillsWidth)
                && row < selY2 && row < mScreenRows - 1) builder.append('\n');
        }
        return builder.toString();
    }

    public String getWordAtLocation(int x, int y) {
        // Set y1 and y2 to the lines where the wrapped line starts and ends.
        // I.e. if a line that is wrapped to 3 lines starts at line 4, and this
        // is called with y=5, then y1 would be set to 4 and y2 would be set to 6.
        int y1 = y;
        int y2 = y;
        while (y1 > 0 && !getSelectedText(0, y1 - 1, mColumns, y, true, true).contains("\n")) {
            y1--;
        }
        while (y2 < mScreenRows && !getSelectedText(0, y, mColumns, y2 + 1, true, true).contains("\n")) {
            y2++;
        }

        // Get the text for the whole wrapped line
        String text = getSelectedText(0, y1, mColumns, y2, true, true);
        // The index of x in text
        int textOffset = (y - y1) * mColumns + x;

        if (textOffset >= text.length()) {
          // The click was to the right of the last word on the line, so
          // there's no word to return
          return "";
        }

        // Set x1 and x2 to the indices of the last space before x and the
        // first space after x in text respectively
        int x1 = text.lastIndexOf(' ', textOffset);
        int x2 = text.indexOf(' ', textOffset);
        if (x2 == -1) {
            x2 = text.length();
        }

        if (x1 == x2) {
          // The click was on a space, so there's no word to return
          return "";
        }
        return text.substring(x1 + 1, x2);
    }

    void setSnapshotLoader(SnapshotLoader loader) {
        mSnapshotLoader = loader;
    }

    void setSnapshotHistoryRows(int rows) {
        mActiveTranscriptRows = Math.min(rows, mTotalRows - mScreenRows);
    }

    public int getActiveTranscriptRows() {
        return mActiveTranscriptRows;
    }

    public int getActiveRows() {
        return mActiveTranscriptRows + mScreenRows;
    }

    /**
     * Convert a row value from the public external coordinate system to our internal private coordinate system.
     *
     * <pre>
     * - External coordinate system: -mActiveTranscriptRows to mScreenRows-1, with the screen being 0..mScreenRows-1.
     * - Internal coordinate system: the mScreenRows lines starting at mScreenFirstRow comprise the screen, while the
     *   mActiveTranscriptRows lines ending at mScreenFirstRow-1 form the transcript (as a circular buffer).
     *
     * External ↔ Internal:
     *
     * [ ...                            ]     [ ...                                     ]
     * [ -mActiveTranscriptRows         ]     [ mScreenFirstRow - mActiveTranscriptRows ]
     * [ ...                            ]     [ ...                                     ]
     * [ 0 (visible screen starts here) ]  ↔  [ mScreenFirstRow                         ]
     * [ ...                            ]     [ ...                                     ]
     * [ mScreenRows-1                  ]     [ mScreenFirstRow + mScreenRows-1         ]
     * </pre>
     *
     * @param externalRow a row in the external coordinate system.
     * @return The row corresponding to the input argument in the private coordinate system.
     */
    public int externalToInternalRow(int externalRow) {
        if (externalRow < -mActiveTranscriptRows || externalRow > mScreenRows)
            throw new IllegalArgumentException("extRow=" + externalRow + ", mScreenRows=" + mScreenRows + ", mActiveTranscriptRows=" + mActiveTranscriptRows);
        final int internalRow = mScreenFirstRow + externalRow;
        return (internalRow < 0) ? (mTotalRows + internalRow) : (internalRow % mTotalRows);
    }

    public void setLineWrap(int row) {
        mLines[externalToInternalRow(row)].mLineWrap = true;
    }

    public boolean getLineWrap(int row) {
        return allocateFullLineIfNecessary(externalToInternalRow(row)).mLineWrap;
    }

    public void clearLineWrap(int row) {
        mLines[externalToInternalRow(row)].mLineWrap = false;
    }

    /**
     * Resize the screen which this transcript backs. Currently, this only works if the number of columns does not
     * change or the rows expand (that is, it only works when shrinking the number of rows).
     *
     * @param newColumns The number of columns the screen should have.
     * @param newRows    The number of rows the screen should have.
     * @param cursor     An int[2] containing the (column, row) cursor location.
     */
    public void resize(int newColumns, int newRows, int newTotalRows, int[] cursor, long currentStyle, boolean altScreen) {
        // newRows > mTotalRows should not normally happen since mTotalRows is TRANSCRIPT_ROWS (10000):
        if (newColumns == mColumns && newRows <= mTotalRows) {
            // Fast resize where just the rows changed.
            int shiftDownOfTopRow = mScreenRows - newRows;
            if (shiftDownOfTopRow > 0 && shiftDownOfTopRow < mScreenRows) {
                // Shrinking. Check if we can skip blank rows at bottom below cursor.
                for (int i = mScreenRows - 1; i > 0; i--) {
                    if (cursor[1] >= i) break;
                    int r = externalToInternalRow(i);
                    if (mLines[r] == null || mLines[r].isBlank()) {
                        if (--shiftDownOfTopRow == 0) break;
                    }
                }
            } else if (shiftDownOfTopRow < 0) {
                // Negative shift down = expanding. Only move screen up if there is transcript to show:
                int actualShift = Math.max(shiftDownOfTopRow, -mActiveTranscriptRows);
                if (shiftDownOfTopRow != actualShift) {
                    // The new lines revealed by the resizing are not all from the transcript. Blank the below ones.
                    for (int i = 0; i < actualShift - shiftDownOfTopRow; i++)
                        allocateFullLineIfNecessary((mScreenFirstRow + mScreenRows + i) % mTotalRows).clear(currentStyle);
                    shiftDownOfTopRow = actualShift;
                }
            }
            mScreenFirstRow += shiftDownOfTopRow;
            mScreenFirstRow = (mScreenFirstRow < 0) ? (mScreenFirstRow + mTotalRows) : (mScreenFirstRow % mTotalRows);
            mTotalRows = newTotalRows;
            mActiveTranscriptRows = altScreen ? 0 : Math.max(0, mActiveTranscriptRows + shiftDownOfTopRow);
            cursor[1] -= shiftDownOfTopRow;
            mScreenRows = newRows;
        } else {
            // Copy away old state and update new:
            TerminalRow[] oldLines = mLines;
            mLines = new TerminalRow[newTotalRows];
            for (int i = 0; i < newTotalRows; i++)
                mLines[i] = new TerminalRow(newColumns, currentStyle);

            final int oldActiveTranscriptRows = mActiveTranscriptRows;
            final int oldScreenFirstRow = mScreenFirstRow;
            final int oldScreenRows = mScreenRows;
            final int oldTotalRows = mTotalRows;
            mTotalRows = newTotalRows;
            mScreenRows = newRows;
            mActiveTranscriptRows = mScreenFirstRow = 0;
            mColumns = newColumns;

            int newCursorRow = -1;
            int newCursorColumn = -1;
            int oldCursorRow = cursor[1];
            int oldCursorColumn = cursor[0];
            boolean newCursorPlaced = false;

            int currentOutputExternalRow = 0;
            int currentOutputExternalColumn = 0;

            // Loop over every character in the initial state.
            // Blank lines should be skipped only if at end of transcript (just as is done in the "fast" resize), so we
            // keep track how many blank lines we have skipped if we later on find a non-blank line.
            int skippedBlankLines = 0;
            for (int externalOldRow = -oldActiveTranscriptRows; externalOldRow < oldScreenRows; externalOldRow++) {
                // Do what externalToInternalRow() does but for the old state:
                int internalOldRow = oldScreenFirstRow + externalOldRow;
                internalOldRow = (internalOldRow < 0) ? (oldTotalRows + internalOldRow) : (internalOldRow % oldTotalRows);

                TerminalRow oldLine = oldLines[internalOldRow];
                boolean cursorAtThisRow = externalOldRow == oldCursorRow;
                // The cursor may only be on a non-null line, which we should not skip:
                if (oldLine == null || (!(!newCursorPlaced && cursorAtThisRow)) && oldLine.isBlank()) {
                    skippedBlankLines++;
                    continue;
                } else if (skippedBlankLines > 0) {
                    // After skipping some blank lines we encounter a non-blank line. Insert the skipped blank lines.
                    for (int i = 0; i < skippedBlankLines; i++) {
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            scrollDownOneLine(0, mScreenRows, currentStyle);
                        } else {
                            currentOutputExternalRow++;
                        }
                        currentOutputExternalColumn = 0;
                    }
                    skippedBlankLines = 0;
                }

                int lastNonSpaceIndex = 0;
                boolean justToCursor = false;
                if (cursorAtThisRow || oldLine.mLineWrap) {
                    // Take the whole line, either because of cursor on it, or if line wrapping.
                    lastNonSpaceIndex = oldLine.getSpaceUsed();
                    if (cursorAtThisRow) justToCursor = true;
                } else {
                    for (int i = 0; i < oldLine.getSpaceUsed(); i++)
                        // NEWLY INTRODUCED BUG! Should not index oldLine.mStyle with char indices
                        if (oldLine.mText[i] != ' '/* || oldLine.mStyle[i] != currentStyle */)
                            lastNonSpaceIndex = i + 1;
                }

                int currentOldCol = 0;
                long styleAtCol = 0;
                for (int i = 0; i < lastNonSpaceIndex; i++) {
                    // Note that looping over java character, not cells.
                    char c = oldLine.mText[i];
                    int codePoint = (Character.isHighSurrogate(c)) ? Character.toCodePoint(c, oldLine.mText[++i]) : c;
                    int displayWidth = WcWidth.width(codePoint);
                    // Use the last style if this is a zero-width character:
                    if (displayWidth > 0) styleAtCol = oldLine.getStyle(currentOldCol);

                    // Line wrap as necessary, except for terminal bitmap cells which stay grid-aligned
                    // and are clipped at the right margin instead of splitting multi-row images apart.
                    if (TextStyle.isTerminalBitmap(styleAtCol)) {
                        if (currentOutputExternalColumn + displayWidth <= mColumns) {
                            setChar(currentOutputExternalColumn, currentOutputExternalRow, codePoint, styleAtCol);
                            currentOutputExternalColumn += displayWidth;
                        }
                        if (oldCursorRow == externalOldRow && oldCursorColumn == currentOldCol) {
                            newCursorColumn = Math.min(currentOutputExternalColumn, Math.max(0, mColumns - 1));
                            newCursorRow = currentOutputExternalRow;
                            newCursorPlaced = true;
                        }
                        currentOldCol += displayWidth;
                        if (justToCursor && newCursorPlaced) break;
                        continue;
                    }

                    if (currentOutputExternalColumn + displayWidth > mColumns) {
                        setLineWrap(currentOutputExternalRow);
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--;
                            scrollDownOneLine(0, mScreenRows, currentStyle);
                        } else {
                            currentOutputExternalRow++;
                        }
                        currentOutputExternalColumn = 0;
                    }

                    int offsetDueToCombiningChar = ((displayWidth <= 0 && currentOutputExternalColumn > 0) ? 1 : 0);
                    int outputColumn = currentOutputExternalColumn - offsetDueToCombiningChar;
                    setChar(outputColumn, currentOutputExternalRow, codePoint, styleAtCol);
                    if (displayWidth > 0) {
                        TerminalRow newLine = mLines[externalToInternalRow(currentOutputExternalRow)];
                        if (codePoint == 0x10EEEE) {
                            newLine.setUnderlineColor(outputColumn, oldLine.getUnderlineColor(currentOldCol));
                        }
                        // The ids are of this buffer so they are valid for the new rows as well.
                        int linkId = oldLine.getLinkId(currentOldCol);
                        if (linkId != 0) {
                            newLine.setLinkId(outputColumn, linkId);
                            if (displayWidth == 2) newLine.setLinkId(outputColumn + 1, linkId);
                        }
                    }

                    if (displayWidth > 0) {
                        if (oldCursorRow == externalOldRow && oldCursorColumn == currentOldCol) {
                            newCursorColumn = currentOutputExternalColumn;
                            newCursorRow = currentOutputExternalRow;
                            newCursorPlaced = true;
                        }
                        currentOldCol += displayWidth;
                        currentOutputExternalColumn += displayWidth;
                        if (justToCursor && newCursorPlaced) break;
                    }
                }
                // Old row has been copied. Check if we need to insert newline if old line was not wrapping:
                if (externalOldRow != (oldScreenRows - 1) && !oldLine.mLineWrap) {
                    if (currentOutputExternalRow == mScreenRows - 1) {
                        if (newCursorPlaced) newCursorRow--;
                        scrollDownOneLine(0, mScreenRows, currentStyle);
                    } else {
                        currentOutputExternalRow++;
                    }
                    currentOutputExternalColumn = 0;
                }
            }

            cursor[0] = newCursorColumn;
            cursor[1] = newCursorRow;

            // The old rows are gone, release the links that are not on the screen anymore.
            pruneHyperlinks();
        }

        // Handle cursor scrolling off screen:
        if (cursor[0] < 0 || cursor[1] < 0) cursor[0] = cursor[1] = 0;
    }

    /**
     * Block copy lines and associated metadata from one location to another in the circular buffer, taking wraparound
     * into account.
     *
     * @param srcInternal The first line to be copied.
     * @param len         The number of lines to be copied.
     */
    private void blockCopyLinesDown(int srcInternal, int len) {
        if (len == 0) return;
        int totalRows = mTotalRows;

        int start = len - 1;
        // Save away line to be overwritten:
        TerminalRow lineToBeOverWritten = mLines[(srcInternal + start + 1) % totalRows];
        // Do the copy from bottom to top.
        for (int i = start; i >= 0; --i)
            mLines[(srcInternal + i + 1) % totalRows] = mLines[(srcInternal + i) % totalRows];
        // Put back overwritten line, now above the block:
        mLines[(srcInternal) % totalRows] = lineToBeOverWritten;
    }

    /**
     * Scroll the screen down one line. To scroll the whole screen of a 24 line screen, the arguments would be (0, 24).
     *
     * @param topMargin    First line that is scrolled.
     * @param bottomMargin One line after the last line that is scrolled.
     * @param style        the style for the newly exposed line.
     */
    public void scrollDownOneLine(int topMargin, int bottomMargin, long style) {
        if (topMargin > bottomMargin - 1 || topMargin < 0 || bottomMargin > mScreenRows)
            throw new IllegalArgumentException("topMargin=" + topMargin + ", bottomMargin=" + bottomMargin + ", mScreenRows=" + mScreenRows);

        // Copy the fixed topMargin lines one line down so that they remain on screen in same position:
        blockCopyLinesDown(mScreenFirstRow, topMargin);
        // Copy the fixed mScreenRows-bottomMargin lines one line down so that they remain on screen in same
        // position:
        blockCopyLinesDown(externalToInternalRow(bottomMargin), mScreenRows - bottomMargin);

        // Update the screen location in the ring buffer:
        mScreenFirstRow = (mScreenFirstRow + 1) % mTotalRows;
        // Note that the history has grown if not already full:
        if (mActiveTranscriptRows < mTotalRows - mScreenRows) mActiveTranscriptRows++;

        // Blank the newly revealed line above the bottom margin:
        int blankRow = externalToInternalRow(bottomMargin - 1);
        if (mLines[blankRow] == null) {
            mLines[blankRow] = new TerminalRow(mColumns, style);
        } else {
            // Remove bitmaps that are completely scrolled out.
            if(mLines[blankRow].mHasTerminalBitmap) {
                removeScrolledOutTerminalBitmaps(blankRow);
            }
            mLines[blankRow].clear(style);
        }
    }

    /**
     * Block copy characters from one position in the screen to another. The two positions can overlap. All characters
     * of the source and destination must be within the bounds of the screen, or else an InvalidParameterException will
     * be thrown.
     *
     * @param sx source X coordinate
     * @param sy source Y coordinate
     * @param w  width
     * @param h  height
     * @param dx destination X coordinate
     * @param dy destination Y coordinate
     */
    public void blockCopy(int sx, int sy, int w, int h, int dx, int dy) {
        if (w == 0) return;
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows || dx < 0 || dx + w > mColumns || dy < 0 || dy + h > mScreenRows)
            throw new IllegalArgumentException();
        boolean copyingUp = sy > dy;
        for (int y = 0; y < h; y++) {
            int y2 = copyingUp ? y : (h - (y + 1));
            TerminalRow sourceRow = allocateFullLineIfNecessary(externalToInternalRow(sy + y2));
            allocateFullLineIfNecessary(externalToInternalRow(dy + y2)).copyInterval(sourceRow, sx, sx + w, dx);
        }
    }

    /**
     * Block set characters. All characters must be within the bounds of the screen, or else and
     * InvalidParemeterException will be thrown. Typically this is called with a "val" argument of 32 to clear a block
     * of characters.
     */
    public void blockSet(int sx, int sy, int w, int h, int val, long style) {
        if (sx < 0 || sx + w > mColumns || sy < 0 || sy + h > mScreenRows) {
            throw new IllegalArgumentException(
                "Illegal arguments! blockSet(" + sx + ", " + sy + ", " + w + ", " + h + ", " + val + ", " + mColumns + ", " + mScreenRows + ")");
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++)
                setChar(sx + x, sy + y, val, style);
            if (sx + w == mColumns && val == ' ') {
                clearLineWrap(sy + y);
            }
        }
    }

    public TerminalRow allocateFullLineIfNecessary(int row) {
        if (mSnapshotLoader != null) {
            // Snapshot buffers keep screen row zero at array index zero.
            mSnapshotLoader.load(row >= mScreenRows ? row - mTotalRows : row);
        }
        return allocateSnapshotLine(row);
    }

    TerminalRow allocateSnapshotLine(int row) {
        return (mLines[row] == null) ? (mLines[row] = new TerminalRow(mColumns, 0)) : mLines[row];
    }

    public void setChar(int column, int row, int codePoint, long style) {
        if (row  < 0 || row >= mScreenRows || column < 0 || column >= mColumns)
            throw new IllegalArgumentException("TerminalBuffer.setChar(): row=" + row + ", column=" + column + ", mScreenRows=" + mScreenRows + ", mColumns=" + mColumns);
        row = externalToInternalRow(row);
        allocateFullLineIfNecessary(row).setChar(column, codePoint, style);
    }

    public long getStyleAt(int externalRow, int column) {
        return allocateFullLineIfNecessary(externalToInternalRow(externalRow)).getStyle(column);
    }

    /** Get the underline color stored for a cell, or default foreground when absent. */
    public int getUnderlineColorAt(int externalRow, int column) {
        return allocateFullLineIfNecessary(externalToInternalRow(externalRow)).getUnderlineColor(column);
    }

    /** Store the underline color for a cell that contains a Kitty Unicode placeholder. */
    public void setUnderlineColorAt(int column, int row, int color) {
        if (row < 0 || row >= mScreenRows || column < 0 || column >= mColumns) return;
        allocateFullLineIfNecessary(externalToInternalRow(row)).setUnderlineColor(column, color);
    }

    /** Support for http://vt100.net/docs/vt510-rm/DECCARA and http://vt100.net/docs/vt510-rm/DECCARA */
    public void setOrClearEffect(int bits, boolean setOrClear, boolean reverse, boolean rectangular, int leftMargin, int rightMargin, int top, int left,
                                 int bottom, int right) {
        for (int y = top; y < bottom; y++) {
            TerminalRow line = mLines[externalToInternalRow(y)];
            int startOfLine = (rectangular || y == top) ? left : leftMargin;
            int endOfLine = (rectangular || y + 1 == bottom) ? right : rightMargin;
            for (int x = startOfLine; x < endOfLine; x++) {
                long currentStyle = line.getStyle(x);
                int foreColor = TextStyle.decodeForeColor(currentStyle);
                int backColor = TextStyle.decodeBackColor(currentStyle);
                int effect = TextStyle.decodeEffect(currentStyle);
                if (reverse) {
                    // Clear out the bits to reverse and add them back in reversed:
                    effect = (effect & ~bits) | (bits & ~effect);
                } else if (setOrClear) {
                    effect |= bits;
                } else {
                    effect &= ~bits;
                }
                line.mStyle[x] = TextStyle.encode(foreColor, backColor, effect);
            }
        }
    }

    public synchronized void clearTranscript() {
        if (mScreenFirstRow < mActiveTranscriptRows) {
            Arrays.fill(mLines, mTotalRows + mScreenFirstRow - mActiveTranscriptRows, mTotalRows, null);
            Arrays.fill(mLines, 0, mScreenFirstRow, null);
        } else {
            Arrays.fill(mLines, mScreenFirstRow - mActiveTranscriptRows, mScreenFirstRow, null);
        }
        mActiveTranscriptRows = 0;
        clearTerminalBitmaps();
        pruneHyperlinks();
    }

    /**
     * Set the `OSC 8` hyperlink of the cells of a character that has just been written with
     * {@link #setChar(int, int, int, long)}. This only stores the link, nothing is opened.
     * If there are too many links, the cell is left without a link.
     *
     * @param column The column of the character, which is the first one if it is wide.
     * @param row    The row on the screen, from `0`.
     * @param width  The display width of the character, `1` or `2`.
     * @param link   The link, or `null` to remove it.
     */
    public void setHyperlink(int column, int row, int width, TerminalHyperlink link) {
        if (row < 0 || row >= mScreenRows || column < 0 || column >= mColumns) return;
        int id = internHyperlink(link);
        TerminalRow line = mLines[externalToInternalRow(row)];
        if (line == null) return;
        for (int i = 0; i < width; i++) line.setLinkId(column + i, id);
    }

    /** Get the id of a link in {@link #mHyperlinks}, pruning unused links if the table is full. Returns `0` if it does not fit. */
    private int internHyperlink(TerminalHyperlink link) {
        if (link == null) return 0;
        if (link == mLastInternedHyperlink) return mLastInternedHyperlinkId;

        int id = mHyperlinks.intern(link);
        if (id == 0) {
            if (mHyperlinkPruneBackoff > 0) {
                mHyperlinkPruneBackoff--;
            } else {
                int released = pruneHyperlinks();
                id = mHyperlinks.intern(link);
                // If hardly anything could be released, scanning again for the next links would not help.
                if (released < TerminalHyperlinkRegistry.MAX_LINKS / 8) mHyperlinkPruneBackoff = 256;
            }
        }
        mLastInternedHyperlink = link;
        mLastInternedHyperlinkId = id;
        return id;
    }

    /**
     * Release the links that no cell of the buffer refers to anymore. Returns the number of released links.
     * Every row of {@link #mLines} is checked, also the ones that are not part of the transcript anymore.
     */
    private int pruneHyperlinks() {
        // The cached id may be of a link that is released here.
        mLastInternedHyperlink = null;
        mLastInternedHyperlinkId = 0;
        if (mHyperlinks.size() == 0) return 0;

        boolean[] used = new boolean[mHyperlinks.getMaxId() + 1];
        final TerminalRow[] lines = mLines;
        for (TerminalRow line : lines) {
            if (line != null) line.markUsedLinkIds(used);
        }
        return mHyperlinks.retainOnly(used);
    }

    /** Get the `OSC 8` hyperlink at a cell, or `null`. The row is external, from {@code -getActiveTranscriptRows()}. */
    public TerminalHyperlink getHyperlinkAt(int externalRow, int column) {
        TerminalHyperlink link = getCellLink(externalRow, column);
        return link == null || link.isZellijControl() ? null : link;
    }

    private TerminalHyperlink getCellLink(int externalRow, int column) {
        if (externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows || column < 0 || column >= mColumns) return null;
        TerminalRow line = mLines[externalToInternalRow(externalRow)];
        return (line == null) ? null : mHyperlinks.get(line.getLinkId(column));
    }

    boolean hasZellijControlAt(int row, int column, String uri) {
        TerminalHyperlink link = getCellLink(row, column);
        return link != null && link.isZellijControl() && uri.equals(link.getUri());
    }

    void collectZellijControls(ZellijTabBar tabBar) {
        for (int row = 0; row < mScreenRows; row++) {
            TerminalRow line = mLines[externalToInternalRow(row)];
            if (line == null || !line.hasLinkIds()) continue;
            for (int column = 0; column < mColumns; column++) {
                TerminalHyperlink link = mHyperlinks.get(line.getLinkId(column));
                if (link != null && link.isZellijControl())
                    tabBar.add(link.getUri(), column, row);
            }
        }
    }

    /**
     * Get the text that is displayed for the hyperlink at a cell, which is all the cells of the same
     * link on that row and on the rows directly above and below it (as an application that wraps
     * lines itself ends the link on each row). Returns `null` if there is no link at the cell.
     */
    public String getHyperlinkLabelAt(int externalRow, int column) {
        if (externalRow < -mActiveTranscriptRows || externalRow >= mScreenRows || column < 0 || column >= mColumns) return null;
        TerminalRow tapped = mLines[externalToInternalRow(externalRow)];
        if (tapped == null) return null;
        final int id = tapped.getLinkId(column);
        if (getHyperlinkAt(externalRow, column) == null) return null;

        int top = externalRow;
        while (top > -mActiveTranscriptRows && externalRow - top < MAX_HYPERLINK_LABEL_ROWS && rowHasLinkId(top - 1, id)) top--;
        int bottom = externalRow;
        while (bottom < mScreenRows - 1 && bottom - externalRow < MAX_HYPERLINK_LABEL_ROWS && rowHasLinkId(bottom + 1, id)) bottom++;

        StringBuilder label = new StringBuilder();
        for (int row = top; row <= bottom; row++) {
            TerminalRow line = mLines[externalToInternalRow(row)];
            int runStart = -1;
            for (int x = 0; x <= mColumns; x++) {
                boolean inLink = x < mColumns && line.getLinkId(x) == id;
                if (inLink && runStart < 0) {
                    runStart = x;
                } else if (!inLink && runStart >= 0) {
                    appendRowText(label, line, runStart, x);
                    runStart = -1;
                }
            }
        }
        return label.toString();
    }

    private boolean rowHasLinkId(int externalRow, int id) {
        TerminalRow line = mLines[externalToInternalRow(externalRow)];
        if (line == null || !line.hasLinkIds()) return false;
        for (int x = 0; x < mColumns; x++) {
            if (line.getLinkId(x) == id) return true;
        }
        return false;
    }

    private void appendRowText(StringBuilder builder, TerminalRow line, int x1, int x2) {
        int start = line.findStartOfColumn(x1);
        int end = (x2 >= mColumns) ? line.getSpaceUsed() : line.findStartOfColumn(x2);
        if (end > start) builder.append(line.mText, start, end - start);
    }

    /**
     * Get all the `OSC 8` hyperlinks in the transcript and on the screen, in the order they appear
     * (the latest {@link #MAX_HYPERLINK_SPANS} if there are more). The cells of one link on adjacent
     * rows are one span.
     */
    public List<TerminalHyperlink.Span> getHyperlinkSpans() {
        ArrayDeque<TerminalHyperlink.Span> spans = new ArrayDeque<>();
        // The last span and its (id, last row) so that the next row can be added to it.
        StringBuilder currentLabel = null;
        TerminalHyperlink currentLink = null;
        int currentId = 0, currentStartRow = 0, currentStartColumn = 0, currentLastRow = 0;

        for (int row = -mActiveTranscriptRows; row < mScreenRows; row++) {
            TerminalRow line = mLines[externalToInternalRow(row)];
            if (line == null || !line.hasLinkIds()) continue;

            int runId = 0, runStart = -1;
            for (int x = 0; x <= mColumns; x++) {
                int id = (x < mColumns) ? line.getLinkId(x) : 0;
                if (runStart >= 0 && id == runId) continue;

                if (runStart >= 0) {
                    // The run [runStart, x) ended.
                    TerminalHyperlink link = mHyperlinks.get(runId);
                    if (link != null && !link.isZellijControl()) {
                        if (currentLink != null && currentId == runId && currentLastRow >= row - 1) {
                            currentLastRow = row;
                        } else {
                            if (currentLink != null) {
                                spans.addLast(new TerminalHyperlink.Span(currentLink, currentLabel.toString(), currentStartRow, currentStartColumn));
                                if (spans.size() > MAX_HYPERLINK_SPANS) spans.removeFirst();
                            }
                            currentLink = link;
                            currentId = runId;
                            currentLabel = new StringBuilder();
                            currentStartRow = currentLastRow = row;
                            currentStartColumn = runStart;
                        }
                        appendRowText(currentLabel, line, runStart, x);
                    }
                }
                runId = id;
                runStart = (id != 0) ? x : -1;
            }
        }
        if (currentLink != null) {
            spans.addLast(new TerminalHyperlink.Span(currentLink, currentLabel.toString(), currentStartRow, currentStartColumn));
            if (spans.size() > MAX_HYPERLINK_SPANS) spans.removeFirst();
        }
        return new ArrayList<>(spans);
    }



    public synchronized TerminalBitmap getTerminalBitmap(long style) {
        int bitmapNum = TextStyle.getTerminalBitmapNum(style);
        return bitmapNum >= TERMINAL_BITMAP__NUM_START ? mTerminalBitmaps.get(bitmapNum): null;
    }

    public synchronized void clearTerminalBitmaps() {
        mTerminalBitmaps.clear();
    }

    public synchronized Bitmap getSixelBitmap(long style) {
        TerminalBitmap terminalBitmap = getTerminalBitmap(style);
        return terminalBitmap != null ? terminalBitmap.getActiveBitmap() : null;
    }


    public synchronized Rect getSixelRect(long style) {
        TerminalBitmap terminalBitmap = getTerminalBitmap(style);
        if (terminalBitmap == null) {
            return null;
        }

        int x = TextStyle.getTerminalBitmapX(style);
        int y = TextStyle.getTerminalBitmapY(style);
        return getSixelRect(terminalBitmap, x, x, y);
    }

    public Rect getSixelRect(TerminalBitmap terminalBitmap, int startX, int endX, int y) {
        return new Rect(
            startX * terminalBitmap.mCellWidth,
            y * terminalBitmap.mCellHeight,
            (endX + 1) * terminalBitmap.mCellWidth,
            (y + 1) * terminalBitmap.mCellHeight);
    }


    public synchronized void sixelStart(int width, int height) {
        sixelStart(width, height, null, 0);
    }

    /**
     * Start receiving a sixel image.
     *
     * @param colorMap The color registers the image uses and changes, or `null` for its own.
     * @param backgroundSelect The `P2` parameter of the `DCS P1;P2;P3 q` introducer.
     */
    public synchronized void sixelStart(int width, int height, int[] colorMap, int backgroundSelect) {
        mTerminalSixel = TerminalSixel.build(getClient(), width, height, colorMap);
        if (mTerminalSixel != null) mTerminalSixel.setBackgroundSelect(backgroundSelect);
    }

    public synchronized int sixelEnd(int x, int y, int cellW, int cellH) {
        int[] size = sixelEnd(x, y, cellW, cellH, true);
        return size != null ? size[0] : 0;
    }

    /**
     * Display the sixel image that has been received at column {@code x} and row {@code y}.
     *
     * @param scroll Whether the screen scrolls if the image extends below it, otherwise the image
     *               is clipped at the bottom of the screen.
     * @return Returns the number of rows the cursor has to move down to be below the image and the
     * number of columns the image covers, or `null` if it could not be displayed.
     */
    public synchronized int[] sixelEnd(int x, int y, int cellW, int cellH, boolean scroll) {
        if (mTerminalSixel == null) return null;

        TerminalSixel terminalSixel = mTerminalSixel;
        mTerminalSixel = null;
        if (!terminalSixel.finish()) return null;

        int bitmapNum = getFreeTerminalBitmapNum();
        if (bitmapNum < TERMINAL_BITMAP__NUM_START) {
            Logger.logError(mClient, LOG_TAG, "Cannot create more than " + TERMINAL_BITMAP__NUM_END + " bitmaps");
            return null;
        }

        TerminalBitmap terminalBitmap = TerminalBitmap.build(this, bitmapNum, terminalSixel, x, y, cellW, cellH, scroll);
        if (terminalBitmap == null || terminalBitmap.getBitmap() == null) {
            return null;
        }
        addTerminalBitmap(terminalBitmap);

        doTerminalBitmapsGC(30000);
        int columns = Math.min(mColumns - x, (terminalBitmap.getBitmap().getWidth() + cellW - 1) / cellW);
        return new int[] {terminalBitmap.mScrollLines, columns};
    }

    /** Clears the {@link #mTerminalSixel} by setting it to `null`. */
    public synchronized void sixelClear() {
        mTerminalSixel = null;
    }

    /**
     * Clears the {@link #mTerminalSixel} by setting it to `null` and logs error.
     * Call this on error if further sixel commands/data should be parsed to prevent them from
     * printing on terminal, but sixel rendering should be ignored.
     */
    public synchronized void sixelIgnore() {
        Logger.logError(mClient, LOG_TAG, "Ignoring sixel rendering");
        mTerminalSixel = null;
    }

    public synchronized boolean sixelReadData(int codePoint, int repeat) {
        //  If an error occurred during processing (like OOM), then remaining sixel command is
        //  completely read, but is ignored.
        if (mTerminalSixel != null) {
            if (!mTerminalSixel.readData(codePoint, repeat)) {
                sixelIgnore();
                return false;
            }
        }
        return true;
    }

    public synchronized boolean sixelResize(int sixelWidth, int sixelHeight) {
        //  If an error occurred during processing (like OOM), then remaining sixel command is
        //  completely read, but is ignored.
        if (mTerminalSixel != null) {
            if (!mTerminalSixel.resize(sixelWidth, sixelHeight)) {
                sixelIgnore();
                return false;
            }
        }
        return true;
    }

    public synchronized void sixelSetColor(int color) {
        if (mTerminalSixel != null)
            mTerminalSixel.setColor(color);
    }

    public synchronized void sixelSetRGBColor(int color, int r, int g, int b) {
        if (mTerminalSixel != null)
            mTerminalSixel.setRGBColor(color, r, g, b);
    }

    public synchronized void sixelSetHLSColor(int color, int h, int l, int s) {
        if (mTerminalSixel != null)
            mTerminalSixel.setHLSColor(color, h, l, s);
    }

    public synchronized void sixelSetRasterAttributes(int aspectNumerator, int aspectDenominator, int width, int height) {
        if (mTerminalSixel != null)
            mTerminalSixel.setRasterAttributes(aspectNumerator, aspectDenominator, width, height);
    }



    private synchronized int getFreeTerminalBitmapNum() {
        int bitmapNum = TERMINAL_BITMAP__NUM_START;
        while (mTerminalBitmaps.containsKey(bitmapNum)) {
            bitmapNum++;
            if (bitmapNum == TERMINAL_BITMAP__NUM_END) {
                return -1;
            }
        }
        return bitmapNum;
    }


    public synchronized int[] addTerminalBitmapForImage(byte[] image, int x, int y, int cellW, int cellH, int width, int height, boolean shouldPreserveAspectRatio) {
        int bitmapNum = getFreeTerminalBitmapNum();
        if (bitmapNum < TERMINAL_BITMAP__NUM_START) {
            Logger.logError(mClient, LOG_TAG, "Cannot create more than " + TERMINAL_BITMAP__NUM_END + " bitmaps");
            return new int[] {0, 0};
        }

        TerminalBitmap terminalBitmap = TerminalBitmap.build(this, bitmapNum, image, x, y,
            cellW, cellH, width, height, shouldPreserveAspectRatio);
        if (terminalBitmap == null || terminalBitmap.getBitmap() == null) {
            return new int[] {0, 0};
        }
        addTerminalBitmap(terminalBitmap);

        doTerminalBitmapsGC(30000);
        return terminalBitmap.mCursorDelta;
    }


    /**
     * Add a {@link TerminalBitmap} to the screen for a placement of a kitty graphics image.
     *
     * @param format The kitty graphics image format, check {@link KittyImage#FORMAT__PNG} and
     *               {@link KittyImage#isRawFormat()} for more info.
     * @param image The image data, which is the raw pixel data for the raw formats.
     * @param pixelWidth The width in pixels of the image data, only required for the raw formats.
     * @param pixelHeight The height in pixels of the image data, only required for the raw formats.
     * @param sourceX The x coordinate in pixels of the source rectangle of the image to display.
     * @param sourceY The y coordinate in pixels of the source rectangle of the image to display.
     * @param sourceWidth The width in pixels of the source rectangle, or a value `< 1` for the rest
     *                    of the image after `sourceX`.
     * @param sourceHeight The height in pixels of the source rectangle, or a value `< 1` for the
     *                     rest of the image after `sourceY`.
     * @param kittyImageId The kitty graphics image id the bitmap is a placement of.
     * @param kittyPlacementId The kitty graphics placement id of the bitmap.
     * @return Returns an array with the number of rows the bitmap covers on the screen as the first
     * value and the number of columns as the second value, or `{0, 0}` if the bitmap could not be
     * created.
     */
    public synchronized int[] addTerminalBitmapForKittyImage(int format, byte[] image,
                                                             int pixelWidth, int pixelHeight,
                                                             int sourceX, int sourceY,
                                                             int sourceWidth, int sourceHeight,
                                                             int x, int y, int cellW, int cellH,
                                                             int width, int height, boolean shouldPreserveAspectRatio,
                                                             long kittyImageId, long kittyImageNumber, long kittyPlacementId) {
        return addTerminalBitmapForKittyImage(format, image, pixelWidth, pixelHeight,
            sourceX, sourceY, sourceWidth, sourceHeight, x, y, cellW, cellH,
            width, height, shouldPreserveAspectRatio,
            kittyImageId, kittyImageNumber, kittyPlacementId,
            0, 0, 0, KittyImage.IMAGE_ID__NONE, KittyImage.PLACEMENT_ID__NONE, null);
    }

    public synchronized int[] addTerminalBitmapForKittyImage(int format, byte[] image,
                                                             int pixelWidth, int pixelHeight,
                                                             int sourceX, int sourceY,
                                                             int sourceWidth, int sourceHeight,
                                                             int x, int y, int cellW, int cellH,
                                                             int width, int height, boolean shouldPreserveAspectRatio,
                                                             long kittyImageId, long kittyImageNumber, long kittyPlacementId,
                                                             int zIndex, int offsetX, int offsetY,
                                                             long parentImageId, long parentPlacementId,
                                                             TerminalBitmap.KittyAnimationSource animSource) {
        int bitmapNum = getFreeTerminalBitmapNum();
        if (bitmapNum < TERMINAL_BITMAP__NUM_START) {
            Logger.logError(mClient, LOG_TAG, "Cannot create more than " + TERMINAL_BITMAP__NUM_END + " bitmaps");
            return new int[] {0, 0};
        }

        TerminalBitmap terminalBitmap = TerminalBitmap.buildForKittyImage(this, bitmapNum, format, image,
            pixelWidth, pixelHeight, sourceX, sourceY, sourceWidth, sourceHeight, x, y,
            cellW, cellH, width, height, shouldPreserveAspectRatio);

        if (terminalBitmap == null || terminalBitmap.getBitmap() == null) {
            return new int[] {0, 0};
        }
        terminalBitmap.setKittyImage(kittyImageId, kittyImageNumber, kittyPlacementId);
        terminalBitmap.setKittyPlacementMeta(zIndex, offsetX, offsetY, parentImageId, parentPlacementId);
        if (animSource != null) {
            terminalBitmap.setKittyAnimationSource(animSource,
                sourceX, sourceY, sourceWidth, sourceHeight, width, height, shouldPreserveAspectRatio);
        }
        addTerminalBitmap(terminalBitmap);

        doTerminalBitmapsGC(30000);
        return terminalBitmap.mCursorDelta;
    }

    /** Add a {@link TerminalBitmap} to {@link #mTerminalBitmaps} for the bitmap number it was created with. */
    synchronized void addTerminalBitmap(TerminalBitmap terminalBitmap) {
        mTerminalBitmaps.put(terminalBitmap.getBitmapNum(), terminalBitmap);
    }


    /**
     * Delete the placements of a kitty graphics image and remove the {@link TerminalBitmap} that
     * were created for them.
     *
     * @param kittyImageId The image id whose placements to delete.
     * @param kittyPlacementId The placement id to delete, or {@link KittyImage#PLACEMENT_ID__NONE}
     *                         to delete all the placements of the image.
     */
    public synchronized void deleteKittyImagePlacements(long kittyImageId, long kittyPlacementId) {
        deleteKittyImagePlacements(kittyImageId, kittyPlacementId, false);
    }

    /**
     * Delete the placements of all the kitty graphics images and remove the {@link TerminalBitmap}
     * that were created for them. The bitmaps for sixel and iTerm images are not removed.
     */
    public synchronized void deleteAllKittyImagePlacements() {
        deleteKittyImagePlacementsAt(-1, -1);
    }

    /** Check whether any placement (including in scrollback) still references {@code kittyImageId}. */
    public synchronized boolean hasAnyKittyPlacementForImage(long kittyImageId) {
        if (mTerminalBitmaps.isEmpty()) return false;
        for (TerminalBitmap bitmap : mTerminalBitmaps.values()) {
            if (bitmap.isKittyImage() && bitmap.getKittyImageId() == kittyImageId) {
                return true;
            }
        }
        return false;
    }

    /**
     * Delete all kitty graphics placements whose image number matches {@code kittyImageNumber}.
     *
     * @return Returns the set of deleted kitty image ids.
     */
    public synchronized Set<Long> deleteKittyImagePlacementsByImageNumber(long kittyImageNumber, long kittyPlacementId) {
        Set<Long> deletedImageIds = new HashSet<>();
        if (mTerminalBitmaps.isEmpty()) return deletedImageIds;

        Set<Integer> bitmapsToRemove = new HashSet<>();
        for (Map.Entry<Integer, TerminalBitmap> entry : mTerminalBitmaps.entrySet()) {
            TerminalBitmap bitmap = entry.getValue();
            if (!bitmap.isKittyImage()) continue;
            if (bitmap.getKittyImageNumber() == kittyImageNumber &&
                (kittyPlacementId == KittyImage.PLACEMENT_ID__NONE ||
                    bitmap.getKittyPlacementId() == kittyPlacementId)) {
                bitmapsToRemove.add(entry.getKey());
                if (bitmap.getKittyImageId() != KittyImage.IMAGE_ID__NONE) {
                    deletedImageIds.add(bitmap.getKittyImageId());
                }
            }
        }

        removeKittyBitmapsFromLines(bitmapsToRemove);
        return deletedImageIds;
    }

    /**
     * Delete all kitty graphics placements whose image id is within {@code [startId, endId]}.
     *
     * @return Returns the set of deleted kitty image ids.
     */
    public synchronized Set<Long> deleteKittyImagePlacementsByIdRange(long startId, long endId) {
        Set<Long> deletedImageIds = new HashSet<>();
        if (mTerminalBitmaps.isEmpty()) return deletedImageIds;

        Set<Integer> bitmapsToRemove = new HashSet<>();
        for (Map.Entry<Integer, TerminalBitmap> entry : mTerminalBitmaps.entrySet()) {
            TerminalBitmap bitmap = entry.getValue();
            if (!bitmap.isKittyImage()) continue;
            long id = bitmap.getKittyImageId();
            if (id >= startId && id <= endId) {
                bitmapsToRemove.add(entry.getKey());
                deletedImageIds.add(id);
            }
        }

        removeKittyBitmapsFromLines(bitmapsToRemove);
        return deletedImageIds;
    }

    /**
     * Delete all kitty graphics placements intersecting the given 0-based screen {@code col} and/or
     * {@code row}. Pass {@code -1} for {@code col} or {@code row} as a wildcard.
     *
     * @return Returns the set of deleted kitty image ids.
     */
    public synchronized Set<Long> deleteKittyImagePlacementsAt(int col, int row) {
        return deleteKittyImagePlacementsAt(col, row, null);
    }

    /**
     * Like {@link #deleteKittyImagePlacementsAt(int, int)}, but only delete the placements with the
     * z-index {@code zIndex} if it is not {@code null}, for `d=q`.
     */
    public synchronized Set<Long> deleteKittyImagePlacementsAt(int col, int row, Integer zIndex) {
        Set<Long> deletedImageIds = new HashSet<>();
        if (mTerminalBitmaps.isEmpty()) return deletedImageIds;

        int startRow = (row >= 0) ? row : 0;
        int endRow = (row >= 0) ? Math.min(row + 1, mScreenRows) : mScreenRows;
        int startCol = (col >= 0) ? col : 0;
        int endCol = (col >= 0) ? Math.min(col + 1, mColumns) : mColumns;

        Set<Integer> bitmapsToRemove = new HashSet<>();
        for (int r = startRow; r < endRow; r++) {
            TerminalRow line = mLines[externalToInternalRow(r)];
            if (line == null || !line.mHasTerminalBitmap) continue;
            for (int c = startCol; c < endCol; c++) {
                int bitmapNum = TextStyle.getTerminalBitmapNum(line.getStyle(c));
                if (bitmapNum < TERMINAL_BITMAP__NUM_START) continue;
                TerminalBitmap bitmap = mTerminalBitmaps.get(bitmapNum);
                if (bitmap != null && bitmap.isKittyImage() &&
                    (zIndex == null || bitmap.getKittyZIndex() == zIndex)) {
                    bitmapsToRemove.add(bitmapNum);
                    if (bitmap.getKittyImageId() != KittyImage.IMAGE_ID__NONE) {
                        deletedImageIds.add(bitmap.getKittyImageId());
                    }
                }
            }
        }

        removeKittyBitmapsFromLines(bitmapsToRemove);
        return deletedImageIds;
    }

    public synchronized Set<Long> deleteKittyImagePlacementsByZIndex(int zIndex) {
        Set<Long> deletedImageIds = new HashSet<>();
        if (mTerminalBitmaps.isEmpty()) return deletedImageIds;

        Set<Integer> bitmapsToRemove = new HashSet<>();
        for (Map.Entry<Integer, TerminalBitmap> entry : mTerminalBitmaps.entrySet()) {
            TerminalBitmap bitmap = entry.getValue();
            if (!bitmap.isKittyImage()) continue;
            if (bitmap.getKittyZIndex() == zIndex) {
                bitmapsToRemove.add(entry.getKey());
                if (bitmap.getKittyImageId() != KittyImage.IMAGE_ID__NONE) {
                    deletedImageIds.add(bitmap.getKittyImageId());
                }
            }
        }

        removeKittyBitmapsFromLines(bitmapsToRemove);
        return deletedImageIds;
    }

    /**
     * Find the bitmap of the kitty placement {@code (imageId, placementId)}, or {@code null}. A
     * {@code placementId} of {@link KittyImage#PLACEMENT_ID__NONE} matches any placement of the image.
     */
    public synchronized TerminalBitmap findKittyPlacement(long imageId, long placementId) {
        for (TerminalBitmap bitmap : mTerminalBitmaps.values()) {
            if (bitmap.isKittyImage() && bitmap.getKittyImageId() == imageId &&
                (placementId == KittyImage.PLACEMENT_ID__NONE || bitmap.getKittyPlacementId() == placementId)) {
                return bitmap;
            }
        }
        return null;
    }

    /**
     * Find the 0-based {@code (screenRow, col)} of a kitty virtual placement from the Unicode
     * placeholder cells on the screen that show it, or {@code null} if none does. As the protocol
     * defines it for a virtual placement that is the parent of a relative placement, the row and
     * the column are the minimum of the positions of the image the placeholder cells show, each
     * cell giving that position as its own position less its row and column in the image.
     *
     * @param placementId The placement id, or {@link KittyImage#PLACEMENT_ID__NONE} for any.
     */
    public synchronized int[] findKittyPlaceholderOrigin(long imageId, long placementId) {
        int minRow = Integer.MAX_VALUE;
        int minCol = Integer.MAX_VALUE;
        for (int row = 0; row < mScreenRows; row++) {
            TerminalRow line = mLines[externalToInternalRow(row)];
            if (line == null) continue;
            char[] text = line.mText;
            int charsUsed = line.getSpaceUsed();
            KittyPlaceholder.Cell left = null;
            int column = 0;
            for (int i = 0; i < charsUsed && column < mColumns; ) {
                int codePoint = Character.codePointAt(text, i);
                if (codePoint == KittyPlaceholder.CODE_POINT) {
                    KittyPlaceholder.Cell cell = KittyPlaceholder.decode(text, i, charsUsed,
                        TextStyle.decodeForeColor(line.getStyle(column)), line.getUnderlineColor(column), left);
                    left = cell;
                    if (cell.imageId == imageId &&
                        (placementId == KittyImage.PLACEMENT_ID__NONE || cell.placementId == placementId)) {
                        minRow = Math.min(minRow, row - cell.row);
                        minCol = Math.min(minCol, column - cell.col);
                    }
                    column += 1;
                } else {
                    left = null;
                    column += Math.max(1, WcWidth.width(codePoint));
                }
                i += Character.charCount(codePoint);
                // Skip the combining characters of the cell, which are part of the placeholder.
                while (i < charsUsed && WcWidth.width(text, i) <= 0) {
                    i += Character.charCount(Character.codePointAt(text, i));
                }
            }
        }
        return minRow == Integer.MAX_VALUE ? null : new int[] { minRow, minCol };
    }

    /** Find the top-left 0-based {@code (screenRow, col)} of a kitty placement, or {@code null}. */
    public synchronized int[] findKittyPlacementOrigin(long imageId, long placementId) {
        if (mTerminalBitmaps.isEmpty()) return null;
        int targetBitmapNum = -1;
        for (Map.Entry<Integer, TerminalBitmap> entry : mTerminalBitmaps.entrySet()) {
            TerminalBitmap bitmap = entry.getValue();
            if (!bitmap.isKittyImage()) continue;
            if (bitmap.getKittyImageId() == imageId &&
                (placementId == KittyImage.PLACEMENT_ID__NONE || bitmap.getKittyPlacementId() == placementId)) {
                targetBitmapNum = entry.getKey();
                break;
            }
        }
        if (targetBitmapNum < TERMINAL_BITMAP__NUM_START) return null;

        for (int r = 0; r < mScreenRows; r++) {
            TerminalRow line = mLines[externalToInternalRow(r)];
            if (line == null || !line.mHasTerminalBitmap) continue;
            for (int c = 0; c < mColumns; c++) {
                long style = line.getStyle(c);
                if (TextStyle.isTerminalBitmap(style) &&
                    TextStyle.getTerminalBitmapNum(style) == targetBitmapNum &&
                    TextStyle.getTerminalBitmapX(style) == 0 &&
                    TextStyle.getTerminalBitmapY(style) == 0) {
                    return new int[] { r, c };
                }
            }
        }
        return null;
    }

    private synchronized void deleteKittyImagePlacements(long kittyImageId, long kittyPlacementId, boolean allImages) {
        if (mTerminalBitmaps.isEmpty()) return;

        Set<Integer> bitmapsToRemove = new HashSet<>();
        for (Map.Entry<Integer, TerminalBitmap> terminalBitmap : mTerminalBitmaps.entrySet()) {
            TerminalBitmap bitmap = terminalBitmap.getValue();
            if (!bitmap.isKittyImage()) continue;
            if (!allImages &&
                (bitmap.getKittyImageId() != kittyImageId ||
                    (kittyPlacementId != KittyImage.PLACEMENT_ID__NONE &&
                        bitmap.getKittyPlacementId() != kittyPlacementId))) {
                continue;
            }
            bitmapsToRemove.add(terminalBitmap.getKey());
        }

        removeKittyBitmapsFromLines(bitmapsToRemove);
    }

    private void removeKittyBitmapsFromLines(Set<Integer> bitmapsToRemove) {
        if (bitmapsToRemove.isEmpty()) return;

        // Cascade-delete any relative child placements anchored to removed placements.
        boolean added;
        do {
            added = false;
            for (Map.Entry<Integer, TerminalBitmap> entry : mTerminalBitmaps.entrySet()) {
                if (bitmapsToRemove.contains(entry.getKey())) continue;
                TerminalBitmap candidate = entry.getValue();
                if (!candidate.isKittyImage()) continue;
                long pImg = candidate.getKittyParentImageId();
                if (pImg == KittyImage.IMAGE_ID__NONE) continue;
                long pPlc = candidate.getKittyParentPlacementId();
                for (Integer removedNum : bitmapsToRemove) {
                    TerminalBitmap removed = mTerminalBitmaps.get(removedNum);
                    if (removed != null && removed.getKittyImageId() == pImg &&
                        (pPlc == KittyImage.PLACEMENT_ID__NONE || removed.getKittyPlacementId() == pPlc)) {
                        bitmapsToRemove.add(entry.getKey());
                        added = true;
                        break;
                    }
                }
            }
        } while (added);

        // Clear the cells of the screen and the transcript that the placements were rendered in.
        for (TerminalRow line : mLines) {
            if (line == null || !line.mHasTerminalBitmap) continue;

            boolean hasTerminalBitmap = false;
            for (int column = 0; column < mColumns; column++) {
                int bitmapNum = TextStyle.getTerminalBitmapNum(line.getStyle(column));
                if (bitmapNum < TERMINAL_BITMAP__NUM_START) continue;

                if (bitmapsToRemove.contains(bitmapNum)) {
                    line.setChar(column, ' ', TextStyle.NORMAL);
                } else {
                    hasTerminalBitmap = true;
                }
            }

            // The flag is used to skip lines while removing and garbage collecting bitmaps, so it
            // must be unset if the line no longer contains any bitmap cell.
            line.mHasTerminalBitmap = hasTerminalBitmap;
        }

        for (Integer bitmapNum : bitmapsToRemove) {
            mTerminalBitmaps.remove(bitmapNum);
        }
    }


    /** Remove bitmaps that are completely scrolled out. */
    public synchronized void removeScrolledOutTerminalBitmaps(int row) {
        Set<Integer> bitmapsToRemove = new HashSet<>();

        for (int column = 0; column < mColumns; column++) {
            long columnStyle = mLines[row].getStyle(column);
            int bitmapNum = TextStyle.getTerminalBitmapNum(columnStyle);
            if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                bitmapsToRemove.add(bitmapNum);
            }
        }

        if (row + 1 < mTotalRows) {
            TerminalRow nextLine = mLines[row + 1];
            if (nextLine.mHasTerminalBitmap) {
                for (int column = 0; column < mColumns; column++) {
                    long columnStyle = nextLine.getStyle(column);
                    int bitmapNum = TextStyle.getTerminalBitmapNum(columnStyle);
                    if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                        bitmapsToRemove.add(bitmapNum);
                    }
                }
            }
        }

        for(Integer bitmapStyle : bitmapsToRemove) {
            mTerminalBitmaps.remove(bitmapStyle);
        }
    }

    /**
     * Remove the {@link TerminalBitmap} for the bitmap numbers that are no longer referenced by any
     * cell of the screen or the transcript, which is called by
     * {@link TerminalBitmap#buildOrThrow(TerminalBuffer, int, Bitmap, int, int, int, int)} with the
     * bitmap numbers of the cells that were overwritten by a new bitmap.
     *
     * This does not rely on {@link #doTerminalBitmapsGC(int)}, which only runs once per `timeDelta`
     * and would otherwise let a client that displays a new image at the same position for every frame
     * keep every one of them in memory, since the kitty graphics `a=p` action can display an image
     * that was already transmitted with a command of only around 30 bytes.
     *
     * The bitmaps are not recycled, since they may still be referenced by the renderer of the
     * terminal view on another thread, so only the reference held by this buffer is released and the
     * memory is freed once the garbage collector runs.
     *
     * @param bitmapNums The bitmap numbers to release if they are unreferenced. The set is modified.
     */
    synchronized void releaseUnreferencedTerminalBitmaps(Set<Integer> bitmapNums) {
        if (bitmapNums == null || bitmapNums.isEmpty()) return;

        for (TerminalRow line : mLines) {
            if (line == null || !line.mHasTerminalBitmap) continue;
            for (int column = 0; column < mColumns; column++) {
                int bitmapNum = TextStyle.getTerminalBitmapNum(line.getStyle(column));
                if (bitmapNum >= TERMINAL_BITMAP__NUM_START && bitmapNums.remove(bitmapNum) && bitmapNums.isEmpty()) {
                    // All the bitmaps are still referenced by a cell.
                    return;
                }
            }
        }

        for (Integer bitmapNum : bitmapNums) {
            mTerminalBitmaps.remove(bitmapNum);
        }
    }

    public synchronized void doTerminalBitmapsGC(int timeDelta) {
        if (mTerminalBitmaps.isEmpty() || mTerminalBitmapsLastGC + timeDelta > SystemClock.uptimeMillis()) {
            return;
        }

        Set<Integer> bitmapsToKeep = new HashSet<>();

        for (int line = 0; line < mLines.length; line++) {
            if(mLines[line] != null && mLines[line].mHasTerminalBitmap) {
                for (int column = 0; column < mColumns; column++) {
                    long style = mLines[line].getStyle(column);
                    int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    if (bitmapNum >= TERMINAL_BITMAP__NUM_START) {
                        bitmapsToKeep.add(bitmapNum);
                    }
                }
            }
        }

        Set<Integer> bitmapNums = new HashSet<>(mTerminalBitmaps.keySet());
        for (Integer bitmapNum: bitmapNums) {
            if (!bitmapsToKeep.contains(bitmapNum)) {
                mTerminalBitmaps.remove(bitmapNum);
            }
        }

        mTerminalBitmapsLastGC = SystemClock.uptimeMillis();
    }

}
