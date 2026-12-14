package javapad.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

// An Ant build.xml: generating the .classpath lists the jars it explicitly references on a
// classpath (through its properties and property files), on top of the usual lib/ jars.
public class AntProjectTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	File project(String name) throws Exception {
		File dir = temp.newFolder(name);
		Files.createDirectories(dir.toPath().resolve("src"));
		return dir;
	}

	void touch(File dir, String path) throws Exception {
		java.nio.file.Path file = dir.toPath().resolve(path);
		Files.createDirectories(file.getParent());
		Files.createFile(file);
	}

	@Test
	public void generatedClasspathListsAntReferencedJars() throws Exception {
		File dir = project("antapp");
		touch(dir, "lib/extra.jar");
		touch(dir, "vendor/v1.jar");
		touch(dir, "vendor/sub/v2.jar");
		touch(dir, "vendor/readme.txt");
		Files.writeString(dir.toPath().resolve("build.properties"), "vendor.dir=vendor\n");
		Files.writeString(dir.toPath().resolve("build.xml"), """
			<project name="antapp" basedir=".">
				<property file="build.properties"/>
				<path id="cp">
					<fileset dir="${vendor.dir}" includes="*.jar"/>
					<fileset dir="vendor" includes="**/*.jar" excludes="sub/*.jar"/>
					<pathelement location="lib/extra.jar"/>
				</path>
			</project>
			""");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(new File(dir, "vendor/v1.jar").getAbsoluteFile()));
		assertTrue(project.libraries.contains(new File(dir, "lib/extra.jar").getAbsoluteFile()));
		assertFalse(project.libraries.contains(new File(dir, "vendor/sub/v2.jar").getAbsoluteFile()));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains("vendor/v1.jar"));
		assertFalse(written.contains("v2.jar"));
	}
}
