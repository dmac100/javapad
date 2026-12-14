package javapad.feature.debugger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import org.junit.Test;

public class ReplTest {
	@Test
	public void knowsWhenInputIsFinished() {
		assertTrue(Repl.complete("int x = 1;"));
		assertTrue(Repl.complete("int x = 1"));
		assertTrue(Repl.complete("x + 1"));
		assertTrue(Repl.complete("if(x) { x++; }"));
		assertFalse(Repl.complete(""));
		assertFalse(Repl.complete("for(int i = 0; i < 3; i++) {"));
		assertFalse(Repl.complete("int x ="));
		assertFalse(Repl.complete("String s = \"open"));
		assertFalse(Repl.complete("foo(1,"));
		assertFalse(Repl.complete("/* comment"));
	}

	@Test
	public void rewritesThisOnlyInCode() {
		assertEquals("__this.count + x", Repl.rewriteThis("this.count + x"));
		assertEquals("\"this\" + __this", Repl.rewriteThis("\"this\" + this"));
		assertEquals("thisx + __this", Repl.rewriteThis("thisx + this"));
		assertEquals("// this\n__this", Repl.rewriteThis("// this\nthis"));
	}

	@Test
	public void movesTheCaretWithRewrittenThis() {
		int[] caret = {5};
		assertEquals("__this.count + 1", Repl.rewriteThis("this.count + 1", caret));
		assertEquals(7, caret[0]);
		caret[0] = 0;
		Repl.rewriteThis("this.count", caret);
		assertEquals(0, caret[0]);
	}

	@Test
	public void wrapsCompletionWithTheContext() {
		Repl repl = new Repl(null, "");
		String source = "package p;\n\nimport java.util.regex.Pattern;\n\nclass A {\n\tint total;\n}\n";
		repl.reset(null, "p.A", source, Collections.<Debugger.Variable>emptyList(), 0);
		Repl.Wrapper wrapper = repl.completionUnit("Pattern.co", 10);
		assertTrue(wrapper.text.contains("import java.util.regex.Pattern;"));
		assertTrue(wrapper.text.contains("class JpReplCompletion"));
		assertTrue(wrapper.text.contains("void run()"));
		assertTrue(wrapper.text.startsWith("Pattern.co", wrapper.start));
	}

	@Test
	public void namesTypesAsSourceDoes() {
		assertEquals("p.A.B", Repl.sourceType("p.A$B"));
		assertEquals("p.A.B[]", Repl.sourceType("p.A$B[]"));
		assertEquals("java.lang.Object", Repl.sourceType("p.A$1"));
		assertEquals("java.lang.Object", Repl.sourceType("p.A$1Local"));
		assertEquals("int", Repl.sourceType("int"));
	}

	@Test
	public void findsTheLastStatement() {
		assertEquals(-1, Repl.lastTopLevelSemicolon("x + 1"));
		assertEquals(6, Repl.lastTopLevelSemicolon("foo(); x + 1"));
		assertEquals(4, Repl.lastTopLevelSemicolon("a;b; "));
		assertEquals(-1, Repl.lastTopLevelSemicolon("if(x) { y(); } z"));
		assertEquals(10, Repl.lastTopLevelSemicolon("s = \"a;b\"; t"));
	}

	@Test
	public void spotsIncrements() {
		assertTrue(Repl.INCREMENT.matcher("i++").matches());
		assertTrue(Repl.INCREMENT.matcher("++i").matches());
		assertTrue(Repl.INCREMENT.matcher(" i -- ").matches());
		assertFalse(Repl.INCREMENT.matcher("i += 1").matches());
	}
}
