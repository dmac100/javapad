package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Source > Externalize Strings: string literals in the selection (or the one at the cursor) move into a
// .properties file beside the source file, named for its top-level type, and are replaced by
// ResourceBundle.getBundle("<bundle>").getString("<key>") calls. Source > Find Broken Externalized
// Strings reports getString keys that have no entry in their bundle's properties file.
public class Externalizer {
	public static class Literal {
		public int start;
		public int end;
		public String value;
		public String label;
		public String suggestedKey;
	}

	public static class Plan {
		public String error;
		public final List<Literal> literals = new ArrayList<Literal>();
		public String bundleName;
		public String propertiesFileName;
	}

	public static class Result {
		public SourceChange change;
		public final Map<String, String> entries = new LinkedHashMap<String, String>();
	}

	public static class Broken {
		public String label;
		public int line;
		public String key;
	}

	// The string literals a selection covers (or the literal at the caret), with the bundle they belong to.
	public static Plan planLiterals(JavaAnalyzer.Result r, int start, int end) {
		Plan plan = new Plan();
		String text = r.text;
		List<TreePath> paths = new ArrayList<TreePath>();
		if(start == end) {
			TreePath found = null;
			for(TreePath p = r.pathAt(start); p != null; p = p.getParentPath()) {
				if(p.getLeaf() instanceof LiteralTree) {
					found = p;
					break;
				}
			}
			if(found != null && !excluded(r, found)) {
				paths.add(found);
			}
			if(paths.isEmpty()) {
				plan.error = "Put the cursor on a string literal, or select code containing string literals.";
				return plan;
			}
		} else {
			int from = start;
			int to = end;
			while(from < to && Character.isWhitespace(text.charAt(from))) {
				from++;
			}
			while(to > from && Character.isWhitespace(text.charAt(to - 1))) {
				to--;
			}
			int lo = from;
			int hi = to;
			new TreePathScanner<Void, Void>() {
				public Void visitLiteral(LiteralTree node, Void p) {
					int at = ClassMembers.startOf(r, node);
					int endAt = ClassMembers.endOf(r, node);
					if(at >= lo && endAt <= hi && !excluded(r, getCurrentPath())) {
						paths.add(new TreePath(getCurrentPath(), node));
					}
					return super.visitLiteral(node, p);
				}
			}.scan(new TreePath(r.unit), null);
			if(paths.isEmpty()) {
				plan.error = "The selection contains no string literal that can be externalized.";
				return plan;
			}
		}
		TreePath topClass = null;
		for(TreePath p = paths.get(0); p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree && ((ClassTree)p.getLeaf()).getSimpleName().length() > 0) {
				topClass = p;
			}
		}
		if(topClass == null) {
			plan.error = "The literals are not inside a type, so there is no properties file to put them in.";
			return plan;
		}
		String topSimple = ((ClassTree)topClass.getLeaf()).getSimpleName().toString();
		String pkg = ImportEditor.packageOf(text);
		plan.bundleName = pkg.isEmpty() ? topSimple : pkg + "." + topSimple;
		plan.propertiesFileName = topSimple + ".properties";
		Set<String> usedKeys = new HashSet<String>();
		for(TreePath path : paths) {
			LiteralTree literal = (LiteralTree)path.getLeaf();
			Literal entry = new Literal();
			entry.start = ClassMembers.startOf(r, literal);
			entry.end = ClassMembers.endOf(r, literal);
			entry.value = String.valueOf(literal.getValue());
			entry.label = "\"" + entry.value.replace("\n", "\\n") + "\"";
			if(entry.label.length() > 62) {
				entry.label = entry.label.substring(0, 59) + "...\"";
			}
			entry.suggestedKey = uniqueKey(slug(entry.value), usedKeys);
			plan.literals.add(entry);
		}
		return plan;
	}

	// whether a literal cannot be replaced by a method call (text block, annotation argument, case label)
	static boolean excluded(JavaAnalyzer.Result r, TreePath path) {
		Tree leaf = path.getLeaf();
		if(!(leaf instanceof LiteralTree)) {
			return true;
		}
		String source = r.text.substring(ClassMembers.startOf(r, leaf), ClassMembers.endOf(r, leaf));
		if(source.startsWith("\"\"\"")) {
			return true;
		}
		for(TreePath p = path; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof AnnotationTree) {
				return true;
			}
			if(p.getLeaf() instanceof CaseTree && ((CaseTree)p.getLeaf()).getExpressions().contains(leaf)) {
				return true;
			}
		}
		return false;
	}

	public static String slug(String value) {
		StringBuilder sb = new StringBuilder();
		for(char c : value.toLowerCase().toCharArray()) {
			if((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
				sb.append(c);
			} else if(sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
				sb.append('_');
			}
			if(sb.length() >= 24) {
				break;
			}
		}
		while(sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') {
			sb.deleteCharAt(sb.length() - 1);
		}
		return sb.length() == 0 ? "string" : sb.toString();
	}

	public static String uniqueKey(String base, Set<String> used) {
		String key = base;
		for(int n = 2; !used.add(key); n++) {
			key = base + "_" + n;
		}
		return key;
	}

	// Replaces the picked literals (by index into the plan's literals) with bundle lookups under the given keys.
	// existingKeys are the keys already in the properties file, so auto-picked keys never collide with them;
	// entries holds the new key/value pairs to write (keys already present with the same value are reused).
	public static Result externalize(JavaAnalyzer.Result r, Plan plan, List<Integer> pickedIndexes, List<String> keys, Set<String> existingKeys) {
		Result out = new Result();
		if(pickedIndexes == null || pickedIndexes.isEmpty() || keys == null || keys.size() != pickedIndexes.size()) {
			out.change = SourceChange.refused("Pick at least one string to externalize.");
			return out;
		}
		List<Edits.Edit> edits = new ArrayList<Edits.Edit>();
		Set<String> used = new HashSet<String>(existingKeys == null ? new HashSet<String>() : existingKeys);
		for(int i = 0; i < pickedIndexes.size(); i++) {
			Literal literal = plan.literals.get(pickedIndexes.get(i));
			String key = keys.get(i);
			if(key == null || !key.matches("[A-Za-z0-9_.$-]+")) {
				out.change = SourceChange.refused("'" + key + "' is not a usable properties key (letters, digits, '_', '.', '$' and '-' only).");
				return out;
			}
			if(!used.contains(key)) {
				used.add(key);
				out.entries.put(key, literal.value);
			}
			String call = "ResourceBundle.getBundle(\"" + plan.bundleName + "\").getString(\"" + key + "\")";
			edits.add(new Edits.Edit(literal.start, literal.end, call));
		}
		String result = Edits.apply(r.text, edits);
		ImportEditor.Edit edit = ImportEditor.addImport(result, "java.util.ResourceBundle", "java.util");
		if(edit != null) {
			result = ImportEditor.apply(result, edit);
		}
		String firstKey = keys.get(0);
		int at = result.indexOf("getString(\"" + firstKey + "\")");
		int select = at < 0 ? edits.get(0).start : at + "getString(\"".length();
		out.change = SourceChange.of(result, select, firstKey.length());
		return out;
	}

	// The keys of a .properties text, in order, with their decoded values.
	public static Map<String, String> parseProperties(String content) {
		Map<String, String> out = new LinkedHashMap<String, String>();
		if(content == null) {
			return out;
		}
		for(String rawLine : content.split("\r\n|\r|\n", -1)) {
			String line = rawLine.trim();
			if(line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
				continue;
			}
			int sep = separatorAt(line);
			String key = sep < 0 ? unescape(line) : unescape(line.substring(0, sep).trim());
			String value = "";
			if(sep >= 0) {
				int at = sep;
				while(at < line.length() && Character.isWhitespace(line.charAt(at))) {
					at++;
				}
				if(at < line.length() && (line.charAt(at) == '=' || line.charAt(at) == ':')) {
					at++;
				}
				while(at < line.length() && Character.isWhitespace(line.charAt(at))) {
					at++;
				}
				value = unescape(line.substring(at).trim());
			}
			out.put(key, value);
		}
		return out;
	}

	static int separatorAt(String line) {
		for(int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if(c == '\\') {
				i++;
			} else if(c == '=' || c == ':' || Character.isWhitespace(c)) {
				return i;
			}
		}
		return -1;
	}

	// Decodes the escapes of a properties key or value.
	public static String unescape(String s) {
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if(c == '\\' && i + 1 < s.length()) {
				char next = s.charAt(++i);
				switch(next) {
					case 'n':
						sb.append('\n');
						break;
					case 't':
						sb.append('\t');
						break;
					case 'r':
						sb.append('\r');
						break;
					case 'u':
						if(i + 4 < s.length()) {
							try {
								sb.append((char)Integer.parseInt(s.substring(i + 1, i + 5), 16));
								i += 4;
								break;
							} catch(NumberFormatException e) {
								sb.append('u');
								break;
							}
						}
						sb.append('u');
						break;
					default:
						sb.append(next);
						break;
				}
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	// Encodes a value for one properties line.
	public static String encodeValue(String value) {
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if(c == '\\') {
				sb.append("\\\\");
			} else if(c == '\n') {
				sb.append("\\n");
			} else if(c == '\r') {
				sb.append("\\r");
			} else if(c == '\t') {
				sb.append("\\t");
			} else if(c == ' ' && i == 0) {
				sb.append("\\ ");
			} else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	// The bundle base names this file looks up (ResourceBundle.getBundle("...") arguments).
	public static List<String> bundleBases(JavaAnalyzer.Result r) {
		Set<String> bases = new LinkedHashSet<String>();
		new TreePathScanner<Void, Void>() {
			public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
				bundleOf(r, getCurrentPath(), node, bases);
				return super.visitMethodInvocation(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return new ArrayList<String>(bases);
	}

	static void bundleOf(JavaAnalyzer.Result r, TreePath path, MethodInvocationTree node, Set<String> bases) {
		if(node.getMethodSelect().toString().endsWith("getBundle") && node.getArguments().size() == 1
			&& node.getArguments().get(0) instanceof LiteralTree) {
			Object value = ((LiteralTree)node.getArguments().get(0)).getValue();
			if(value instanceof String) {
				bases.add((String)value);
			}
		}
	}

	// getString keys in this file that their bundle's properties (by file name) do not contain, or whose bundle file is missing.
	public static List<Broken> findBroken(JavaAnalyzer.Result r, Map<String, String> propertiesByFileName) {
		Map<String, String> variables = new HashMap<String, String>();
		new TreePathScanner<Void, Void>() {
			public Void visitVariable(VariableTree node, Void p) {
				if(node.getInitializer() instanceof MethodInvocationTree) {
					MethodInvocationTree call = (MethodInvocationTree)node.getInitializer();
					Set<String> bases = new LinkedHashSet<String>();
					bundleOf(r, new TreePath(getCurrentPath(), node.getInitializer()), call, bases);
					if(!bases.isEmpty()) {
						variables.put(node.getName().toString(), bases.iterator().next());
					}
				}
				return super.visitVariable(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		List<Broken> out = new ArrayList<Broken>();
		Set<String> seen = new HashSet<String>();
		new TreePathScanner<Void, Void>() {
			public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
				if(node.getMethodSelect() instanceof com.sun.source.tree.MemberSelectTree
					&& ((com.sun.source.tree.MemberSelectTree)node.getMethodSelect()).getIdentifier().contentEquals("getString")
					&& node.getArguments().size() == 1 && node.getArguments().get(0) instanceof LiteralTree) {
					Object keyValue = ((LiteralTree)node.getArguments().get(0)).getValue();
					String base = baseOf(r, getCurrentPath(), node, variables);
					if(keyValue instanceof String && base != null) {
						String key = (String)keyValue;
						String fileName = base.substring(base.lastIndexOf('.') + 1) + ".properties";
						String content = propertiesByFileName == null ? null : propertiesByFileName.get(fileName);
						String label = null;
						if(content == null) {
							label = "\"" + key + "\" (line " + lineOf(r, node) + ") - no " + fileName + " beside this file";
						} else if(!parseProperties(content).containsKey(key)) {
							label = "\"" + key + "\" (line " + lineOf(r, node) + ") - not in " + fileName;
						}
						if(label != null && seen.add(label)) {
							Broken broken = new Broken();
							broken.label = label;
							broken.key = key;
							broken.line = lineOf(r, node);
							out.add(broken);
						}
					}
				}
				return super.visitMethodInvocation(node, p);
			}
		}.scan(new TreePath(r.unit), null);
		return out;
	}

	static int lineOf(JavaAnalyzer.Result r, Tree tree) {
		long at = r.trees.getSourcePositions().getStartPosition(r.unit, tree);
		return at < 0 ? 1 : (int)r.unit.getLineMap().getLineNumber(at);
	}

	// The bundle base name a getString call reads from, directly or through a ResourceBundle variable.
	static String baseOf(JavaAnalyzer.Result r, TreePath invocationPath, MethodInvocationTree node, Map<String, String> variables) {
		Tree receiver = ((com.sun.source.tree.MemberSelectTree)node.getMethodSelect()).getExpression();
		if(receiver instanceof MethodInvocationTree) {
			Set<String> bases = new LinkedHashSet<String>();
			bundleOf(r, new TreePath(invocationPath, node.getMethodSelect()), (MethodInvocationTree)receiver, bases);
			return bases.isEmpty() ? null : bases.iterator().next();
		}
		if(receiver instanceof IdentifierTree) {
			return variables.get(((IdentifierTree)receiver).getName().toString());
		}
		return null;
	}
}
