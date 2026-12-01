package javapad.lang;

import com.sun.source.tree.BlockTree;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.lang.model.element.Element;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;

// Quick fixes for a checked exception javac reports as unhandled: add it to the enclosing method's throws clause,
// or wrap the statement that throws it in a try/catch.
public class ExceptionFixer {
	static final String UNREPORTED = "compiler.err.unreported.exception.need.to.catch.or.throw";
	static final Pattern MESSAGE = Pattern.compile("unreported exception\\s+([^;\\s]+)");
	public static final String DECLARE_THROWS = "Add throws declaration";
	public static final String CATCH = "Surround with try/catch";

	public static class Fix {
		public final String label;
		public final SourceChange change;

		Fix(String label, SourceChange change) {
			this.label = label;
			this.change = change;
		}
	}

	public static class Target {
		public final List<String> exceptions = new ArrayList<String>();
		public final List<Diagnostic<? extends JavaFileObject>> diagnostics = new ArrayList<Diagnostic<? extends JavaFileObject>>();
		public String error;
		public boolean canThrow;
		public boolean canCatch;
	}

	// The checked exceptions javac reports on the line, and what can be done about them.
	public static Target find(JavaAnalyzer.Result r, int line) {
		Target target = new Target();
		if(r == null) {
			target.error = "The file could not be analyzed.";
			return target;
		}
		LinkedHashSet<String> names = new LinkedHashSet<String>();
		for(Diagnostic<? extends JavaFileObject> d : r.diagnostics) {
			if(d.getKind() != Diagnostic.Kind.ERROR || !UNREPORTED.equals(d.getCode())) {
				continue;
			}
			if(line > 0 && d.getLineNumber() != line) {
				continue;
			}
			String name = exceptionName(d);
			if(name != null && names.add(name)) {
				target.exceptions.add(name);
				target.diagnostics.add(d);
			}
		}
		if(target.exceptions.isEmpty()) {
			target.error = "There is no unhandled checked exception on this line.";
			return target;
		}
		int position = (int)target.diagnostics.get(0).getPosition();
		target.canThrow = declaringMethod(r, position) != null;
		target.canCatch = statementAt(r, position) != null;
		if(!target.canThrow && !target.canCatch) {
			target.error = "This checked exception has to be handled where it is thrown, so it cannot be added to a throws clause or surrounded here.";
		}
		return target;
	}

	// The quick fixes that are available, with the new text ready to show. Empty when there is no such exception.
	public static List<Fix> fixes(JavaAnalyzer.Result r, int line) {
		List<Fix> list = new ArrayList<Fix>();
		Target target = find(r, line);
		if(target.error != null) {
			return list;
		}
		if(target.canThrow) {
			SourceChange change = declareThrows(r, target);
			if(change.error == null) {
				list.add(new Fix(DECLARE_THROWS, change));
			}
		}
		if(target.canCatch) {
			SourceChange change = catchException(r, target);
			if(change.error == null) {
				list.add(new Fix(CATCH, change));
			}
		}
		return list;
	}

	static String exceptionName(Diagnostic<? extends JavaFileObject> d) {
		Matcher m = MESSAGE.matcher(d.getMessage(Locale.ENGLISH));
		return m.find() ? m.group(1) : null;
	}

	// The method or constructor around the position, unless a lambda or a class member comes first.
	static TreePath declaringMethod(JavaAnalyzer.Result r, int position) {
		for(TreePath p = r.pathAt(position); p != null; p = p.getParentPath()) {
			Tree tree = p.getLeaf();
			if(tree instanceof LambdaExpressionTree || tree instanceof ClassTree) {
				return null;
			}
			if(tree instanceof MethodTree) {
				return p;
			}
		}
		return null;
	}

	// The innermost statement that stands directly in a block (or in the statements of a switch case).
	static TreePath statementAt(JavaAnalyzer.Result r, int position) {
		for(TreePath p = r.pathAt(position); p != null; p = p.getParentPath()) {
			Tree tree = p.getLeaf();
			if(tree instanceof LambdaExpressionTree) {
				return null;
			}
			if(tree instanceof ClassTree) {
				return null;
			}
			if(tree instanceof StatementTree) {
				Tree parent = p.getParentPath().getLeaf();
				boolean inCase = parent instanceof CaseTree && ((CaseTree)parent).getStatements() != null
					&& ((CaseTree)parent).getStatements().contains(tree);
				if(parent instanceof BlockTree || inCase) {
					return p;
				}
			}
		}
		return null;
	}

	public static SourceChange declareThrows(JavaAnalyzer.Result r, int line) {
		Target target = find(r, line);
		return target.error == null ? declareThrows(r, target) : SourceChange.refused(target.error);
	}

	static SourceChange declareThrows(JavaAnalyzer.Result r, Target target) {
		if(!target.canThrow) {
			return SourceChange.refused("A lambda or an initializer cannot add to a throws clause.");
		}
		TreePath path = declaringMethod(r, (int)target.diagnostics.get(0).getPosition());
		if(path == null) {
			return SourceChange.refused("Put the cursor in a method or constructor first.");
		}
		MethodTree method = (MethodTree)path.getLeaf();
		SourcePositions positions = r.trees.getSourcePositions();
		Tree body = method.getBody();
		int bodyStart = body == null ? -1 : (int)positions.getStartPosition(r.unit, body);
		if(bodyStart < 0) {
			return SourceChange.refused("The method has no body.");
		}
		int start = (int)positions.getStartPosition(r.unit, method);
		int insert;
		String separator;
		List<? extends ExpressionTree> thrown = method.getThrows();
		if(!thrown.isEmpty()) {
			insert = (int)positions.getEndPosition(r.unit, thrown.get(thrown.size() - 1));
			separator = ", ";
		} else {
			// a compact constructor in a record has no parameter list of its own: its parameters are the record components
			for(VariableTree parameter : method.getParameters()) {
				long parameterStart = positions.getStartPosition(r.unit, parameter);
				if(parameterStart >= 0 && parameterStart < start) {
					return SourceChange.refused("The compact constructor's throws clause cannot be written here.");
				}
			}
			int close = r.text.lastIndexOf(')', bodyStart);
			String name = method.getName().toString();
			if(name.equals("<init>") && path.getParentPath() != null && path.getParentPath().getLeaf() instanceof ClassTree) {
				name = ((ClassTree)path.getParentPath().getLeaf()).getSimpleName().toString();
			}
			int nameAt = close < 0 ? -1 : r.text.lastIndexOf(name, close);
			if(close < 0 || nameAt < 0 || close < nameAt) {
				return SourceChange.refused("The constructor's throws clause cannot be written here.");
			}
			insert = close + 1;
			separator = " throws ";
		}
		Map<String, String> imports = new LinkedHashMap<String, String>();
		List<String> names = new ArrayList<String>();
		for(String exception : target.exceptions) {
			String name = typeName(r, exception, imports, path);
			if(name != null && !names.contains(name)) {
				names.add(name);
			}
		}
		if(names.isEmpty()) {
			return SourceChange.refused("The exception type could not be written.");
		}
		String added = separator + String.join(", ", names);
		String result = r.text.substring(0, insert) + added + r.text.substring(insert);
		int at = insert + separator.length();
		for(Map.Entry<String, String> entry : imports.entrySet()) {
			ImportEditor.Edit edit = ImportEditor.addImport(result, entry.getValue(), entry.getValue().substring(0, entry.getValue().lastIndexOf('.')));
			if(edit != null) {
				result = ImportEditor.apply(result, edit);
				if(edit.offset <= at) {
					at += edit.text.length();
				}
			}
		}
		return SourceChange.of(result, at, names.get(0).length());
	}

	public static SourceChange catchException(JavaAnalyzer.Result r, int line) {
		Target target = find(r, line);
		return target.error == null ? catchException(r, target) : SourceChange.refused(target.error);
	}

	static SourceChange catchException(JavaAnalyzer.Result r, Target target) {
		if(!target.canCatch) {
			return SourceChange.refused("The exception is not thrown by a statement that can be surrounded here.");
		}
		int position = (int)target.diagnostics.get(0).getPosition();
		TreePath path = statementAt(r, position);
		if(path == null) {
			return SourceChange.refused("Put the cursor in a statement that throws the exception.");
		}
		SourcePositions positions = r.trees.getSourcePositions();
		int start = (int)positions.getStartPosition(r.unit, path.getLeaf());
		int end = (int)positions.getEndPosition(r.unit, path.getLeaf());
		Map<String, String> imports = new LinkedHashMap<String, String>();
		List<String> names = new ArrayList<String>();
		for(String exception : catchable(r, target.exceptions)) {
			String name = typeName(r, exception, imports, path);
			if(name != null && !names.contains(name)) {
				names.add(name);
			}
		}
		if(names.isEmpty()) {
			return SourceChange.refused("The exception type cannot be used in a catch clause.");
		}
		int lineStart = start;
		while(lineStart > 0 && r.text.charAt(lineStart - 1) != '\n' && r.text.charAt(lineStart - 1) != '\r') {
			lineStart--;
		}
		int indentEnd = lineStart;
		while(indentEnd < r.text.length() && (r.text.charAt(indentEnd) == ' ' || r.text.charAt(indentEnd) == '\t')) {
			indentEnd++;
		}
		String indent = r.text.substring(lineStart, indentEnd);
		String nl = LineEndings.of(r.text);
		String statement = r.text.substring(start, end);
		String indented = statement.replace(nl, nl + "\t");
		StringBuilder wrapper = new StringBuilder("try {").append(nl)
			.append(indent).append('\t').append(indented).append(nl)
			.append(indent).append("} catch (").append(String.join(" | ", names)).append(" e) {").append(nl);
		if(path.getLeaf() instanceof ReturnTree) {
			// the method must still finish, even when the return never happens
			wrapper.append(indent).append("\tthrow new RuntimeException(e);").append(nl);
		} else {
			wrapper.append(indent).append("\t// TODO Auto-generated catch block").append(nl)
				.append(indent).append("\te.printStackTrace();").append(nl);
		}
		wrapper.append(indent).append('}');
		String result = r.text.substring(0, start) + wrapper + r.text.substring(end);
		int at = wrapper.indexOf("} catch (") + "} catch (".length();
		for(Map.Entry<String, String> entry : imports.entrySet()) {
			ImportEditor.Edit edit = ImportEditor.addImport(result, entry.getValue(), entry.getValue().substring(0, entry.getValue().lastIndexOf('.')));
			if(edit != null) {
				result = ImportEditor.apply(result, edit);
				if(edit.offset <= start + at) {
					at += edit.text.length();
				}
			}
		}
		return SourceChange.of(result, start + at, names.get(0).length());
	}

	// The exception types that may appear together in one catch clause.
	static List<String> catchable(JavaAnalyzer.Result r, List<String> exceptions) {
		List<String> list = new ArrayList<String>();
		for(String name : exceptions) {
			TypeElement type = r.elements.getTypeElement(name);
			if(type == null || !isChecked(type)) {
				continue;
			}
			boolean covered = false;
			for(int i = 0; i < list.size(); i++) {
				TypeElement other = r.elements.getTypeElement(list.get(i));
				if(other != null && r.types.isSubtype(r.types.erasure(type.asType()), r.types.erasure(other.asType()))) {
					covered = true;
					break;
				}
				if(other != null && r.types.isSubtype(r.types.erasure(other.asType()), r.types.erasure(type.asType()))) {
					list.remove(i--);
				}
			}
			if(!covered) {
				list.add(name);
			}
		}
		return list;
	}

	static boolean isChecked(TypeElement type) {
		TypeMirror mirror = type.asType();
		return mirror.getKind() == TypeKind.DECLARED && !type.getQualifiedName().contentEquals("java.lang.RuntimeException")
			&& !type.getQualifiedName().contentEquals("java.lang.Error");
	}

	// The shortest name for the type here, noting the import it needs.
	static String typeName(JavaAnalyzer.Result r, String qualified, Map<String, String> imports, TreePath context) {
		if(qualified.indexOf('.') < 0) {
			return qualified;
		}
		String simple = Names.simple(qualified);
		String pkg = qualified.substring(0, qualified.lastIndexOf('.'));
		if(ImportEditor.isVisible(r.text, qualified, pkg)) {
			return simple;
		}
		TypeElement element = r.elements.getTypeElement(qualified);
		if(element != null) {
			NestingKind nesting = element.getNestingKind();
			if(nesting == NestingKind.LOCAL || nesting == NestingKind.ANONYMOUS) {
				return simple;
			}
			// a member type of this class, or of one it extends, can be used by its simple name
			if(nesting == NestingKind.MEMBER && enclosingType(r, context, element.getEnclosingElement())) {
				return simple;
			}
			// a type in this file: its qualified name is always in scope, and may be the only form that is
			try {
				if(r.trees.getPath(element) != null) {
					return element.getQualifiedName().toString();
				}
			} catch(Exception e) {
				// fall through to an import
			}
		}
		// a class in the default package cannot be imported
		if(pkg.indexOf('.') < 0 && ImportEditor.packageOf(r.text).isEmpty()) {
			return qualified;
		}
		for(String other : ImportEditor.imports(r.text, false)) {
			if(Names.simple(other).equals(simple) && !other.equals(qualified)) {
				return qualified;
			}
		}
		String taken = imports.get(simple);
		if(taken != null && !taken.equals(qualified)) {
			return qualified;
		}
		imports.put(simple, qualified);
		return simple;
	}

	static boolean enclosingType(JavaAnalyzer.Result r, TreePath context, Element owner) {
		if(context == null || !(owner instanceof TypeElement)) {
			return false;
		}
		TypeElement type = (TypeElement)owner;
		for(TreePath p = context; p != null; p = p.getParentPath()) {
			if(p.getLeaf() instanceof ClassTree && r.trees.getElement(p) instanceof TypeElement) {
				TypeElement here = (TypeElement)r.trees.getElement(p);
				if(here.equals(type) || r.types.isSubtype(r.types.erasure(here.asType()), r.types.erasure(type.asType()))) {
					return true;
				}
			}
		}
		return false;
	}
}
