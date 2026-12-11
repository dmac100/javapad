package javapad.lang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import javapad.model.EclipseProject;
import org.junit.BeforeClass;
import org.junit.Test;

public class NavigatorTest {
	static JavaAnalyzer analyzer;
	static File file;
	static JavaAnalyzer.Result result;

	static final String SRC = "package p;\n"
		+ "import java.util.List;\n"
		+ "public class Main {\n"
		+ "\tint count;\n"
		+ "\tstatic <T> T pick(List<T> items, int index) {\n"
		+ "\t\treturn items.get(index);\n"
		+ "\t}\n"
		+ "\tMain(int size) {\n"
		+ "\t\tcount = size;\n"
		+ "\t}\n"
		+ "\tvoid run() {\n"
		+ "\t\tList<String> names = null;\n"
		+ "\t\tString picked = pick(names, 2);\n"
		+ "\t\tString part = picked.substring(1);\n"
		+ "\t\tnew Main(count);\n"
		+ "\t}\n"
		+ "}\n";

	@BeforeClass
	public static void setUp() throws Exception {
		File dir = Files.createTempDirectory("nav").toFile();
		file = new File(dir, "src/p/Main.java");
		file.getParentFile().mkdirs();
		Files.write(file.toPath(), SRC.getBytes());
		analyzer = new JavaAnalyzer(EclipseProject.open(dir));
		result = analyzer.analyze(file, SRC);
	}

	// the offset of the n-th (1-based) occurrence of a string
	static int at(String s, int n) {
		int i = -1;
		for(int k = 0; k < n; k++) {
			i = SRC.indexOf(s, i + 1);
		}
		return i;
	}

	@Test
	public void aCallShowsResolvedTypesAndParameterNames() {
		assertEquals("String Main.pick(List<String> items, int index)", Navigator.tooltip(result, at("pick(names", 1) + 1));
	}

	@Test
	public void aDeclarationShowsItsTypeVariablesAndParameterNames() {
		assertEquals("T Main.pick(List<T> items, int index)", Navigator.tooltip(result, at("pick(List", 1)));
	}

	@Test
	public void aConstructorShowsParameterNames() {
		assertEquals("new Main(int size)", Navigator.tooltip(result, at("Main(count", 1)));
	}

	@Test
	public void syntheticNamesFromClassFilesAreLeftOut() {
		String tip = Navigator.tooltip(result, at("substring", 1));
		// the JDK's source may name the parameter, but a class file's argN never shows
		assertTrue(tip, tip.startsWith("String String.substring(int"));
		assertFalse(tip.contains("arg0"));
	}

	@Test
	public void aFieldKeepsItsSimpleDescription() {
		assertEquals("int count", Navigator.tooltip(result, at("count)", 1)));
	}

	@Test
	public void namesComeFromSourceWhenTheClassFileHasNone() throws Exception {
		File dir = Files.createTempDirectory("nav2").toFile();
		File src = new File(dir, "src/p");
		src.mkdirs();
		File b = new File(src, "B.java");
		Files.write(b.toPath(), B.getBytes());
		File a = new File(src, "A.java");
		Files.write(a.toPath(), A.getBytes());
		File bin = new File(dir, "bin");
		bin.mkdirs();
		// a project class compiled without -parameters, as an ordinary build leaves it
		assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", bin.getPath(), b.getPath()));
		EclipseProject project = EclipseProject.open(dir);
		project.outputFolder = bin;
		JavaAnalyzer.Result r = new JavaAnalyzer(project).analyze(a, A);
		assertEquals("int B.add(int left, int right)", Navigator.tooltip(r, A.indexOf("add(1") + 1));
	}

	static final String B = "package p;\npublic class B {\n\tpublic int add(int left, int right) {\n\t\treturn left + right;\n\t}\n}\n";
	static final String A = "package p;\npublic class A {\n\tint run(B b) {\n\t\treturn b.add(1, 2);\n\t}\n}\n";

	static final String LIBRARY = "package lib;\npublic class L {\n\tpublic int twice(int value) {\n\t\treturn value * 2;\n\t}\n}\n";
	static final String USE = "class Use {\n\tint f() {\n\t\treturn new lib.L().twice(21);\n\t}\n}\n";

	@Test
	public void libraryNamesComeFromAttachedSources() throws Exception {
		File dir = Files.createTempDirectory("nav3").toFile();
		File libSrc = new File(dir, "libsrc/lib");
		libSrc.mkdirs();
		File source = new File(libSrc, "L.java");
		Files.write(source.toPath(), LIBRARY.getBytes());
		File classes = new File(dir, "classes");
		classes.mkdirs();
		// the library compiled without -parameters, as ordinary jars are
		assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.getPath(), source.getPath()));
		EclipseProject project = new EclipseProject(dir);
		project.outputFolder = new File(dir, "bin");
		project.libraries.add(classes);
		project.sourceAttachments.put(classes, new File(dir, "libsrc"));
		JavaAnalyzer.Result r = new JavaAnalyzer(project).analyze(new File(dir, "Use.java"), USE);
		assertEquals("int L.twice(int value)", Navigator.tooltip(r, USE.indexOf("twice") + 1));
	}
}
