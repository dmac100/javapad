package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;

// Refactor > Push Down: copies members of a class into each of its direct subclasses in the project,
// and removes them from the class. Refused when the class's own remaining code still uses a pushed
// member, or an abstract method would land in a concrete subclass.
public class PushDown {
	public static class Plan {
		public String error;
		public String className;
		public final List<MemberMoves.Choice> choices = new ArrayList<MemberMoves.Choice>();
		public final List<String> subclassNames = new ArrayList<String>();
		public int caretChoice = -1;
		TreePath typePath;
		final List<TreePath> subclassPaths = new ArrayList<TreePath>();

		// A direct subclass wherever it is declared (its own file, for the across-files plan).
		public static class Sub {
			public File file;
			public String qualified;
			public String name;
		}

		public final List<Sub> subs = new ArrayList<Sub>();
		// the analysis the choices and members belong to (their positions are only valid in it)
		JavaAnalyzer.Result result;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		String kindError = MemberMoves.classKindError(type, "Push Down");
		if(kindError != null) {
			plan.error = kindError;
			return plan;
		}
		Element found = ClassMembers.element(r, typePath);
		if(!(found instanceof TypeElement) || type.getSimpleName().length() == 0) {
			plan.error = "Push Down works on members of a named class.";
			return plan;
		}
		TypeElement element = (TypeElement)found;
		plan.className = type.getSimpleName().toString();
		plan.typePath = typePath;
		new TreePathScanner<Void, Void>() {
			public Void visitClass(ClassTree node, Void p) {
				Element e = ClassMembers.element(r, getCurrentPath());
				if(e instanceof TypeElement && !e.equals(element) && node.getKind() == Tree.Kind.CLASS) {
					javax.lang.model.type.TypeMirror sup = ((TypeElement)e).getSuperclass();
					if(sup != null && sup.getKind() == javax.lang.model.type.TypeKind.DECLARED
						&& element.equals(((javax.lang.model.type.DeclaredType)sup).asElement())) {
						plan.subclassPaths.add(new TreePath(getCurrentPath(), node));
						plan.subclassNames.add(node.getSimpleName().toString());
						Plan.Sub sub = new Plan.Sub();
						sub.file = new File(r.unit.getSourceFile().toUri());
						sub.qualified = ((TypeElement)e).getQualifiedName().toString();
						sub.name = node.getSimpleName().toString();
						plan.subs.add(sub);
					}
				}
				return super.visitClass(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		if(plan.subclassNames.isEmpty()) {
			plan.error = "No subclass of " + plan.className + " is declared in this file to push members down to.";
			return plan;
		}
		for(MemberMoves.Choice choice : MemberMoves.choices(r, typePath)) {
			// a static field pushed down would split one shared field into one per subclass
			if(choice.field && choice.element != null && choice.element.getModifiers().contains(Modifier.STATIC)) {
				continue;
			}
			plan.choices.add(choice);
		}
		plan.caretChoice = MemberMoves.choiceAt(r, plan.choices, offset);
		if(plan.choices.isEmpty()) {
			plan.error = plan.className + " has no field or method to push down.";
		}
		return plan;
	}

	public static SourceChange push(JavaAnalyzer.Result r, int offset, List<String> pickedLabels) {
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		if(pickedLabels == null || pickedLabels.isEmpty()) {
			return SourceChange.refused("Select at least one member to push down.");
		}
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		Set<Element> pickedElements = new HashSet<Element>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(pickedLabels.contains(choice.label)) {
				picked.add(choice);
				pickedElements.add(choice.element);
			}
		}
		if(picked.isEmpty()) {
			return SourceChange.refused("Select at least one member to push down.");
		}
		Element owner = ClassMembers.element(r, plan.typePath);
		for(MemberMoves.Choice choice : picked) {
			if(!choice.field && MemberMoves.isAbstract(choice.element)) {
				for(TreePath subclass : plan.subclassPaths) {
					Element sub = ClassMembers.element(r, subclass);
					if(sub != null && !sub.getModifiers().contains(Modifier.ABSTRACT)) {
						return SourceChange.refused(choice.label + " is abstract, and " + ((ClassTree)subclass.getLeaf()).getSimpleName() + " is not abstract; push down a concrete method, or make the subclass abstract first.");
					}
				}
			}
		}
		// what stays in the class must not still use what is leaving it
		for(Tree member : ClassMembers.sourceMembers(r, (ClassTree)plan.typePath.getLeaf())) {
			if(pickedElements.contains(ClassMembers.element(r, new TreePath(plan.typePath, member)))) {
				continue;
			}
			for(MemberMoves.Ref ref : MemberMoves.referencesTo(r, new TreePath(plan.typePath, member), owner, new HashSet<Element>())) {
				if(pickedElements.contains(ref.element)) {
					return SourceChange.refused(plan.className + " still uses " + ref.element.getSimpleName() + ", which push down would remove; leave that member where it is.");
				}
			}
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(MemberMoves.Choice choice : picked) {
			edits.add(MemberMoves.removal(r, choice.member));
		}
		for(TreePath subclass : plan.subclassPaths) {
			String indent = ClassMembers.memberIndent(r, subclass);
			List<String> slices = new ArrayList<String>();
			for(MemberMoves.Choice choice : picked) {
				slices.add(MemberMoves.slice(r, choice.member, indent));
			}
			edits.add(MemberMoves.appendEdit(r, subclass, slices));
		}
		String result = Edits.apply(r.text, edits);
		String firstChoice = picked.get(0).element.getSimpleName().toString();
		String firstSlice = ClassMembers.withEndings(r.text, MemberMoves.slice(r, picked.get(0).member, ClassMembers.memberIndent(r, plan.subclassPaths.get(0))));
		int at = result.indexOf(firstSlice);
		int select = at < 0 ? 0 : at + Math.max(0, firstSlice.indexOf(firstChoice));
		return SourceChange.of(result, select, firstChoice.length());
	}

	// The plan across the project: every direct subclass in any of the files given, not just this one.
	public static Plan planAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int offset) {
		Plan plan = new Plan();
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			plan.error = "The file could not be analyzed.";
			return plan;
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		if(cr == null) {
			plan.error = "The file could not be analyzed.";
			return plan;
		}
		TreePath typePath = ClassMembers.typeAt(cr, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		String kindError = MemberMoves.classKindError(type, "Push Down");
		if(kindError != null) {
			plan.error = kindError;
			return plan;
		}
		Element found = ClassMembers.element(cr, typePath);
		if(!(found instanceof TypeElement) || type.getSimpleName().length() == 0) {
			plan.error = "Push Down works on members of a named class.";
			return plan;
		}
		TypeElement element = (TypeElement)found;
		String qualified = element.getQualifiedName().toString();
		plan.className = type.getSimpleName().toString();
		plan.typePath = typePath;
		plan.result = cr;
		for(Map.Entry<File, String> entry : contents.entrySet()) {
			JavaAnalyzer.Result fr = entry.getKey().equals(cursor) ? cr : analyzer.analyze(entry.getKey(), entry.getValue());
			if(fr == null) {
				continue;
			}
			new TreePathScanner<Void, Void>() {
				public Void visitClass(ClassTree node, Void p) {
					Element e = ClassMembers.element(fr, getCurrentPath());
					if(e instanceof TypeElement && node.getKind() == Tree.Kind.CLASS
						&& !((TypeElement)e).getQualifiedName().contentEquals(qualified)) {
						javax.lang.model.type.TypeMirror sup = ((TypeElement)e).getSuperclass();
						if(sup != null && sup.getKind() == javax.lang.model.type.TypeKind.DECLARED
							&& qualified.equals(((javax.lang.model.type.DeclaredType)sup).asElement() instanceof TypeElement
								? ((TypeElement)((javax.lang.model.type.DeclaredType)sup).asElement()).getQualifiedName().toString() : "")) {
							Plan.Sub sub = new Plan.Sub();
							sub.file = entry.getKey();
							sub.qualified = ((TypeElement)e).getQualifiedName().toString();
							sub.name = node.getSimpleName().toString();
							plan.subs.add(sub);
							plan.subclassNames.add(sub.name);
						}
					}
					return super.visitClass(node, p);
				}
			}.scan(new TreePath(fr.unit), null);
		}
		if(plan.subs.isEmpty()) {
			plan.error = "No subclass of " + plan.className + " is declared in the project to push members down to.";
			return plan;
		}
		for(MemberMoves.Choice choice : MemberMoves.choices(cr, typePath)) {
			if(choice.field && choice.element != null && choice.element.getModifiers().contains(Modifier.STATIC)) {
				continue;
			}
			plan.choices.add(choice);
		}
		plan.caretChoice = MemberMoves.choiceAt(cr, plan.choices, offset);
		if(plan.choices.isEmpty()) {
			plan.error = plan.className + " has no field or method to push down.";
		}
		return plan;
	}

	// Push Down across files: the members leave the class and land in every direct subclass,
	// each in its own file (several in the cursor's file share its edits).
	public static MultiChanges pushAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int offset, List<String> pickedLabels) {
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		Plan plan = planAll(analyzer, contents, cursor, offset);
		if(plan.error != null) {
			return MultiChanges.refused(plan.error);
		}
		JavaAnalyzer.Result cr = plan.result;
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		Set<Element> pickedElements = new HashSet<Element>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(pickedLabels != null && pickedLabels.contains(choice.label)) {
				picked.add(choice);
				pickedElements.add(choice.element);
			}
		}
		if(picked.isEmpty()) {
			return MultiChanges.refused("Select at least one member to push down.");
		}
		Map<File, JavaAnalyzer.Result> analyzed = new HashMap<File, JavaAnalyzer.Result>();
		analyzed.put(cursor, cr);
		Function<File, JavaAnalyzer.Result> resultOf = f -> {
			JavaAnalyzer.Result r = analyzed.get(f);
			if(r == null) {
				r = analyzer.analyze(f, contents.get(f));
				analyzed.put(f, r);
			}
			return r;
		};
		Element owner = ClassMembers.element(cr, plan.typePath);
		for(MemberMoves.Choice choice : picked) {
			if(!choice.field && MemberMoves.isAbstract(choice.element)) {
				for(Plan.Sub sub : plan.subs) {
					JavaAnalyzer.Result sr = resultOf.apply(sub.file);
					TreePath subPath = sr == null ? null : ClassMembers.typePathByName(sr, sub.qualified);
					Element subElement = subPath == null ? null : ClassMembers.element(sr, subPath);
					if(subElement != null && !subElement.getModifiers().contains(Modifier.ABSTRACT)) {
						return MultiChanges.refused(choice.label + " is abstract, and " + sub.name + " is not abstract; push down a concrete method, or make the subclass abstract first.");
					}
				}
			}
		}
		for(Plan.Sub sub : plan.subs) {
			JavaAnalyzer.Result sr = resultOf.apply(sub.file);
			TreePath subPath = sr == null ? null : ClassMembers.typePathByName(sr, sub.qualified);
			if(subPath == null) {
				return MultiChanges.refused("Could not find " + sub.name + " in " + sub.file.getName() + ".");
			}
			Set<String> keys = new HashSet<String>();
			for(MemberMoves.Choice choice : MemberMoves.choices(sr, subPath)) {
				keys.add(MemberMoves.keyOf(sr, choice));
			}
			for(MemberMoves.Choice choice : picked) {
				if(keys.contains(MemberMoves.keyOf(cr, choice))) {
					return MultiChanges.refused(sub.name + " already has " + choice.label + ".");
				}
			}
			// a subclass in another package cannot use the base's package-private members a pushed member refers to
			if(!ImportEditor.packageOf(sr.text).equals(ImportEditor.packageOf(cr.text))) {
				for(MemberMoves.Choice choice : picked) {
					for(MemberMoves.Ref ref : MemberMoves.referencesTo(cr, new TreePath(plan.typePath, choice.member), owner, new HashSet<Element>())) {
						Set<Modifier> mods = ref.element.getModifiers();
						if(!mods.contains(Modifier.PUBLIC) && !mods.contains(Modifier.PROTECTED) && !mods.contains(Modifier.PRIVATE)) {
							return MultiChanges.refused(choice.label + " uses " + ref.element.getSimpleName() + ", which a subclass in another package cannot see; make it protected first.");
						}
					}
				}
			}
		}
		for(Tree member : ClassMembers.sourceMembers(cr, (ClassTree)plan.typePath.getLeaf())) {
			if(pickedElements.contains(ClassMembers.element(cr, new TreePath(plan.typePath, member)))) {
				continue;
			}
			for(MemberMoves.Ref ref : MemberMoves.referencesTo(cr, new TreePath(plan.typePath, member), owner, new HashSet<Element>())) {
				if(pickedElements.contains(ref.element)) {
					return MultiChanges.refused(plan.className + " still uses " + ref.element.getSimpleName() + ", which push down would remove; leave that member where it is.");
				}
			}
		}
		Map<File, List<Edits.Edit>> byFile = new LinkedHashMap<File, List<Edits.Edit>>();
		for(MemberMoves.Choice choice : picked) {
			addEdit(byFile, cursor, MemberMoves.removal(cr, choice.member));
		}
		String firstSlice = null;
		String firstName = null;
		for(Plan.Sub sub : plan.subs) {
			JavaAnalyzer.Result sr = resultOf.apply(sub.file);
			TreePath subPath = ClassMembers.typePathByName(sr, sub.qualified);
			String indent = ClassMembers.memberIndent(sr, subPath);
			List<String> slices = new ArrayList<String>();
			for(MemberMoves.Choice choice : picked) {
				slices.add(MemberMoves.slice(cr, choice.member, indent));
			}
			addEdit(byFile, sub.file, MemberMoves.appendEdit(sr, subPath, slices));
			if(firstSlice == null) {
				firstSlice = ClassMembers.withEndings(contents.get(sub.file), slices.get(0));
				firstName = picked.get(0).element.getSimpleName().toString();
			}
		}
		MultiChanges out = new MultiChanges();
		for(Map.Entry<File, List<Edits.Edit>> entry : byFile.entrySet()) {
			out.texts.put(entry.getKey(), Edits.apply(contents.get(entry.getKey()), entry.getValue()));
		}
		out.focusFile = plan.subs.get(0).file;
		String focusText = out.texts.get(out.focusFile);
		int at = focusText == null ? -1 : focusText.indexOf(firstSlice);
		out.selectStart = at < 0 ? 0 : at + Math.max(0, firstSlice.indexOf(firstName));
		out.selectLength = firstName.length();
		return out;
	}

	static void addEdit(Map<File, List<Edits.Edit>> byFile, File file, Edits.Edit edit) {
		List<Edits.Edit> edits = byFile.get(file);
		if(edits == null) {
			edits = new ArrayList<Edits.Edit>();
			byFile.put(file, edits);
		}
		edits.add(edit);
	}
}
