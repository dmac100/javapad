package javapad.ui.action;

import javapad.lang.transform.ConstructorGenerator;
import javapad.lang.transform.ElementComment;
import javapad.lang.transform.Externalizer;
import javapad.lang.transform.GettersAndSetters;
import javapad.lang.JavaAnalyzer;
import javapad.lang.transform.MemberSorter;
import javapad.lang.transform.MethodStubs;
import javapad.lang.transform.ObjectMethods;
import javapad.lang.SourceChange;
import javapad.lang.transform.Surrounder;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Shell;

// The Source menu's editing and generation commands: comments, element comments, sorting, surround, and
// the Generate ... family. Analysis runs off the UI thread; dialogs and edits happen on it.
public class SourceActions {
	private final Shell shell;
	private final CodeAssist assist;
	private final ImportActions imports;
	private final Consumer<Location> opener;

	public SourceActions(Shell shell, CodeAssist assist, ImportActions imports, Consumer<Location> opener) {
		this.shell = shell;
		this.assist = assist;
		this.imports = imports;
		this.opener = opener;
	}

	private void info(String title, String message) {
		ConfirmDialog.message(shell, title, message, SWT.ICON_INFORMATION);
	}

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
		if(change == null) {
			info(title, "The file could not be analyzed.");
		} else if(change.error != null) {
			info(title, change.error);
		} else {
			tab.editor.apply(change);
		}
	}

	// ---- editing (no analysis needed) ----

	public void toggleComment(EditorTab tab) {
		String error = tab.editor.toggleComment();
		if(error != null) {
			info("Toggle Comment", error);
		}
	}

	public void addBlockComment(EditorTab tab) {
		String error = tab.editor.addBlockComment();
		if(error != null) {
			info("Add Block Comment", error);
		}
	}

	public void removeBlockComment(EditorTab tab) {
		String error = tab.editor.removeBlockComment();
		if(error != null) {
			info("Remove Block Comment", error);
		}
	}

	public void shiftRight(EditorTab tab) {
		tab.editor.shiftLines(false);
	}

	public void shiftLeft(EditorTab tab) {
		tab.editor.shiftLines(true);
	}

	public void correctIndentation(EditorTab tab) {
		tab.editor.correctIndentation();
	}

	public void formatElement(EditorTab tab) {
		tab.editor.formatElement();
	}

	// Format the file and organize its imports, in one step.
	public void cleanUp(EditorTab tab) {
		if(tab.file.getName().endsWith(".java") && !tab.isLibrary()) {
			tab.editor.formatAll();
			imports.organize(tab);
		} else {
			tab.editor.formatAll();
		}
	}

	// ---- one-shot analysis commands ----

	public void sortMembers(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Sort Members", r -> MemberSorter.sort(r, caret), change -> apply(tab, "Sort Members", change));
	}

	public void elementComment(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate Element Comment", r -> ElementComment.add(r, caret), change -> apply(tab, "Generate Element Comment", change));
	}

	public void surroundWith(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int start = selection.x;
		int end = selection.y;
		analyze(tab, "Surround With", r -> {
			// returning the result lets the choice be made with this same analysis, after the refusal check
			return new Object[] {r, Surrounder.refusal(r, start, end)};
		}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			if(found[1] != null) {
				info("Surround With", (String)found[1]);
				return;
			}
			String pick = ChoiceDialog.choose(shell, "Surround selection with", Surrounder.labels());
			if(pick != null) {
				apply(tab, "Surround With", Surrounder.surround(r, start, end, Surrounder.byLabel(pick)));
			}
		});
	}

	// ---- generation commands with a checklist ----

	public void generateGettersAndSetters(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate Getters and Setters", r -> new Object[] {r, GettersAndSetters.plan(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			GettersAndSetters.Plan plan = (GettersAndSetters.Plan)found[1];
			if(plan.error != null) {
				info("Generate Getters and Setters", plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			List<Boolean> preselected = new ArrayList<Boolean>();
			List<Integer> getters = new ArrayList<Integer>();
			List<Integer> setters = new ArrayList<Integer>();
			for(int i = 0; i < plan.choices.size(); i++) {
				GettersAndSetters.Choice choice = plan.choices.get(i);
				labels.add(choice.label);
				preselected.add(true);
				if(choice.setter) {
					setters.add(i);
				} else {
					getters.add(i);
				}
			}
			List<MultiChoiceDialog.Group> groups = new ArrayList<MultiChoiceDialog.Group>();
			if(!getters.isEmpty()) {
				groups.add(new MultiChoiceDialog.Group("Getters Only", getters));
			}
			if(!setters.isEmpty()) {
				groups.add(new MultiChoiceDialog.Group("Setters Only", setters));
			}
			List<String> picked = MultiChoiceDialog.choose(shell, "Generate getters and setters for:", labels, preselected, groups);
			if(picked == null || picked.isEmpty()) {
				return;
			}
			List<GettersAndSetters.Choice> chosen = new ArrayList<GettersAndSetters.Choice>();
			for(GettersAndSetters.Choice choice : plan.choices) {
				if(picked.contains(choice.label)) {
					chosen.add(choice);
				}
			}
			apply(tab, "Generate Getters and Setters", GettersAndSetters.generate(result, caret, chosen));
		});
	}

	public void generateConstructorUsingFields(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate Constructor using Fields", r -> new Object[] {r, ConstructorGenerator.planFields(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			ConstructorGenerator.FieldPlan plan = (ConstructorGenerator.FieldPlan)found[1];
			if(plan.error != null) {
				info("Generate Constructor using Fields", plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			List<Boolean> preselected = new ArrayList<Boolean>();
			for(ConstructorGenerator.Choice choice : plan.choices) {
				labels.add(choice.label);
				preselected.add(true);
			}
			List<String> picked = MultiChoiceDialog.choose(shell, "Initialize fields:", labels, preselected);
			if(picked == null || picked.isEmpty()) {
				return;
			}
			List<String> names = new ArrayList<String>();
			for(ConstructorGenerator.Choice choice : plan.choices) {
				if(picked.contains(choice.label)) {
					names.add(choice.field);
				}
			}
			apply(tab, "Generate Constructor using Fields", ConstructorGenerator.generateUsingFields(result, caret, names));
		});
	}

	public void addConstructorFromSuperclass(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Add Constructor from Superclass", r -> new Object[] {r, ConstructorGenerator.planSuper(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			ConstructorGenerator.SuperPlan plan = (ConstructorGenerator.SuperPlan)found[1];
			if(plan.error != null) {
				info("Add Constructor from Superclass", plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			List<Boolean> preselected = new ArrayList<Boolean>();
			for(ConstructorGenerator.SuperChoice choice : plan.choices) {
				labels.add(choice.label);
				preselected.add(true);
			}
			List<String> picked = MultiChoiceDialog.choose(shell, "Add constructors from the superclass:", labels, preselected);
			if(picked == null || picked.isEmpty()) {
				return;
			}
			List<ConstructorGenerator.SuperChoice> chosen = new ArrayList<ConstructorGenerator.SuperChoice>();
			for(ConstructorGenerator.SuperChoice choice : plan.choices) {
				if(picked.contains(choice.label)) {
					chosen.add(choice);
				}
			}
			apply(tab, "Add Constructor from Superclass", ConstructorGenerator.generateSuper(result, caret, chosen));
		});
	}

	public void overrideMethods(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Override/Implement Methods", r -> new Object[] {r, MethodStubs.planOverride(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			MethodStubs.Plan plan = (MethodStubs.Plan)found[1];
			if(plan.error != null) {
				info("Override/Implement Methods", plan.error);
				return;
			}
			List<String> labels = new ArrayList<String>();
			List<Boolean> preselected = new ArrayList<Boolean>();
			for(MethodStubs.Choice choice : plan.choices) {
				labels.add(choice.label);
				preselected.add(choice.required);
			}
			List<String> picked = MultiChoiceDialog.choose(shell, "Override or implement:", labels, preselected);
			if(picked == null || picked.isEmpty()) {
				return;
			}
			List<MethodStubs.Choice> chosen = new ArrayList<MethodStubs.Choice>();
			for(MethodStubs.Choice choice : plan.choices) {
				if(picked.contains(choice.label)) {
					chosen.add(choice);
				}
			}
			apply(tab, "Override/Implement Methods", MethodStubs.generateOverride(result, caret, chosen));
		});
	}

	public void delegateMethods(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate Delegate Methods", r -> new Object[] {r, MethodStubs.delegateFields(r, caret)}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			@SuppressWarnings("unchecked")
			List<String> fields = (List<String>)found[1];
			if(fields.isEmpty()) {
				info("Generate Delegate Methods", "The type has no field whose type has methods to delegate to.");
				return;
			}
			// only fields with methods left to delegate are worth asking about
			Map<String, MethodStubs.Plan> plans = new LinkedHashMap<String, MethodStubs.Plan>();
			String firstError = null;
			for(String candidate : fields) {
				MethodStubs.Plan candidatePlan = MethodStubs.planDelegates(r, caret, candidate);
				if(candidatePlan.error == null) {
					plans.put(candidate, candidatePlan);
				} else if(firstError == null) {
					firstError = candidatePlan.error;
				}
			}
			if(plans.isEmpty()) {
				info("Generate Delegate Methods", firstError);
				return;
			}
			List<String> viable = new ArrayList<String>(plans.keySet());
			String field = viable.size() == 1 ? viable.get(0) : ChoiceDialog.choose(shell, "Delegate to which field?", viable);
			if(field == null) {
				return;
			}
			MethodStubs.Plan plan = plans.get(field);
			List<String> labels = new ArrayList<String>();
			List<Boolean> preselected = new ArrayList<Boolean>();
			for(MethodStubs.Choice choice : plan.choices) {
				labels.add(choice.label);
				preselected.add(false);
			}
			List<String> picked = MultiChoiceDialog.choose(shell, "Delegate " + field + " methods:", labels, preselected);
			if(picked == null || picked.isEmpty()) {
				return;
			}
			List<MethodStubs.Choice> chosen = new ArrayList<MethodStubs.Choice>();
			for(MethodStubs.Choice choice : plan.choices) {
				if(picked.contains(choice.label)) {
					chosen.add(choice);
				}
			}
			apply(tab, "Generate Delegate Methods", MethodStubs.generateDelegates(r, caret, field, chosen));
		});
	}

	public void generateHashCodeAndEquals(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate hashCode() and equals()", r -> new Object[] {r, ObjectMethods.plan(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			ObjectMethods.Plan plan = (ObjectMethods.Plan)found[1];
			if(plan.error != null) {
				info("Generate hashCode() and equals()", plan.error);
				return;
			}
			List<String> names = chooseFields(tab, caret, plan.fields, "Fields for equals() and hashCode():");
			if(names == null) {
				return;
			}
			apply(tab, "Generate hashCode() and equals()", ObjectMethods.generateHashEquals(result, caret, names));
		});
	}

	public void generateToString(EditorTab tab) {
		int caret = tab.editor.getControl().getCaretOffset();
		analyze(tab, "Generate toString()", r -> new Object[] {r, ObjectMethods.plan(r, caret)}, found -> {
			JavaAnalyzer.Result result = (JavaAnalyzer.Result)found[0];
			ObjectMethods.Plan plan = (ObjectMethods.Plan)found[1];
			if(plan.error != null) {
				info("Generate toString()", plan.error);
				return;
			}
			List<String> names = chooseFields(tab, caret, plan.fields, "Fields for toString():");
			if(names == null) {
				return;
			}
			apply(tab, "Generate toString()", ObjectMethods.generateToString(result, caret, names));
		});
	}

	// The checklist of fields, or every field when there is nothing to choose between; null when cancelled
	// (a checklist with nothing ticked is a cancellation, not "no fields").
	private List<String> chooseFields(EditorTab tab, int caret, List<String> fields, String title) {
		if(fields.isEmpty()) {
			return fields;
		}
		List<Boolean> preselected = new ArrayList<Boolean>();
		for(int i = 0; i < fields.size(); i++) {
			preselected.add(true);
		}
		List<String> picked = MultiChoiceDialog.choose(shell, title, fields, preselected);
		return picked == null || picked.isEmpty() ? null : picked;
	}

	// ---- externalized strings ----

	public void externalizeStrings(EditorTab tab) {
		Point selection = tab.editor.getControl().getSelection();
		int start = selection.x;
		int end = selection.y;
		analyze(tab, "Externalize Strings", r -> {
			Externalizer.Plan plan = Externalizer.planLiterals(r, start, end);
			Map<String, String> existing = new LinkedHashMap<String, String>();
			String existingContent = "";
			if(plan.error == null) {
				File props = new File(tab.file.getParentFile(), plan.propertiesFileName);
				if(props.isFile()) {
					try {
						existingContent = Files.readString(props.toPath(), StandardCharsets.UTF_8);
						existing = Externalizer.parseProperties(existingContent);
					} catch(Exception e) {
						existingContent = "";
					}
				}
			}
			return new Object[] {r, plan, existing, existingContent};
		}, found -> {
			JavaAnalyzer.Result r = (JavaAnalyzer.Result)found[0];
			Externalizer.Plan plan = (Externalizer.Plan)found[1];
			@SuppressWarnings("unchecked")
			Map<String, String> existing = (Map<String, String>)found[2];
			String existingContent = (String)found[3];
			if(plan.error != null) {
				info("Externalize Strings", plan.error);
				return;
			}
			List<Integer> pickedIndexes = new ArrayList<Integer>();
			List<String> keys = new ArrayList<String>();
			if(start == end) {
				Externalizer.Literal literal = plan.literals.get(0);
				String key = Prompt.ask(shell, "Externalize Strings", "Key in " + plan.propertiesFileName + ":", literal.suggestedKey);
				if(key == null) {
					return;
				}
				key = key.trim();
				if(existing.containsKey(key) && !literal.value.equals(existing.get(key))) {
					info("Externalize Strings", "The key '" + key + "' already has a different value in " + plan.propertiesFileName + ".");
					return;
				}
				pickedIndexes.add(0);
				keys.add(key);
			} else {
				List<String> labels = new ArrayList<String>();
				List<Boolean> preselected = new ArrayList<Boolean>();
				for(Externalizer.Literal literal : plan.literals) {
					labels.add(literal.label);
					preselected.add(true);
				}
				List<String> pickedLabels = MultiChoiceDialog.choose(shell, "Externalize these strings:", labels, preselected);
				if(pickedLabels == null || pickedLabels.isEmpty()) {
					return;
				}
				Set<String> used = new HashSet<String>(existing.keySet());
				for(int i = 0; i < plan.literals.size(); i++) {
					if(pickedLabels.contains(plan.literals.get(i).label)) {
						pickedIndexes.add(i);
						keys.add(Externalizer.uniqueKey(Externalizer.slug(plan.literals.get(i).value), used));
					}
				}
				if(pickedIndexes.isEmpty()) {
					return;
				}
			}
			Externalizer.Result result = Externalizer.externalize(r, plan, pickedIndexes, keys, existing.keySet());
			if(result.change.error != null) {
				info("Externalize Strings", result.change.error);
				return;
			}
			if(!result.entries.isEmpty()) {
				File props = new File(tab.file.getParentFile(), plan.propertiesFileName);
				StringBuilder content = new StringBuilder(existingContent);
				if(content.length() > 0 && !content.toString().endsWith("\n")) {
					content.append("\n");
				}
				for(Map.Entry<String, String> entry : result.entries.entrySet()) {
					content.append(entry.getKey()).append('=').append(Externalizer.encodeValue(entry.getValue())).append("\n");
				}
				try {
					Files.writeString(props.toPath(), content.toString(), StandardCharsets.UTF_8);
				} catch(Exception e) {
					info("Externalize Strings", "Cannot write " + plan.propertiesFileName + ": " + e.getMessage());
					return;
				}
			}
			apply(tab, "Externalize Strings", result.change);
		});
	}

	public void findBrokenExternalizedStrings(EditorTab tab) {
		analyze(tab, "Find Broken Externalized Strings", r -> {
			Map<String, String> byFileName = new LinkedHashMap<String, String>();
			for(String base : Externalizer.bundleBases(r)) {
				String fileName = base.substring(base.lastIndexOf('.') + 1) + ".properties";
				File props = new File(tab.file.getParentFile(), fileName);
				if(props.isFile()) {
					try {
						byFileName.put(fileName, Files.readString(props.toPath(), StandardCharsets.UTF_8));
					} catch(Exception e) {
						// treated as missing below
					}
				}
			}
			return Externalizer.findBroken(r, byFileName);
		}, broken -> {
			if(broken.isEmpty()) {
				info("Find Broken Externalized Strings", "No broken externalized strings in this file.");
				return;
			}
			List<String> labels = new ArrayList<String>();
			for(Externalizer.Broken b : broken) {
				labels.add(b.label);
			}
			String pick = ChoiceDialog.choose(shell, "Broken externalized strings", labels);
			if(pick != null) {
				for(Externalizer.Broken b : broken) {
					if(b.label.equals(pick)) {
						opener.accept(new Location(tab.file, b.line, 1));
						break;
					}
				}
			}
		});
	}
}
