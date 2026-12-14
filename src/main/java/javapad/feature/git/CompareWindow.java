package javapad.feature.git;

import javapad.plugin.Ide;
import javapad.ui.Theme;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.editor.EditorTabs;
import javapad.ui.editor.ReadOnlyText;
import javapad.ui.editor.WhitespaceMarks;

import java.util.ArrayList;
import java.util.List;
import javapad.feature.git.engine.LineDiff;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

// Two versions of a file side by side, lined up and scrolling together. With several files, a list on the left chooses the file.
public class CompareWindow {
	private final Ide w;
	private final GitActions git;
	private final List<Entry> entries;
	private final Source source;
	private final Theme theme;
	private final Shell shell;
	private final StyledText left;
	private final StyledText right;
	private final DiffRuler ruler;
	// the runs of rows that differ, for the markers in the margins
	private List<LineDiff.Block> blocks = new ArrayList<LineDiff.Block>();
	private boolean syncing;
	private final int[] leftSeen = new int[2];
	private final int[] rightSeen = new int[2];
	// the side the context menu was opened on
	private StyledText menuTarget;
	// the line number of each row on each side, 0 where the side has no line
	private int[] leftNumbers = new int[0];
	private int[] rightNumbers = new int[0];
	private int digits = 1;
	private boolean showWhitespace;
	private boolean ignoreWhitespace;
	// the two versions on show, to compare again when the whitespace option changes
	private String before;
	private String after;
	private int generation;
	private static final int MARKER_WIDTH = 4;

	static class Entry {
		final String path;
		final String state;
		// where the file was before, for a rename; otherwise the same as path
		final String oldPath;

		Entry(String path, String state, String oldPath) {
			this.path = path;
			this.state = state;
			this.oldPath = oldPath == null ? path : oldPath;
		}
	}

	interface Source {
		// Reads both versions of the file: {left, right}. Called on a worker thread.
		String[] versions(Entry entry);
	}

	// parent: the window this one belongs to (a dialog, when it is opened from a dialog)
	static void open(Ide w, GitActions git, Shell parent, String title, String leftTitle, String rightTitle, List<Entry> entries, Source source) {
		if(entries.isEmpty()) {
			ConfirmDialog.message(parent, title, "There are no differences.", SWT.ICON_INFORMATION);
			return;
		}
		new CompareWindow(w, git, parent, title, leftTitle, rightTitle, entries, source);
	}

	CompareWindow(Ide w, GitActions git, Shell parent, String title, String leftTitle, String rightTitle, List<Entry> entries, Source source) {
		this.w = w;
		this.git = git;
		this.entries = entries;
		this.source = source;
		this.theme = w.theme();
		this.showWhitespace = theme.showWhitespace;
		shell = new Shell(parent, SWT.SHELL_TRIM);
		shell.setText(title);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		shell.setLayout(layout);
		shell.setBackground(theme.chrome);
		SashForm outer = new SashForm(shell, SWT.HORIZONTAL);
		outer.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		EditorTabs.styleSash(outer);
		Table list = null;
		if(entries.size() > 1) {
			list = new Table(outer, SWT.FULL_SELECTION | SWT.SINGLE | SWT.BORDER | SWT.V_SCROLL);
			list.setHeaderVisible(true);
			String[] titles = {"File", "State"};
			int[] widths = {260, 80};
			for(int i = 0; i < titles.length; i++) {
				TableColumn c = new TableColumn(list, SWT.NONE);
				c.setText(titles[i]);
				c.setWidth(widths[i]);
			}
			list.setBackground(theme.background);
			list.setForeground(theme.foreground);
			list.setHeaderBackground(theme.chrome);
			list.setHeaderForeground(theme.foreground);
			for(Entry e : entries) {
				new TableItem(list, SWT.NONE).setText(new String[] {e.path, e.state});
			}
		}
		Composite sides = new Composite(outer, SWT.NONE);
		GridLayout sl = new GridLayout(3, false);
		sl.marginWidth = 0;
		sl.marginHeight = 0;
		sl.horizontalSpacing = 2;
		sl.verticalSpacing = 0;
		sides.setLayout(sl);
		sides.setBackground(theme.chrome);
		header(sides, leftTitle);
		header(sides, rightTitle);
		header(sides, "");
		left = text(sides);
		right = text(sides);
		ruler = new DiffRuler(sides, theme, row -> showRow(row));
		// the strip is beside the right text, whose scrollbar its marks line up with
		ruler.attach(right);
		GridData rulerData = new GridData(SWT.FILL, SWT.FILL, false, true);
		rulerData.widthHint = DiffRuler.WIDTH;
		ruler.getControl().setLayoutData(rulerData);
		left.addListener(SWT.Paint, e -> paintMarkers(left, leftNumbers, e.gc));
		right.addListener(SWT.Paint, e -> paintMarkers(right, rightNumbers, e.gc));
		Menu menu = new Menu(shell, SWT.POP_UP);
		MenuItem copy = new MenuItem(menu, SWT.PUSH);
		copy.setText("Copy");
		copy.addListener(SWT.Selection, e -> copy(menuTarget));
		new MenuItem(menu, SWT.SEPARATOR);
		MenuItem whitespace = new MenuItem(menu, SWT.CHECK);
		whitespace.setText("Show Whitespace");
		whitespace.setSelection(showWhitespace);
		whitespace.addListener(SWT.Selection, e -> {
			showWhitespace = whitespace.getSelection();
			left.redraw();
			right.redraw();
		});
		MenuItem ignore = new MenuItem(menu, SWT.CHECK);
		ignore.setText("Ignore Whitespace");
		ignore.addListener(SWT.Selection, e -> {
			ignoreWhitespace = ignore.getSelection();
			if(before != null) {
				show(before, after, true);
			}
		});
		left.addListener(SWT.MenuDetect, e -> menuTarget = left);
		right.addListener(SWT.MenuDetect, e -> menuTarget = right);
		left.setMenu(menu);
		right.setMenu(menu);
		left.addListener(SWT.Paint, e -> follow(left, right));
		right.addListener(SWT.Paint, e -> follow(right, left));
		if(list != null) {
			outer.setWeights(new int[] {20, 80});
			Table chooser = list;
			chooser.addListener(SWT.Selection, e -> load(chooser.getSelectionIndex()));
		}
		Rectangle b = parent.getBounds();
		shell.setSize(Math.min(1300, Math.max(700, b.width - 40)), Math.min(760, Math.max(400, b.height - 60)));
		Point size = shell.getSize();
		shell.setLocation(b.x + (b.width - size.x) / 2, b.y + (b.height - size.y) / 2);
		shell.open();
		if(list != null) {
			list.setSelection(0);
		}
		load(0);
	}

	void header(Composite parent, String text) {
		Label l = new Label(parent, SWT.NONE);
		l.setText(text);
		l.setBackground(theme.chrome);
		l.setForeground(theme.foreground);
		GridData data = new GridData(SWT.FILL, SWT.CENTER, !text.isEmpty(), false);
		// the same hint for both sides, so they share the width equally; none for the column of the ruler
		data.widthHint = text.isEmpty() ? DiffRuler.WIDTH : 100;
		l.setLayoutData(data);
	}

	StyledText text(Composite parent) {
		StyledText t = new StyledText(parent, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL | SWT.READ_ONLY);
		GridData data = new GridData(SWT.FILL, SWT.FILL, true, true);
		data.widthHint = 100;
		t.setLayoutData(data);
		t.setLeftMargin(MARKER_WIDTH + 5);
		t.setTabs(4);
		t.setFont(theme.font);
		t.setBackground(theme.background);
		t.setForeground(theme.foreground);
		ReadOnlyText.installKeys(t, () -> copy(t));
		return t;
	}

	// Puts the selected text on the clipboard without the blank lines that only line the two sides up.
	void copy(StyledText t) {
		if(t == null) {
			return;
		}
		int[] numbers = t == left ? leftNumbers : rightNumbers;
		Point sel = t.getSelection();
		if(sel.x == sel.y) {
			return;
		}
		List<String> parts = new ArrayList<String>();
		int last = t.getLineAtOffset(sel.y);
		for(int line = t.getLineAtOffset(sel.x); line <= last; line++) {
			if(line < numbers.length && numbers[line] == 0) {
				continue;
			}
			int start = t.getOffsetAtLine(line);
			int from = Math.max(sel.x, start);
			int to = Math.min(sel.y, start + t.getLine(line).length());
			parts.add(to > from ? t.getText(from, to - 1) : "");
		}
		if(parts.isEmpty()) {
			return;
		}
		Clipboard clipboard = new Clipboard(t.getDisplay());
		clipboard.setContents(new Object[] {String.join("\n", parts)}, new org.eclipse.swt.dnd.Transfer[] {TextTransfer.getInstance()});
		clipboard.dispose();
	}

	// the line numbers and whitespace, then a bar in the left margin beside every line that differs, on both sides so the two can be matched up
	void paintMarkers(StyledText t, int[] numbers, GC gc) {
		int height = t.getClientArea().height;
		int lines = t.getLineCount();
		// the rows that only line the sides up cannot be selected: any selection colour on them is painted over
		gc.setBackground(theme.background);
		for(int row = t.getTopIndex(); row < Math.min(lines, numbers.length); row++) {
			int y = t.getLinePixel(row);
			if(y > height) {
				break;
			}
			if(numbers[row] == 0) {
				gc.fillRectangle(0, y, t.getClientArea().width, t.getLineHeight(t.getOffsetAtLine(row)));
			}
		}
		if(showWhitespace) {
			WhitespaceMarks.paint(t, gc, theme.foreground);
		}
		gc.setForeground(theme.gutter);
		int right = MARKER_WIDTH + 4 + digits * charWidth(gc);
		for(int row = t.getTopIndex(); row < Math.min(lines, numbers.length); row++) {
			int y = t.getLinePixel(row);
			if(y > height) {
				break;
			}
			if(numbers[row] > 0) {
				String number = String.valueOf(numbers[row]);
				gc.drawString(number, right - gc.stringExtent(number).x, y, true);
			}
		}
		for(LineDiff.Block block : blocks) {
			if(block.start >= lines) {
				break;
			}
			int top = t.getLinePixel(block.start);
			int bottom = t.getLinePixel(Math.min(lines, block.start + block.length));
			if(bottom > 0 && top < height) {
				gc.setBackground(DiffRuler.color(theme, block.kind));
				gc.fillRectangle(1, top, MARKER_WIDTH, bottom - top);
			}
		}
	}

	static int charWidth(GC gc) {
		return gc.stringExtent("0").x;
	}

	// scrolls both sides to a row, with a few lines above it
	void showRow(int row) {
		int top = Math.max(0, row - 3);
		left.setTopIndex(top);
		right.setTopIndex(top);
		left.redraw();
		right.redraw();
	}

	// the rows both sides show at once
	int visibleRows() {
		return Math.max(1, left.getClientArea().height / Math.max(1, left.getLineHeight()));
	}

	// Keeps the other side at the same scroll position. Only a side that moved by itself drives the other, so a side that
	// can't reach the position (a different scrollbar height) doesn't pull the first one back.
	void follow(StyledText from, StyledText to) {
		if(syncing) {
			return;
		}
		int[] seen = from == left ? leftSeen : rightSeen;
		int[] other = from == left ? rightSeen : leftSeen;
		int top = from.getTopPixel();
		int x = from.getHorizontalPixel();
		if(seen[0] == top && seen[1] == x) {
			return;
		}
		seen[0] = top;
		seen[1] = x;
		syncing = true;
		to.setTopPixel(top);
		to.setHorizontalPixel(x);
		syncing = false;
		other[0] = to.getTopPixel();
		other[1] = to.getHorizontalPixel();
	}

	void load(int index) {
		if(index < 0 || index >= entries.size()) {
			return;
		}
		Entry entry = entries.get(index);
		int mine = ++generation;
		blocks = new ArrayList<LineDiff.Block>();
		before = null;
		after = null;
		leftNumbers = new int[0];
		rightNumbers = new int[0];
		ruler.setBlocks(blocks, 0, 0);
		left.setText("Loading...");
		right.setText("");
		git.background(() -> {
			String[] v = source.versions(entry);
			return () -> {
				if(mine == generation && !shell.isDisposed()) {
					show(v[0], v[1]);
				}
			};
		});
	}

	void show(String before, String after) {
		show(before, after, false);
	}

	// keepScroll: stay where the view is (the whitespace option changed) instead of going to the first difference
	void show(String before, String after, boolean keepScroll) {
		this.before = before;
		this.after = after;
		int topPixel = left.getTopPixel();
		List<LineDiff.Row> rows = LineDiff.diff(before, after, ignoreWhitespace);
		leftNumbers = new int[rows.size()];
		rightNumbers = new int[rows.size()];
		int ln = 0;
		int rn = 0;
		for(int i = 0; i < rows.size(); i++) {
			leftNumbers[i] = rows.get(i).left == null ? 0 : ++ln;
			rightNumbers[i] = rows.get(i).right == null ? 0 : ++rn;
		}
		digits = String.valueOf(Math.max(ln, rn)).length();
		GC gc = new GC(left);
		int margin = MARKER_WIDTH + 4 + digits * charWidth(gc) + 6;
		gc.dispose();
		left.setLeftMargin(margin);
		right.setLeftMargin(margin);
		StringBuilder l = new StringBuilder();
		StringBuilder r = new StringBuilder();
		for(int i = 0; i < rows.size(); i++) {
			l.append(rows.get(i).left == null ? "" : rows.get(i).left);
			r.append(rows.get(i).right == null ? "" : rows.get(i).right);
			if(i + 1 < rows.size()) {
				l.append('\n');
				r.append('\n');
			}
		}
		left.setText(l.toString());
		right.setText(r.toString());
		int first = -1;
		for(int i = 0; i < rows.size(); i++) {
			LineDiff.Row row = rows.get(i);
			if(row.kind == LineDiff.SAME) {
				continue;
			}
			first = first < 0 ? i : first;
			Color removed = theme.diffRemoved;
			Color added = theme.diffAdded;
			if(row.kind == LineDiff.CHANGED || row.kind == LineDiff.REMOVED) {
				left.setLineBackground(i, 1, removed);
			}
			if(row.kind == LineDiff.CHANGED || row.kind == LineDiff.ADDED) {
				right.setLineBackground(i, 1, added);
			}
		}
		blocks = LineDiff.blocks(rows);
		ruler.setBlocks(blocks, rows.size(), visibleRows());
		if(keepScroll) {
			left.setTopPixel(topPixel);
		} else {
			showRow(Math.max(0, first));
		}
	}
}
