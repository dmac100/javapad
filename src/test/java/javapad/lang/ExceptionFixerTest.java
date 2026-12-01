package javapad.lang;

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

// The quick fixes for an unhandled checked exception.
public class ExceptionFixerTest {
	static final JavaAnalyzer ANALYZER = analyzer();

	static JavaAnalyzer analyzer() {
		EclipseProject p = new EclipseProject(new File("."));
		p.outputFolder = new File("no-such-output");
		return new JavaAnalyzer(p);
	}

	static JavaAnalyzer.Result analyze(String text) {
		return ANALYZER.analyze(new File("/tmp/A.java"), text);
	}

	static SourceChange throwsFix(String text, int line) {
		return ExceptionFixer.declareThrows(analyze(text), line);
	}

	static SourceChange catchFix(String text, int line) {
		return ExceptionFixer.catchException(analyze(text), line);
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

	@Test
	public void aThrowsClauseIsAddedAndTheTypeImported() {
		String text = "class A {\n\tvoid f() {\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		SourceChange c = throwsFix(text, 3);
		assertNull(c.error);
		assertTrue(c.text, c.text.startsWith("import java.io.FileNotFoundException;\n\n"));
		assertTrue(c.text, c.text.contains("void f() throws FileNotFoundException {"));
		assertEquals("FileNotFoundException", c.text.substring(c.selectStart, c.selectStart + c.selectLength));
		compiles(c.text);
	}

	@Test
	public void aConstructorCanAddAThrowsClause() {
		String text = "class A {\n\tA() {\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		SourceChange c = throwsFix(text, 3);
		assertNull(c.error);
		assertTrue(c.text, c.text.contains("A() throws FileNotFoundException {"));
		compiles(c.text);
	}

	@Test
	public void aCompactConstructorCannotTakeAThrowsClause() {
		String text = "record R(int x) {\n\tR {\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		SourceChange c = throwsFix(text, 3);
		assertNotNull(c.error);
	}

	@Test
	public void anExistingThrowsClauseIsExtended() {
		String text = "class A {\n"
			+ "\tvoid m() throws java.io.IOException, java.sql.SQLException {\n\t}\n"
			+ "\tvoid f() throws java.io.IOException {\n"
			+ "\t\tm();\n"
			+ "\t}\n"
			+ "}\n";
		SourceChange c = throwsFix(text, 5);
		assertNull(c.error);
		assertTrue(c.text, c.text.contains("void f() throws java.io.IOException, SQLException {"));
		compiles(c.text);
	}

	@Test
	public void theStatementIsWrappedInATryCatch() {
		String text = "class A {\n\tvoid f() {\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		SourceChange c = catchFix(text, 3);
		assertNull(c.error);
		assertTrue(c.text, c.text.contains("\t\ttry {\n\t\t\tnew java.io.FileInputStream(\"x\");\n\t\t} catch (FileNotFoundException e) {"));
		compiles(c.text);
	}

	@Test
	public void aTypeDeclaredInTheFileNeedsNoImport() {
		String text = "class A {\n"
			+ "\tstatic class E extends Exception {\n\t}\n"
			+ "\tvoid m() throws E {\n\t}\n"
			+ "\tvoid f() {\n"
			+ "\t\tm();\n"
			+ "\t}\n"
			+ "}\n";
		SourceChange thrown = throwsFix(text, 7);
		assertNull(thrown.error);
		assertTrue(thrown.text, !thrown.text.contains("import"));
		assertTrue(thrown.text, thrown.text.contains("void f() throws E {"));
		compiles(thrown.text);
		SourceChange caught = catchFix(text, 7);
		assertNull(caught.error);
		assertTrue(caught.text, !caught.text.contains("import"));
		assertTrue(caught.text, caught.text.contains("catch (E e) {"));
		compiles(caught.text);
	}

	@Test
	public void aReturnStatementStillFinishesAfterTheCatch() {
		String text = "class A {\n\tObject f() {\n\t\treturn new java.io.FileInputStream(\"x\");\n\t}\n}\n";
		SourceChange c = catchFix(text, 3);
		assertNull(c.error);
		assertTrue(c.text, c.text.contains("throw new RuntimeException(e);"));
		compiles(c.text);
	}

	@Test
	public void anInitializerCanOnlyUseTheCatchFix() {
		String text = "class A {\n\t{\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		ExceptionFixer.Target target = ExceptionFixer.find(r, 3);
		assertTrue(target.canCatch);
		assertTrue(!target.canThrow);
		assertNotNull(throwsFix(text, 3).error);
		assertNull(catchFix(text, 3).error);
	}

	@Test
	public void theLineAndTheExceptionAreFound() {
		String text = "class A {\n\tvoid f() {\n\t\tnew java.io.FileInputStream(\"x\");\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		ExceptionFixer.Target target = ExceptionFixer.find(r, 3);
		assertEquals(1, target.exceptions.size());
		assertEquals("java.io.FileNotFoundException", target.exceptions.get(0));
		assertEquals(2, ExceptionFixer.fixes(r, 3).size());
		assertTrue(ExceptionFixer.find(r, 2).error != null);
	}
}
