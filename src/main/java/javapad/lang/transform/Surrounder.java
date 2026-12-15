package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.VariableElement;

// Source > Surround With: the selected statements inside try/catch, if, while and friends, Eclipse-style.
public class Surrounder {
	public enum Template {
		TRY_CATCH("Try/Catch (Exception)"),
		TRY_FINALLY("Try/Finally"),
		IF("If"),
		IF_ELSE("If/Else"),
		WHILE("While"),
		DO_WHILE("Do/While");

		public final String label;

		Template(String label) {
			this.label = label;
		}
	}

	public static List<String> labels() {
		List<String> out = new ArrayList<String>();
		for(Template t : Template.values()) {
			out.add(t.label);
		}
		return out;
	}

	public static Template byLabel(String label) {
		for(Template t : Template.values()) {
			if(t.label.equals(label)) {
				return t;
			}
		}
		return null;
	}

	// Why the selection cannot be surrounded, whatever the template, or null when it can
	// (so the caller can report it before asking which template).
	public static String refusal(JavaAnalyzer.Result r, int start, int end) {
		Statements.Found found = Statements.at(r, start, end);
		if(found == null) {
			return "Select whole statements inside a block, or put the cursor in one. Braces may be needed first.";
		}
		String usedAfter = declaredUsedOutside(r, found, found.start(r), found.end(r));
		if(usedAfter != null) {
			return "The selection declares '" + usedAfter + "', which is used after it; surrounding would take it out of scope.";
		}
		return null;
	}

	public static SourceChange surround(JavaAnalyzer.Result r, int start, int end, Template template) {
		if(template == null) {
			return SourceChange.refused("Choose what to surround the selection with.");
		}
		String refusal = refusal(r, start, end);
		if(refusal != null) {
			return SourceChange.refused(refusal);
		}
		String text = r.text;
		Statements.Found found = Statements.at(r, start, end);
		int from = found.start(r);
		int to = found.end(r);
		int lineStart = ClassMembers.lineStart(text, from);
		String beforeOnLine = text.substring(lineStart, from);
		String baseIndent = beforeOnLine.trim().isEmpty() ? beforeOnLine : "";
		String body = text.substring(from, to).replace("\r\n", "\n").replace('\r', '\n');
		String[] bodyLines = body.split("\n", -1);
		StringBuilder indented = new StringBuilder();
		for(int i = 0; i < bodyLines.length; i++) {
			if(i > 0) {
				indented.append('\n');
			}
			if(i == 0) {
				indented.append(baseIndent).append('\t').append(bodyLines[i]);
			} else if(!bodyLines[i].trim().isEmpty()) {
				indented.append('\t').append(bodyLines[i]);
			} else {
				indented.append(bodyLines[i].trim());
			}
		}
		String header;
		StringBuilder footer = new StringBuilder();
		String selectWhat = null;
		switch(template) {
			case TRY_CATCH:
				header = "try {";
				footer.append(baseIndent).append("} catch(Exception e) {\n");
				footer.append(baseIndent).append("\t// TODO Auto-generated catch block\n");
				footer.append(baseIndent).append("\te.printStackTrace();\n");
				footer.append(baseIndent).append('}');
				selectWhat = "Exception";
				break;
			case TRY_FINALLY:
				header = "try {";
				footer.append(baseIndent).append("} finally {\n");
				footer.append(baseIndent).append("\t// TODO\n");
				footer.append(baseIndent).append('}');
				break;
			case IF:
				header = "if(true) {";
				footer.append(baseIndent).append('}');
				selectWhat = "true";
				break;
			case IF_ELSE:
				header = "if(true) {";
				footer.append(baseIndent).append("} else {\n");
				footer.append(baseIndent).append("\t// TODO\n");
				footer.append(baseIndent).append('}');
				selectWhat = "true";
				break;
			case WHILE:
				header = "while(true) {";
				footer.append(baseIndent).append('}');
				selectWhat = "true";
				break;
			default:
				header = "do {";
				footer.append(baseIndent).append("} while(true);");
				selectWhat = "true";
				break;
		}
		String segment = header + "\n" + indented + "\n" + footer;
		String converted = ClassMembers.withEndings(text, segment);
		String result = text.substring(0, from) + converted + text.substring(to);
		int select = from;
		if(selectWhat != null) {
			int at = converted.indexOf(selectWhat);
			select = at < 0 ? from : from + at;
		} else {
			select = from + converted.indexOf(header);
		}
		return SourceChange.of(result, select, selectWhat == null ? 0 : selectWhat.length());
	}

	// A local declared in the selection that code after it still uses, or null.
	static String declaredUsedOutside(JavaAnalyzer.Result r, Statements.Found found, int from, int to) {
		Set<Element> declared = new HashSet<Element>();
		List<String> names = new ArrayList<String>();
		for(StatementTree statement : found.statements) {
			new TreePathScanner<Void, Void>() {
				public Void visitVariable(VariableTree node, Void p) {
					Element e = null;
					try {
						e = r.trees.getElement(getCurrentPath());
					} catch(Exception ex) {
						// unresolved: not a declaration we can reason about
					}
					if(e instanceof VariableElement) {
						declared.add(e);
						names.add(node.getName().toString());
					}
					return super.visitVariable(node, p);
				}
			}.scan(new TreePath(found.blockPath, statement), null);
		}
		if(declared.isEmpty()) {
			return null;
		}
		String[] hit = {null};
		new TreePathScanner<Void, Void>() {
			void check(TreePath path) {
				Element e = null;
				try {
					e = r.trees.getElement(path);
				} catch(Exception ex) {
					return;
				}
				if(e == null || !declared.contains(e)) {
					return;
				}
				Tree leaf = path.getLeaf();
				int at = leaf instanceof MemberSelectTree
					? (int)r.trees.getSourcePositions().getEndPosition(r.unit, leaf) - ((MemberSelectTree)leaf).getIdentifier().length()
					: ClassMembers.startOf(r, leaf);
				if(at < from || at > to) {
					// a visitVariable for the declaration itself is inside, so anything outside is a use after
					if(!(leaf instanceof VariableTree)) {
						hit[0] = e.getSimpleName().toString();
					}
				}
			}

			public Void visitIdentifier(IdentifierTree node, Void p) {
				check(getCurrentPath());
				return super.visitIdentifier(node, p);
			}

			public Void visitMemberSelect(MemberSelectTree node, Void p) {
				check(getCurrentPath());
				return super.visitMemberSelect(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return hit[0];
	}
}
