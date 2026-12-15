package javapad.lang.transform;

import javapad.build.ProjectCompiler;
import javapad.lang.JavaAnalyzer;
import javapad.model.EclipseProject;
import javapad.model.Problem;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

// Rename, Encapsulate Field, Pull Up, Push Down, Move Type to New File and Introduce Parameter
// applied across the files of a real project on disk; every result must still compile.
public class MultiFileRefactoringsTest {
	static class Fixture {
		File root;
		EclipseProject project;
		JavaAnalyzer analyzer;

		File file(String rel) {
			return new File(root, rel);
		}

		Map<File, String> contents() throws Exception {
			Map<File, String> out = new LinkedHashMap<File, String>();
			for(File f : project.sourceFiles()) {
				out.put(f, Files.readString(f.toPath(), StandardCharsets.UTF_8));
			}
			return out;
		}

		JavaAnalyzer.Result analyze(File f) throws Exception {
			return analyzer.analyze(f, Files.readString(f.toPath(), StandardCharsets.UTF_8));
		}

		String text(File f) throws Exception {
			return Files.readString(f.toPath(), StandardCharsets.UTF_8);
		}

		void write(File f, String text) throws Exception {
			Files.writeString(f.toPath(), text, StandardCharsets.UTF_8);
		}

		void apply(MultiChanges change) throws Exception {
			assertNull(change.error);
			for(Map.Entry<File, String> entry : change.texts.entrySet()) {
				write(entry.getKey(), entry.getValue());
			}
		}

		void assertCompiles() {
			List<String> errors = new ArrayList<String>();
			for(Problem p : ProjectCompiler.compile(project)) {
				if(p.error) {
					errors.add(p.toString());
				}
			}
			assertEquals(errors.toString(), new ArrayList<String>(), errors);
		}
	}

	static Fixture fixture(Map<String, String> files) throws Exception {
		Fixture fx = new Fixture();
		fx.root = Files.createTempDirectory("multirefactor").toFile();
		for(Map.Entry<String, String> entry : files.entrySet()) {
			File f = fx.file(entry.getKey());
			f.getParentFile().mkdirs();
			Files.write(f.toPath(), entry.getValue().getBytes(StandardCharsets.UTF_8));
		}
		fx.project = EclipseProject.open(fx.root);
		fx.analyzer = new JavaAnalyzer(fx.project);
		return fx;
	}

	static Map<String, String> files(String... pairs) {
		Map<String, String> out = new LinkedHashMap<String, String>();
		for(int i = 0; i < pairs.length; i += 2) {
			out.put(pairs[i], pairs[i + 1]);
		}
		return out;
	}

	@Test
	public void renameFieldAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/A.java", "package p;\npublic class A {\n\tpublic int count;\n\tpublic int bump() {\n\t\treturn ++count;\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.A;\npublic class B {\n\tpublic int read(A a) {\n\t\treturn a.count + a.bump();\n\t}\n}\n"));
		Map<File, String> contents = fx.contents();
		File a = fx.file("src/p/A.java");
		String text = contents.get(a);
		int at = text.indexOf("int count") + 4;
		Renamer.AllRanges all = Renamer.rangesAll(fx.analyzer, contents, a, at, at + 5);
		assertNull(all.error);
		assertTrue(all.elsewhere());
		fx.apply(Renamer.renameAll(all, contents, "total"));
		assertTrue(fx.text(a).contains("public int total;"));
		assertTrue(fx.text(a).contains("return ++total;"));
		assertTrue(fx.text(fx.file("src/q/B.java")).contains("a.total + a.bump()"));
		fx.assertCompiles();
	}

	@Test
	public void renameTypeAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/A.java", "package p;\nclass A {\n\tstatic A make() {\n\t\treturn new A();\n\t}\n}\n",
			"src/p/User.java", "package p;\npublic class User {\n\tA make() {\n\t\treturn A.make();\n\t}\n}\n"));
		Map<File, String> contents = fx.contents();
		File a = fx.file("src/p/A.java");
		String text = contents.get(a);
		int at = text.indexOf("class A") + 6;
		Renamer.AllRanges all = Renamer.rangesAll(fx.analyzer, contents, a, at, at + 1);
		assertNull(all.error);
		assertTrue(all.elsewhere());
		fx.apply(Renamer.renameAll(all, contents, "Alpha"));
		assertTrue(fx.text(a).contains("class Alpha"));
		assertTrue(fx.text(fx.file("src/p/User.java")).contains("Alpha make()"));
		assertTrue(fx.text(fx.file("src/p/User.java")).contains("Alpha.make()"));
		fx.assertCompiles();
	}

	@Test
	public void encapsulateFieldAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/A.java", "package p;\npublic class A {\n\tpublic int count;\n\tpublic int bump() {\n\t\tcount = count + 1;\n\t\treturn count;\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.A;\npublic class B {\n\tpublic int go(A a) {\n\t\ta.count = 3;\n\t\ta.count += 2;\n\t\treturn a.count;\n\t}\n}\n"));
		Map<File, String> contents = fx.contents();
		File a = fx.file("src/p/A.java");
		int at = contents.get(a).indexOf("int count") + 4;
		fx.apply(FieldEncapsulator.encapsulateAll(fx.analyzer, contents, a, at));
		String aText = fx.text(a);
		assertTrue(aText.contains("private int count;"));
		assertTrue(aText.contains("public int getCount()"));
		assertTrue(aText.contains("public void setCount(int count)"));
		String bText = fx.text(fx.file("src/q/B.java"));
		assertTrue(bText, bText.contains("a.setCount(3);"));
		assertTrue(bText, bText.contains("a.setCount(a.getCount() + (2));"));
		assertTrue(bText, bText.contains("return a.getCount();"));
		fx.assertCompiles();
	}

	@Test
	public void pullUpAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/Base.java", "package p;\npublic class Base {\n\tprotected int base;\n}\n",
			"src/p/Sub.java", "package p;\npublic class Sub extends Base {\n\tprivate int count;\n\tint bump() {\n\t\tcount++;\n\t\treturn count;\n\t}\n}\n"));
		File sub = fx.file("src/p/Sub.java");
		String subText = fx.text(sub);
		int at = subText.indexOf("int bump");
		PullUp.Plan plan = PullUp.plan(fx.analyze(sub), at);
		assertNull(plan.error);
		assertTrue(plan.external);
		List<String> labels = new ArrayList<String>();
		for(MemberMoves.Choice choice : plan.choices) {
			labels.add(choice.label);
		}
		assertEquals(Arrays.asList("count : int", "bump() : int"), labels);
		fx.apply(PullUp.pullAll(fx.analyzer, fx.contents(), sub, at, labels));
		String baseText = fx.text(fx.file("src/p/Base.java"));
		assertTrue(baseText, baseText.contains("protected int count;"));
		assertTrue(baseText, baseText.contains("int bump()"));
		assertFalse(fx.text(sub).contains("count"));
		fx.assertCompiles();
	}

	@Test
	public void pushDownAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/Base.java", "package p;\npublic class Base {\n\tprotected int count;\n\tint bump() {\n\t\treturn ++count;\n\t}\n\tint other() {\n\t\treturn 1;\n\t}\n}\n",
			"src/p/A.java", "package p;\npublic class A extends Base {\n\tint a() {\n\t\treturn bump();\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.Base;\npublic class B extends Base {\n}\n"));
		File base = fx.file("src/p/Base.java");
		int at = fx.text(base).indexOf("int bump");
		Map<File, String> contents = fx.contents();
		PushDown.Plan plan = PushDown.planAll(fx.analyzer, contents, base, at);
		assertNull(plan.error);
		assertTrue(plan.subclassNames.toString(), plan.subclassNames.contains("A") && plan.subclassNames.contains("B"));
		fx.apply(PushDown.pushAll(fx.analyzer, contents, base, at, Arrays.asList("bump() : int")));
		assertFalse(fx.text(base).contains("int bump()"));
		assertTrue(fx.text(base).contains("int other()"));
		assertTrue(fx.text(fx.file("src/p/A.java")).contains("int bump()"));
		assertTrue(fx.text(fx.file("src/q/B.java")).contains("int bump()"));
		fx.assertCompiles();
	}

	@Test
	public void pushDownRefusesPackagePrivateMemberForSubclassInAnotherPackage() throws Exception {
		Fixture fx = fixture(files(
			"src/p/Base.java", "package p;\npublic class Base {\n\tint count;\n\tint bump() {\n\t\treturn ++count;\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.Base;\npublic class B extends Base {\n}\n"));
		File base = fx.file("src/p/Base.java");
		int at = fx.text(base).indexOf("int bump");
		MultiChanges change = PushDown.pushAll(fx.analyzer, fx.contents(), base, at, Arrays.asList("bump() : int"));
		assertNotNull(change.error);
		assertTrue(change.error, change.error.contains("another package"));
	}

	@Test
	public void moveTypeRewritesUsesAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/Outer.java", "package p;\npublic class Outer {\n\tpublic static class Inner {\n\t\tpublic int n;\n\t}\n}\n",
			"src/p/User.java", "package p;\npublic class User {\n\tOuter.Inner make() {\n\t\treturn new Outer.Inner();\n\t}\n}\n",
			"src/r/Other.java", "package r;\nimport p.Outer;\nimport p.Outer.Inner;\npublic class Other {\n\tOuter.Inner make() {\n\t\treturn new Outer.Inner();\n\t}\n}\n"));
		File outer = fx.file("src/p/Outer.java");
		String outerText = fx.text(outer);
		MoveTypeToNewFile.Plan plan = MoveTypeToNewFile.plan(fx.analyze(outer), outerText.indexOf("class Inner"));
		assertNull(plan.error);
		Map<File, String> contents = fx.contents();
		MultiChanges uses = MoveTypeToNewFile.rewriteUses(fx.analyzer, contents, outer, plan);
		assertNull(uses.error);
		fx.write(outer, plan.modifiedText);
		fx.write(fx.file("src/p/Inner.java"), plan.newContent);
		fx.apply(uses);
		String user = fx.text(fx.file("src/p/User.java"));
		assertTrue(user, user.contains("Inner make()"));
		assertTrue(user, user.contains("new Inner()"));
		assertFalse(user.contains("Outer.Inner"));
		String other = fx.text(fx.file("src/r/Other.java"));
		assertTrue(other, other.contains("import p.Inner;"));
		assertTrue(other, other.contains("p.Inner make()"));
		assertTrue(other, other.contains("new p.Inner()"));
		assertTrue(plan.newContent, plan.newContent.startsWith("package p;\n"));
		fx.assertCompiles();
	}

	@Test
	public void introduceParameterAcrossFiles() throws Exception {
		Fixture fx = fixture(files(
			"src/p/A.java", "package p;\npublic class A {\n\tpublic int scaled(int v) {\n\t\treturn v * 2;\n\t}\n\tpublic int go() {\n\t\treturn scaled(21);\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.A;\npublic class B {\n\tpublic int go() {\n\t\treturn new A().scaled(5);\n\t}\n}\n"));
		File a = fx.file("src/p/A.java");
		String text = fx.text(a);
		int start = text.indexOf("v * 2") + 4;
		Map<File, String> contents = fx.contents();
		assertNull(ParameterIntroducer.refusalAll(fx.analyzer, contents, a, start, start + 1));
		fx.apply(ParameterIntroducer.introduceAll(fx.analyzer, contents, a, start, start + 1, "factor"));
		assertTrue(fx.text(a).contains("scaled(int v, int factor)"));
		assertTrue(fx.text(a).contains("return v * factor;"));
		assertTrue(fx.text(a).contains("scaled(21, 2)"));
		assertTrue(fx.text(fx.file("src/q/B.java")).contains("scaled(5, 2)"));
		fx.assertCompiles();
	}

	@Test
	public void introduceParameterRefusesWhenOtherCallersCannotPassTheExpression() throws Exception {
		Fixture fx = fixture(files(
			"src/p/A.java", "package p;\npublic class A {\n\tpublic int scaled(int v) {\n\t\treturn v + 1;\n\t}\n}\n",
			"src/q/B.java", "package q;\nimport p.A;\npublic class B {\n\tpublic int go() {\n\t\treturn new A().scaled(5);\n\t}\n}\n"));
		File a = fx.file("src/p/A.java");
		String text = fx.text(a);
		int start = text.indexOf("v + 1");
		String refusal = ParameterIntroducer.refusalAll(fx.analyzer, fx.contents(), a, start, start + 5);
		assertNotNull(refusal);
		assertTrue(refusal, refusal.contains("other files"));
	}
}
