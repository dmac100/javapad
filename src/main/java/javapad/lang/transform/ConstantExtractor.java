package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeMirror;

// Refactor > Extract Constant: a compile-time constant expression becomes a private static final field
// at the top of its type, and the selection refers to it (Eclipse replaces further occurrences on request;
// here only the selected one is replaced).
public class ConstantExtractor {
	static class Checked {
		String error;
		TreePath path;
		ExpressionTree expr;
		TypeMirror type;
		TreePath classPath;
		ClassTree typeTree;
	}

	// The selection's expression and type, when it can become a constant (the name itself is checked by extract).
	static Checked check(JavaAnalyzer.Result r, int start, int end) {
		Checked checked = new Checked();
		TreePath path = Statements.expression(r, start, end);
		if(path == null) {
			checked.error = "Select a complete expression to make a constant from.";
			return checked;
		}
		ExpressionTree expr = (ExpressionTree)path.getLeaf();
		if(expr instanceof AssignmentTree || expr instanceof CompoundAssignmentTree || expr instanceof UnaryTree) {
			checked.error = "An assignment cannot become a constant.";
			return checked;
		}
		if(!isConstant(r, path)) {
			checked.error = "The selection is not a compile-time constant (a literal, a constant expression, or a reference to one).";
			return checked;
		}
		TypeMirror type = null;
		try {
			type = r.trees.getTypeMirror(path);
		} catch(Exception e) {
			type = null;
		}
		if(type == null || type.getKind() == javax.lang.model.type.TypeKind.ERROR || type.getKind() == javax.lang.model.type.TypeKind.VOID) {
			checked.error = "The type of the selection cannot be worked out.";
			return checked;
		}
		TreePath classPath = Statements.enclosingClass(path);
		if(classPath == null) {
			checked.error = "The selection is not inside a type.";
			return checked;
		}
		ClassTree typeTree = (ClassTree)classPath.getLeaf();
		Tree.Kind kind = typeTree.getKind();
		if(kind == Tree.Kind.ENUM || kind == Tree.Kind.INTERFACE || kind == Tree.Kind.ANNOTATION_TYPE || kind == Tree.Kind.RECORD) {
			checked.error = "A constant cannot be extracted into a " + Generation.kindName(kind) + ".";
			return checked;
		}
		checked.path = path;
		checked.expr = expr;
		checked.type = type;
		checked.classPath = classPath;
		checked.typeTree = typeTree;
		return checked;
	}

	// Why the selection cannot become a constant, or null when it can (so the caller can report it before asking for a name).
	public static String refusal(JavaAnalyzer.Result r, int start, int end) {
		return check(r, start, end).error;
	}

	public static SourceChange extract(JavaAnalyzer.Result r, int start, int end, String name) {
		if(name == null || !SourceVersion.isIdentifier(name) || SourceVersion.isKeyword(name)) {
			return SourceChange.refused("'" + name + "' is not a valid field name.");
		}
		Checked checked = check(r, start, end);
		if(checked.error != null) {
			return SourceChange.refused(checked.error);
		}
		TreePath classPath = checked.classPath;
		ClassTree typeTree = checked.typeTree;
		ExpressionTree expr = checked.expr;
		TypeMirror type = checked.type;
		for(VariableTree field : ClassMembers.fields(r, typeTree)) {
			if(field.getName().contentEquals(name)) {
				return SourceChange.refused("The type already has a field '" + name + "'.");
			}
		}
		String text = r.text;
		SourceTypes types = new SourceTypes(r, SourceTypes.enclosingTypes(r, classPath));
		String typeText = types.render(type);
		String exprText = text.substring(ClassMembers.startOf(r, expr), ClassMembers.endOf(r, expr));
		String memberIndent = ClassMembers.memberIndent(r, classPath);
		String snippet = memberIndent + "private static final " + typeText + " " + name + " = " + exprText + ";";
		int open = ClassMembers.openBrace(r, typeTree);
		int close = ClassMembers.closeBrace(r, typeTree);
		int deltaOpen = types.importDelta(text, open);
		int deltaExpr = types.importDelta(text, ClassMembers.startOf(r, expr));
		String imported = types.applyImports(text);
		String withField = ClassMembers.prependMember(imported, open + deltaOpen, close + deltaOpen, ClassMembers.typeIndent(r, typeTree), snippet);
		int shift = withField.length() - imported.length();
		int exprAt = ClassMembers.startOf(r, expr) + deltaExpr + shift;
		String result = withField.substring(0, exprAt) + name + withField.substring(exprAt + exprText.length());
		int at = result.indexOf(ClassMembers.withEndings(text, snippet));
		int select = at < 0 ? exprAt : at + snippet.indexOf(" " + name + " =") + 1;
		return SourceChange.of(result, select, name.length());
	}

	// A compile-time constant expression: a literal, a constant variable, or those combined.
	static boolean isConstant(JavaAnalyzer.Result r, TreePath path) {
		Tree leaf = path.getLeaf();
		if(leaf instanceof LiteralTree) {
			return ((LiteralTree)leaf).getValue() != null;
		}
		if(leaf instanceof IdentifierTree || leaf instanceof MemberSelectTree) {
			try {
				Element e = r.trees.getElement(path);
				return e instanceof VariableElement && ((VariableElement)e).getConstantValue() != null;
			} catch(Exception ex) {
				return false;
			}
		}
		if(leaf instanceof BinaryTree) {
			BinaryTree binary = (BinaryTree)leaf;
			return isConstant(r, new TreePath(path, binary.getLeftOperand())) && isConstant(r, new TreePath(path, binary.getRightOperand()));
		}
		if(leaf instanceof UnaryTree) {
			Tree.Kind kind = leaf.getKind();
			if(kind == Tree.Kind.UNARY_PLUS || kind == Tree.Kind.UNARY_MINUS || kind == Tree.Kind.LOGICAL_COMPLEMENT || kind == Tree.Kind.BITWISE_COMPLEMENT) {
				return isConstant(r, new TreePath(path, ((UnaryTree)leaf).getExpression()));
			}
			return false;
		}
		if(leaf instanceof ConditionalExpressionTree) {
			ConditionalExpressionTree conditional = (ConditionalExpressionTree)leaf;
			return isConstant(r, new TreePath(path, conditional.getCondition()))
				&& isConstant(r, new TreePath(path, conditional.getTrueExpression()))
				&& isConstant(r, new TreePath(path, conditional.getFalseExpression()));
		}
		if(leaf instanceof ParenthesizedTree) {
			return isConstant(r, new TreePath(path, ((ParenthesizedTree)leaf).getExpression()));
		}
		if(leaf instanceof TypeCastTree) {
			return isConstant(r, new TreePath(path, ((TypeCastTree)leaf).getExpression()));
		}
		return false;
	}
}
