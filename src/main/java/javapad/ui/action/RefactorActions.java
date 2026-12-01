package javapad.ui.action;

import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.CodeEditor;
import javapad.ui.editor.EditorTab;

import java.util.function.Consumer;
import java.util.function.Function;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LocalAssigner;
import javapad.lang.Renamer;
import javapad.lang.SourceChange;
import javapad.lang.StaticImporter;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Shell;

// Assign Selection to Local Variable and Add Static Import. Analysis runs off the UI thread; edits happen on it.
public class RefactorActions {
	private static final String LOCAL = "Assign to Local Variable";
	private static final String STATIC = "Add Static Import";
	private static final String RENAME = "Rename";

	private final Shell shell;
	private final CodeAssist assist;

	public RefactorActions(Shell shell, CodeAssist assist) {
		this.shell = shell;
		this.assist = assist;
	}

	private void info(String title, String message) {
		ConfirmDialog.message(shell, title, message, SWT.ICON_INFORMATION);
	}

	// Analyzes the editor's text, and carries on only if it is still the same text when the work is done.
	private <T> void analyze(EditorTab tab, String title, Function<JavaAnalyzer.Result, T> work, Consumer<T> done) {
		JavaAnalyzer analyzer = assist.analyzer();
		if(!tab.file.getName().endsWith(".java") || tab.isLibrary()) {
			info(title, "Open a Java source file of the project first.");
			return;
		}
		if(analyzer == null) {
			info(title, "Open a project first.");
			return;
		}
		CodeEditor ed = tab.editor;
		String content = ed.getContent();
		assist.submit(() -> {
			JavaAnalyzer.Result r = analyzer.analyze(tab.file, content);
			return r == null ? null : work.apply(r);
		}, result -> {
			if(ed.getControl().isDisposed() || !ed.getContent().equals(content)) {
				return;
			}
			if(result == null) {
				info(title, "The file could not be analyzed.");
			} else {
				done.accept(result);
			}
		});
	}

	private void apply(EditorTab tab, String title, SourceChange change) {
		if(change.error != null) {
			info(title, change.error);
		} else {
			tab.editor.apply(change);
		}
	}

	public void assignToLocal(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int caret = tab.editor.getControl().getCaretOffset();
		int start = selection.x == selection.y ? caret : selection.x;
		int end = selection.x == selection.y ? caret : selection.y;
		analyze(tab, LOCAL, r -> LocalAssigner.assign(r, start, end), change -> apply(tab, LOCAL, change));
	}

	// Alt+Shift+R: renames the identifier at the cursor, or the selected one, in place with its other uses in the file.
	public void rename(EditorTab tab) {
		if(tab.editor.isReadOnly()) {
			return;
		}
		String content = tab.editor.getContent();
		Point selection = tab.editor.getControl().getSelection();
		int[] range = Renamer.identifierAt(content, selection.x, selection.y);
		if(range == null) {
			info(RENAME, "Put the cursor on an identifier first.");
			return;
		}
		analyze(tab, RENAME, r -> Renamer.ranges(r, range[0], range[1]), found -> {
			Renamer.Ranges foundRanges = (Renamer.Ranges)found;
			if(foundRanges.error != null) {
				info(RENAME, foundRanges.error);
				return;
			}
			tab.editor.beginRename(range[0], range[1], foundRanges.ranges);
		});
	}

	public void addStaticImport(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int offset = selection.x == selection.y ? tab.editor.getControl().getCaretOffset() : selection.x;
		analyze(tab, STATIC, r -> {
			StaticImporter.Target target = StaticImporter.find(r, offset);
			// with a single choice the change is made straight away, from this same analysis
			SourceChange change = target.error == null && target.choices.size() == 1 ? StaticImporter.apply(r, offset, target.choices.get(0)) : null;
			return new Object[] {r, target, change};
		}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			StaticImporter.Target target = (StaticImporter.Target)found[1];
			if(target.error != null) {
				info(STATIC, target.error);
				return;
			}
			if(found[2] != null) {
				apply(tab, STATIC, (SourceChange)found[2]);
				return;
			}
			String content = tab.editor.getContent();
			String pick = ChoiceDialog.choose(shell, "Import which method?", target.choices);
			if(pick != null && content.equals(tab.editor.getContent())) {
				assist.submit(() -> StaticImporter.apply(r, offset, pick), change -> {
					if(change != null && !tab.editor.getControl().isDisposed() && content.equals(tab.editor.getContent())) {
						apply(tab, STATIC, change);
					}
				});
			}
		});
	}
}
