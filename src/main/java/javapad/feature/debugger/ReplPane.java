package javapad.feature.debugger;

import javapad.ui.Theme;
import javapad.ui.editor.CompletionPopup;
import javapad.ui.editor.LineScroll;
import javapad.lang.CompletionEngine;
import javapad.lang.Proposal;
import javapad.feature.debugger.Debugger;
import javapad.feature.debugger.Repl;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ExtendedModifyEvent;
import org.eclipse.swt.custom.StyleRange;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.events.VerifyEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

// The REPL of the debugger, styled like the AI chat: one text holds what was typed and what it showed, and the
// prompt at its end is edited in place, in its own colour. Evaluations run on one background thread, so a slow
// snippet never freezes the window.
public class ReplPane {
	// the editor's completion, which knows the project's types
	public interface Completer {
		void complete(File file, String text, int offset, Consumer<CompletionEngine.Completions> done);
	}

	static final int KIND_PROMPT = 0;
	static final int KIND_RESULT = 1;
	static final int KIND_ERROR = 2;
	static final int KIND_NOTE = 3;
	static final String PROMPT = "> ";

	private final Composite composite;
	private final StyledText text;
	private final CompletionPopup popup;
	private Theme theme;
	private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "debug-repl");
		t.setDaemon(true);
		return t;
	});
	private final List<String> history = new ArrayList<String>();
	private int historyIndex;
	// the finished parts of the text: start, length, kind
	private final List<int[]> segments = new ArrayList<int[]>();
	// everything before inputStart is history; what follows is the prompt being typed
	private int inputStart;
	// the start of the prompt being typed (its "repl> "), or -1 while a snippet runs
	private int promptStart = -1;
	// set while this class changes the text itself
	private boolean internal;
	private int generation;
	private Repl repl;
	private Completer completer;
	private Runnable afterEval;
	private Consumer<String> notice;
	private Supplier<String> classpath = () -> "";

	public ReplPane(Composite parent, Theme theme) {
		this.theme = theme;
		composite = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		composite.setLayout(layout);
		text = new StyledText(composite, SWT.V_SCROLL | SWT.WRAP);
		text.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		text.setFont(theme.font);
		LineScroll.install(text);
		text.addVerifyListener(e -> verify(e));
		text.addModifyListener(e -> stylePrompt());
		text.addVerifyKeyListener(e -> keys(e));
		text.addExtendedModifyListener(e -> modified(e));
		text.addCaretListener(e -> popupRefresh());
		text.setMenu(menu());
		popup = new CompletionPopup(text, theme, p -> accept(p));
		composite.addDisposeListener(e -> worker.shutdownNow());
		restyle(theme);
		newPrompt();
	}

	Menu menu() {
		Menu menu = new Menu(text);
		MenuItem copy = item(menu, "Copy", () -> text.copy());
		item(menu, "Paste", () -> text.paste());
		item(menu, "Select All", () -> text.selectAll());
		new MenuItem(menu, SWT.SEPARATOR);
		item(menu, "Clear", () -> clearScreen());
		menu.addListener(SWT.Show, e -> copy.setEnabled(text.getSelectionCount() > 0));
		return menu;
	}

	static MenuItem item(Menu menu, String label, Runnable action) {
		MenuItem item = new MenuItem(menu, SWT.PUSH);
		item.setText(label);
		item.addListener(SWT.Selection, e -> action.run());
		return item;
	}

	void popupRefresh() {
		if(popup != null) {
			popup.refresh();
		}
	}

	public Control getControl() {
		return composite;
	}

	public void setClasspath(Supplier<String> classpath) {
		this.classpath = classpath;
	}

	public void setCompleter(Completer completer) {
		this.completer = completer;
	}

	// Called after a snippet was evaluated, so the variables can be shown again (objects may have changed).
	public void setAfterEval(Runnable afterEval) {
		this.afterEval = afterEval;
	}

	// A short line about the session, shown beside the stop (the frame hiding a REPL variable, say).
	public void setNotice(Consumer<String> notice) {
		this.notice = notice;
	}

	public void restyle(Theme theme) {
		this.theme = theme;
		composite.setBackground(theme.chrome);
		text.setBackground(theme.background);
		text.setForeground(theme.foreground);
		for(int[] seg : segments) {
			text.setStyleRange(style(seg[0], seg[1], seg[2]));
		}
		stylePrompt();
	}

	// A debug session starts: the REPL can run snippets even before the first stop.
	public void started(Debugger debugger) {
		if(repl == null) {
			repl = new Repl(debugger, classpath.get());
		}
	}

	// A new stop: the REPL gets the imports and variables of the stopped frame, and keeps a draft of the prompt.
	public void prepare(File file, String stoppedClass, String sourceText, Debugger debugger, int frameIndex) {
		final int mine = ++generation;
		String draft = "";
		if(promptStart >= 0) {
			draft = promptText();
			internal = true;
			text.replaceTextRange(promptStart, text.getCharCount() - promptStart, "");
			internal = false;
			promptStart = -1;
			inputStart = text.getCharCount();
		}
		newPrompt();
		if(!draft.isEmpty()) {
			internal = true;
			text.replaceTextRange(inputStart, 0, draft);
			internal = false;
			text.setCaretOffset(text.getCharCount());
			stylePrompt();
		}
		if(repl == null) {
			repl = new Repl(debugger, "");
		}
		final Repl current = repl;
		String path = classpath.get();
		worker.submit(() -> {
			current.setClasspath(path);
			current.reset(file, stoppedClass, sourceText, debugger.variables(frameIndex), frameIndex);
			List<String> shadowed = current.shadowed();
			text.getDisplay().asyncExec(() -> {
				if(mine == generation && notice != null && !shadowed.isEmpty()) {
					notice.accept("the frame also has " + String.join(", ", shadowed) + ", so the REPL's own value is hidden");
				}
			});
		});
	}

	// The end of the debug session: the REPL and its history go.
	public void clear() {
		generation++;
		repl = null;
		history.clear();
		historyIndex = 0;
		resetText();
	}

	// The Clear menu: the text goes, the session (variables, imports, history) stays.
	public void clearScreen() {
		if(promptStart < 0) {
			return;
		}
		resetText();
	}

	void resetText() {
		segments.clear();
		promptStart = -1;
		inputStart = 0;
		popup.close();
		internal = true;
		text.setText("");
		internal = false;
		newPrompt();
	}

	// the prompt at the end, ready to type after
	void newPrompt() {
		if(text.isDisposed()) {
			return;
		}
		internal = true;
		promptStart = text.getCharCount();
		text.replaceTextRange(promptStart, 0, PROMPT);
		internal = false;
		inputStart = text.getCharCount();
		stylePrompt();
		text.setCaretOffset(text.getCharCount());
		text.showSelection();
	}

	// the prompt being typed has the prompt colour
	void stylePrompt() {
		if(promptStart < 0 || text.isDisposed() || promptStart > text.getCharCount()) {
			return;
		}
		text.setStyleRange(style(promptStart, text.getCharCount() - promptStart, KIND_PROMPT));
	}

	StyleRange style(int start, int length, int kind) {
		StyleRange style = new StyleRange();
		style.start = start;
		style.length = length;
		style.foreground = color(kind);
		style.fontStyle = kind == KIND_PROMPT ? SWT.BOLD : SWT.NORMAL;
		return style;
	}

	Color color(int kind) {
		switch(kind) {
		case KIND_PROMPT:
			return theme.keyword;
		case KIND_ERROR:
			return theme.errorText;
		case KIND_NOTE:
			return theme.gutter;
		default:
			return theme.foreground;
		}
	}

	// adds finished text at the end, in the colour of its kind
	void append(String chunk, int kind) {
		if(chunk.isEmpty() || text.isDisposed()) {
			return;
		}
		internal = true;
		int start = text.getCharCount();
		text.replaceTextRange(start, 0, chunk);
		internal = false;
		segments.add(new int[] {start, chunk.length(), kind});
		text.setStyleRange(style(start, chunk.length(), kind));
		inputStart = text.getCharCount();
		text.setTopIndex(text.getLineCount() - 1);
	}

	// Only the prompt at the end can be edited; text typed or pasted anywhere else goes to the end of it, and
	// nothing is edited while a snippet runs.
	void verify(VerifyEvent e) {
		if(internal) {
			return;
		}
		if(promptStart < 0) {
			e.doit = false;
			return;
		}
		if(e.start >= inputStart) {
			return;
		}
		e.doit = false;
		if(!e.text.isEmpty()) {
			int end = text.getCharCount();
			internal = true;
			text.replaceTextRange(end, 0, e.text);
			internal = false;
			text.setCaretOffset(end + e.text.length());
		}
	}

	void keys(VerifyEvent e) {
		if(popup != null && popup.handleKey(e)) {
			return;
		}
		// Home on the prompt line stops after the "> " instead of going into the history
		if(e.keyCode == SWT.HOME && promptStart >= 0 && text.getCaretOffset() >= inputStart && (e.stateMask & (SWT.MOD1 | SWT.ALT)) == 0
			&& text.getLineAtOffset(text.getCaretOffset()) == text.getLineAtOffset(inputStart)) {
			e.doit = false;
			if((e.stateMask & SWT.SHIFT) != 0) {
				Point selection = text.getSelection();
				int anchor = selection.x == text.getCaretOffset() ? selection.y : selection.x;
				text.setSelectionRange(anchor, inputStart - anchor);
			} else {
				text.setSelection(inputStart);
			}
			return;
		}
		boolean ctrl = (e.stateMask & SWT.MOD1) != 0;
		boolean shift = (e.stateMask & SWT.SHIFT) != 0;
		boolean enter = e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR || e.character == '\r' || e.character == '\n';
		if(enter && !shift) {
			// a line break inside an unfinished block, unless forced with Ctrl+Enter
			if(!ctrl && !Repl.complete(promptText())) {
				return;
			}
			e.doit = false;
			send();
			return;
		}
		if(e.keyCode == SWT.ARROW_UP && !ctrl && !shift && atFirstInputLine()) {
			e.doit = false;
			history(true);
			return;
		}
		if(e.keyCode == SWT.ARROW_DOWN && !ctrl && !shift && atLastInputLine()) {
			e.doit = false;
			history(false);
			return;
		}
		if(ctrl && e.keyCode == ' ') {
			e.doit = false;
			complete(true);
			return;
		}
		if(e.keyCode == SWT.TAB && !ctrl && !shift) {
			e.doit = false;
			complete(true);
		}
	}

	String promptText() {
		int count = text.getCharCount();
		return count <= inputStart ? "" : text.getText(inputStart, count - 1);
	}

	boolean atFirstInputLine() {
		int caret = text.getCaretOffset();
		return caret >= inputStart && text.getLineAtOffset(caret) == text.getLineAtOffset(inputStart);
	}

	boolean atLastInputLine() {
		int caret = text.getCaretOffset();
		return caret >= inputStart && text.getLineAtOffset(caret) == text.getLineCount() - 1;
	}

	// Up and Down go through the snippets already evaluated, when the caret is at the edge of the prompt.
	void history(boolean up) {
		if(history.isEmpty()) {
			return;
		}
		historyIndex = Math.max(0, Math.min(history.size(), historyIndex + (up ? -1 : 1)));
		String entry = historyIndex >= history.size() ? "" : history.get(historyIndex);
		internal = true;
		text.replaceTextRange(inputStart, text.getCharCount() - inputStart, entry);
		internal = false;
		text.setCaretOffset(text.getCharCount());
		stylePrompt();
	}

	void modified(ExtendedModifyEvent e) {
		if(internal) {
			return;
		}
		popupRefresh();
		if(e.length != 1) {
			return;
		}
		try {
			if(!text.getTextRange(e.start, 1).equals(".")) {
				return;
			}
		} catch(IllegalArgumentException ex) {
			return;
		}
		int at = e.start + 1;
		text.getDisplay().timerExec(150, () -> {
			if(!text.isDisposed() && text.getCaretOffset() == at) {
				complete(false);
			}
		});
	}

	void send() {
		if(promptStart < 0) {
			return;
		}
		String source = promptText();
		if(source.trim().isEmpty()) {
			return;
		}
		submit(source, lines -> {
		});
	}

	// The prompt keeps its colour and a line break ends it, then the snippet runs. False when it cannot (busy).
	boolean submit(String source, Consumer<List<String>> done) {
		if(promptStart < 0) {
			return false;
		}
		history.add(source);
		historyIndex = history.size();
		internal = true;
		text.replaceTextRange(text.getCharCount(), 0, "\n");
		internal = false;
		segments.add(new int[] {promptStart, text.getCharCount() - promptStart, KIND_PROMPT});
		text.setStyleRange(style(promptStart, text.getCharCount() - promptStart, KIND_PROMPT));
		promptStart = -1;
		inputStart = text.getCharCount();
		run(source, done);
		return true;
	}

	// Evaluates a snippet on the worker and shows what it returned, then starts a new prompt.
	void run(String source, Consumer<List<String>> done) {
		final Repl current = repl;
		final int mine = generation;
		if(current == null) {
			append("No debug session\n", KIND_ERROR);
			newPrompt();
			done.accept(new ArrayList<String>());
			return;
		}
		worker.submit(() -> {
			Repl.Result result = current.eval(source);
			text.getDisplay().asyncExec(() -> {
				if(mine != generation || text.isDisposed()) {
					// a new session has the screen: the result is still handed over, it is just not shown
					done.accept(result.lines);
					return;
				}
				for(String line : result.lines) {
					append(line + "\n", result.error ? KIND_ERROR : KIND_RESULT);
				}
				if(afterEval != null) {
					afterEval.run();
				}
				newPrompt();
				done.accept(result.lines);
			});
		});
	}

	// Completes in a unit that has the stopped frame's context around the user's text, using the editor's engine.
	// The unit is built on the worker, which owns the frame's details.
	void complete(boolean manual) {
		final Repl current = repl;
		if(current == null || completer == null) {
			return;
		}
		String all = text.getText();
		int caret = text.getCaretOffset();
		if(caret < inputStart) {
			return;
		}
		String input = all.substring(inputStart, caret) + all.substring(caret);
		int cursor = caret - inputStart;
		worker.submit(() -> {
			Repl.Wrapper wrapper = current.completionUnit(input, cursor);
			text.getDisplay().asyncExec(() -> {
				if(repl != current || text.isDisposed() || !text.getText().equals(all) || caret != text.getCaretOffset()) {
					return;
				}
				completer.complete(wrapper.file, wrapper.text, wrapper.offset, completions -> {
					if(text.isDisposed() || !text.getText().equals(all) || caret != text.getCaretOffset()) {
						return;
					}
					int start = Math.max(inputStart, Math.min(caret, inputStart + completions.start - wrapper.start));
					popup.show(new CompletionEngine.Completions(start, completions.proposals), manual);
				});
			});
		});
	}

	// Inserts a proposal, keeping the caret between the parentheses of a method.
	void accept(Proposal p) {
		int start = popup.wordStart();
		int caret = text.getCaretOffset();
		if(start < inputStart || start > caret) {
			return;
		}
		String insert = p.insert;
		text.replaceTextRange(start, caret - start, insert);
		int at = start + insert.length();
		if(insert.endsWith("(")) {
			text.replaceTextRange(at, 0, ")");
		}
		text.setCaretOffset(at);
	}

	// Runs a snippet as if it had been typed (used by the headless automation) and returns what it showed.
	public void evaluate(String source, Consumer<List<String>> done) {
		if(promptStart < 0) {
			done.accept(Arrays.asList("The REPL is busy"));
			return;
		}
		internal = true;
		text.replaceTextRange(inputStart, text.getCharCount() - inputStart, source);
		internal = false;
		stylePrompt();
		submit(source, done);
	}
}
