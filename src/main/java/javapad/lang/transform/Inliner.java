package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.Navigator;
import javapad.lang.SourceChange;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.ConditionalExpressionTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeCastTree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.VariableElement;

// Refactor > Inline Local Variable: replaces every use of a local with its initializer and deletes the
// declaration, refusing where that would evaluate the initializer more often or capture it.
public class Inliner {
	public static SourceChange inline(JavaAnalyzer.Result r, int offset) {
		Element found = Navigator.elementAt(r, offset);
		if(!(found instanceof VariableElement)) {
			return SourceChange.refused("Put the cursor on a local variable to inline it.");
		}
		VariableElement variable = (VariableElement)found;
		if(variable.getKind() == ElementKind.FIELD) {
			return SourceChange.refused("That is a field, not a local variable.");
		}
		if(variable.getKind() != ElementKind.LOCAL_VARIABLE) {
			return SourceChange.refused("Only a local variable can be inlined; a parameter has no initializer to inline.");
		}
		TreePath declPath;
		try {
			declPath = r.trees.getPath(variable);
		} catch(Exception e) {
			declPath = null;
		}
		if(declPath == null || declPath.getCompilationUnit() != r.unit) {
			return SourceChange.refused("The variable is not declared in this file.");
		}
		VariableTree decl = (VariableTree)declPath.getLeaf();
		if(decl.getInitializer() == null) {
			return SourceChange.refused("The variable has no initializer at its declaration to inline.");
		}
		Tree parent = declPath.getParentPath() == null ? null : declPath.getParentPath().getLeaf();
		if(!(parent instanceof BlockTree)) {
			return SourceChange.refused("The variable is not declared in a block (a for loop or catch parameter, say).");
		}
		String refusal = scan(r, variable, declPath);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		List<int[]> uses = new ArrayList<int[]>();
		collectUses(r, variable, uses);
		ExpressionTree init = decl.getInitializer();
		if(uses.size() > 1 && !pure(r, init)) {
			return SourceChange.refused("Inlining would evaluate the initializer at every use; it is not a simple value. Use it once, or leave the variable.");
		}
		String text = r.text;
		String initText = text.substring(ClassMembers.startOf(r, init), ClassMembers.endOf(r, init));
		String replacement = needsParens(init) ? "(" + initText + ")" : initText;
		int declStart = ClassMembers.startOf(r, decl);
		int stmtEnd = ClassMembers.statementEnd(text, declStart, text.length());
		if(ClassMembers.declaresSeveral(text, declStart, stmtEnd + 1)) {
			return SourceChange.refused("The declaration declares several variables; split it first.");
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		for(int[] use : uses) {
			edits.add(new Edits.Edit(use[0], use[1], replacement));
		}
		int[] removal = ClassMembers.declarationRemoval(text, declStart);
		edits.add(new Edits.Edit(removal[0], removal[1], ""));
		String result = Edits.apply(text, edits);
		int select;
		if(uses.isEmpty()) {
			select = removal[0];
		} else {
			select = Edits.map(edits, uses.get(0)[0]) + (needsParens(init) ? 1 : 0);
		}
		return SourceChange.of(result, select, Math.max(0, Math.min(initText.length(), result.length() - select)));
	}

	// Why the variable cannot be inlined, or null: assigned again, captured, or updated with ++/--.
	static String scan(JavaAnalyzer.Result r, VariableElement variable, TreePath declPath) {
		String[] refusal = {null};
		Tree block = declPath.getParentPath().getLeaf();
		new TreePathScanner<Void, Void>() {
			boolean isVariable(TreePath p) {
				try {
					Element e = r.trees.getElement(p);
					return variable.equals(e);
				} catch(Exception ex) {
					return false;
				}
			}

			void captured(TreePath p) {
				for(TreePath up = p; up != null && up.getLeaf() != block; up = up.getParentPath()) {
					Tree leaf = up.getLeaf();
					if(leaf instanceof LambdaExpressionTree || leaf instanceof ClassTree) {
						refusal[0] = "The variable is captured by a lambda or a nested class.";
						return;
					}
				}
			}

			public Void visitAssignment(AssignmentTree node, Void p) {
				if(refusal[0] == null && node.getVariable() instanceof IdentifierTree && isVariable(new TreePath(getCurrentPath(), node.getVariable()))) {
					refusal[0] = "The variable is assigned to again; inline only a variable that keeps its first value.";
				}
				return super.visitAssignment(node, p);
			}

			public Void visitCompoundAssignment(CompoundAssignmentTree node, Void p) {
				if(refusal[0] == null && node.getVariable() instanceof IdentifierTree && isVariable(new TreePath(getCurrentPath(), node.getVariable()))) {
					refusal[0] = "The variable is assigned to again; inline only a variable that keeps its first value.";
				}
				return super.visitCompoundAssignment(node, p);
			}

			public Void visitUnary(UnaryTree node, Void p) {
				if(refusal[0] == null && node.getExpression() instanceof IdentifierTree && isVariable(new TreePath(getCurrentPath(), node.getExpression()))) {
					refusal[0] = "The variable is updated with ++ or --.";
				}
				return super.visitUnary(node, p);
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				if(refusal[0] == null && node.getName().contentEquals(variable.getSimpleName()) && isVariable(getCurrentPath())) {
					captured(getCurrentPath());
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return refusal[0];
	}

	static void collectUses(JavaAnalyzer.Result r, VariableElement variable, List<int[]> uses) {
		new TreePathScanner<Void, Void>() {
			public Void visitIdentifier(IdentifierTree node, Void p) {
				try {
					Element e = r.trees.getElement(getCurrentPath());
					if(variable.equals(e)) {
						int at = ClassMembers.startOf(r, node);
						uses.add(new int[] {at, at + node.getName().length()});
					}
				} catch(Exception ex) {
					// unresolved names are not this variable
				}
				return super.visitIdentifier(node, p);
			}
		}.scan(new TreePath(r.unit), null);
	}

	static boolean needsParens(ExpressionTree init) {
		if(init instanceof BinaryTree || init instanceof ConditionalExpressionTree) {
			return true;
		}
		if(init instanceof UnaryTree) {
			Tree.Kind kind = init.getKind();
			return kind == Tree.Kind.UNARY_PLUS || kind == Tree.Kind.UNARY_MINUS || kind == Tree.Kind.LOGICAL_COMPLEMENT || kind == Tree.Kind.BITWISE_COMPLEMENT;
		}
		return init instanceof LambdaExpressionTree || init instanceof AssignmentTree;
	}

	// Whether evaluating the expression again at every use would mean the same thing.
	static boolean pure(JavaAnalyzer.Result r, ExpressionTree e) {
		if(e instanceof LiteralTree) {
			return true;
		}
		if(e instanceof IdentifierTree) {
			try {
				TreePath path = r.pathAt(ClassMembers.startOf(r, e));
				Element el = r.trees.getElement(path);
				return el instanceof VariableElement;
			} catch(Exception ex) {
				return false;
			}
		}
		if(e instanceof MemberSelectTree) {
			MemberSelectTree select = (MemberSelectTree)e;
			Tree base = select.getExpression();
			if(base instanceof IdentifierTree) {
				try {
					TreePath path = new TreePath(r.pathAt(ClassMembers.startOf(r, select)), base);
					Element el = r.trees.getElement(path);
					if(el != null && el.getKind().isClass()) {
						return true;
					}
				} catch(Exception ex) {
					// fall through to the expression check
				}
			}
			return pure(r, select.getExpression());
		}
		if(e instanceof ParenthesizedTree) {
			return pure(r, ((ParenthesizedTree)e).getExpression());
		}
		if(e instanceof UnaryTree) {
			Tree.Kind kind = e.getKind();
			if(kind == Tree.Kind.UNARY_PLUS || kind == Tree.Kind.UNARY_MINUS || kind == Tree.Kind.LOGICAL_COMPLEMENT || kind == Tree.Kind.BITWISE_COMPLEMENT) {
				return pure(r, ((UnaryTree)e).getExpression());
			}
			return false;
		}
		if(e instanceof BinaryTree) {
			BinaryTree binary = (BinaryTree)e;
			return pure(r, binary.getLeftOperand()) && pure(r, binary.getRightOperand());
		}
		if(e instanceof ConditionalExpressionTree) {
			ConditionalExpressionTree conditional = (ConditionalExpressionTree)e;
			return pure(r, conditional.getCondition()) && pure(r, conditional.getTrueExpression()) && pure(r, conditional.getFalseExpression());
		}
		if(e instanceof TypeCastTree) {
			return pure(r, ((TypeCastTree)e).getExpression());
		}
		return false;
	}
}
