package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;

// Refactor > Convert Anonymous Class to Nested: turns "new Foo(...) { ... }" into a static nested class
// of the enclosing type holding the same members, called as "new Name(...)". Refused where the anonymous
// class captures enclosing variables or uses the enclosing instance, which a static nested class cannot do.
public class ConvertAnonymousClass {
	public static class Plan {
		public String error;
		public String suggestion;
		TreePath newClassPath;
		TreePath enclosingPath;
	}

	public static Plan plan(JavaAnalyzer.Result r, int offset) {
		Plan plan = new Plan();
		TreePath newClassPath = null;
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof NewClassTree && ((NewClassTree)p.getLeaf()).getClassBody() != null) {
				newClassPath = p;
				break;
			}
		}
		if(newClassPath == null) {
			plan.error = "Put the cursor inside an anonymous class, such as new Runnable() { ... }.";
			return plan;
		}
		NewClassTree creation = (NewClassTree)newClassPath.getLeaf();
		if(creation.getEnclosingExpression() != null) {
			plan.error = "A qualified anonymous class (outer.new Inner() { ... }) cannot become a static nested class here.";
			return plan;
		}
		TreePath enclosingPath = null;
		for(TreePath p = newClassPath.getParentPath(); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree && ((ClassTree)p.getLeaf()).getSimpleName().length() > 0) {
				enclosingPath = p;
				break;
			}
		}
		if(enclosingPath == null) {
			plan.error = "The anonymous class is not inside a named type.";
			return plan;
		}
		Element superFound = null;
		try {
			superFound = r.trees.getElement(new TreePath(newClassPath, creation.getIdentifier()));
		} catch(Exception e) {
			superFound = null;
		}
		if(!(superFound instanceof TypeElement)) {
			plan.error = "The type being created cannot be worked out.";
			return plan;
		}
		TypeElement superElement = (TypeElement)superFound;
		plan.suggestion = superElement.getSimpleName().toString() + "Impl";
		String captured = captured(r, newClassPath, enclosingPath, superElement);
		if(captured != null) {
			plan.error = captured;
			return plan;
		}
		plan.newClassPath = newClassPath;
		plan.enclosingPath = enclosingPath;
		return plan;
	}

	// Why the anonymous body cannot move into a static nested class, or null.
	static String captured(JavaAnalyzer.Result r, TreePath newClassPath, TreePath enclosingPath, TypeElement superElement) {
		ClassTree anon = (ClassTree)((NewClassTree)newClassPath.getLeaf()).getClassBody();
		int anonPathIndex = -1;
		Element enclosing = ClassMembers.element(r, enclosingPath);
		int anonStart = ClassMembers.startOf(r, anon);
		int anonEnd = ClassMembers.endOf(r, anon);
		String[] refusal = {null};
		new TreePathScanner<Void, Void>() {
			void checkElement(Element e) {
				if(e == null || refusal[0] != null) {
					return;
				}
				if(e instanceof VariableElement && (e.getKind() == ElementKind.LOCAL_VARIABLE || e.getKind() == ElementKind.PARAMETER)) {
					TreePath declared;
					try {
						declared = r.trees.getPath(e);
					} catch(Exception ex) {
						declared = null;
					}
					boolean inside = false;
					if(declared != null) {
						int at = ClassMembers.startOf(r, declared.getLeaf());
						inside = at >= anonStart && at <= anonEnd;
					}
					if(!inside) {
						refusal[0] = "The anonymous class captures the variable '" + e.getSimpleName() + "', which a static nested class cannot see.";
					}
					return;
				}
				if((e.getKind() == ElementKind.FIELD || e.getKind() == ElementKind.METHOD) && !e.getModifiers().contains(Modifier.STATIC)) {
					Element owner = e.getEnclosingElement();
					if(owner instanceof TypeElement && enclosing instanceof TypeElement
						&& r.types.isSubtype(r.types.erasure(((TypeElement)enclosing).asType()), r.types.erasure(((TypeElement)owner).asType()))
						&& !r.types.isSubtype(r.types.erasure(superElement.asType()), r.types.erasure(((TypeElement)owner).asType()))) {
						refusal[0] = "The anonymous class uses " + e.getSimpleName() + " of the enclosing instance, which a static nested class cannot see.";
					}
				}
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					checkElement(r.trees.getElement(getCurrentPath()));
				} catch(Exception ex) {
					// unresolved name
				}
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				try {
					checkElement(r.trees.getElement(getCurrentPath()));
				} catch(Exception ex) {
					// unresolved name
				}
				return super.visitMemberSelect(node, p);
			}
		}.scan(newClassPath, null);
		if(refusal[0] != null) {
			return refusal[0];
		}
		// the supertype as written must not mention the enclosing method's type parameters
		TreePath methodPath = Statements.enclosingMethod(newClassPath);
		if(methodPath != null) {
			TypeMirror superType = null;
			try {
				superType = r.trees.getTypeMirror(new TreePath(newClassPath, ((NewClassTree)newClassPath.getLeaf()).getIdentifier()));
			} catch(Exception ex) {
				superType = null;
			}
			Element methodElement = ClassMembers.element(r, methodPath);
			if(superType != null && methodElement instanceof javax.lang.model.element.ExecutableElement
				&& mentionsMethodVars(superType, (javax.lang.model.element.ExecutableElement)methodElement)) {
				return "The created type uses a type parameter of the enclosing method, which a nested class cannot see.";
			}
		}
		return null;
	}

	static boolean mentionsMethodVars(TypeMirror type, javax.lang.model.element.ExecutableElement method) {
		if(type instanceof TypeVariable) {
			return method.equals(((TypeVariable)type).asElement().getEnclosingElement());
		}
		if(type instanceof DeclaredType) {
			for(TypeMirror arg : ((DeclaredType)type).getTypeArguments()) {
				if(mentionsMethodVars(arg, method)) {
					return true;
				}
			}
		}
		if(type.getKind() == TypeKind.ARRAY) {
			return mentionsMethodVars(((ArrayType)type).getComponentType(), method);
		}
		if(type instanceof WildcardType) {
			WildcardType w = (WildcardType)type;
			return (w.getExtendsBound() != null && mentionsMethodVars(w.getExtendsBound(), method)) || (w.getSuperBound() != null && mentionsMethodVars(w.getSuperBound(), method));
		}
		return false;
	}

	public static SourceChange convert(JavaAnalyzer.Result r, int offset, String name) {
		if(name == null || !SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
			return SourceChange.refused("'" + name + "' is not a valid class name.");
		}
		Plan plan = plan(r, offset);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		ClassTree enclosing = (ClassTree)plan.enclosingPath.getLeaf();
		for(Tree member : ClassMembers.sourceMembers(r, enclosing)) {
			if(member instanceof ClassTree && ((ClassTree)member).getSimpleName().contentEquals(name)) {
				return SourceChange.refused(enclosing.getSimpleName() + " already has a nested type called " + name + ".");
			}
		}
		NewClassTree creation = (NewClassTree)plan.newClassPath.getLeaf();
		ClassTree anon = creation.getClassBody();
		String text = r.text;
		boolean implementsType;
		Element superFound = ClassMembers.element(r, new TreePath(plan.newClassPath, creation.getIdentifier()));
		implementsType = superFound instanceof TypeElement && ((TypeElement)superFound).getKind() == ElementKind.INTERFACE;
		String memberIndent = ClassMembers.memberIndent(r, plan.enclosingPath);
		String nestedIndent = memberIndent;
		String bodyIndent = memberIndent + "\t";
		List<String> slices = new ArrayList<String>();
		for(Tree member : ClassMembers.sourceMembers(r, anon)) {
			slices.add(MemberMoves.slice(r, member, bodyIndent));
		}
		String identifierText = text.substring(ClassMembers.startOf(r, creation.getIdentifier()), ClassMembers.endOf(r, creation.getIdentifier()));
		if(identifierText.endsWith("<>")) {
			identifierText = identifierText.substring(0, identifierText.length() - 2);
		}
		StringBuilder decl = new StringBuilder();
		decl.append(nestedIndent).append("static class ").append(name).append(implementsType ? " implements " : " extends ").append(identifierText).append(" {\n");
		List<String> argTexts = new ArrayList<String>();
		List<String> argNames = new ArrayList<String>();
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, plan.enclosingPath));
		for(Tree arg : creation.getArguments()) {
			argTexts.add(text.substring(ClassMembers.startOf(r, arg), ClassMembers.endOf(r, arg)));
			argNames.add("a" + argNames.size());
		}
		if(!creation.getArguments().isEmpty()) {
			StringBuilder ctor = new StringBuilder();
			ctor.append(bodyIndent).append(name).append('(');
			boolean first = true;
			int index = 0;
			for(Tree arg : creation.getArguments()) {
				if(!first) {
					ctor.append(", ");
				}
				first = false;
				TypeMirror argType = null;
				try {
					argType = r.trees.getTypeMirror(new TreePath(plan.newClassPath, arg));
				} catch(Exception ex) {
					argType = null;
				}
				ctor.append(types.render(argType)).append(' ').append(argNames.get(index));
				index++;
			}
			ctor.append(") {\n").append(bodyIndent).append("\tsuper(").append(String.join(", ", argNames)).append(");\n").append(bodyIndent).append('}');
			decl.append(ctor).append("\n\n");
		}
		for(int i = 0; i < slices.size(); i++) {
			if(i > 0) {
				decl.append("\n\n");
			}
			decl.append(slices.get(i));
		}
		if(!slices.isEmpty()) {
			decl.append("\n");
		}
		decl.append(nestedIndent).append('}');
		String nestedText = decl.toString();
		String call = "new " + name + "(" + String.join(", ", argTexts) + ")";
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		edits.add(new Edits.Edit(ClassMembers.startOf(r, creation), ClassMembers.endOf(r, creation), call));
		edits.add(MemberMoves.appendEdit(r, plan.enclosingPath, java.util.Arrays.asList(nestedText)));
		String result = types.applyImports(Edits.apply(text, edits));
		int at = result.indexOf(ClassMembers.withEndings(text, nestedText));
		int select = at < 0 ? ClassMembers.startOf(r, creation) : at + nestedText.indexOf("class " + name) + "class ".length();
		return SourceChange.of(result, select, name.length());
	}
}
