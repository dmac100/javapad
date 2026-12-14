package javapad.feature.junit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

public class TestFixerTest {
	static TestResult failed(String cls, String name, String message, int line) {
		String trace = "java.lang.AssertionError: " + message + "\n\tat " + cls + "." + name + "(" + simple(cls) + ".java:" + line + ")";
		return new TestResult(cls, name, 0, TestResult.FAILED, message, trace);
	}

	static String simple(String cls) {
		return cls.substring(cls.lastIndexOf('.') + 1);
	}

	@Test
	public void replacesNumericExpectedValue() {
		String source = "package p;\nimport static org.junit.Assert.*;\nclass T {\n\t@Test void adds() {\n\t\tassertEquals(3, add(1, 2));\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("p.T", "adds", "expected:<3> but was:<4>", 5));
		assertTrue(fixed.changed());
		assertEquals(1, fixed.count);
		assertTrue(fixed.content.contains("assertEquals(4, add(1, 2));"));
	}

	@Test
	public void replacesJunit5StringExpectedValue() {
		String source = "class T {\n\tvoid s() {\n\t\tassertEquals(\"old\", name());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "s", "expected: <old> but was: <new \"value\">", 3));
		assertTrue(fixed.content.contains("assertEquals(\"new \\\"value\\\"\", name());"));
	}

	@Test
	public void replacesCharAndBooleanValues() {
		String source = "class T {\n\tvoid c() { assertEquals('a', ch()); }\n\tvoid b() { assertEquals(true, flag()); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, Arrays.asList(
			failed("T", "c", "expected:<a> but was:<b>", 2),
			failed("T", "b", "expected:<true> but was:<false>", 3)));
		assertEquals(2, fixed.count);
		assertTrue(fixed.content.contains("assertEquals('b', ch());"));
		assertTrue(fixed.content.contains("assertEquals(false, flag());"));
	}

	@Test
	public void keepsTheMessageArgumentFirst() {
		String source = "class T {\n\tvoid m() {\n\t\tassertEquals(\"why\", 1, value());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "m", "expected: <1> but was: <2>", 3));
		assertTrue(fixed.content.contains("assertEquals(\"why\", 2, value());"));
	}

	@Test
	public void replacesArrayExpectedValue() {
		String source = "class T {\n\tvoid a() {\n\t\tassertArrayEquals(new int[] {1, 2}, values());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "a", "array contents differ at index [1], expected: <2> but was: <3>", 3));
		assertTrue(fixed.content.contains("assertArrayEquals(new int[] {1, 3}, values());"));
	}

	@Test
	public void fixesEveryFailureInOneFile() {
		String source = "class T {\n\tvoid a() { assertEquals(1, one()); }\n\tvoid b() { assertEquals(2, two()); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, Arrays.asList(
			failed("T", "a", "expected:<1> but was:<10>", 2),
			failed("T", "b", "expected:<2> but was:<20>", 3)));
		assertEquals(2, fixed.count);
		assertTrue(fixed.content.contains("assertEquals(10, one());"));
		assertTrue(fixed.content.contains("assertEquals(20, two());"));
	}

	@Test
	public void leavesOtherFailuresAlone() {
		String source = "class T {\n\tvoid a() { assertTrue(flag()); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "a", "expected exception", 2));
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void findsTheAssertionWithoutAStackTrace() {
		String source = "import org.junit.Test;\nclass T {\n\t@Test void a() {\n\t\tint x = 1;\n\t\tassertEquals(1, x);\n\t}\n}\n";
		TestResult noTrace = new TestResult("T", "a", 0, TestResult.FAILED, "expected:<1> but was:<2>", "");
		TestFixer.Result fixed = TestFixer.fix(source, noTrace);
		assertTrue(fixed.content.contains("assertEquals(2, x);"));
	}

	@Test
	public void conflictingParameterizedValuesAreNotChanged() {
		String source = "class T {\n\tvoid a() { assertEquals(0, value()); }\n}\n";
		TestResult first = failed("T", "a", "expected:<0> but was:<1>", 2);
		TestResult second = failed("T", "a", "expected:<0> but was:<2>", 2);
		TestFixer.Result fixed = TestFixer.fix(source, Arrays.asList(first, second));
		assertFalse(fixed.changed());
	}

	@Test
	public void keepsTheMessageLastForJunit5() {
		String source = "import static org.junit.jupiter.api.Assertions.*;\nclass T {\n\tvoid s() {\n\t\tassertEquals(\"abc\", name(), \"why\");\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "s", "expected: <abc> but was: <xyz>", 4));
		assertTrue(fixed.content.contains("assertEquals(\"xyz\", name(), \"why\");"));
	}

	@Test
	public void keepsANonLiteralJunit4MessageFirst() {
		String source = "import static org.junit.Assert.*;\nclass T {\n\tvoid m() {\n\t\tassertEquals(msg, 1, value());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "m", "expected:<1> but was:<2>", 4));
		assertTrue(fixed.content.contains("assertEquals(msg, 2, value());"));
	}

	@Test
	public void stripsJunit4ComparisonFailureMarkers() {
		String source = "import static org.junit.Assert.*;\nclass T {\n\tvoid s() {\n\t\tassertEquals(\"hello world\", name());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "s", "expected:<hello [world]> but was:<hello [there]>", 4));
		assertTrue(fixed.content.contains("assertEquals(\"hello there\", name());"));
	}

	@Test
	public void leavesTruncatedJunit4ComparisonFailuresAlone() {
		String source = "import static org.junit.Assert.*;\nclass T {\n\tvoid s() {\n\t\tassertEquals(\"a long common prefix abc that goes on\", name());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "s",
			"expected:<...a long common prefix [abc] that goes on...> but was:<...a long common prefix [def] that goes on...>", 4));
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void doesNotOverwriteNonLiteralExpectedValues() {
		String source = "class T {\n\tstatic final int EXPECTED = 1;\n\tvoid a() { assertEquals(EXPECTED, value()); }\n\tvoid b() { assertEquals(expected, value()); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, Arrays.asList(
			failed("T", "a", "expected:<1> but was:<2>", 3),
			failed("T", "b", "expected:<1> but was:<2>", 4)));
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void doesNotMistakeAnActualLiteralForANonLiteralExpectedValue() {
		String source = "class T {\n\tvoid a() { assertEquals(EXPECTED, \"old\"); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "a", "expected:<old> but was:<new>", 2));
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void doesNotOverwriteAJunit4MessageThatLooksLikeTheExpectedValue() {
		String source = "import static org.junit.Assert.*;\nclass T {\n\tstatic final String EXPECTED = \"new\";\n\tvoid a() { assertEquals(\"new\", EXPECTED, \"old\"); }\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "a", "expected:<new> but was:<old>", 4));
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void writesNullWhenAnExpectedStringWasActuallyNull() {
		String source = "class T {\n\tvoid s() {\n\t\tassertEquals(\"abc\", name());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "s", "expected: <abc> but was: <null>", 3));
		assertTrue(fixed.content.contains("assertEquals(null, name());"));
	}

	@Test
	public void doesNotUseAnAssertionInTheNextMethodWithoutATrace() {
		String source = "import org.junit.Test;\nclass T {\n\t@Test void a() {\n\t\tint x = 1;\n\t}\n\t@Test void b() {\n\t\tassertEquals(1, value());\n\t}\n}\n";
		TestResult noTrace = new TestResult("T", "a", 0, TestResult.FAILED, "expected:<1> but was:<2>", "");
		TestFixer.Result fixed = TestFixer.fix(source, noTrace);
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void doesNotUseAnAmbiguousAssertionWithoutATrace() {
		String source = "import org.junit.Test;\nclass T {\n\t@Test void a() {\n\t\tassertEquals(0, zero());\n\t\tassertEquals(1, value());\n\t}\n}\n";
		TestResult noTrace = new TestResult("T", "a", 0, TestResult.FAILED, "expected:<1> but was:<2>", "");
		TestFixer.Result fixed = TestFixer.fix(source, noTrace);
		assertFalse(fixed.changed());
		assertEquals(source, fixed.content);
	}

	@Test
	public void readsTheLineFromTheTestClassFrameOnly() {
		String trace = "\tat org.junit.Assert.failNotEquals(Assert.java:115)\n\tat p.T.a(T.java:5)\n";
		TestResult mixed = new TestResult("p.T", "a", 0, TestResult.FAILED, "expected:<1> but was:<2>", trace);
		assertEquals(5, TestFixer.failureLine(mixed, "p.T"));

		TestResult other = new TestResult("p.T", "a", 0, TestResult.FAILED, "expected:<1> but was:<2>",
			"\tat org.junit.Assert.failNotEquals(Assert.java:115)\n");
		assertEquals(-1, TestFixer.failureLine(other, "p.T"));
	}

	@Test
	public void readsHamcrestAndIndexedValues() {
		TestResult hamcrest = new TestResult("T", "a", 0, TestResult.FAILED, "expected: is <foo> but: was <bar>", "");
		TestFixer.Values values = TestFixer.values(hamcrest);
		assertEquals("foo", values.expected);
		assertEquals("bar", values.actual);
		assertEquals(-1, values.index);

		TestResult indexed = new TestResult("T", "a", 0, TestResult.FAILED,
			"arrays first differed at element [2]; expected:<3> but was:<4>", "");
		values = TestFixer.values(indexed);
		assertEquals("3", values.expected);
		assertEquals("4", values.actual);
		assertEquals(2, values.index);
	}

	@Test
	public void keepsAnArrayInitializersLineBreaks() {
		String source = "class T {\n\tvoid a() {\n\t\tassertArrayEquals(new int[] {\n\t\t\t1,\n\t\t\t2,\n\t\t\t3\n\t\t}, values());\n\t}\n}\n";
		TestFixer.Result fixed = TestFixer.fix(source, failed("T", "a", "array contents differ at index [1], expected: <2> but was: <3>", 3));
		assertTrue(fixed.content.contains("\t\t\t1,\n\t\t\t3,\n\t\t\t3\n"));
	}
}
