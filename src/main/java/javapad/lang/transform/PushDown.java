package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;

// Refactor > Push Down: copies members of a class into each of its direct subclasses declared in this
// file, and removes them from the class. Refused when the class's own remaining code still uses a pushed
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
}
