package javapad.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

// A pom.xml in a throwaway local Maven repository: generating the .classpath writes a Maven classpath
// container into it, an existing .classpath is used as written, and such a container uses the pom.xml.
public class MavenProjectTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	private File repo;
	private String originalRepo;

	@Before
	public void useTemporaryRepository() throws Exception {
		repo = temp.newFolder("repository");
		originalRepo = System.getProperty("maven.repo.local");
		System.setProperty("maven.repo.local", repo.getAbsolutePath());
	}

	@After
	public void restoreRepository() {
		if(originalRepo == null) {
			System.clearProperty("maven.repo.local");
		} else {
			System.setProperty("maven.repo.local", originalRepo);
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
		return dep(group, artifact, version, "");
	}

	static String dep(String group, String artifact, String version, String extra) {
		return "<dependency><groupId>" + group + "</groupId><artifactId>" + artifact + "</artifactId>"
			+ (version.isEmpty() ? "" : "<version>" + version + "</version>") + extra + "</dependency>";
	}

	static String scoped(String group, String artifact, String version, String scope) {
		return dep(group, artifact, version, "<scope>" + scope + "</scope>");
	}

	// Puts an artifact (an empty jar, and its pom when one is given) in the local repository.
	void artifact(String group, String artifact, String version, String pomXml) throws Exception {
		Path dir = repo.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version);
		Files.createDirectories(dir);
		Files.createFile(dir.resolve(artifact + "-" + version + ".jar"));
		if(pomXml != null) {
			Files.writeString(dir.resolve(artifact + "-" + version + ".pom"), pomXml);
		}
	}

	File jar(String group, String artifact, String version) {
		return repo.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version).resolve(artifact + "-" + version + ".jar").toFile();
	}

	File project(String name, String pomXml, String classpathXml) throws Exception {
		File dir = temp.newFolder(name);
		Files.createDirectories(dir.toPath().resolve("src/main/java"));
		if(pomXml != null) {
			Files.writeString(dir.toPath().resolve("pom.xml"), pomXml);
		}
		if(classpathXml != null) {
			Files.writeString(dir.toPath().resolve(".classpath"), classpathXml);
		}
		return dir;
	}

	@Test
	public void generatedClasspathUsesMavenContainerForPomDependenciesTransitively() throws Exception {
		artifact("com.example", "shared", "2.0", pom("com.example", "shared", "2.0", ""));
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", deps(dep("com.example", "shared", "2.0"))));
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		File dir = project("app", pom("com.example", "app", "1",
			deps(dep("com.example", "alpha", "1.0"), scoped("com.example", "beta", "1.0", "runtime"))), null);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertTrue(project.libraries.contains(jar("com.example", "shared", "2.0")));
		assertTrue(project.libraries.contains(jar("com.example", "beta", "1.0")));
		assertTrue(project.classpathString().contains(jar("com.example", "alpha", "1.0").getPath()));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains("<classpathentry kind=\"con\" path=\"org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER\"/>"));
		assertFalse(written.contains(jar("com.example", "alpha", "1.0").getPath()));
		assertFalse(written.contains(jar("com.example", "shared", "2.0").getPath()));
		assertTrue(project.warnings.isEmpty());
	}

	@Test
	public void existingClasspathIsUsedAsWritten() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		String classpath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"lib\" path=\"lib/guava.jar\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		File dir = project("custom", pom("com.example", "custom", "1", deps(dep("com.example", "alpha", "1.0"))), classpath);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(new File(dir, "lib/guava.jar").getAbsoluteFile()));
		assertFalse(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertEquals(classpath, Files.readString(dir.toPath().resolve(".classpath")));
	}

	@Test
	public void m2eContainerInExistingClasspathUsesPom() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		String classpath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"con\" path=\"org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		File dir = project("m2e", pom("com.example", "m2e", "1", deps(dep("com.example", "alpha", "1.0"))), classpath);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertTrue(project.warnings.isEmpty());
	}

	@Test
	public void regeneratingProjectFilesAddsPomDependencies() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		String classpath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		File dir = project("regen", pom("com.example", "regen", "1", deps(dep("com.example", "alpha", "1.0"))), classpath);
		assertFalse(EclipseProject.open(dir).libraries.contains(jar("com.example", "alpha", "1.0")));

		EclipseProject project = EclipseProject.regenerate(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "1.0")));
		String written = Files.readString(dir.toPath().resolve(".classpath"));
		assertTrue(written.contains("org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER"));
		assertFalse(written.contains(jar("com.example", "alpha", "1.0").getPath()));
	}

	@Test
	public void parentPomPropertiesAndManagementApply() throws Exception {
		String parentBody = "<properties><lib.version>2.0</lib.version><managed.version>3.0</managed.version></properties>"
			+ "<dependencyManagement>" + deps(dep("com.example", "gamma", "${managed.version}")) + "</dependencyManagement>"
			+ deps(dep("com.example", "delta", "1.0"));
		artifact("com.example", "parent", "1", pom("com.example", "parent", "1", parentBody));
		artifact("com.example", "alpha", "2.0", pom("com.example", "alpha", "2.0", ""));
		artifact("com.example", "gamma", "3.0", pom("com.example", "gamma", "3.0", ""));
		artifact("com.example", "delta", "1.0", pom("com.example", "delta", "1.0", ""));
		String body = "<parent><groupId>com.example</groupId><artifactId>parent</artifactId><version>1</version></parent>"
			+ deps(dep("com.example", "alpha", "${lib.version}"), dep("com.example", "gamma", ""));
		File dir = project("child", pom("com.example", "child", "1", body), null);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "2.0")));
		assertTrue(project.libraries.contains(jar("com.example", "gamma", "3.0")));
		assertTrue(project.libraries.contains(jar("com.example", "delta", "1.0")));
	}

	@Test
	public void bomImportManagesVersions() throws Exception {
		artifact("com.example", "alpha", "5.0", pom("com.example", "alpha", "5.0", ""));
		String bomBody = "<dependencyManagement>" + deps(dep("com.example", "alpha", "5.0")) + "</dependencyManagement>";
		artifact("com.example", "bom", "1", pom("com.example", "bom", "1", bomBody));
		String body = "<dependencyManagement>" + deps(dep("com.example", "bom", "1", "<type>pom</type><scope>import</scope>")) + "</dependencyManagement>"
			+ deps(dep("com.example", "alpha", ""));
		File dir = project("bomapp", pom("com.example", "bomapp", "1", body), null);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "alpha", "5.0")));
	}

	@Test
	public void nearestDeclarationWinsAndOptionalAndTestTransitivesAreOmitted() throws Exception {
		artifact("com.example", "shared", "1.0", pom("com.example", "shared", "1.0", ""));
		artifact("com.example", "shared", "2.0", pom("com.example", "shared", "2.0", ""));
		artifact("com.example", "opt", "1.0", pom("com.example", "opt", "1.0", ""));
		artifact("com.example", "testdep", "1.0", pom("com.example", "testdep", "1.0", ""));
		String alphaBody = deps(dep("com.example", "shared", "2.0"),
			dep("com.example", "opt", "1.0", "<optional>true</optional>"),
			scoped("com.example", "testdep", "1.0", "test"));
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", alphaBody));
		File dir = project("mediated", pom("com.example", "mediated", "1",
			deps(dep("com.example", "shared", "1.0"), dep("com.example", "alpha", "1.0"))), null);

		List<String> warnings = new ArrayList<String>();
		List<File> jars = MavenProject.dependencyJars(dir, warnings);
		assertTrue(jars.contains(jar("com.example", "shared", "1.0")));
		assertFalse(jars.contains(jar("com.example", "shared", "2.0")));
		assertFalse(jars.contains(jar("com.example", "opt", "1.0")));
		assertFalse(jars.contains(jar("com.example", "testdep", "1.0")));
		assertTrue(warnings.isEmpty());
	}

	@Test
	public void exclusionsApplyToTransitives() throws Exception {
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", deps(dep("com.example", "beta", "1.0"))));
		String exclusion = "<exclusions><exclusion><groupId>com.example</groupId><artifactId>beta</artifactId></exclusion></exclusions>";
		File dir = project("excluded", pom("com.example", "excluded", "1",
			deps(dep("com.example", "alpha", "1.0", exclusion))), null);

		List<File> jars = MavenProject.dependencyJars(dir, new ArrayList<String>());
		assertTrue(jars.contains(jar("com.example", "alpha", "1.0")));
		assertFalse(jars.contains(jar("com.example", "beta", "1.0")));
	}

	@Test
	public void missingArtifactIsListedWithAWarning() throws Exception {
		File dir = project("ghostapp", pom("com.example", "ghostapp", "1", deps(dep("com.example", "ghost", "1.0"))), null);

		EclipseProject project = EclipseProject.open(dir);
		assertTrue(project.libraries.contains(jar("com.example", "ghost", "1.0")));
		String messages = project.warnings.toString();
		assertTrue(messages.contains("ghost"));
		assertTrue(messages.contains("not in local repository"));
	}

	@Test
	public void refreshPicksUpPomChangesThroughM2eContainerOnly() throws Exception {
		artifact("com.example", "alpha", "1.0", pom("com.example", "alpha", "1.0", ""));
		artifact("com.example", "beta", "1.0", pom("com.example", "beta", "1.0", ""));
		String m2eClasspath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"con\" path=\"org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		File m2eDir = project("refreshm2e", pom("com.example", "refreshm2e", "1", deps(dep("com.example", "alpha", "1.0"))), m2eClasspath);
		EclipseProject m2e = EclipseProject.open(m2eDir);
		Files.writeString(m2eDir.toPath().resolve("pom.xml"), pom("com.example", "refreshm2e", "1",
			deps(dep("com.example", "alpha", "1.0"), dep("com.example", "beta", "1.0"))));
		assertTrue(m2e.refreshSources());
		assertTrue(m2e.libraries.contains(jar("com.example", "beta", "1.0")));
		assertFalse(m2e.refreshSources());

		String plainClasspath = "<classpath><classpathentry kind=\"src\" path=\"src\"/>"
			+ "<classpathentry kind=\"output\" path=\"bin\"/></classpath>";
		File plainDir = project("refreshplain", pom("com.example", "refreshplain", "1", deps(dep("com.example", "alpha", "1.0"))), plainClasspath);
		EclipseProject plain = EclipseProject.open(plainDir);
		Files.writeString(plainDir.toPath().resolve("pom.xml"), pom("com.example", "refreshplain", "1",
			deps(dep("com.example", "alpha", "1.0"), dep("com.example", "beta", "1.0"))));
		assertFalse(plain.refreshSources());
		assertFalse(plain.libraries.contains(jar("com.example", "alpha", "1.0")));
		assertFalse(plain.libraries.contains(jar("com.example", "beta", "1.0")));
	}
}
