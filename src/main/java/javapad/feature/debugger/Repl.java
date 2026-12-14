package javapad.feature.debugger;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ClassObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.Value;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompoundAssignmentTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.EmptyStatementTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnaryTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreeScanner;
import com.sun.source.util.Trees;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javapad.lang.CodeMask;
import javapad.lang.ImportEditor;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

// The debugger's REPL. What is typed is compiled as a nested class of the stopped class, so it can use its private
// members and its "this", then loaded into the debugged VM as a nestmate of that class and run there, so it sees and
// changes the real objects. Variables declared in the REPL are kept between calls: their values live in an Object[]
// inside the program, which every snippet gets as its first parameter and reads and writes back by type.
// One caller at a time (the REPL pane uses a single worker thread), and its variables, session and shadowed lists
// are only touched from that thread.
// Limits: the scope is the innermost frame (the top of the stack); a variable's type is its erased JDI type, so
// generic type arguments are not available; only the snippet's own class file is loaded (extra ones from anonymous
// classes or switch maps are not); and each snippet defines classes in the program that stay until it exits.
public class Repl {
	// The user's text inside a generated compilation unit, and where it starts.
	public static final class Wrapper {
		public final File file;
		public final String text;
		public final int start;
		// the caret, in the generated text (the text may be rewritten around it, as "this" is)
		public final int offset;

		Wrapper(File file, String text, int start, int offset) {
			this.file = file;
			this.text = text;
			this.start = start;
			this.offset = offset;
		}
	}

	// What evaluating a snippet showed.
	public static final class Result {
		public final List<String> lines = new ArrayList<String>();
		public boolean error;
	}

	// A variable declared in the REPL: its name, the type javac resolved, and its place in the slots.
	static final class SessionVariable {
		final String name;
		String type;
		final int slot;

		SessionVariable(String name, String type, int slot) {
			this.name = name;
			this.type = type;
			this.slot = slot;
		}
	}

	static final class Compiled {
		String simpleName;
		String className;
		String source;
		byte[] bytes;
		List<String> errors;
		// set when the snippet had to be compiled for this JDK instead of the program's
		String warning;
	}

	// a bare name, with ++ or -- around it: they return the old value, so they are rewritten as += 1 or -= 1
	static final Pattern INCREMENT = Pattern.compile("(?s)^\\s*(?:\\+\\+|--)?\\s*([A-Za-z_$][\\w$]*)\\s*(?:\\+\\+|--)?\\s*$");
	static final Pattern STATEMENT = Pattern.compile("^(if|for|while|do|switch|try|return|throw|break|continue|synchronized|assert|class|interface|enum)\\b");
	// an import typed into the REPL, which is added to the snippets of this session
	static final Pattern IMPORT_LINE = Pattern.compile("^\\s*import\\s+(static\\s+)?[\\w$.]+(\\s*\\.\\s*\\*)?\\s*;?\\s*$");
	static final Pattern PACKAGE_LINE = Pattern.compile("(?m)^\\s*package\\s+[\\w$.]+\\s*;");
	static final int SLOTS = 128;
	static final String PARSE_HEAD = "class JpReplParse {\n\tvoid run() {\n\t\t";
	static final String PARSE_TAIL = "\n;\n\t}\n}\n";

	private final Debugger debugger;
	private final AtomicLong counter = new AtomicLong();
	private final List<Debugger.Variable> variables = new ArrayList<Debugger.Variable>();
	// the imports of the file of the last stop, which the snippets outside a class also keep
	private final List<String> sourceImports = new ArrayList<String>();
	private final List<String> sourceStaticImports = new ArrayList<String>();
	// imports typed into the REPL, kept for the snippets of this session
	private final List<String> sessionImports = new ArrayList<String>();
	// REPL variables that the current frame also has as a parameter or local, so its own value is hidden
	private final List<String> shadowed = new ArrayList<String>();
	// the variables declared in the REPL, and the array in the program that holds them
	private final List<SessionVariable> session = new ArrayList<SessionVariable>();
	private ArrayReference slots;
	private String classpath = "";
	private String packageName = "";
	private String sourceText = "";
	private String stoppedClass = "";
	private String hostClass = "";
	// where the snippet class is nested, and whether it is an inner class of the stopped class (so unqualified
	// instance members resolve through the enclosing instance)
	private String nestHost = "";
	private boolean inner;
	private File file;
	private int frameIndex;

	public Repl(Debugger debugger, String classpath) {
		this.debugger = debugger;
		this.classpath = classpath == null ? "" : classpath;
	}

	public void setClasspath(String classpath) {
		this.classpath = classpath == null ? "" : classpath;
	}

	// A new stop: the file of the stopped class, its imports, and the variables of the frame snippets can use.
	public void reset(File file, String stoppedClass, String sourceText, List<Debugger.Variable> variables, int frameIndex) {
		this.file = file;
		this.frameIndex = frameIndex;
		this.stoppedClass = stoppedClass == null ? "" : stoppedClass;
		this.sourceText = sourceText == null ? "" : sourceText;
		this.hostClass = hostOf(this.stoppedClass);
		this.variables.clear();
		this.variables.addAll(variables);
		packageName = ImportEditor.packageOf(this.sourceText);
		sourceImports.clear();
		sourceStaticImports.clear();
		if(!this.sourceText.isEmpty()) {
			sourceImports.addAll(ImportEditor.imports(this.sourceText, false));
			sourceStaticImports.addAll(ImportEditor.imports(this.sourceText, true));
		}
		locate();
		shadowed.clear();
		for(SessionVariable v : session) {
			if(parameterNames().contains(v.name)) {
				shadowed.add(v.name);
			}
		}
	}

	// The REPL's variables that the frame also has at this stop.
	public List<String> shadowed() {
		return new ArrayList<String>(shadowed);
	}

	// Finds the class the snippet is nested in: the stopped class itself when it can be an enclosing instance (so
	// unqualified instance members resolve), else the top-level class.
	void locate() {
		inner = false;
		nestHost = hostClass;
		if(!hasThis() || sourceText.isEmpty()) {
			return;
		}
		ClassTree tree = findClassTree(parse(sourceText), stoppedClass);
		if(tree == null || tree.getKind() == Tree.Kind.INTERFACE || tree.getKind() == Tree.Kind.ANNOTATION_TYPE) {
			return;
		}
		inner = true;
		nestHost = stoppedClass;
	}

	// the top-level class a stopped class belongs to: p.Foo$Bar$1 -> p.Foo
	static String hostOf(String className) {
		int inner = className.indexOf('$');
		return inner < 0 ? className : className.substring(0, inner);
	}

	// Runs the source while holding the evaluation, so the frame cannot move on in the middle of it (compiling too).
	public Result eval(String source) {
		if(source == null || source.trim().isEmpty()) {
			return new Result();
		}
		if(debugger != null) {
			debugger.beginEvaluation();
		}
		try {
			return evaluate(source);
		} finally {
			if(debugger != null) {
				debugger.endEvaluation();
			}
		}
	}

	// Compiles and runs the source. An expression shows its value; statements are run for their effects (the value
	// of a last expression, or of the last declared variable, is shown). An assignment to a frame local is written
	// back into the frame.
	Result evaluate(String source) {
		Result result = new Result();
		if(IMPORT_LINE.matcher(source).matches()) {
			return addImport(source.trim());
		}
		String text = hasThis() ? rewriteThis(source) : source;
		Matcher increment = INCREMENT.matcher(source);
		if(increment.matches() && (source.contains("++") || source.contains("--"))) {
			// i++ returns the old value: run the assignment instead, so the new one is shown and written back.
			// += also works for byte, short and char.
			text = increment.group(1) + (source.contains("++") ? " += 1" : " -= 1");
		}
		CompilationUnitTree unit = parse(PARSE_HEAD + text + PARSE_TAIL);
		List<String> declared = new ArrayList<String>();
		for(VariableTree v : declarations(unit, "JpReplParse")) {
			if(!declared.contains(v.getName().toString())) {
				declared.add(v.getName().toString());
			}
		}
		String writeBack = writeBackName(unit);
		// the new variables get a place in the slots before the code is made; it is only kept if it compiles
		List<SessionVariable> added = new ArrayList<SessionVariable>();
		for(String name : declared) {
			if(find(name) == null) {
				SessionVariable v = new SessionVariable(name, "java.lang.Object", nextSlot());
				session.add(v);
				added.add(v);
			}
		}
		boolean usesSlots = !session.isEmpty();
		if(usesSlots && slots() == null) {
			session.removeAll(added);
			result.error = true;
			result.lines.add("Not stopped");
			return result;
		}
		String loads = loads(declared);
		String stores = stores(declared);
		Compiled compiled = compileSnippet(loads, "Object __result;\n__result = (" + stripSemi(text) + ");\n", stores, usesSlots);
		if(compiled.errors != null) {
			Compiled expression = compiled;
			Compiled statement = null;
			for(String body : statementBodies(text, declared)) {
				Compiled attempt = compileSnippet(loads, body, stores, usesSlots);
				statement = attempt;
				if(attempt.errors == null) {
					break;
				}
			}
			// errors of the form the user meant: an expression unless the text ends with ';'
			compiled = statement != null && (statement.errors == null || source.trim().endsWith(";")) ? statement : expression;
		}
		if(compiled.errors != null) {
			session.removeAll(added);
			result.error = true;
			result.lines.addAll(compiled.errors);
			return result;
		}
		// the types of the declarations, as javac resolved them, are what later snippets cast the slots to
		Map<String, String> types = resolvedTypes(compiled.source, compiled.simpleName, declared);
		for(String name : declared) {
			SessionVariable v = find(name);
			String type = types.get(name);
			if(v != null && type != null && !type.isEmpty()) {
				v.type = type;
			}
		}
		List<Value> arguments = new ArrayList<Value>();
		if(usesSlots) {
			arguments.add(slots);
		}
		Debugger.Invocation invocation;
		if(frameMode()) {
			for(Debugger.Variable v : variables) {
				arguments.add(v.raw);
			}
			// the snippet is a nestmate of the stopped class at run time: a private lookup of it defines the class
			Compiled bootstrap = bootstrap(compiled.bytes, nestHost);
			if(bootstrap.errors != null) {
				session.removeAll(added);
				result.error = true;
				result.lines.addAll(bootstrap.errors);
				return result;
			}
			Debugger.Invocation defined = debugger.invoke(frameIndex, bootstrap.className, bootstrap.bytes, new ArrayList<Value>());
			if(defined.error || !(defined.value instanceof ClassObjectReference)) {
				session.removeAll(added);
				result.error = true;
				result.lines.add(defined.text);
				return result;
			}
			ReferenceType type = ((ClassObjectReference)defined.value).reflectedType();
			Value enclosing = inner ? frameValue("this") : null;
			invocation = debugger.invoke(type, "run", enclosing, arguments);
		} else {
			// outside any class, while the program runs: a plain class in one of its threads
			invocation = debugger.invokeRunning(compiled.className, compiled.bytes, arguments);
		}
		result.error = invocation.error;
		result.lines.add(invocation.text);
		if(compiled.warning != null) {
			result.lines.add("Note: " + compiled.warning);
		}
		if(invocation.error) {
			// a declaration that threw never reached its slot: forget it, so later snippets do not cast null
			session.removeAll(added);
		} else if(writeBack != null) {
			// the value may be null, which a reference local can hold
			if(parameterNames().contains(writeBack) && !debugger.setLocal(frameIndex, writeBack, invocation.value)) {
				result.lines.add("Note: could not write " + writeBack + " back to the frame");
			}
		} else {
			noteLostChanges(result, unit);
		}
		refreshVariables();
		return result;
	}

	// Says so when the snippet assigned to frame locals that only exist as parameters of the run method.
	void noteLostChanges(Result result, CompilationUnitTree unit) {
		List<String> changed = assignedNames(unit);
		changed.retainAll(parameterNames());
		if(!changed.isEmpty()) {
			result.lines.add("Note: " + String.join(", ", changed) + " changed in the snippet only; the frame keeps its value");
		}
	}

	// The names the snippet assigns to (it does not count declarations).
	static List<String> assignedNames(CompilationUnitTree unit) {
		List<String> names = new ArrayList<String>();
		ClassTree type = unit == null ? null : findClass(unit, "JpReplParse");
		if(type == null) {
			return names;
		}
		for(Tree member : type.getMembers()) {
			if(!(member instanceof MethodTree) || !((MethodTree)member).getName().contentEquals("run") || ((MethodTree)member).getBody() == null) {
				continue;
			}
			new TreeScanner<Void, Void>() {
				public Void visitAssignment(AssignmentTree node, Void p) {
					if(node.getVariable() instanceof IdentifierTree) {
						names.add(((IdentifierTree)node.getVariable()).getName().toString());
					}
					return super.visitAssignment(node, p);
				}

				public Void visitCompoundAssignment(CompoundAssignmentTree node, Void p) {
					if(node.getVariable() instanceof IdentifierTree) {
						names.add(((IdentifierTree)node.getVariable()).getName().toString());
					}
					return super.visitCompoundAssignment(node, p);
				}

				public Void visitUnary(UnaryTree node, Void p) {
					Tree.Kind kind = node.getKind();
					if((kind == Tree.Kind.POSTFIX_INCREMENT || kind == Tree.Kind.POSTFIX_DECREMENT
						|| kind == Tree.Kind.PREFIX_INCREMENT || kind == Tree.Kind.PREFIX_DECREMENT)
						&& node.getExpression() instanceof IdentifierTree) {
						names.add(((IdentifierTree)node.getExpression()).getName().toString());
					}
					return super.visitUnary(node, p);
				}
			}.scan(((MethodTree)member).getBody(), null);
		}
		return names;
	}

	// The local an assignment writes to, when the whole snippet is one: total = 5, x += 2. Otherwise null, so the
	// result of "total = 5; other = 6;" is not written into total.
	static String writeBackName(CompilationUnitTree unit) {
		ClassTree type = unit == null ? null : findClass(unit, "JpReplParse");
		if(type == null) {
			return null;
		}
		for(Tree member : type.getMembers()) {
			if(!(member instanceof MethodTree) || !((MethodTree)member).getName().contentEquals("run") || ((MethodTree)member).getBody() == null) {
				continue;
			}
			List<StatementTree> statements = new ArrayList<StatementTree>();
			for(StatementTree statement : ((MethodTree)member).getBody().getStatements()) {
				if(!(statement instanceof EmptyStatementTree)) {
					statements.add(statement);
				}
			}
			if(statements.size() != 1 || !(statements.get(0) instanceof ExpressionStatementTree)) {
				return null;
			}
			ExpressionTree expression = ((ExpressionStatementTree)statements.get(0)).getExpression();
			ExpressionTree target = null;
			if(expression instanceof AssignmentTree) {
				target = ((AssignmentTree)expression).getVariable();
			} else if(expression instanceof CompoundAssignmentTree) {
				target = ((CompoundAssignmentTree)expression).getVariable();
			}
			return target instanceof IdentifierTree ? ((IdentifierTree)target).getName().toString() : null;
		}
		return null;
	}

	// After something ran in the frame, its variables (and their values) are read again.
	void refreshVariables() {
		if(debugger == null || !debugger.isStopped()) {
			return;
		}
		List<Debugger.Variable> fresh = debugger.variables(frameIndex);
		variables.clear();
		variables.addAll(fresh);
	}

	// An import typed into the REPL: kept for the next snippets if javac accepts it.
	Result addImport(String statement) {
		Result result = new Result();
		String line = statement.endsWith(";") ? statement : statement + ";";
		sessionImports.add(line);
		Compiled probe = compileSnippet("", "Object __result;\n__result = null;\n", "", false);
		if(probe.errors != null) {
			sessionImports.remove(sessionImports.size() - 1);
			result.error = true;
			result.lines.addAll(probe.errors);
		}
		return result;
	}

	// The source with the REPL's imports after its package line.
	String withSessionImports(String source) {
		if(sessionImports.isEmpty()) {
			return source;
		}
		Matcher pkg = PACKAGE_LINE.matcher(source);
		int at = pkg.find() ? pkg.end() : 0;
		StringBuilder sb = new StringBuilder();
		sb.append(source, 0, at);
		for(String line : sessionImports) {
			sb.append('\n').append(line);
		}
		sb.append(source, at, source.length());
		return sb.toString();
	}

	// The statements to try when the text is not an expression: the text with a trailing expression as the result,
	// or the text alone with the last declared variable as the result.
	List<String> statementBodies(String text, List<String> declared) {
		List<String> bodies = new ArrayList<String>();
		String last = declared.isEmpty() ? "null" : declared.get(declared.size() - 1);
		int tail = lastTopLevelSemicolon(text);
		String tailText = tail < 0 ? "" : text.substring(tail).trim();
		if(tail > 0 && !tailText.isEmpty() && !tailText.endsWith("}") && !STATEMENT.matcher(tailText).find()) {
			bodies.add("Object __result;\n" + text.substring(0, tail) + "\n__result = (" + stripSemi(tailText) + ");\n");
		}
		bodies.add("Object __result = null;\n" + text + (endsStatement(text) ? "" : ";") + "\n__result = " + last + ";\n");
		return bodies;
	}

	// The run method, nested in the stopped class: loads of the REPL's variables, the body, their stores, the result.
	Compiled compileSnippet(String loads, String body, String stores, boolean usesSlots) {
		String simple = "JpRepl" + counter.incrementAndGet();
		boolean frame = frameMode();
		StringBuilder method = new StringBuilder();
		method.append(frame && inner ? "" : "static ").append("Object run(").append(evalParameters(usesSlots)).append(") throws Throwable {\n");
		appendLines(method, loads, 3);
		appendLines(method, body, 3);
		appendLines(method, stores, 3);
		method.append("\t\t\treturn __result;\n");
		method.append("\t\t}");
		if(frame) {
			return compileNested(simple, method.toString());
		}
		// outside any class: a class of its own, with the REPL's imports
		StringBuilder source = new StringBuilder();
		for(String line : sourceImports) {
			source.append("import ").append(line).append(";\n");
		}
		for(String line : sourceStaticImports) {
			source.append("import static ").append(line).append(";\n");
		}
		for(String line : sessionImports) {
			source.append(line).append('\n');
		}
		source.append("public class ").append(simple).append(" {\n");
		appendLines(source, method.toString(), 1);
		source.append("}\n");
		return compileIn(simple, source.toString(), "");
	}

	// Inserts a nested class into the real source of the stopped class and compiles the whole file.
	Compiled compileNested(String simple, String method) {
		int at = insertionPoint();
		if(at < 0) {
			Compiled result = new Compiled();
			result.errors = Arrays.asList("Error: cannot find " + nestHost + " in its source");
			return result;
		}
		StringBuilder nested = new StringBuilder("\n\t").append(inner ? "" : "static ").append("class ").append(simple).append(" {\n");
		appendLines(nested, method, 2);
		nested.append("\t}\n");
		String modified = sourceText.substring(0, at) + nested + sourceText.substring(at);
		return compileFile(simple, withSessionImports(modified));
	}

	static void appendLines(StringBuilder sb, String text, int tabs) {
		for(String line : text.split("\n", -1)) {
			if(line.isEmpty()) {
				continue;
			}
			for(int i = 0; i < tabs; i++) {
				sb.append('\t');
			}
			sb.append(line).append('\n');
		}
	}

	// Whether there is a stopped frame to compile and run in; otherwise snippets run outside any class.
	boolean frameMode() {
		return debugger != null && debugger.isStopped();
	}

	// The offset of the class's closing brace.
	int insertionPoint() {
		try {
			JavacTask task = task(sourceText);
			if(task == null) {
				return -1;
			}
			CompilationUnitTree unit = task.parse().iterator().next();
			SourcePositions positions = Trees.instance(task).getSourcePositions();
			ClassTree type = findClassTree(unit, nestHost);
			if(type == null) {
				return -1;
			}
			long end = positions.getEndPosition(unit, type);
			return end > 0 ? (int)end - 1 : -1;
		} catch(Exception e) {
			// no source to nest in
		}
		return -1;
	}

	// The class with this binary name in the unit: p.Outer$Inner walks to Inner inside Outer. Anonymous and local
	// classes (p.Foo$1) are not found.
	static ClassTree findClassTree(CompilationUnitTree unit, String binaryName) {
		if(unit == null || binaryName.isEmpty()) {
			return null;
		}
		String[] parts = binaryName.substring(binaryName.lastIndexOf('.') + 1).split("\\$");
		ClassTree current = null;
		for(String part : parts) {
			if(part.isEmpty() || Character.isDigit(part.charAt(0))) {
				return null;
			}
			if(current == null) {
				for(Tree type : unit.getTypeDecls()) {
					if(type instanceof ClassTree && ((ClassTree)type).getSimpleName().contentEquals(part)) {
						current = (ClassTree)type;
						break;
					}
				}
			} else {
				current = findClass(current, part);
			}
			if(current == null) {
				return null;
			}
		}
		return current;
	}

	// The bootstrap that defines the nested class with a private lookup of the host, and initializes it.
	Compiled bootstrap(byte[] bytes, String host) {
		String simple = "JpBoot" + counter.incrementAndGet();
		StringBuilder sb = new StringBuilder();
		if(!packageName.isEmpty()) {
			sb.append("package ").append(packageName).append(";\n");
		}
		sb.append("public class ").append(simple).append(" {\n");
		sb.append("\tpublic static Object run() throws Throwable {\n");
		// the class is named as the VM knows it, so private nested classes work too
		sb.append("\t\tClass<?> host = Class.forName(\"").append(host).append("\", false, ").append(simple).append(".class.getClassLoader());\n");
		sb.append("\t\tjava.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.privateLookupIn(host, java.lang.invoke.MethodHandles.lookup());\n");
		sb.append("\t\tjava.lang.invoke.MethodHandles.Lookup hidden = lookup.defineHiddenClass(java.util.Base64.getDecoder().decode(\"")
			.append(Base64.getEncoder().encodeToString(bytes))
			.append("\"), true, java.lang.invoke.MethodHandles.Lookup.ClassOption.NESTMATE);\n");
		sb.append("\t\treturn hidden.lookupClass();\n");
		sb.append("\t}\n}\n");
		return compile(simple, sb.toString());
	}

	String evalParameters(boolean usesSlots) {
		StringBuilder sb = new StringBuilder();
		if(usesSlots) {
			sb.append("Object[] __slots");
		}
		if(!frameMode()) {
			return sb.toString();
		}
		for(Debugger.Variable v : variables) {
			if(sb.length() > 0) {
				sb.append(", ");
			}
			sb.append(sourceType(v.type)).append(' ').append(v.name.equals("this") ? "__this" : v.name);
		}
		return sb.toString();
	}

	// The completion unit's parameters: the frame's variables and the REPL's, so both are in scope.
	String completionParameters() {
		StringBuilder sb = new StringBuilder();
		if(frameMode()) {
			for(Debugger.Variable v : variables) {
				if(sb.length() > 0) {
					sb.append(", ");
				}
				sb.append(sourceType(v.type)).append(' ').append(v.name.equals("this") ? "__this" : v.name);
			}
		}
		for(SessionVariable v : session) {
			if(parameterNames().contains(v.name)) {
				continue;
			}
			if(sb.length() > 0) {
				sb.append(", ");
			}
			sb.append(v.type).append(' ').append(v.name);
		}
		return sb.toString();
	}

	List<String> parameterNames() {
		List<String> names = new ArrayList<String>();
		if(!frameMode()) {
			return names;
		}
		for(Debugger.Variable v : variables) {
			names.add(v.name.equals("this") ? "__this" : v.name);
		}
		return names;
	}

	// Reads the REPL's variables back from the slots at the start of a snippet.
	String loads(List<String> declared) {
		StringBuilder sb = new StringBuilder();
		for(SessionVariable v : session) {
			if(declared.contains(v.name) || parameterNames().contains(v.name)) {
				continue;
			}
			sb.append(v.type).append(' ').append(v.name).append(" = (").append(castType(v.type)).append(") __slots[").append(v.slot).append("];\n");
		}
		return sb.toString();
	}

	// Writes them back at the end, so the next snippet and the next stop still have them.
	String stores(List<String> declared) {
		StringBuilder sb = new StringBuilder();
		for(SessionVariable v : session) {
			if(parameterNames().contains(v.name) && !declared.contains(v.name)) {
				continue;
			}
			sb.append("__slots[").append(v.slot).append("] = ").append(v.name).append(";\n");
		}
		return sb.toString();
	}

	SessionVariable find(String name) {
		for(SessionVariable v : session) {
			if(v.name.equals(name)) {
				return v;
			}
		}
		return null;
	}

	// the value of a frame variable, by name
	Value frameValue(String name) {
		for(Debugger.Variable v : variables) {
			if(v.name.equals(name)) {
				return v.raw;
			}
		}
		return null;
	}

	int nextSlot() {
		int slot = 0;
		for(SessionVariable v : session) {
			slot = Math.max(slot, v.slot + 1);
		}
		return slot;
	}

	// The slots array, made in the program at the first declaration (a mirror of the real array). Its collection is
	// disabled: only the program's own reference and this mirror keep it alive.
	ArrayReference slots() {
		if(slots == null) {
			slots = debugger.newObjectArray(SLOTS);
			if(slots != null) {
				slots.disableCollection();
			}
		}
		return slots;
	}

	// The primitive's wrapper, or the type without its type arguments, for the cast out of the slots.
	static String castType(String type) {
		String erased = erase(type);
		switch(erased) {
		case "int":
			return "Integer";
		case "long":
			return "Long";
		case "short":
			return "Short";
		case "byte":
			return "Byte";
		case "char":
			return "Character";
		case "boolean":
			return "Boolean";
		case "float":
			return "Float";
		case "double":
			return "Double";
		default:
			return erased;
		}
	}

	static String erase(String type) {
		StringBuilder sb = new StringBuilder();
		int depth = 0;
		for(int i = 0; i < type.length(); i++) {
			char c = type.charAt(i);
			if(c == '<') {
				depth++;
			} else if(c == '>') {
				depth--;
			} else if(depth == 0) {
				sb.append(c);
			}
		}
		return sb.toString().trim();
	}

	// A JVM type name as Java source writes it: p.Target$Box -> p.Target.Box. Anonymous and local
	// classes cannot be named, so they become Object.
	static String sourceType(String binary) {
		int dollar = binary.indexOf('$');
		if(dollar < 0) {
			return binary;
		}
		StringBuilder sb = new StringBuilder(binary.substring(0, dollar));
		int at = dollar;
		while(at >= 0) {
			int next = binary.indexOf('$', at + 1);
			String segment = binary.substring(at + 1, next < 0 ? binary.length() : next);
			if(segment.isEmpty() || Character.isDigit(segment.charAt(0))) {
				return "java.lang.Object";
			}
			sb.append('.').append(segment);
			at = next;
		}
		return sb.toString();
	}

	// The unit that javac completes in: a nested class of the stopped class, or a class of its own while the
	// program runs, with the frame's context around the user's text.
	public Wrapper completionUnit(String text, int cursor) {
		int at = frameMode() ? insertionPoint() : -1;
		if(at < 0) {
			StringBuilder sb = new StringBuilder();
			for(String line : sourceImports) {
				sb.append("import ").append(line).append(";\n");
			}
			for(String line : sourceStaticImports) {
				sb.append("import static ").append(line).append(";\n");
			}
			for(String line : sessionImports) {
				sb.append(line).append('\n');
			}
			sb.append("class JpReplCompletion {\n\tvoid run(").append(completionParameters()).append(") {\n\t\t");
			int start = sb.length();
			sb.append(text);
			sb.append("\n\t}\n}\n");
			return new Wrapper(null, sb.toString(), start, start + cursor);
		}
		int[] caret = {cursor};
		String input = hasThis() ? rewriteThis(text, caret) : text;
		StringBuilder nested = new StringBuilder("\n\tstatic class JpReplCompletion {\n");
		nested.append("\t\tstatic void run(").append(completionParameters()).append(") {\n\t\t\t");
		int start = at + nested.length();
		nested.append(input);
		nested.append("\n\t\t}\n\t}\n");
		String base = sourceText.substring(0, at) + nested + sourceText.substring(at);
		String modified = withSessionImports(base);
		// the imports are inserted before the user's text
		int shift = modified.length() - base.length();
		return new Wrapper(file, modified, start + shift, start + shift + caret[0]);
	}

	boolean hasThis() {
		if(!frameMode()) {
			return false;
		}
		for(Debugger.Variable v : variables) {
			if(v.name.equals("this")) {
				return true;
			}
		}
		return false;
	}

	// "this" becomes the "__this" parameter of the generated method; only in code, not in strings or comments.
	static String rewriteThis(String source) {
		return rewriteThis(source, new int[] {0});
	}

	// The same, moving a caret index (each "this" before it becomes two characters longer).
	static String rewriteThis(String source, int[] caret) {
		if(source.indexOf("this") < 0) {
			return source;
		}
		boolean[] code = CodeMask.flags(source);
		StringBuilder sb = new StringBuilder(source);
		int shift = 0;
		for(int i = source.length() - 4; i >= 0; i--) {
			if(!source.startsWith("this", i) || i >= code.length || !code[i]) {
				continue;
			}
			boolean before = i == 0 || !Character.isJavaIdentifierPart(source.charAt(i - 1));
			boolean after = i + 4 == source.length() || !Character.isJavaIdentifierPart(source.charAt(i + 4));
			if(before && after) {
				sb.replace(i, i + 4, "__this");
				if(i < caret[0]) {
					shift += 2;
				}
			}
		}
		caret[0] += shift;
		return sb.toString();
	}

	static String stripSemi(String text) {
		String trimmed = text.trim();
		return trimmed.endsWith(";") ? trimmed.substring(0, trimmed.length() - 1) : text;
	}

	static boolean endsStatement(String text) {
		String trimmed = text.trim();
		return trimmed.endsWith(";") || trimmed.endsWith("}");
	}

	// The offset just after the last ';' outside strings, comments and brackets, or -1.
	static int lastTopLevelSemicolon(String text) {
		int depth = 0;
		int last = -1;
		boolean string = false;
		boolean character = false;
		boolean lineComment = false;
		boolean blockComment = false;
		boolean escape = false;
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
			if(lineComment) {
				if(c == '\n') {
					lineComment = false;
				}
			} else if(blockComment) {
				if(c == '*' && next == '/') {
					blockComment = false;
					i++;
				}
			} else if(string || character) {
				if(escape) {
					escape = false;
				} else if(c == '\\') {
					escape = true;
				} else if(string && c == '"') {
					string = false;
				} else if(character && c == '\'') {
					character = false;
				}
			} else if(c == '/' && next == '/') {
				lineComment = true;
				i++;
			} else if(c == '/' && next == '*') {
				blockComment = true;
				i++;
			} else if(c == '"') {
				string = true;
			} else if(c == '\'') {
				character = true;
			} else if(c == '(' || c == '{' || c == '[') {
				depth++;
			} else if(c == ')' || c == '}' || c == ']') {
				depth--;
			} else if(c == ';' && depth == 0) {
				last = i + 1;
			}
		}
		return last;
	}

	// ---- javac and the source of the snippets ----

	CompilationUnitTree parse(String source) {
		try {
			JavacTask task = task(source);
			return task == null ? null : task.parse().iterator().next();
		} catch(Exception e) {
			return null;
		}
	}

	JavacTask task(String source) {
		return task(source, "JpRepl.java");
	}

	JavacTask task(String source, String fileName) {
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if(compiler == null) {
			return null;
		}
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		JavaFileObject unit = new SimpleJavaFileObject(URI.create("string:///" + fileName), JavaFileObject.Kind.SOURCE) {
			public CharSequence getCharContent(boolean ignoreEncodingErrors) {
				return source;
			}
		};
		return (JavacTask)compiler.getTask(null, null, diagnostics, Arrays.asList("-proc:none", "-Xlint:none", "-cp", classpath), null, Arrays.asList(unit));
	}

	// the top-level declarations of a method's body in a class of the unit
	static List<VariableTree> declarations(CompilationUnitTree unit, String className) {
		List<VariableTree> found = new ArrayList<VariableTree>();
		ClassTree type = unit == null ? null : findClass(unit, className);
		if(type == null) {
			return found;
		}
		for(Tree member : type.getMembers()) {
			if(member instanceof MethodTree && ((MethodTree)member).getName().contentEquals("run") && ((MethodTree)member).getBody() != null) {
				for(StatementTree statement : ((MethodTree)member).getBody().getStatements()) {
					if(statement instanceof VariableTree) {
						found.add((VariableTree)statement);
					}
				}
				break;
			}
		}
		return found;
	}

	static ClassTree findClass(CompilationUnitTree unit, String simple) {
		for(Tree type : unit.getTypeDecls()) {
			if(type instanceof ClassTree) {
				ClassTree found = findClass((ClassTree)type, simple);
				if(found != null) {
					return found;
				}
			}
		}
		return null;
	}

	static ClassTree findClass(ClassTree tree, String simple) {
		if(tree.getSimpleName().contentEquals(simple)) {
			return tree;
		}
		for(Tree member : tree.getMembers()) {
			if(member instanceof ClassTree) {
				ClassTree found = findClass((ClassTree)member, simple);
				if(found != null) {
					return found;
				}
			}
		}
		return null;
	}

	// name -> the type javac resolved, for the declarations of the compiled source
	Map<String, String> resolvedTypes(String source, String className, List<String> names) {
		Map<String, String> result = new HashMap<String, String>();
		if(names.isEmpty()) {
			return result;
		}
		try {
			JavacTask task = task(source, className + ".java");
			CompilationUnitTree unit = task.parse().iterator().next();
			task.analyze();
			Trees trees = Trees.instance(task);
			for(VariableTree v : declarations(unit, className)) {
				String name = v.getName().toString();
				if(!names.contains(name)) {
					continue;
				}
				TypeMirror type = trees.getTypeMirror(TreePath.getPath(unit, v));
				String text = type == null ? null : type.toString();
				if(text != null && !text.contains("capture#") && !text.contains("|") && !text.contains("<nulltype>")) {
					result.put(name, text);
				}
			}
		} catch(Exception e) {
			// the variables keep the type they had
		}
		return result;
	}

	// Compiles a whole source file (the modified file of the stopped class) and returns the nested class.
	Compiled compileFile(String simple, String source) {
		Compiled result = new Compiled();
		File dir = null;
		try {
			JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
			if(compiler == null) {
				result.errors = Arrays.asList("Error: no Java compiler available");
				return result;
			}
			dir = Files.createTempDirectory("javapad-repl").toFile();
			File sourceFile = new File(dir, "src/" + (packageName.isEmpty() ? "" : packageName.replace('.', '/') + "/")
				+ (file == null ? hostClass.substring(hostClass.lastIndexOf('.') + 1) + ".java" : file.getName()));
			sourceFile.getParentFile().mkdirs();
			Files.write(sourceFile.toPath(), source.getBytes(StandardCharsets.UTF_8));
			DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
			StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, null, null);
			File bin = new File(dir, "bin");
			bin.mkdirs();
			try {
				if(!compileSource(compiler, files, sourceFile, bin, result)) {
					return result;
				}
			} finally {
				files.close();
			}
			result.source = source;
			result.simpleName = simple;
			result.className = nestHost + "$" + simple;
			result.bytes = Files.readAllBytes(new File(bin, result.className.replace('.', '/') + ".class").toPath());
			return result;
		} catch(Exception e) {
			result.errors = Arrays.asList("Error: " + e);
			return result;
		} finally {
			if(dir != null) {
				delete(dir.toPath());
			}
		}
	}

	static List<String> errors(DiagnosticCollector<JavaFileObject> diagnostics) {
		List<String> errors = new ArrayList<String>();
		for(Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
			if(d.getKind() == Diagnostic.Kind.ERROR) {
				for(String line : d.getMessage(Locale.ENGLISH).split("\n")) {
					errors.add(line);
				}
			}
		}
		if(errors.isEmpty()) {
			errors.add("Error: the snippet does not compile");
		}
		return errors;
	}

	// Compiles one generated class; errors are the compiler's messages, or null when it worked.
	Compiled compile(String simpleName, String source) {
		return compileIn(simpleName, source, packageName);
	}

	// Compiles one generated class in a package (empty for a class outside any class).
	Compiled compileIn(String simpleName, String source, String pkg) {
		Compiled result = new Compiled();
		File dir = null;
		try {
			JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
			if(compiler == null) {
				result.errors = Arrays.asList("Error: no Java compiler available");
				return result;
			}
			dir = Files.createTempDirectory("javapad-repl").toFile();
			File sourceFile = new File(dir, "src/" + (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + simpleName + ".java");
			sourceFile.getParentFile().mkdirs();
			Files.write(sourceFile.toPath(), source.getBytes(StandardCharsets.UTF_8));
			DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
			StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, null, null);
			File bin = new File(dir, "bin");
			bin.mkdirs();
			try {
				if(!compileSource(compiler, files, sourceFile, bin, result)) {
					return result;
				}
			} finally {
				files.close();
			}
			result.source = source;
			result.simpleName = simpleName;
			result.className = pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
			result.bytes = Files.readAllBytes(new File(bin, result.className.replace('.', '/') + ".class").toPath());
			return result;
		} catch(Exception e) {
			result.errors = Arrays.asList("Error: " + e);
			return result;
		} finally {
			if(dir != null) {
				delete(dir.toPath());
			}
		}
	}

	// javac options: the project's classpath, and the program's language level when it is older than this JDK.
	List<String> compileOptions(String output, boolean programRelease) {
		List<String> options = new ArrayList<String>(Arrays.asList("-proc:none", "-Xlint:none", "-cp", classpath, "-d", output));
		if(programRelease && releases()) {
			options.add("--release");
			options.add(String.valueOf(debugger.javaMajor()));
		}
		return options;
	}

	// Whether the program's VM is older than this JDK, so snippets are compiled for its level.
	boolean releases() {
		int major = debugger == null ? 0 : debugger.javaMajor();
		return major >= 15 && major < Runtime.version().feature();
	}

	// Compiles the file for the program's language level, falling back to this JDK's when that fails (code that
	// needs JDK-internal APIs, say), with a warning then.
	boolean compileSource(JavaCompiler compiler, StandardJavaFileManager files, File sourceFile, File bin, Compiled result) throws IOException {
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		boolean ok = compiler.getTask(null, files, diagnostics, compileOptions(bin.getAbsolutePath(), true), null, files.getJavaFileObjects(sourceFile)).call();
		if(!ok && releases()) {
			DiagnosticCollector<JavaFileObject> retry = new DiagnosticCollector<JavaFileObject>();
			ok = compiler.getTask(null, files, retry, compileOptions(bin.getAbsolutePath(), false), null, files.getJavaFileObjects(sourceFile)).call();
			if(ok) {
				result.warning = "Compiled for this JDK, not the program's: it may not load there";
			} else {
				diagnostics = retry;
			}
		}
		if(!ok) {
			result.errors = errors(diagnostics);
		}
		return ok;
	}

	static void delete(Path path) {
		try(Stream<Path> walk = Files.walk(path)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				} catch(IOException e) {
					// a file that cannot be deleted stays in the temporary folder
				}
			});
		} catch(IOException e) {
			// the temporary folder goes with the system's own cleanup
		}
	}

	// Whether the text can be evaluated now, or is the start of a block or an unfinished expression.
	public static boolean complete(String source) {
		if(source.trim().isEmpty()) {
			return false;
		}
		int parens = 0;
		int braces = 0;
		int brackets = 0;
		boolean string = false;
		boolean character = false;
		boolean lineComment = false;
		boolean blockComment = false;
		boolean escape = false;
		char last = 0;
		for(int i = 0; i < source.length(); i++) {
			char c = source.charAt(i);
			char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
			if(lineComment) {
				if(c == '\n') {
					lineComment = false;
				}
				continue;
			}
			if(blockComment) {
				if(c == '*' && next == '/') {
					blockComment = false;
					i++;
				}
				continue;
			}
			if(string || character) {
				if(escape) {
					escape = false;
				} else if(c == '\\') {
					escape = true;
				} else if(string && c == '"') {
					string = false;
				} else if(character && c == '\'') {
					character = false;
				}
				continue;
			}
			if(c == '/' && next == '/') {
				lineComment = true;
				i++;
				continue;
			}
			if(c == '/' && next == '*') {
				blockComment = true;
				i++;
				continue;
			}
			if(c == '"') {
				string = true;
			} else if(c == '\'') {
				character = true;
			} else if(c == '(') {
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
			}
			if(!Character.isWhitespace(c)) {
				last = c;
			}
		}
		if(parens > 0 || braces > 0 || brackets > 0 || string || character || blockComment) {
			return false;
		}
		return last == ';' || last == '}' || last == ')' || last == ']' || last == '"' || last == '\'' || Character.isJavaIdentifierPart(last);
	}
}
