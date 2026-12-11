package javapad.ui.editor;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;

// Maps logical lines to the visual rows they occupy. Without wrapping a line is one row;
// with word wrap a line may take several, and everything that positions marks or draws
// the minimap has to count rows rather than lines.
final class VisualLines {
	private final StyledText text;
	private int cachedRows = -1;

	VisualLines(StyledText text) {
		this.text = text;
	}

	// Text edits and width changes can alter the number of wrapped rows.
	void invalidate() {
		cachedRows = -1;
	}

	int lineHeight() {
		return Math.max(1, text.getLineHeight());
	}

	// The top of a line in content pixels, unaffected by scrolling.
	int contentY(int line) {
		return text.getLinePixel(line) + text.getTopPixel();
	}

	// The visual row the line starts on (0-based).
	int rowOfLine(int line) {
		return Math.max(0, contentY(line) / lineHeight());
	}

	int totalRows() {
		if(cachedRows < 0) {
			cachedRows = Math.max(1, (contentY(text.getLineCount()) + lineHeight() - 1) / lineHeight());
		}
		return cachedRows;
	}

	// How many visual rows a logical line occupies.
	int rowsInLine(int line) {
		int lines = text.getLineCount();
		if(line < 0 || line >= lines) {
			return 0;
		}
		int start = rowOfLine(line);
		int end = line + 1 < lines ? rowOfLine(line + 1) : totalRows();
		return Math.max(1, end - start);
	}

	// The logical line whose first visual row is at or above the given row.
	int lineAtRow(int row) {
		int y = row * lineHeight() - text.getTopPixel();
		return text.getLineIndex(y);
	}

	int firstVisibleRow() {
		return Math.max(0, text.getTopPixel() / lineHeight());
	}

	int visibleRows() {
		int height = Math.max(1, text.getClientArea().height);
		int top = firstVisibleRow();
		int bottom = (text.getTopPixel() + height + lineHeight() - 1) / lineHeight();
		return Math.max(1, bottom - top);
	}

	// The character offsets within a line where each of its visual rows starts,
	// with the line's length as the final entry. The offsets line up with the
	// rows counted by rowsInLine, so text and marks keep the same geometry.
	int[] rowStarts(int line) {
		String content = text.getLine(line);
		int rows = rowsInLine(line);
		int[] starts = new int[rows + 1];
		starts[rows] = content.length();
		if(rows == 1) {
			return starts;
		}
		int lineStart = text.getOffsetAtLine(line);
		int baseY = text.getLocationAtOffset(lineStart).y;
		int height = lineHeight();
		for(int row = 1; row < rows; row++) {
			int target = baseY + row * height;
			int lo = starts[row - 1];
			int hi = content.length();
			while(lo < hi) {
				int mid = (lo + hi) >>> 1;
				Point p = text.getLocationAtOffset(lineStart + mid);
				if(p != null && p.y >= target) {
					hi = mid;
				} else {
					lo = mid + 1;
				}
			}
			starts[row] = lo;
		}
		return starts;
	}
}
