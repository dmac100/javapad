package javapad.feature.debugger;

import javapad.run.Launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import javapad.lang.CompletionEngine;
import javapad.lang.JavaAnalyzer;
import javapad.lang.Proposal;
import javapad.lang.TypeIndex;
import javapad.model.EclipseProject;
import org.junit.After;
import org.junit.Test;

// Starts real JVMs under the debugger and checks that it stops at a breakpoint, steps, reads variables and that
// the REPL runs against the same objects.
public class DebuggerTest {
	static final String TARGET = "package p;\n"
		+ "public class Target {\n"
		+ "\tstatic class Box {\n"
		+ "\t\tint value = 5;\n"
		+ "\t}\n"
		+ "\tpublic static void main(String[] a) {\n"
		+ "\t\tBox box = new Box();\n"
		+ "\t\tint total = 0;\n"
		+ "\t\tfor(int i = 1; i <= 3; i++) {\n"
		+ "\t\t\ttotal += i;\n"
		+ "\t\t}\n"
		+ "\t\tSystem.out.println(\"done \" + total);\n"
		+ "\t}\n"
		+ "}\n";
	// the breakpoint line: total += i;
	static final int LINE = 10;

	static final String INSTANCE = "package p;\n"
		+ "public class Inst {\n"
		+ "\tprivate int text = 7;\n"
		+ "\tprivate static class Helper {\n"
		+ "\t\tprivate int inner = 3;\n"
		+ "\t\tvoid go() {\n"
		+ "\t\t\tint y = 1;\n"
		+ "\t\t\tinner = inner + y;\n"
		+ "\t\t}\n"
		+ "\t}\n"
		+ "\tprivate int twice() {\n"
		+ "\t\treturn text * 2;\n"
		+ "\t}\n"
		+ "\tvoid work() {\n"
		+ "\t\tint x = 2;\n"
		+ "\t\ttext = text + x;\n"
		+ "\t}\n"
		+ "\tpublic static void main(String[] a) {\n"
		+ "\t\tnew Inst().work();\n"
		+ "\t\tnew Helper().go();\n"
		+ "\t\tlong until = System.currentTimeMillis() + 5000;\n"
		+ "\t\twhile(System.currentTimeMillis() < until) { }\n"
		+ "\t}\n"
		+ "}\n";
	// the breakpoint line: text = text + x;
	static final int INSTANCE_LINE = 16;
	// the breakpoint line: inner = inner + y; (in the private nested class)
	static final int HELPER_LINE = 8;

	static final String DROP = "package p;\n"
		+ "public class Drop {\n"
		+ "\tstatic int inner(int x) {\n"
		+ "\t\tint y = x + 1;\n"
		+ "\t\treturn y;\n"
		+ "\t}\n"
		+ "\tstatic int middle(int x) {\n"
		+ "\t\treturn inner(x) + 1;\n"
		+ "\t}\n"
		+ "\tpublic static void main(String[] a) {\n"
		+ "\t\tint r = middle(3);\n"
		+ "\t\tSystem.out.println(r);\n"
		+ "\t}\n"
		+ "}\n";
	// the breakpoint line: int y = x + 1;
	static final int DROP_LINE = 4;

	Process process;
	Debugger debugger;
	File out;
	File projectDir;
	final BlockingQueue<Debugger.State> stops = new LinkedBlockingQueue<Debugger.State>();
	final java.util.List<String> messages = java.util.Collections.synchronizedList(new ArrayList<String>());
	final CountDownLatch ended = new CountDownLatch(1);

	@After
	public void tearDown() {
		if(debugger != null) {
			debugger.close();
		}
		if(process != null) {
			process.destroyForcibly();
		}
	}

	Debugger.State next() throws InterruptedException {
		Debugger.State state = stops.poll(15, TimeUnit.SECONDS);
		assertNotNull("the debugger did not stop", state);
		return state;
	}

	// Compiles the source as p.<name>, starts it under the debugger with a breakpoint at line, and waits for the stop.
	File start(String source, String name, int line) throws Exception {
		File dir = Files.createTempDirectory("debugger").toFile();
		projectDir = dir;
		out = new File(dir, "bin");
		out.mkdirs();
		final File file = new File(dir, "src/p/" + name + ".java");
		file.getParentFile().mkdirs();
		Files.write(file.toPath(), source.getBytes());
		assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-g", "-d", out.getPath(), file.getPath()));
		Breakpoints points = new Breakpoints();
		points.toggle(file, line);
		debugger = new Debugger(points, new Debugger.SourceLocator() {
			public File fileFor(String className, String sourceName) {
				return className.startsWith("p." + name) ? file : null;
			}

			public String classNameFor(File f) {
				return f.equals(file) ? "p." + name : null;
			}
		}, new Debugger.Listener() {
			public void output(String text, boolean error) {
				messages.add(text);
			}

			public void stopped(Debugger.State state) {
				stops.add(state);
			}

			public void resumed() {
			}

			public void finished() {
				ended.countDown();
			}
		});
		process = new ProcessBuilder(Arrays.asList(Launcher.javaExecutable(), debugger.agentArgument(), "-cp", out.getPath(), "p." + name))
			.redirectErrorStream(true).start();
		debugger.attach();
		return file;
	}

	static Debugger.Variable variable(List<Debugger.Variable> variables, String name) {
		for(Debugger.Variable v : variables) {
			if(v.name.equals(name)) {
				return v;
			}
		}
		return null;
	}

	@Test
	public void dropsToACallerFrame() throws Exception {
		start(DROP, "Drop", DROP_LINE);
		Debugger.State first = next();
		assertEquals("inner", first.frames.get(0).method);
		assertEquals("middle", first.frames.get(1).method);
		assertEquals("main", first.frames.get(2).method);
		// the top frame itself cannot be dropped to
		assertEquals(null, debugger.dropToFrame(0));
		Debugger.State dropped = debugger.dropToFrame(1);
		assertNotNull(messages.toString(), dropped);
		assertEquals("middle", dropped.frames.get(0).method);
		assertEquals(2, dropped.frames.size());
	}

	@Test
	public void stopsStepsReadsAndEvaluates() throws Exception {
		File source = start(TARGET, "Target", LINE);
		Debugger.State first = next();
		assertEquals(LINE, first.frames.get(0).line);
		assertEquals("main", first.frames.get(0).method);
		assertEquals(source.getAbsolutePath(), first.frames.get(0).file.getAbsolutePath());
		List<Debugger.Variable> variables = debugger.variables(0);
		assertEquals("0", variable(variables, "total").value);
		assertEquals("1", variable(variables, "i").value);
		assertEquals(true, variable(variables, "a").argument);
		assertEquals(false, variable(variables, "total").argument);
		// the mouse over a variable's name
		assertEquals("total = 0", debugger.hoverValue(source, LINE, "total"));
		assertEquals("i = 1", debugger.hoverValue(source, LINE, "i"));
		// away from the stopped line, the innermost frame of the file still knows its variables
		assertEquals("total = 0", debugger.hoverValue(source, 8, "total"));
		assertEquals(null, debugger.hoverValue(source, LINE, "notAVariable"));

		debugger.step(Debugger.STEP_OVER);
		next();
		assertEquals("1", variable(debugger.variables(0), "total").value);

		// keep stepping until the loop body has run twice more
		int total = 1;
		for(int n = 0; n < 6 && total != 3; n++) {
			debugger.step(Debugger.STEP_OVER);
			next();
			Debugger.Variable v = variable(debugger.variables(0), "total");
			total = v == null ? -1 : Integer.parseInt(v.value);
		}
		assertEquals(3, total);

		// the REPL runs in the same VM: it reads the real objects and changes them
		Repl repl = new Repl(debugger, out.getPath());
		repl.reset(source, "p.Target", TARGET, debugger.variables(0), 0);
		assertEquals(Arrays.asList("5"), repl.eval("box.value").lines);
		assertEquals(Arrays.asList("9"), repl.eval("box.value = 9").lines);
		assertEquals(Arrays.asList("9"), repl.eval("box.value").lines);
		assertEquals(Arrays.asList("0"), repl.eval("a.length").lines);
		// an assignment to a local is written back into the frame, and the next evaluation starts from it
		assertEquals(Arrays.asList("5"), repl.eval("total = total + 2").lines);
		assertEquals("5", variable(debugger.variables(0), "total").value);
		assertEquals(Arrays.asList("7"), repl.eval("total = total + 2").lines);
		assertEquals("7", variable(debugger.variables(0), "total").value);
		// a declaration that throws is forgotten: the next snippet does not cast its empty slot
		assertFalse(repl.eval("int n = 1 / 0;").lines.isEmpty());
		assertEquals(Arrays.asList("7"), repl.eval("total").lines);
		// several statements: the result belongs to the last one, so nothing is written into total, and a note says
		// that the frame locals the snippet changed keep their value
		int i = Integer.parseInt(variable(debugger.variables(0), "i").value);
		Repl.Result multi = repl.eval("total = 5; i = 6;");
		assertTrue(multi.lines.toString(), multi.lines.toString().contains("Note:"));
		assertEquals("7", variable(debugger.variables(0), "total").value);
		assertEquals(String.valueOf(i), variable(debugger.variables(0), "i").value);
		// null is a value: it is written back to a reference local
		assertEquals(Arrays.asList("null"), repl.eval("a = null").lines);
		assertEquals("null", variable(debugger.variables(0), "a").value);
		// an import typed into the REPL stays for the next snippets
		assertEquals(Arrays.asList(), repl.eval("import java.util.regex.Pattern;").lines);
		assertEquals(Arrays.asList("true"), repl.eval("Pattern.compile(\"a+\").matcher(\"aa\").matches()").lines);
		assertFalse(repl.eval("import not.a.real.Thing;").lines.isEmpty());
		// the completion unit has the frame's context and the REPL's declarations
		Repl.Wrapper wrapper = repl.completionUnit("tota", 4);
		assertTrue(wrapper.text.contains("int total"));
		assertTrue(wrapper.text.startsWith("tota", wrapper.start));

		// continue through the rest of the loop and to the end of the program
		for(int n = 0; n < 10 && !ended.await(200, TimeUnit.MILLISECONDS); n++) {
			debugger.resume();
		}
		assertTrue("the program did not finish", ended.await(10, TimeUnit.SECONDS));
	}

	@Test
	public void instanceMembersAreDirectlyInScope() throws Exception {
		File source = start(INSTANCE, "Inst", INSTANCE_LINE);
		next();
		Repl repl = new Repl(debugger, out.getPath());
		repl.reset(source, "p.Inst", INSTANCE, debugger.variables(0), 0);
		// no "non-static variable text cannot be referenced from a static context"
		assertEquals(Arrays.asList("\"7 14 2\""), repl.eval("text + \" \" + twice() + \" \" + x").lines);
		assertEquals(Arrays.asList("20"), repl.eval("text = 20").lines);
		assertEquals(Arrays.asList("20"), repl.eval("text").lines);
		assertEquals(Arrays.asList("40"), repl.eval("twice()").lines);
		// an exception inside the inner class comes back as a message, and the session goes on
		assertTrue(repl.eval("text / 0").lines.get(0).startsWith("Exception: java.lang.ArithmeticException"));
		assertEquals(Arrays.asList("20"), repl.eval("text").lines);
		// completion after "this." sees the instance's members, private ones too
		Repl.Wrapper wrapper = repl.completionUnit("this.", 5);
		assertTrue(wrapper.text.startsWith("__this.", wrapper.start));
		assertEquals(wrapper.start + "__this.".length(), wrapper.offset);
		EclipseProject project = EclipseProject.open(projectDir);
		CompletionEngine engine = new CompletionEngine(new JavaAnalyzer(project), () -> TypeIndex.build(project.sourceFolders, project.libraries));
		CompletionEngine.Completions completions = engine.propose(source, wrapper.text, wrapper.offset);
		List<String> names = new ArrayList<String>();
		for(Proposal p : completions.proposals) {
			names.add(p.name);
		}
		assertTrue(names.toString(), names.contains("twice"));
		assertTrue(names.toString(), names.contains("text"));

		// while the program runs, snippets run outside any class but keep the REPL's variables and imports
		debugger.resume();
		Thread.sleep(200);
		assertEquals(Arrays.asList("1"), repl.eval("int one = 1;").lines);
		assertEquals(Arrays.asList("2"), repl.eval("one + 1").lines);
		assertEquals(Arrays.asList(), repl.eval("import java.util.regex.Pattern;").lines);
		assertEquals(Arrays.asList("true"), repl.eval("Pattern.compile(\"a+\").matcher(\"aa\").matches()").lines);
	}

	@Test
	public void privateNestedClassMembersAreInScope() throws Exception {
		File source = start(INSTANCE, "Inst", HELPER_LINE);
		next();
		Repl repl = new Repl(debugger, out.getPath());
		repl.reset(source, "p.Inst$Helper", INSTANCE, debugger.variables(0), 0);
		assertEquals(Arrays.asList("4"), repl.eval("inner + y").lines);
		assertEquals(Arrays.asList("3"), repl.eval("this.inner").lines);
	}
}
