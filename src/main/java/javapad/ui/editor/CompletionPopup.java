package javapad.ui.editor;

import javapad.ui.Theme;
import javapad.ui.dialog.MatchDrawing;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javapad.lang.CompletionEngine;
import javapad.lang.Names;
import javapad.lang.Proposal;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.VerifyEvent;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.ScrollBar;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

// The proposal list under the caret. It never takes focus: the editor keeps it and forwards keys here while the list is open.
public class CompletionPopup {
	static final int ROWS = 10;

	private final StyledText text;
	private final Theme theme;
	private final Consumer<Proposal> acceptor;
	private Table table;
	private Font boldFont;
	private String currentPrefix = "";
	private List<Proposal> all = new ArrayList<Proposal>();
	private List<Proposal> shown = new ArrayList<Proposal>();
	private int wordStart;

	public CompletionPopup(StyledText text, Theme theme, Consumer<Proposal> acceptor) {
		this.text = text;
		this.theme = theme;
		this.acceptor = acceptor;
	}

	public boolean isOpen() {
		return table != null && !table.isDisposed() && table.isVisible();
	}

	public int wordStart() {
		return wordStart;
	}

	public List<Proposal> proposals() {
		return shown;
	}

	public Table getControl() {
		return table;
	}

	public void show(CompletionEngine.Completions completions, boolean manual) {
		all = completions.proposals;
		wordStart = completions.start;
		if(!filter()) {
			close();
			return;
		}
		if(manual && shown.size() == 1) {
			Proposal only = shown.get(0);
			close();
			acceptor.accept(only);
			return;
		}
		if(table == null || table.isDisposed()) {
			build();
		}
		// the editor font may have changed since the list was made
		table.setFont(theme.font);
		if(boldFont != null && !boldFont.isDisposed()) {
			boldFont.dispose();
		}
		boldFont = MatchDrawing.boldVariant(theme.font);
		fill();
		place();
		table.setVisible(true);
		table.moveAbove(null);
	}

	String prefix() {
		int caret = text.getCaretOffset();
		if(caret < wordStart) {
			return null;
		}
		if(caret == wordStart) {
			return "";
		}
		String word = text.getText(wordStart, caret - 1);
		for(int i = 0; i < word.length(); i++) {
			if(!Character.isJavaIdentifierPart(word.charAt(i))) {
				return null;
			}
		}
		return word;
	}

	boolean filter() {
		String prefix = prefix();
		if(prefix == null) {
			return false;
		}
		currentPrefix = prefix;
		shown = new ArrayList<Proposal>();
		for(Proposal p : all) {
			if(Names.matches(prefix, p.name)) {
				shown.add(p);
			}
		}
		// the best matches for the text typed now come first
		shown.sort(Names.order(prefix));
		return !shown.isEmpty();
	}

	void build() {
		// a child of the editor rather than a window of its own, so it can never take the keyboard focus
		table = new Table(text, SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.BORDER);
		table.setVisible(false);
		table.setLinesVisible(false);
		table.setHeaderVisible(false);
		table.setFont(theme.font);
		new TableColumn(table, SWT.NONE);
		new TableColumn(table, SWT.NONE);
		boldFont = MatchDrawing.boldVariant(theme.font);
		table.addListener(SWT.MeasureItem, e -> measure(e));
		table.addListener(SWT.PaintItem, e -> paint(e));
		table.addListener(SWT.MouseDoubleClick, e -> acceptSelected());
		table.addListener(SWT.MouseUp, e -> text.setFocus());
	}

	// The matched parts of the proposal name are drawn bold, in groups (see Names.matchRanges).
	void measure(Event e) {
		int index = table.indexOf((TableItem)e.item);
		if(index < 0 || index >= shown.size()) {
			return;
		}
		Proposal p = shown.get(index);
		if(e.index == 1) {
			e.gc.setFont(table.getFont());
			e.width = e.gc.textExtent(p.detail == null ? "" : p.detail).x + 8;
			return;
		}
		if(boldFont == null) {
			return;
		}
		String kind = p.kindLetter() + "  ";
		e.width = MatchDrawing.width(e.gc, table.getFont(), boldFont, kind + p.label, shifted(p, kind.length())) + 8;
	}

	void paint(Event e) {
		int index = table.indexOf((TableItem)e.item);
		if(index < 0 || index >= shown.size() || boldFont == null) {
			return;
		}
		Proposal p = shown.get(index);
		boolean selected = (e.detail & SWT.SELECTED) != 0;
		GC gc = e.gc;
		gc.setFont(table.getFont());
		int y = e.y + Math.max(0, (e.height - gc.getFontMetrics().getHeight()) / 2);
		if(e.index == 0) {
			Color base = kindColor(p);
			gc.setForeground(base);
			String kind = p.kindLetter() + "  ";
			gc.drawText(kind, e.x + 3, y, true);
			int x = e.x + 3 + gc.textExtent(kind).x;
			gc.setForeground(selected ? table.getDisplay().getSystemColor(SWT.COLOR_LIST_SELECTION_TEXT) : base);
			MatchDrawing.draw(gc, table.getFont(), boldFont, p.label, rangesFor(p), x, y);
		} else if(e.index == 1) {
			gc.setForeground(selected ? table.getDisplay().getSystemColor(SWT.COLOR_LIST_SELECTION_TEXT) : theme.gutter);
			gc.drawText(p.detail == null ? "" : p.detail, e.x + 3, y, true);
		}
	}

	Color kindColor(Proposal p) {
		if(p.kind == Proposal.LOCAL) {
			return theme.pass;
		}
		if(p.kind == Proposal.KEYWORD) {
			return theme.keyword;
		}
		if(p.kind == Proposal.TYPE) {
			return theme.type;
		}
		return theme.foreground;
	}

	// The matched ranges within the proposal's label (its name may be only part of the label).
	List<int[]> rangesFor(Proposal p) {
		List<int[]> ranges = Names.matchRanges(currentPrefix, p.name);
		int at = p.label.indexOf(p.name);
		if(at < 0) {
			return new ArrayList<int[]>();
		}
		List<int[]> shifted = new ArrayList<int[]>();
		for(int[] range : ranges) {
			shifted.add(new int[] {range[0] + at, range[1] + at});
		}
		return shifted;
	}

	List<int[]> shifted(Proposal p, int by) {
		List<int[]> shifted = new ArrayList<int[]>();
		for(int[] range : rangesFor(p)) {
			shifted.add(new int[] {range[0] + by, range[1] + by});
		}
		return shifted;
	}

	void fill() {
		table.setBackground(theme.background);
		table.setForeground(theme.foreground);
		table.setRedraw(false);
		table.removeAll();
		// the items carry no text: both columns are painted from the proposals (matches bold in column 0)
		for(int i = 0; i < shown.size(); i++) {
			new TableItem(table, SWT.NONE);
		}
		table.getColumn(0).pack();
		table.getColumn(1).pack();
		table.setSelection(0);
		table.setRedraw(true);
	}

	void place() {
		int caret = Math.max(wordStart, 0);
		Point location = text.getLocationAtOffset(caret);
		int lineHeight = text.getLineHeight(caret);
		int rowHeight = table.getItemHeight();
		int rows = Math.min(shown.size(), ROWS);
		Rectangle area = text.getClientArea();
		// Between the borders the name column is sized first and the detail column (the secondary
		// text) takes what is left, so the list fits the editor width instead of overflowing into a
		// bottom scrollbar over the last row. The vertical bar is only reserved when the list scrolls.
		int bar = shown.size() > rows && table.getVerticalBar() != null ? Math.max(table.getVerticalBar().getSize().x, 12) : 0;
		int chrome = 2 * table.getBorderWidth() + bar + 2;
		int name = table.getColumn(0).getWidth();
		int detail = table.getColumn(1).getWidth();
		int width = Math.min(name + detail + chrome, Math.max(1, area.width - 8));
		int content = Math.max(0, width - chrome);
		table.getColumn(0).setWidth(Math.min(name, content));
		table.getColumn(1).setWidth(Math.max(0, content - Math.min(name, content)));
		int height = rows * rowHeight + 6;
		// Only when even the name alone does not fit is a bottom scrollbar unavoidable; give it a strip of its own.
		ScrollBar hbar = table.getHorizontalBar();
		if(name > content && hbar != null) {
			height += Math.max(hbar.getSize().y, 12);
		}
		int x = Math.max(0, Math.min(location.x, area.width - width));
		int y = location.y + lineHeight;
		if(y + height > area.height && location.y - height >= 0) {
			y = location.y - height;
		}
		y = Math.max(0, Math.min(y, Math.max(0, area.height - height)));
		table.setBounds(x, y, width, height);
	}

	public void close() {
		if(table != null && !table.isDisposed()) {
			table.setVisible(false);
		}
	}

	public void dispose() {
		if(boldFont != null && !boldFont.isDisposed()) {
			boldFont.dispose();
			boldFont = null;
		}
		if(table != null && !table.isDisposed()) {
			table.dispose();
		}
	}

	// Called after every edit and caret move while the list is open.
	public void refresh() {
		if(!isOpen()) {
			return;
		}
		if(!filter()) {
			close();
			return;
		}
		fill();
		place();
	}

	void move(int delta) {
		int count = table.getItemCount();
		if(count == 0) {
			return;
		}
		int next = table.getSelectionIndex() + delta;
		if(delta == 1 || delta == -1) {
			next = (next + count) % count;
		} else {
			next = Math.max(0, Math.min(count - 1, next));
		}
		table.setSelection(next);
	}

	public Proposal selected() {
		int i = table == null || table.isDisposed() ? -1 : table.getSelectionIndex();
		return i < 0 || i >= shown.size() ? null : shown.get(i);
	}

	void acceptSelected() {
		Proposal p = selected();
		close();
		if(p != null) {
			acceptor.accept(p);
		}
	}

	// Returns true when the key was used by the list.
	public boolean handleKey(VerifyEvent e) {
		if(!isOpen()) {
			return false;
		}
		boolean modified = (e.stateMask & (SWT.MOD1 | SWT.ALT)) != 0;
		if(e.keyCode == SWT.ARROW_DOWN && !modified) {
			e.doit = false;
			move(1);
			return true;
		}
		if(e.keyCode == SWT.ARROW_UP && !modified) {
			e.doit = false;
			move(-1);
			return true;
		}
		if(e.keyCode == SWT.PAGE_DOWN) {
			e.doit = false;
			move(ROWS);
			return true;
		}
		if(e.keyCode == SWT.PAGE_UP) {
			e.doit = false;
			move(-ROWS);
			return true;
		}
		if(e.keyCode == SWT.ESC) {
			e.doit = false;
			close();
			return true;
		}
		if(e.character == '\r' || e.character == '\n' || e.character == '\t' || e.keyCode == SWT.KEYPAD_CR) {
			e.doit = false;
			acceptSelected();
			return true;
		}
		if(e.keyCode == SWT.ARROW_LEFT || e.keyCode == SWT.ARROW_RIGHT || e.keyCode == SWT.HOME || e.keyCode == SWT.END) {
			close();
			return false;
		}
		if(e.character != 0 && !Character.isJavaIdentifierPart(e.character) && e.character != SWT.BS && !modified) {
			close();
		}
		return false;
	}
}
