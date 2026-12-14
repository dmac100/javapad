package javapad.feature.junit;

import javapad.run.TestFinder;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

// Updates the expected value of assertions that failed, from the actual value the failure reports.
// Only the tests that failed are changed, and only assertEquals/assertArrayEquals calls are touched.
public class TestFixer {
	static final Pattern EXPECTED_ACTUAL = Pattern.compile("(?is)expected\\s*:\\s*<(.+?)>\\s*but\\s+was\\s*:\\s*<(.+)>");
	static final Pattern HAMCREST = Pattern.compile("(?is)expected\\s*:\\s*(?:is\\s+)?<(.+?)>\\s*but\\s*:\\s*was\\s+<(.+)>");
	static final Pattern INDEX = Pattern.compile("(?i)(?:index|element)\\s*\\[(\\d+)\\]");
	static final Pattern FRAME = Pattern.compile("at\\s+(?:[^\\s(]+/)?([\\w.$]+)\\.([\\w$<>]+)\\(([^():]+\\.java):(\\d+)\\)");
	static final Pattern NUMBER = Pattern.compile("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?");
	static final Pattern SUFFIXED_NUMBER = Pattern.compile("[-+]?(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|\\d[\\d_]*|(?:\\d[\\d_]*)?\\.\\d[\\d_]*|\\d[\\d_]*\\.)(?:[eE][-+]?\\d+)?[lLfFdD]?");
	static final String[] ASSERTIONS = {"assertEquals", "assertArrayEquals"};

	// One expected/actual pair from a failure message.
	public static class Values {
		public final String expected;
		public final String actual;
		// the array element that differed, or -1
		public final int index;

		Values(String expected, String actual, int index) {
			this.expected = expected;
			this.actual = actual;
			this.index = index;
		}
	}

	// The new source, and how many expected values were replaced.
	public static class Result {
		public final String content;
		public final int count;

		Result(String content, int count) {
			this.content = content;
			this.count = count;
		}

		public boolean changed() {
			return count > 0;
		}
	}

	// The assertion call in the source that a failure points at.
	static class Call {
		final int startLine;
		final int endLine;
		final List<Arg> args;
		final int expectedIndex;

		Call(int startLine, int endLine, List<Arg> args, int expectedIndex) {
			this.startLine = startLine;
			this.endLine = endLine;
			this.args = args;
			this.expectedIndex = expectedIndex;
		}

		// The argument whose source text is the expected value, or the version's usual position.
		Arg expected(String value) {
			Arg match = null;
			int matches = 0;
			// Only the first two arguments can be expected versus message; a two-argument call's expected is always first.
			int candidates = args.size() >= 3 ? 2 : 1;
			for(int i = 0; i < candidates; i++) {
				if(matchesExpected(args.get(i).text, value)) {
					match = args.get(i);
					matches++;
				}
			}
			if(matches == 1) {
				// In a JUnit 4 message-first call, a message that happens to equal the expected value must
				// not be mistaken for it when the real expected argument is a constant or variable.
				if(expectedIndex == 1 && match == args.get(0) && Parsed.looksMessage(match.text) && !isLiteral(args.get(1).text)) {
					return args.get(1);
				}
				return match;
			}
			return expectedIndex >= 0 && expectedIndex < args.size() ? args.get(expectedIndex) : null;
		}
	}

	static class Arg {
		final int start;
		final int end;
		final String text;

		Arg(int start, int end, String text) {
			this.start = start;
			this.end = end;
			this.text = text;
		}
	}

	static class Edit {
		final int start;
		final int end;
		final String text;

		Edit(int start, int end, String text) {
			this.start = start;
			this.end = end;
			this.text = text;
		}
	}

	// The expected and actual values in a JUnit failure message, or null when the failure is not an equality assertion.
	public static Values values(TestResult result) {
		if(result == null || result.status != TestResult.FAILED || result.message == null) {
			return null;
		}
		Matcher m = EXPECTED_ACTUAL.matcher(result.message);
		if(!m.find()) {
			m = HAMCREST.matcher(result.message);
			if(!m.find()) {
				return null;
			}
		}
		String expected = m.group(1);
		String actual = m.group(2);
		// JUnit 4's ComparisonFailure marks the differing part of a string with [...].
		if(hasDiffMarkers(expected) && hasDiffMarkers(actual)) {
			// A compacted value cannot be recovered from the message; leave it rather than write the ellipses.
			if(expected.contains("...") || actual.contains("...")) {
				return null;
			}
			expected = stripDiffMarkers(expected);
			actual = stripDiffMarkers(actual);
		}
		Matcher index = INDEX.matcher(result.message);
		return new Values(expected, actual, index.find() ? parse(index.group(1)) : -1);
	}

	static boolean hasDiffMarkers(String s) {
		return s.indexOf('[') >= 0 && s.indexOf(']') > s.indexOf('[');
	}

	static String stripDiffMarkers(String s) {
		return s.replace("[", "").replace("]", "");
	}

	// The source line of the failing assertion in the named test class, or -1.
	public static int failureLine(TestResult result, String className) {
		if(result == null || result.trace == null || className == null) {
			return -1;
		}
		Matcher m = FRAME.matcher(result.trace);
		while(m.find()) {
			if(sameClass(m.group(1), className)) {
				return parse(m.group(4));
			}
		}
		// A frame in another class (org.junit.Assert, or an inherited method in a base class) has a line
		// number for that file, so it cannot place an assertion in this source.
		return -1;
	}

	static int parse(String s) {
		try {
			return Integer.parseInt(s);
		} catch(NumberFormatException e) {
			return -1;
		}
	}

	static boolean sameClass(String frame, String wanted) {
		if(frame.equals(wanted)) {
			return true;
		}
		String a = wanted.indexOf('$') < 0 ? wanted : wanted.substring(0, wanted.indexOf('$'));
		String b = frame.indexOf('$') < 0 ? frame : frame.substring(0, frame.indexOf('$'));
		return a.equals(b);
	}

	// The source with every expected value that a failed test points at replaced; unchanged when nothing can be fixed.
	public static Result fix(String source, List<TestResult> failures) {
		if(source == null || failures == null || failures.isEmpty()) {
			return new Result(source, 0);
		}
		Parsed parsed = Parsed.of(source);
		if(parsed == null) {
			return new Result(source, 0);
		}
		Map<Integer, Edit> edits = new TreeMap<Integer, Edit>();
		Map<Integer, String> seen = new LinkedHashMap<Integer, String>();
		Set<Integer> conflicts = new HashSet<Integer>();
		for(TestResult result : failures) {
			Values values = values(result);
			if(values == null) {
				continue;
			}
			int line = failureLine(result, result.className);
			Call call;
			if(line > 0) {
				call = parsed.callAt(line);
			} else {
				// no stack frame: only a method with a single assertion can be placed safely
				int[] method = TestFinder.methodLines(source, TestFinder.selectableMethod(result.name));
				call = method == null ? null : parsed.callIn(method[0], method[1]);
			}
			if(call == null) {
				continue;
			}
			Arg expected = call.expected(values.expected);
			if(expected == null || !isLiteral(expected.text)) {
				continue;
			}
			String replacement = literal(values.actual, expected.text, values.index);
			if(replacement == null || replacement.trim().equals(expected.text.trim())) {
				continue;
			}
			// Two invocations of a parameterized test can disagree about the value at the same source line; leave it alone.
			if(conflicts.contains(expected.start)) {
				continue;
			}
			String previous = seen.put(expected.start, replacement);
			if(previous != null && !previous.equals(replacement)) {
				conflicts.add(expected.start);
				edits.remove(expected.start);
				continue;
			}
			edits.put(expected.start, new Edit(expected.start, expected.end, replacement));
		}
		if(edits.isEmpty()) {
			return new Result(source, 0);
		}
		StringBuilder sb = new StringBuilder(source);
		List<Edit> ordered = new ArrayList<Edit>(edits.values());
		ordered.sort(Comparator.comparingInt((Edit e) -> e.start).reversed());
		for(Edit edit : ordered) {
			sb.replace(edit.start, edit.end, edit.text);
		}
		return new Result(sb.toString(), ordered.size());
	}

	// The source with the expected value of one failure replaced.
	public static Result fix(String source, TestResult failure) {
		return fix(source, java.util.Collections.singletonList(failure));
	}

	// A Java expression that holds the actual value, written like the expected expression it replaces.
	static String literal(String actual, String original) {
		return literal(actual, original, -1);
	}

	static String literal(String actual, String original, int index) {
		if(actual == null) {
			return null;
		}
		String o = original == null ? "" : original.trim();
		if(o.isEmpty()) {
			return null;
		}
		// A failure message cannot distinguish null from the string "null"; writing null is the safer choice.
		if(actual.equals("null")) {
			return "null";
		}
		if(isCharLiteral(o)) {
			return actual.length() == 1 ? charLiteral(actual.charAt(0)) : null;
		}
		if(isString(o)) {
			return stringLiteral(actual);
		}
		if(o.equals("null")) {
			if(actual.equals("true") || actual.equals("false") || isNumber(actual)) {
				return actual;
			}
			return null;
		}
		if(o.equals("true") || o.equals("false")) {
			return actual.equals("true") || actual.equals("false") ? actual : null;
		}
		if(isArray(o)) {
			return arrayLiteral(actual, o, index);
		}
		if(isNumber(actual)) {
			return numberLiteral(actual, o);
		}
		if(actual.equals("NaN") || actual.equals("Infinity") || actual.equals("-Infinity")) {
			return floating(actual, o);
		}
		// A string that is not a valid expression cannot be written as a literal unless the expected value was a String.
		if(looksString(o)) {
			return stringLiteral(actual);
		}
		return null;
	}

	static String numberLiteral(String actual, String original) {
		String value = actual.startsWith("+") ? actual.substring(1) : actual;
		String o = original.trim();
		if(!isNumberLiteral(o)) {
			return value;
		}
		char last = o.charAt(o.length() - 1);
		if(last == 'l' || last == 'L') {
			return value + "L";
		}
		if(last == 'f' || last == 'F') {
			return value + "F";
		}
		if(last == 'd' || last == 'D') {
			return value + "D";
		}
		return value;
	}

	static String floating(String actual, String original) {
		String o = original.trim();
		boolean f = o.endsWith("f") || o.endsWith("F");
		if(actual.equals("NaN")) {
			return f ? "Float.NaN" : "Double.NaN";
		}
		if(actual.equals("Infinity")) {
			return f ? "Float.POSITIVE_INFINITY" : "Double.POSITIVE_INFINITY";
		}
		if(actual.equals("-Infinity")) {
			return f ? "Float.NEGATIVE_INFINITY" : "Double.NEGATIVE_INFINITY";
		}
		return null;
	}

	static boolean isNumber(String s) {
		return NUMBER.matcher(s).matches();
	}

	static boolean isNumberLiteral(String s) {
		return SUFFIXED_NUMBER.matcher(s).matches();
	}

	static boolean isCharLiteral(String s) {
		return s.length() >= 3 && s.charAt(0) == '\'' && s.charAt(s.length() - 1) == '\'';
	}

	static boolean isString(String s) {
		if(s.startsWith("\"\"\"") && s.endsWith("\"\"\"") && s.length() >= 6) {
			return true;
		}
		return s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"';
	}

	static boolean looksString(String s) {
		return isString(s) || s.startsWith("new String(") || s.startsWith("String.valueOf(") || s.startsWith("String.format(")
			|| s.endsWith(".toString()") || s.startsWith("Objects.toString(");
	}

	static boolean isArray(String s) {
		return s.indexOf('{') >= 0 && s.indexOf('}') > s.indexOf('{');
	}

	// Only rewrite expected expressions whose value is written literally. A constant, variable or call
	// may be shared with other tests, and replacing it would change all of them.
	static boolean isLiteral(String s) {
		String v = s == null ? "" : s.trim();
		if(v.isEmpty()) {
			return false;
		}
		if(v.equals("null") || v.equals("true") || v.equals("false") || isString(v) || isCharLiteral(v) || isNumberLiteral(v) || isNumber(v)) {
			return true;
		}
		if(!isArray(v)) {
			return false;
		}
		int brace = v.indexOf('{');
		int endBrace = v.lastIndexOf('}');
		if(brace < 0 || endBrace <= brace) {
			return false;
		}
		String head = v.substring(0, brace).trim();
		String tail = v.substring(endBrace + 1).trim();
		if(!head.isEmpty() && !(head.startsWith("new ") && head.indexOf('[') >= 0 && head.endsWith("]"))) {
			return false;
		}
		if(!tail.isEmpty()) {
			return false;
		}
		String inner = v.substring(brace + 1, endBrace);
		for(int[] range : valueRanges(inner)) {
			if(!isLiteral(inner.substring(range[0], range[1]))) {
				return false;
			}
		}
		return true;
	}

	// Does this argument's source text look like the expected value in a failure message?
	static boolean matchesExpected(String source, String value) {
		if(value == null) {
			return false;
		}
		String s = source.trim();
		String v = value.trim();
		if(s.equals(v)) {
			return true;
		}
		String text = stringContent(s);
		if(text != null) {
			return text.equals(v);
		}
		if(isCharLiteral(s)) {
			return unescape(s.substring(1, s.length() - 1)).equals(v);
		}
		if(isNumberLiteral(s) && isNumber(v)) {
			return normalizeNumber(s).equals(normalizeNumber(v));
		}
		return false;
	}

	static String stringContent(String s) {
		if(!isString(s)) {
			return null;
		}
		String body = s.startsWith("\"\"\"") ? s.substring(3, s.length() - 3) : s.substring(1, s.length() - 1);
		return unescape(body);
	}

	static String unescape(String s) {
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if(c != '\\' || i + 1 >= s.length()) {
				sb.append(c);
				continue;
			}
			char n = s.charAt(++i);
			switch(n) {
				case 'n':
					sb.append('\n');
					break;
				case 'r':
					sb.append('\r');
					break;
				case 't':
					sb.append('\t');
					break;
				case 'b':
					sb.append('\b');
					break;
				case 'f':
					sb.append('\f');
					break;
				case '"':
					sb.append('"');
					break;
				case '\'':
					sb.append('\'');
					break;
				case '\\':
					sb.append('\\');
					break;
				case 'u':
					if(i + 4 < s.length()) {
						try {
							sb.append((char)Integer.parseInt(s.substring(i + 1, i + 5), 16));
							i += 4;
						} catch(NumberFormatException e) {
							sb.append('u');
						}
					} else {
						sb.append('u');
					}
					break;
				default:
					sb.append(n);
					break;
			}
		}
		return sb.toString();
	}

	static String normalizeNumber(String s) {
		String n = s.trim().replace("_", "");
		if(n.startsWith("+")) {
			n = n.substring(1);
		}
		if(!n.isEmpty()) {
			char last = Character.toLowerCase(n.charAt(n.length() - 1));
			if(last == 'l' || last == 'f' || last == 'd') {
				n = n.substring(0, n.length() - 1);
			}
		}
		return n;
	}

	static String charLiteral(char c) {
		switch(c) {
			case '\'':
				return "'\\''";
			case '\\':
				return "'\\\\'";
			case '\n':
				return "'\\n'";
			case '\r':
				return "'\\r'";
			case '\t':
				return "'\\t'";
			case '\b':
				return "'\\b'";
			case '\f':
				return "'\\f'";
			default:
				if(c < 32 || c == 127) {
					return String.format("'\\u%04x'", (int)c);
				}
				return "'" + c + "'";
		}
	}

	static String stringLiteral(String s) {
		StringBuilder sb = new StringBuilder("\"");
		for(int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch(c) {
				case '"':
					sb.append("\\\"");
					break;
				case '\\':
					sb.append("\\\\");
					break;
				case '\n':
					sb.append("\\n");
					break;
				case '\r':
					sb.append("\\r");
					break;
				case '\t':
					sb.append("\\t");
					break;
				case '\b':
					sb.append("\\b");
					break;
				case '\f':
					sb.append("\\f");
					break;
				default:
					if(c < 32 || c == 127) {
						sb.append(String.format("\\u%04x", (int)c));
					} else {
						sb.append(c);
					}
					break;
			}
		}
		return sb.append('"').toString();
	}

	// The array actual value ("[1, 2]") as an array initializer, in the style of the expected expression.
	// A message that gives only the differing element ("index [1], expected: <2> but was: <3>") changes that one.
	static String arrayLiteral(String actual, String original, int index) {
		int open = actual.indexOf('[');
		int close = actual.lastIndexOf(']');
		boolean wholeArray = open >= 0 && close > open;
		if(!wholeArray && index < 0) {
			return null;
		}
		int brace = original.indexOf('{');
		int endBrace = original.lastIndexOf('}');
		if(brace < 0 || endBrace <= brace) {
			return null;
		}
		String content = original.substring(brace + 1, endBrace);
		List<int[]> ranges = valueRanges(content);
		if(!wholeArray) {
			if(index < 0 || index >= ranges.size()) {
				return null;
			}
			int[] range = ranges.get(index);
			String style = content.substring(range[0], range[1]);
			String written = literal(actual, style, -1);
			if(written == null) {
				return null;
			}
			return original.substring(0, brace + 1 + range[0]) + written + original.substring(brace + 1 + range[1]);
		}
		List<String> actualItems = splitValues(actual.substring(open + 1, close));
		String rebuilt = rebuildArray(content, ranges, actualItems);
		if(rebuilt == null) {
			return null;
		}
		return original.substring(0, brace + 1) + rebuilt + original.substring(endBrace);
	}

	// The array contents with each actual item written in the style of the original item at that position.
	// Existing separators are kept, so a multi-line initializer stays multi-line.
	static String rebuildArray(String content, List<int[]> ranges, List<String> actualItems) {
		if(actualItems.isEmpty()) {
			if(ranges.isEmpty()) {
				return "";
			}
			return content.substring(0, ranges.get(0)[0]) + content.substring(ranges.get(ranges.size() - 1)[1]);
		}
		String leading = ranges.isEmpty() ? "" : content.substring(0, ranges.get(0)[0]);
		String trailing = ranges.isEmpty() ? "" : content.substring(ranges.get(ranges.size() - 1)[1]);
		StringBuilder sb = new StringBuilder(leading);
		for(int i = 0; i < actualItems.size(); i++) {
			if(i > 0) {
				sb.append(i < ranges.size() ? content.substring(ranges.get(i - 1)[1], ranges.get(i)[0]) : ", ");
			}
			String style = "";
			if(i < ranges.size()) {
				style = content.substring(ranges.get(i)[0], ranges.get(i)[1]);
			} else if(!ranges.isEmpty()) {
				style = content.substring(ranges.get(ranges.size() - 1)[0], ranges.get(ranges.size() - 1)[1]);
			}
			String written = literal(actualItems.get(i).trim(), style, -1);
			if(written == null) {
				return null;
			}
			sb.append(written);
		}
		return sb.append(trailing).toString();
	}

	// Splits comma-separated values, trimmed, and omitting empty items (such as after a trailing comma).
	static List<String> splitValues(String text) {
		List<String> values = new ArrayList<String>();
		for(int[] range : valueRanges(text)) {
			values.add(text.substring(range[0], range[1]));
		}
		return values;
	}

	// The trimmed ranges of values at the commas that are not inside another bracket, brace, parenthesis or string.
	static List<int[]> valueRanges(String text) {
		List<int[]> ranges = new ArrayList<int[]>();
		int start = 0;
		int round = 0;
		int square = 0;
		int curly = 0;
		boolean inString = false;
		boolean inChar = false;
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if(inString || inChar) {
				if(c == '\\') {
					i++;
				} else if(inString && c == '"') {
					inString = false;
				} else if(inChar && c == '\'') {
					inChar = false;
				}
				continue;
			}
			if(c == '"') {
				inString = true;
			} else if(c == '\'') {
				inChar = true;
			} else if(c == '(') {
				round++;
			} else if(c == ')') {
				round--;
			} else if(c == '[') {
				square++;
			} else if(c == ']') {
				square--;
			} else if(c == '{') {
				curly++;
			} else if(c == '}') {
				curly--;
			} else if(c == ',' && round == 0 && square == 0 && curly == 0) {
				addRange(text, start, i, ranges);
				start = i + 1;
			}
		}
		addRange(text, start, text.length(), ranges);
		return ranges;
	}

	static void addRange(String text, int start, int end, List<int[]> ranges) {
		while(start < end && Character.isWhitespace(text.charAt(start))) {
			start++;
		}
		while(end > start && Character.isWhitespace(text.charAt(end - 1))) {
			end--;
		}
		if(start < end) {
			ranges.add(new int[] {start, end});
		}
	}

	// The assertion calls of one source, and the line map that places them.
	static class Parsed {
		final CompilationUnitTree unit;
		final SourcePositions positions;
		final List<Call> calls = new ArrayList<Call>();
		boolean jupiter;
		boolean junit4;

		Parsed(CompilationUnitTree unit, SourcePositions positions) {
			this.unit = unit;
			this.positions = positions;
			for(ImportTree imp : unit.getImports()) {
				String name = imp.getQualifiedIdentifier().toString();
				if(name.startsWith("org.junit.jupiter")) {
					jupiter = true;
				} else if(name.startsWith("org.junit.") && !name.startsWith("org.junit.platform")) {
					junit4 = true;
				}
			}
		}

		static Parsed of(String source) {
			JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
			if(compiler == null) {
				return null;
			}
			try {
				JavaFileObject file = new SimpleJavaFileObject(new File(System.getProperty("java.io.tmpdir"), "TestFixer.java").toURI(), JavaFileObject.Kind.SOURCE) {
					public CharSequence getCharContent(boolean ignoreEncodingErrors) {
						return source;
					}
				};
				try(StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
					List<String> options = new ArrayList<String>(List.of("-proc:none", "-Xlint:none"));
					int feature = Runtime.version().feature();
					if(feature >= 21 && feature < 25) {
						options.addAll(List.of("--enable-preview", "-source", String.valueOf(feature)));
					}
					JavacTask task = (JavacTask)compiler.getTask(null, files, null, options, null, List.of(file));
					CompilationUnitTree unit = task.parse().iterator().next();
					SourcePositions positions = Trees.instance(task).getSourcePositions();
					Parsed parsed = new Parsed(unit, positions);
					parsed.collect(source);
					return parsed;
				}
			} catch(Throwable e) {
				// a source that cannot be parsed has no assertion to fix
				return null;
			}
		}

		void collect(String source) {
			new TreeScanner<Void, Void>() {
				public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
					String name = name(node.getMethodSelect());
					if(isAssertion(name)) {
						long start = positions.getStartPosition(unit, node);
						long end = positions.getEndPosition(unit, node);
						if(start >= 0 && end > start) {
							List<Arg> args = new ArrayList<Arg>();
							boolean valid = true;
							for(ExpressionTree argument : node.getArguments()) {
								long argStart = positions.getStartPosition(unit, argument);
								long argEnd = positions.getEndPosition(unit, argument);
								if(argStart < 0 || argEnd <= argStart) {
									valid = false;
									break;
								}
								args.add(new Arg((int)argStart, (int)argEnd, source.substring((int)argStart, (int)argEnd)));
							}
							if(valid && args.size() >= 2) {
								int startLine = (int)unit.getLineMap().getLineNumber(start);
								int endLine = (int)unit.getLineMap().getLineNumber(end);
								calls.add(new Call(startLine, endLine, args, expectedIndex(node.getMethodSelect(), args)));
							}
						}
					}
					return super.visitMethodInvocation(node, unused);
				}
			}.scan(unit, null);
		}

		static boolean isAssertion(String name) {
			for(String assertion : ASSERTIONS) {
				if(assertion.equals(name)) {
					return true;
				}
			}
			return false;
		}

		static String name(ExpressionTree select) {
			if(select instanceof IdentifierTree) {
				return ((IdentifierTree)select).getName().toString();
			}
			if(select instanceof MemberSelectTree) {
				return ((MemberSelectTree)select).getIdentifier().toString();
			}
			return "";
		}

		// Where the expected value sits: first in JUnit 5 and in two-argument calls, after the message in JUnit 4.
		int expectedIndex(ExpressionTree select, List<Arg> args) {
			if(args.size() <= 2) {
				return 0;
			}
			int version = version(select);
			if(version == 5) {
				return 0;
			}
			if(version == 4) {
				// assertEquals(double, double, double) has no message in JUnit 4.
				if(args.size() == 3 && isNumberLiteral(args.get(0).text.trim()) && isNumberLiteral(args.get(1).text.trim()) && isNumberLiteral(args.get(2).text.trim())) {
					return 0;
				}
				return 1;
			}
			// Without an import to decide, a string first argument is the JUnit 4 message.
			return looksMessage(args.get(0).text) ? 1 : 0;
		}

		int version(ExpressionTree select) {
			if(select instanceof MemberSelectTree) {
				String qualifier = ((MemberSelectTree)select).getExpression().toString();
				if(qualifier.equals("Assertions") || qualifier.endsWith(".Assertions")) {
					return 5;
				}
				if(qualifier.equals("Assert") || qualifier.endsWith(".Assert")) {
					return 4;
				}
			}
			if(jupiter && !junit4) {
				return 5;
			}
			if(junit4 && !jupiter) {
				return 4;
			}
			return 0;
		}

		static boolean looksMessage(String text) {
			String t = text == null ? "" : text.trim();
			return t.startsWith("\"") || t.startsWith("String.format(") || t.startsWith("String.valueOf(") || t.contains("->");
		}

		// The call whose lines contain the failure. A failure on another line is left alone rather than guessed at.
		Call callAt(int line) {
			if(line <= 0) {
				return null;
			}
			Call containing = null;
			for(Call call : calls) {
				if(call.startLine <= line && line <= call.endLine) {
					if(containing == null || call.endLine - call.startLine < containing.endLine - containing.startLine) {
						containing = call;
					}
				}
			}
			return containing;
		}

		// The only call inside a method, for when the failure has no stack frame to place it.
		Call callIn(int startLine, int endLine) {
			if(startLine <= 0 || endLine < startLine) {
				return null;
			}
			Call found = null;
			for(Call call : calls) {
				if(call.startLine >= startLine && call.endLine <= endLine) {
					if(found != null) {
						return null;
					}
					found = call;
				}
			}
			return found;
		}
	}
}
