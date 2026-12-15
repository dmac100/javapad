package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;

// Add Static Import: for a call such as Math.max(a, b) adds "import static java.lang.Math.max;" and drops the
// qualifier from every such call in the file. For an unknown call such as assertEquals(a, b) it finds the classes
// that have the method.
public class StaticImporter {
	// where an unknown method name is looked for, besides the classes the file imports
	static final String[] FAMILIAR = {"org.junit.Assert", "org.junit.jupiter.api.Assertions", "org.junit.Assume", "org.junit.jupiter.api.Assumptions",
		"java.lang.Math", "java.util.Objects", "java.util.Arrays", "java.util.Collections", "java.util.List", "java.util.Set", "java.util.Map",
		"java.util.stream.Collectors", "java.util.stream.Stream", "java.util.stream.IntStream", "java.util.Comparator", "java.util.function.Function",
		"java.nio.file.Files", "java.nio.file.Path", "org.hamcrest.Matchers", "org.hamcrest.CoreMatchers", "org.hamcrest.MatcherAssert",
		"org.mockito.Mockito"};

	public static class Target {
		// the "package.Type.method" names that could be imported; more than one means the user chooses
		public final List<String> choices = new ArrayList<String>();
		public String error;
	}

	private static class Call {
		TreePath path;
		MethodInvocationTree tree;
		String name;
	}

	private static Target refused(String why) {
		Target t = new Target();
		t.error = why;
		return t;
	}

	// the innermost method call around the offset
	private static Call callAt(JavaAnalyzer.Result r, int offset) {
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof MethodInvocationTree) {
				Call call = new Call();
				call.path = p;
				call.tree = (MethodInvocationTree)p.getLeaf();
				ExpressionTree select = call.tree.getMethodSelect();
				call.name = select instanceof MemberSelectTree ? ((MemberSelectTree)select).getIdentifier().toString() : select.toString();
				return call;
			}
			if(p.getLeaf() instanceof MemberReferenceTree) {
				return null;
			}
		}
		return null;
	}

	private static Element selected(JavaAnalyzer.Result r, TreePath invocation) {
		return r.trees.getElement(new TreePath(invocation, ((MethodInvocationTree)invocation.getLeaf()).getMethodSelect()));
	}

	// whether the qualifier of the call is the name of a type, as in Math.max
	private static boolean typeQualified(JavaAnalyzer.Result r, TreePath invocation) {
		ExpressionTree select = ((MethodInvocationTree)invocation.getLeaf()).getMethodSelect();
		if(!(select instanceof MemberSelectTree)) {
			return false;
		}
		ExpressionTree qualifier = ((MemberSelectTree)select).getExpression();
		if(!(qualifier instanceof IdentifierTree || qualifier instanceof MemberSelectTree)) {
			return false;
		}
		Element e = r.trees.getElement(new TreePath(new TreePath(invocation, select), qualifier));
		return e != null && (e.getKind().isClass() || e.getKind().isInterface());
	}

	// The class around the call that has its own method of this name, which an unqualified call would reach instead.
	private static TypeElement shadowing(JavaAnalyzer.Result r, TreePath path, String name) {
		for(TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree && r.trees.getElement(p) instanceof TypeElement) {
				TypeElement type = (TypeElement)r.trees.getElement(p);
				for(ExecutableElement m : ElementFilter.methodsIn(r.elements.getAllMembers(type))) {
					if(m.getSimpleName().contentEquals(name)) {
						return type;
					}
				}
			}
		}
		return null;
	}

	private static boolean hasStatic(TypeElement type, String name, JavaAnalyzer.Result r) {
		for(ExecutableElement m : ElementFilter.methodsIn(r.elements.getAllMembers(type))) {
			if(m.getSimpleName().contentEquals(name) && m.getModifiers().contains(Modifier.STATIC) && m.getModifiers().contains(Modifier.PUBLIC)) {
				return true;
			}
		}
		return false;
	}

	public static Target find(JavaAnalyzer.Result r, int offset) {
		Call call = callAt(r, offset);
		if(call == null) {
			return refused("Put the cursor on a call of a static method, such as Math.max(a, b).");
		}
		Element e = selected(r, call.path);
		boolean resolved = e instanceof ExecutableElement && e.asType().getKind() != javax.lang.model.type.TypeKind.ERROR;
		boolean qualified = call.tree.getMethodSelect() instanceof MemberSelectTree;
		Target target = new Target();
		if(resolved) {
			ExecutableElement method = (ExecutableElement)e;
			if(method.getKind() != ElementKind.METHOD || !method.getModifiers().contains(Modifier.STATIC)) {
				return refused(call.name + " is not a static method.");
			}
			if(!qualified) {
				return refused(call.name + " can already be called without its class name.");
			}
			if(!typeQualified(r, call.path)) {
				return refused("The call goes through an object. Call " + call.name + " on its class first.");
			}
			TypeElement owner = (TypeElement)method.getEnclosingElement();
			String name = owner.getQualifiedName().toString();
			if(name.indexOf('.') < 0 || owner.getNestingKind() == NestingKind.LOCAL || owner.getNestingKind() == NestingKind.ANONYMOUS) {
				return refused("Methods of a local class or of a class in the default package cannot be imported.");
			}
			TypeElement own = shadowing(r, call.path, call.name);
			if(own != null) {
				return refused(own.getSimpleName() + " has its own method called " + call.name + ", so the call needs the class name.");
			}
			target.choices.add(name + "." + call.name);
		} else {
			if(qualified) {
				return refused(call.name + " could not be resolved. Fix the error first.");
			}
			if(shadowing(r, call.path, call.name) != null) {
				return refused("This file has a method called " + call.name + " that does not fit these arguments.");
			}
			Set<String> places = new LinkedHashSet<String>();
			for(String imported : ImportEditor.imports(r.text, false)) {
				places.add(imported);
			}
			for(String imported : ImportEditor.imports(r.text, true)) {
				places.add(imported.substring(0, Math.max(0, imported.lastIndexOf('.'))));
			}
			places.addAll(List.of(FAMILIAR));
			for(String place : places) {
				TypeElement type = r.elements.getTypeElement(place);
				if(type != null && hasStatic(type, call.name, r)) {
					target.choices.add(place + "." + call.name);
				}
			}
			if(target.choices.isEmpty()) {
				return refused("No class with a static method called " + call.name + " was found. Write it as Class." + call.name + "(...) first.");
			}
		}
		for(String imported : ImportEditor.imports(r.text, true)) {
			if(Names.simple(imported).equals(call.name) && !target.choices.contains(imported)) {
				return refused(call.name + " is already imported from " + imported.substring(0, imported.lastIndexOf('.')) + ".");
			}
		}
		return target;
	}

	// member is one of the choices find() offered for the same offset.
	public static SourceChange apply(JavaAnalyzer.Result r, int offset, String member) {
		Call call = callAt(r, offset);
		if(call == null) {
			return SourceChange.refused("The call is no longer there.");
		}
		SourcePositions positions = r.trees.getSourcePositions();
		String owner = member.substring(0, member.lastIndexOf('.'));
		// the qualifiers to remove, as {start, end} in the order they appear
		List<int[]> cuts = new ArrayList<int[]>();
		new TreePathScanner<Void, Void>() {
			public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
				Tree select = node.getMethodSelect();
				if(select instanceof MemberSelectTree && ((MemberSelectTree)select).getIdentifier().contentEquals(call.name)
					&& node.getTypeArguments().isEmpty() && typeQualified(r, getCurrentPath())) {
					Element e = selected(r, getCurrentPath());
					if(e instanceof ExecutableElement && ((TypeElement)e.getEnclosingElement()).getQualifiedName().contentEquals(owner)
						&& shadowing(r, getCurrentPath(), call.name) == null) {
						int start = (int)positions.getStartPosition(r.unit, select);
						int end = (int)positions.getEndPosition(r.unit, select) - call.name.length();
						cuts.add(new int[] {start, end});
					}
				}
				return super.visitMethodInvocation(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		cuts.sort((a, b) -> Integer.compare(a[0], b[0]));
		// the name of the chosen call, which stays selected
		int name = (int)positions.getEndPosition(r.unit, call.tree.getMethodSelect()) - call.name.length();
		StringBuilder sb = new StringBuilder(r.text);
		int at = name;
		for(int i = cuts.size() - 1; i >= 0; i--) {
			sb.delete(cuts.get(i)[0], cuts.get(i)[1]);
			if(cuts.get(i)[1] <= name) {
				at -= cuts.get(i)[1] - cuts.get(i)[0];
			}
		}
		String result = sb.toString();
		ImportEditor.Edit edit = ImportEditor.addStaticImport(result, member);
		if(edit != null) {
			result = ImportEditor.apply(result, edit);
			at += edit.text.length();
		} else if(cuts.isEmpty()) {
			return SourceChange.refused(member + " is already imported.");
		}
		return SourceChange.of(result, at, call.name.length());
	}
}
