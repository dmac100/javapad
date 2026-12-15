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

// Toggle/Add/Remove block comment, Generate Element Comment, Sort Members, Surround With.
public class SourceEditsTest {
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

	@Test
	public void linesAreCommentedAndUncommented() {
		String text = "class A {\n\tvoid f() {\n\t\tint x = 1;\n\n\t\tint y = 2;\n\t}\n}\n";
		int from = text.indexOf("int x");
		int to = text.indexOf("int y = 2;") + "int y = 2;".length();
		String commented = CommentLines.toggle(text, from, to);
		assertEquals("class A {\n\tvoid f() {\n\t\t// int x = 1;\n\n\t\t// int y = 2;\n\t}\n}\n", commented);
		assertEquals(text, CommentLines.toggle(commented, from, to + 2));
		// caret only: its line
		String one = CommentLines.toggle(text, from + 2, from + 2);
		assertTrue(one, one.contains("\t\t// int x = 1;\n\n\t\tint y = 2;"));
	}

	@Test
	public void blockCommentsWrapAndUnwrap() {
		String text = "void f() {\n\tint x = 1;\n}\n";
		String wrapped = CommentLines.addBlock(text, 0, text.length());
		assertEquals("/* void f() {\n\tint x = 1;\n} */\n", wrapped);
		assertEquals(text, CommentLines.removeBlock(wrapped, 3, 5));
		String multi = "int x = 1;\nint y = 2;\n";
		String wrappedMulti = CommentLines.addBlock(multi, multi.indexOf("int x"), multi.indexOf("int y") + 1);
		assertEquals("/* int x = 1;\nint y = 2; */\n", wrappedMulti);
		assertEquals(multi, CommentLines.removeBlock(wrappedMulti, 5, 6));
		// a nested opener is refused rather than broken
		assertNull(CommentLines.addBlock("/* x */\nint y;\n", 0, 5));
		assertNull(CommentLines.removeBlock("int y;\n", 0, 3));
	}

	@Test
	public void elementCommentStubsTheDeclarationAtTheCursor() {
		String text = "class A {\n\t/**\n\t * Existing.\n\t */\n\tint done;\n\n\tpublic int add(int a, int b) throws java.io.IOException {\n\t\treturn a + b;\n\t}\n}\n";
		SourceChange refused = ElementComment.add(analyze(text), text.indexOf("int done"));
		assertNotNull(refused.error);
		SourceChange change = ElementComment.add(analyze(text), text.indexOf("return a + b"));
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\t/**\n\t * TODO\n\t *\n\t * @param a TODO\n\t * @param b TODO\n\t * @return TODO\n\t * @throws java.io.IOException TODO\n\t */\n\tpublic int add(int a, int b)"));
		assertEquals("TODO", change.text.substring(change.selectStart, change.selectStart + change.selectLength));
		compiles(change.text);
	}

	@Test
	public void membersSortWithTheirComments() {
		String text = "class A {\n\tint zebra;\n\n\t/** The method. */\n\tvoid apple() {\n\t}\n\n\tA() {\n\t}\n\n\tstatic int count;\n\n\tvoid Banana() {\n\t}\n}\n";
		SourceChange change = MemberSorter.sort(analyze(text), text.indexOf("void apple"));
		assertNull(change.error);
		String expected = "class A {\n\tstatic int count;\n\n\tint zebra;\n\n\tA() {\n\t}\n\n\t/** The method. */\n\tvoid apple() {\n\t}\n\n\tvoid Banana() {\n\t}\n}\n";
		assertEquals(expected, change.text);
		compiles(change.text);
		String enumText = "enum A {\n\tY, X;\n}\n";
		assertNotNull(MemberSorter.sort(analyze(enumText), enumText.indexOf("Y")).error);
	}

	@Test
	public void surroundingWrapsSelectedStatements() {
		String text = "class A {\n\tvoid f() {\n\t\tSystem.out.println(\"hi\");\n\t\tint x = 1;\n\t}\n}\n";
		int from = text.indexOf("System.out.println");
		int to = text.indexOf("int x = 1;") + "int x = 1;".length();
		SourceChange change = Surrounder.surround(analyze(text), from, to, Surrounder.Template.TRY_CATCH);
		assertNull(change.error);
		assertEquals("class A {\n\tvoid f() {\n\t\ttry {\n\t\t\tSystem.out.println(\"hi\");\n\t\t\tint x = 1;\n\t\t} catch(Exception e) {\n\t\t\t// TODO Auto-generated catch block\n\t\t\te.printStackTrace();\n\t\t}\n\t}\n}\n", change.text);
		compiles(change.text);

		String ifText = "class A {\n\tvoid f() {\n\t\tf();\n\t}\n\tvoid g() {\n\t}\n}\n";
		SourceChange caret = Surrounder.surround(analyze(ifText), ifText.indexOf("f();") + 1, ifText.indexOf("f();") + 1, Surrounder.Template.IF);
		assertNull(caret.error);
		assertTrue(caret.text, caret.text.contains("\t\tif(true) {\n\t\t\tf();\n\t\t}"));
		assertEquals("true", caret.text.substring(caret.selectStart, caret.selectStart + caret.selectLength));
		compiles(caret.text);
	}

	@Test
	public void surroundingRefusalsAreKnownBeforeChoosingATemplate() {
		String text = "class A {\n\tvoid f() {\n\t\tint x = 1;\n\t\tSystem.out.println(x);\n\t}\n}\n";
		// a whole statement is fine
		int from = text.indexOf("System.out.println(x);");
		assertNull(Surrounder.refusal(analyze(text), from, from + "System.out.println(x);".length()));
		// a declaration used after the selection is not, whatever the template
		int decl = text.indexOf("int x = 1;");
		assertNotNull(Surrounder.refusal(analyze(text), decl, decl + "int x = 1;".length()));
		// and neither is a partial statement
		assertNotNull(Surrounder.refusal(analyze(text), text.indexOf("println(x"), text.indexOf("x)")));
	}

	@Test
	public void surroundingADeclarationUsedAfterwardsIsRefused() {
		String text = "class A {\n\tvoid f() {\n\t\tint x = 1;\n\t\tSystem.out.println(x);\n\t}\n}\n";
		int from = text.indexOf("int x = 1;");
		int to = from + "int x = 1;".length();
		assertNotNull(Surrounder.surround(analyze(text), from, to, Surrounder.Template.IF).error);
		// and a partial statement is refused too
		assertNotNull(Surrounder.surround(analyze(text), text.indexOf("println(x") , text.indexOf("x)"), Surrounder.Template.WHILE).error);
	}
}
