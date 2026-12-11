package javapad.run;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.After;
import org.junit.Test;

// Starts a real JVM under the debugger and checks that it stops at a breakpoint, steps and reads variables.
public class DebuggerTest {
	static final String TARGET = "package p;\n"
		+ "public class Target {\n"
		+ "\tpublic static void main(String[] a) {\n"
		+ "\t\tint total = 0;\n"
		+ "\t\tfor(int i = 1; i <= 3; i++) {\n"
		+ "\t\t\ttotal += i;\n"
		+ "\t\t}\n"
		+ "\t\tSystem.out.println(\"done \" + total);\n"
		+ "\t}\n"
		+ "}\n";

	Process process;
	Debugger debugger;
	final BlockingQueue<Debugger.State> stops = new LinkedBlockingQueue<Debugger.State>();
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

	static Debugger.Variable variable(List<Debugger.Variable> variables, String name) {
		for(Debugger.Variable v : variables) {
			if(v.name.equals(name)) {
				return v;
			}
		}
		return null;
	}

	@Test
	public void stopsStepsAndReadsVariables() throws Exception {
		File dir = Files.createTempDirectory("debugger").toFile();
		File out = new File(dir, "bin");
		out.mkdirs();
		final File source = new File(dir, "src/p/Target.java");
		source.getParentFile().mkdirs();
		Files.write(source.toPath(), TARGET.getBytes());
		assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-g", "-d", out.getPath(), source.getPath()));

		Breakpoints points = new Breakpoints();
		points.toggle(source, 6);
		debugger = new Debugger(points, new Debugger.SourceLocator() {
			public File fileFor(String className, String sourceName) {
				return className.equals("p.Target") ? source : null;
			}

			public String classNameFor(File file) {
				return file.equals(source) ? "p.Target" : null;
			}
		}, new Debugger.Listener() {
			public void output(String text, boolean error) {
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
		process = new ProcessBuilder(Arrays.asList(Launcher.javaExecutable(), debugger.agentArgument(), "-cp", out.getPath(), "p.Target"))
			.redirectErrorStream(true).start();
		debugger.attach();

		Debugger.State first = next();
		assertEquals(6, first.frames.get(0).line);
		assertEquals("main", first.frames.get(0).method);
		assertEquals(source.getAbsolutePath(), first.frames.get(0).file.getAbsolutePath());
		List<Debugger.Variable> variables = debugger.variables(0);
		assertEquals("0", variable(variables, "total").value);
		assertEquals("1", variable(variables, "i").value);
		assertEquals(true, variable(variables, "a").argument);
		assertEquals(false, variable(variables, "total").argument);
		// the mouse over a variable's name
		assertEquals("total = 0", debugger.hoverValue(source, 6, "total"));
		assertEquals("i = 1", debugger.hoverValue(source, 6, "i"));
		// away from the stopped line, the innermost frame of the file still knows its variables
		assertEquals("total = 0", debugger.hoverValue(source, 4, "total"));
		assertEquals(null, debugger.hoverValue(source, 6, "notAVariable"));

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

		// continue through the rest of the loop and to the end of the program
		for(int n = 0; n < 10 && !ended.await(200, TimeUnit.MILLISECONDS); n++) {
			debugger.resume();
		}
		assertTrue("the program did not finish", ended.await(10, TimeUnit.SECONDS));
	}
}
