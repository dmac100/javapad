package javapad.ui.git;

import javapad.ui.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import javapad.git.LineDiff;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Cursor;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;

// A strip beside a comparison with a mark for every difference, placed by where it is in the files. Clicking a mark
// goes to it. Green is added, red removed and blue changed.
class DiffRuler {
	static final int WIDTH = 14;
	static final int MIN_MARK = 4;
	static final int SLOP = 2;

	private final Canvas canvas;
	private final Theme theme;
	private List<LineDiff.Block> blocks = new ArrayList<LineDiff.Block>();
	private int rows;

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
		canvas.addListener(SWT.Dispose, e -> hand.dispose());
	}

	Canvas getControl() {
		return canvas;
	}

	void setBlocks(List<LineDiff.Block> list, int total) {
		blocks = list;
		rows = total;
		canvas.redraw();
	}

	static Color color(Theme theme, int kind) {
		return kind == LineDiff.ADDED ? theme.modified : kind == LineDiff.REMOVED ? theme.errorMark : theme.diffHunk;
	}

	private int top(LineDiff.Block b) {
		int height = canvas.getClientArea().height - MIN_MARK;
		return (int)((long)b.start * height / Math.max(1, rows));
	}

	private int height(LineDiff.Block b) {
		int height = canvas.getClientArea().height - MIN_MARK;
		return Math.max(MIN_MARK, (int)((long)b.length * height / Math.max(1, rows)));
	}

	private LineDiff.Block at(int y) {
		for(LineDiff.Block b : blocks) {
			if(y >= top(b) - SLOP && y < top(b) + height(b) + SLOP) {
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
			gc.setBackground(color(theme, b.kind));
			gc.fillRectangle(2, top(b), area.width - 4, height(b));
		}
	}
}
