package javapad.ui.action;

import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.dialog.MultiChoiceDialog;
import javapad.ui.dialog.Prompt;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.CodeEditor;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.Location;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javapad.lang.transform.ConstantExtractor;
import javapad.lang.transform.ConvertAnonymousClass;
import javapad.lang.transform.ExtractClass;
import javapad.lang.transform.ExtractInterface;
import javapad.lang.transform.ExtractSuperclass;
import javapad.lang.transform.FieldConverter;
import javapad.lang.transform.FieldEncapsulator;
import javapad.lang.transform.GeneralizeDeclaredType;
import javapad.lang.transform.Inliner;
import javapad.lang.JavaAnalyzer;
import javapad.lang.transform.LocalAssigner;
import javapad.lang.transform.MemberMoves;
import javapad.lang.transform.MethodExtractor;
import javapad.lang.transform.MoveTypeToNewFile;
import javapad.lang.transform.ParameterIntroducer;
import javapad.lang.transform.PullUp;
import javapad.lang.transform.PushDown;
import javapad.lang.transform.Renamer;
import javapad.lang.SourceChange;
import javapad.lang.transform.StaticImporter;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Shell;

// The Refactor menu: Extract Local Variable, Inline, Extract Method and Constant, Convert to Field,
// Encapsulate Field, Introduce Parameter, Rename, Add Static Import, and the type-level refactorings
// (Pull Up / Push Down, Extract Superclass / Interface / Class, Generalize Declared Type,
// Convert Anonymous Class to Nested, Move Type to New File). Analysis runs off the UI thread; edits happen on it.
public class RefactorActions {
	private static final String LOCAL = "Extract Local Variable";
	private static final String STATIC = "Add Static Import";
	private static final String RENAME = "Rename";
	private static final String INLINE = "Inline Local Variable";
	private static final String EXTRACT_METHOD = "Extract Method";
	private static final String EXTRACT_CONSTANT = "Extract Constant";
	private static final String CONVERT_FIELD = "Convert Local Variable to Field";
	private static final String ENCAPSULATE = "Encapsulate Field";
	private static final String INTRODUCE = "Introduce Parameter";
	private static final String PULL_UP = "Pull Up";
	private static final String PUSH_DOWN = "Push Down";
	private static final String EXTRACT_SUPERCLASS = "Extract Superclass";
	private static final String EXTRACT_INTERFACE = "Extract Interface";
	private static final String EXTRACT_CLASS = "Extract Class";
	private static final String GENERALIZE = "Generalize Declared Type";
	private static final String CONVERT_ANONYMOUS = "Convert Anonymous Class to Nested";
	private static final String MOVE_TYPE = "Move Type to New File";

	private final Shell shell;
	private final CodeAssist assist;
	private final Consumer<Location> opener;
	private final Runnable refresher;

	public RefactorActions(Shell shell, CodeAssist assist, Consumer<Location> opener, Runnable refresher) {
		this.shell = shell;
		this.assist = assist;
		this.opener = opener;
		this.refresher = refresher;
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

	public void inline(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, INLINE, r -> Inliner.inline(r, caret), change -> apply(tab, INLINE, change));
	}

	public void convertToField(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, CONVERT_FIELD, r -> FieldConverter.convert(r, caret), change -> apply(tab, CONVERT_FIELD, change));
	}

	public void encapsulateField(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, ENCAPSULATE, r -> FieldEncapsulator.encapsulate(r, caret), change -> apply(tab, ENCAPSULATE, change));
	}

	public void extractMethod(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int start = selection.x;
		int end = selection.y;
		if(start == end) {
			info(EXTRACT_METHOD, "Select the statements or an expression to extract into a method first.");
			return;
		}
		analyze(tab, EXTRACT_METHOD, r -> new Object[] {r, MethodExtractor.plan(r, start, end)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			MethodExtractor.Plan plan = (MethodExtractor.Plan)found[1];
			if(plan.error != null) {
				info(EXTRACT_METHOD, plan.error);
				return;
			}
			String name = Prompt.ask(shell, EXTRACT_METHOD, "New method name:", plan.suggestion);
			if(name != null) {
				apply(tab, EXTRACT_METHOD, MethodExtractor.extract(r, start, end, name.trim()));
			}
		});
	}

	public void extractConstant(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int start = selection.x;
		int end = selection.y;
		if(start == end) {
			info(EXTRACT_CONSTANT, "Select the constant expression first.");
			return;
		}
		analyze(tab, EXTRACT_CONSTANT, r -> new Object[] {r, ConstantExtractor.refusal(r, start, end)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			if(found[1] != null) {
				info(EXTRACT_CONSTANT, (String)found[1]);
				return;
			}
			String name = Prompt.ask(shell, EXTRACT_CONSTANT, "New constant name:", "VALUE");
			if(name != null) {
				apply(tab, EXTRACT_CONSTANT, ConstantExtractor.extract(r, start, end, name.trim()));
			}
		});
	}

	public void introduceParameter(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int start = selection.x;
		int end = selection.y;
		if(start == end) {
			info(INTRODUCE, "Select the expression to turn into a parameter first.");
			return;
		}
		analyze(tab, INTRODUCE, r -> new Object[] {r, ParameterIntroducer.refusal(r, start, end), ParameterIntroducer.suggest(r, start, end)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			if(found[1] != null) {
				info(INTRODUCE, (String)found[1]);
				return;
			}
			String name = Prompt.ask(shell, INTRODUCE, "New parameter name:", (String)found[2]);
			if(name != null) {
				apply(tab, INTRODUCE, ParameterIntroducer.introduce(r, start, end, name.trim()));
			}
		});
	}

	// A checklist of labels with the given index preselected (or none when it is -1); null when cancelled or empty.
	private List<String> pickMembers(String title, List<String> labels, int preselectedIndex) {
		List<Boolean> preselected = new ArrayList<Boolean>();
		for(int i = 0; i < labels.size(); i++) {
			preselected.add(preselectedIndex < 0 || i == preselectedIndex);
		}
		List<String> picked = MultiChoiceDialog.choose(shell, title, labels, preselected);
		return picked == null || picked.isEmpty() ? null : picked;
	}

	public void pullUp(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, PULL_UP, r -> new Object[] {r, PullUp.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			PullUp.Plan plan = (PullUp.Plan)found[1];
			if(plan.error != null) {
				info(PULL_UP, plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			for(MemberMoves.Choice choice : plan.choices) {
				labels.add(choice.label);
			}
			List<String> picked = pickMembers("Pull up to " + plan.superName + ":", labels, plan.caretChoice);
			if(picked != null) {
				apply(tab, PULL_UP, PullUp.pull(r, caret, picked));
			}
		});
	}

	public void pushDown(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, PUSH_DOWN, r -> new Object[] {r, PushDown.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			PushDown.Plan plan = (PushDown.Plan)found[1];
			if(plan.error != null) {
				info(PUSH_DOWN, plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			for(MemberMoves.Choice choice : plan.choices) {
				labels.add(choice.label);
			}
			List<String> picked = pickMembers("Push down to " + String.join(", ", plan.subclassNames) + ":", labels, plan.caretChoice);
			if(picked != null) {
				apply(tab, PUSH_DOWN, PushDown.push(r, caret, picked));
			}
		});
	}

	public void extractSuperclass(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, EXTRACT_SUPERCLASS, r -> new Object[] {r, ExtractSuperclass.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			ExtractSuperclass.Plan plan = (ExtractSuperclass.Plan)found[1];
			if(plan.error != null) {
				info(EXTRACT_SUPERCLASS, plan.error);
				return;
			}
			List<Boolean> preselected = new ArrayList<Boolean>();
			for(String sibling : plan.siblings) {
				preselected.add(sibling.equals(plan.caretType));
			}
			List<String> siblings = MultiChoiceDialog.choose(shell, "Extract a superclass from:", plan.siblings, preselected);
			if(siblings == null || siblings.isEmpty()) {
				return;
			}
			if(siblings.size() < 2) {
				info(EXTRACT_SUPERCLASS, "Pick at least two sibling types to extract a superclass from.");
				return;
			}
			ExtractSuperclass.MemberPlan members = ExtractSuperclass.planMembers(r, caret, siblings);
			if(members.error != null) {
				info(EXTRACT_SUPERCLASS, members.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			for(MemberMoves.Choice choice : members.choices) {
				labels.add(choice.label);
			}
			List<String> pickedMembers = pickMembers("Move to the new superclass:", labels, -2);
			if(pickedMembers == null) {
				return;
			}
			String name = Prompt.ask(shell, EXTRACT_SUPERCLASS, "New superclass name:", members.suggestion);
			if(name != null) {
				apply(tab, EXTRACT_SUPERCLASS, ExtractSuperclass.extract(r, caret, siblings, pickedMembers, name.trim()));
			}
		});
	}

	public void extractInterface(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, EXTRACT_INTERFACE, r -> new Object[] {r, ExtractInterface.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			ExtractInterface.Plan plan = (ExtractInterface.Plan)found[1];
			if(plan.error != null) {
				info(EXTRACT_INTERFACE, plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			for(MemberMoves.Choice choice : plan.choices) {
				labels.add(choice.label);
			}
			List<String> picked = pickMembers("Put in the new interface:", labels, -2);
			if(picked == null) {
				return;
			}
			String name = Prompt.ask(shell, EXTRACT_INTERFACE, "New interface name:", plan.suggestion);
			if(name != null) {
				apply(tab, EXTRACT_INTERFACE, ExtractInterface.extract(r, caret, picked, name.trim()));
			}
		});
	}

	public void extractClass(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, EXTRACT_CLASS, r -> new Object[] {r, ExtractClass.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			ExtractClass.Plan plan = (ExtractClass.Plan)found[1];
			if(plan.error != null) {
				info(EXTRACT_CLASS, plan.error);
				return;
			}
			List<String> picked = pickMembers("Extract into the new class:", plan.labels, -2);
			if(picked == null) {
				return;
			}
			List<String> fieldNames = new ArrayList<String>();
			for(int i = 0; i < plan.labels.size(); i++) {
				if(picked.contains(plan.labels.get(i))) {
					fieldNames.add(plan.fields.get(i));
				}
			}
			String suggestion = plan.fields.isEmpty() ? "Details" : plan.suggestion;
			String name = Prompt.ask(shell, EXTRACT_CLASS, "New container class name:", suggestion);
			if(name != null) {
				apply(tab, EXTRACT_CLASS, ExtractClass.extract(r, caret, fieldNames, name.trim()));
			}
		});
	}

	public void generalizeDeclaredType(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, GENERALIZE, r -> new Object[] {r, GeneralizeDeclaredType.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			GeneralizeDeclaredType.Plan plan = (GeneralizeDeclaredType.Plan)found[1];
			if(plan.error != null) {
				info(GENERALIZE, plan.error);
				return;
			}
			String pick = plan.labels.size() == 1 ? plan.labels.get(0) : ChoiceDialog.choose(shell, "Generalize '" + plan.variableName + "' to:", plan.labels);
			if(pick != null) {
				apply(tab, GENERALIZE, GeneralizeDeclaredType.generalize(r, caret, pick));
			}
		});
	}

	public void convertAnonymousClass(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, CONVERT_ANONYMOUS, r -> new Object[] {r, ConvertAnonymousClass.plan(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			ConvertAnonymousClass.Plan plan = (ConvertAnonymousClass.Plan)found[1];
			if(plan.error != null) {
				info(CONVERT_ANONYMOUS, plan.error);
				return;
			}
			String name = Prompt.ask(shell, CONVERT_ANONYMOUS, "New nested class name:", plan.suggestion);
			if(name != null) {
				apply(tab, CONVERT_ANONYMOUS, ConvertAnonymousClass.convert(r, caret, name.trim()));
			}
		});
	}

	public void moveTypeToNewFile(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, MOVE_TYPE, r -> MoveTypeToNewFile.plan(r, caret), plan -> {
			if(plan.error != null) {
				info(MOVE_TYPE, plan.error);
				return;
			}
			File target = new File(tab.file.getParentFile(), plan.fileName);
			if(target.exists()) {
				info(MOVE_TYPE, plan.fileName + " already exists beside " + tab.file.getName() + ".");
				return;
			}
			try {
				Files.writeString(target.toPath(), plan.newContent, StandardCharsets.UTF_8);
			} catch(Exception e) {
				info(MOVE_TYPE, "Cannot create " + plan.fileName + ": " + e.getMessage());
				return;
			}
			tab.editor.replaceContentMinimal(plan.modifiedText);
			opener.accept(new Location(target, 1, 1));
			refresher.run();
		});
	}
}
