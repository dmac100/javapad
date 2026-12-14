package javapad.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

// An sbt build and a throwaway Coursier cache (in Maven repository layout): generating the
// .classpath lists the sbt dependencies, unless a pom.xml is there to take precedence.
public class SbtProjectTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	private File coursier;
	private File mavenRepo;
	private String originalCoursier;
	private String originalMavenRepo;

	@Before
	public void useTemporaryCaches() throws Exception {
		coursier = temp.newFolder("coursier");
		mavenRepo = temp.newFolder("maven");
		originalCoursier = System.getProperty("coursier.cache");
		originalMavenRepo = System.getProperty("maven.repo.local");
		System.setProperty("coursier.cache", coursier.getAbsolutePath());
		System.setProperty("maven.repo.local", mavenRepo.getAbsolutePath());
	}

	@After
	public void restoreCaches() {
		restore("coursier.cache", originalCoursier);
		restore("maven.repo.local", originalMavenRepo);
	}

	static void restore(String key, String value) {
		if(value == null) {
			System.clearProperty(key);
		} else {
			System.setProperty(key, value);
		}
	}

	static String pom(String group, String artifact, String version, String body) {
		return "<project><modelVersion>4.0.0</modelVersion>"
			+ "<groupId>" + group + "</groupId><artifactId>" + artifact + "</artifactId><version>" + version + "</version>"
			+ body + "</project>";
	}

	static String deps(String... dependencies) {
		return "<dependencies>" + String.join("", dependencies) + "</dependencies>";
	}

	static String dep(String group, String artifact, String version) {
		return "<dependency><groupId>" + group + "</groupId><artifactId>" + artifact + "</artifactId>"
			+ "<version>" + version + "</version></dependency>";
	}

	void artifact(File root, String group, String artifact, String version, String pomXml) throws Exception {
		Path dir = root.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version);
		Files.createDirectories(dir);
		Files.createFile(dir.resolve(artifact + "-" + version + ".jar"));
		if(pomXml != null) {
			Files.writeString(dir.resolve(artifact + "-" + version + ".pom"), pomXml);
		}
	}

	File jar(File root, String group, String artifact, String version) {
		return root.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version).resolve(artifact + "-" + version + ".jar").toFile();
	}

	File project(String name) throws Exception {
		File dir = temp.newFolder(name);
		Files.createDirectories(dir.toPath().resolve("src/main/java"));
		return dir;
	}

	@Test
	public void generatedClasspathListsSbtDependenciesTransitively() throws Exception {
		artifact(coursier, "com.example", "shared", "2.0", pom("com.example", "shared", "2.0", ""));
		artifact(coursier, "com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", deps(dep("com.example", "shared", "2.0"))));
		artifact(coursier, "com.example", "scala-lib_2.13", "2.0", pom("com.example", "scala-lib_2.13", "2.0", ""));
		File dir = project("app");
		Files.writeString(dir.toPath().resolve("build.sbt"), """
			scalaVersion := "2.13.14"
			libraryDependencies ++= Seq(
				"com.example" % "alpha" % "1.0",
				"com.example" %% "scala-lib" % "2.0" % "test"
			)
			""");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar(coursier, "com.example", "alpha", "1.0")));
		assertTrue(project.libraries.contains(jar(coursier, "com.example", "shared", "2.0")));
		assertTrue(project.libraries.contains(jar(coursier, "com.example", "scala-lib_2.13", "2.0")));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains(jar(coursier, "com.example", "alpha", "1.0").getPath()));
		assertFalse(written.contains("MAVEN2_CLASSPATH_CONTAINER"));
	}

	@Test
	public void pomTakesPrecedenceOverSbt() throws Exception {
		artifact(mavenRepo, "com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		artifact(coursier, "com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		File dir = project("both");
		Files.writeString(dir.toPath().resolve("pom.xml"), pom("com.example", "both", "1", deps(dep("com.example", "alpha", "1.0"))));
		Files.writeString(dir.toPath().resolve("build.sbt"), "libraryDependencies += \"com.example\" % \"beta\" % \"1.0\"\n");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar(mavenRepo, "com.example", "alpha", "1.0")));
		assertFalse(project.libraries.contains(jar(coursier, "com.example", "beta", "1.0")));
		assertTrue(Files.readString(dir.toPath().resolve(".classpath")).contains("MAVEN2_CLASSPATH_CONTAINER"));
	}
}
