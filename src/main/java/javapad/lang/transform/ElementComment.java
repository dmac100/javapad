package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.SourceChange;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.List;

// Source > Generate Element Comment: a Javadoc stub (@param/@return/@throws filled with TODO) over the
// type, field or method at the cursor.
public class ElementComment {
	public static SourceChange add(JavaAnalyzer.Result r, int offset) {
		String text = r.text;
		TreePath found = null;
		Tree leaf = null;
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			Tree t = p.getLeaf();
			if(t instanceof VariableTree && p.getParentPath() != null && p.getParentPath().getLeaf() instanceof ClassTree) {
				found = p;
				leaf = t;
				break;
			}
			if(t instanceof MethodTree || t instanceof ClassTree) {
				found = p;
				leaf = t;
				break;
			}
		}
		if(found == null) {
			return SourceChange.refused("Put the cursor on a type, field or method first.");
		}
		int start = ClassMembers.startOf(r, leaf);
		if(start < 0) {
			return SourceChange.refused("The element at the cursor has no source position.");
		}
		int insertAt = ClassMembers.lineStart(text, start);
		int before = start;
		while(before > 0 && Character.isWhitespace(text.charAt(before - 1))) {
			before--;
		}
		if(before >= 2 && text.charAt(before - 2) == '*' && text.charAt(before - 1) == '/') {
			return SourceChange.refused("The element already has a comment above it.");
		}
		String indent = ClassMembers.indentAt(text, start);
		List<String> lines = new ArrayList<String>();
		lines.add(indent + "/**");
		lines.add(indent + " * TODO");
		List<String> tags = new ArrayList<String>();
		if(leaf instanceof ClassTree) {
			for(com.sun.source.tree.TypeParameterTree tp : ((ClassTree)leaf).getTypeParameters()) {
				tags.add(indent + " * @param <" + tp.getName() + "> TODO");
			}
		} else if(leaf instanceof MethodTree) {
			MethodTree method = (MethodTree)leaf;
			for(com.sun.source.tree.TypeParameterTree tp : method.getTypeParameters()) {
				tags.add(indent + " * @param <" + tp.getName() + "> TODO");
			}
			for(VariableTree param : method.getParameters()) {
				tags.add(indent + " * @param " + param.getName() + " TODO");
			}
			if(method.getReturnType() != null && !method.getName().contentEquals("<init>")) {
				tags.add(indent + " * @return TODO");
			}
			for(Tree thrown : method.getThrows()) {
				String type = text.substring(ClassMembers.startOf(r, thrown), ClassMembers.endOf(r, thrown));
				tags.add(indent + " * @throws " + type + " TODO");
			}
		}
		if(!tags.isEmpty()) {
			lines.add(indent + " *");
			lines.addAll(tags);
		}
		lines.add(indent + " */");
		String nl = LineEndings.of(text);
		StringBuilder doc = new StringBuilder();
		for(String line : lines) {
			doc.append(line).append(nl);
		}
		String result = text.substring(0, insertAt) + doc + text.substring(insertAt);
		int todo = result.indexOf("TODO", insertAt);
		return SourceChange.of(result, todo, 4);
	}
}
