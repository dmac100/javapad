package javapad.lang.transform;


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

// Inline, Extract Method, Extract Constant, Convert Local Variable to Field, Encapsulate Field, Introduce Parameter.
public class RefactoringsTest {
	static final JavaAnalyzer ANALYZER = analyzer();

	static JavaAnalyzer analyzer() {
		EclipseProject p = new EclipseProject(new File("."));
		p.outputFolder = new File("no-such-output");
		return new JavaAnalyzer(p);
	}

	static JavaAnalyzer.Result analyze(String text) {
		return ANALYZER.analyze(new File("/tmp/A.java"), text);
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

	static int at(String text, String needle) {
		return text.indexOf(needle);
	}

	@Test
	public void aLocalVariableIsInlinedAtItsUses() {
		String text = "class A {\n\tint f(int n) {\n\t\tint doubled = n * 2;\n\t\treturn doubled + 1;\n\t}\n}\n";
		SourceChange change = Inliner.inline(analyze(text), at(text, "int doubled") + 5);
		assertNull(change.error);
		assertEquals("class A {\n\tint f(int n) {\n\t\treturn (n * 2) + 1;\n\t}\n}\n", change.text);
		compiles(change.text);

		String multi = "class A {\n\tint f() {\n\t\tint x = 42;\n\t\treturn x + x;\n\t}\n}\n";
		SourceChange pure = Inliner.inline(analyze(multi), at(multi, "int x") + 4);
		assertNull(pure.error);
		assertEquals("class A {\n\tint f() {\n\t\treturn 42 + 42;\n\t}\n}\n", pure.text);
		compiles(pure.text);
	}

	@Test
	public void inliningIsRefusedWhereItWouldChangeMeaning() {
		String sideFx = "class A {\n\tint f() {\n\t\tint x = next();\n\t\treturn x + x;\n\t}\n\tint next() {\n\t\treturn 1;\n\t}\n}\n";
		assertNotNull(Inliner.inline(analyze(sideFx), at(sideFx, "int x") + 4).error);
		String reassigned = "class A {\n\tint f() {\n\t\tint x = 1;\n\t\tx = 2;\n\t\treturn x;\n\t}\n}\n";
		assertNotNull(Inliner.inline(analyze(reassigned), at(reassigned, "int x") + 4).error);
		String captured = "class A {\n\tint f() {\n\t\tint x = 1;\n\t\tRunnable r = () -> System.out.println(x);\n\t\treturn x;\n\t}\n}\n";
		assertNotNull(Inliner.inline(analyze(captured), at(captured, "int x") + 4).error);
		String field = "class A {\n\tint x;\n\tint f() {\n\t\treturn x;\n\t}\n}\n";
		assertNotNull(Inliner.inline(analyze(field), at(field, "return x")).error);
	}

	@Test
	public void statementsAreExtractedIntoAMethod() {
		String text = "class A {\n\tvoid f(String name, int n) {\n\t\tString greeting = \"Hello, \" + name;\n\t\tSystem.out.println(greeting);\n\t\tSystem.out.println(n * 2);\n\t}\n}\n";
		int from = text.indexOf("String greeting");
		int to = text.indexOf("System.out.println(n * 2);") + "System.out.println(n * 2);".length();
		SourceChange change = MethodExtractor.extract(analyze(text), from, to, "greet");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\t\tgreet(name, n);\n"));
		assertTrue(change.text, change.text.contains("\tprivate void greet(String name, int n) {\n\t\tString greeting = \"Hello, \" + name;\n\t\tSystem.out.println(greeting);\n\t\tSystem.out.println(n * 2);\n\t}"));
		compiles(change.text);
	}

	@Test
	public void extractionReturnsTheVariableLeftForAfter() {
		String text = "class A {\n\tint f(int a, int b) {\n\t\tint total = a + b;\n\t\ttotal = total * 2;\n\t\treturn total + 1;\n\t}\n}\n";
		int from = text.indexOf("int total");
		int to = text.indexOf("total = total * 2;") + "total = total * 2;".length();
		SourceChange change = MethodExtractor.extract(analyze(text), from, to, "twice");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\t\tint total = twice(a, b);\n\t\treturn total + 1;"));
		assertTrue(change.text, change.text.contains("\tprivate int twice(int a, int b) {\n\t\tint total = a + b;\n\t\ttotal = total * 2;\n\t\treturn total;\n\t}"));
		compiles(change.text);
	}

	@Test
	public void extractionAssigningAnOuterVariableTransformsIt() {
		String text = "class A {\n\tvoid f(int a) {\n\t\tint total = 0;\n\t\ttotal = a * 3;\n\t\tSystem.out.println(total);\n\t}\n}\n";
		int from = text.indexOf("total = a * 3;");
		int to = text.indexOf("System.out.println(total);") + "System.out.println(total);".length();
		SourceChange change = MethodExtractor.extract(analyze(text), from, to, "show");
		assertNull(change.error);
		// total is first assigned in the selection and not used after it: the new method declares its own
		assertTrue(change.text, change.text.contains("\t\tshow(a);\n"));
		assertTrue(change.text, change.text.contains("\t\tint total = a * 3;\n"));
		compiles(change.text);
	}

	@Test
	public void extractionWithAReadBeforeTheWritePassesAndReturnsIt() {
		String text = "class A {\n\tint f(int total) {\n\t\ttotal = total + 1;\n\t\tSystem.out.println(total);\n\t\treturn total;\n\t}\n}\n";
		int from = text.indexOf("total = total + 1;");
		int to = text.indexOf("System.out.println(total);") + "System.out.println(total);".length();
		SourceChange change = MethodExtractor.extract(analyze(text), from, to, "inc");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\t\ttotal = inc(total);\n\t\treturn total;"));
		assertTrue(change.text, change.text.contains("\tprivate int inc(int total) {\n\t\ttotal = total + 1;\n\t\tSystem.out.println(total);\n\t\treturn total;\n\t}"));
		compiles(change.text);
	}

	@Test
	public void anExpressionInAnInitializerIsExtracted() {
		String text = "class A {\n\tvoid f(Holder holder) {\n\t\tObject control = holder.editor().getControl();\n\t\tSystem.out.println(control);\n\t}\n}\nclass Holder {\n\tEditor editor() {\n\t\treturn new Editor();\n\t}\n}\nclass Editor {\n\tObject getControl() {\n\t\treturn new Object();\n\t}\n}\n";
		int from = text.indexOf("holder.editor().getControl()");
		int to = from + "holder.editor().getControl()".length();
		MethodExtractor.Plan plan = MethodExtractor.plan(analyze(text), from, to);
		assertNull(plan.error);
		assertEquals("getControl", plan.suggestion);
		SourceChange change = MethodExtractor.extract(analyze(text), from, to, "control");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\t\tObject control = control(holder);\n"));
		assertTrue(change.text, change.text.contains("\tprivate Object control(Holder holder) {\n\t\treturn holder.editor().getControl();\n\t}"));
		compiles(change.text);
	}

	@Test
	public void extractionRefusalsAreKnownBeforeTheNameIsAsked() {
		String text = "class A {\n\tvoid f(Holder holder) {\n\t\tObject control = holder.editor().getControl();\n\t\tSystem.out.println(control);\n\t}\n}\nclass Holder {\n\tEditor editor() {\n\t\treturn new Editor();\n\t}\n}\nclass Editor {\n\tObject getControl() {\n\t\treturn new Object();\n\t}\n}\n";
		// a void call has no value to return
		int from = text.indexOf("System.out.println(control)");
		assertNotNull(MethodExtractor.plan(analyze(text), from, from + "System.out.println(control)".length()).error);
		// a partial expression covers nothing
		int partial = text.indexOf("holder.editor().get");
		assertNotNull(MethodExtractor.plan(analyze(text), partial, partial + "holder.editor().get".length()).error);
		// assigning the selection is not an expression that can be returned
		String assign = "class A {\n\tvoid f() {\n\t\tint total = 0;\n\t\ttotal = total + 1;\n\t}\n}\n";
		int at = assign.indexOf("total = total + 1");
		assertNotNull(MethodExtractor.plan(analyze(assign), at, at + "total = total + 1".length()).error);
		// whole statements that return are refused in the plan too
		String ret = "class A {\n\tint f(int n) {\n\t\tif(n > 0) {\n\t\t\treturn 1;\n\t\t}\n\t\treturn 0;\n\t}\n}\n";
		int rfrom = ret.indexOf("if(n > 0) {");
		int rto = ret.indexOf("return 0;") + "return 0;".length();
		assertNotNull(MethodExtractor.plan(analyze(ret), rfrom, rto).error);
	}

	@Test
	public void constantAndParameterRefusalsAreKnownBeforehand() {
		String text = "class A {\n\tint f(int n) {\n\t\treturn n + 10;\n\t}\n}\n";
		assertNull(ConstantExtractor.refusal(analyze(text), text.indexOf("10"), text.indexOf("10") + 2));
		int plus = text.indexOf("n + 10");
		assertNotNull(ConstantExtractor.refusal(analyze(text), plus, plus + "n + 10".length()));
		assertNull(ParameterIntroducer.refusal(analyze(text), text.indexOf("10"), text.indexOf("10") + 2));
		int n = text.indexOf("return n") + "return ".length();
		assertNotNull(ParameterIntroducer.refusal(analyze(text), n, n + 1));
	}

	@Test
	public void extractionIsRefusedForReturnsAndBreaksOut() {
		String text = "class A {\n\tint f(int n) {\n\t\tif(n > 0) {\n\t\t\treturn 1;\n\t\t}\n\t\treturn 0;\n\t}\n}\n";
		int from = text.indexOf("if(n > 0) {");
		int to = text.indexOf("return 0;") + "return 0;".length();
		assertNotNull(MethodExtractor.extract(analyze(text), from, to, "x").error);
		String loop = "class A {\n\tvoid f() {\n\t\twhile(true) {\n\t\t\tSystem.out.println(1);\n\t\t\tbreak;\n\t\t}\n\t}\n}\n";
		int lfrom = loop.indexOf("System.out.println(1);");
		int lto = loop.indexOf("break;") + "break;".length();
		assertNotNull(MethodExtractor.extract(analyze(loop), lfrom, lto, "x").error);
	}

	@Test
	public void aConstantExpressionBecomesAField() {
		String text = "class A {\n\tint f() {\n\t\treturn 60 * 60;\n\t}\n}\n";
		int from = text.indexOf("60 * 60");
		SourceChange change = ConstantExtractor.extract(analyze(text), from, from + "60 * 60".length(), "SECONDS_IN_HOUR");
		assertNull(change.error);
		assertEquals("class A {\n\tprivate static final int SECONDS_IN_HOUR = 60 * 60;\n\n\tint f() {\n\t\treturn SECONDS_IN_HOUR;\n\t}\n}\n", change.text);
		compiles(change.text);
		assertNotNull(ConstantExtractor.extract(analyze(text), text.indexOf("return"), text.indexOf("return") + 6, "X").error);
	}

	@Test
	public void aLocalBecomesAField() {
		String text = "class A {\n\tint limit;\n\tvoid f(int n) {\n\t\tint local = n + 1;\n\t\tlimit = local;\n\t}\n}\n";
		SourceChange refused = FieldConverter.convert(analyze(text), at(text, "int local") + 5);
		assertNotNull(refused.error); // the initializer uses a parameter

		String ok = "class A {\n\tint limit;\n\tvoid f() {\n\t\tint local = 41 + 1;\n\t\tlimit = local;\n\t}\n}\n";
		SourceChange change = FieldConverter.convert(analyze(ok), at(ok, "int local") + 5);
		assertNull(change.error);
		assertEquals("class A {\n\tprivate int local = 41 + 1;\n\n\tint limit;\n\tvoid f() {\n\t\tlimit = local;\n\t}\n}\n", change.text);
		compiles(change.text);
	}

	@Test
	public void aFieldIsEncapsulated() {
		String text = "class A {\n\tpublic int count;\n\tvoid bump() {\n\t\tcount += 1;\n\t}\n}\nclass B {\n\tvoid use(A a) {\n\t\ta.count = a.count + 1;\n\t\tSystem.out.println(a.count);\n\t}\n}\n";
		SourceChange change = FieldEncapsulator.encapsulate(analyze(text), at(text, "int count") + 4);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\tprivate int count;"));
		assertTrue(change.text, change.text.contains("public int getCount()"));
		assertTrue(change.text, change.text.contains("public void setCount(int count)"));
		assertTrue(change.text, change.text.contains("setCount(getCount() + (1));"));
		assertTrue(change.text, change.text.contains("a.setCount(a.getCount() + 1);"));
		assertTrue(change.text, change.text.contains("System.out.println(a.getCount());"));
		compiles(change.text);
	}

	@Test
	public void aParameterIsIntroducedAndCallersPassTheValue() {
		String text = "class A {\n\tint f(int n) {\n\t\treturn n + 10;\n\t}\n\tint g() {\n\t\treturn f(1) + f(2);\n\t}\n}\n";
		int from = text.indexOf("10");
		SourceChange change = ParameterIntroducer.introduce(analyze(text), from, from + 2, "offset");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("int f(int n, int offset)"));
		assertTrue(change.text, change.text.contains("return n + offset;"));
		assertTrue(change.text, change.text.contains("return f(1, 10) + f(2, 10);"));
		compiles(change.text);
	}
}
