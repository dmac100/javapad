package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.List;

// The consecutive block statements a selection covers (or the statement at the caret), and the expression a
// selection covers exactly: what Surround With, Extract Method and the expression refactorings work on.
public class Statements {
	public static class Found {
		public TreePath blockPath;
		public BlockTree block;
		public final List<StatementTree> statements = new ArrayList<StatementTree>();

		public int start(JavaAnalyzer.Result r) {
			return ClassMembers.startOf(r, statements.get(0));
		}

		public int end(JavaAnalyzer.Result r) {
			return ClassMembers.endOf(r, statements.get(statements.size() - 1));
		}
	}

	// The statements a trimmed [start, end) selection spans exactly, in their block; with start == end, the
	// innermost statement at the caret. Null when the selection is not whole statements in a block.
	public static Found at(JavaAnalyzer.Result r, int start, int end) {
		String text = r.text;
		while(start < end && Character.isWhitespace(text.charAt(start))) {
			start++;
		}
		while(end > start && Character.isWhitespace(text.charAt(end - 1))) {
			end--;
		}
		List<Found> blocks = new ArrayList<Found>();
		new TreePathScanner<Void, Void>() {
			public Void visitBlock(BlockTree node, Void p) {
				Found found = new Found();
				found.blockPath = new TreePath(getCurrentPath(), node);
				found.block = node;
				for(StatementTree s : node.getStatements()) {
					found.statements.add(s);
				}
				blocks.add(found);
				return super.visitBlock(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		if(start == end) {
			Found best = null;
			int bestSpan = Integer.MAX_VALUE;
			for(Found block : blocks) {
				for(StatementTree s : block.statements) {
					int from = ClassMembers.startOf(r, s);
					int to = ClassMembers.endOf(r, s);
					if(from >= 0 && from <= start && start <= to && to - from < bestSpan) {
						best = single(block, s);
						bestSpan = to - from;
					}
				}
			}
			return best;
		}
		for(Found block : blocks) {
			List<? extends StatementTree> all = block.block.getStatements();
			for(int i = 0; i < all.size(); i++) {
				if(ClassMembers.startOf(r, all.get(i)) != start) {
					continue;
				}
				Found found = new Found();
				found.blockPath = block.blockPath;
				found.block = block.block;
				for(int j = i; j < all.size(); j++) {
					found.statements.add(all.get(j));
					if(ClassMembers.endOf(r, all.get(j)) == end) {
						return found;
					}
					if(ClassMembers.endOf(r, all.get(j)) > end) {
						break;
					}
				}
			}
		}
		return null;
	}

	private static Found single(Found block, StatementTree statement) {
		Found found = new Found();
		found.blockPath = block.blockPath;
		found.block = block.block;
		found.statements.add(statement);
		return found;
	}

	// The expression covering exactly [start, end) (whitespace and a trailing ';' aside), the innermost if several do.
	public static TreePath expression(JavaAnalyzer.Result r, int start, int end) {
		String text = r.text;
		while(start < end && Character.isWhitespace(text.charAt(start))) {
			start++;
		}
		while(end > start && (Character.isWhitespace(text.charAt(end - 1)) || text.charAt(end - 1) == ';')) {
			end--;
		}
		int from = start;
		int to = end;
		TreePath[] found = {null};
		new TreePathScanner<Void, Void>() {
			public Void scan(Tree tree, Void p) {
				if(tree instanceof ExpressionTree && ClassMembers.startOf(r, tree) == from && ClassMembers.endOf(r, tree) == to) {
					found[0] = new TreePath(getCurrentPath(), tree);
				}
				return super.scan(tree, p);
			}
		}.scan(new TreePath(r.unit), null);
		return found[0];
	}

	// The enclosing method or constructor path of a path, or null.
	public static TreePath enclosingMethod(TreePath path) {
		for(TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof com.sun.source.tree.MethodTree) {
				return p;
			}
		}
		return null;
	}

	// The enclosing class path of a path, or null.
	public static TreePath enclosingClass(TreePath path) {
		for(TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof com.sun.source.tree.ClassTree) {
				return p;
			}
		}
		return null;
	}
}
