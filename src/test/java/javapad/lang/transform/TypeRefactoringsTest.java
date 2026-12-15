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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javapad.model.EclipseProject;
import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import org.junit.Test;

// Pull Up / Push Down, Extract Superclass / Interface / Class, Generalize Declared Type,
// Convert Anonymous Class to Nested, Move Type to New File, Externalize Strings.
public class TypeRefactoringsTest {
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
	public void pullUpMovesMembersToTheSuperclassInThisFile() {
		String text = "class Base {\n\tint baseField;\n}\nclass A extends Base {\n\tprivate int count;\n\tint bump() {\n\t\tcount++;\n\t\treturn count;\n\t}\n}\n";
		PullUp.Plan plan = PullUp.plan(analyze(text), text.indexOf("int bump"));
		assertNull(plan.error);
		assertEquals("Base", plan.superName);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			labels.add(choice.label);
		}
		assertEquals(Arrays.asList("count : int", "bump() : int"), labels);
		SourceChange change = PullUp.pull(analyze(text), text.indexOf("int bump"), labels);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("class Base {\n\tint baseField;\n\n\tprotected int count;\n\n\tint bump() {\n\t\tcount++;\n\t\treturn count;\n\t}\n}"));
		assertTrue(change.text, change.text.contains("class A extends Base {\n}"));
		compiles(change.text);
	}

	@Test
	public void pullUpRefusesOutsideThisFileAndForMembersLeftBehind() {
		String library = "class A extends java.util.ArrayList<String> {\n\tint count;\n}\n";
		assertNotNull(PullUp.plan(analyze(library), library.indexOf("int count")).error);
		String usesLeftBehind = "class Base {\n}\nclass A extends Base {\n\tint count;\n\tint other;\n\tint bump() {\n\t\treturn count + other;\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(usesLeftBehind);
		PullUp.Plan plan = PullUp.plan(r, usesLeftBehind.indexOf("int bump"));
		assertNull(plan.error);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(choice.label.startsWith("bump")) {
				labels.add(choice.label);
			}
		}
		assertNotNull(PullUp.pull(r, usesLeftBehind.indexOf("int bump"), labels).error);
	}

	@Test
	public void pushDownCopiesMembersIntoEveryDirectSubclass() {
		String text = "class Base {\n\tint count;\n\tint bump() {\n\t\treturn ++count;\n\t}\n}\nclass A extends Base {\n\tint a() {\n\t\treturn bump();\n\t}\n}\nclass B extends Base {\n}\n";
		PushDown.Plan plan = PushDown.plan(analyze(text), text.indexOf("int bump"));
		assertNull(plan.error);
		assertEquals(Arrays.asList("A", "B"), plan.subclassNames);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(choice.label.startsWith("bump")) {
				labels.add(choice.label);
			}
		}
		SourceChange change = PushDown.push(analyze(text), text.indexOf("int bump"), labels);
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("class Base {\n\tint count;\n}"));
		assertTrue(change.text, change.text.contains("class A extends Base {\n\tint a() {\n\t\treturn bump();\n\t}\n\n\tint bump() {\n\t\treturn ++count;\n\t}\n}"));
		assertTrue(change.text, change.text.contains("class B extends Base {\n\tint bump() {\n\t\treturn ++count;\n\t}\n}"));
		compiles(change.text);
	}

	@Test
	public void pushDownRefusesWhenTheBaseStillUsesTheMember() {
		String text = "class Base {\n\tint bump() {\n\t\treturn 1;\n\t}\n\tint use() {\n\t\treturn bump();\n\t}\n}\nclass A extends Base {\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		PushDown.Plan plan = PushDown.plan(r, text.indexOf("int bump"));
		assertNull(plan.error);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			if(choice.label.startsWith("bump")) {
				labels.add(choice.label);
			}
		}
		assertNotNull(PushDown.push(r, text.indexOf("int bump"), labels).error);
	}

	@Test
	public void extractSuperclassFromSiblingsInOneFile() {
		String text = "class Cat {\n\tString name;\n\tString sound() {\n\t\treturn \"meow \" + name;\n\t}\n}\nclass Dog {\n\tString name;\n\tString sound() {\n\t\treturn \"woof \" + name;\n\t}\n}\n";
		ExtractSuperclass.Plan plan = ExtractSuperclass.plan(analyze(text), text.indexOf("class Cat"));
		assertNull(plan.error);
		assertEquals(Arrays.asList("Cat", "Dog"), plan.siblings);
		ExtractSuperclass.MemberPlan members = ExtractSuperclass.planMembers(analyze(text), text.indexOf("class Cat"), plan.siblings);
		assertNull(members.error);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : members.choices) {
			labels.add(choice.label);
		}
		SourceChange change = ExtractSuperclass.extract(analyze(text), text.indexOf("class Cat"), plan.siblings, labels, "Animal");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("class Cat extends Animal {\n}"));
		assertTrue(change.text, change.text.contains("class Dog extends Animal {"));
		assertTrue(change.text, change.text.contains("class Animal {\n\tString name;\n\n\tString sound() {\n\t\treturn \"meow \" + name;\n\t}\n}"));
		compiles(change.text);
	}

	@Test
	public void extractInterfaceFromAMethodSet() {
		String text = "class Pipe {\n\tstatic final int CAPACITY = 10;\n\tvoid open() {\n\t}\n\tint read(byte[] b) throws java.io.IOException {\n\t\treturn b.length;\n\t}\n\tprivate void hidden() {\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		ExtractInterface.Plan plan = ExtractInterface.plan(r, text.indexOf("void open"));
		assertNull(plan.error);
		assertEquals("PipeInterface", plan.suggestion);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			labels.add(choice.label);
		}
		assertTrue(labels.toString(), labels.contains("open() : void"));
		assertTrue(labels.toString(), labels.contains("read(byte[]) : int"));
		assertTrue(labels.toString(), labels.contains("CAPACITY : int"));
		SourceChange change = ExtractInterface.extract(r, text.indexOf("void open"), Arrays.asList("open() : void", "read(byte[]) : int", "CAPACITY : int"), "PipeInterface");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("interface PipeInterface {\n\tstatic final int CAPACITY = 10;\n\n\tpublic void open();\n\n\tpublic int read(byte[] b) throws java.io.IOException;\n}"));
		assertTrue(change.text, change.text.contains("class Pipe implements PipeInterface {"));
		compiles(change.text);
	}

	@Test
	public void extractClassMovesFieldsBehindDelegatingAccessors() {
		String text = "class Person {\n\tprivate String name;\n\tprivate String street;\n\tprivate String city;\n\tString label() {\n\t\treturn name + \" @ \" + street + \", \" + city;\n\t}\n\tvoid move(String s) {\n\t\tstreet = s;\n\t}\n}\n";
		JavaAnalyzer.Result r = analyze(text);
		ExtractClass.Plan plan = ExtractClass.plan(r, text.indexOf("class Person"));
		assertNull(plan.error);
		SourceChange change = ExtractClass.extract(r, text.indexOf("class Person"), Arrays.asList("street", "city"), "AddressDetails");
		assertNull(change.error);
		// the container holds the fields and their accessors
		assertTrue(change.text, change.text.contains("class AddressDetails {\n\tprivate String street;\n\n\tprivate String city;\n\n\tpublic String getStreet() {\n\t\treturn this.street;\n\t}"));
		assertTrue(change.text, change.text.contains("public void setCity(String city) {\n\t\tthis.city = city;\n\t}"));
		// the host delegates and uses go through the delegating accessors
		assertTrue(change.text, change.text.contains("private AddressDetails addressDetails = new AddressDetails();"));
		assertTrue(change.text, change.text.contains("return addressDetails.getStreet();"));
		assertTrue(change.text, change.text.contains("return name + \" @ \" + getStreet() + \", \" + getCity();"));
		assertTrue(change.text, change.text.contains("setStreet(s);"));
		assertTrue(change.text, change.text.contains("class Person {\n\tprivate String name;\n\tString label()"));
		compiles(change.text);
	}

	@Test
	public void generalizeDeclaredTypeOnlyOffersSafeSupertypes() {
		String text = "class A {\n\tjava.util.ArrayList<String> names = new java.util.ArrayList<String>();\n\tint count() {\n\t\treturn names.size();\n\t}\n}\n";
		GeneralizeDeclaredType.Plan plan = GeneralizeDeclaredType.plan(analyze(text), text.indexOf("ArrayList"));
		assertNull(plan.error);
		assertTrue(plan.labels.toString(), plan.labels.contains("java.util.List"));
		assertTrue(plan.labels.toString(), plan.labels.contains("java.util.Collection"));
		// Iterable, RandomAccess and the marker interfaces have no size(), so they would break the use
		assertTrue(plan.labels.toString(), !plan.labels.contains("java.lang.Iterable"));
		assertTrue(plan.labels.toString(), !plan.labels.contains("java.util.RandomAccess"));
		SourceChange change = GeneralizeDeclaredType.generalize(analyze(text), text.indexOf("ArrayList"), "java.util.List");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("import java.util.List;\n") || change.text.contains("java.util.List<String> names"));
		assertTrue(change.text, change.text.contains("List<String> names ="));
		compiles(change.text);

		String unsafe = "class A {\n\tjava.util.ArrayList<String> names = new java.util.ArrayList<String>();\n\tvoid trim() {\n\t\tnames.ensureCapacity(10);\n\t}\n}\n";
		assertNotNull(GeneralizeDeclaredType.plan(analyze(unsafe), unsafe.indexOf("ArrayList")).error);
	}

	@Test
	public void anonymousClassBecomesANestedClass() {
		String text = "class A {\n\tRunnable make() {\n\t\treturn new Runnable() {\n\t\t\tpublic void run() {\n\t\t\t\tSystem.out.println(\"hi\");\n\t\t\t}\n\t\t};\n\t}\n}\n";
		ConvertAnonymousClass.Plan plan = ConvertAnonymousClass.plan(analyze(text), text.indexOf("\"hi\""));
		assertNull(plan.error);
		assertEquals("RunnableImpl", plan.suggestion);
		SourceChange change = ConvertAnonymousClass.convert(analyze(text), text.indexOf("\"hi\""), "RunnableImpl");
		assertNull(change.error);
		assertTrue(change.text, change.text.contains("return new RunnableImpl();"));
		assertTrue(change.text, change.text.contains("\tstatic class RunnableImpl implements Runnable {\n\t\tpublic void run() {\n\t\t\tSystem.out.println(\"hi\");\n\t\t}\n\t}"));
		compiles(change.text);

		String captured = "class A {\n\tRunnable make(String what) {\n\t\treturn new Runnable() {\n\t\t\tpublic void run() {\n\t\t\t\tSystem.out.println(what);\n\t\t\t}\n\t\t};\n\t}\n}\n";
		assertNotNull(ConvertAnonymousClass.plan(analyze(captured), captured.indexOf("System.out.println(what)")).error);
	}

	@Test
	public void aSecondaryTypeMovesToItsOwnFile() {
		String text = "class Main {\n\tExtra extra;\n}\nclass Extra {\n\tint n;\n}\n";
		MoveTypeToNewFile.Plan plan = MoveTypeToNewFile.plan(analyze(text), text.indexOf("class Extra"));
		assertNull(plan.error);
		assertEquals("Extra.java", plan.fileName);
		assertEquals("class Extra {\n\tint n;\n}\n", plan.newContent);
		assertEquals("class Main {\n\tExtra extra;\n}\n", plan.modifiedText);
		compiles(plan.newContent);
		compiles(plan.modifiedText + "\n" + plan.newContent);
	}

	@Test
	public void aMemberTypeMovesAndQualifiedUsesFollow() {
		String text = "class Outer {\n\tstatic class Inner {\n\t\tint n;\n\t}\n\tInner make() {\n\t\treturn new Outer.Inner();\n\t}\n}\n";
		MoveTypeToNewFile.Plan plan = MoveTypeToNewFile.plan(analyze(text), text.indexOf("class Inner"));
		assertNull(plan.error);
		assertEquals("class Inner {\n\tint n;\n}\n", plan.newContent);
		assertTrue(plan.modifiedText, plan.modifiedText.contains("return new Inner();"));
		compiles(plan.newContent);
		compiles(plan.modifiedText + "\n" + plan.newContent);

		String usesOuter = "class Outer {\n\tint secret;\n\tclass Inner {\n\t\tint reveal() {\n\t\t\treturn secret;\n\t\t}\n\t}\n}\n";
		assertNotNull(MoveTypeToNewFile.plan(analyze(usesOuter), usesOuter.indexOf("class Inner")).error);
		// the public type of its own file cannot move
		String own = "class Main {\n}\n";
		assertNotNull(MoveTypeToNewFile.plan(ANALYZER.analyze(new File("/tmp/Main.java"), own), own.indexOf("class Main")).error);
	}

	@Test
	public void stringsAreExternalizedIntoAPropertiesFilePlan() {
		String text = "package demo;\n\nclass Greeter {\n\tString hello() {\n\t\treturn \"Hello there\";\n\t}\n\tString bye() {\n\t\treturn \"Bye, \" + name;\n\t}\n\tString name = \"x\";\n}\n";
		int caret = text.indexOf("\"Hello") + 2;
		Externalizer.Plan plan = Externalizer.planLiterals(analyze(text), caret, caret);
		assertNull(plan.error);
		assertEquals("Greeter.properties", plan.propertiesFileName);
		assertEquals("demo.Greeter", plan.bundleName);
		assertEquals(1, plan.literals.size());
		assertEquals("hello_there", plan.literals.get(0).suggestedKey);
		Externalizer.Result result = Externalizer.externalize(analyze(text), plan, Arrays.asList(0), Arrays.asList("hello_there"), new LinkedHashSet<String>());
		assertNull(result.change.error);
		assertTrue(result.change.text, result.change.text.contains("import java.util.ResourceBundle;"));
		assertTrue(result.change.text, result.change.text.contains("return ResourceBundle.getBundle(\"demo.Greeter\").getString(\"hello_there\");"));
		assertEquals("Hello there", result.entries.get("hello_there"));
		compiles(result.change.text);

		// a selection with two literals externalizes both, each under its own key
		int from = text.indexOf("\"Hello");
		int to = text.indexOf("\"Bye, \"") + "\"Bye, \"".length();
		Externalizer.Plan both = Externalizer.planLiterals(analyze(text), from, to);
		assertNull(both.error);
		assertEquals(2, both.literals.size());
	}

	@Test
	public void brokenExternalizedStringsAreFound() {
		String text = "class A {\n\tString a() {\n\t\treturn java.util.ResourceBundle.getBundle(\"msgs\").getString(\"present\");\n\t}\n\tString b() {\n\t\treturn java.util.ResourceBundle.getBundle(\"msgs\").getString(\"missing\");\n\t}\n\tString c() {\n\t\treturn java.util.ResourceBundle.getBundle(\"gone\").getString(\"whatever\");\n\t}\n}\n";
		Map<String, String> byFile = new HashMap<String, String>();
		byFile.put("msgs.properties", "present=Yes\n");
		List<Externalizer.Broken> broken = Externalizer.findBroken(analyze(text), byFile);
		assertEquals(2, broken.size());
		assertTrue(broken.get(0).label.contains("missing"));
		assertTrue(broken.get(1).label.contains("no gone.properties"));
		assertEquals("a\\nb\\\\c", Externalizer.encodeValue("a\nb\\c"));
		Map<String, String> parsed = Externalizer.parseProperties("k1=v1\nk2: v2\n# comment\nk3 = spaced\n");
		assertEquals("v1", parsed.get("k1"));
		assertEquals("v2", parsed.get("k2"));
		assertEquals("spaced", parsed.get("k3"));
	}
}
