package javapad.feature.git;

import javapad.ui.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import javapad.feature.git.engine.LineDiff;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Cursor;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.ScrollBar;

// A strip beside a comparison with a mark for every difference, placed by where it is in the files. Clicking a mark
// goes to it. Green is added, red removed and blue changed.
//
// Once attach() has been given the text beside the strip, a mark is drawn where that text's scrollbar thumb is when the
// block is at the top of the text, using the scrollbar's real track and thumb geometry, so it lines up with the
// scrollbar however the platform insets the track or sizes the thumb, and with wrapped or uneven lines. Without it the
// marks are placed proportionally over the strip's height.
class DiffRuler {
	static final int WIDTH = 14;
	static final int MIN_MARK = 4;
	static final int SLOP = 2;

	private final Canvas canvas;
	private final Theme theme;
	private final Listener textResized = e -> redraw();
	private List<LineDiff.Block> blocks = new ArrayList<LineDiff.Block>();
	private int rows;
	private StyledText text;

	DiffRuler(Composite parent, Theme theme, IntConsumer goToRow) {
		this.theme = theme;
		canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED);
		canvas.addListener(SWT.Paint, e -> paint(e.gc));
		canvas.addListener(SWT.Resize, e -> canvas.redraw());
		canvas.addListener(SWT.MouseDown, e -> {
			LineDiff.Block hit = at(e.y);
			if(e.button == 1 && hit != null) {
				goToRow.accept(hit.start);
			}
		});
		Cursor hand = new Cursor(canvas.getDisplay(), SWT.CURSOR_HAND);
		canvas.addListener(SWT.MouseMove, e -> canvas.setCursor(at(e.y) == null ? null : hand));
		canvas.addListener(SWT.Dispose, e -> {
			hand.dispose();
			detach();
		});
	}

	Canvas getControl() {
		return canvas;
	}

	// The text whose scrollbar the marks should line up with: the pane directly beside this strip.
	void attach(StyledText source) {
		detach();
		text = source;
		text.addListener(SWT.Resize, textResized);
		redraw();
	}

	private void detach() {
		if(text != null && !text.isDisposed()) {
			text.removeListener(SWT.Resize, textResized);
		}
		text = null;
	}

	private void redraw() {
		if(!canvas.isDisposed()) {
			canvas.redraw();
		}
	}

	// visible is kept so existing callers still compile; the scrollbar now supplies the thumb size.
	void setBlocks(List<LineDiff.Block> list, int total, int visible) {
		blocks = list;
		rows = Math.max(0, total);
		redraw();
	}

	static Color color(Theme theme, int kind) {
		return kind == LineDiff.ADDED ? theme.modified : kind == LineDiff.REMOVED ? theme.errorMark : theme.diffHunk;
	}

	// Fallback: the y of the top edge of a row, proportionally over a strip of the given height.
	static int markY(int row, int rows, int height) {
		int total = Math.max(1, rows);
		return (int)((long)Math.max(0, Math.min(row, total)) * Math.max(0, height) / total);
	}

	// The y, in the text's content, of the top of a row, whatever the scroll position, wrapping or line heights.
	private int contentY(int row) {
		int line = Math.max(0, Math.min(row, text.getLineCount()));
		return text.getLinePixel(line) + text.getTopPixel();
	}

	// {y, height} in strip coordinates from the text's scrollbar, or null when there is no usable scrollbar (none
	// attached, hidden, or a platform that reports no track).
	private int[] scrollbarSpan(LineDiff.Block b) {
		if(text == null || text.isDisposed()) {
			return null;
		}
		ScrollBar bar = text.getVerticalBar();
		if(bar == null) {
			return null;
		}
		Rectangle track = bar.getThumbTrackBounds();
		Rectangle thumb = bar.getThumbBounds();
		int content = bar.getMaximum();
		int range = content - bar.getThumb();
		if(track.height <= 0 || thumb.height <= 0 || content <= 0 || range <= 0) {
			return null;
		}
		// The track's top in this strip's coordinates. The bar's bounds are relative to the text.
		Point origin = canvas.toControl(text.toDisplay(track.x, track.y));
		int startPixel = contentY(b.start);
		int endPixel = contentY(b.start + b.length);
		int travel = Math.max(0, track.height - thumb.height);
		int y = origin.y + (int)((long)Math.min(startPixel, range) * travel / range);
		int len = (int)((long)Math.max(0, endPixel - startPixel) * track.height / content);
		return new int[] { y, Math.max(MIN_MARK, len) };
	}

	// {y, height} of a block's mark, kept inside the strip. A mark shorter than MIN_MARK is only grown downward.
	private int[] span(LineDiff.Block b) {
		int h = canvas.getClientArea().height;
		int[] s = scrollbarSpan(b);
		if(s == null) {
			// Proportional fallback: a short mark or a removal (which covers no rows) is centred on its position.
			int top = markY(b.start, rows, h);
			int bottom = markY(b.start + b.length, rows, h);
			int len = Math.max(MIN_MARK, bottom - top);
			s = new int[] { (top + bottom) / 2 - len / 2, len };
		}
		int len = Math.min(s[1], Math.max(MIN_MARK, h));
		int y = Math.max(0, Math.min(s[0], Math.max(0, h - len)));
		return new int[] { y, len };
	}

	private LineDiff.Block at(int y) {
		for(LineDiff.Block b : blocks) {
			int[] s = span(b);
			if(y >= s[0] - SLOP && y < s[0] + s[1] + SLOP) {
				return b;
			}
		}
		return null;
	}

	private void paint(GC gc) {
		Rectangle area = canvas.getClientArea();
		gc.setBackground(theme.background);
		gc.fillRectangle(area);
		for(LineDiff.Block b : blocks) {
			int[] s = span(b);
			gc.setBackground(color(theme, b.kind));
			gc.fillRectangle(2, s[0], area.width - 4, s[1]);
		}
	}
}
