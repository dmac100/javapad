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
	private final Canvas canvas;
	private Image preview;
	private int cachedStart;
	private int cachedEnd;
	private double grabOffset = -1;
	private int firstVisible = -1;
	private int lastVisible = -1;

	Minimap(Composite parent, StyledText text, Theme theme, boolean java, IntUnaryOperator lineState) {
		this.text = text;
		this.theme = theme;
		this.lineState = lineState;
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
			if((e.stateMask & SWT.BUTTON1) != 0 && grabOffset >= 0) {
				dragTo(e.y);
			}
		});
		canvas.addListener(SWT.MouseUp, e -> {
			if(e.button == 1) {
				grabOffset = -1;
			}
		});
		text.addListener(SWT.Paint, e -> {
			if(canvas.getVisible() && (firstVisible != text.getLineIndex(0) || lastVisible != bottomLine())) {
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

	private void beginDrag(int y) {
		int height = canvas.getClientArea().height;
		if(height <= 0) {
			return;
		}
		double scale = scale(height);
		int first = text.getLineIndex(0);
		int visible = bottomLine() - first + 1;
		int start = windowStart();
		int top = (int)((first - start) * scale);
		int bottom = (int)Math.ceil((first + visible - start) * scale);
		if(y >= top && y < Math.max(top + 2, bottom)) {
			grabOffset = y - top;
			return;
		}
		// Clicking the code still centers the clicked line. If dragged from there,
		// the middle of the highlight follows the pointer.
		int row = Math.min(windowLines() - 1, (int)(Math.max(0, y) / scale));
		grabOffset = visible * scale / 2;
		text.setTopIndex(Math.max(0, start + row - visible / 2));
		canvas.redraw();
	}

	private void dragTo(int y) {
		int height = canvas.getClientArea().height;
		int visible = bottomLine() - text.getLineIndex(0) + 1;
		if(height <= 0 || visible >= windowLines()) {
			return;
		}
		// The preview itself scrolls: the highlight's available travel represents
		// the entire editor scroll range, not just the lines in the preview.
		double travel = (windowLines() - visible) * scale(height);
		double fraction = Math.max(0, Math.min(1, (y - grabOffset) / travel));
		text.setTopIndex((int)Math.round(fraction * (text.getLineCount() - visible)));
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
		int top = (int)((firstVisible - start) * scale);
		int bottom = (int)Math.ceil((lastVisible + 1 - start) * scale);
		gc.setBackground(theme.foreground);
		gc.setAlpha(38);
		gc.fillRectangle(0, top, area.width, Math.max(2, bottom - top));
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
