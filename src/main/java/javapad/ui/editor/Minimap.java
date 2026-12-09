package javapad.ui.editor;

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

	Minimap(Composite parent, StyledText text, Theme theme, boolean java, IntUnaryOperator lineState, ScrollPastEnd pastEnd) {
		this.text = text;
		this.theme = theme;
		this.lineState = lineState;
		this.pastEnd = pastEnd;
		lexer = new JavaLexer(java);
		canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED | SWT.NO_FOCUS);
		GridData data = new GridData(SWT.END, SWT.FILL, false, true);
		data.widthHint = WIDTH;
		canvas.setLayoutData(data);
		canvas.setToolTipText("Click or drag to scroll the editor");
		canvas.addListener(SWT.Paint, e -> paint(e.gc));
		canvas.addListener(SWT.Resize, e -> invalidate());
		canvas.addListener(SWT.Dispose, e -> disposePreview());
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
		text.addListener(SWT.Paint, e -> {
			if(canvas.getVisible() && (firstVisible != text.getLineIndex(0) || lastVisible != bottomLine() || shownTop != text.getTopPixel())) {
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

	private int bottomLine() {
		return text.getLineIndex(Math.max(0, text.getClientArea().height - 1));
	}

	private int windowLines() {
		return Math.min(MAX_LINES, text.getLineCount());
	}

	// Align the first and last viewports with the ends of the file, and slide
	// proportionally between them so the highlight also indicates file position.
	private int windowStart() {
		int first = text.getLineIndex(0);
		int visible = bottomLine() - first + 1;
		int lastStart = text.getLineCount() - windowLines();
		int scrollRange = Math.max(1, text.getLineCount() - visible);
		return (int)((long)first * lastStart / scrollRange);
	}

	private double scale(int height) {
		return Math.min(3.0, (double)height / windowLines());
	}

	boolean isShown() {
		return canvas.getVisible();
	}

	// The y of a line in the map when it is the first line of the view, for the overview ruler's marks.
	int lineY(int line) {
		int lines = Math.max(1, text.getLineCount());
		int visible = bottomLine() - text.getLineIndex(0) + 1;
		int lastStart = lines - windowLines();
		int scrollRange = Math.max(1, lines - visible);
		int start = (int)((long)line * lastStart / scrollRange);
		return (int)Math.round((line - start) * scale(canvas.getClientArea().height));
	}

	// The top and bottom of the highlight that shows the visible lines, in map pixels. It can
	// reach below the preview when the view is scrolled past the end of a short file.
	int[] highlight() {
		int height = canvas.getClientArea().height;
		int start = windowStart();
		double scale = scale(height);
		int lineHeight = Math.max(1, text.getLineHeight());
		int topPixel = text.getTopPixel();
		int top = (int)Math.round(((double)topPixel / lineHeight - start) * scale);
		int bottom = (int)Math.round(((double)(topPixel + text.getClientArea().height) / lineHeight - start) * scale);
		top = Math.max(0, Math.min(height - 2, top));
		bottom = Math.max(top + 2, Math.min(height, bottom));
		return new int[] {top, bottom};
	}

	private void beginDrag(int y) {
		int height = canvas.getClientArea().height;
		if(height <= 0) {
			return;
		}
		double scale = scale(height);
		int first = text.getLineIndex(0);
		int visible = bottomLine() - first + 1;
		int start = windowStart();
		int[] highlight = highlight();
		int top = highlight[0];
		int bottom = highlight[1];
		if(!(y >= top && y < Math.max(top + 2, bottom))) {
			// Clicking the code still centers the clicked line. If dragged from there,
			// the middle of the highlight follows the pointer.
			int row = Math.min(windowLines() - 1, (int)(Math.max(0, y) / scale));
			pastEnd.scrollTo(Math.max(0, start + row - visible / 2) * text.getLineHeight());
			canvas.redraw();
		}
		int lines = Math.max(1, text.getLineCount());
		dragFraction = pastEnd.maxScroll() > 0 ? (double)text.getTopPixel() / pastEnd.maxScroll() : 0;
		dragStartY = y;
		// the travel of the highlight's top over the whole scroll range
		dragTravel = (double)lines * scale * (windowLines() - visible) / Math.max(1, lines - visible);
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
		int lines = windowLines();
		if(preview == null || start < cachedStart || start + lines > cachedEnd) {
			disposePreview();
			// Cache half a window on either side so normal scrolling just blits pixels.
			cachedStart = Math.max(0, start - lines / 2);
			cachedEnd = (int)Math.min(text.getLineCount(), (long)start + lines + lines / 2);
			int count = cachedEnd - cachedStart;
			int height = (int)Math.ceil(count * scale);
			preview = new Image(canvas.getDisplay(), area.width, height);
			GC imageGC = new GC(preview);
			try {
				imageGC.setBackground(theme.background);
				imageGC.fillRectangle(0, 0, area.width, height);
				// Sample at most one source line per pixel row, even for very large files.
				int rows = Math.min(count, height);
				imageGC.setAlpha(175);
				for(int row = 0; row < rows; row++) {
					int line = scale < 1 ? Math.min(count - 1, (int)(row / scale)) : row;
					int y = scale < 1 ? row : (int)(line * scale);
					drawLine(imageGC, cachedStart + line, y, area.width);
				}
			} finally {
				imageGC.dispose();
			}
		}
		int sourceY = (int)((start - cachedStart) * scale);
		int height = Math.min(area.height, (int)Math.round(lines * scale));
		gc.setBackground(theme.background);
		gc.fillRectangle(area);
		gc.drawImage(preview, 0, sourceY, area.width, height, 0, 0, area.width, height);
		firstVisible = text.getLineIndex(0);
		lastVisible = bottomLine();
		shownTop = text.getTopPixel();
		int[] highlight = highlight();
		gc.setBackground(theme.foreground);
		gc.setAlpha(38);
		gc.fillRectangle(0, highlight[0], area.width, Math.max(2, highlight[1] - highlight[0]));
		gc.setAlpha(255);
	}

	private void drawLine(GC gc, int line, int y, int width) {
		int start = text.getOffsetAtLine(line);
		int end = line + 1 < text.getLineCount() ? text.getOffsetAtLine(line + 1) : text.getCharCount();
		String content = text.getTextRange(start, Math.min(end - start, width));
		int[] styles = lexer.styles(content, lineState.applyAsInt(line));
		int column = 0;
		int tabs = text.getTabs();
		for(int i = 0; i < content.length() && column + PADDING < width;) {
			char c = content.charAt(i);
			if(Character.isWhitespace(c)) {
				column += c == '\t' ? tabs - column % tabs : 1;
				i++;
			} else {
				int from = i++;
				while(i < content.length() && !Character.isWhitespace(content.charAt(i)) && styles[i] == styles[from]) {
					i++;
				}
				gc.setForeground(theme.colorFor(styles[from]));
				gc.drawLine(PADDING + column, y, PADDING + column + i - from - 1, y);
				column += i - from;
			}
		}
	}
}
