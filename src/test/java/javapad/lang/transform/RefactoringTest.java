package javapad.lang.transform;


import javapad.lang.ImportEditor;
import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javapad.model.EclipseProject;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import org.junit.Test;

// Assign to Local Variable and Add Static Import. A "^" or a pair of them in a source marks the cursor or selection.
public class RefactoringTest {
	static final JavaAnalyzer ANALYZER = analyzer();

	static JavaAnalyzer analyzer() {
		EclipseProject p = new EclipseProject(new File("."));
		p.outputFolder = new File("no-such-output");
		return new JavaAnalyzer(p);
	}

	static JavaAnalyzer.Result analyze(String text) {
		return ANALYZER.analyze(new File("/tmp/A.java"), text);
	}

	static SourceChange assign(String marked) {
		int a = marked.indexOf('^');
		int b = marked.indexOf('^', a + 1);
		String text = marked.replace("^", "");
		return LocalAssigner.assign(analyze(text), a, b < 0 ? a : b - 1);
	}

	static void compiles(String text) {
		List<String> errors = new ArrayList<String>();
		for(Diagnostic<? extends JavaFileObject> d : analyze(text).diagnostics) {
			if(d.getKind() == Diagnostic.Kind.ERROR) {
				errors.add(d.toString());
			}
		}
		assertEquals(text, new ArrayList<String>(), errors);
	}

	static String method(String body) {
		return "class A {\n\tvoid f(java.util.List<String> list, int n) {\n" + body + "\t}\n}\n";
	}

	static void assigns(String body, String expected) {
		SourceChange c = assign(method(body));
		assertNull(c.error);
		assertEquals(method(expected), c.text.replaceAll("(?m)^import .*\n\n?", ""));
		compiles(c.text);
	}

	@Test
	public void aWholeStatementBecomesADeclaration() {
		assigns("\t\t^list.size();^\n", "\t\tint size = list.size();\n");
		assigns("\t\tlist.si^ze();\n", "\t\tint size = list.size();\n");
		SourceChange c = assign(method("\t\t^new StringBuilder();^\n"));
		assertEquals("stringBuilder", c.text.substring(c.selectStart, c.selectStart + c.selectLength));
	}

	@Test
	public void partOfAStatementMovesAbove() {
		assigns("\t\tSystem.out.println(^n * 2^);\n", "\t\tint i = n * 2;\n\t\tSystem.out.println(i);\n");
		assigns("\t\tif(n > 0) {\n\t\t\tf(list, ^Math.abs(n)^);\n\t\t}\n", "\t\tif(n > 0) {\n\t\t\tint abs = Math.abs(n);\n\t\t\tf(list, abs);\n\t\t}\n");
		assigns("\t\tint x = 1; f(list, ^x + n^);\n", "\t\tint x = 1; int i = x + n; f(list, i);\n");
		assigns("\t\tif(^list.isEmpty()^) {\n\t\t}\n", "\t\tboolean empty = list.isEmpty();\n\t\tif(empty) {\n\t\t}\n");
	}

	@Test
	public void typesAreImportedAndNamesAvoidClashes() {
		SourceChange c = assign(method("\t\tint stream = 0;\n\t\t^list.stream();^\n"));
		assertTrue(c.text, c.text.startsWith("import java.util.stream.Stream;\n"));
		assertTrue(c.text, c.text.contains("Stream<String> stream2 = list.stream();"));
		assertEquals("stream2", c.text.substring(c.selectStart, c.selectStart + c.selectLength));
		compiles(c.text);
		SourceChange entry = assign(method("\t\t^new java.util.HashMap<String, int[]>().entrySet();^\n"));
		assertTrue(entry.text, entry.text.contains("Set<Map.Entry<String, int[]>> entrySet ="));
		compiles(entry.text);
	}

	@Test
	public void wildcardsAndAnonymousClassesGetWritableTypes() {
		SourceChange c = assign(method("\t\tClass<?> k = null;\n\t\t^k.getSuperclass();^\n"));
		compiles(c.text);
		SourceChange anonymous = assign(method("\t\t^new Runnable() {\n\t\t\tpublic void run() {\n\t\t\t}\n\t\t}^.run();\n"));
		assertTrue(anonymous.text, anonymous.text.contains("Runnable runnable = new Runnable()"));
		compiles(anonymous.text);
	}

	@Test
	public void lineEndingsAreKept() {
		SourceChange c = assign(method("\t\tSystem.out.println(^n * 2^);\n").replace("\n", "\r\n"));
		assertEquals(method("\t\tint i = n * 2;\n\t\tSystem.out.println(i);\n").replace("\n", "\r\n"), c.text);
	}

	@Test
	public void whatCannotBeAssignedIsRefused() {
		assertNotNull(assign(method("\t\t^System.out.println();^\n")).error);
		assertNotNull(assign(method("\t\tint y = ^n +^ 1;\n")).error);
		assertNotNull(assign(method("\t\t^n = 2^;\n")).error);
		assertNotNull(assign(method("\t\t^n^ = 2;\n")).error);
		assertNotNull(assign(method("\t\twhile(^list.size()^ > 0) {\n\t\t}\n")).error);
		assertNotNull(assign(method("\t\tif(n > 0) f(list, ^n + 1^);\n")).error);
		assertNotNull(assign(method("\t\tlist.forEach(s -> System.out.println(^s.length()^));\n")).error);
		assertNotNull(assign(method("\t\tfor(int i = 0, j = ^i + 1^; j < n; j++) {\n\t\t}\n")).error);
		assertNotNull(assign(method("\t\t^missing();^\n")).error);
		assertNotNull(assign("class A {\n\tint x = ^1 + 2^;\n}\n").error);
		assertNotNull(assign(method("\t\tint^ k;\n")).error);
	}

	static SourceChange staticImport(String marked) {
		int at = marked.indexOf('^');
		String text = marked.replace("^", "");
		JavaAnalyzer.Result r = analyze(text);
		StaticImporter.Target t = StaticImporter.find(r, at);
		assertNull(t.error);
		return StaticImporter.apply(r, at, t.choices.get(0));
	}

	static String refusal(String marked) {
		return StaticImporter.find(analyze(marked.replace("^", "")), marked.indexOf('^')).error;
	}

	@Test
	public void everyCallLosesItsQualifier() {
		SourceChange c = staticImport("package p;\n\nimport java.util.List;\n\nclass A {\n\tint f(List<String> l) {\n\t\treturn Math.ma^x(Math.max(1, 2), Math.min(3, l.size()));\n\t}\n}\n");
		assertEquals("package p;\n\nimport static java.lang.Math.max;\n\nimport java.util.List;\n\nclass A {\n\tint f(List<String> l) {\n\t\treturn max(max(1, 2), Math.min(3, l.size()));\n\t}\n}\n", c.text);
		assertEquals("max", c.text.substring(c.selectStart, c.selectStart + c.selectLength));
		compiles(c.text);
	}

	@Test
	public void fullyQualifiedCallsAndLineEndingsWork() {
		SourceChange c = staticImport("class A {\r\n\tObject f() {\r\n\t\treturn java.util.Objects.requireNon^Null(\"\");\r\n\t}\r\n}\r\n");
		assertEquals("import static java.util.Objects.requireNonNull;\r\n\r\nclass A {\r\n\tObject f() {\r\n\t\treturn requireNonNull(\"\");\r\n\t}\r\n}\r\n", c.text);
		compiles(c.text);
	}

	@Test
	public void anUnknownCallFindsItsClass() {
		SourceChange c = staticImport("class A {\n\tint f() {\n\t\treturn ab^s(-1);\n\t}\n}\n");
		assertTrue(c.text, c.text.startsWith("import static java.lang.Math.abs;\n"));
		compiles(c.text);
	}

	@Test
	public void callsThatCannotBeImportedAreRefused() {
		assertNotNull(refusal("class A {\n\tString f() {\n\t\treturn Integer.toSt^ring(1);\n\t}\n}\n"));
		assertNotNull(refusal("class A {\n\tint f(String s) {\n\t\treturn s.len^gth();\n\t}\n}\n"));
		assertNotNull(refusal("class A {\n\tvoid max() {\n\t\tMath.ma^x(1, 2);\n\t}\n}\n"));
		assertNotNull(refusal("import static java.lang.StrictMath.max;\n\nclass A {\n\tvoid g() {\n\t\tMath.ma^x(1, 2);\n\t}\n}\n"));
		assertNotNull(refusal("class A {\n\tint x^;\n}\n"));
	}

	@Test
	public void staticImportsAreSortedAndNotRepeated() {
		String text = "package p;\n\nimport static java.lang.Math.abs;\nimport static java.lang.Math.min;\n\nclass A {}\n";
		String added = ImportEditor.apply(text, ImportEditor.addStaticImport(text, "java.lang.Math.max"));
		assertEquals("package p;\n\nimport static java.lang.Math.abs;\nimport static java.lang.Math.max;\nimport static java.lang.Math.min;\n\nclass A {}\n", added);
		assertNull(ImportEditor.addStaticImport(added, "java.lang.Math.max"));
		assertNull(ImportEditor.addStaticImport("import static java.lang.Math.*;\n", "java.lang.Math.max"));
	}
}
