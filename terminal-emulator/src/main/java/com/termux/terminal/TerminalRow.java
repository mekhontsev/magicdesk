package com.termux.terminal;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A row in a terminal, composed of a fixed number of cells.
 * <p>
 * The text in the row is stored in a char[] array, {@link #mText}, for quick access during rendering.
 * MagicDesk owns optional hyperlink cells and zero-width shell markers alongside the text.
 */
public final class TerminalRow {

    private static final float SPARE_CAPACITY_FACTOR = 1.5f;

    /**
     * Max combining characters that can exist in a column, that are separate from the base character
     * itself. Any additional combining characters will be ignored and not added to the column.
     *
     * There does not seem to be limit in unicode standard for max number of combination characters
     * that can be combined but such characters are primarily under 10.
     *
     * "Section 3.6 Combination" of unicode standard contains combining characters info.
     * - https://www.unicode.org/versions/Unicode15.0.0/ch03.pdf
     * - https://en.wikipedia.org/wiki/Combining_character#Unicode_ranges
     * - https://stackoverflow.com/questions/71237212/what-is-the-maximum-number-of-unicode-combined-characters-that-may-be-needed-to
     *
     * UAX15-D3 Stream-Safe Text Format limits to max 30 combining characters.
     * > The value of 30 is chosen to be significantly beyond what is required for any linguistic or technical usage.
     * > While it would have been feasible to chose a smaller number, this value provides a very wide margin,
     * > yet is well within the buffer size limits of practical implementations.
     * - https://unicode.org/reports/tr15/#Stream_Safe_Text_Format
     * - https://stackoverflow.com/a/11983435/14686958
     *
     * We choose the value 15 because it should be enough for terminal based applications and keep
     * the memory usage low for a terminal row, won't affect performance or cause terminal to
     * lag or hang, and will keep malicious applications from causing harm. The value can be
     * increased if ever needed for legitimate applications.
     */
    private static final int MAX_COMBINING_CHARACTERS_PER_COLUMN = 15;

    /** The number of columns in this terminal row. */
    private final int mColumns;
    /** The text filling this terminal row. */
    public char[] mText;
    /** The number of java chars used in {@link #mText}. */
    private int mSpaceUsed;
    /** If this row has been line wrapped due to text output at the end of line. */
    boolean mLineWrap;
    /** The style bits of each cell in the row. See {@link TextStyle}. */
    final long[] mStyle;
    private TerminalHyperlink[] mLinks;
    private int[] mImagePlacementIds;
    private ArrayList<TerminalMarker> mMarkers;
    /** If this row might contain chars with width != 1, used for deactivating fast path */
    boolean mHasNonOneWidthOrSurrogateChars;

    /** Construct a blank row (containing only whitespace, ' ') with a specified style. */
    public TerminalRow(int columns, long style) {
        mColumns = columns;
        mText = new char[(int) (SPARE_CAPACITY_FACTOR * columns)];
        mStyle = new long[columns];
        clear(style);
    }

    /** NOTE: The sourceX2 is exclusive. */
    public void copyInterval(TerminalRow line, int sourceX1, int sourceX2, int destinationX) {
        copyInterval(line, sourceX1, sourceX2, destinationX, true);
    }

    /** Presentation copies never relocate command markers owned by the live buffer. */
    void copyCells(TerminalRow line, int start, int end) {
        copyInterval(line, start, end, start, false);
    }

    private TerminalRow(TerminalRow source) {
        mColumns = source.mColumns;
        mText = source.mText.clone();
        mStyle = source.mStyle.clone();
        mSpaceUsed = source.mSpaceUsed;
        mLineWrap = source.mLineWrap;
        mHasNonOneWidthOrSurrogateChars = source.mHasNonOneWidthOrSurrogateChars;
        mLinks = source.mLinks == null ? null : source.mLinks.clone();
        mImagePlacementIds = source.mImagePlacementIds == null ? null : source.mImagePlacementIds.clone();
    }

    TerminalRow snapshot() {
        return new TerminalRow(this);
    }

    int glyphStart(int column) {
        return mHasNonOneWidthOrSurrogateChars && column > 0 && column < mColumns
                && findStartOfColumn(column) == findStartOfColumn(column - 1) ? column - 1 : column;
    }

    int glyphEnd(int column) {
        return glyphStart(column) != column ? column + 1 : column;
    }

    boolean sameCells(TerminalRow other, int start, int end) {
        if (this == other || start == end) return true;
        for (int c = start; c < end; c++) {
            if (mStyle[c] != other.mStyle[c]
                    || !Objects.equals(getHyperlink(c), other.getHyperlink(c))
                    || imagePlacementId(c) != other.imagePlacementId(c)) return false;
        }
        // A range starting on the second half is not equal to one starting on a glyph.
        if (glyphStart(start) != other.glyphStart(start)) return false;
        return Arrays.equals(mText, findStartOfColumn(start), findStartOfColumn(glyphEnd(end)),
                other.mText, other.findStartOfColumn(start), other.findStartOfColumn(other.glyphEnd(end)));
    }

    private void copyInterval(TerminalRow line, int sourceX1, int sourceX2, int destinationX, boolean moveMarkers) {
        if (sourceX1 == sourceX2) return;
        boolean partialStart = line.glyphStart(sourceX1) != sourceX1;
        boolean partialEnd = line.glyphStart(sourceX2) != sourceX2;
        final int x1 = line.findStartOfColumn(partialStart ? sourceX1 + 1 : sourceX1);
        final int x2 = line.findStartOfColumn(sourceX2);
        final char[] sourceChars = (this == line) ? Arrays.copyOf(line.mText, line.mText.length) : line.mText;
        final long[] sourceStyles = this == line ? line.mStyle.clone() : line.mStyle;
        final int[] sourceImageIds = line.mImagePlacementIds == null ? null
                : this == line ? line.mImagePlacementIds.clone() : line.mImagePlacementIds;
        final TerminalHyperlink[] sourceLinks = line.mLinks == null ? null
                : this == line ? line.mLinks.clone() : line.mLinks;
        final int destinationStart = destinationX;
        if (moveMarkers) {
            final List<TerminalMarker> moving = line.markersIn(sourceX1, sourceX2);
            for (TerminalMarker marker : moving) marker.release();
            clearMarkers(destinationX, destinationX + sourceX2 - sourceX1);
            for (TerminalMarker marker : moving) marker.move(this, destinationStart + marker.column - sourceX1);
        }
        // A rectangle carries whole glyphs; either clipped half becomes a space.
        if (partialStart) setChar(destinationX++, ' ', sourceStyles[sourceX1++]);
        int nextSource = sourceX1, nextDestination = destinationX;
        for (int i = x1; i < x2;) {
            int codePoint = Character.codePointAt(sourceChars, i, x2);
            i += Character.charCount(codePoint);
            int width = WcWidth.width(codePoint);
            if (width > 0) {
                sourceX1 = nextSource;
                destinationX = nextDestination;
                nextSource += width;
                nextDestination += width;
            }
            setChar(destinationX, codePoint, sourceStyles[sourceX1], sourceLinks == null ? null : sourceLinks[sourceX1]);
            if (width == 2) mStyle[destinationX + 1] = sourceStyles[sourceX1 + 1];
            if (sourceImageIds != null) for (int cell = 0; cell < width; cell++)
                setImagePlacementId(destinationX + cell, sourceImageIds[sourceX1 + cell]);
        }
        if (partialEnd) setChar(nextDestination, ' ', sourceStyles[sourceX2 - 1]);
    }

    public int getSpaceUsed() {
        return mSpaceUsed;
    }

    /** Note that the column may end of second half of wide character. */
    public int findStartOfColumn(int column) {
        if (!mHasNonOneWidthOrSurrogateChars) return column;
        if (column == mColumns) return getSpaceUsed();

        int currentColumn = 0;
        int currentCharIndex = 0;
        while (true) {
            int codePoint = Character.codePointAt(mText, currentCharIndex, mSpaceUsed);
            int newCharIndex = currentCharIndex + Character.charCount(codePoint);
            int wcwidth = WcWidth.width(codePoint);
            if (wcwidth > 0) {
                currentColumn += wcwidth;
                if (currentColumn == column) {
                    return afterCombining(newCharIndex);
                } else if (currentColumn > column) {
                    // Wide column going past end.
                    return currentCharIndex;
                }
            }
            currentCharIndex = newCharIndex;
        }
    }

    int glyphWidth(int codePoint) {
        return mHasNonOneWidthOrSurrogateChars ? Math.max(1, WcWidth.width(codePoint)) : 1;
    }

    /** UTF-16 end of the glyph at a known base, without seeking from column zero. */
    int nextGlyphIndex(int start, int codePoint) {
        return mHasNonOneWidthOrSurrogateChars ? afterCombining(start + Character.charCount(codePoint)) : start + 1;
    }

    private int afterCombining(int index) {
        while (index < mSpaceUsed) {
            int mark = Character.codePointAt(mText, index, mSpaceUsed);
            if (WcWidth.width(mark) > 0) break;
            index += Character.charCount(mark);
        }
        return index;
    }

    private boolean wideDisplayCharacterStartingAt(int column) {
        for (int currentCharIndex = 0, currentColumn = 0; currentCharIndex < mSpaceUsed; ) {
            int codePoint = Character.codePointAt(mText, currentCharIndex, mSpaceUsed);
            currentCharIndex += Character.charCount(codePoint);
            int wcwidth = WcWidth.width(codePoint);
            if (wcwidth > 0) {
                if (currentColumn == column && wcwidth == 2) return true;
                currentColumn += wcwidth;
                if (currentColumn > column) return false;
            }
        }
        return false;
    }

    public void clear(long style) {
        mLineWrap = false;
        clearMarkers(0, mColumns + 1);
        mLinks = null;
        mImagePlacementIds = null;
        Arrays.fill(mText, ' ');
        Arrays.fill(mStyle, style);
        mSpaceUsed = mColumns;
        mHasNonOneWidthOrSurrogateChars = false;
    }

    // https://github.com/steven676/Android-Terminal-Emulator/commit/9a47042620bec87617f0b4f5d50568535668fe26
    public void setChar(int columnToSet, int codePoint, long style) {
        setChar(columnToSet, codePoint, style, null);
    }

    public void setChar(int columnToSet, int codePoint, long style, TerminalHyperlink link) {
        if (columnToSet  < 0 || columnToSet >= mStyle.length)
            throw new IllegalArgumentException("TerminalRow.setChar(): columnToSet=" + columnToSet + ", codePoint=" + codePoint + ", style=" + style);

        final int newCodePointDisplayWidth = WcWidth.width(codePoint);
        if (newCodePointDisplayWidth == 2 && columnToSet == mColumns - 1)
            throw new IllegalArgumentException("Cannot put wide character in last column");
        mStyle[columnToSet] = style;
        if (newCodePointDisplayWidth > 0) {
            if (mImagePlacementIds != null) {
                mImagePlacementIds[columnToSet] = 0;
                if (newCodePointDisplayWidth == 2 && columnToSet + 1 < mColumns) mImagePlacementIds[columnToSet + 1] = 0;
            }
            if (link != null && mLinks == null) mLinks = new TerminalHyperlink[mColumns];
            if (mLinks != null) {
                mLinks[columnToSet] = link;
                if (columnToSet + 1 < mColumns) {
                    if (newCodePointDisplayWidth == 2) mLinks[columnToSet + 1] = link;
                    else if (mHasNonOneWidthOrSurrogateChars && wideDisplayCharacterStartingAt(columnToSet)) {
                        mLinks[columnToSet + 1] = null;
                    }
                }
            }
        }

        // Fast path when we don't have any chars with width != 1
        if (!mHasNonOneWidthOrSurrogateChars) {
            if (codePoint >= Character.MIN_SUPPLEMENTARY_CODE_POINT || newCodePointDisplayWidth != 1) {
                mHasNonOneWidthOrSurrogateChars = true;
            } else {
                mText[columnToSet] = (char) codePoint;
                return;
            }
        }

        final boolean newIsCombining = newCodePointDisplayWidth <= 0;

        boolean wasExtraColForWideChar = (columnToSet > 0) && wideDisplayCharacterStartingAt(columnToSet - 1);

        if (newIsCombining) {
            // When standing at second half of wide character and inserting combining:
            if (wasExtraColForWideChar) columnToSet--;
        } else {
            // Check if we are overwriting the second half of a wide character starting at the previous column:
            if (wasExtraColForWideChar) setChar(columnToSet - 1, ' ', style);
            // Check if we are overwriting the first half of a wide character starting at the next column:
            boolean overwritingWideCharInNextColumn = newCodePointDisplayWidth == 2 && wideDisplayCharacterStartingAt(columnToSet + 1);
            if (overwritingWideCharInNextColumn) {
                setChar(columnToSet + 1, ' ', style);
                if (mLinks != null) mLinks[columnToSet + 1] = link;
            }
        }

        char[] text = mText;
        // Clearing a replaced wide character may also clear this destination cell.
        if (!newIsCombining && mLinks != null) {
            mLinks[columnToSet] = link;
            if (newCodePointDisplayWidth == 2 && columnToSet + 1 < mColumns) mLinks[columnToSet + 1] = link;
        }
        final int oldStartOfColumnIndex = findStartOfColumn(columnToSet);
        final int oldPoint = Character.codePointAt(text, oldStartOfColumnIndex, mSpaceUsed);
        final int oldCodePointDisplayWidth = WcWidth.width(oldPoint);
        final int oldNextColumnIndex = nextGlyphIndex(oldStartOfColumnIndex, oldPoint);
        final int oldCharactersUsedForColumn = oldNextColumnIndex - oldStartOfColumnIndex;

        // If MAX_COMBINING_CHARACTERS_PER_COLUMN already exist in column, then ignore adding additional combining characters.
        if (newIsCombining) {
            int combiningCharsCount = WcWidth.zeroWidthCharsCount(mText, oldStartOfColumnIndex, oldStartOfColumnIndex + oldCharactersUsedForColumn);
            if (combiningCharsCount >= MAX_COMBINING_CHARACTERS_PER_COLUMN)
                return;
        }

        // Find how many chars this column will need
        int newCharactersUsedForColumn = Character.charCount(codePoint);
        if (newIsCombining) {
            // Combining characters are added to the contents of the column instead of overwriting them, so that they
            // modify the existing contents.
            // FIXME: Unassigned characters also get width=0.
            newCharactersUsedForColumn += oldCharactersUsedForColumn;
        }

        int displacedChars = oldCodePointDisplayWidth == 1 && newCodePointDisplayWidth == 2
                && columnToSet + 2 < mColumns ? nextGlyphIndex(oldNextColumnIndex,
                        Character.codePointAt(text, oldNextColumnIndex, mSpaceUsed)) - oldNextColumnIndex : 0;
        int newNextColumnIndex = oldStartOfColumnIndex + newCharactersUsedForColumn;

        final int javaCharDifference = newCharactersUsedForColumn - oldCharactersUsedForColumn;
        if (javaCharDifference > 0) {
            // Shift the rest of the line right.
            int oldCharactersAfterColumn = mSpaceUsed - oldNextColumnIndex;
            if (mSpaceUsed + javaCharDifference > text.length) {
                // We need to grow the array
                char[] newText = new char[text.length + mColumns];
                System.arraycopy(text, 0, newText, 0, oldNextColumnIndex);
                System.arraycopy(text, oldNextColumnIndex, newText, newNextColumnIndex, oldCharactersAfterColumn);
                mText = text = newText;
            } else {
                System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, oldCharactersAfterColumn);
            }
        } else if (javaCharDifference < 0) {
            // Shift the rest of the line left.
            System.arraycopy(text, oldNextColumnIndex, text, newNextColumnIndex, mSpaceUsed - oldNextColumnIndex);
        }
        mSpaceUsed += javaCharDifference;

        // Store char. A combining character is stored at the end of the existing contents so that it modifies them:
        //noinspection ResultOfMethodCallIgnored - since we already now how many java chars is used.
        Character.toChars(codePoint, text, oldStartOfColumnIndex + (newIsCombining ? oldCharactersUsedForColumn : 0));

        if (oldCodePointDisplayWidth == 2 && newCodePointDisplayWidth == 1) {
            // Replace second half of wide char with a space. Which mean that we actually add a ' ' java character.
            if (mSpaceUsed + 1 > text.length) {
                char[] newText = new char[text.length + mColumns];
                System.arraycopy(text, 0, newText, 0, newNextColumnIndex);
                System.arraycopy(text, newNextColumnIndex, newText, newNextColumnIndex + 1, mSpaceUsed - newNextColumnIndex);
                mText = text = newText;
            } else {
                System.arraycopy(text, newNextColumnIndex, text, newNextColumnIndex + 1, mSpaceUsed - newNextColumnIndex);
            }
            text[newNextColumnIndex] = ' ';

            ++mSpaceUsed;
        } else if (oldCodePointDisplayWidth == 1 && newCodePointDisplayWidth == 2) {
            if (columnToSet == mColumns - 2) {
                // Truncate the line to the second part of this wide char:
                mSpaceUsed = newNextColumnIndex;
            } else {
                // Overwrite the contents of the next column, which mean we actually remove java characters. Due to the
                // check at the beginning of this method we know that we are not overwriting a wide char.
                int next = newNextColumnIndex + displacedChars;
                System.arraycopy(text, next, text, newNextColumnIndex, mSpaceUsed - next);
                mSpaceUsed -= displacedChars;
            }
        }
    }

    boolean isBlank() {
        if (mMarkers != null && !mMarkers.isEmpty()) return false;
        if (mLinks != null) for (TerminalHyperlink link : mLinks) if (link != null) return false;
        for (int charIndex = 0, charLen = getSpaceUsed(); charIndex < charLen; charIndex++)
            if (mText[charIndex] != ' ') return false;
        return true;
    }

    public final long getStyle(int column) {
        return mStyle[column];
    }

    public TerminalHyperlink getHyperlink(int column) {
        return mLinks == null ? null : mLinks[column];
    }

    public int imagePlacementId(int column) { return mImagePlacementIds == null ? 0 : mImagePlacementIds[column]; }
    void setImagePlacementId(int column, int id) {
        if (id != 0 && mImagePlacementIds == null) mImagePlacementIds = new int[mColumns];
        if (mImagePlacementIds != null) mImagePlacementIds[column] = id;
    }

    void addMarker(TerminalMarker marker) {
        if (mMarkers == null) mMarkers = new ArrayList<>();
        mMarkers.add(marker);
    }

    void removeMarker(TerminalMarker marker) {
        if (mMarkers != null) mMarkers.remove(marker);
    }

    private List<TerminalMarker> markersIn(int start, int end) {
        if (mMarkers == null || mMarkers.isEmpty()) return List.of();
        ArrayList<TerminalMarker> result = new ArrayList<>();
        for (TerminalMarker marker : mMarkers) {
            if (marker.column >= start && marker.column < end) result.add(marker);
        }
        return result;
    }

    void clearMarkers(int start, int end) {
        for (TerminalMarker marker : markersIn(start, end)) marker.release();
    }

    /** UTF-16 end of the cells retained on reflow; markers denote boundaries, not characters. */
    int reflowTextEnd(int requiredCells) {
        if (mLineWrap) return getSpaceUsed();
        int last = Math.min(requiredCells, mColumns);
        if (mMarkers != null) for (TerminalMarker marker : mMarkers) last = Math.max(last, marker.column);
        if (mLinks != null) for (int x = mLinks.length - 1; x >= last; x--) {
            if (mLinks[x] != null) { last = x + 1; break; }
        }
        int end = getSpaceUsed();
        int minimum = last == 0 ? 0 : findStartOfColumn(glyphEnd(last));
        while (end > minimum && mText[end - 1] == ' ') end--;
        return end;
    }

    void reflowMarkers(int oldColumn, TerminalRow target, int column) {
        for (TerminalMarker marker : markersIn(oldColumn, oldColumn + 1)) marker.move(target, column);
    }

}
