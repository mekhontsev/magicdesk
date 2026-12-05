package com.termux.terminal;

import java.util.Arrays;

/**
 * A circular buffer of {@link TerminalRow}:s which keeps notes about what is visible on a logical screen and the scroll
 * history.
 * <p>
 * See {@link #externalToInternalRow(int)} for how to map from logical screen rows to array indices.
 * MagicDesk preserves hyperlinks and shell markers through the same copy/reflow operations as text.
 */
public final class TerminalBuffer {

    TerminalRow[] mLines;
    /** The length of {@link #mLines}. */
    int mTotalRows;
    /** The number of rows and columns visible on the screen. */
    int mScreenRows, mColumns;
    /** The number of rows kept in history. */
    private int mActiveTranscriptRows = 0;
    /** The index in the circular buffer where the visible screen starts. */
    private int mScreenFirstRow = 0;
    TerminalGraphics graphics;
    private boolean reflowing;
    interface CellChangeListener {
        void onCellsChanged(int left, int top, int right, int bottom);
    }
    CellChangeListener cellChangeListener;

    private void notifyCellsChanged(int left, int top, int right, int bottom) {
        if (cellChangeListener == null || reflowing || right <= left) return;
        for (int y = top; y < bottom; y++) {
            cellChangeListener.onCellsChanged(left, y, right, y + 1);
        }
    }

    /**
     * Create a transcript screen.
     *
     * @param columns    the width of the screen in characters.
     * @param totalRows  the height of the entire text area, in rows of text.
     * @param screenRows the height of just the screen, not including the transcript that holds lines that have scrolled off
     *                   the top of the screen.
     */
    public TerminalBuffer(int columns, int totalRows, int screenRows) {
        mColumns = columns;
        mTotalRows = Math.max(totalRows, screenRows);
        mScreenRows = screenRows;
        mLines = new TerminalRow[mTotalRows];

        blockSet(0, 0, columns, screenRows, ' ', TextStyle.NORMAL);
    }

    public String getTranscriptText() {
        return getSelectedText(0, -getActiveTranscriptRows(), mColumns, mScreenRows).trim();
    }

    public TerminalMarker mark(int column, int row) {
        if (column < 0 || column > mColumns || row < 0 || row >= mScreenRows) {
            throw new IllegalArgumentException("invalid terminal marker");
        }
        return new TerminalMarker(this, allocateFullLineIfNecessary(externalToInternalRow(row)), column);
    }

    /** Returns null instead of reading another region after either boundary has been lost. */
    public String textBetween(TerminalMarker start, TerminalMarker end) {
        if (start == null || end == null || start.buffer != this || end.buffer != this) return null;
        TerminalMarker.Position a = start.position(), b = end.position();
        if (a == null || b == null || a.row() > b.row()
                || a.row() == b.row() && a.column() > b.column()) return null;
        if (a.equals(b)) return "";
        int endRow = b.row(), endColumn = b.column() - 1;
        if (endColumn < 0) { endRow--; endColumn = mColumns - 1; }
        return getSelectedText(a.column(), a.row(), endColumn, endRow);
    }

    public TerminalHyperlink getHyperlink(int column, int row) {
        if (column < 0 || column >= mColumns || row < -mActiveTranscriptRows || row >= mScreenRows) return null;
        TerminalRow line = mLines[externalToInternalRow(row)];
        return line == null ? null : line.getHyperlink(column);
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
            int x1 = (row == selY1) ? Math.max(0, Math.min(columns, selX1)) : 0;
            int x2 = (row == selY2) ? Math.max(x1, Math.min(columns - 1, selX2) + 1) : columns;
            TerminalRow lineObject = mLines[externalToInternalRow(row)];
            int x1Index = lineObject.findStartOfColumn(x1);
            int x2Index = x1 == x2 ? x1Index : lineObject.findStartOfColumn(lineObject.glyphEnd(x2));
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
        if (x < 0 || x >= mColumns || y < -mActiveTranscriptRows || y >= mScreenRows) return "";
        TerminalRow current = mLines[externalToInternalRow(y)];
        int index = current.findStartOfColumn(x);
        if (current.mText[index] == ' ') return "";
        int first = y, start = index;
        TerminalRow line = current;
        while (true) {
            while (start > 0 && line.mText[start - 1] != ' ') start--;
            if (start != 0 || first == -mActiveTranscriptRows) break;
            TerminalRow previous = mLines[externalToInternalRow(first - 1)];
            if (previous.mText[previous.getSpaceUsed() - 1] == ' ') break;
            first--;
            line = previous;
            start = line.getSpaceUsed();
        }
        // Full rows join even without a soft-wrap flag, as in getTranscriptTextWithFullLinesJoined().
        StringBuilder word = new StringBuilder();
        for (int r = first; r < mScreenRows; r++) {
            line = mLines[externalToInternalRow(r)];
            int end = r < y ? line.getSpaceUsed() : r == y ? index : 0;
            while (end < line.getSpaceUsed() && line.mText[end] != ' ') end++;
            word.append(line.mText, start, end - start);
            if (end < line.getSpaceUsed()) break;
            start = 0;
        }
        return word.toString();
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
        return mLines[externalToInternalRow(row)].mLineWrap;
    }

    public void clearLineWrap(int row) {
        mLines[externalToInternalRow(row)].mLineWrap = false;
    }

    /**
     * Resize the viewport, keeping whole rows when the width is unchanged and reflowing text otherwise.
     *
     * @param newColumns The number of columns the screen should have.
     * @param newRows    The number of rows the screen should have.
     * @param cursor     An int[2] containing the (column, row) cursor location.
     */
    public void resize(int newColumns, int newRows, int newTotalRows, int[] cursor, long currentStyle, boolean altScreen) {
        newTotalRows = Math.max(newTotalRows, newRows);
        if (newColumns == mColumns) {
            resizeRows(newRows, newTotalRows, cursor, currentStyle, altScreen);
        } else {
            reflowing = true;
            if (graphics != null) graphics.beginReflow(this);
            // Copy away old state and update new:
            TerminalRow[] oldLines = mLines;
            mLines = new TerminalRow[newTotalRows];
            for (int i = 0; i < newRows; i++)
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
                int graphicEnd = graphics == null ? 0 : graphics.lastColumn(this, externalOldRow);
                if (oldLine == null || (!cursorAtThisRow && !oldLine.mLineWrap && graphicEnd == 0 && oldLine.isBlank())) {
                    skippedBlankLines++;
                    continue;
                } else if (skippedBlankLines > 0) {
                    // After skipping some blank lines we encounter a non-blank line. Insert the skipped blank lines.
                    for (int i = 0; i < skippedBlankLines; i++) {
                        if (currentOutputExternalRow == mScreenRows - 1) {
                            if (newCursorPlaced) newCursorRow--;
                            scrollDownOneLine(0, mScreenRows, currentStyle);
                        } else {
                            currentOutputExternalRow++;
                        }
                        currentOutputExternalColumn = 0;
                    }
                    skippedBlankLines = 0;
                }

                int currentOldCol = 0;
                long styleAtCol = 0;
                TerminalHyperlink linkAtCol = null;
                int end = oldLine.reflowTextEnd(Math.max(graphicEnd, cursorAtThisRow ? oldCursorColumn + 1 : 0));
                for (int i = 0; i < end;) {
                    int codePoint = Character.codePointAt(oldLine.mText, i, end);
                    i += Character.charCount(codePoint);
                    int displayWidth = WcWidth.width(codePoint);
                    // Use the last style if this is a zero-width character:
                    if (displayWidth > 0) {
                        styleAtCol = oldLine.getStyle(currentOldCol);
                        linkAtCol = oldLine.getHyperlink(currentOldCol);
                    }

                    // Line wrap as necessary:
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
                    TerminalRow target = mLines[externalToInternalRow(currentOutputExternalRow)];
                    target.setChar(outputColumn, codePoint, styleAtCol, linkAtCol);
                    if (displayWidth > 0) {
                        for (int cell = 0; cell < displayWidth; cell++) {
                            oldLine.reflowMarkers(currentOldCol + cell, target, outputColumn + cell);
                            if (graphics != null) graphics.reflow(this, externalOldRow, currentOldCol + cell,
                                    currentOutputExternalRow, outputColumn + cell);
                            target.setImagePlacementId(outputColumn + cell, oldLine.imagePlacementId(currentOldCol + cell));
                        }
                        if (cursorAtThisRow && oldCursorColumn >= currentOldCol && oldCursorColumn < currentOldCol + displayWidth) {
                            newCursorColumn = outputColumn + oldCursorColumn - currentOldCol;
                            newCursorRow = currentOutputExternalRow;
                            newCursorPlaced = true;
                        }
                        currentOldCol += displayWidth;
                        currentOutputExternalColumn += displayWidth;
                    }
                }
                oldLine.reflowMarkers(currentOldCol,
                        allocateFullLineIfNecessary(externalToInternalRow(currentOutputExternalRow)), currentOutputExternalColumn);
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
            for (TerminalRow oldLine : oldLines) {
                if (oldLine != null) oldLine.clearMarkers(0, Integer.MAX_VALUE);
            }
            reflowing = false;
        }

        // Handle cursor scrolling off screen:
        if (cursor[0] < 0 || cursor[1] < 0) cursor[0] = cursor[1] = 0;
    }

    private void resizeRows(int rows, int capacity, int[] cursor, long style, boolean alternate) {
        int shift = Math.max(mScreenRows - rows, -mActiveTranscriptRows);
        for (int y = mScreenRows - 1; shift > 0 && y > cursor[1]; y--) {
            TerminalRow line = mLines[externalToInternalRow(y)];
            if ((line != null && !line.isBlank()) || (graphics != null && graphics.hasContentAtRow(this, y))) break;
            shift--;
        }
        int history = alternate ? 0 : Math.min(capacity - rows, mActiveTranscriptRows + shift);
        if (capacity == mTotalRows) {
            for (int y = mScreenRows; y < rows + shift; y++)
                allocateFullLineIfNecessary((mScreenFirstRow + y) % capacity).clear(style);
            mScreenFirstRow = Math.floorMod(mScreenFirstRow + shift, capacity);
        } else {
            // A new modulus cannot reinterpret the old ring. Retain the row objects (and their markers).
            TerminalRow[] lines = new TerminalRow[capacity];
            for (int y = -history; y < rows; y++) {
                int old = y + shift;
                lines[history + y] = old < mScreenRows ? mLines[externalToInternalRow(old)] : new TerminalRow(mColumns, style);
            }
            mLines = lines;
            mScreenFirstRow = history;
            mTotalRows = capacity;
        }
        mActiveTranscriptRows = history;
        mScreenRows = rows;
        cursor[1] -= shift;
        if (graphics != null) graphics.resizeRows(this, -shift);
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
        if (graphics != null) graphics.advanceRing(this, topMargin, bottomMargin, reflowing);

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
            TerminalRow target = allocateFullLineIfNecessary(externalToInternalRow(dy + y2));
            int left = cellChangeListener == null ? dx : target.glyphStart(dx);
            int right = cellChangeListener == null ? dx + w : target.glyphEnd(dx + w);
            target.copyInterval(sourceRow, sx, sx + w, dx);
            notifyCellsChanged(left, dy + y2, right, dy + y2 + 1);
        }
    }

    /** Move the region and blank its exposed rows together, without advancing the transcript. */
    void scrollLines(int left, int top, int right, int bottom, int delta, long style) {
        int count = Math.abs(delta);
        if (count == 0) return;
        int height = bottom - top - count;
        int source = delta > 0 ? top : top + count, target = source + delta;
        if (graphics != null) graphics.scrollRegion(this, left, right, top, bottom, delta);
        if (left == 0 && right == mColumns) {
            // Rows own wrap flags and command marks, including marks just beyond the last cell.
            for (int n = 0; n < height; n++) {
                int index = delta > 0 ? height - n - 1 : n;
                int from = externalToInternalRow(source + index), to = externalToInternalRow(target + index);
                TerminalRow displaced = mLines[to];
                mLines[to] = mLines[from];
                mLines[from] = displaced;
            }
            if (height != 0) notifyCellsChanged(left, target, right, target + height);
        } else {
            blockCopy(left, source, right - left, height, left, target);
        }
        blockSet(left, delta > 0 ? top : bottom - count, right - left, count, ' ', style);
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
        if (w == 0 || h == 0) return;
        if (sx == 0 && w == mColumns && val == ' ') {
            for (int y = sy; y < sy + h; y++) {
                int index = externalToInternalRow(y);
                if (mLines[index] == null) mLines[index] = new TerminalRow(mColumns, style);
                else mLines[index].clear(style);
            }
            if (graphics != null && !reflowing) graphics.eraseSixel(this, 0, sy, w, sy + h);
            notifyCellsChanged(0, sy, w, sy + h);
            return;
        }
        for (int y = 0; y < h; y++) {
            allocateFullLineIfNecessary(externalToInternalRow(sy + y)).clearMarkers(sx,
                    sx + w == mColumns ? mColumns + 1 : sx + w);
            for (int x = 0; x < w; x++)
                setChar(sx + x, sy + y, val, style);
        }
    }

    public TerminalRow allocateFullLineIfNecessary(int row) {
        return (mLines[row] == null) ? (mLines[row] = new TerminalRow(mColumns, 0)) : mLines[row];
    }

    public void setChar(int column, int row, int codePoint, long style) {
        setChar(column, row, codePoint, style, null);
    }

    public void setChar(int column, int row, int codePoint, long style, TerminalHyperlink link) {
        if (row  < 0 || row >= mScreenRows || column < 0 || column >= mColumns)
            throw new IllegalArgumentException("TerminalBuffer.setChar(): row=" + row + ", column=" + column + ", mScreenRows=" + mScreenRows + ", mColumns=" + mColumns);
        TerminalRow target = allocateFullLineIfNecessary(externalToInternalRow(row));
        int width = WcWidth.width(codePoint);
        int right = Math.min(mColumns, column + Math.max(1, width));
        int left = cellChangeListener == null ? column : target.glyphStart(column);
        if (cellChangeListener != null) right = target.glyphEnd(right);
        target.setChar(column, codePoint, style, link);
        if (graphics != null && !reflowing && width > 0)
            graphics.eraseSixel(this, column, row, column + width, row + 1);
        notifyCellsChanged(left, row, right, row + 1);
    }

    public long getStyleAt(int externalRow, int column) {
        return allocateFullLineIfNecessary(externalToInternalRow(externalRow)).getStyle(column);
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
            notifyCellsChanged(line.glyphStart(startOfLine), y, line.glyphEnd(endOfLine), y + 1);
        }
    }

    public void clearTranscript() {
        if (graphics != null) graphics.clearHistory(this);
        for (int y = -mActiveTranscriptRows; y < 0; y++) {
            TerminalRow row = mLines[externalToInternalRow(y)];
            if (row != null) row.clearMarkers(0, mColumns + 1);
        }
        if (mScreenFirstRow < mActiveTranscriptRows) {
            Arrays.fill(mLines, mTotalRows + mScreenFirstRow - mActiveTranscriptRows, mTotalRows, null);
            Arrays.fill(mLines, 0, mScreenFirstRow, null);
        } else {
            Arrays.fill(mLines, mScreenFirstRow - mActiveTranscriptRows, mScreenFirstRow, null);
        }
        mActiveTranscriptRows = 0;
    }

}
