package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.BreakTree;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ContinueTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;

// Refactor > Extract Method: the selected statements become a new private method in the same type and a
// call in their place; a selected expression (say the initializer in "StyledText text = tab.getControl();")
// becomes a method returning its value, called where the expression was. Variables read from outside
// become parameters; a variable the statements leave a value in for code after them becomes the return
// value. Refuses the cases that would change meaning (return/break out of the selection, several such
// variables, a constructor call, a captured assignment). plan() works out whether extraction is possible
// and what the call will look like, so the caller can report a refusal before asking for a name.
public class MethodExtractor {
	static class External {
		VariableElement element;
		boolean read;
		int firstRead = Integer.MAX_VALUE;
		int firstWrite = Integer.MAX_VALUE;
		TreePath firstWritePath;
		boolean firstWriteSimple;
		boolean firstWriteReadsSelf;
		boolean transform;
		boolean parameter;
	}

	// What an extraction would do, or why it cannot be done (error).
	public static class Plan {
		public String error;
		public String suggestion = "extracted";
		boolean expressionMode;
		Statements.Found found;
		TypeMirror exprType;
		TreePath methodPath;
		MethodTree method;
		ExecutableElement methodElement;
		TreePath classPath;
		int from;
		int to;
		final List<External> params = new ArrayList<External>();
		final List<External> transforms = new ArrayList<External>();
		VariableElement returnInternal;
		VariableElement returnExternal;
		final List<TypeMirror> thrown = new ArrayList<TypeMirror>();
	}

	public static String suggest(JavaAnalyzer.Result r, int start, int end) {
		return plan(r, start, end).suggestion;
	}

	public static Plan plan(JavaAnalyzer.Result r, int start, int end) {
		Plan plan = new Plan();
		if(start == end) {
			plan.error = "Select the statements or an expression to extract into a method first.";
			return plan;
		}
		Statements.Found found = Statements.at(r, start, end);
		if(found != null) {
			planStatements(r, plan, found);
		} else {
			planExpression(r, plan, start, end);
		}
		return plan;
	}

	static void planStatements(JavaAnalyzer.Result r, Plan plan, Statements.Found found) {
		plan.found = found;
		plan.methodPath = Statements.enclosingMethod(found.blockPath);
		if(plan.methodPath == null) {
			plan.error = "Statements can only be extracted inside a method or constructor.";
			return;
		}
		plan.method = (MethodTree)plan.methodPath.getLeaf();
		Element me = ClassMembers.element(r, plan.methodPath);
		if(me instanceof ExecutableElement) {
			plan.methodElement = (ExecutableElement)me;
		}
		plan.classPath = Statements.enclosingClass(found.blockPath);
		if(plan.classPath == null) {
			plan.error = "The statements are not inside a type.";
			return;
		}
		plan.from = found.start(r);
		plan.to = found.end(r);
		String refusal = scanStatements(r, found, plan.from, plan.methodPath);
		if(refusal != null) {
			plan.error = refusal;
			return;
		}
		List<TreePath> roots = new ArrayList<TreePath>();
		for(StatementTree statement : found.statements) {
			roots.add(new TreePath(found.blockPath, statement));
		}
		Map<Element, VariableElement> declaredInside = new LinkedHashMap<Element, VariableElement>();
		collectDeclared(r, roots, declaredInside);
		Map<Element, External> externals = new LinkedHashMap<Element, External>();
		collectExternals(r, roots, found, declaredInside, externals);
		VariableElement returnInternal = null;
		for(VariableElement el : declaredInside.values()) {
			if(el.getKind() == ElementKind.LOCAL_VARIABLE && usedAfter(r, el, plan.to)) {
				if(returnInternal != null) {
					plan.error = "The selection leaves values in '" + returnInternal.getSimpleName() + "' and '" + el.getSimpleName() + "' for code after it; extract one of them separately (a method returns one value).";
					return;
				}
				returnInternal = el;
			}
		}
		plan.returnInternal = returnInternal;
		VariableElement returnExternal = null;
		for(External ext : externals.values()) {
			boolean after = usedAfter(r, ext.element, plan.to);
			ext.transform = ext.firstWriteSimple && !ext.firstWriteReadsSelf && ext.firstRead > ext.firstWrite;
			if(ext.transform) {
				plan.transforms.add(ext);
				if(after) {
					if(returnInternal != null || returnExternal != null) {
						plan.error = "The selection leaves values in more than one variable for code after it; a method returns one value.";
						return;
					}
					returnExternal = ext.element;
				}
			} else if(ext.read || ext.firstWrite != Integer.MAX_VALUE) {
				ext.parameter = true;
				plan.params.add(ext);
				if(after && ext.firstWrite != Integer.MAX_VALUE) {
					if(returnInternal != null || returnExternal != null) {
						plan.error = "The selection leaves values in more than one variable for code after it; a method returns one value.";
						return;
					}
					returnExternal = ext.element;
				}
			}
		}
		plan.returnExternal = returnExternal;
		plan.params.sort((a, b) -> Integer.compare(a.firstRead == Integer.MAX_VALUE ? a.firstWrite : a.firstRead, b.firstRead == Integer.MAX_VALUE ? b.firstWrite : b.firstRead));
		if(mentionsMethodTypeVariables(r, plan.method, externals, declaredInside)) {
			plan.error = "The selection uses a type parameter of the enclosing method, which the new method cannot see.";
			return;
		}
		plan.thrown.addAll(thrownMirrors(r, roots));
		plan.suggestion = suggestName(roots.get(0));
	}

	static void planExpression(JavaAnalyzer.Result r, Plan plan, int start, int end) {
		TreePath exprPath = Statements.expression(r, start, end);
		if(exprPath == null) {
			plan.error = "Select whole statements inside a block, or a complete expression inside a method.";
			return;
		}
		ExpressionTree expr = (ExpressionTree)exprPath.getLeaf();
		if(expr instanceof AssignmentTree || expr instanceof CompoundAssignmentTree) {
			plan.error = "An assignment cannot be extracted into a method; select the whole statement instead.";
			return;
		}
		plan.methodPath = Statements.enclosingMethod(exprPath);
		if(plan.methodPath == null) {
			plan.error = "An expression can only be extracted inside a method or constructor.";
			return;
		}
		plan.method = (MethodTree)plan.methodPath.getLeaf();
		Element me = ClassMembers.element(r, plan.methodPath);
		if(me instanceof ExecutableElement) {
			plan.methodElement = (ExecutableElement)me;
		}
		plan.classPath = Statements.enclosingClass(exprPath);
		if(plan.classPath == null) {
			plan.error = "The expression is not inside a type.";
			return;
		}
		if(expr instanceof MethodInvocationTree) {
			String select = ((MethodInvocationTree)expr).getMethodSelect().toString();
			if((select.equals("super") || select.equals("this")) && plan.method.getReturnType() == null) {
				plan.error = "A call to another constructor cannot be extracted into a method.";
				return;
			}
		}
		TypeMirror type = null;
		try {
			type = r.trees.getTypeMirror(exprPath);
		} catch(Exception e) {
			type = null;
		}
		if(type == null || type.getKind() == TypeKind.ERROR) {
			plan.error = "The type of the selection cannot be worked out. Fix its errors first.";
			return;
		}
		if(type.getKind() == TypeKind.VOID) {
			plan.error = "The selection has no value to return; select the whole statement instead.";
			return;
		}
		plan.expressionMode = true;
		plan.exprType = type;
		plan.from = ClassMembers.startOf(r, expr);
		plan.to = ClassMembers.endOf(r, expr);
		List<TreePath> roots = new ArrayList<TreePath>();
		roots.add(exprPath);
		Map<Element, VariableElement> declaredInside = new LinkedHashMap<Element, VariableElement>();
		collectDeclared(r, roots, declaredInside);
		Map<Element, External> externals = new LinkedHashMap<Element, External>();
		collectExternals(r, roots, null, declaredInside, externals);
		for(External ext : externals.values()) {
			if(ext.firstWrite != Integer.MAX_VALUE) {
				plan.error = "The expression assigns to '" + ext.element.getSimpleName() + "', which the new method cannot pass back; extract the whole statement instead.";
				return;
			}
		}
		plan.params.addAll(externals.values());
		plan.params.sort((a, b) -> Integer.compare(a.firstRead, b.firstRead));
		for(External ext : plan.params) {
			ext.parameter = true;
		}
		if(mentionsMethodTypeVariables(r, plan.method, externals, declaredInside)) {
			plan.error = "The expression uses a type parameter of the enclosing method, which the new method cannot see.";
			return;
		}
		plan.thrown.addAll(thrownMirrors(r, roots));
		plan.suggestion = suggestName(exprPath);
	}

	// A name guess from the first call in the selection/root: the called method, lower-cased.
	static String suggestName(TreePath root) {
		String[] name = {null};
		new TreePathScanner<Void, Void>() {
			public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
				if(name[0] == null) {
					String select = node.getMethodSelect().toString();
					String simple = select.contains(".") ? select.substring(select.lastIndexOf('.') + 1) : select;
					if(!simple.isEmpty() && SourceVersion.isIdentifier(simple)) {
						name[0] = Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
					}
				}
				return super.visitMethodInvocation(node, p);
			}

			public Void visitNewClass(NewClassTree node, Void p) {
				if(name[0] == null) {
					String type = node.getIdentifier().toString();
					String simple = type.contains(".") ? type.substring(type.lastIndexOf('.') + 1) : type;
					if(!simple.isEmpty() && SourceVersion.isIdentifier(simple)) {
						name[0] = "create" + Character.toUpperCase(simple.charAt(0)) + simple.substring(1);
					}
				}
				return super.visitNewClass(node, p);
			}
		}.scan(root, null);
		return name[0] == null ? "extracted" : name[0];
	}

	public static SourceChange extract(JavaAnalyzer.Result r, int start, int end, String newName) {
		if(newName == null || !SourceVersion.isIdentifier(newName) || SourceVersion.isKeyword(newName)) {
			return SourceChange.refused("'" + newName + "' is not a valid method name.");
		}
		Plan plan = plan(r, start, end);
		if(plan.error != null) {
			return SourceChange.refused(plan.error);
		}
		return build(r, plan, newName);
	}

	static SourceChange build(JavaAnalyzer.Result r, Plan plan, String newName) {
		String text = r.text;
		List<String> paramErasures = new ArrayList<String>();
		for(External ext : plan.params) {
			paramErasures.add(r.types.erasure(ext.element.asType()).toString());
		}
		for(com.sun.source.tree.MethodTree existing : ClassMembers.methods(r, (ClassTree)plan.classPath.getLeaf())) {
			if(!existing.getName().contentEquals(newName) || existing.getParameters().size() != plan.params.size()) {
				continue;
			}
			Element e = ClassMembers.element(r, new TreePath(plan.classPath, existing));
			if(e instanceof ExecutableElement) {
				List<String> have = new ArrayList<String>();
				for(VariableElement p : ((ExecutableElement)e).getParameters()) {
					have.add(r.types.erasure(p.asType()).toString());
				}
				if(have.equals(paramErasures)) {
					return SourceChange.refused("The type already has a method '" + newName + "' with those parameters.");
				}
			}
		}
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, plan.classPath));
		String memberIndent = ClassMembers.memberIndent(r, plan.classPath);
		String baseIndent = ClassMembers.indentAt(text, plan.from);
		String bodyIndent = memberIndent + "\t";
		String newBody;
		VariableElement returnVar = plan.returnInternal != null ? plan.returnInternal : plan.returnExternal;
		if(plan.expressionMode) {
			String exprText = text.substring(plan.from, plan.to);
			newBody = reindent("return " + exprText + ";", baseIndent, bodyIndent);
		} else {
			String body = text.substring(plan.from, plan.to);
			List<Edits.Edit> local = new ArrayList<Edits.Edit>();
			for(External ext : plan.transforms) {
				int at = ClassMembers.startOf(r, ext.firstWritePath.getLeaf());
				String typeText = types.render(ext.element.asType());
				local.add(new Edits.Edit(at - plan.from, at - plan.from + ext.element.getSimpleName().length(), typeText + " " + ext.element.getSimpleName()));
			}
			String transformed = Edits.apply(body, local);
			newBody = reindent(transformed, baseIndent, bodyIndent);
			if(returnVar != null) {
				String nl = LineEndings.of(text);
				newBody += nl + bodyIndent + "return " + returnVar.getSimpleName() + ";";
			}
		}
		StringBuilder signature = new StringBuilder();
		signature.append(memberIndent);
		signature.append("private ");
		if(plan.methodElement != null && plan.methodElement.getModifiers().contains(Modifier.STATIC)) {
			signature.append("static ");
		}
		String returnType = plan.expressionMode ? types.render(plan.exprType) : returnVar == null ? "void" : types.render(returnVar.asType());
		signature.append(returnType).append(' ').append(newName).append('(');
		boolean first = true;
		List<String> argNames = new ArrayList<String>();
		for(External ext : plan.params) {
			if(!first) {
				signature.append(", ");
			}
			first = false;
			signature.append(types.render(ext.element.asType())).append(' ').append(ext.element.getSimpleName());
			argNames.add(ext.element.getSimpleName().toString());
		}
		signature.append(')');
		Set<String> thrown = new LinkedHashSet<String>();
		for(TypeMirror t : plan.thrown) {
			thrown.add(types.render(t));
		}
		if(!thrown.isEmpty()) {
			signature.append(" throws ").append(String.join(", ", thrown));
		}
		signature.append(" {\n").append(newBody).append('\n').append(memberIndent).append('}');
		String snippet = signature.toString();
		String call = newName + "(" + String.join(", ", argNames) + ")";
		String callSite;
		if(plan.expressionMode) {
			callSite = call;
		} else if(plan.returnInternal != null) {
			callSite = types.render(plan.returnInternal.asType()) + " " + plan.returnInternal.getSimpleName() + " = " + call + ";";
		} else if(plan.returnExternal != null) {
			callSite = plan.returnExternal.getSimpleName() + " = " + call + ";";
		} else {
			callSite = call + ";";
		}
		StringBuilder sb = new StringBuilder(text);
		int insertAt = ClassMembers.endOf(r, plan.method);
		sb.insert(insertAt, ClassMembers.withEndings(text, "\n\n" + snippet));
		sb.replace(plan.from, plan.to, ClassMembers.withEndings(text, callSite));
		String result = types.applyImports(sb.toString());
		int at = result.indexOf(ClassMembers.withEndings(text, snippet));
		int select = at < 0 ? plan.from : at + snippet.indexOf(newName + "(");
		return SourceChange.of(result, select, newName.length());
	}

	static String reindent(String body, String baseIndent, String bodyIndent) {
		String normalized = body.replace("\r\n", "\n").replace('\r', '\n');
		String[] lines = normalized.split("\n", -1);
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < lines.length; i++) {
			String line = lines[i];
			if(i > 0) {
				sb.append('\n');
				if(line.startsWith(baseIndent)) {
					line = line.substring(baseIndent.length());
				}
			}
			if(line.trim().isEmpty()) {
				sb.append(line.trim());
			} else {
				sb.append(bodyIndent).append(line);
			}
		}
		return sb.toString();
	}

	static String scanStatements(JavaAnalyzer.Result r, Statements.Found found, int from, TreePath methodPath) {
		String[] refusal = {null};
		for(StatementTree statement : found.statements) {
			new TreePathScanner<Void, Void>() {
				boolean crossesBoundary() {
					for(TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
						Tree leaf = p.getLeaf();
						if(leaf instanceof LambdaExpressionTree || leaf instanceof ClassTree) {
							return true;
						}
						if(leaf == found.block) {
							return false;
						}
					}
					return false;
				}

				public Void visitReturn(ReturnTree node, Void p) {
					if(refusal[0] == null && !crossesBoundary()) {
						refusal[0] = "The selection returns from the method; extract it with the return left in place.";
					}
					return super.visitReturn(node, p);
				}

				public Void visitBreak(BreakTree node, Void p) {
					if(refusal[0] == null && !crossesBoundary() && isOutsideLoop(r, getCurrentPath(), from)) {
						refusal[0] = "The selection breaks out of a loop or switch around it.";
					}
					return super.visitBreak(node, p);
				}

				public Void visitContinue(ContinueTree node, Void p) {
					if(refusal[0] == null && !crossesBoundary() && isOutsideLoop(r, getCurrentPath(), from)) {
						refusal[0] = "The selection continues a loop around it.";
					}
					return super.visitContinue(node, p);
				}

				public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
					String select = node.getMethodSelect().toString();
					if(!crossesBoundary() && (select.equals("super") || select.equals("this")) && methodPath.getLeaf() instanceof MethodTree && ((MethodTree)methodPath.getLeaf()).getReturnType() == null) {
						refusal[0] = "A call to another constructor cannot be extracted into a method.";
					}
					return super.visitMethodInvocation(node, p);
				}
			}.scan(new TreePath(found.blockPath, statement), null);
			if(refusal[0] != null) {
				return refusal[0];
			}
		}
		return null;
	}

	static boolean isOutsideLoop(JavaAnalyzer.Result r, TreePath path, int from) {
		for(TreePath p = path.getParentPath(); p != null; p = p.getParentPath()) {
			Tree leaf = p.getLeaf();
			if(leaf instanceof com.sun.source.tree.WhileLoopTree || leaf instanceof com.sun.source.tree.DoWhileLoopTree
				|| leaf instanceof com.sun.source.tree.ForLoopTree || leaf instanceof com.sun.source.tree.EnhancedForLoopTree
				|| leaf instanceof com.sun.source.tree.SwitchTree || leaf instanceof com.sun.source.tree.LabeledStatementTree) {
				// the nearest enclosing loop or switch is the target; outside when it starts before the selection
				return ClassMembers.startOf(r, leaf) < from;
			}
		}
		return false;
	}

	static void collectDeclared(JavaAnalyzer.Result r, List<TreePath> roots, Map<Element, VariableElement> declared) {
		for(TreePath root : roots) {
			new TreePathScanner<Void, Void>() {
				public Void visitVariable(VariableTree node, Void p) {
					try {
						Element e = r.trees.getElement(getCurrentPath());
						if(e instanceof VariableElement) {
							declared.put(e, (VariableElement)e);
						}
					} catch(Exception ex) {
						// unresolved declaration
					}
					return super.visitVariable(node, p);
				}
			}.scan(root, null);
		}
	}

	static void collectExternals(JavaAnalyzer.Result r, List<TreePath> roots, Statements.Found found, Map<Element, VariableElement> declaredInside, Map<Element, External> externals) {
		for(TreePath root : roots) {
			new TreePathScanner<Void, Void>() {
				External externalFor(VariableElement el) {
					External ext = externals.get(el);
					if(ext == null) {
						ext = new External();
						ext.element = el;
						externals.put(el, ext);
					}
					return ext;
				}

				boolean isExternal(TreePath p) {
					try {
						Element e = r.trees.getElement(p);
						return e instanceof VariableElement && !declaredInside.containsKey(e)
							&& (((VariableElement)e).getKind() == ElementKind.LOCAL_VARIABLE || ((VariableElement)e).getKind() == ElementKind.PARAMETER);
					} catch(Exception ex) {
						return false;
					}
				}

				VariableElement elementOf(TreePath p) {
					Element e = r.trees.getElement(p);
					return (VariableElement)e;
				}

				public Void visitIdentifier(IdentifierTree node, Void p) {
					Tree parent = getCurrentPath().getParentPath() == null ? null : getCurrentPath().getParentPath().getLeaf();
					if(parent instanceof AssignmentTree && ((AssignmentTree)parent).getVariable() == node
						|| parent instanceof CompoundAssignmentTree && ((CompoundAssignmentTree)parent).getVariable() == node
						|| parent instanceof UnaryTree && ((UnaryTree)parent).getExpression() == node) {
						// the write itself, recorded by the assignment visitors; compound and ++ also read it there
						return super.visitIdentifier(node, p);
					}
					if(isExternal(getCurrentPath())) {
						External ext = externalFor(elementOf(getCurrentPath()));
						ext.read = true;
						ext.firstRead = Math.min(ext.firstRead, ClassMembers.startOf(r, node));
					}
					return super.visitIdentifier(node, p);
				}

				public Void visitAssignment(AssignmentTree node, Void p) {
					TreePath varPath = new TreePath(getCurrentPath(), node.getVariable());
					if(isExternal(varPath)) {
						External ext = externalFor(elementOf(varPath));
						int at = ClassMembers.startOf(r, node.getVariable());
						if(at < ext.firstWrite) {
							ext.firstWrite = at;
							ext.firstWritePath = varPath;
							ext.firstWriteSimple = found != null && getCurrentPath().getParentPath() != null
								&& getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree
								&& ((BlockTree)found.block).getStatements().contains(getCurrentPath().getParentPath().getLeaf());
							ext.firstWriteReadsSelf = readsElement(r, new TreePath(getCurrentPath(), node.getExpression()), ext.element);
						}
					}
					return super.visitAssignment(node, p);
				}

				public Void visitCompoundAssignment(CompoundAssignmentTree node, Void p) {
					TreePath varPath = new TreePath(getCurrentPath(), node.getVariable());
					if(isExternal(varPath)) {
						External ext = externalFor(elementOf(varPath));
						int at = ClassMembers.startOf(r, node.getVariable());
						if(at < ext.firstWrite) {
							ext.firstWrite = at;
							ext.firstWritePath = varPath;
							ext.firstWriteSimple = false;
						}
						ext.read = true;
						ext.firstRead = Math.min(ext.firstRead, at);
					}
					return super.visitCompoundAssignment(node, p);
				}

				public Void visitUnary(UnaryTree node, Void p) {
					if(node.getExpression() instanceof IdentifierTree) {
						TreePath varPath = new TreePath(getCurrentPath(), node.getExpression());
						if(isExternal(varPath)) {
							External ext = externalFor(elementOf(varPath));
							int at = ClassMembers.startOf(r, node.getExpression());
							if(at < ext.firstWrite) {
								ext.firstWrite = at;
								ext.firstWritePath = varPath;
								ext.firstWriteSimple = false;
							}
							ext.read = true;
							ext.firstRead = Math.min(ext.firstRead, at);
						}
					}
					return super.visitUnary(node, p);
				}
			}.scan(root, null);
		}
	}

	static boolean readsElement(JavaAnalyzer.Result r, TreePath expressionPath, VariableElement wanted) {
		boolean[] reads = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					if(wanted.equals(r.trees.getElement(getCurrentPath()))) {
						reads[0] = true;
					}
				} catch(Exception ex) {
					// not this variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(expressionPath, null);
		return reads[0];
	}

	static boolean usedAfter(JavaAnalyzer.Result r, VariableElement wanted, int to) {
		boolean[] used = {false};
		new TreePathScanner<Void, Void>() {
			void check(TreePath p, int at) {
				try {
					if(wanted.equals(r.trees.getElement(p)) && at >= to) {
						used[0] = true;
					}
				} catch(Exception ex) {
					// not this variable
				}
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				check(getCurrentPath(), ClassMembers.startOf(r, node));
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				int at = (int)r.trees.getSourcePositions().getEndPosition(r.unit, node) - node.getIdentifier().length();
				check(getCurrentPath(), at);
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return used[0];
	}

	static boolean mentionsMethodTypeVariables(JavaAnalyzer.Result r, MethodTree method, Map<Element, External> externals, Map<Element, VariableElement> declaredInside) {
		if(method.getTypeParameters().isEmpty()) {
			return false;
		}
		for(com.sun.source.tree.TypeParameterTree tp : method.getTypeParameters()) {
			String name = tp.getName().toString();
			for(External ext : externals.values()) {
				if(mentions(r, ext.element.asType(), name)) {
					return true;
				}
			}
			for(VariableElement el : declaredInside.values()) {
				if(mentions(r, el.asType(), name)) {
					return true;
				}
			}
		}
		return false;
	}

	static boolean mentions(JavaAnalyzer.Result r, TypeMirror type, String name) {
		if(type instanceof TypeVariable) {
			return ((TypeVariable)type).asElement().getSimpleName().contentEquals(name);
		}
		if(type instanceof DeclaredType) {
			for(TypeMirror arg : ((DeclaredType)type).getTypeArguments()) {
				if(mentions(r, arg, name)) {
					return true;
				}
			}
		}
		if(type.getKind() == TypeKind.ARRAY) {
			return mentions(r, ((ArrayType)type).getComponentType(), name);
		}
		if(type instanceof WildcardType) {
			WildcardType w = (WildcardType)type;
			return (w.getExtendsBound() != null && mentions(r, w.getExtendsBound(), name)) || (w.getSuperBound() != null && mentions(r, w.getSuperBound(), name));
		}
		return false;
	}

	// The checked exceptions the selection can throw that are not caught inside it.
	static List<TypeMirror> thrownMirrors(JavaAnalyzer.Result r, List<TreePath> roots) {
		Set<TypeMirror> thrown = new LinkedHashSet<TypeMirror>();
		List<TypeMirror> caught = new ArrayList<TypeMirror>();
		for(TreePath root : roots) {
			new TreePathScanner<Void, Void>() {
				public Void visitClass(ClassTree node, Void p) {
					// exceptions of a nested type's methods are its own affair
					return null;
				}

				public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
					// a lambda handles its own checked exceptions (or its target type declares them)
					return null;
				}

				void addThrown(ExecutableElement m) {
					if(m != null) {
						thrown.addAll(m.getThrownTypes());
					}
				}

				public Void visitCatch(CatchTree node, Void p) {
					try {
						Element e = r.trees.getElement(new TreePath(getCurrentPath(), node.getParameter()));
						if(e instanceof VariableElement) {
							caught.add(((VariableElement)e).asType());
						}
					} catch(Exception ex) {
						// unresolved catch type
					}
					return super.visitCatch(node, p);
				}

				public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
					try {
						Element e = r.trees.getElement(new TreePath(getCurrentPath(), node.getMethodSelect()));
						if(e instanceof ExecutableElement) {
							addThrown((ExecutableElement)e);
						}
					} catch(Exception ex) {
						// unresolved call
					}
					return super.visitMethodInvocation(node, p);
				}

				public Void visitNewClass(NewClassTree node, Void p) {
					try {
						Element e = r.trees.getElement(getCurrentPath());
						if(e instanceof ExecutableElement) {
							addThrown((ExecutableElement)e);
						}
					} catch(Exception ex) {
						// unresolved constructor
					}
					return super.visitNewClass(node, p);
				}
			}.scan(root, null);
		}
		List<TypeMirror> out = new ArrayList<TypeMirror>();
		Element runtime = r.elements.getTypeElement("java.lang.RuntimeException");
		Element error = r.elements.getTypeElement("java.lang.Error");
		for(TypeMirror t : thrown) {
			if(t.getKind() != TypeKind.DECLARED) {
				continue;
			}
			TypeMirror erasure = r.types.erasure(t);
			boolean checked = runtime == null || !r.types.isSubtype(erasure, runtime.asType());
			if(error != null && r.types.isSubtype(erasure, error.asType())) {
				checked = false;
			}
			if(!checked) {
				continue;
			}
			boolean covered = false;
			for(TypeMirror c : caught) {
				if(r.types.isSubtype(erasure, r.types.erasure(c))) {
					covered = true;
					break;
				}
			}
			if(!covered) {
				out.add(t);
			}
		}
		return out;
	}
}
