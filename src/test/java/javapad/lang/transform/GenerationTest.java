package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javapad.model.EclipseProject;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import org.junit.Test;

// Source > Generate ... : getters and setters, constructors, hashCode/equals/toString, override and delegate stubs.
public class GenerationTest {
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

	static int cursor(String body) {
		return body.indexOf("void f()");
	}

	@Test
	public void gettersAndSettersAreGeneratedForFieldsThatLackThem() {
		String text = "class A {\n\tprivate String name;\n\tprivate boolean active;\n\tprivate final int id = 0;\n\tpublic String getName() {\n\t\treturn name;\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		GettersAndSetters.Plan plan = GettersAndSetters.plan(r, text.indexOf("private String"));
		assertNull(plan.error);
		List<String> labels = new ArrayList<String>();
		for(GettersAndSetters.Choice c : plan.choices) {
			labels.add(c.label);
		}
		assertEquals(Arrays.asList("setName(String) : void", "isActive() : boolean", "setActive(boolean) : void", "getId() : int"), labels);
		SourceChange change = GettersAndSetters.generate(r, text.indexOf("private String"), plan.choices);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\tpublic boolean isActive() {\n\t\treturn this.active;\n\t}"));
		assertTrue(change.text, change.text.contains("\tpublic void setName(String name) {\n\t\tthis.name = name;\n\t}"));
		assertEquals("setName", change.text.substring(change.selectStart, change.selectStart + change.selectLength));
		compiles(change.text);
	}

	@Test
	public void constructorUsingFieldsAndFromSuperclass() {
		String text = "class A {\n\tprivate String name;\n\tprivate int n;\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		SourceChange change = ConstructorGenerator.generateUsingFields(r, text.indexOf("private String"), Arrays.asList("name", "n"));
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("\tpublic A(String name, int n) {\n\t\tthis.name = name;\n\t\tthis.n = n;\n\t}"));
		compiles(change.text);
		assertNotNull(ConstructorGenerator.generateUsingFields(analyze(change.text), change.text.indexOf("private String"), Arrays.asList("name", "n")).error);

		String sup = "class Base {\n\tprotected Base(String s, int n) {\n\t}\n}\nclass A extends Base {\n\tA() {\n\t\tsuper(\"\", 0);\n\t}\n}\n";
		JavaAnalyzer.Result sr = analyze(sup);
		ConstructorGenerator.SuperPlan plan = ConstructorGenerator.planSuper(sr, sup.indexOf("class A extends"));
		assertNull(plan.error);
		assertEquals(1, plan.choices.size());
		SourceChange added = ConstructorGenerator.generateSuper(sr, sup.indexOf("class A extends"), plan.choices);
		assertNull(added.error);
		assertTrue(added.text, added.text.contains("\tpublic A(String s, int n) {\n\t\tsuper(s, n);\n\t}"));
		compiles(added.text);
	}

	@Test
	public void hashCodeEqualsAndToStringReplaceExisting() {
		String text = "class A {\n\tprivate String name;\n\tprivate int[] scores;\n\tprivate double ratio;\n\n\t@Override\n\tpublic String toString() {\n\t\treturn \"old\";\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		SourceChange change = ObjectMethods.generateToString(r, text.indexOf("private String"), null);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("import java.util.Arrays;"));
		assertTrue(change.text, change.text.contains("return \"A[name=\" + name + \", scores=\" + Arrays.toString(scores) + \", ratio=\" + ratio + \"]\";"));
		assertEquals(text.replace("\t@Override\n\tpublic String toString() {\n\t\treturn \"old\";\n\t}\n", "\t@Override\n\tpublic String toString() {\n\t\treturn \"A[name=\" + name + \", scores=\" + Arrays.toString(scores) + \", ratio=\" + ratio + \"]\";\n\t}\n").replace("class A {", "import java.util.Arrays;\n\nclass A {"), change.text);
		compiles(change.text);

		SourceChange both = ObjectMethods.generateHashEquals(analyze(change.text), change.text.indexOf("private String"), null);
		assertNull(both.error);
		assertTrue(both.text, both.text.contains("Float.compare") == false);
		assertTrue(both.text, both.text.contains("Double.compare(ratio, other.ratio) == 0"));
		assertTrue(both.text, both.text.contains("Arrays.equals(scores, other.scores)"));
		assertTrue(both.text, both.text.contains("(name == null ? other.name == null : name.equals(other.name))"));
		assertTrue(both.text, both.text.contains("Arrays.hashCode(scores)"));
		assertTrue(both.text, both.text.contains("(name == null ? 0 : name.hashCode())"));
		assertTrue(both.text, both.text.contains("(int)(Double.doubleToLongBits(ratio) ^ (Double.doubleToLongBits(ratio) >>> 32))"));
		compiles(both.text);
		// generating again replaces rather than duplicating
		SourceChange again = ObjectMethods.generateHashEquals(analyze(both.text), both.text.indexOf("private String"), null);
		assertNull(again.error);
		assertEquals(both.text, again.text);
		compiles(again.text);
	}

	@Test
	public void overrideStubsUseTheTypesOfThisClass() {
		String text = "abstract class Base<T> {\n\tpublic abstract T convert(T in);\n\tpublic int twice(int n) {\n\t\treturn n * 2;\n\t}\n\tprotected String name(Object o) throws java.io.IOException {\n\t\treturn \"\";\n\t}\n}\nclass A extends Base<String> {\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		MethodStubs.Plan plan = MethodStubs.planOverride(r, text.indexOf("class A extends"));
		assertNull(plan.error);
		List<MethodStubs.Choice> picked = new ArrayList<MethodStubs.Choice>();
		for(MethodStubs.Choice c : plan.choices) {
			if(c.label.contains("convert") || c.label.contains("name(")) {
				picked.add(c);
			}
		}
		assertEquals(2, picked.size());
		SourceChange change = MethodStubs.generateOverride(r, text.indexOf("class A extends"), picked);
		assertNull(change.error);
		// convert keeps T bound to String by the extends clause, and name keeps its throws
		assertTrue(change.text, change.text.contains("public String convert(String in)"));
		assertTrue(change.text, change.text.contains("protected String name(Object o) throws java.io.IOException"));
		compiles(change.text);
	}

	@Test
	public void delegateMethodsCallTheField() {
		String text = "class A {\n\tprivate final java.util.List<String> items = new java.util.ArrayList<String>();\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		MethodStubs.Plan plan = MethodStubs.planDelegates(r, text.indexOf("private final"), "items");
		assertNull(plan.error);
		List<MethodStubs.Choice> picked = new ArrayList<MethodStubs.Choice>();
		for(MethodStubs.Choice c : plan.choices) {
			if(c.label.endsWith(".size()") || c.label.equals("List.add(E)")) {
				picked.add(c);
			}
		}
		assertEquals(2, picked.size());
		SourceChange change = MethodStubs.generateDelegates(r, text.indexOf("private final"), "items", picked);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("return this.items.size();"));
		assertTrue(change.text, change.text.contains("return this.items.add(s);") || change.text.contains("this.items.add("));
		compiles(change.text);
	}

	@Test
	public void anEmptyFieldSelectionMeansNoFieldsNotAllFields() {
		String text = "class A {\n\tprivate String name;\n\tprivate int n;\n}\n";
		SourceChange toString = ObjectMethods.generateToString(analyze(text), text.indexOf("private String"), new ArrayList<String>());
		assertNull(toString.error);
		assertTrue(toString.text, toString.text.contains("return \"A[]\";"));
		SourceChange both = ObjectMethods.generateHashEquals(analyze(text), text.indexOf("private String"), new ArrayList<String>());
		assertNull(both.error);
		assertTrue(both.text, both.text.contains("\t\treturn true;\n"));
		assertTrue(both.text, both.text.contains("\treturn 1;\n"));
		compiles(both.text);
	}

	@Test
	public void generationOutsideATypeIsRefused() {
		String text = "package p;\n\nclass A {\n}\n";
		assertNotNull(GettersAndSetters.plan(analyze(text), 2).error);
		String enumText = "enum A {\n\tX;\n\tint n;\n}\n";
		assertNotNull(ObjectMethods.plan(analyze(enumText), enumText.indexOf("int n")).error);
		assertNotNull(MethodStubs.planOverride(analyze(enumText), enumText.indexOf("int n")).error);
	}
}
