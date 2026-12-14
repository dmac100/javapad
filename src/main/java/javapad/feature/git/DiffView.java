package javapad.feature.git;

import javapad.ui.Theme;
import javapad.ui.editor.WhitespaceMarks;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

// Shows a unified diff with added and removed lines coloured, the old and new line numbers in the margin, and a menu to show whitespace or ignore it.
public class DiffView {
	private static final int PAD = 4;
	private final StyledText text;
	private final Theme theme;
	private boolean showWhitespace;
	private boolean ignoreWhitespace;
	// the old and new line number of each line of the text, 0 where the line has none
	private int[] oldNumbers = new int[0];
	private int[] newNumbers = new int[0];
	private int digits = 1;

	// reload: called when the whitespace option changes, to load the diff again (git leaves out the whitespace changes)
	DiffView(StyledText text, Theme theme, Runnable reload) {
		this.text = text;
		this.theme = theme;
		this.showWhitespace = theme.showWhitespace;
		text.addListener(SWT.Paint, e -> paint(e.gc));
		Menu menu = new Menu(text.getShell(), SWT.POP_UP);
		MenuItem whitespace = new MenuItem(menu, SWT.CHECK);
		whitespace.setText("Show Whitespace");
		whitespace.setSelection(showWhitespace);
		whitespace.addListener(SWT.Selection, e -> {
			showWhitespace = whitespace.getSelection();
			text.redraw();
		});
		MenuItem ignore = new MenuItem(menu, SWT.CHECK);
		ignore.setText("Ignore Whitespace");
		ignore.addListener(SWT.Selection, e -> {
			ignoreWhitespace = ignore.getSelection();
			reload.run();
		});
		text.setMenu(menu);
	}

	boolean ignoreWhitespace() {
		return ignoreWhitespace;
	}

	void clear() {
		show("", 0);
	}

	// Replaces the text of the widget and colours the diff lines from line "from" on (0-based).
	void show(String content, int from) {
		text.setText(content);
		text.setForeground(theme.foreground);
		text.setBackground(theme.background);
		numberLines(from);
		for(int line = from; line < text.getLineCount(); line++) {
			String s = text.getLine(line);
			StyleRange r = new StyleRange();
			r.start = text.getOffsetAtLine(line);
			r.length = s.length();
			if(s.startsWith("+++") || s.startsWith("---") || s.startsWith("diff ") || s.startsWith("index ") || s.startsWith("new file") || s.startsWith("deleted file")
				|| s.startsWith("rename ") || s.startsWith("similarity ")) {
				r.foreground = theme.gutter;
				r.fontStyle = SWT.BOLD;
			} else if(s.startsWith("@@")) {
				r.foreground = theme.diffHunk;
			} else if(s.startsWith("+")) {
				r.background = theme.diffAdded;
				r.foreground = theme.foreground;
			} else if(s.startsWith("-")) {
				r.background = theme.diffRemoved;
				r.foreground = theme.foreground;
			} else {
				continue;
			}
			text.setStyleRange(r);
			if(r.background != null && s.length() > 0) {
				text.setLineBackground(line, 1, r.background);
			}
		}
	}

	// Works out the line numbers from the hunk headers ("@@ -12,5 +14,6 @@"), and makes room for them in the margin.
	private void numberLines(int from) {
		int lines = text.getLineCount();
		oldNumbers = new int[lines];
		newNumbers = new int[lines];
		boolean inHunk = false;
		int oldLine = 0;
		int newLine = 0;
		int max = 0;
		for(int i = from; i < lines; i++) {
			String s = text.getLine(i);
			if(s.startsWith("@@")) {
				int[] start = hunkStart(s);
				inHunk = start != null;
				if(inHunk) {
					oldLine = start[0];
					newLine = start[1];
				}
			} else if(s.startsWith("diff ")) {
				inHunk = false;
			} else if(inHunk && s.startsWith("+")) {
				newNumbers[i] = newLine++;
			} else if(inHunk && s.startsWith("-")) {
				oldNumbers[i] = oldLine++;
			} else if(inHunk && !s.startsWith("\\")) {
				oldNumbers[i] = oldLine++;
				newNumbers[i] = newLine++;
			}
			max = Math.max(max, Math.max(oldNumbers[i], newNumbers[i]));
		}
		digits = String.valueOf(Math.max(1, max)).length();
		GC gc = new GC(text);
		int width = max == 0 ? 0 : PAD + 2 * digits * gc.stringExtent("0").x + PAD * 2;
		gc.dispose();
		text.setLeftMargin(width + 2);
	}

	// the first old and new line of a hunk header, or null if it is not one
	static int[] hunkStart(String header) {
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)").matcher(header);
		return m.find() ? new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : null;
	}

	private void paint(GC gc) {
		if(showWhitespace) {
			WhitespaceMarks.paint(text, gc, theme.foreground);
		}
		int height = text.getClientArea().height;
		int cw = gc.stringExtent("0").x;
		int oldRight = PAD + digits * cw;
		int newRight = oldRight + PAD + digits * cw;
		gc.setForeground(theme.gutter);
		for(int line = text.getTopIndex(); line < Math.min(text.getLineCount(), oldNumbers.length); line++) {
			int y = text.getLinePixel(line);
			if(y > height) {
				break;
			}
			draw(gc, oldNumbers[line], oldRight, y);
			draw(gc, newNumbers[line], newRight, y);
		}
	}

	private static void draw(GC gc, int number, int right, int y) {
		if(number > 0) {
			String s = String.valueOf(number);
			gc.drawString(s, right - gc.stringExtent(s).x, y, true);
		}
	}
}
