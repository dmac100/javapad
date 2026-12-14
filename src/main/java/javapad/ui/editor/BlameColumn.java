package javapad.ui.editor;

import javapad.ui.Theme;

import java.util.HashMap;
import java.util.Map;
import javapad.feature.git.engine.Blame;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;

// The blame view of an editor: a block of colour behind the line numbers for each run of lines from one commit
// (darker for a more recent one), with a popup about the commit when the mouse rests on it.
class BlameColumn {
	// how long to wait for a pause in typing before asking git again
	private static final int RELOAD_DELAY = 500;
	// between the end of a block and the start of the line's text
	private static final int GAP = 3;

	private final StyledText text;
	private final Theme theme;
	private final CodeEditor.BlameSource source;
	private final BlamePopup popup;
	private final Map<Integer, Color> colors = new HashMap<Integer, Color>();
	private Blame blame;
	private int request;
	private boolean closed;

	BlameColumn(StyledText text, Theme theme, CodeEditor.BlameSource source) {
		this.text = text;
		this.theme = theme;
		this.source = source;
		this.popup = new BlamePopup(text, theme, source);
	}

	// Asks git again about the current text; the old colours stay until the answer is in.
	void reload() {
		int mine = ++request;
		source.load(text.getText(), result -> {
			if(closed || text.isDisposed() || mine != request || result == null || result.sameAs(blame)) {
				return;
			}
			popup.close();
			blame = result;
			text.redraw();
		});
	}

	// The text changed: lines "first" to "first + removed" became "first" to "first + added".
	void edited(int first, int removed, int added) {
		popup.close();
		if(blame != null) {
			blame = blame.edited(first, removed, added);
		}
		int mine = ++request;
		text.getDisplay().timerExec(RELOAD_DELAY, () -> {
			if(!closed && !text.isDisposed() && mine == request) {
				reload();
			}
		});
	}

	void close() {
		closed = true;
		popup.close();
	}

	// Paints the blocks over the line numbers of the visible lines, and the numbers again on top of them.
	void paint(GC gc) {
		if(blame == null) {
			return;
		}
		int lines = text.getLineCount();
		int first = text.getTopIndex();
		int visible = text.getClientArea().height / Math.max(1, text.getLineHeight()) + 2;
		gc.setFont(theme.font);
		for(int line = first; line < Math.min(lines, first + visible); line++) {
			Blame.Origin origin = blame.line(line);
			if(origin == null) {
				continue;
			}
			int right = blockRight(line);
			if(right <= 0) {
				continue;
			}
			int start = text.getOffsetAtLine(line);
			int y = text.getLinePixel(line);
			// a wrapped line's block covers all of its rows
			int height = Math.max(1, text.getLinePixel(line + 1) - y);
			int[] rgb = blame.shade(origin, theme.dark);
			gc.setBackground(color(rgb));
			gc.fillRectangle(0, y, right, height);
			if(!blame.continues(line)) {
				gc.setForeground(theme.background);
				gc.drawLine(0, y, right - 1, y);
			}
			gc.setForeground(theme.foreground);
			// right aligned a character before the text, where the editor's own line numbers are
			String number = String.valueOf(line + 1);
			int x = right + GAP - gc.textExtent("0").x - gc.textExtent(number).x;
			gc.drawString(number, x, y + text.getBaseline(start) - gc.getFontMetrics().getAscent() - gc.getFontMetrics().getLeading(), true);
		}
	}

	// where the line number column of a line ends; it moves with horizontal scrolling
	private int blockRight(int line) {
		return text.getLocationAtOffset(text.getOffsetAtLine(line)).x - GAP;
	}

	private Color color(int[] rgb) {
		return colors.computeIfAbsent(rgb[0] << 16 | rgb[1] << 8 | rgb[2], k -> new Color(rgb[0], rgb[1], rgb[2]));
	}

	// the commit whose block is at the point, or null
	Blame.Origin originAt(int x, int y) {
		if(blame == null || y < 0 || y >= text.getClientArea().height) {
			return null;
		}
		int line = text.getLineIndex(y);
		if(line < 0 || line >= text.getLineCount() || y >= text.getLinePixel(line + 1)) {
			return null;
		}
		return x >= 0 && x < blockRight(line) ? blame.line(line) : null;
	}

	// Called as the mouse moves over the editor; true if it is on a block.
	boolean hover(int x, int y) {
		Blame.Origin origin = originAt(x, y);
		if(origin == null) {
			popup.leave();
			return false;
		}
		int line = text.getLineIndex(y);
		Point at = new Point(Math.max(x + 8, blockRight(line)), text.getLinePixel(line));
		popup.hover(origin, text.toDisplay(at));
		return true;
	}

	void exit() {
		popup.leave();
	}
}
