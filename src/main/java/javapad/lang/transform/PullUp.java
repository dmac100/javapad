package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;

// Refactor > Pull Up: moves members of a class to its superclass, in this file or in the superclass's
// own file in the project. A private member pulled up becomes protected; a member that uses other members
// of its class without an explicit receiver is refused, since it would stop meaning the same thing.
public class PullUp {
	public static class Plan {
		public String error;
		public String className;
		public String superName;
		public String superQualified;
		// the superclass is declared in another file of the project (pullAll moves the members there)
		public boolean external;
		public final List<MemberMoves.Choice> choices = new ArrayList<MemberMoves.Choice>();
		public int caretChoice = -1;
		TreePath typePath;
		TreePath superPath;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		String kindError = MemberMoves.classKindError(type, "Pull Up");
		if(kindError != null) {
			plan.error = kindError;
			return plan;
		}
		Element found = ClassMembers.element(r, typePath);
		if(!(found instanceof TypeElement) || type.getSimpleName().length() == 0) {
			plan.error = "Pull Up works on members of a named class.";
			return plan;
		}
		TypeElement element = (TypeElement)found;
		plan.className = type.getSimpleName().toString();
		if(MemberMoves.noSuperclass(element)) {
			plan.error = plan.className + " has no superclass to pull members up to.";
			return plan;
		}
		javax.lang.model.type.TypeMirror sup = element.getSuperclass();
		if(sup.getKind() != TypeKind.DECLARED) {
			plan.error = plan.className + " has no superclass to pull members up to.";
			return plan;
		}
		TypeElement superElement = (TypeElement)((DeclaredType)sup).asElement();
		plan.superName = superElement.getSimpleName().toString();
		plan.superQualified = superElement.getQualifiedName().toString();
		TreePath superPath = null;
		try {
			superPath = r.trees.getPath(superElement);
		} catch(Exception e) {
			superPath = null;
		}
		if(superPath == null) {
			plan.error = "The superclass " + plan.superName + " is not declared in a source file of the project; Pull Up moves members to a superclass declared in the project.";
			return plan;
		}
		if(((ClassTree)superPath.getLeaf()).getKind() != Tree.Kind.CLASS) {
			plan.error = "The superclass " + plan.superName + " is not a class.";
			return plan;
		}
		plan.external = superPath.getCompilationUnit() != r.unit;
		plan.typePath = typePath;
		plan.superPath = superPath;
		plan.choices.addAll(MemberMoves.choices(r, typePath));
		plan.caretChoice = MemberMoves.choiceAt(r, plan.choices, offset);
		if(plan.choices.isEmpty()) {
			plan.error = plan.className + " has no field or method to pull up.";
		}
		return plan;
	}

	public static SourceChange pull(JavaAnalyzer.Result r, int offset, List<String> pickedLabels) {
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		if(plan.external) {
			return SourceChange.refused("The superclass " + plan.superName + " is declared in another file; Pull Up from the menu moves the members in both files.");
		}
		if(pickedLabels == null || pickedLabels.isEmpty()) {
			return SourceChange.refused("Select at least one member to pull up.");
		}
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(pickedLabels.contains(choice.label)) {
				picked.add(choice);
			}
		}
		if(picked.isEmpty()) {
			return SourceChange.refused("Select at least one member to pull up.");
		}
		ClassTree superTree = (ClassTree)plan.superPath.getLeaf();
		Set<String> superKeys = new HashSet<String>();
		for(MemberMoves.Choice choice : MemberMoves.choices(r, plan.superPath)) {
			superKeys.add(MemberMoves.keyOf(r, choice));
		}
		Element superElement = ClassMembers.element(r, plan.superPath);
		boolean superAbstract = superElement != null && superElement.getModifiers().contains(javax.lang.model.element.Modifier.ABSTRACT);
		Set<Element> pickedElements = new HashSet<Element>();
		for(MemberMoves.Choice choice : picked) {
			pickedElements.add(choice.element);
			if(superKeys.contains(MemberMoves.keyOf(r, choice))) {
				return SourceChange.refused(plan.superName + " already has " + choice.label + ".");
			}
			if(!choice.field && MemberMoves.isAbstract(choice.element) && !superAbstract) {
				return SourceChange.refused(choice.label + " is abstract, and " + plan.superName + " is not abstract; make the superclass abstract first.");
			}
		}
		Element owner = ClassMembers.element(r, plan.typePath);
		for(MemberMoves.Choice choice : picked) {
			for(MemberMoves.Ref ref : MemberMoves.referencesTo(r, new TreePath(plan.typePath, choice.member), owner, pickedElements)) {
				if(ref.bareOrThis) {
					return SourceChange.refused(choice.label + " uses " + ref.element.getSimpleName() + ", which stays in " + plan.className + "; pull that up too, or leave " + choice.label + " in place.");
				}
			}
		}
		String superIndent = ClassMembers.memberIndent(r, plan.superPath);
		List<String> slices = new ArrayList<String>();
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(MemberMoves.Choice choice : picked) {
			String slice = MemberMoves.slice(r, choice.member, superIndent);
			if(MemberMoves.isPrivate(choice.element)) {
				slice = MemberMoves.widenPrivate(slice, choice.element.getSimpleName().toString());
			}
			slices.add(slice);
			edits.add(MemberMoves.removal(r, choice.member));
		}
		edits.add(MemberMoves.appendEdit(r, plan.superPath, slices));
		String result = Edits.apply(r.text, edits);
		String first = ClassMembers.withEndings(r.text, slices.get(0));
		int at = result.indexOf(first);
		String selectName = picked.get(0).element.getSimpleName().toString();
		int select = at < 0 ? 0 : at + Math.max(0, first.indexOf(selectName));
		return SourceChange.of(result, select, selectName.length());
	}

	// Pull Up across files (or within this one): the members leave the cursor's class and land in the
	// superclass, in its own file when it has one.
	public static MultiChanges pullAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int offset, List<String> pickedLabels) {
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		if(cr == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		Plan plan = plan(cr, offset);
		if(plan.error != null) {
			return MultiChanges.refused(plan.error);
		}
		if(!plan.external) {
			SourceChange single = pull(cr, offset, pickedLabels);
			if(single.error != null) {
				return MultiChanges.refused(single.error);
			}
			MultiChanges out = new MultiChanges();
			out.focusFile = cursor;
			out.selectStart = single.selectStart;
			out.selectLength = single.selectLength;
			out.texts.put(cursor, single.text);
			return out;
		}
		if(pickedLabels == null || pickedLabels.isEmpty()) {
			return MultiChanges.refused("Select at least one member to pull up.");
		}
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(pickedLabels.contains(choice.label)) {
				picked.add(choice);
			}
		}
		if(picked.isEmpty()) {
			return MultiChanges.refused("Select at least one member to pull up.");
		}
		File superFile = ClassMembers.findIn(contents, new File(plan.superPath.getCompilationUnit().getSourceFile().toUri()));
		if(superFile == null) {
			return MultiChanges.refused("The superclass " + plan.superName + " is declared outside the files given.");
		}
		JavaAnalyzer.Result sr = analyzer.analyze(superFile, contents.get(superFile));
		if(sr == null) {
			return MultiChanges.refused("The superclass file could not be analyzed.");
		}
		TreePath superTypePath = ClassMembers.typePathByName(sr, plan.superQualified);
		if(superTypePath == null) {
			return MultiChanges.refused("The superclass " + plan.superName + " could not be found in " + superFile.getName() + ".");
		}
		Set<String> superKeys = new HashSet<String>();
		for(MemberMoves.Choice choice : MemberMoves.choices(sr, superTypePath)) {
			superKeys.add(MemberMoves.keyOf(sr, choice));
		}
		Element superElement = ClassMembers.element(sr, superTypePath);
		boolean superAbstract = superElement != null && superElement.getModifiers().contains(javax.lang.model.element.Modifier.ABSTRACT);
		Set<Element> pickedElements = new HashSet<Element>();
		for(MemberMoves.Choice choice : picked) {
			pickedElements.add(choice.element);
			if(superKeys.contains(MemberMoves.keyOf(cr, choice))) {
				return MultiChanges.refused(plan.superName + " already has " + choice.label + ".");
			}
			if(!choice.field && MemberMoves.isAbstract(choice.element) && !superAbstract) {
				return MultiChanges.refused(choice.label + " is abstract, and " + plan.superName + " is not abstract; make the superclass abstract first.");
			}
		}
		Element owner = ClassMembers.element(cr, plan.typePath);
		for(MemberMoves.Choice choice : picked) {
			for(MemberMoves.Ref ref : MemberMoves.referencesTo(cr, new TreePath(plan.typePath, choice.member), owner, pickedElements)) {
				if(ref.bareOrThis) {
					return MultiChanges.refused(choice.label + " uses " + ref.element.getSimpleName() + ", which stays in " + plan.className + "; pull that up too, or leave " + choice.label + " in place.");
				}
			}
		}
		String superIndent = ClassMembers.memberIndent(sr, superTypePath);
		List<String> slices = new ArrayList<String>();
		List<Edits.Edit> cursorEdits = new ArrayList<Edits.Edit>();
		for(MemberMoves.Choice choice : picked) {
			String slice = MemberMoves.slice(cr, choice.member, superIndent);
			if(MemberMoves.isPrivate(choice.element)) {
				slice = MemberMoves.widenPrivate(slice, choice.element.getSimpleName().toString());
			}
			slices.add(slice);
			cursorEdits.add(MemberMoves.removal(cr, choice.member));
		}
		List<Edits.Edit> superEdits = new ArrayList<Edits.Edit>();
		superEdits.add(MemberMoves.appendEdit(sr, superTypePath, slices));
		MultiChanges out = new MultiChanges();
		out.focusFile = superFile;
		out.texts.put(cursor, Edits.apply(cursorText, cursorEdits));
		String superText = Edits.apply(contents.get(superFile), superEdits);
		out.texts.put(superFile, superText);
		String first = ClassMembers.withEndings(contents.get(superFile), slices.get(0));
		int at = superText.indexOf(first);
		String selectName = picked.get(0).element.getSimpleName().toString();
		out.selectStart = at < 0 ? 0 : at + Math.max(0, first.indexOf(selectName));
		out.selectLength = selectName.length();
		return out;
	}
}
