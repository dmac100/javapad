package javapad.lang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javapad.model.ClasspathParser;
import javapad.model.EclipseProject;
import javax.tools.ToolProvider;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LibrarySourceTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	static final String LIBRARY = "package lib;\n\npublic class Tool<T> {\n\tpublic int size = 1;\n\n\tpublic Tool() {\n\t}\n\n\tpublic String show(int a) {\n\t\treturn \"i\" + a;\n\t}\n\n\t@Deprecated\n\tpublic String show(T value) {\n\t\treturn \"t\" + value;\n\t}\n\n\tpublic static class Part {\n\t\tpublic void run(String... names) {\n\t\t}\n\t}\n}\n";

	private File jar;

	@Before
	public void buildTheLibrary() throws IOException {
		File source = temp.newFile("Tool.java");
		File dir = temp.newFolder("src", "lib");
		source = new File(dir, "Tool.java");
		Files.write(source.toPath(), LIBRARY.getBytes(StandardCharsets.UTF_8));
		File classes = temp.newFolder("classes");
		assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.getPath(), source.getPath()));
		jar = temp.newFile("tool.jar");
		try(ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar.toPath()))) {
			for(String name : new String[] {"lib/Tool.class", "lib/Tool$Part.class"}) {
				zip.putNextEntry(new ZipEntry(name));
				zip.write(Files.readAllBytes(new File(classes, name).toPath()));
			}
		}
	}

	private void zipSources(File zipFile, String entry) throws IOException {
		try(OutputStream out = Files.newOutputStream(zipFile.toPath()); ZipOutputStream zip = new ZipOutputStream(out)) {
			zip.putNextEntry(new ZipEntry(entry));
			zip.write(LIBRARY.getBytes(StandardCharsets.UTF_8));
		}
	}

	private EclipseProject project() {
		EclipseProject p = new EclipseProject(temp.getRoot());
		p.outputFolder = new File(temp.getRoot(), "bin");
		p.libraries.add(jar);
		return p;
	}

	// looks up what the "^" is on in a class that uses the library
	private LibrarySource.Ref ref(EclipseProject project, String body) throws IOException {
		String marked = "import lib.Tool;\n\nclass Use {\n\tvoid f(Tool<String> t) {\n\t\t" + body + "\n\t}\n}\n";
		String text = marked.replace("^", "");
		JavaAnalyzer.Result r = new JavaAnalyzer(project).analyze(new File(temp.getRoot(), "Use.java"), text);
		LibrarySource.Ref ref = LibrarySource.refOf(r, Navigator.elementAt(r, marked.indexOf('^')));
		assertNotNull(ref);
		return ref;
	}

	private LibrarySource.View view(EclipseProject project, String body) throws IOException {
		LibrarySource.View v = LibrarySource.find(project, ref(project, body), new File(temp.getRoot(), "cache"));
		assertNotNull(v);
		return v;
	}

	private static String lineOf(LibrarySource.View v) throws IOException {
		List<String> lines = Files.readAllLines(v.file.toPath());
		return lines.get(v.line - 1).trim();
	}

	@Test
	public void withoutSourcesTheBytecodeIsShownAtTheMethod() throws IOException {
		LibrarySource.View v = view(project(), "t.sh^ow(1);");
		assertTrue(v.bytecode);
		assertEquals("public java.lang.String show(int);", lineOf(v));
		assertTrue(new String(Files.readAllBytes(v.file.toPath()), StandardCharsets.UTF_8).contains("ireturn") || new String(Files.readAllBytes(v.file.toPath()), StandardCharsets.UTF_8).contains("areturn"));
		assertEquals("public java.lang.String show(T);", lineOf(view(project(), "t.sh^ow(\"x\");")).replace("java.lang.Object", "T"));
		assertEquals("public lib.Tool();", lineOf(view(project(), "ne^w Tool<String>();")));
		assertEquals("public lib.Tool();", lineOf(view(project(), "new To^ol<String>();")));
		assertEquals("public int size;", lineOf(view(project(), "int n = t.si^ze;")));
	}

	@Test
	public void aSourcesJarBesideTheLibraryIsUsed() throws IOException {
		zipSources(new File(temp.getRoot(), "tool-sources.jar"), "lib/Tool.java");
		LibrarySource.View v = view(project(), "t.sh^ow(\"x\");");
		assertFalse(v.bytecode);
		assertEquals("public String show(T value) {", lineOf(v));
		assertEquals("public String show(int a) {", lineOf(view(project(), "t.sh^ow(2);")));
		assertEquals("public Tool() {", lineOf(view(project(), "new To^ol<String>();")));
		assertEquals("public void run(String... names) {", lineOf(view(project(), "new Tool.Part().ru^n();")));
		assertEquals("public class Tool<T> {", lineOf(view(project(), "To^ol<String> u = null;")));
	}

	@Test
	public void parameterNamesComeFromTheSources() throws IOException {
		zipSources(new File(temp.getRoot(), "tool-sources.jar"), "lib/Tool.java");
		assertEquals(Arrays.asList("a"), LibrarySource.parameterNames(project(), ref(project(), "t.sh^ow(2);")));
		assertEquals(Arrays.asList("value"), LibrarySource.parameterNames(project(), ref(project(), "t.sh^ow(\"x\");")));
		assertEquals(Arrays.asList("names"), LibrarySource.parameterNames(project(), ref(project(), "new Tool.Part().ru^n();")));
	}

	@Test
	public void theSourceAttachmentOfTheClasspathIsUsed() throws Exception {
		File zip = new File(temp.getRoot(), "elsewhere.zip");
		zipSources(zip, "main/java/lib/Tool.java");
		Files.write(new File(temp.getRoot(), ".classpath").toPath(),
			"<classpath><classpathentry kind=\"lib\" path=\"tool.jar\" sourcepath=\"elsewhere.zip\"/></classpath>".getBytes(StandardCharsets.UTF_8));
		EclipseProject p = ClasspathParser.parse(temp.getRoot());
		jar = p.libraries.iterator().next();
		LibrarySource.View v = view(p, "t.sh^ow(2);");
		assertFalse(v.bytecode);
		assertEquals("public String show(int a) {", lineOf(v));
	}

	@Test
	public void classesOfTheJdkAreFound() throws IOException {
		LibrarySource.View v = view(project(), "new java.util.ArrayList<String>().ad^d(\"x\");");
		String line = lineOf(v);
		// the JDK's own source where it is installed, the bytecode otherwise
		assertTrue(line, line.matches("public boolean add\\(.*"));
		LibrarySource.View constructor = view(project(), "new java.util.ArrayLi^st<>();");
		assertTrue(lineOf(constructor), lineOf(constructor).contains("ArrayList("));
		assertTrue(lineOf(view(project(), "new java.util.ArrayList<>^();")).contains("ArrayList("));
		assertTrue(lineOf(view(project(), "new java.util.ArrayList<>()^;")).contains("ArrayList("));
	}

	@Test
	public void versionedOpenJdkSourcePackageIsFound() throws IOException {
		File home = temp.newFolder("jdk");
		File sourceHome = temp.newFolder("openjdk-25", "lib");
		File zip = new File(sourceHome, "src.zip");
		zipSources(zip, "java.base/lib/Tool.java");
		List<File> sources = LibrarySource.jdkSources(home, 25);
		assertTrue(sources.contains(zip));
		assertFalse(LibrarySource.jdkSources(home, 21).contains(zip));
		String text = LibrarySource.read(zip, "java.base", "lib/Tool.java");
		LibrarySource.Ref ref = new LibrarySource.Ref();
		ref.classes.add("Tool");
		ref.member = "show";
		ref.method = true;
		ref.parameters.add("int");
		int[] location = LibrarySource.locate(text, ref);
		assertNotNull(location);
		assertEquals("public String show(int a) {", text.split("\n")[location[0] - 1].trim());
	}

	@Test
	public void writtenTypesAreMatchedByTheirSimpleNames() {
		java.util.Set<String> variables = java.util.Collections.singleton("E");
		assertTrue(LibrarySource.sameType("java.util.Map<String, List<E>>", "java.util.Map", variables));
		assertTrue(LibrarySource.sameType("String...", "java.lang.String[]", variables));
		assertTrue(LibrarySource.sameType("E[]", "java.lang.Object[]", variables));
		assertFalse(LibrarySource.sameType("int", "long", variables));
		assertFalse(LibrarySource.sameType("String[]", "java.lang.String", variables));
	}
}
