package javapad.ui.editor;

import javapad.ui.Theme;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.lang.model.SourceVersion;
import javapad.feature.git.engine.Blame;
import javapad.feature.git.engine.Commit;
import javapad.feature.git.engine.LineDiff;
import javapad.lang.transform.CommentLines;
import javapad.lang.CompletionEngine;
import javapad.lang.ImportEditor;
import javapad.lang.Outline;
import javapad.lang.IndentConverter;
import javapad.lang.JavaFormatter;
import javapad.lang.LineEndings;
import javapad.lang.Proposal;
import javapad.lang.transform.Renamer;
import javapad.lang.SelectionRanges;
import javapad.lang.SourceChange;
import javapad.model.Problem;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.Bullet;
import org.eclipse.swt.custom.ExtendedModifyEvent;
import org.eclipse.swt.custom.ExtendedModifyListener;
import org.eclipse.swt.custom.LineStyleEvent;
import org.eclipse.swt.custom.ST;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.VerifyEvent;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.GlyphMetrics;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Listener;

public class CodeEditor {
	private final Composite frame;
	private final StyledText text;
	private final VisualLines visual;
	private final OverviewRuler ruler;
	private final Minimap minimap;
	private final Theme theme;
	private final JavaLexer lexer;
	private final List<Integer> lineStates = new ArrayList<Integer>();
	private final List<Edit> undo = new ArrayList<Edit>();
	private final List<Edit> redo = new ArrayList<Edit>();
	private List<Problem> problems = new ArrayList<Problem>();
	private Bullet normalBullet;
	private Bullet errorBullet;
	private Bullet warningBullet;
	private static final int TAB_WIDTH = 4;
	// the committed text of the file, and the lines of the editor that differ from it
	private String baseline;
	private Set<Integer> changedLines = new HashSet<Integer>();
	private int changeRequest;
	private int bulletDigits;
	private boolean replaying;
	// set while a whole file is put into the editor, when breakpoints keep their lines
	private boolean loading;
	private int[] cursorsBeforeKey;
	private Edit lastCursorEdit;
	private Runnable modifyHook;
	private Runnable compileHook;
	// Ctrl+M, set by the window: maximizes or restores the editor
	private Runnable maximizeHook;
	private final Completion completion;
	private final LineEdits edits;
	private final ScrollPastEnd pastEnd;
	private boolean[] codeMask;
	private int[] bracketPair;
	private String shownTip;
	private Assist assist;
	private Navigation navigation;
	private OccurrenceFinder occurrenceFinder;
	// the places that use the selected identifier, as {start, end} offsets
	private List<int[]> occurrences = new ArrayList<int[]>();
	private int occurrenceRequest;
	// the inline rename, which keeps its own state
	private final Renaming renaming = new Renaming();
	private TooltipFinder tooltipFinder;
	private int tooltipRequest;
	private int tooltipStart = -1;
	private int tooltipEnd = -1;
	// the debugger's view of this file: its breakpoints, the line it is stopped at and the values of variables
	private BreakpointSource breakpoints;
	// hover value providers, tried in order; the first that answers wins
	private final List<DebugHover> debugHovers = new ArrayList<DebugHover>();
	private int executionLine;
	private CompletionPopup popup;
	private int completionGeneration;
	private final boolean java;
	// the blame view, null while it is not shown
	private BlameColumn blame;
	// the selections that Alt+Shift+Up grew from, so Alt+Shift+Down can go back through them
	private final List<Point> grownFrom = new ArrayList<Point>();
	private Point grownTo;

	// Finds the other uses of the identifier text[offset, offset + length); calls back on the UI thread.
	public interface OccurrenceFinder {
		void find(String text, int offset, int length, Consumer<List<int[]>> done);
	}

	public interface TooltipFinder {
		void find(String text, int offset, int length, Consumer<String> done);
	}

	// The breakpoints of the file in this editor; lines are 1-based.
	public interface BreakpointSource {
		boolean isBreakpoint(int line);

		void toggle(int line);

		// The lines from firstLine were replaced: removed lines gone, added lines in their place. atLineStart
		// tells an insertion at the start of the line from one in the middle of it.
		void linesChanged(int firstLine, int removed, int added, boolean atLineStart);
	}

	// The value of a variable of the suspended program at a line, shown when the mouse rests on its name.
	public interface DebugHover {
		String valueAt(int line, String word);
	}

	// What the blame view needs from git; the callbacks run on the UI thread.
	public interface BlameSource {
		// blames the file as if it had this text
		void load(String text, Consumer<Blame> done);

		void details(Blame.Origin origin, Consumer<Commit> done);

		void showCommit(Blame.Origin origin);

		void showInHistory(Blame.Origin origin);
	}

	public interface Navigation {
		void declaration(int offset);

		void implementation(int offset);

		void back();

		void forward();
	}

	public interface Assist {
		void complete(String text, int offset, Consumer<CompletionEngine.Completions> done);
	}

	static class Edit {
		int start;
		String oldText;
		String newText;
		int[] cursorsBefore;
		int[] cursorsAfter;
	}

	// java: full syntax colouring; otherwise only numbers and quoted text are coloured
	public CodeEditor(Composite parent, Theme theme, boolean java) {
		this.theme = theme;
		this.java = java;
		lexer = new JavaLexer(java);
		frame = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(3, false);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		layout.horizontalSpacing = 0;
		frame.setLayout(layout);
		frame.setBackground(theme.background);
		text = new StyledText(frame, SWT.V_SCROLL | SWT.H_SCROLL);
		text.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		text.setFont(theme.font);
		text.setBackground(theme.background);
		text.setForeground(theme.foreground);
		text.setTabs(TAB_WIDTH);
		text.setWordWrap(theme.wordWrap);
		visual = new VisualLines(text);
		// wrapping changes the row count when the editor's width changes
		text.addListener(SWT.Resize, e -> visual.invalidate());
		ruler = new OverviewRuler(frame, text, theme, visual, line -> goTo(line, 1));
		GridData rulerData = new GridData(SWT.FILL, SWT.FILL, false, true);
		rulerData.widthHint = OverviewRuler.WIDTH;
		ruler.getControl().setLayoutData(rulerData);
		pastEnd = new ScrollPastEnd(text);
		minimap = new Minimap(frame, text, theme, java, line -> line < lineStates.size() ? lineStates.get(line) : JavaLexer.STATE_NORMAL, pastEnd, visual);
		ruler.setMinimap(minimap);
		text.addListener(SWT.Paint, e -> {
			paintWhitespace(e.gc);
			if(blame != null) {
				blame.paint(e.gc);
			}
			paintChanges(e.gc);
			paintMarks(e.gc);
			paintBreakpoints(e.gc);
			paintExecution(e.gc);
			renaming.paint(e.gc);
		});
		// the line the debugger stopped at, behind its text
		text.addLineBackgroundListener(e -> {
			if(executionLine > 0 && e.lineOffset >= 0) {
				int line = text.getLineAtOffset(e.lineOffset);
				if(line == executionLine - 1) {
					e.lineBackground = theme.execution;
				}
			}
		});
		lineStates.add(JavaLexer.STATE_NORMAL);
		makeBullets();
		text.addLineStyleListener(e -> styleLine(e));
		text.addExtendedModifyListener(new ExtendedModifyListener() {
			public void modifyText(ExtendedModifyEvent e) {
				modified(e);
			}
		});
		completion = new Completion(text);
		edits = new LineEdits(text);
		text.addTraverseListener(e -> {
			if(e.detail == SWT.TRAVERSE_TAB_PREVIOUS || e.detail == SWT.TRAVERSE_TAB_NEXT ||
					e.detail == SWT.TRAVERSE_ESCAPE && text.getSelectionRanges().length > 2) {
				e.doit = false;
			}
		});
		text.addVerifyKeyListener(e -> keyPressed(e));
		text.addListener(SWT.KeyDown, e -> finishMultiEdit());
		popup = new CompletionPopup(text, theme, p -> acceptProposal(p));
		text.addCaretListener(e -> {
			updateBracket();
			popup.refresh();
		});
		text.addListener(SWT.Selection, e -> selectionChanged());
		text.addListener(SWT.FocusOut, e -> {
			popup.close();
			renaming.focusedOut();
		});
		text.addListener(SWT.MouseDown, e -> controlClick(e));
		// StyledText handles additive clicks itself, before widget mouse listeners run.
		Listener addCursor = e -> {
			if(e.widget != text || e.button != 1) {
				return;
			}
			// a click in the left margin sets or clears a breakpoint, without moving the caret
			if(e.x < text.getLeftMargin()) {
				if(breakpoints != null) {
					try {
						int line = text.getLineIndex(e.y);
						if(line >= 0 && line < text.getLineCount()) {
							breakpoints.toggle(line + 1);
							text.redraw();
							e.doit = false;
						}
					} catch(IllegalArgumentException ex) {
						// below the last line
					}
				}
				return;
			}
			if(e.stateMask == SWT.CTRL && !renaming.active()) {
				e.stateMask = SWT.MOD3;
				completionGeneration++;
			}
		};
		text.getDisplay().addFilter(SWT.MouseDown, addCursor);
		text.addDisposeListener(e -> text.getDisplay().removeFilter(SWT.MouseDown, addCursor));
		text.addListener(SWT.MouseDown, e -> popup.close());
		text.addListener(SWT.Dispose, e -> popup.dispose());
		text.addListener(SWT.MouseMove, e -> mouseMoved(e.x, e.y));
		text.addListener(SWT.MouseExit, e -> {
			if(blame != null) {
				blame.exit();
			}
		});
		LineScroll.install(text, pastEnd::scrollTo);
	}

	public void setOccurrenceFinder(OccurrenceFinder finder) {
		this.occurrenceFinder = finder;
	}

	public void setTooltipFinder(TooltipFinder finder) {
		this.tooltipFinder = finder;
	}

	public void setBreakpoints(BreakpointSource source) {
		breakpoints = source;
		text.redraw();
	}

	public void setDebugHover(DebugHover hover) {
		debugHovers.clear();
		if(hover != null) {
			debugHovers.add(hover);
		}
	}

	// Adds one more hover value provider, after the ones already there.
	public void addDebugHover(DebugHover hover) {
		if(hover != null) {
			debugHovers.add(hover);
		}
	}

	public void redrawBreakpoints() {
		text.redraw();
	}

	// The line the debugger is stopped at (1-based), or 0 for none.
	public void setExecutionLine(int line) {
		if(text.isDisposed() || executionLine == line) {
			return;
		}
		executionLine = line;
		text.redraw();
	}

	// When a whole identifier is selected, shows where else the same thing is used.
	void selectionChanged() {
		if(renaming.active()) {
			setOccurrences(new ArrayList<int[]>());
			return;
		}
		if(occurrenceFinder == null) {
			return;
		}
		int request = ++occurrenceRequest;
		Point sel = text.getSelection();
		boolean small = sel.y > sel.x && sel.y - sel.x <= 100;
		String content = small ? text.getText() : "";
		if(!small || !isIdentifier(content, sel.x, sel.y)) {
			setOccurrences(new ArrayList<int[]>());
			return;
		}
		// wait a moment so that dragging a selection does not start an analysis for every position
		text.getDisplay().timerExec(250, () -> {
			if(text.isDisposed() || request != occurrenceRequest) {
				return;
			}
			occurrenceFinder.find(content, sel.x, sel.y - sel.x, found -> {
				if(!text.isDisposed() && request == occurrenceRequest && found != null) {
					setOccurrences(found.size() > 1 ? found : new ArrayList<int[]>());
				}
			});
		});
	}

	static boolean isIdentifier(String content, int start, int end) {
		if(end > content.length() || !Character.isJavaIdentifierStart(content.charAt(start))) {
			return false;
		}
		for(int i = start; i < end; i++) {
			if(!Character.isJavaIdentifierPart(content.charAt(i))) {
				return false;
			}
		}
		boolean before = start == 0 || !Character.isJavaIdentifierPart(content.charAt(start - 1));
		boolean after = end >= content.length() || !Character.isJavaIdentifierPart(content.charAt(end));
		return before && after && !JavaLexer.KEYWORDS.contains(content.substring(start, end));
	}

	void setOccurrences(List<int[]> list) {
		if(occurrences.isEmpty() && list.isEmpty()) {
			return;
		}
		occurrences = list;
		text.redraw();
	}

	public void showBlame(BlameSource source) {
		hideBlame();
		blame = new BlameColumn(text, theme, source);
		blame.reload();
	}

	public void hideBlame() {
		if(blame != null) {
			blame.close();
			blame = null;
			text.redraw();
		}
	}

	public boolean blameShown() {
		return blame != null;
	}

	// asks git again, after the history may have changed
	public void reloadBlame() {
		if(blame != null) {
			blame.reload();
		}
	}

	void mouseMoved(int x, int y) {
		// the left margin of a line with a problem still tells about the problem
		boolean mark = x < text.getLeftMargin() && !problems.isEmpty() && problemTip(x, y) != null;
		if(blame != null && !mark && blame.hover(x, y)) {
			tooltipRequest++;
			tooltipStart = -1;
			if(shownTip != null) {
				shownTip = null;
				text.setToolTipText(null);
			}
			return;
		}
		if(blame != null && mark) {
			blame.exit();
		}
		updateTip(x, y);
	}

	// how many line breaks there are in a piece of text
	static int lineBreaks(String s) {
		int count = 0;
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if(c == '\n' || (c == '\r' && (i + 1 >= s.length() || s.charAt(i + 1) != '\n'))) {
				count++;
			}
		}
		return count;
	}

	public StyledText getControl() {
		return text;
	}

	Minimap getMinimap() {
		return minimap;
	}

	// the editor with its overview ruler, the control to put in a tab
	public Composite getFrame() {
		return frame;
	}

	public void restyle() {
		visual.invalidate();
		minimap.invalidate();
		text.setFont(theme.font);
		text.setBackground(theme.background);
		text.setForeground(theme.foreground);
		frame.setBackground(theme.background);
		makeBullets();
		text.redraw();
		ruler.redraw();
	}

	public void setCompileHook(Runnable hook) {
		compileHook = hook;
	}

	public void setMaximizeHook(Runnable hook) {
		maximizeHook = hook;
	}

	public void setModifyHook(Runnable hook) {
		modifyHook = hook;
	}

	public void setContent(String content) {
		renaming.discard();
		loading = true;
		replaying = true;
		text.setText(content);
		replaying = false;
		loading = false;
		undo.clear();
		redo.clear();
		rebuildStates(0);
		updateBullets();
		text.setTopIndex(0);
	}

	public String getContent() {
		return text.getText();
	}

	public void setProblems(List<Problem> list) {
		problems = list;
		makeBullets();
		text.redraw();
		ruler.setProblems(list);
	}

	public void goTo(int line, int column) {
		int lines = text.getLineCount();
		int l = Math.max(0, Math.min(lines - 1, line - 1));
		int offset = text.getOffsetAtLine(l);
		int lineLength = text.getLine(l).length();
		offset += Math.max(0, Math.min(lineLength, column - 1));
		text.setCaretOffset(offset);
		text.setTopIndex(Math.max(0, l - 8));
		text.showSelection();
		text.setFocus();
	}

	// Selects the whole line and scrolls to it, leaving the keyboard focus where it is.
	public void highlightLine(int line) {
		int l = Math.max(0, Math.min(text.getLineCount() - 1, line - 1));
		int start = text.getOffsetAtLine(l);
		text.setSelection(start, start + text.getLine(l).length());
		int visible = Math.max(1, text.getClientArea().height / Math.max(1, text.getLineHeight()));
		if(l < text.getTopIndex() || l >= text.getTopIndex() + visible - 1) {
			text.setTopIndex(Math.max(0, l - visible / 3));
		}
	}

	void makeBullets() {
		GC gc = new GC(text);
		gc.setFont(theme.font);
		int charWidth = gc.getFontMetrics().getAverageCharWidth();
		gc.dispose();
		text.setLeftMargin(markSize() + 6);
		bulletDigits = Math.max(3, String.valueOf(text.getLineCount()).length());
		// the number and a space; the width is part of the line's own layout, so tabs in the text still align
		int bulletWidth = bulletDigits + 1;
		StyleRange normal = new StyleRange();
		normal.foreground = theme.gutter;
		normal.metrics = new GlyphMetrics(0, 0, bulletWidth * charWidth);
		normalBullet = new Bullet(ST.BULLET_NUMBER, normal);
		StyleRange bad = new StyleRange();
		bad.foreground = theme.error;
		bad.fontStyle = SWT.BOLD;
		bad.metrics = new GlyphMetrics(0, 0, bulletWidth * charWidth);
		errorBullet = new Bullet(ST.BULLET_NUMBER, bad);
		StyleRange warn = new StyleRange();
		warn.foreground = theme.warning;
		warn.fontStyle = SWT.BOLD;
		warn.metrics = new GlyphMetrics(0, 0, bulletWidth * charWidth);
		warningBullet = new Bullet(ST.BULLET_NUMBER, warn);
	}

	void updateBullets() {
		int digits = Math.max(3, String.valueOf(text.getLineCount()).length());
		if(digits != bulletDigits) {
			makeBullets();
			text.redraw();
		}
	}

	// the error and warning signs are a little smaller than a line
	int markSize() {
		return Math.max(7, Math.min(11, text.getLineHeight() - 6));
	}

	void paintWhitespace(GC gc) {
		if(theme.showWhitespace) {
			WhitespaceMarks.paint(text, gc, theme.foreground);
		}
	}

	// Sets every line break of the file to the given ending (a single undo step).
	public void convertLineEndings(String ending) {
		replaceContentMinimal(LineEndings.convert(text.getText(), ending));
	}

	public void redrawWhitespace() {
		text.redraw();
	}

	public void setWordWrap(boolean wrapped) {
		text.setWordWrap(wrapped);
		visual.invalidate();
		minimap.invalidate();
		ruler.redraw();
	}

	public void showMinimap(boolean shown) {
		minimap.setShown(shown);
		ruler.redraw();
		frame.layout();
	}

	// Sets the text the file has in the last commit (null if it has none) and marks the lines that differ from it.
	public void setBaseline(String text) {
		baseline = text;
		updateChangedLines();
	}

	void updateChangedLines() {
		int request = ++changeRequest;
		if(baseline == null) {
			changedLines = new HashSet<Integer>();
			ruler.setChangedLines(changedLines);
			text.redraw();
			return;
		}
		// wait for a pause in typing
		text.getDisplay().timerExec(200, () -> {
			if(text.isDisposed() || request != changeRequest) {
				return;
			}
			changedLines = LineDiff.changedLines(baseline, text.getText());
			ruler.setChangedLines(changedLines);
			text.redraw();
		});
	}

	// a bar at the left edge of each line that is new or differs from the last commit
	void paintChanges(GC gc) {
		if(changedLines.isEmpty()) {
			return;
		}
		gc.setBackground(theme.modified);
		int lines = text.getLineCount();
		int first = text.getTopIndex();
		int visible = text.getClientArea().height / Math.max(1, text.getLineHeight()) + 2;
		for(int line = first; line < Math.min(lines, first + visible); line++) {
			if(changedLines.contains(line)) {
				int top = text.getLinePixel(line);
				// a wrapped line's bar covers all of its rows
				int height = text.getLinePixel(line + 1) - top;
				gc.fillRectangle(0, top, 3, Math.max(1, height));
			}
		}
	}

	void paintMarks(GC gc) {
		if(problems.isEmpty()) {
			return;
		}
		int size = markSize();
		int lines = text.getLineCount();
		int first = text.getTopIndex();
		int visible = text.getClientArea().height / Math.max(1, text.getLineHeight()) + 2;
		for(int line = first; line < Math.min(lines, first + visible); line++) {
			boolean error = lineHasProblem(line, true);
			if(!error && !lineHasProblem(line, false)) {
				continue;
			}
			int y = text.getLinePixel(line) + (text.getLineHeight(text.getOffsetAtLine(line)) - size) / 2;
			if(error) {
				ProblemMarks.drawError(gc, theme, 3, y, size);
			} else {
				ProblemMarks.drawWarning(gc, theme, 3, y, size);
			}
		}
	}

	boolean lineHasProblem(int line, boolean error) {
		for(Problem p : problems) {
			if(p.error == error && p.line - 1 == line) {
				return true;
			}
		}
		return false;
	}

	// The breakpoint dots, over the problem marks of their line (an error still shows as a squiggle and in the
	// Problems tab).
	void paintBreakpoints(GC gc) {
		if(breakpoints == null) {
			return;
		}
		int size = markSize();
		int lines = text.getLineCount();
		int first = text.getTopIndex();
		int visible = text.getClientArea().height / Math.max(1, text.getLineHeight()) + 2;
		gc.setBackground(theme.breakpoint);
		for(int line = first; line < Math.min(lines, first + visible); line++) {
			if(!breakpoints.isBreakpoint(line + 1)) {
				continue;
			}
			int y = text.getLinePixel(line) + (text.getLineHeight(text.getOffsetAtLine(line)) - size) / 2;
			gc.fillOval(3, y, size, size);
		}
	}

	// A green arrow at the line the debugger stopped at.
	void paintExecution(GC gc) {
		if(executionLine <= 0 || executionLine > text.getLineCount()) {
			return;
		}
		int line = executionLine - 1;
		int y = text.getLinePixel(line);
		int height = text.getLineHeight(text.getOffsetAtLine(line));
		if(y + height < 0 || y > text.getClientArea().height) {
			return;
		}
		int size = Math.max(5, markSize() - 4);
		gc.setBackground(theme.debugArrow);
		gc.fillPolygon(new int[] {1, y + (height - size) / 2, 1 + size, y + height / 2, 1, y + (height + size) / 2});
	}

	void updateBracket() {
		if(codeMask == null || codeMask.length != text.getCharCount()) {
			codeMask = BracketMatcher.codeMask(text.getText());
		}
		int[] pair = BracketMatcher.find(text.getText(), codeMask, text.getCaretOffset());
		if(!Arrays.equals(pair, bracketPair)) {
			bracketPair = pair;
			text.redraw();
		}
	}

	public void goToMatchingBracket() {
		updateBracket();
		if(bracketPair != null) {
			// caret just after the partner when jumping forward, so the pair stays highlighted
			int target = bracketPair[1] > bracketPair[0] ? bracketPair[1] + 1 : bracketPair[1];
			text.setCaretOffset(target);
			text.showSelection();
		}
	}

	// Selects the next larger piece of code around the selection: word, expression, statement, block, method, class, file.
	public void expandSelection() {
		int[] ranges = text.getSelectionRanges();
		if(ranges.length > 2) {
			edits.atEachCursor(ranges, this::expandSelection);
			return;
		}
		Point sel = text.getSelection();
		if(!sel.equals(grownTo)) {
			grownFrom.clear();
		}
		int[] r = SelectionRanges.expand(text.getText(), sel.x, sel.y, java);
		if(r[0] == sel.x && r[1] == sel.y) {
			return;
		}
		grownFrom.add(new Point(sel.x, sel.y));
		select(r[0], r[1]);
	}

	// Undoes the last expandSelection, or picks the largest piece of code inside the selection around the caret.
	public void shrinkSelection() {
		int[] ranges = text.getSelectionRanges();
		if(ranges.length > 2) {
			edits.atEachCursor(ranges, this::shrinkSelection);
			return;
		}
		Point sel = text.getSelection();
		if(sel.x == sel.y) {
			return;
		}
		if(sel.equals(grownTo) && !grownFrom.isEmpty()) {
			Point p = grownFrom.remove(grownFrom.size() - 1);
			select(p.x, p.y);
			return;
		}
		grownFrom.clear();
		int[] r = SelectionRanges.shrink(text.getText(), sel.x, sel.y, text.getCaretOffset(), java);
		select(r[0], r[1]);
	}

	void select(int start, int end) {
		text.setSelection(start, end);
		grownTo = text.getSelection();
		text.showSelection();
		selectionChanged();
	}

	String problemTip(int x, int y) {
		int lineCount = text.getLineCount();
		int line;
		try {
			line = text.getLineIndex(y);
		} catch(IllegalArgumentException ex) {
			return null;
		}
		if(line < 0 || line >= lineCount) {
			return null;
		}
		int lineStart = text.getOffsetAtLine(line);
		String content = text.getLine(line);
		int textX = text.getLocationAtOffset(lineStart).x;
		boolean gutter = x < textX;
		int offset = -1;
		if(!gutter) {
			try {
				offset = text.getOffsetAtPoint(new Point(x, y));
			} catch(IllegalArgumentException ex) {
				return null;
			}
		}
		StringBuilder tip = new StringBuilder();
		for(Problem p : problems) {
			if(p.line - 1 != line) {
				continue;
			}
			boolean hit = gutter;
			if(!hit && offset >= 0) {
				boolean[] bad = new boolean[content.length()];
				markBad(content, bad, p.column - 1);
				int rel = offset - lineStart;
				hit = rel >= 0 && rel < bad.length && bad[rel];
			}
			if(hit) {
				if(tip.length() > 0) {
					tip.append("\n");
				}
				tip.append(p.error ? "Error: " : "Warning: ").append(p.message);
			}
		}
		return tip.length() == 0 ? null : tip.toString();
	}

	void updateTip(int x, int y) {
		String problemTip = problems.isEmpty() ? null : problemTip(x, y);
		if(problemTip != null) {
			tooltipRequest++;
			tooltipStart = -1;
			if(!problemTip.equals(shownTip)) {
				shownTip = problemTip;
				text.setToolTipText(problemTip);
			}
			return;
		}
		int offset = -1;
		try {
			offset = text.getOffsetAtPoint(new Point(x, y));
		} catch(Exception ex) {
			offset = -1;
		}
		final String content = text.getText();
		int[] word = offset >= 0 ? Renamer.wordAt(content, offset) : null;
		// while the program is stopped, a variable's name shows its value
		if(word != null) {
			String value = null;
			for(DebugHover hover : debugHovers) {
				value = hover.valueAt(text.getLineAtOffset(offset) + 1, content.substring(word[0], word[1]));
				if(value != null) {
					break;
				}
			}
			if(value != null) {
				tooltipRequest++;
				tooltipStart = -1;
				if(!value.equals(shownTip)) {
					shownTip = value;
					text.setToolTipText(value);
				}
				return;
			}
		}
		if(tooltipFinder == null) {
			tooltipRequest++;
			tooltipStart = -1;
			if(shownTip != null) {
				shownTip = null;
				text.setToolTipText(null);
			}
			return;
		}
		if(word == null) {
			tooltipRequest++;
			tooltipStart = -1;
			if(shownTip != null) {
				shownTip = null;
				text.setToolTipText(null);
			}
			return;
		}
		tooltipStart = word[0];
		tooltipEnd = word[1];
		final int request = ++tooltipRequest;
		final int start = word[0];
		final int length = word[1] - word[0];
		// wait for the pointer to rest, so moving over code does not analyze every position
		text.getDisplay().timerExec(150, () -> {
			if(text.isDisposed() || request != tooltipRequest) {
				return;
			}
			tooltipFinder.find(content, start, length, tip -> {
				if(text.isDisposed() || request != tooltipRequest) {
					return;
				}
				if(tip == null || tip.isEmpty()) {
					if(shownTip != null) {
						shownTip = null;
						text.setToolTipText(null);
					}
				} else if(!tip.equals(shownTip)) {
					shownTip = tip;
					text.setToolTipText(tip);
				}
			});
		});
	}

	void styleLine(LineStyleEvent e) {
		int line = text.getLineAtOffset(e.lineOffset);
		e.bulletIndex = line;
		e.bullet = lineHasProblem(line, true) ? errorBullet : lineHasProblem(line, false) ? warningBullet : normalBullet;
		String content = e.lineText;
		int state = line < lineStates.size() ? lineStates.get(line) : JavaLexer.STATE_NORMAL;
		int[] styles = lexer.styles(content, state);
		boolean[] bad = new boolean[content.length()];
		boolean[] warn = new boolean[content.length()];
		for(Problem p : problems) {
			if(p.line - 1 == line) {
				markBad(content, p.error ? bad : warn, p.column - 1);
			}
		}
		boolean[] occ = new boolean[content.length()];
		for(int[] range : occurrences) {
			for(int k = Math.max(range[0], e.lineOffset); k < Math.min(range[1], e.lineOffset + content.length()); k++) {
				occ[k - e.lineOffset] = true;
			}
		}
		boolean[] match = new boolean[content.length()];
		if(bracketPair != null) {
			for(int p : bracketPair) {
				if(p >= e.lineOffset && p < e.lineOffset + content.length()) {
					match[p - e.lineOffset] = true;
				}
			}
		}
		List<StyleRange> ranges = new ArrayList<StyleRange>();
		int i = 0;
		while(i < content.length()) {
			int j = i + 1;
			while(j < content.length() && styles[j] == styles[i] && bad[j] == bad[i] && warn[j] == warn[i] && occ[j] == occ[i] && match[j] == match[i]) {
				j++;
			}
			if(styles[i] != JavaLexer.PLAIN || bad[i] || warn[i] || occ[i] || match[i]) {
				StyleRange r = new StyleRange();
				r.start = e.lineOffset + i;
				r.length = j - i;
				r.foreground = theme.colorFor(styles[i]);
				if(styles[i] == JavaLexer.KEYWORD) {
					r.fontStyle = SWT.BOLD;
				}
				if(match[i]) {
					r.background = theme.bracket;
					r.fontStyle = SWT.BOLD;
				} else if(occ[i]) {
					r.background = theme.occurrence;
				}
				if(bad[i] || warn[i]) {
					r.underline = true;
					r.underlineStyle = SWT.UNDERLINE_SQUIGGLE;
					r.underlineColor = bad[i] ? theme.error : theme.warning;
				}
				ranges.add(r);
			}
			i = j;
		}
		e.styles = ranges.toArray(new StyleRange[0]);
	}

	static void markBad(String content, boolean[] bad, int column) {
		if(column < 0 || column >= content.length()) {
			return;
		}
		int j = column;
		if(Character.isJavaIdentifierPart(content.charAt(j))) {
			while(j < content.length() && Character.isJavaIdentifierPart(content.charAt(j))) {
				j++;
			}
		} else {
			j++;
		}
		for(int k = column; k < j; k++) {
			bad[k] = true;
		}
	}

	void rebuildStates(int fromLine) {
		int lines = text.getLineCount();
		while(lineStates.size() > lines + 1) {
			lineStates.remove(lineStates.size() - 1);
		}
		while(lineStates.size() < lines + 1) {
			lineStates.add(JavaLexer.STATE_NORMAL);
		}
		int state = lineStates.get(Math.min(fromLine, lines));
		for(int l = fromLine; l < lines; l++) {
			lineStates.set(l, state);
			lexer.styles(text.getLine(l), state);
			state = lexer.endState;
		}
		lineStates.set(lines, state);
	}

	void modified(ExtendedModifyEvent e) {
		visual.invalidate();
		minimap.invalidate();
		codeMask = null;
		occurrenceRequest++;
		occurrences = new ArrayList<int[]>();
		int firstLine = text.getLineAtOffset(e.start);
		if(breakpoints != null && !loading) {
			// breakpoints follow their line as lines are added or removed around them
			breakpoints.linesChanged(firstLine + 1, lineBreaks(e.replacedText), lineBreaks(text.getTextRange(e.start, e.length)),
				text.getOffsetAtLine(firstLine) == e.start);
		}
		lineStates.clear();
		rebuildStates(0);
		if(firstLine >= 0) {
			text.redraw();
		}
		updateBullets();
		ruler.redraw();
		if(blame != null) {
			blame.edited(firstLine, lineBreaks(e.replacedText), lineBreaks(text.getTextRange(e.start, e.length)));
		}
		if(baseline != null) {
			updateChangedLines();
		}
		if(!replaying) {
			if(renaming.active()) {
				if(renaming.changed(e)) {
					if(modifyHook != null && !renaming.applying()) {
						modifyHook.run();
					}
					return;
				}
				renaming.finishBefore(e);
			}
			record(e);
			if(cursorsBeforeKey == null) {
				autoTrigger(e);
			}
		}
		if(modifyHook != null) {
			modifyHook.run();
		}
	}

	// Typing "." right after a name opens member completion, like Eclipse.
	void autoTrigger(ExtendedModifyEvent e) {
		if(assist == null || e.length != 1 || !text.getTextRange(e.start, 1).equals(".") || !e.replacedText.isEmpty()) {
			return;
		}
		if(e.start == 0) {
			return;
		}
		char before = text.getTextRange(e.start - 1, 1).charAt(0);
		if(!(Character.isJavaIdentifierPart(before) || before == ')' || before == ']')) {
			return;
		}
		int dotOffset = e.start;
		text.getDisplay().timerExec(150, () -> {
			if(text.isDisposed() || text.getCaretOffset() != dotOffset + 1 || text.getCharCount() <= dotOffset || !text.getTextRange(dotOffset, 1).equals(".")) {
				return;
			}
			boolean[] mask = BracketMatcher.codeMask(text.getText());
			if(dotOffset < mask.length && mask[dotOffset]) {
				triggerCompletion(false);
			}
		});
	}

	void record(ExtendedModifyEvent e) {
		if(renaming.active()) {
			return;
		}
		Edit edit = new Edit();
		edit.start = e.start;
		edit.oldText = e.replacedText;
		edit.newText = text.getTextRange(e.start, e.length);
		if(cursorsBeforeKey != null && edit.oldText.equals(edit.newText)) {
			return;
		}
		redo.clear();
		if(cursorsBeforeKey != null) {
			if(lastCursorEdit == null) {
				edit.cursorsBefore = cursorsBeforeKey;
			}
			lastCursorEdit = edit;
		} else if(!undo.isEmpty()) {
			Edit prev = undo.get(undo.size() - 1);
			boolean typing = prev.cursorsAfter == null && prev.oldText.isEmpty() && edit.oldText.isEmpty() && edit.newText.length() == 1;
			if(typing && edit.start == prev.start + prev.newText.length() && Character.isLetterOrDigit(edit.newText.charAt(0))) {
				prev.newText = prev.newText + edit.newText;
				return;
			}
		}
		undo.add(edit);
	}

	// Records one undo step from one text to another, without touching the editor.
	void recordUndo(String oldText, String newText) {
		if(oldText.equals(newText)) {
			return;
		}
		int prefix = 0;
		int limit = Math.min(oldText.length(), newText.length());
		while(prefix < limit && oldText.charAt(prefix) == newText.charAt(prefix)) {
			prefix++;
		}
		int suffix = 0;
		while(suffix < limit - prefix && oldText.charAt(oldText.length() - 1 - suffix) == newText.charAt(newText.length() - 1 - suffix)) {
			suffix++;
		}
		while(prefix > 0 && (splitsBreak(oldText, prefix) || splitsBreak(newText, prefix))) {
			prefix--;
		}
		while(suffix > 0 && (splitsBreak(oldText, oldText.length() - suffix) || splitsBreak(newText, newText.length() - suffix))) {
			suffix--;
		}
		Edit edit = new Edit();
		edit.start = prefix;
		edit.oldText = oldText.substring(prefix, oldText.length() - suffix);
		edit.newText = newText.substring(prefix, newText.length() - suffix);
		redo.clear();
		undo.add(edit);
	}

	private void finishMultiEdit() {
		if(lastCursorEdit != null) {
			lastCursorEdit.cursorsAfter = directedRanges(text.getSelectionRanges());
		}
		lastCursorEdit = null;
		cursorsBeforeKey = null;
	}

	// SWT reports positive lengths even when Shift moved the carets backwards.
	private int[] directedRanges(int[] ranges) {
		int[] result = ranges.clone();
		if(ranges[1] > 0 && text.getCaretOffset() == ranges[0]) {
			for(int i = 0; i < ranges.length; i += 2) {
				result[i] += result[i + 1];
				result[i + 1] = -result[i + 1];
			}
		}
		return result;
	}

	public void addCursorsVertically(boolean above) {
		if(renaming.active()) {
			return;
		}
		popup.close();
		completionGeneration++;
		int[] original = directedRanges(text.getSelectionRanges());
		int[] combined = Arrays.copyOf(original, original.length * 2);
		int count = original.length;
		int boundary = above ? 0 : text.getLineCount() - 1;
		text.setRedraw(false);
		try {
			// Use ordinary vertical movement for the visual column (including tabs).
			// Move the outermost cursor last so repeated presses scroll it into view.
			for(int i = 0; i < original.length; i += 2) {
				int index = above ? original.length - 2 - i : i;
				int caret = original[index] + original[index + 1];
				if(text.getLineAtOffset(caret) != boundary) {
					text.setSelectionRange(caret, 0);
					text.invokeAction(above ? ST.LINE_UP : ST.LINE_DOWN);
					combined[count] = text.getCaretOffset();
					count += 2;
				}
			}
			if(count > original.length) {
				// StyledText merges coincident cursors when installing the ranges.
				text.setSelectionRanges(Arrays.copyOf(combined, count));
				selectionChanged();
			}
		} finally {
			text.setRedraw(true);
		}
	}

	void clipboardEdit(boolean paste) {
		if(isReadOnly()) {
			return;
		}
		int[] ranges = text.getSelectionRanges();
		if(ranges.length > 2) {
			cursorsBeforeKey = directedRanges(ranges);
		}
		try {
			if(!paste) {
				text.cut();
			} else if(ranges.length > 2) {
				edits.atEachCursor(ranges, text::paste);
			} else {
				text.paste();
			}
		} finally {
			finishMultiEdit();
		}
	}

	public void undo() {
		replay(undo, redo, false);
	}

	public void redo() {
		replay(redo, undo, true);
	}

	private void replay(List<Edit> from, List<Edit> to, boolean forward) {
		if(from.isEmpty() || isReadOnly()) {
			return;
		}
		Edit edit = from.get(from.size() - 1);
		boolean group = (forward ? edit.cursorsBefore : edit.cursorsAfter) != null;
		int[] ranges;
		replaying = true;
		try {
			do {
				edit = from.get(from.size() - 1);
				String replacement = forward ? edit.newText : edit.oldText;
				change(edit.start, forward ? edit.oldText.length() : edit.newText.length(), replacement);
				to.add(from.remove(from.size() - 1));
				ranges = forward ? edit.cursorsAfter : edit.cursorsBefore;
				if(!group) {
					caretTo(edit.start + replacement.length());
				}
			} while(group && ranges == null);
			if(group) {
				text.setSelectionRanges(ranges);
				text.showSelection();
			}
		} finally {
			replaying = false;
		}
	}

	// For library sources and bytecode: the text can be read, selected and copied, but not changed.
	public void setReadOnly() {
		text.setEditable(false);
	}

	public boolean isReadOnly() {
		return !text.getEditable();
	}

	// Renames the identifier [start, end) and its other uses as they are typed in the editor, leaving the cursor and
	// selection where they are. An outline marks the linked identifiers; Enter keeps the change as one undo step, and
	// Esc puts the old name back.
	public void beginRename(int start, int end, List<int[]> uses) {
		if(isReadOnly() || text.isDisposed()) {
			return;
		}
		if(text.getSelectionRanges().length > 2) {
			text.setSelection(start, end);
		}
		renaming.begin(start, end, uses);
		text.setFocus();
	}

	static boolean canUseName(String name) {
		return SourceVersion.isIdentifier(name) && !SourceVersion.isKeyword(name);
	}

	// Shows the result of a refactoring, as one undo step, with its new name selected.
	public void apply(SourceChange change) {
		replaceContentMinimal(change.text);
		select(change.selectStart, change.selectStart + change.selectLength);
		text.setFocus();
	}

	public void insertImport(String fqn, String pkg) {
		String content = text.getText();
		ImportEditor.Edit edit = ImportEditor.addImport(content, fqn, pkg);
		if(edit != null) {
			replaceContentMinimal(ImportEditor.apply(content, edit));
		}
	}

	// Formats the selected lines, or the whole file when nothing is selected.
	public void format() {
		Point sel = text.getSelection();
		boolean whole = sel.x == sel.y;
		int first = whole ? 0 : text.getLineAtOffset(sel.x);
		int last = whole ? Integer.MAX_VALUE : text.getLineAtOffset(sel.y);
		if(!whole && last > first && sel.y == text.getOffsetAtLine(last)) {
			last--;
		}
		JavaFormatter.Result result = JavaFormatter.format(text.getText(), first, last);
		replaceContentMinimal(result.text);
		if(!whole) {
			int end = Math.min(result.lastLine + 1, text.getLineCount());
			int to = end < text.getLineCount() ? text.getOffsetAtLine(end) : text.getCharCount();
			text.setSelection(text.getOffsetAtLine(first), to);
		}
	}

	// Indents (or outdents) the selected lines, at every cursor.
	public void shiftLines(boolean outdent) {
		edits.shiftLines(text.getSelectionRanges(), outdent);
	}

	// Correct Indentation: formats the indent of the selected lines, or of the caret's line.
	public void correctIndentation() {
		Point sel = text.getSelection();
		int first = sel.x == sel.y ? text.getLineAtOffset(sel.x) : text.getLineAtOffset(sel.x);
		int last = sel.x == sel.y ? first : text.getLineAtOffset(sel.y);
		if(sel.x != sel.y && last > first && sel.y == text.getOffsetAtLine(last)) {
			last--;
		}
		JavaFormatter.Result result = JavaFormatter.format(text.getText(), first, last);
		replaceContentMinimal(result.text);
	}

	// Formats the whole file, whatever is selected (Clean Up).
	public void formatAll() {
		int caret = text.getCaretOffset();
		text.setSelectionRange(caret, 0);
		format();
	}

	// Format Element: formats the method or type around the caret. False when there is none.
	public boolean formatElement() {
		if(!java) {
			return false;
		}
		int line = text.getLineAtOffset(text.getCaretOffset()) + 1;
		Outline.Node best = null;
		for(Outline.Node node : Outline.flatten(Outline.parse(text.getText()))) {
			if(line < node.line || line > node.endLine || node.kind == Outline.Kind.FIELD || node.kind == Outline.Kind.ENUM_CONSTANT) {
				continue;
			}
			if(best == null || node.depth > best.depth || node.depth == best.depth && node.endLine - node.line < best.endLine - best.line) {
				best = node;
			}
		}
		if(best == null) {
			return false;
		}
		JavaFormatter.Result result = JavaFormatter.format(text.getText(), best.line - 1, best.endLine - 1);
		replaceContentMinimal(result.text);
		return true;
	}

	// Source > Toggle Comment / Add Block Comment / Remove Block Comment over the selected lines.
	// Returns why nothing was done, or null when the text changed (or was already as asked).
	public String toggleComment() {
		return commentEdit(0);
	}

	public String addBlockComment() {
		return commentEdit(1);
	}

	public String removeBlockComment() {
		return commentEdit(2);
	}

	private String commentEdit(int mode) {
		String content = text.getText();
		Point sel = text.getSelection();
		String changed = mode == 0 ? CommentLines.toggle(content, sel.x, sel.y) : mode == 1 ? CommentLines.addBlock(content, sel.x, sel.y) : CommentLines.removeBlock(content, sel.x, sel.y);
		if(changed == null) {
			return mode == 0 ? "Nothing to comment on those lines." : mode == 1 ? "The selection already contains a block comment." : "No block comment surrounds the selection.";
		}
		if(changed.equals(content)) {
			return null;
		}
		int[] range = CommentLines.lines(content, sel.x, sel.y);
		replaceContentMinimal(changed);
		int first = Math.min(range[0], text.getLineCount() - 1);
		int last = Math.min(range[1], text.getLineCount() - 1);
		text.setSelection(text.getOffsetAtLine(first), text.getOffsetAtLine(last) + text.getLine(last).length());
		return null;
	}

	// Converts the indentation of the selected lines, or of the whole file, to tabs or to 4-column spaces.
	public void convertIndent(boolean toTabs) {
		Point sel = text.getSelection();
		boolean whole = sel.x == sel.y;
		int first = whole ? 0 : text.getLineAtOffset(sel.x);
		int last = whole ? Integer.MAX_VALUE : text.getLineAtOffset(sel.y);
		if(!whole && last > first && sel.y == text.getOffsetAtLine(last)) {
			last--;
		}
		String result = toTabs ? IndentConverter.toTabs(text.getText(), first, last) : IndentConverter.toSpaces(text.getText(), first, last);
		replaceContentMinimal(result);
	}

	// Swaps in new content by replacing only the part that differs, so undo is one step and the caret and scroll position hold.
	public void replaceContentMinimal(String newContent) {
		if(isReadOnly()) {
			return;
		}
		String old = text.getText();
		int prefix = 0;
		int limit = Math.min(old.length(), newContent.length());
		while(prefix < limit && old.charAt(prefix) == newContent.charAt(prefix)) {
			prefix++;
		}
		int suffix = 0;
		while(suffix < limit - prefix && old.charAt(old.length() - 1 - suffix) == newContent.charAt(newContent.length() - 1 - suffix)) {
			suffix++;
		}
		// the widget refuses a change that starts or ends between the "\r" and the "\n" of a line break
		while(prefix > 0 && (splitsBreak(old, prefix) || splitsBreak(newContent, prefix))) {
			prefix--;
		}
		while(suffix > 0 && (splitsBreak(old, old.length() - suffix) || splitsBreak(newContent, newContent.length() - suffix))) {
			suffix--;
		}
		int caret = text.getCaretOffset();
		int topOffset = text.getOffsetAtLine(text.getTopIndex());
		int delta = newContent.length() - old.length();
		int oldEnd = old.length() - suffix;
		change(prefix, oldEnd - prefix, newContent.substring(prefix, newContent.length() - suffix));
		caretTo(caret >= oldEnd ? caret + delta : Math.min(caret, newContent.length() - suffix));
		int newTop = topOffset >= oldEnd ? topOffset + delta : Math.min(topOffset, text.getCharCount());
		text.setTopIndex(text.getLineAtOffset(Math.max(0, Math.min(newTop, text.getCharCount()))));
	}

	// Replaces part of the text. SWT's line table gets corrupted by partial changes around a "\r" that stands alone,
	// so then the whole text is set again, which rebuilds the table.
	private void change(int start, int length, String replacement) {
		String old = text.getText();
		String result = old.substring(0, start) + replacement + old.substring(start + length);
		if(hasLoneReturn(old) || hasLoneReturn(result)) {
			int top = text.getTopIndex();
			text.setText(result);
			text.setTopIndex(top);
		} else {
			text.replaceTextRange(start, length, replacement);
		}
	}

	// moves the caret, keeping it in the text and out of the middle of a line break, which the widget refuses
	private void caretTo(int offset) {
		int at = Math.max(0, Math.min(offset, text.getCharCount()));
		boolean inside = at > 0 && at < text.getCharCount() && splitsBreak(text.getTextRange(at - 1, 2), 1);
		text.setCaretOffset(inside ? at - 1 : at);
	}

	private static boolean hasLoneReturn(String s) {
		for(int i = s.indexOf('\r'); i >= 0; i = s.indexOf('\r', i + 1)) {
			if(i + 1 >= s.length() || s.charAt(i + 1) != '\n') {
				return true;
			}
		}
		return false;
	}

	private static boolean splitsBreak(String s, int at) {
		return at > 0 && at < s.length() && s.charAt(at - 1) == '\r' && s.charAt(at) == '\n';
	}

	public void setNavigation(Navigation navigation) {
		this.navigation = navigation;
	}

	// Ctrl+Alt+click opens the implementation; F3 opens the declaration.
	void controlClick(Event e) {
		if(navigation == null || e.button != 1 || e.stateMask != (SWT.MOD1 | SWT.ALT)) {
			return;
		}
		int offset;
		try {
			offset = text.getOffsetAtPoint(new Point(e.x, e.y));
		} catch(IllegalArgumentException ex) {
			return;
		}
		String content = text.getText();
		if(offset < 0) {
			return;
		}
		boolean onWord = (offset < content.length() && Character.isJavaIdentifierPart(content.charAt(offset))) || (offset > 0 && Character.isJavaIdentifierPart(content.charAt(offset - 1)));
		if(!onWord) {
			return;
		}
		text.setCaretOffset(offset);
		navigation.implementation(offset);
	}

	public void setAssist(Assist assist) {
		this.assist = assist;
	}

	public CompletionPopup popup() {
		return popup;
	}

	// Asks the assist for proposals at the caret; manual (Ctrl+Space) inserts directly when there is only one.
	public void triggerCompletion(boolean manual) {
		if(assist == null || text.isDisposed() || text.getSelectionRanges().length > 2) {
			return;
		}
		String content = text.getText();
		int offset = text.getCaretOffset();
		int generation = ++completionGeneration;
		assist.complete(content, offset, result -> {
			if(generation != completionGeneration || text.isDisposed() || !text.isFocusControl() && !Boolean.getBoolean("javapad.nofocuscheck")) {
				return;
			}
			popup.show(result, manual);
		});
	}

	void acceptProposal(Proposal p) {
		int caret = text.getCaretOffset();
		int wordStart = popup.wordStart();
		if(wordStart > caret) {
			return;
		}
		String content = text.getText();
		String insert = p.insert;
		int back = 0;
		if(p.isMethod()) {
			boolean parenFollows = caret < content.length() && content.charAt(caret) == '(';
			if(!parenFollows) {
				insert += "()";
				back = p.hasParams ? 1 : 0;
			}
		}
		ImportEditor.Edit imp = p.importType == null ? null : ImportEditor.addImport(content, p.importType, p.detail);
		int top = text.getTopIndex();
		int newCaret;
		int addedLines = 0;
		if(imp != null && imp.offset <= wordStart && imp.length == 0) {
			String between = content.substring(imp.offset, wordStart);
			text.replaceTextRange(imp.offset, caret - imp.offset, imp.text + between + insert);
			newCaret = imp.offset + imp.text.length() + between.length() + insert.length() - back;
			addedLines = LineEndings.split(imp.text, new ArrayList<String>()).size() - 1;
		} else {
			text.replaceTextRange(wordStart, caret - wordStart, insert);
			newCaret = wordStart + insert.length() - back;
		}
		text.setCaretOffset(newCaret);
		text.setTopIndex(top + addedLines);
		text.showSelection();
	}

	void keyPressed(VerifyEvent e) {
		boolean ctrl = (e.stateMask & SWT.MOD1) != 0;
		boolean shift = (e.stateMask & SWT.SHIFT) != 0;
		if(renaming.handleKey(e)) {
			return;
		}
		if(e.stateMask == 0 && e.keyCode == SWT.PAGE_DOWN && text.getSelectionCount() == 0 &&
				text.getLineAtOffset(text.getCaretOffset()) == text.getLineCount() - 1 && pastEnd.atDocumentEnd()) {
			e.doit = false;
			pastEnd.scrollByPage(1);
			return;
		}
		if(e.stateMask == (SWT.CTRL | SWT.SHIFT) && (e.keyCode == SWT.ARROW_UP || e.keyCode == SWT.ARROW_DOWN)) {
			e.doit = false;
			addCursorsVertically(e.keyCode == SWT.ARROW_UP);
			return;
		}
		if((e.stateMask & SWT.ALT) != 0 && e.keyCode == SWT.ARROW_LEFT) {
			e.doit = false;
			if(navigation != null) {
				navigation.back();
			}
			return;
		}
		if((e.stateMask & SWT.ALT) != 0 && e.keyCode == SWT.ARROW_RIGHT) {
			e.doit = false;
			if(navigation != null) {
				navigation.forward();
			}
			return;
		}
		if(isReadOnly() && editingKey(e, ctrl, shift)) {
			e.doit = false;
			return;
		}
		int[] ranges = text.getSelectionRanges();
		if(ranges.length > 2) {
			if(e.keyCode == SWT.ESC) {
				e.doit = false;
				text.setSelection(text.getCaretOffset());
				return;
			}
			// Capture native edits as well as JavaPad commands as one undo step.
			cursorsBeforeKey = directedRanges(ranges);
			if(multiKey(e, ctrl, shift, ranges)) {
				e.doit = false;
				return;
			}
		}
		if(popup.handleKey(e) || shortcut(e, ctrl, shift)) {
			return;
		}
		if(ctrl) {
			return;
		}
		typed(e, shift);
	}

	private boolean multiKey(VerifyEvent e, boolean ctrl, boolean shift, int[] ranges) {
		if(ctrl && e.keyCode == 'd') {
			edits.deleteLines(ranges);
		} else if(!ctrl && (e.stateMask & SWT.ALT) != 0 && !shift &&
				(e.keyCode == SWT.ARROW_UP || e.keyCode == SWT.ARROW_DOWN)) {
			edits.moveLines(ranges, e.keyCode == SWT.ARROW_UP);
		} else if(!ctrl && (e.keyCode == SWT.TAB || e.character == '\t')) {
			if(shift || text.getSelectionCount() > 0) {
				edits.shiftLines(ranges, shift);
			} else {
				edits.atEachCursor(ranges, () -> {
					if(completion.canComplete()) {
						completion.complete();
					} else {
						insertAtSelection("\t");
					}
				});
			}
		} else if(!ctrl && (e.character == '\r' || e.character == '\n')) {
			edits.atEachCursor(ranges, edits::newline);
		} else if(!ctrl && e.character == '}') {
			if(!isReadOnly()) {
				edits.atEachCursor(ranges, () -> {
					if(!closingBrace()) {
						insertAtSelection("}");
					}
				});
			}
		} else if(!ctrl && e.keyCode == SWT.HOME) {
			edits.atEachCursor(ranges, () -> edits.smartHome(shift));
		} else if((ctrl && e.keyCode == 'v') || (shift && e.keyCode == SWT.INSERT)) {
			clipboardEdit(true);
		} else if(e.keyCode == SWT.BS || e.keyCode == SWT.DEL) {
			int action = text.getKeyBinding(e.keyCode | e.stateMask);
			if(action != ST.DELETE_NEXT && action != ST.DELETE_PREVIOUS &&
					action != ST.DELETE_WORD_NEXT && action != ST.DELETE_WORD_PREVIOUS) {
				return false;
			}
			if(!isReadOnly()) {
				edits.deleteAtCursors(ranges, action);
			}
		} else {
			return false;
		}
		return true;
	}

	private void insertAtSelection(String value) {
		Point range = text.getSelectionRange();
		text.replaceTextRange(range.x, range.y, value);
		text.setCaretOffset(range.x + value.length());
	}

	// the keys the editor itself would change the text with
	private static boolean editingKey(VerifyEvent e, boolean ctrl, boolean shift) {
		boolean moveLine = (e.stateMask & SWT.ALT) != 0 && !shift && (e.keyCode == SWT.ARROW_UP || e.keyCode == SWT.ARROW_DOWN);
		boolean typing = !ctrl && (e.character == '\t' || e.character == '\r' || e.character == '\n' || e.character == '}');
		return moveLine || typing || ctrl && (e.keyCode == 'd' || e.keyCode == ' ');
	}

	// Ctrl and Alt commands and Home; true when the key was handled here.
	boolean shortcut(VerifyEvent e, boolean ctrl, boolean shift) {
		if(ctrl && !shift && e.keyCode == ' ') {
			e.doit = false;
			triggerCompletion(true);
			return true;
		}
		if(ctrl && (e.keyCode == 'z' || e.keyCode == 'Z')) {
			e.doit = false;
			if(shift) {
				redo();
			} else {
				undo();
			}
			return true;
		}
		if(ctrl && (e.keyCode == 'y' || e.keyCode == 'Y')) {
			e.doit = false;
			redo();
			return true;
		}
		if(ctrl && (e.character == '\r' || e.character == '\n')) {
			e.doit = false;
			if(compileHook != null) {
				compileHook.run();
			}
			return true;
		}
		if(ctrl && e.keyCode == 'm') {
			e.doit = false;
			if(maximizeHook != null) {
				maximizeHook.run();
			}
			return true;
		}
		if(ctrl && e.keyCode == 'a') {
			e.doit = false;
			text.selectAll();
			return true;
		}
		if(ctrl && e.keyCode == 'd') {
			e.doit = false;
			edits.deleteLines(text.getSelectionRanges());
			return true;
		}
		if(ctrl && e.keyCode == SWT.ARROW_UP) {
			pastEnd.scrollTo(text.getTopPixel() - 20);
			return true;
		}
		if(ctrl && e.keyCode == SWT.ARROW_DOWN) {
			pastEnd.scrollTo(text.getTopPixel() + 20);
			return true;
		}
		if((e.stateMask & SWT.ALT) != 0 && shift && e.keyCode == SWT.ARROW_UP) {
			e.doit = false;
			expandSelection();
			return true;
		}
		if((e.stateMask & SWT.ALT) != 0 && shift && e.keyCode == SWT.ARROW_DOWN) {
			e.doit = false;
			shrinkSelection();
			return true;
		}
		if((e.stateMask & SWT.ALT) != 0 && e.keyCode == SWT.ARROW_UP) {
			e.doit = false;
			edits.moveLines(true);
			return true;
		}
		if((e.stateMask & SWT.ALT) != 0 && e.keyCode == SWT.ARROW_DOWN) {
			e.doit = false;
			edits.moveLines(false);
			return true;
		}
		if(e.keyCode == SWT.HOME && !ctrl && (shift || e.stateMask == 0)) {
			e.doit = false;
			edits.smartHome(shift);
			return true;
		}
		return false;
	}

	// Tab, Enter and the closing brace, which indent as you type.
	void typed(VerifyEvent e, boolean shift) {
		if(e.keyCode == SWT.TAB || e.character == '\t') {
			if(shift || text.getSelectionCount() > 0) {
				e.doit = false;
				edits.shiftLines(shift);
			} else if(completion.canComplete()) {
				e.doit = false;
				completion.complete();
			}
			return;
		}
		if(e.character == '\r' || e.character == '\n') {
			e.doit = false;
			edits.newline();
			return;
		}
		if(e.character == '}' && closingBrace()) {
			e.doit = false;
		}
	}

	private boolean closingBrace() {
		int caret = text.getCaretOffset();
		int lineStart = text.getOffsetAtLine(text.getLineAtOffset(caret));
		String before = text.getTextRange(lineStart, caret - lineStart);
		if(before.isEmpty() || !before.trim().isEmpty() || text.getSelectionCount() != 0) {
			return false;
		}
		String indent = Indenter.dedentOnce(before);
		text.replaceTextRange(lineStart, caret - lineStart, indent + "}");
		text.setCaretOffset(lineStart + indent.length() + 1);
		return true;
	}
	// The inline rename: the identifier is edited in the text itself, every other use follows what is typed, and an
	// outline marks the linked identifiers. It keeps its own state, apart from the editor's.
	private final class Renaming {
		private boolean active;
		private boolean applying;
		private String original;
		private Point before;
		private List<int[]> ranges = new ArrayList<int[]>();
		private int primary;

		void begin(int start, int end, List<int[]> uses) {
			if(active && !commit()) {
				cancel();
			}
			String content = text.getText();
			if(start < 0 || end > content.length() || end <= start) {
				return;
			}
			List<int[]> found = new ArrayList<int[]>();
			for(int[] range : uses) {
				if(range != null && range[0] >= 0 && range[1] <= content.length() && range[0] < range[1]) {
					found.add(new int[] {range[0], range[1]});
				}
			}
			boolean includes = false;
			for(int[] range : found) {
				includes |= range[0] == start && range[1] == end;
			}
			if(!includes) {
				found.add(new int[] {start, end});
			}
			found.sort((a, b) -> Integer.compare(a[0], b[0]));
			ranges = new ArrayList<int[]>();
			for(int[] range : found) {
				int[] last = ranges.isEmpty() ? null : ranges.get(ranges.size() - 1);
				if(last == null || last[0] != range[0] || last[1] != range[1]) {
					ranges.add(range);
				}
			}
			primary = 0;
			for(int i = 0; i < ranges.size(); i++) {
				if(ranges.get(i)[0] == start && ranges.get(i)[1] == end) {
					primary = i;
					break;
				}
			}
			original = content;
			before = text.getSelection();
			applying = false;
			active = true;
			occurrences = new ArrayList<int[]>();
			text.redraw();
		}

		boolean active() {
			return active;
		}

		boolean applying() {
			return applying;
		}

		boolean changed(ExtendedModifyEvent e) {
			if(!active) {
				return false;
			}
			if(applying) {
				return true;
			}
			int[] p = ranges.get(primary);
			int replacedEnd = e.start + e.replacedText.length();
			if(e.start < p[0] || replacedEnd > p[1]) {
				return false;
			}
			int delta = e.length - e.replacedText.length();
			int oldEnd = p[1];
			p[1] = p[1] + delta;
			for(int i = 0; i < ranges.size(); i++) {
				if(i == primary) {
					continue;
				}
				int[] r = ranges.get(i);
				if(r[0] >= oldEnd) {
					r[0] += delta;
					r[1] += delta;
				}
			}
			String name = name();
			if(canUseName(name)) {
				mirror(name);
			}
			text.redraw();
			return true;
		}

		private String name() {
			int[] p = ranges.get(primary);
			if(p[1] <= p[0] || p[1] > text.getCharCount()) {
				return "";
			}
			return text.getText(p[0], p[1] - 1);
		}

		private void mirror(String name) {
			Point selection = text.getSelection();
			int shift = 0;
			int caretShift = 0;
			applying = true;
			try {
				for(int i = 0; i < ranges.size(); i++) {
					int[] r = ranges.get(i);
					if(i == primary) {
						r[0] += shift;
						r[1] += shift;
						continue;
					}
					int from = r[0] + shift;
					int length = r[1] - r[0];
					text.replaceTextRange(from, length, name);
					int delta = name.length() - length;
					shift += delta;
					if(from < selection.x + caretShift) {
						caretShift += delta;
					}
					r[0] = from;
					r[1] = from + name.length();
				}
			} finally {
				applying = false;
			}
			if(caretShift != 0) {
				int start = Math.min(Math.max(0, selection.x + caretShift), text.getCharCount());
				int end = Math.min(Math.max(0, selection.y + caretShift), text.getCharCount());
				text.setSelection(start, end);
			}
		}

		boolean commit() {
			if(!active) {
				return true;
			}
			if(!canUseName(name())) {
				return false;
			}
			String old = original;
			String now = text.getText();
			active = false;
			applying = false;
			original = null;
			before = null;
			ranges.clear();
			recordUndo(old, now);
			text.redraw();
			selectionChanged();
			return true;
		}

		void cancel() {
			if(!active) {
				return;
			}
			String old = original;
			Point selection = before;
			if(!text.getText().equals(old)) {
				applying = true;
				try {
					replaceContentMinimal(old);
				} finally {
					applying = false;
				}
			}
			active = false;
			original = null;
			before = null;
			ranges.clear();
			if(selection != null) {
				int start = Math.min(selection.x, text.getCharCount());
				int end = Math.min(selection.y, text.getCharCount());
				text.setSelection(start, end);
				text.showSelection();
			}
			text.redraw();
			selectionChanged();
		}

		void discard() {
			active = false;
			applying = false;
			original = null;
			before = null;
			ranges.clear();
		}

		void finishBefore(ExtendedModifyEvent e) {
			if(!active) {
				return;
			}
			String now = text.getText();
			String beforeEdit = now.substring(0, e.start) + e.replacedText + now.substring(e.start + e.length);
			String old = original;
			active = false;
			applying = false;
			original = null;
			before = null;
			ranges.clear();
			recordUndo(old, beforeEdit);
			text.redraw();
		}

		void focusedOut() {
			if(active && canUseName(name())) {
				commit();
			}
		}

		boolean handleKey(VerifyEvent e) {
			if(!active) {
				return false;
			}
			if(e.keyCode == SWT.ESC) {
				e.doit = false;
				cancel();
				return true;
			}
			if(e.keyCode == SWT.CR || e.keyCode == SWT.LF || e.character == '\r' || e.character == '\n') {
				e.doit = false;
				if(!commit()) {
					text.getDisplay().beep();
				}
				return true;
			}
			if((e.stateMask & (SWT.MOD1 | SWT.ALT)) != 0 && !commit()) {
				cancel();
			}
			return false;
		}

		void paint(GC gc) {
			if(!active) {
				return;
			}
			int height = text.getClientArea().height;
			for(int i = 0; i < ranges.size(); i++) {
				int[] r = ranges.get(i);
				if(r[0] < 0 || r[1] > text.getCharCount() || r[0] >= r[1]) {
					continue;
				}
				Point from = text.getLocationAtOffset(r[0]);
				Point to = text.getLocationAtOffset(r[1]);
				if(from.y < 0 || from.y > height) {
					continue;
				}
				int lineHeight = text.getLineHeight(r[0]);
				if(i == primary) {
					gc.setForeground(theme.foreground);
					gc.setAlpha(255);
				} else {
					gc.setForeground(theme.gutter);
					gc.setAlpha(120);
				}
				gc.drawRectangle(from.x, from.y, Math.max(1, to.x - from.x - 1), Math.max(1, lineHeight - 1));
				gc.setAlpha(255);
			}
		}
	}
}
