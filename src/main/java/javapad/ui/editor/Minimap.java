package javapad.ui.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import javapad.ui.Theme;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

// A compact, scrolling preview of the code around the editor viewport.
final class Minimap {
	private static final int WIDTH = 104;
	private static final int PADDING = 3;
	private static final int MAX_LINES = 400;
	private final StyledText text;
	private final Theme theme;
	private final JavaLexer lexer;
	private final IntUnaryOperator lineState;
	private final ScrollPastEnd pastEnd;
	private final VisualLines visual;
	private final Canvas canvas;
	private Image preview;
	private int cachedStart;
	private int cachedEnd;
	// the scroll fraction and pointer y at the start of a drag, and the travel of
	// the highlight's top over the whole scroll range, fixed for that drag
	private double dragFraction;
	private int dragStartY;
	private double dragTravel = -1;
	private int firstVisible = -1;
	private int lastVisible = -1;
	private int shownTop = -1;

	Minimap(Composite parent, StyledText text, Theme theme, boolean java, IntUnaryOperator lineState, ScrollPastEnd pastEnd, VisualLines visual) {
		this.text = text;
		this.theme = theme;
		this.lineState = lineState;
		this.pastEnd = pastEnd;
		this.visual = visual;
		lexer = new JavaLexer(java);
		canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED | SWT.NO_FOCUS);
		GridData data = new GridData(SWT.END, SWT.FILL, false, true);
		data.widthHint = WIDTH;
		canvas.setLayoutData(data);
		canvas.setToolTipText("Click or drag to scroll the editor");
		canvas.addListener(SWT.Paint, e -> paint(e.gc));
		canvas.addListener(SWT.Resize, e -> invalidate());
		canvas.addListener(SWT.Dispose, e -> disposePreview());
		// a narrower or wider editor re-wraps its lines, so the cached rows are stale
		text.addListener(SWT.Resize, e -> invalidate());
		canvas.addListener(SWT.MouseDown, e -> {
			if(e.button == 1) {
				beginDrag(e.y);
			}
		});
		canvas.addListener(SWT.MouseMove, e -> {
			if((e.stateMask & SWT.BUTTON1) != 0 && dragTravel > 0) {
				dragTo(e.y);
			}
		});
		canvas.addListener(SWT.MouseUp, e -> {
			if(e.button == 1) {
				dragTravel = -1;
			}
		});
		// the wheel over the map scrolls the editor in whole lines, like the wheel over the code
		LineScroll.install(canvas, text, pastEnd::scrollTo);
		text.addListener(SWT.Paint, e -> {
			if(canvas.getVisible() && (firstVisible != visual.firstVisibleRow() || lastVisible != lastVisibleRow() || shownTop != text.getTopPixel())) {
				canvas.redraw();
			}
		});
		setShown(theme.showMinimap);
	}

	void setShown(boolean shown) {
		((GridData)canvas.getLayoutData()).exclude = !shown;
		canvas.setVisible(shown);
		text.getVerticalBar().setVisible(!shown);
		invalidate();
	}

	void invalidate() {
		disposePreview();
		if(canvas.getVisible()) {
			canvas.redraw();
		}
	}

	private void disposePreview() {
		if(preview != null) {
			preview.dispose();
			preview = null;
		}
	}

	private int lastVisibleRow() {
		return visual.firstVisibleRow() + visual.visibleRows() - 1;
	}

	private int windowRows() {
		return Math.min(MAX_LINES, visual.totalRows());
	}

	// Align the first and last viewports with the ends of the file, and slide
	// proportionally between them so the highlight also indicates file position.
	private int windowStart() {
		int first = visual.firstVisibleRow();
		int visible = visual.visibleRows();
		int lastStart = Math.max(0, visual.totalRows() - windowRows());
		int scrollRange = Math.max(1, visual.totalRows() - visible);
		int start = (int)((long)first * lastStart / scrollRange);
		// Scrolling past the end pushes the first visible row beyond the final
		// window, but the preview still stops at the end of the file. Clamping
		// keeps the drawn source rectangle inside the cached image.
		return Math.max(0, Math.min(lastStart, start));
	}

	private double scale(int height) {
		return Math.min(3.0, (double)height / windowRows());
	}

	boolean isShown() {
		return canvas.getVisible();
	}

	// The y of a visual row in the map when it is the first row of the view.
	int rowY(int row) {
		int rows = visual.totalRows();
		int visible = visual.visibleRows();
		int lastStart = rows - windowRows();
		int scrollRange = Math.max(1, rows - visible);
		int start = (int)((long)row * lastStart / scrollRange);
		return (int)Math.round((row - start) * scale(canvas.getClientArea().height));
	}

	// The y of a logical line in the map, at the row where the line starts.
	int lineY(int line) {
		return rowY(visual.rowOfLine(line));
	}

	// The top and bottom of the highlight that shows the visible lines, in map pixels. It can
	// reach below the preview when the view is scrolled past the end of a short file.
	int[] highlight() {
		int height = canvas.getClientArea().height;
		int start = windowStart();
		double scale = scale(height);
		int lineHeight = visual.lineHeight();
		int topPixel = text.getTopPixel();
		int top = (int)Math.round(((double)topPixel / lineHeight - start) * scale);
		int bottom = (int)Math.round(((double)(topPixel + text.getClientArea().height) / lineHeight - start) * scale);
		top = Math.max(0, Math.min(height - 2, top));
		bottom = Math.max(top + 2, Math.min(height, bottom));
		return new int[] {top, bottom};
	}

	// The visual row the map is showing at the given y.
	int rowAt(int y) {
		int height = canvas.getClientArea().height;
		int rows = visual.totalRows();
		if(height <= 0 || rows <= 0) {
			return 0;
		}
		int start = windowStart();
		int row = start + (int)(Math.max(0, y) / scale(height));
		return Math.max(0, Math.min(rows - 1, row));
	}

	private void beginDrag(int y) {
		int height = canvas.getClientArea().height;
		if(height <= 0) {
			return;
		}
		double scale = scale(height);
		int visible = visual.visibleRows();
		int[] highlight = highlight();
		int top = highlight[0];
		int bottom = highlight[1];
		if(!(y >= top && y < Math.max(top + 2, bottom))) {
			// Clicking the code scrolls the clicked row straight to the top. If
			// dragged from there, the highlight moves on from that position.
			pastEnd.scrollTo(rowAt(y) * visual.lineHeight());
			canvas.redraw();
		}
		int rows = visual.totalRows();
		dragFraction = pastEnd.maxScroll() > 0 ? (double)text.getTopPixel() / pastEnd.maxScroll() : 0;
		dragStartY = y;
		// the travel of the highlight's top over the whole scroll range
		dragTravel = (double)rows * scale * (windowRows() - visible) / Math.max(1, rows - visible);
	}

	private void dragTo(int y) {
		int height = canvas.getClientArea().height;
		if(height <= 0 || dragTravel <= 0) {
			return;
		}
		// Relative to where the drag began, with a fixed scale: the number of visible
		// lines changes near the end of the file, which would make the target jump.
		double fraction = Math.max(0, Math.min(1, dragFraction + (y - dragStartY) / dragTravel));
		pastEnd.scrollTo((int)Math.round(fraction * pastEnd.maxScroll()));
		canvas.redraw();
	}

	private void paint(GC gc) {
		Rectangle area = canvas.getClientArea();
		if(area.width == 0 || area.height == 0) {
			return;
		}
		double scale = scale(area.height);
		int start = windowStart();
		int rows = windowRows();
		if(preview == null || start < cachedStart || start + rows > cachedEnd) {
			disposePreview();
			// Cache half a window on either side so normal scrolling just blits pixels.
			cachedStart = Math.max(0, start - rows / 2);
			cachedEnd = (int)Math.min(visual.totalRows(), (long)start + rows + rows / 2);
			List<Row> content = rowsIn(cachedStart, cachedEnd);
			int count = content.size();
			int height = (int)Math.ceil(count * scale);
			preview = new Image(canvas.getDisplay(), area.width, height);
			GC imageGC = new GC(preview);
			try {
				imageGC.setBackground(theme.background);
				imageGC.fillRectangle(0, 0, area.width, height);
				// Sample at most one source row per pixel row, even for very large files.
				int drawRows = Math.min(count, height);
				imageGC.setAlpha(175);
				for(int i = 0; i < drawRows; i++) {
					int source = scale < 1 ? Math.min(count - 1, (int)(i / scale)) : i;
					int y = scale < 1 ? i : (int)(source * scale);
					drawRow(imageGC, content.get(source), y, area.width);
				}
			} finally {
				imageGC.dispose();
			}
		}
		int sourceY = (int)((start - cachedStart) * scale);
		int height = Math.min(area.height, (int)Math.round(rows * scale));
		gc.setBackground(theme.background);
		gc.fillRectangle(area);
		gc.drawImage(preview, 0, sourceY, area.width, height, 0, 0, area.width, height);
		firstVisible = visual.firstVisibleRow();
		lastVisible = lastVisibleRow();
		shownTop = text.getTopPixel();
		int[] highlight = highlight();
		gc.setBackground(theme.foreground);
		gc.setAlpha(38);
		gc.fillRectangle(0, highlight[0], area.width, Math.max(2, highlight[1] - highlight[0]));
		gc.setAlpha(255);
	}

	// The wrapped rows between two visual row indexes, ready to draw.
	List<Row> rowsIn(int fromRow, int toRow) {
		List<Row> rows = new ArrayList<Row>();
		int lines = text.getLineCount();
		int line = visual.lineAtRow(fromRow);
		int row = visual.rowOfLine(line);
		while(line < lines && row < toRow) {
			String content = text.getLine(line);
			int[] styles = lexer.styles(content, lineState.applyAsInt(line));
			int[] starts = visual.rowStarts(line);
			for(int i = 0; i < starts.length - 1 && row < toRow; i++, row++) {
				if(row >= fromRow) {
					int from = starts[i];
					int to = starts[i + 1];
					rows.add(new Row(content, styles, from, to - from));
				}
			}
			line++;
			if(line < lines) {
				row = visual.rowOfLine(line);
			}
		}
		return rows;
	}

	private void drawRow(GC gc, Row row, int y, int width) {
		int column = 0;
		int tabs = text.getTabs();
		int end = row.offset + row.length;
		for(int i = row.offset; i < end && column + PADDING < width;) {
			char c = row.content.charAt(i);
			if(Character.isWhitespace(c)) {
				column += c == '\t' ? tabs - column % tabs : 1;
				i++;
			} else {
				int from = i++;
				while(i < end && !Character.isWhitespace(row.content.charAt(i)) && row.styles[i] == row.styles[from]) {
					i++;
				}
				gc.setForeground(theme.colorFor(row.styles[from]));
				if(i - from == 1) {
					gc.drawPoint(PADDING + column, y);
				} else {
					gc.drawLine(PADDING + column, y, PADDING + column + i - from - 1, y);
				}
				column += i - from;
			}
		}
	}

	// A piece of a logical line that sits on one visual row.
	private static final class Row {
		final String content;
		final int[] styles;
		final int offset;
		final int length;

		Row(String content, int[] styles, int offset, int length) {
			this.content = content;
			this.styles = styles;
			this.offset = offset;
			this.length = length;
		}
	}
}
