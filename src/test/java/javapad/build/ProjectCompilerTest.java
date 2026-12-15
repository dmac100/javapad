package javapad.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import javapad.model.EclipseProject;
import javapad.model.Problem;
import org.junit.Test;

public class ProjectCompilerTest {
	static final long T = 1000000000000L;
	// class files sit a second after their sources, as a finished compile leaves them
	static final long TC = T + 1000;

	static File write(File root, String rel, String text) throws Exception {
		File f = new File(root, rel);
		f.getParentFile().mkdirs();
		Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
		return f;
	}

	static String aSource(String method, int value) {
		return "package p;\npublic class A {\n\tpublic int " + method + "() {\n\t\treturn " + value + ";\n\t}\n}\n";
	}

	// A in p, B in q uses A, C in r uses nothing: the shape every test starts from.
	static class Fixture {
		EclipseProject project;
		File a;
		File b;
		File c;
	}

	static Fixture newProject() throws Exception {
		Fixture fx = new Fixture();
		File root = Files.createTempDirectory("compile").toFile();
		fx.a = write(root, "src/p/A.java", aSource("value", 1));
		fx.b = write(root, "src/q/B.java", "package q;\nimport p.A;\npublic class B {\n\tpublic int get() {\n\t\treturn new A().value();\n\t}\n}\n");
		fx.c = write(root, "src/r/C.java", "package r;\npublic class C {\n\tpublic int get() {\n\t\treturn 3;\n\t}\n}\n");
		fx.project = EclipseProject.open(root);
		return fx;
	}

	static List<Problem> errors(List<Problem> problems) {
		List<Problem> out = new ArrayList<Problem>();
		for(Problem p : problems) {
			if(p.error) {
				out.add(p);
			}
		}
		return out;
	}

	static File classOf(EclipseProject project, String qualified) {
		return new File(project.outputFolder, qualified.replace('.', '/') + ".class");
	}

	static long mtime(File f) throws Exception {
		return Files.getLastModifiedTime(f.toPath()).toMillis();
	}

	static void freeze(File f, long t) throws Exception {
		Files.setLastModifiedTime(f.toPath(), FileTime.fromMillis(t));
	}

	// Every source at one old time and its class file a second later, so a later mtime proves a recompile.
	static void freezeAll(Fixture fx) throws Exception {
		for(File f : fx.project.sourceFiles()) {
			freeze(f, T);
		}
		for(String qualified : new String[] {"p.A", "q.B", "r.C"}) {
			freeze(classOf(fx.project, qualified), TC);
		}
	}

	static void touch(File f) throws Exception {
		freeze(f, T + 60000);
	}

	@Test
	public void onlyChangedSourcesAndTheirDependentsRecompile() throws Exception {
		Fixture fx = newProject();
		List<Problem> first = ProjectCompiler.compile(fx.project);
		assertTrue(errors(first).toString(), errors(first).isEmpty());
		freezeAll(fx);
		Files.write(fx.a.toPath(), aSource("value", 2).getBytes(StandardCharsets.UTF_8));
		touch(fx.a);
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		assertTrue("A not recompiled", mtime(classOf(fx.project, "p.A")) > TC);
		assertTrue("dependent B not recompiled", mtime(classOf(fx.project, "q.B")) > TC);
		assertEquals("unrelated C recompiled", TC, mtime(classOf(fx.project, "r.C")));
	}

	@Test
	public void aSignatureChangeIsReportedInDependents() throws Exception {
		Fixture fx = newProject();
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		freezeAll(fx);
		Files.write(fx.a.toPath(), aSource("result", 1).getBytes(StandardCharsets.UTF_8));
		touch(fx.a);
		List<Problem> errors = errors(ProjectCompiler.compile(fx.project));
		assertFalse(errors.toString(), errors.isEmpty());
		assertTrue(errors.toString(), errors.stream().anyMatch(p -> p.file.equals(fx.b.getAbsolutePath())));
		assertEquals(TC, mtime(classOf(fx.project, "r.C")));
	}

	@Test
	public void aDeletedSourceLosesItsClassAndBreaksItsDependents() throws Exception {
		Fixture fx = newProject();
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		freezeAll(fx);
		assertTrue(fx.a.delete());
		List<Problem> errors = errors(ProjectCompiler.compile(fx.project));
		assertFalse("orphan class kept", classOf(fx.project, "p.A").exists());
		assertTrue(errors.toString(), errors.stream().anyMatch(p -> p.file.equals(fx.b.getAbsolutePath())));
	}

	@Test
	public void aBuildWithNothingChangedCompilesNothing() throws Exception {
		Fixture fx = newProject();
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		freezeAll(fx);
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		for(String qualified : new String[] {"p.A", "q.B", "r.C"}) {
			assertEquals(qualified + " recompiled", TC, mtime(classOf(fx.project, qualified)));
		}
	}

	@Test
	public void changedBuildOptionsRecompileEverything() throws Exception {
		Fixture fx = newProject();
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		freezeAll(fx);
		fx.project.release = 17;
		assertTrue(errors(ProjectCompiler.compile(fx.project)).isEmpty());
		for(String qualified : new String[] {"p.A", "q.B", "r.C"}) {
			assertTrue(qualified + " not recompiled after the release change", mtime(classOf(fx.project, qualified)) > TC);
		}
	}
}
