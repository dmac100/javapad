package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import javapad.lang.SourceChange;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.element.Modifier;

// Source > Sort Members: static fields, fields, constructors, methods, then nested types, alphabetical
// within a kind. The comment above a member moves with it.
public class MemberSorter {
	static class Block {
		String text;
		int rank;
		String name;
		int index;
	}

	public static SourceChange sort(JavaAnalyzer.Result r, int offset) {
		String text = r.text;
		TreePath typePath = ClassMembers.typeAt(r, offset);
		if(typePath == null) {
			return SourceChange.refused("Put the cursor inside a type first.");
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		if(type.getKind() == Tree.Kind.ENUM) {
			return SourceChange.refused("The constants of an enum cannot be sorted.");
		}
		if(type.getKind() == Tree.Kind.RECORD) {
			return SourceChange.refused("The components of a record keep the order they are declared in.");
		}
		List<Tree> members = ClassMembers.sourceMembers(r, type);
		if(members.size() < 2) {
			return SourceChange.refused("The type has fewer than two members to sort.");
		}
		int open = ClassMembers.openBrace(r, type);
		int close = ClassMembers.closeBrace(r, type);
		if(open < 0 || close < open) {
			return SourceChange.refused("The type body could not be found.");
		}
		String memberIndent = ClassMembers.memberIndent(r, typePath);
		List<Block> blocks = new ArrayList<Block>();
		int previousEnd = open + 1;
		for(int i = 0; i < members.size(); i++) {
			Tree member = members.get(i);
			int from = previousEnd;
			int to = ClassMembers.endOf(r, member);
			while(from < to && Character.isWhitespace(text.charAt(from))) {
				from++;
			}
			String core = text.substring(from, to);
			Block block = new Block();
			block.text = reindent(core, ClassMembers.indentAt(text, from), memberIndent);
			block.rank = rank(member, type.getKind());
			block.name = name(member);
			block.index = i;
			blocks.add(block);
			previousEnd = to;
		}
		String trailing = text.substring(previousEnd, close);
		List<Block> sorted = new ArrayList<Block>(blocks);
		sorted.sort((a, b) -> {
			int byRank = Integer.compare(a.rank, b.rank);
			if(byRank != 0) {
				return byRank;
			}
			int byName = a.name.compareToIgnoreCase(b.name);
			return byName != 0 ? byName : Integer.compare(a.index, b.index);
		});
		StringBuilder body = new StringBuilder();
		for(int i = 0; i < sorted.size(); i++) {
			if(i > 0) {
				body.append("\n\n");
			}
			body.append(sorted.get(i).text);
		}
		String nl = LineEndings.of(text);
		String middle = ("\n" + body.toString()).replace("\n", nl);
		String result = text.substring(0, open + 1) + middle + trailing + text.substring(close);
		int nameAt = result.indexOf(type.getSimpleName().toString(), ClassMembers.startOf(r, type));
		return SourceChange.of(result, Math.max(0, nameAt), type.getSimpleName().length());
	}

	// Drops the indent the member was written with and puts the type's member indent in its place.
	static String reindent(String core, String fromIndent, String toIndent) {
		String normalized = core.replace("\r\n", "\n").replace('\r', '\n');
		String[] lines = normalized.split("\n", -1);
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < lines.length; i++) {
			String line = lines[i];
			if(i > 0 && line.startsWith(fromIndent)) {
				line = line.substring(fromIndent.length());
			}
			if(i == 0 && line.startsWith(fromIndent)) {
				line = line.substring(fromIndent.length());
			}
			if(i > 0) {
				sb.append('\n');
			}
			if(line.trim().isEmpty()) {
				sb.append(line.trim());
			} else {
				sb.append(toIndent).append(line);
			}
		}
		return sb.toString();
	}

	static int rank(Tree member, Tree.Kind typeKind) {
		if(member instanceof VariableTree) {
			boolean statik = ((VariableTree)member).getModifiers() != null && ((VariableTree)member).getModifiers().getFlags().contains(Modifier.STATIC);
			return statik ? 0 : 1;
		}
		if(member instanceof BlockTree) {
			return ((BlockTree)member).isStatic() ? 0 : 1;
		}
		if(member instanceof MethodTree) {
			return ((MethodTree)member).getName().contentEquals("<init>") ? 2 : 3;
		}
		if(member instanceof ClassTree) {
			return 4;
		}
		return 5;
	}

	static String name(Tree member) {
		if(member instanceof VariableTree) {
			return ((VariableTree)member).getName().toString();
		}
		if(member instanceof MethodTree) {
			String name = ((MethodTree)member).getName().toString();
			return name.equals("<init>") ? "" : name;
		}
		if(member instanceof ClassTree) {
			return ((ClassTree)member).getSimpleName().toString();
		}
		return "";
	}
}
