package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.Names;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.DoWhileLoopTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.ForLoopTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LabeledStatementTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.tree.WhileLoopTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;

// Assign to Local Variable: declares a variable of the right type for the selected expression. A whole statement
// ("list.size();") becomes the declaration; part of a statement moves to a declaration above it.
public class LocalAssigner {
	private final JavaAnalyzer.Result r;
	private final SourcePositions positions;
	// qualified names to import for the variable's type, by simple name
	private final Map<String, String> imports = new LinkedHashMap<String, String>();
	private final List<TypeElement> enclosing = new ArrayList<TypeElement>();

	private LocalAssigner(JavaAnalyzer.Result r) {
		this.r = r;
		this.positions = r.trees.getSourcePositions();
	}

	// start == end means the caret: the statement around it is used.
	public static SourceChange assign(JavaAnalyzer.Result r, int start, int end) {
		return new LocalAssigner(r).run(start, end);
	}

	private int startOf(Tree tree) {
		return (int)positions.getStartPosition(r.unit, tree);
	}

	private int endOf(Tree tree) {
		return (int)positions.getEndPosition(r.unit, tree);
	}

	private SourceChange run(int start, int end) {
		String text = r.text;
		TreePath path;
		if(start == end) {
			path = statementAt(start);
			if(path == null) {
				return SourceChange.refused("Select an expression, or put the cursor in a statement such as a method call.");
			}
		} else {
			while(start < end && Character.isWhitespace(text.charAt(start))) {
				start++;
			}
			while(end > start && (Character.isWhitespace(text.charAt(end - 1)) || text.charAt(end - 1) == ';')) {
				end--;
			}
			path = expression(start, end);
			if(path == null) {
				return SourceChange.refused("Select a complete expression.");
			}
		}
		ExpressionTree expression = (ExpressionTree)path.getLeaf();
		Tree parent = path.getParentPath().getLeaf();
		if(expression instanceof AssignmentTree || expression instanceof CompoundAssignmentTree) {
			return SourceChange.refused("The selection is already an assignment.");
		}
		if(parent instanceof AssignmentTree && ((AssignmentTree)parent).getVariable() == expression
			|| parent instanceof CompoundAssignmentTree && ((CompoundAssignmentTree)parent).getVariable() == expression) {
			return SourceChange.refused("The selection is being assigned to.");
		}
		if(expression instanceof IdentifierTree || expression instanceof MemberSelectTree) {
			Element e = r.trees.getElement(path);
			if(e != null && (e.getKind().isClass() || e.getKind().isInterface() || e.getKind() == ElementKind.PACKAGE || e.getKind() == ElementKind.METHOD)) {
				return SourceChange.refused("Select a complete expression, not just a name in it.");
			}
		}
		TypeMirror type = r.trees.getTypeMirror(path);
		if(type == null || type.getKind() == TypeKind.ERROR) {
			return SourceChange.refused("The type of the selection cannot be worked out. Fix its errors first.");
		}
		if(type.getKind() == TypeKind.VOID) {
			return SourceChange.refused("The selection has no value: the method returns void.");
		}
		if(type.getKind() == TypeKind.NULL) {
			return SourceChange.refused("null has no type to declare a variable with.");
		}

		// the statement the declaration goes before: one that stands directly in a block
		TreePath statement = path;
		while(true) {
			TreePath up = statement.getParentPath();
			if(up == null) {
				return SourceChange.refused("A local variable can only be declared inside a method or initializer.");
			}
			Tree node = statement.getLeaf();
			Tree above = up.getLeaf();
			if(node instanceof StatementTree && (above instanceof BlockTree || above instanceof CaseTree && ((CaseTree)above).getStatements() != null && ((CaseTree)above).getStatements().contains(node))) {
				break;
			}
			if(above instanceof ClassTree || above instanceof MethodTree) {
				return SourceChange.refused("A local variable can only be declared inside a method or initializer.");
			}
			if(above instanceof LambdaExpressionTree) {
				return SourceChange.refused("The selection is in a lambda without a block. Give the lambda a { } body first.");
			}
			if(above instanceof WhileLoopTree && ((WhileLoopTree)above).getCondition() == node
				|| above instanceof DoWhileLoopTree && ((DoWhileLoopTree)above).getCondition() == node
				|| above instanceof ForLoopTree && ((ForLoopTree)above).getCondition() == node) {
				return SourceChange.refused("A loop condition is evaluated every time round, so it cannot move into a variable.");
			}
			boolean initializer = above instanceof ForLoopTree && ((ForLoopTree)above).getInitializer().contains(node);
			if(node instanceof StatementTree && !initializer && !(above instanceof LabeledStatementTree) && !(above instanceof CaseTree)) {
				return SourceChange.refused("Put braces around the statement first.");
			}
			if(above instanceof CaseTree && ((CaseTree)above).getBody() == node) {
				return SourceChange.refused("Put braces around the case body first.");
			}
			statement = up;
		}
		Tree whole = statement.getLeaf();
		boolean isStatement = parent instanceof ExpressionStatementTree && parent == whole;
		if(whole instanceof ExpressionStatementTree) {
			ExpressionTree top = ((ExpressionStatementTree)whole).getExpression();
			if(top instanceof MethodInvocationTree) {
				String called = ((MethodInvocationTree)top).getMethodSelect().toString();
				if(called.equals("super") || called.equals("this")) {
					return SourceChange.refused("Nothing can be declared before a call to another constructor.");
				}
			}
		}
		int from = startOf(expression);
		int to = endOf(expression);
		if(!isStatement && usesLaterVariable(path, startOf(whole))) {
			return SourceChange.refused("The selection uses a variable declared in the same statement.");
		}

		collectEnclosing(path);
		String typeName = render(type, false);
		String name = unique(suggest(expression, type), path);
		String declaration = typeName + " " + name + " = ";
		String result;
		int at;
		if(isStatement) {
			result = text.substring(0, from) + declaration + text.substring(from);
			at = from + typeName.length() + 1;
		} else {
			int insert = startOf(whole);
			int lineStart = insert;
			while(lineStart > 0 && text.charAt(lineStart - 1) != '\n' && text.charAt(lineStart - 1) != '\r') {
				lineStart--;
			}
			String indent = text.substring(lineStart, insert);
			String separator = indent.isBlank() ? LineEndings.of(text) + indent : " ";
			String added = declaration + text.substring(from, to) + ";" + separator;
			result = text.substring(0, insert) + added + text.substring(insert, from) + name + text.substring(to);
			at = insert + typeName.length() + 1;
		}
		for(String qualified : imports.values()) {
			ImportEditor.Edit edit = ImportEditor.addImport(result, qualified, qualified.substring(0, qualified.lastIndexOf('.')));
			if(edit != null) {
				result = ImportEditor.apply(result, edit);
				at += edit.text.length();
			}
		}
		return SourceChange.of(result, at, name.length());
	}

	// the expression covering exactly [start, end), the innermost if several do
	private TreePath expression(int start, int end) {
		TreePath[] found = {null};
		new TreePathScanner<Void, Void>() {
			public Void scan(Tree tree, Void p) {
				if(tree instanceof ExpressionTree && startOf(tree) == start && endOf(tree) == end) {
					found[0] = new TreePath(getCurrentPath(), tree);
				}
				return super.scan(tree, p);
			}
		}.scan(new TreePath(r.unit), null);
		return found[0];
	}

	// the expression of the innermost expression statement around the offset
	private TreePath statementAt(int offset) {
		TreePath[] found = {null};
		new TreePathScanner<Void, Void>() {
			public Void visitExpressionStatement(ExpressionStatementTree node, Void p) {
				if(startOf(node) >= 0 && startOf(node) <= offset && offset <= endOf(node)) {
					found[0] = new TreePath(getCurrentPath(), node.getExpression());
				}
				return super.visitExpressionStatement(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return found[0];
	}

	// whether the expression uses a variable declared in its statement before it (a for variable, say)
	private boolean usesLaterVariable(TreePath expression, int statementStart) {
		int from = startOf(expression.getLeaf());
		boolean[] uses = {false};
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				Element e = r.trees.getElement(getCurrentPath());
				if(e instanceof VariableElement && e.getKind() != ElementKind.FIELD) {
					TreePath declared = r.trees.getPath(e);
					if(declared != null) {
						int at = startOf(declared.getLeaf());
						uses[0] |= at >= statementStart && at < from;
					}
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(expression, null);
		return uses[0];
	}

	private void collectEnclosing(TreePath path) {
		for(TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree && r.trees.getElement(p) instanceof TypeElement) {
				enclosing.add((TypeElement)r.trees.getElement(p));
			}
		}
	}

	// The type as source text. argument: whether it is a type argument, where wildcards may be written.
	private String render(TypeMirror type, boolean argument) {
		if(type.getKind() == TypeKind.ARRAY) {
			return render(((ArrayType)type).getComponentType(), false) + "[]";
		}
		if(type instanceof DeclaredType) {
			DeclaredType declared = (DeclaredType)type;
			TypeElement element = (TypeElement)declared.asElement();
			if(element.getNestingKind() == NestingKind.ANONYMOUS) {
				List<? extends TypeMirror> interfaces = element.getInterfaces();
				return render(interfaces.isEmpty() ? element.getSuperclass() : interfaces.get(0), argument);
			}
			StringBuilder sb = new StringBuilder(nameOf(element));
			if(!declared.getTypeArguments().isEmpty()) {
				sb.append('<');
				for(int i = 0; i < declared.getTypeArguments().size(); i++) {
					sb.append(i > 0 ? ", " : "").append(render(declared.getTypeArguments().get(i), true));
				}
				sb.append('>');
			}
			return sb.toString();
		}
		if(type instanceof WildcardType) {
			WildcardType wildcard = (WildcardType)type;
			if(wildcard.getSuperBound() != null && unnamed(wildcard.getSuperBound())) {
				return "?";
			}
			if(wildcard.getExtendsBound() != null && !unnamed(wildcard.getExtendsBound())) {
				return "? extends " + render(wildcard.getExtendsBound(), false);
			}
			return wildcard.getSuperBound() != null ? "? super " + render(wildcard.getSuperBound(), false) : "?";
		}
		if(type instanceof TypeVariable) {
			TypeVariable variable = (TypeVariable)type;
			String name = variable.asElement().getSimpleName().toString();
			if(SourceVersion.isIdentifier(name)) {
				return name;
			}
			// a captured wildcard, which has no name: written as a wildcard, or as its bound where that is not allowed
			TypeMirror upper = variable.getUpperBound();
			boolean plain = upper.toString().equals("java.lang.Object");
			if(argument) {
				TypeMirror lower = variable.getLowerBound();
				if(lower.getKind() != TypeKind.NULL) {
					return unnamed(lower) ? "?" : "? super " + render(lower, false);
				}
				return plain || upper.toString().contains("capture") ? "?" : "? extends " + render(upper, false);
			}
			return render(upper, false);
		}
		if(type instanceof IntersectionType) {
			return render(((IntersectionType)type).getBounds().get(0), argument);
		}
		if(type.getKind().isPrimitive()) {
			return type.getKind().name().toLowerCase();
		}
		return "var";
	}

	// a captured wildcard, which cannot be written down
	private static boolean unnamed(TypeMirror type) {
		return type instanceof TypeVariable && !SourceVersion.isIdentifier(((TypeVariable)type).asElement().getSimpleName().toString());
	}

	// The shortest name that means the type here, noting the import it needs.
	private String nameOf(TypeElement type) {
		String simple = type.getSimpleName().toString();
		String qualified = type.getQualifiedName().toString();
		if(type.getNestingKind() == NestingKind.LOCAL || enclosing.contains(type)) {
			return simple;
		}
		if(ImportEditor.imports(r.text, false).contains(qualified)) {
			return simple;
		}
		if(type.getEnclosingElement() instanceof TypeElement) {
			TypeElement outer = (TypeElement)type.getEnclosingElement();
			for(TypeElement here : enclosing) {
				// a member of a class around this code, or one it inherits
				if(here.equals(outer) || r.types.isSubtype(r.types.erasure(here.asType()), r.types.erasure(outer.asType()))) {
					return simple;
				}
			}
			return nameOf(outer) + "." + simple;
		}
		int dot = qualified.lastIndexOf('.');
		if(dot < 0) {
			return simple;
		}
		String pkg = qualified.substring(0, dot);
		for(String other : ImportEditor.imports(r.text, false)) {
			if(Names.simple(other).equals(simple)) {
				return qualified;
			}
		}
		for(Tree declared : r.unit.getTypeDecls()) {
			if(declared instanceof ClassTree && ((ClassTree)declared).getSimpleName().contentEquals(simple) && !pkg.equals(ImportEditor.packageOf(r.text))) {
				return qualified;
			}
		}
		String taken = imports.get(simple);
		if(taken != null) {
			return taken.equals(qualified) ? simple : qualified;
		}
		if(!ImportEditor.isVisible(r.text, qualified, pkg)) {
			imports.put(simple, qualified);
		}
		return simple;
	}

	static String suggest(ExpressionTree expression, TypeMirror type) {
		String base = "";
		if(expression instanceof MethodInvocationTree) {
			String method = Names.simple(((MethodInvocationTree)expression).getMethodSelect().toString());
			// getName() is a name and toList() a list; of() and get() say nothing about the value
			base = method.replaceFirst("^(get|is|to|create|new|read|find|load)(?=[A-Z])", "");
			if(base.matches("get|of|valueOf|copyOf|create|build|next|apply|call|read|find|load")) {
				base = "";
			}
		} else if(expression instanceof NewClassTree) {
			base = "";
		} else if(expression instanceof IdentifierTree) {
			base = ((IdentifierTree)expression).getName().toString();
		} else if(expression instanceof MemberSelectTree) {
			base = ((MemberSelectTree)expression).getIdentifier().toString();
		}
		if(base.matches("[A-Z0-9_]+")) {
			base = base.toLowerCase();
		}
		if(base.isEmpty()) {
			base = fromType(type);
		}
		return lowerFirst(base);
	}

	private static String fromType(TypeMirror type) {
		if(type.getKind().isPrimitive()) {
			return type.getKind() == TypeKind.BOOLEAN ? "b" : type.getKind() == TypeKind.INT ? "i" : type.getKind().name().substring(0, 1).toLowerCase();
		}
		if(type.getKind() == TypeKind.ARRAY) {
			TypeMirror of = ((ArrayType)type).getComponentType();
			return of.getKind().isPrimitive() ? "array" : fromType(of) + "s";
		}
		if(type instanceof DeclaredType) {
			TypeElement element = (TypeElement)((DeclaredType)type).asElement();
			if(element.getNestingKind() == NestingKind.ANONYMOUS) {
				return fromType(element.getInterfaces().isEmpty() ? element.getSuperclass() : element.getInterfaces().get(0));
			}
			String name = element.getSimpleName().toString();
			return name.isEmpty() ? "value" : lowerFirst(name);
		}
		return "value";
	}

	// "URL" becomes "url" and "URLReader" "urlReader"
	private static String lowerFirst(String name) {
		int upper = 0;
		while(upper < name.length() && Character.isUpperCase(name.charAt(upper))) {
			upper++;
		}
		if(upper > 1 && upper < name.length()) {
			upper--;
		}
		return name.substring(0, upper).toLowerCase() + name.substring(upper);
	}

	// a name that no variable in the surrounding method, and no field in reach, already has
	private String unique(String base, TreePath path) {
		Set<String> taken = new HashSet<String>();
		TreePath scope = path;
		while(scope.getParentPath() != null && !(scope.getParentPath().getLeaf() instanceof ClassTree)) {
			scope = scope.getParentPath();
		}
		new TreePathScanner<Void, Void>() {
			public Void visitVariable(VariableTree node, Void p) {
				taken.add(node.getName().toString());
				return super.visitVariable(node, p);
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				Element e = r.trees.getElement(getCurrentPath());
				if(e instanceof VariableElement) {
					taken.add(node.getName().toString());
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(scope, null);
		for(TypeElement type : enclosing) {
			for(VariableElement field : ElementFilter.fieldsIn(r.elements.getAllMembers(type))) {
				taken.add(field.getSimpleName().toString());
			}
		}
		if(SourceVersion.isKeyword(base) || !SourceVersion.isIdentifier(base) || base.equals("var")) {
			base = base.equals("class") ? "type" : "value";
		}
		String name = base;
		for(int n = 2; taken.contains(name); n++) {
			name = base + n;
		}
		return name;
	}
}
