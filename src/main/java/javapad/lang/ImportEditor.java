package javapad.lang;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ImportEditor {
	// what may follow the ';' and still belong to the statement: blanks, a line comment and the line break
	private static final String TAIL = "(?:[ \\t\\f]*(?://[^\\r\\n]*)?(?:\\r\\n|\\r|\\n))?";
	// a statement starts its line, or follows another one on the same line
	private static final String HEAD = "(?m)(?:^|(?<=;))[ \\t\\f]*";
	static final Pattern IMPORT = Pattern.compile(HEAD + "import[ \\t\\f]+(static[ \\t\\f]+)?([\\w$.]+(?:\\.\\*)?)[ \\t\\f]*;" + TAIL);
	static final Pattern PACKAGE = Pattern.compile(HEAD + "package[ \\t\\f]+([\\w$.]+)[ \\t\\f]*;" + TAIL);
	static final String[] ORDER = {"java", "javax", "org", "com"};

	public static class Edit {
		public final int offset;
		public final int length;
		public final String text;

		public Edit(int offset, int length, String text) {
			this.offset = offset;
			this.length = length;
			this.text = text;
		}
	}

	static class Item {
		int start;
		int end;
		String name;
		boolean statics;
	}

	public static String packageOf(String text) {
		Matcher m = findPackage(text, CodeMask.flags(text));
		return m == null ? "" : m.group(1);
	}

	static List<Item> items(String text) {
		List<Item> list = new ArrayList<Item>();
		boolean[] code = CodeMask.flags(text);
		Matcher m = IMPORT.matcher(text);
		while(m.find()) {
			// not one that is commented out or inside a text block
			if(!code[text.indexOf("import", m.start())]) {
				continue;
			}
			Item item = new Item();
			item.start = m.start();
			item.end = m.end();
			item.name = m.group(2);
			item.statics = m.group(1) != null;
			list.add(item);
		}
		return list;
	}

	// the package declaration, or null
	private static Matcher findPackage(String text, boolean[] code) {
		Matcher m = PACKAGE.matcher(text);
		while(m.find()) {
			if(code[text.indexOf("package", m.start())]) {
				return m;
			}
		}
		return null;
	}

	private static boolean endsLine(String text) {
		return text.endsWith("\n") || text.endsWith("\r");
	}

	private static boolean startsLine(String text, int at) {
		return text.startsWith("\n", at) || text.startsWith("\r", at);
	}

	// new text is written with "\n" and then given the file's own line break
	private static Edit insert(String text, int offset, String added) {
		return new Edit(offset, 0, added.replace("\n", LineEndings.of(text)));
	}

	public static List<String> imports(String text, boolean statics) {
		List<String> names = new ArrayList<String>();
		for(Item item : items(text)) {
			if(item.statics == statics) {
				names.add(item.name);
			}
		}
		return names;
	}

	// Whether the simple name of a type can already be used in this file without an import.
	public static boolean isVisible(String text, String fqn, String pkg) {
		if(pkg.equals("java.lang") && fqn.equals("java.lang." + Names.simple(fqn))) {
			return true;
		}
		if(!pkg.isEmpty() && pkg.equals(packageOf(text)) && fqn.equals(pkg + "." + Names.simple(fqn))) {
			return true;
		}
		List<String> imports = imports(text, false);
		if(imports.contains(fqn)) {
			return true;
		}
		int dot = fqn.lastIndexOf('.');
		return dot > 0 && imports.contains(fqn.substring(0, dot) + ".*");
	}

	static int group(String name) {
		int dot = name.indexOf('.');
		String first = dot < 0 ? name : name.substring(0, dot);
		for(int i = 0; i < ORDER.length; i++) {
			if(ORDER[i].equals(first)) {
				return i;
			}
		}
		return ORDER.length;
	}

	static int compare(String a, String b) {
		int g = Integer.compare(group(a), group(b));
		return g != 0 ? g : a.compareTo(b);
	}

	// The text change that adds "import fqn;" in the right place, or null if it is already visible.
	public static Edit addImport(String text, String fqn, String pkg) {
		if(isVisible(text, fqn, pkg)) {
			return null;
		}
		String line = "import " + fqn + ";\n";
		List<Item> regular = new ArrayList<Item>();
		Item lastStatic = null;
		for(Item item : items(text)) {
			if(item.statics) {
				lastStatic = item;
			} else {
				regular.add(item);
			}
		}
		int g = group(fqn);
		if(!regular.isEmpty()) {
			int k = 0;
			while(k < regular.size() && compare(regular.get(k).name, fqn) < 0) {
				k++;
			}
			Item prev = k > 0 ? regular.get(k - 1) : null;
			Item next = k < regular.size() ? regular.get(k) : null;
			int offset = next != null ? next.start : regular.get(regular.size() - 1).end;
			String prefix = "";
			String suffix = "";
			if(next == null && !endsLine(text.substring(0, offset))) {
				prefix = "\n";
			}
			if(prev != null && group(prev.name) != g && (next == null || text.substring(prev.end, next.start).isBlank() && !startsLine(text, prev.end))) {
				prefix += "\n";
			}
			if(next != null && group(next.name) != g) {
				suffix = "\n";
			}
			return insert(text, offset, prefix + line + suffix);
		}
		if(lastStatic != null) {
			return insert(text, lastStatic.end, "\n" + line);
		}
		Matcher pk = findPackage(text, CodeMask.flags(text));
		if(pk != null) {
			int offset = pk.end();
			String before = endsLine(text.substring(0, offset)) ? "" : "\n";
			String after = startsLine(text, offset) || offset >= text.length() ? "" : "\n";
			return insert(text, offset, before + "\n" + line + after);
		}
		return insert(text, 0, line + "\n");
	}

	// The text change that adds "import static member;", or null if it is already imported. Static imports go first.
	public static Edit addStaticImport(String text, String member) {
		List<Item> statics = new ArrayList<Item>();
		Item firstRegular = null;
		for(Item item : items(text)) {
			if(item.statics) {
				statics.add(item);
			} else if(firstRegular == null) {
				firstRegular = item;
			}
		}
		String wildcard = member.substring(0, member.lastIndexOf('.')) + ".*";
		for(Item item : statics) {
			if(item.name.equals(member) || item.name.equals(wildcard)) {
				return null;
			}
		}
		String line = "import static " + member + ";\n";
		if(!statics.isEmpty()) {
			for(Item item : statics) {
				if(item.name.compareTo(member) > 0) {
					return insert(text, item.start, line);
				}
			}
			int end = statics.get(statics.size() - 1).end;
			return insert(text, end, (endsLine(text.substring(0, end)) ? "" : "\n") + line);
		}
		if(firstRegular != null) {
			return insert(text, firstRegular.start, line + "\n");
		}
		Matcher pk = findPackage(text, CodeMask.flags(text));
		if(pk != null) {
			int offset = pk.end();
			String before = endsLine(text.substring(0, offset)) ? "" : "\n";
			String after = startsLine(text, offset) || offset >= text.length() ? "" : "\n";
			return insert(text, offset, before + "\n" + line + after);
		}
		return insert(text, 0, line + "\n");
	}

	public static String apply(String text, Edit edit) {
		return edit == null ? text : text.substring(0, edit.offset) + edit.text + text.substring(edit.offset + edit.length);
	}

	// Replaces all import statements with the given ones, sorted and grouped like Eclipse (statics first).
	public static String rewrite(String text, Collection<String> regular, Collection<String> statics) {
		StringBuilder block = new StringBuilder();
		TreeSet<String> staticSet = new TreeSet<String>(statics);
		for(String s : staticSet) {
			block.append("import static ").append(s).append(";\n");
		}
		TreeSet<String> sorted = new TreeSet<String>((a, b) -> compare(a, b));
		sorted.addAll(regular);
		int previous = -1;
		for(String name : sorted) {
			int g = group(name);
			if(block.length() > 0 && previous != g) {
				block.append('\n');
			}
			block.append("import ").append(name).append(";\n");
			previous = g;
		}
		String nl = LineEndings.of(text);
		List<Item> existing = items(text);
		if(existing.isEmpty()) {
			if(block.length() == 0) {
				return text;
			}
			String added = block.toString().replace("\n", nl);
			Matcher pk = findPackage(text, CodeMask.flags(text));
			if(pk != null) {
				String before = text.substring(0, pk.end());
				return before + (endsLine(before) ? "" : nl) + nl + added + (startsLine(text, pk.end()) ? "" : nl) + text.substring(pk.end());
			}
			return added + nl + text;
		}
		int start = existing.get(0).start;
		int end = existing.get(existing.size() - 1).end;
		return text.substring(0, start) + block.toString().replace("\n", nl) + text.substring(end);
	}
}
