package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LineEndings;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;

// Where a type's members are, what indent they use, and how new members are spliced into its body:
// the shared layout work behind Source > Generate ... and the refactorings that add members.
public class ClassMembers {
	public static int startOf(JavaAnalyzer.Result r, Tree tree) {
		return (int)r.trees.getSourcePositions().getStartPosition(r.unit, tree);
	}

	public static int endOf(JavaAnalyzer.Result r, Tree tree) {
		return (int)r.trees.getSourcePositions().getEndPosition(r.unit, tree);
	}

	// The innermost type enclosing the offset, or null when it is outside any type.
	public static TreePath typeAt(JavaAnalyzer.Result r, int offset) {
		for(TreePath p = r.pathAt(offset); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree) {
				return p;
			}
		}
		return null;
	}

	public static Element element(JavaAnalyzer.Result r, TreePath path) {
		try {
			return r.trees.getElement(path);
		} catch(Exception e) {
			return null;
		}
	}

	// The path of the type with the given qualified name in this file, or null.
	public static TreePath typePathByName(JavaAnalyzer.Result r, String qualified) {
		TreePath[] found = {null};
		new com.sun.source.util.TreePathScanner<Void, Void>() {
			public Void visitClass(ClassTree node, Void p) {
				if(found[0] == null) {
					Element e = element(r, getCurrentPath());
					if(e instanceof javax.lang.model.element.TypeElement
						&& ((javax.lang.model.element.TypeElement)e).getQualifiedName().contentEquals(qualified)) {
						found[0] = getCurrentPath();
					}
				}
				return super.visitClass(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return found[0];
	}

	public static File canonical(File f) {
		try {
			return f.toPath().toRealPath().toFile();
		} catch(IOException e) {
			return f.toPath().toAbsolutePath().normalize().toFile();
		}
	}

	// The key equal to f (by real path) in a contents map keyed by other File objects, or null.
	public static File findIn(Map<File, String> contents, File f) {
		File wanted = canonical(f);
		for(File key : contents.keySet()) {
			if(canonical(key).equals(wanted)) {
				return key;
			}
		}
		return null;
	}

	// The members actually written in the source: attribution adds synthetic ones (the implicit constructor,
	// a record's accessors) whose positions fall outside the type.
	public static List<Tree> sourceMembers(JavaAnalyzer.Result r, ClassTree type) {
		List<Tree> out = new ArrayList<Tree>();
		int open = openBrace(r, type);
		int to = endOf(r, type);
		for(Tree member : type.getMembers()) {
			int start = startOf(r, member);
			if(start > open && start < to) {
				out.add(member);
			}
		}
		return out;
	}

	public static List<VariableTree> fields(JavaAnalyzer.Result r, ClassTree type) {
		List<VariableTree> out = new ArrayList<VariableTree>();
		for(Tree member : sourceMembers(r, type)) {
			if(member instanceof VariableTree) {
				out.add((VariableTree)member);
			}
		}
		return out;
	}

	public static List<MethodTree> methods(JavaAnalyzer.Result r, ClassTree type) {
		List<MethodTree> out = new ArrayList<MethodTree>();
		for(Tree member : sourceMembers(r, type)) {
			if(member instanceof MethodTree) {
				out.add((MethodTree)member);
			}
		}
		return out;
	}

	public static boolean isStatic(VariableTree field) {
		return field.getModifiers() != null && field.getModifiers().getFlags().contains(Modifier.STATIC);
	}

	public static boolean isFinal(VariableTree field) {
		return field.getModifiers() != null && field.getModifiers().getFlags().contains(Modifier.FINAL);
	}

	// name plus erased parameter types, so overloads with the same erasure compare equal
	public static String signature(ExecutableElement m, JavaAnalyzer.Result r) {
		StringBuilder sb = new StringBuilder(m.getSimpleName().toString()).append('(');
		boolean first = true;
		for(VariableElement p : m.getParameters()) {
			if(!first) {
				sb.append(',');
			}
			first = false;
			sb.append(r.types.erasure(p.asType()).toString());
		}
		return sb.append(')').toString();
	}

	// The erased signatures of the methods the type declares itself.
	public static Set<String> signatures(JavaAnalyzer.Result r, TreePath typePath) {
		Set<String> out = new HashSet<String>();
		for(MethodTree method : methods(r, (ClassTree)typePath.getLeaf())) {
			Element e = element(r, new TreePath(typePath, method));
			if(e instanceof ExecutableElement) {
				out.add(signature((ExecutableElement)e, r));
			}
		}
		return out;
	}

	// The offset of a type's opening brace.
	public static int openBrace(JavaAnalyzer.Result r, ClassTree type) {
		String text = r.text;
		int from = startOf(r, type);
		String name = type.getSimpleName().toString();
		int nameAt = text.indexOf(name, from);
		int scan = nameAt >= 0 ? nameAt + name.length() : from;
		boolean[] code = CodeMask.flags(text);
		for(int i = scan; i < text.length(); i++) {
			if(code[i] && text.charAt(i) == '{') {
				return i;
			}
		}
		return -1;
	}

	// The offset of a type's closing brace.
	public static int closeBrace(JavaAnalyzer.Result r, ClassTree type) {
		String text = r.text;
		int at = endOf(r, type) - 1;
		while(at > 0 && Character.isWhitespace(text.charAt(at))) {
			at--;
		}
		return at;
	}

	public static int lineStart(String text, int at) {
		int start = Math.max(0, Math.min(at, text.length()));
		while(start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') {
			start--;
		}
		return start;
	}

	// The indentation (spaces and tabs) at the start of the line holding the offset.
	public static String indentAt(String text, int at) {
		int start = lineStart(text, at);
		int end = start;
		while(end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) {
			end++;
		}
		return text.substring(start, end);
	}

	// The indent new members of the type should use: that of its first member, else its own indent plus a tab.
	public static String memberIndent(JavaAnalyzer.Result r, TreePath typePath) {
		ClassTree type = (ClassTree)typePath.getLeaf();
		List<Tree> members = sourceMembers(r, type);
		if(!members.isEmpty()) {
			return indentAt(r.text, startOf(r, members.get(0)));
		}
		return indentAt(r.text, startOf(r, type)) + "\t";
	}

	// The indent of the line the type declaration starts on.
	public static String typeIndent(JavaAnalyzer.Result r, ClassTree type) {
		return indentAt(r.text, startOf(r, type));
	}

	// Inserts members (each already indented) just before the type's closing brace, separated from what is there.
	public static String insertMembers(String text, JavaAnalyzer.Result r, TreePath typePath, List<String> members) {
		if(members.isEmpty()) {
			return text;
		}
		ClassTree type = (ClassTree)typePath.getLeaf();
		int open = openBrace(r, type);
		int close = closeBrace(r, type);
		if(open < 0 || close < open) {
			return text;
		}
		return insertMembers(text, open, close, typeIndent(r, type), members);
	}

	public static String insertMembers(String text, int open, int close, String typeIndent, List<String> members) {
		String nl = LineEndings.of(text);
		StringBuilder joined = new StringBuilder();
		for(int i = 0; i < members.size(); i++) {
			if(i > 0) {
				joined.append("\n\n");
			}
			joined.append(members.get(i));
		}
		String added = joined.toString().replace("\n", nl);
		String body = text.substring(open + 1, close);
		if(body.trim().isEmpty()) {
			return text.substring(0, open + 1) + nl + added + nl + typeIndent + text.substring(close);
		}
		if(body.endsWith("\n") || body.endsWith("\r")) {
			return text.substring(0, close) + nl + added + nl + text.substring(close);
		}
		return text.substring(0, close) + nl + nl + added + nl + typeIndent + text.substring(close);
	}

	// Inserts one member as the first in the body: after the opening brace, blank line before what follows.
	public static String prependMember(String text, int open, int close, String typeIndent, String member) {
		String nl = LineEndings.of(text);
		String added = member.replace("\n", nl);
		String body = text.substring(open + 1, close);
		if(body.trim().isEmpty()) {
			return text.substring(0, open + 1) + nl + added + nl + typeIndent + text.substring(close);
		}
		String rest = text.substring(open + 1);
		String inserted = nl + added + (rest.startsWith("\n") || rest.startsWith("\r") ? nl : nl + nl);
		return text.substring(0, open + 1) + inserted + rest;
	}

	// The offset of the ';' ending the declaration that starts at or before from, skipping strings and comments.
	public static int statementEnd(String text, int from, int limit) {
		boolean[] code = CodeMask.flags(text);
		int parens = 0;
		int braces = 0;
		int brackets = 0;
		for(int i = from; i < limit && i < text.length(); i++) {
			if(!code[i]) {
				continue;
			}
			char c = text.charAt(i);
			if(c == '(') {
				parens++;
			} else if(c == ')') {
				parens--;
			} else if(c == '{') {
				braces++;
			} else if(c == '}') {
				if(braces == 0) {
					return i;
				}
				braces--;
			} else if(c == '[') {
				brackets++;
			} else if(c == ']') {
				brackets--;
			} else if(c == ';' && parens == 0 && braces == 0 && brackets == 0) {
				return i;
			}
		}
		return limit;
	}

	// The start of a declaration including a Javadoc or block comment directly above it, else its own start.
	public static int withLeadingComment(String text, int start) {
		int at = start;
		while(at > 0 && Character.isWhitespace(text.charAt(at - 1))) {
			at--;
		}
		if(at >= 2 && text.charAt(at - 2) == '*' && text.charAt(at - 1) == '/') {
			int open = text.lastIndexOf("/*", at - 2);
			if(open >= 0) {
				return open;
			}
		}
		return start;
	}

	// The generated members with the file's line endings, ready to splice in.
	public static String withEndings(String text, String snippet) {
		return snippet.replace("\n", LineEndings.of(text));
	}

	// True when the declaration from..to (its terminating ';' included) declares several variables.
	public static boolean declaresSeveral(String text, int from, int to) {
		boolean[] code = CodeMask.flags(text);
		int parens = 0;
		int braces = 0;
		int brackets = 0;
		int angles = 0;
		for(int i = from; i < to && i < text.length(); i++) {
			if(!code[i]) {
				continue;
			}
			char c = text.charAt(i);
			if(c == '(') {
				parens++;
			} else if(c == ')') {
				parens--;
			} else if(c == '{') {
				braces++;
			} else if(c == '}') {
				braces--;
			} else if(c == '[') {
				brackets++;
			} else if(c == ']') {
				brackets--;
			} else if(c == '<') {
				angles++;
			} else if(c == '>') {
				angles = Math.max(0, angles - 1);
			} else if(c == ',' && parens == 0 && braces == 0 && brackets == 0 && angles == 0) {
				return true;
			}
		}
		return false;
	}

	// The range to delete a whole declaration statement: its line when it starts the line, else the statement.
	public static int[] declarationRemoval(String text, int declStart) {
		int start = lineStart(text, declStart);
		int end = statementEnd(text, declStart, text.length());
		if(end < text.length() && text.charAt(end) == ';') {
			end++;
		}
		if(text.substring(start, declStart).trim().isEmpty()) {
			if(end < text.length() && text.charAt(end) == '\r') {
				end++;
				if(end < text.length() && text.charAt(end) == '\n') {
					end++;
				}
			} else if(end < text.length() && text.charAt(end) == '\n') {
				end++;
			}
			return new int[] {start, end};
		}
		return new int[] {declStart, end};
	}
}
