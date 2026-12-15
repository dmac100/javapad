package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;

// Refactor > Extract Superclass: creates a new superclass (in this file, beside the siblings) holding the
// chosen members of the type at the cursor, and makes the chosen sibling types extend it. The siblings
// must not already extend a class. Members are taken from the type at the cursor; a member that uses
// other members of that type without an explicit receiver must move with them or stay behind.
public class ExtractSuperclass {
	public static class Plan {
		public String error;
		public final List<String> siblings = new ArrayList<String>();
		public String caretType;
		TreePath typePath;
		TreePath scopePath; // the enclosing class path, or null for the compilation unit
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		if(type.getKind() != Tree.Kind.CLASS || type.getSimpleName().length() == 0) {
			plan.error = "Extract Superclass works on named classes here, not a " + Generation.kindName(type.getKind()) + ".";
			return plan;
		}
		Element found = ClassMembers.element(r, typePath);
		if(!(found instanceof TypeElement)) {
			plan.error = "Put the cursor inside a class first.";
			return plan;
		}
		if(!MemberMoves.noSuperclass((TypeElement)found)) {
			plan.error = type.getSimpleName() + " already extends " + ((TypeElement)((javax.lang.model.type.DeclaredType)((TypeElement)found).getSuperclass()).asElement()).getSimpleName() + "; extraction here is for types without a superclass.";
			return plan;
		}
		plan.typePath = typePath;
		plan.caretType = type.getSimpleName().toString();
		Tree parent = typePath.getParentPath() == null ? null : typePath.getParentPath().getLeaf();
		if(parent instanceof ClassTree) {
			plan.scopePath = typePath.getParentPath();
			for(Tree member : ClassMembers.sourceMembers(r, (ClassTree)parent)) {
				if(member instanceof ClassTree && ((ClassTree)member).getKind() == Tree.Kind.CLASS) {
					addSibling(r, plan, new TreePath(plan.scopePath, member));
				}
			}
		} else if(parent instanceof com.sun.source.tree.CompilationUnitTree) {
			for(Tree decl : r.unit.getTypeDecls()) {
				if(decl instanceof ClassTree && ((ClassTree)decl).getKind() == Tree.Kind.CLASS) {
					addSibling(r, plan, new TreePath(new TreePath(r.unit), decl));
				}
			}
		} else {
			plan.error = "Extract Superclass works on top-level and member types here, not a local class.";
			return plan;
		}
		if(plan.siblings.size() < 2) {
			plan.error = "At least two sibling classes are needed to extract a superclass from.";
		}
		return plan;
	}

	static void addSibling(JavaAnalyzer.Result r, Plan plan, TreePath path) {
		Element e = ClassMembers.element(r, path);
		if(e instanceof TypeElement && MemberMoves.noSuperclass((TypeElement)e)) {
			plan.siblings.add(((ClassTree)path.getLeaf()).getSimpleName().toString());
		}
	}

	static List<TreePath> siblingPaths(JavaAnalyzer.Result r, Plan plan, List<String> names) {
		List<TreePath> out = new ArrayList<TreePath>();
		List<Tree> decls = new ArrayList<Tree>();
		TreePath scope = plan.scopePath;
		if(scope != null) {
			for(Tree member : ClassMembers.sourceMembers(r, (ClassTree)scope.getLeaf())) {
				if(member instanceof ClassTree) {
					decls.add(member);
				}
			}
			for(Tree decl : decls) {
				if(names.contains(((ClassTree)decl).getSimpleName().toString())) {
					out.add(new TreePath(scope, decl));
				}
			}
		} else {
			for(Tree decl : r.unit.getTypeDecls()) {
				if(decl instanceof ClassTree && names.contains(((ClassTree)decl).getSimpleName().toString())) {
					out.add(new TreePath(new TreePath(r.unit), decl));
				}
			}
		}
		return out;
	}

	// The members of the type at the cursor that can move, as choices; error when none can or the pick is wrong.
	public static class MemberPlan {
		public String error;
		public final List<MemberMoves.Choice> choices = new ArrayList<MemberMoves.Choice>();
		public String suggestion = "Superclass";
	}

	public static MemberPlan planMembers(JavaAnalyzer.Result r, int offset, List<String> siblingNames) {
		MemberPlan members = new MemberPlan();
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			members.error = plan.error;
			return members;
		}
		if(siblingNames == null || !siblingNames.contains(plan.caretType)) {
			members.error = "Pick the type at the cursor among the siblings.";
			return members;
		}
		for(MemberMoves.Choice choice : MemberMoves.choices(r, plan.typePath)) {
			members.choices.add(choice);
		}
		if(members.choices.isEmpty()) {
			members.error = plan.caretType + " has no field or method to move to a superclass.";
			return members;
		}
		String common = commonPrefix(siblingNames);
		members.suggestion = common.isEmpty() ? plan.caretType + "Super" : common + "Super";
		if(!SourceVersion.isIdentifier(members.suggestion)) {
			members.suggestion = "Superclass";
		}
		return members;
	}

	static String commonPrefix(List<String> names) {
		if(names.isEmpty()) {
			return "";
		}
		String prefix = names.get(0);
		for(String name : names) {
			int i = 0;
			while(i < prefix.length() && i < name.length() && prefix.charAt(i) == name.charAt(i)) {
				i++;
			}
			prefix = prefix.substring(0, i);
		}
		while(!prefix.isEmpty() && !Character.isLetter(prefix.charAt(prefix.length() - 1))) {
			prefix = prefix.substring(0, prefix.length() - 1);
		}
		return prefix.length() == names.get(0).length() ? "" : prefix;
	}

	public static SourceChange extract(JavaAnalyzer.Result r, int offset, List<String> siblingNames, List<String> memberLabels, String superName) {
		if(superName == null || !SourceVersion.isIdentifier(superName) || SourceVersion.isKeyword(superName)) {
			return SourceChange.refused("'" + superName + "' is not a valid class name.");
		}
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		if(siblingNames == null || siblingNames.size() < 2 || !siblingNames.contains(plan.caretType)) {
			return SourceChange.refused("Pick at least two sibling types, including the one at the cursor.");
		}
		for(String sibling : plan.siblings) {
			if(siblingNames.contains(sibling) && sibling.equals(superName)) {
				return SourceChange.refused("There is already a type called " + superName + " beside them.");
			}
		}
		if(memberLabels == null || memberLabels.isEmpty()) {
			return SourceChange.refused("Select at least one member to move to the superclass.");
		}
		List<MemberMoves.Choice> picked = new ArrayList<MemberMoves.Choice>();
		Set<Element> pickedElements = new HashSet<Element>();
		for(MemberMoves.Choice choice : MemberMoves.choices(r, plan.typePath)) {
			if(memberLabels.contains(choice.label)) {
				picked.add(choice);
				pickedElements.add(choice.element);
			}
		}
		if(picked.isEmpty()) {
			return SourceChange.refused("Select at least one member to move to the superclass.");
		}
		Element owner = ClassMembers.element(r, plan.typePath);
		for(MemberMoves.Choice choice : picked) {
			if(owner instanceof TypeElement && usesTypeParameters(r, choice, (TypeElement)owner)) {
				return SourceChange.refused(choice.label + " uses a type parameter of " + plan.caretType + ", which the new superclass cannot see.");
			}
			for(MemberMoves.Ref ref : MemberMoves.referencesTo(r, new TreePath(plan.typePath, choice.member), owner, pickedElements)) {
				if(ref.bareOrThis) {
					return SourceChange.refused(choice.label + " uses " + ref.element.getSimpleName() + ", which stays in " + plan.caretType + "; move that with it, or leave " + choice.label + " behind.");
				}
			}
		}
		boolean anyAbstract = false;
		for(MemberMoves.Choice choice : picked) {
			if(MemberMoves.isAbstract(choice.element)) {
				anyAbstract = true;
			}
		}
		String scopeIndent = plan.scopePath == null ? "" : ClassMembers.memberIndent(r, plan.scopePath);
		String memberIndent = scopeIndent + "\t";
		List<String> slices = new ArrayList<String>();
		for(MemberMoves.Choice choice : picked) {
			String slice = MemberMoves.slice(r, choice.member, memberIndent);
			if(MemberMoves.isPrivate(choice.element)) {
				slice = MemberMoves.widenPrivate(slice, choice.element.getSimpleName().toString());
			}
			slices.add(slice);
		}
		StringBuilder decl = new StringBuilder();
		decl.append(scopeIndent).append(anyAbstract ? "abstract " : "").append("class ").append(superName).append(" {\n");
		for(int i = 0; i < slices.size(); i++) {
			if(i > 0) {
				decl.append("\n\n");
			}
			decl.append(slices.get(i));
		}
		decl.append("\n").append(scopeIndent).append('}');
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(MemberMoves.Choice choice : picked) {
			edits.add(MemberMoves.removal(r, choice.member));
		}
		for(TreePath sibling : siblingPaths(r, plan, siblingNames)) {
			ClassTree siblingTree = (ClassTree)sibling.getLeaf();
			if(siblingTree.getExtendsClause() != null) {
				// an explicit "extends Object" is replaced, not doubled
				edits.add(new Edits.Edit(ClassMembers.startOf(r, siblingTree.getExtendsClause()), ClassMembers.endOf(r, siblingTree.getExtendsClause()), superName));
			} else {
				int at = MemberMoves.afterTypeName(r, siblingTree);
				edits.add(new Edits.Edit(at, at, " extends " + superName));
			}
		}
		String typeText = decl.toString();
		edits.add(plan.scopePath == null ? MemberMoves.appendTypeEdit(r, typeText) : MemberMoves.appendEdit(r, plan.scopePath, java.util.Arrays.asList(typeText)));
		String result = Edits.apply(r.text, edits);
		int at = result.indexOf(ClassMembers.withEndings(r.text, typeText));
		int select = at < 0 ? 0 : at + typeText.indexOf(superName);
		return SourceChange.of(result, select, superName.length());
	}

	static boolean usesTypeParameters(JavaAnalyzer.Result r, MemberMoves.Choice choice, TypeElement owner) {
		if(choice == null || choice.element == null) {
			return false;
		}
		List<javax.lang.model.type.TypeMirror> types = new ArrayList<javax.lang.model.type.TypeMirror>();
		if(choice.element instanceof javax.lang.model.element.VariableElement) {
			types.add(((javax.lang.model.element.VariableElement)choice.element).asType());
		} else if(choice.element instanceof javax.lang.model.element.ExecutableElement) {
			javax.lang.model.element.ExecutableElement method = (javax.lang.model.element.ExecutableElement)choice.element;
			types.add(method.getReturnType());
			for(javax.lang.model.element.VariableElement param : method.getParameters()) {
				types.add(param.asType());
			}
		}
		for(javax.lang.model.type.TypeMirror type : types) {
			if(mentions(type, owner)) {
				return true;
			}
		}
		return false;
	}

	static boolean mentions(javax.lang.model.type.TypeMirror type, TypeElement owner) {
		if(type instanceof javax.lang.model.type.TypeVariable) {
			return owner.equals(((javax.lang.model.type.TypeVariable)type).asElement().getEnclosingElement())
				&& ((javax.lang.model.type.TypeVariable)type).asElement().getEnclosingElement() instanceof TypeElement;
		}
		if(type instanceof javax.lang.model.type.DeclaredType) {
			for(javax.lang.model.type.TypeMirror arg : ((javax.lang.model.type.DeclaredType)type).getTypeArguments()) {
				if(mentions(arg, owner)) {
					return true;
				}
			}
		}
		if(type.getKind() == javax.lang.model.type.TypeKind.ARRAY) {
			return mentions(((javax.lang.model.type.ArrayType)type).getComponentType(), owner);
		}
		if(type instanceof javax.lang.model.type.WildcardType) {
			javax.lang.model.type.WildcardType w = (javax.lang.model.type.WildcardType)type;
			return (w.getExtendsBound() != null && mentions(w.getExtendsBound(), owner)) || (w.getSuperBound() != null && mentions(w.getSuperBound(), owner));
		}
		return false;
	}
}
