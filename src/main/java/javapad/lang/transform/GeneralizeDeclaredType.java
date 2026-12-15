package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

// Refactor > Generalize Declared Type: replaces a field's, parameter's or local's declared type with one
// of its supertypes, choosing only supertypes under which every use of the variable still compiles
// (a use that calls a method or field only the old type has rules that supertype out).
public class GeneralizeDeclaredType {
	public static class Plan {
		public String error;
		public String variableName;
		public final List<String> labels = new ArrayList<String>();
		final List<TypeMirror> candidates = new ArrayList<TypeMirror>();
		TreePath varPath;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath varPath = declarationAt(r, offset);
		if(varPath == null) {
			plan.error = "Put the cursor on a field, parameter or local variable declaration.";
			return plan;
		}
		plan.varPath = varPath;
		Element found = ClassMembers.element(r, varPath);
		if(!(found instanceof VariableElement)) {
			plan.error = "Put the cursor on a field, parameter or local variable declaration.";
			return plan;
		}
		VariableElement variable = (VariableElement)found;
		plan.variableName = variable.getSimpleName().toString();
		TypeMirror type = variable.asType();
		if(type.getKind() == TypeKind.ARRAY) {
			plan.error = "Array types are not generalized here; put the cursor on the component type's declaration instead.";
			return plan;
		}
		if(!(type instanceof DeclaredType)) {
			plan.error = "Only a reference type can be generalized to a supertype.";
			return plan;
		}
		List<TypeMirror> supertypes = supertypes(r, (DeclaredType)type);
		for(TypeMirror supertype : supertypes) {
			if(usable(r, variable, (DeclaredType)supertype)) {
				plan.candidates.add(supertype);
				plan.labels.add(((TypeElement)((DeclaredType)supertype).asElement()).getQualifiedName().toString());
			}
		}
		if(plan.labels.isEmpty()) {
			if(supertypes.isEmpty()) {
				plan.error = "The type of '" + plan.variableName + "' has no supertype to generalize to.";
			} else {
				plan.error = "Every supertype of the type of '" + plan.variableName + "' would break one of its uses.";
			}
		}
		return plan;
	}

	public static SourceChange generalize(JavaAnalyzer.Result r, int offset, String pickedLabel) {
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		TypeMirror chosen = null;
		for(int i = 0; i < plan.labels.size(); i++) {
			if(plan.labels.get(i).equals(pickedLabel)) {
				chosen = plan.candidates.get(i);
			}
		}
		if(chosen == null) {
			return SourceChange.refused("Pick one of the supertypes listed.");
		}
		VariableTree variable = (VariableTree)plan.varPath.getLeaf();
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, plan.varPath));
		String typeText = types.render(chosen);
		int typeStart = ClassMembers.startOf(r, variable.getType());
		int typeEnd = ClassMembers.endOf(r, variable.getType());
		int delta = types.importDelta(r.text, typeStart);
		String result = r.text.substring(0, typeStart) + typeText + r.text.substring(typeEnd);
		result = types.applyImports(result);
		// after the replacement the imports are applied to the shorter text; typeStart only shifts by imports before it
		int select = typeStart + delta;
		if(select < 0 || select > result.length()) {
			select = Math.max(0, Math.min(result.length(), typeStart));
		}
		return SourceChange.of(result, select, typeText.length());
	}

	// The variable declaration under the offset (header only: before any initializer).
	static TreePath declarationAt(JavaAnalyzer.Result r, int offset) {
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof VariableTree) {
				VariableTree variable = (VariableTree)p.getLeaf();
				if(variable.getType() == null) {
					return null;
				}
				int limit = variable.getInitializer() == null ? ClassMembers.endOf(r, variable) : ClassMembers.startOf(r, variable.getInitializer());
				if(ClassMembers.startOf(r, variable) <= offset && offset <= limit) {
					return p;
				}
				return null;
			}
		}
		return null;
	}

	// Every supertype (nearest first), keeping the type arguments as bound at the declaration.
	static List<TypeMirror> supertypes(JavaAnalyzer.Result r, DeclaredType type) {
		List<TypeMirror> out = new ArrayList<TypeMirror>();
		Set<String> seen = new HashSet<String>();
		Deque<TypeMirror> queue = new ArrayDeque<TypeMirror>();
		queue.add(type);
		seen.add(((TypeElement)type.asElement()).getQualifiedName().toString());
		while(!queue.isEmpty()) {
			TypeMirror current = queue.poll();
			for(TypeMirror sup : r.types.directSupertypes(current)) {
				if(sup.getKind() != TypeKind.DECLARED) {
					continue;
				}
				TypeElement supElement = (TypeElement)((DeclaredType)sup).asElement();
				String q = supElement.getQualifiedName().toString();
				if(seen.add(q)) {
					out.add(sup);
					queue.add(sup);
				}
			}
		}
		return out;
	}

	// Whether every use of the variable still compiles when its type becomes the supertype: each member
	// accessed through the variable must still be a member of the supertype.
	static boolean usable(JavaAnalyzer.Result r, VariableElement variable, DeclaredType supertype) {
		List<Element> accessed = new ArrayList<Element>();
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					if(!variable.equals(r.trees.getElement(getCurrentPath()))) {
						return super.visitIdentifier(node, p);
					}
				} catch(Exception ex) {
					return super.visitIdentifier(node, p);
				}
				TreePath parent = getCurrentPath().getParentPath();
				if(parent != null && parent.getLeaf() instanceof MemberSelectTree && ((MemberSelectTree)parent.getLeaf()).getExpression() == node) {
					try {
						Element member = r.trees.getElement(parent);
						if(member != null) {
							accessed.add(member);
						}
					} catch(Exception ex) {
						// unresolved member: not a use we can judge, and the file does not compile anyway
					}
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		TypeElement supElement = (TypeElement)supertype.asElement();
		for(Element member : accessed) {
			if(!accessibleThrough(r, supElement, member)) {
				return false;
			}
		}
		return true;
	}

	// Whether the supertype has (or inherits) a member matching the accessed one.
	static boolean accessibleThrough(JavaAnalyzer.Result r, TypeElement supertype, Element accessed) {
		for(Element member : r.elements.getAllMembers(supertype)) {
			if(!member.getSimpleName().equals(accessed.getSimpleName())) {
				continue;
			}
			if(accessed.getKind() == javax.lang.model.element.ElementKind.FIELD) {
				if(member.getKind() == javax.lang.model.element.ElementKind.FIELD) {
					return true;
				}
			} else if(member.getKind() == javax.lang.model.element.ElementKind.METHOD
				&& accessed instanceof javax.lang.model.element.ExecutableElement && member instanceof javax.lang.model.element.ExecutableElement
				&& ClassMembers.signature((javax.lang.model.element.ExecutableElement)member, r)
					.equals(ClassMembers.signature((javax.lang.model.element.ExecutableElement)accessed, r))) {
				return true;
			}
		}
		return false;
	}
}
