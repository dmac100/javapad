package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Occurrences;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

// Refactor > Introduce Parameter: the selected expression becomes a new parameter of the enclosing
// method (or constructor); every call to it in the project passes the expression instead. Refused
// when callers in other files could not pass it (it uses the method's variables, or members of its
// class written without naming the class).
public class ParameterIntroducer {
	public static String suggest(JavaAnalyzer.Result r, int start, int end) {
		TreePath path = Statements.expression(r, start, end);
		if(path == null) {
			return "value";
		}
		TypeMirror type = null;
		try {
			type = r.trees.getTypeMirror(path);
		} catch(Exception e) {
			type = null;
		}
		return LocalAssigner.suggest((ExpressionTree)path.getLeaf(), type);
	}

	// Why the selection cannot become a parameter, or null when it can (the name itself is checked by introduce),
	// so the caller can report it before asking for a name.
	public static String refusal(JavaAnalyzer.Result r, int start, int end) {
		TreePath path = Statements.expression(r, start, end);
		if(path == null) {
			return "Select a complete expression to turn into a parameter.";
		}
		ExpressionTree expr = (ExpressionTree)path.getLeaf();
		if(expr instanceof IdentifierTree || expr instanceof MemberSelectTree && isVariable(r, path)) {
			return "That is already a variable; introduce a parameter for a value computed there.";
		}
		TreePath methodPath = Statements.enclosingMethod(path);
		if(methodPath == null) {
			return "The expression is not inside a method or constructor.";
		}
		for(TreePath p = path; p != null && p != methodPath; p = p.getParentPath()) {
			if(p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree) {
				return "The expression is inside a lambda or nested class.";
			}
		}
		Element methodElement = ClassMembers.element(r, methodPath);
		if(!(methodElement instanceof ExecutableElement)) {
			return "The enclosing method could not be resolved.";
		}
		if(isCallTo(r, path, (ExecutableElement)methodElement)) {
			return "The selection is a call to the method itself.";
		}
		TypeMirror type = null;
		try {
			type = r.trees.getTypeMirror(path);
		} catch(Exception e) {
			type = null;
		}
		if(type == null || type.getKind() == TypeKind.ERROR || type.getKind() == TypeKind.VOID || type.getKind() == TypeKind.NULL) {
			return "The type of the selection cannot be worked out.";
		}
		MethodTree method = (MethodTree)methodPath.getLeaf();
		List<int[]> calls = new ArrayList<int[]>();
		collectCalls(r, (ExecutableElement)methodElement, calls);
		int methodStart = ClassMembers.startOf(r, method);
		int methodEnd = ClassMembers.endOf(r, method);
		if(usesMethodVariables(r, path, (ExecutableElement)methodElement)) {
			for(int[] call : calls) {
				if(call[2] < methodStart || call[2] > methodEnd) {
					return "The expression uses variables of the method, which the other call sites cannot pass.";
				}
			}
		}
		return null;
	}

	public static SourceChange introduce(JavaAnalyzer.Result r, int start, int end, String name) {
		if(name == null || !SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
			return SourceChange.refused("'" + name + "' is not a valid parameter name.");
		}
		String refusal = refusal(r, start, end);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		TreePath path = Statements.expression(r, start, end);
		if(path == null) {
			return SourceChange.refused("Select a complete expression to turn into a parameter.");
		}
		ExpressionTree expr = (ExpressionTree)path.getLeaf();
		if(expr instanceof IdentifierTree || expr instanceof MemberSelectTree && isVariable(r, path)) {
			return SourceChange.refused("That is already a variable; introduce a parameter for a value computed there.");
		}
		TreePath methodPath = Statements.enclosingMethod(path);
		if(methodPath == null) {
			return SourceChange.refused("The expression is not inside a method or constructor.");
		}
		for(TreePath p = path; p != null && p != methodPath; p = p.getParentPath()) {
			if(p.getLeaf() instanceof LambdaExpressionTree || p.getLeaf() instanceof ClassTree) {
				return SourceChange.refused("The expression is inside a lambda or nested class.");
			}
		}
		MethodTree method = (MethodTree)methodPath.getLeaf();
		Element methodElement = ClassMembers.element(r, methodPath);
		if(!(methodElement instanceof ExecutableElement)) {
			return SourceChange.refused("The enclosing method could not be resolved.");
		}
		if(isCallTo(r, path, (ExecutableElement)methodElement)) {
			return SourceChange.refused("The selection is a call to the method itself.");
		}
		for(VariableTree param : method.getParameters()) {
			if(param.getName().contentEquals(name)) {
				return SourceChange.refused("The method already has a parameter '" + name + "'.");
			}
		}
		TypeMirror type = null;
		try {
			type = r.trees.getTypeMirror(path);
		} catch(Exception e) {
			type = null;
		}
		if(type == null || type.getKind() == TypeKind.ERROR || type.getKind() == TypeKind.VOID || type.getKind() == TypeKind.NULL) {
			return SourceChange.refused("The type of the selection cannot be worked out.");
		}
		String text = r.text;
		int exprStart = ClassMembers.startOf(r, expr);
		int exprEnd = ClassMembers.endOf(r, expr);
		String exprText = text.substring(exprStart, exprEnd);
		if(method.getBody() != null && declaresName(methodPath, name)) {
			return SourceChange.refused("A variable '" + name + "' is already declared in the method.");
		}
		// every call in the file: {insertion point, argument count, call start}
		List<int[]> calls = new ArrayList<int[]>();
		collectCalls(r, (ExecutableElement)methodElement, calls);
		int methodStart = ClassMembers.startOf(r, method);
		int methodEnd = ClassMembers.endOf(r, method);
		if(usesMethodVariables(r, path, (ExecutableElement)methodElement)) {
			for(int[] call : calls) {
				if(call[2] < methodStart || call[2] > methodEnd) {
					return SourceChange.refused("The expression uses variables of the method, which the other call sites cannot pass.");
				}
			}
		}
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, methodPath));
		String typeText = types.render(type);
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		if(method.getParameters().isEmpty()) {
			String methodName = method.getName().contentEquals("<init>") ? ((ExecutableElement)methodElement).getEnclosingElement().getSimpleName().toString() : method.getName().toString();
			int nameAt = text.indexOf(methodName, ClassMembers.startOf(r, method));
			int open = text.indexOf('(', nameAt < 0 ? ClassMembers.startOf(r, method) : nameAt);
			edits.add(new Edits.Edit(open + 1, open + 1, typeText + " " + name));
		} else if(((ExecutableElement)methodElement).isVarArgs()) {
			VariableTree last = method.getParameters().get(method.getParameters().size() - 1);
			int at = ClassMembers.startOf(r, last);
			edits.add(new Edits.Edit(at, at, typeText + " " + name + ", "));
		} else {
			int at = ClassMembers.endOf(r, method.getParameters().get(method.getParameters().size() - 1));
			edits.add(new Edits.Edit(at, at, ", " + typeText + " " + name));
		}
		edits.add(new Edits.Edit(exprStart, exprEnd, name));
		for(int[] call : calls) {
			String added = call[1] == 0 ? exprText : ", " + exprText;
			edits.add(new Edits.Edit(call[0], call[0], added));
		}
		String result = Edits.apply(text, edits);
		result = types.applyImports(result);
		int select = Edits.map(edits, exprStart);
		return SourceChange.of(result, Math.max(0, select), name.length());
	}

	static boolean isVariable(JavaAnalyzer.Result r, TreePath path) {
		try {
			Element e = r.trees.getElement(path);
			return e instanceof VariableElement;
		} catch(Exception ex) {
			return false;
		}
	}

	static boolean isCallTo(JavaAnalyzer.Result r, TreePath path, ExecutableElement target) {
		try {
			Element e = r.trees.getElement(path);
			return target.equals(e);
		} catch(Exception ex) {
			return false;
		}
	}

	static boolean declaresName(TreePath methodPath, String name) {
		boolean[] found = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitVariable(VariableTree node, Void p) {
				if(node.getName().contentEquals(name)) {
					found[0] = true;
				}
				return super.visitVariable(node, p);
			}
		}.scan(methodPath, null);
		return found[0];
	}

	static boolean usesMethodVariables(JavaAnalyzer.Result r, TreePath path, ExecutableElement methodElement) {
		boolean[] uses = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(e instanceof VariableElement && methodElement.equals(e.getEnclosingElement())) {
						uses[0] = true;
					}
				} catch(Exception ex) {
					// not a variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(path, null);
		return uses[0];
	}

	// Every invocation of the method in the file as {insertion point, argument count, call start}.
	static void collectCalls(JavaAnalyzer.Result r, ExecutableElement target, List<int[]> calls) {
		collectCalls(r, e -> target.equals(e), calls);
	}

	static void collectCalls(JavaAnalyzer.Result r, Predicate<Element> same, List<int[]> calls) {
		new TreePathScanner<Void, Void>() {
			void add(TreePath p, int insertAt, int argCount, int callStart) {
				try {
					Element e = r.trees.getElement(p);
					if(e != null && same.test(e)) {
						calls.add(new int[] {insertAt, argCount, callStart});
					}
				} catch(Exception ex) {
					// unresolved call
				}
			}

			public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
				if(!node.getArguments().isEmpty()) {
					int at = ClassMembers.endOf(r, node.getArguments().get(node.getArguments().size() - 1));
					add(new TreePath(getCurrentPath(), node.getMethodSelect()), at, node.getArguments().size(), ClassMembers.startOf(r, node));
				} else {
					int open = r.text.indexOf('(', ClassMembers.endOf(r, node.getMethodSelect()));
					add(new TreePath(getCurrentPath(), node.getMethodSelect()), open + 1, 0, ClassMembers.startOf(r, node));
				}
				return super.visitMethodInvocation(node, p);
			}

			public Void visitNewClass(NewClassTree node, Void p) {
				if(!node.getArguments().isEmpty()) {
					int at = ClassMembers.endOf(r, node.getArguments().get(node.getArguments().size() - 1));
					add(getCurrentPath(), at, node.getArguments().size(), ClassMembers.startOf(r, node));
				} else {
					int open = r.text.indexOf('(', ClassMembers.startOf(r, node));
					add(getCurrentPath(), open + 1, 0, ClassMembers.startOf(r, node));
				}
				return super.visitNewClass(node, p);
			}
		}.scan(new TreePath(r.unit), null);
	}

	// Whether the expression uses the owner's fields or methods without naming the owner
	// (a bare name or this.), which a caller in another file could not pass as written.
	static boolean usesBareMembers(JavaAnalyzer.Result r, TreePath exprPath, Element owner) {
		boolean[] found = {false};
		new TreePathScanner<Void, Void>() {
			void consider(TreePath p, boolean bare) {
				if(!bare) {
					return;
				}
				try {
					Element e = r.trees.getElement(p);
					if(e != null && owner.equals(e.getEnclosingElement())
						&& (e instanceof VariableElement || e instanceof ExecutableElement)) {
						found[0] = true;
					}
				} catch(Exception ex) {
					// not a declaration use
				}
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				consider(getCurrentPath(), true);
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				boolean thisReceiver = node.getExpression() instanceof IdentifierTree
					&& ((IdentifierTree)node.getExpression()).getName().contentEquals("this")
					|| node.getExpression() instanceof MemberSelectTree
					&& ((MemberSelectTree)node.getExpression()).getIdentifier().contentEquals("this");
				consider(getCurrentPath(), thisReceiver);
				return super.visitMemberSelect(node, p);
			}
		}.scan(exprPath, null);
		return found[0];
	}

	// The calls to the method in files other than the cursor's, by file.
	static Map<File, List<int[]>> externalCalls(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, String key) {
		Map<File, List<int[]>> out = new java.util.LinkedHashMap<File, List<int[]>>();
		for(Map.Entry<File, String> entry : contents.entrySet()) {
			if(entry.getKey().equals(cursor)) {
				continue;
			}
			JavaAnalyzer.Result r = analyzer.analyze(entry.getKey(), entry.getValue());
			if(r == null) {
				continue;
			}
			List<int[]> calls = new ArrayList<int[]>();
			collectCalls(r, e -> key.equals(Occurrences.keyOf(e)), calls);
			if(!calls.isEmpty()) {
				out.put(entry.getKey(), calls);
			}
		}
		return out;
	}

	// refusal(...) plus the across-files check: callers elsewhere must be able to pass the expression.
	public static String refusalAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int start, int end) {
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			return "The file could not be analyzed.";
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		if(cr == null) {
			return "The file could not be analyzed.";
		}
		String refusal = refusal(cr, start, end);
		if(refusal != null) {
			return refusal;
		}
		TreePath path = Statements.expression(cr, start, end);
		TreePath methodPath = Statements.enclosingMethod(path);
		Element methodElement = ClassMembers.element(cr, methodPath);
		if(methodElement == null || externalCalls(analyzer, contents, cursor, Occurrences.keyOf(methodElement)).isEmpty()) {
			return null;
		}
		if(usesMethodVariables(cr, path, (ExecutableElement)methodElement)) {
			return "The expression uses variables of the method, which callers in other files cannot pass.";
		}
		Element owner = methodElement.getEnclosingElement();
		if(owner != null && usesBareMembers(cr, path, owner)) {
			return "The expression uses members of " + owner.getSimpleName() + " without naming it, which callers in other files cannot pass.";
		}
		return null;
	}

	// Introduce Parameter across the project: this file as introduce does it, and every call in the
	// other files gains the expression as its last argument.
	public static MultiChanges introduceAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int start, int end, String name) {
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		if(cr == null) {
			return MultiChanges.refused("The file could not be analyzed.");
		}
		SourceChange single = introduce(cr, start, end, name);
		if(single.error != null) {
			return MultiChanges.refused(single.error);
		}
		TreePath path = Statements.expression(cr, start, end);
		TreePath methodPath = Statements.enclosingMethod(path);
		Element methodElement = ClassMembers.element(cr, methodPath);
		String exprText = cr.text.substring(ClassMembers.startOf(cr, path.getLeaf()), ClassMembers.endOf(cr, path.getLeaf()));
		Map<File, List<int[]>> external = externalCalls(analyzer, contents, cursor, Occurrences.keyOf(methodElement));
		if(!external.isEmpty()) {
			if(usesMethodVariables(cr, path, (ExecutableElement)methodElement)) {
				return MultiChanges.refused("The expression uses variables of the method, which callers in other files cannot pass.");
			}
			Element owner = methodElement.getEnclosingElement();
			if(owner != null && usesBareMembers(cr, path, owner)) {
				return MultiChanges.refused("The expression uses members of " + owner.getSimpleName() + " without naming it, which callers in other files cannot pass.");
			}
		}
		MultiChanges out = new MultiChanges();
		out.focusFile = cursor;
		out.selectStart = single.selectStart;
		out.selectLength = single.selectLength;
		out.texts.put(cursor, single.text);
		for(Map.Entry<File, List<int[]>> entry : external.entrySet()) {
			List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
			for(int[] call : entry.getValue()) {
				edits.add(new Edits.Edit(call[0], call[0], call[1] == 0 ? exprText : ", " + exprText));
			}
			out.texts.put(entry.getKey(), Edits.apply(contents.get(entry.getKey()), edits));
		}
		return out;
	}
}
