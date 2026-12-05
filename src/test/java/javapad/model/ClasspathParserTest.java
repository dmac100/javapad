package javapad.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

// Builds small Eclipse projects and bundled-library stand-ins for the parser.
public class ClasspathParserTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	private File originalBundledLib;
	private File bundledLib;

	@Before
	public void useTemporaryBundledLibraries() throws Exception {
		originalBundledLib = ClasspathParser.bundledLib;
		bundledLib = temp.newFolder("bundled");
		ClasspathParser.bundledLib = bundledLib;
	}

	@After
	public void restoreBundledLibraries() {
		ClasspathParser.bundledLib = originalBundledLib;
	}

	@Test
	public void parsesProjectMetadataAndJunit4Container() throws Exception {
		File dir = temp.newFolder("app");
		Path root = dir.toPath();
		Files.writeString(root.resolve(".project"), "<projectDescription><name>Example App</name></projectDescription>");
		Path settings = Files.createDirectory(root.resolve(".settings"));
		Files.writeString(settings.resolve("org.eclipse.jdt.core.prefs"), "org.eclipse.jdt.core.compiler.source=1.8\n");
		Files.writeString(root.resolve(".classpath"), """
			<classpath>
				<classpathentry kind="src" path="src"/>
				<classpathentry kind="src" path="test"/>
				<classpathentry kind="lib" path="lib/guava.jar"/>
				<classpathentry kind="con" path="org.eclipse.jdt.junit.JUNIT_CONTAINER/4"/>
				<classpathentry kind="output" path="classes"/>
			</classpath>
			""");
		Path junit = Files.createFile(bundledLib.toPath().resolve("junit-4.13.2.jar"));
		Path hamcrest = Files.createFile(bundledLib.toPath().resolve("hamcrest-core-1.3.jar"));

		EclipseProject p = ClasspathParser.parse(dir);
		assertEquals("Example App", p.name);
		assertEquals(List.of(new File(dir, "src"), new File(dir, "test")), p.sourceFolders);
		assertEquals(new File(dir, "classes"), p.outputFolder);
		assertEquals(8, p.release);
		assertTrue(p.junit4);
		assertTrue(p.classpathString().contains(new File(dir, "lib/guava.jar").getPath()));
		assertTrue(p.classpathString().contains(junit.toString()));
		assertTrue(p.classpathString().contains(hamcrest.toString()));
	}

	@Test
	public void resolvesRelativeLibrariesAndClassNames() throws Exception {
		File dir = temp.newFolder("interpreter");
		Files.writeString(dir.toPath().resolve(".classpath"), """
			<classpath>
				<classpathentry kind="src" path="src"/>
				<classpathentry kind="src" path="test"/>
				<classpathentry kind="lib" path="lib/junit-4.13.2.jar"/>
			</classpath>
			""");
		EclipseProject p = ClasspathParser.parse(dir);
		assertEquals(2, p.sourceFolders.size());
		assertEquals(new File(dir, "bin"), p.outputFolder);
		assertTrue(p.libraries.contains(new File(dir, "lib/junit-4.13.2.jar")));
		assertEquals("dbi.interpreter.LanguageTest", p.classNameOf(new File(dir, "test/dbi/interpreter/LanguageTest.java")));
		assertNull(p.classNameOf(new File(dir, "README.md")));
	}

	@Test
	public void acceptsJunitContainers() throws Exception {
		File console = Files.createFile(bundledLib.toPath().resolve("junit-platform-console-standalone-6.1.3.jar")).toFile();
		for(String version : new String[] {"5", "6"}) {
			EclipseProject p = new EclipseProject(temp.newFolder("junit" + version));
			ClasspathParser.addContainer(p, "org.eclipse.jdt.junit.JUNIT_CONTAINER/" + version);
			assertTrue(p.junit5);
			assertTrue(p.libraries.contains(console));
			assertTrue(p.warnings.isEmpty());
		}
	}
}
