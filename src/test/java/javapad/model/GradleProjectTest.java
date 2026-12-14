package javapad.model;

import static org.junit.Assert.assertEquals;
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

// A Gradle build and throwaway Gradle/Maven caches: generating the .classpath lists the Gradle
// dependencies (when there is no pom.xml), an existing .classpath is used as written, and a
// pom.xml takes precedence over the Gradle build.
public class GradleProjectTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	private File gradleHome;
	private File mavenRepo;
	private String originalGradleHome;
	private String originalMavenRepo;

	@Before
	public void useTemporaryCaches() throws Exception {
		gradleHome = temp.newFolder("gradle");
		mavenRepo = temp.newFolder("maven");
		originalGradleHome = System.getProperty("gradle.user.home");
		originalMavenRepo = System.getProperty("maven.repo.local");
		System.setProperty("gradle.user.home", gradleHome.getAbsolutePath());
		System.setProperty("maven.repo.local", mavenRepo.getAbsolutePath());
	}

	@After
	public void restoreCaches() {
		restore("gradle.user.home", originalGradleHome);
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

	Path cacheDir(String group, String artifact, String version) {
		return gradleHome.toPath().resolve("caches/modules-2/files-2.1").resolve(group.replace('.', '/')).resolve(artifact).resolve(version);
	}

	// Puts an artifact (an empty jar under a hash folder, and its pom when one is given) in the Gradle cache.
	void artifact(String group, String artifact, String version, String pomXml) throws Exception {
		Path dir = cacheDir(group, artifact, version).resolve("deadbeef");
		Files.createDirectories(dir);
		Files.createFile(dir.resolve(artifact + "-" + version + ".jar"));
		if(pomXml != null) {
			Files.writeString(dir.resolve(artifact + "-" + version + ".pom"), pomXml);
		}
	}

	File jar(String group, String artifact, String version) {
		return cacheDir(group, artifact, version).resolve("deadbeef").resolve(artifact + "-" + version + ".jar").toFile();
	}

	void mavenArtifact(String group, String artifact, String version, String pomXml) throws Exception {
		Path dir = mavenRepo.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version);
		Files.createDirectories(dir);
		Files.createFile(dir.resolve(artifact + "-" + version + ".jar"));
		if(pomXml != null) {
			Files.writeString(dir.resolve(artifact + "-" + version + ".pom"), pomXml);
		}
	}

	File mavenJar(String group, String artifact, String version) {
		return mavenRepo.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version).resolve(artifact + "-" + version + ".jar").toFile();
	}

	File project(String name) throws Exception {
		File dir = temp.newFolder(name);
		Files.createDirectories(dir.toPath().resolve("src/main/java"));
		return dir;
	}

	void write(File dir, String path, String text) throws Exception {
		Path file = dir.toPath().resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, text);
	}

	@Test
	public void generatedClasspathListsGradleDependenciesTransitively() throws Exception {
		artifact("com.example", "shared", "2.0", pom("com.example", "shared", "2.0", ""));
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", deps(dep("com.example", "shared", "2.0"))));
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		File dir = project("app");
		write(dir, "build.gradle", """
			plugins { id 'java' }
			dependencies {
				implementation 'com.example:alpha:1.0'
				testImplementation "com.example:beta:1.0"
			}
			""");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertTrue(project.libraries.contains(jar("com.example", "shared", "2.0")));
		assertTrue(project.libraries.contains(jar("com.example", "beta", "1.0")));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains(jar("com.example", "alpha", "1.0").getPath()));
		assertFalse(written.contains("MAVEN2_CLASSPATH_CONTAINER"));
		assertTrue(project.warnings.isEmpty());
	}

	@Test
	public void kotlinDslVersionCatalogAndProperties() throws Exception {
		artifact("com.example", "alpha", "2.0", pom("com.example", "alpha", "2.0", ""));
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		File dir = project("kotlinapp");
		write(dir, "build.gradle.kts", """
			dependencies {
				implementation(libs.alpha)
				implementation("com.example:beta:$betaVersion")
			}
			""");
		write(dir, "gradle/libs.versions.toml", """
			[versions]
			alpha = "2.0"
			[libraries]
			alpha = { module = "com.example:alpha", version.ref = "alpha" }
			""");
		write(dir, "gradle.properties", "betaVersion=1.0\n");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "2.0")));
		assertTrue(project.libraries.contains(jar("com.example", "beta", "1.0")));
	}

	@Test
	public void platformBomManagesVersions() throws Exception {
		String bomBody = "<dependencyManagement>" + deps(dep("com.example", "alpha", "5.0")) + "</dependencyManagement>";
		artifact("com.example", "bom", "3", pom("com.example", "bom", "3", bomBody));
		artifact("com.example", "alpha", "5.0", pom("com.example", "alpha", "5.0", ""));
		File dir = project("bomapp");
		write(dir, "build.gradle", """
			dependencies {
				implementation platform('com.example:bom:3')
				implementation 'com.example:alpha'
			}
			""");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "5.0")));
	}

	@Test
	public void dynamicVersionPicksHighestCached() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		artifact("com.example", "alpha", "1.5", pom("com.example", "alpha", "1.5", ""));
		File dir = project("dynapp");
		write(dir, "build.gradle", "dependencies { implementation 'com.example:alpha:1.+' }\n");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "1.5")));
		assertFalse(project.libraries.contains(jar("com.example", "alpha", "1.0")));
	}

	@Test
	public void existingClasspathIsUsedAsWritten() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		File dir = project("custom");
		String classpath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"lib\" path=\"lib/guava.jar\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		write(dir, ".classpath", classpath);
		write(dir, "build.gradle", "dependencies { implementation 'com.example:alpha:1.0' }\n");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(new File(dir, "lib/guava.jar").getAbsoluteFile()));
		assertFalse(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertEquals(classpath, Files.readString(dir.toPath().resolve(".classpath")));
	}

	@Test
	public void pomTakesPrecedenceOverGradle() throws Exception {
		mavenArtifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		File dir = project("both");
		write(dir, "pom.xml", pom("com.example", "both", "1", deps(dep("com.example", "alpha", "1.0"))));
		write(dir, "build.gradle", "dependencies { implementation 'com.example:beta:1.0' }\n");

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(mavenJar("com.example", "alpha", "1.0")));
		assertFalse(project.libraries.contains(jar("com.example", "beta", "1.0")));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains("org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER"));
		assertFalse(written.contains(jar("com.example", "beta", "1.0").getPath()));
	}

	@Test
	public void missingGradleArtifactIsListedWithAWarning() throws Exception {
		File dir = project("ghostapp");
		write(dir, "build.gradle", "dependencies { implementation 'com.example:ghost:1.0' }\n");

		EclipseProject project = EclipseProject.open(dir);
		File expected = cacheDir("com.example", "ghost", "1.0").resolve("ghost-1.0.jar").toFile();
		assertTrue(project.libraries.contains(expected));
		assertTrue(project.notes.toString().contains("ghost"));
		assertTrue(project.notes.toString().contains("not in local repository"));
	}
}
