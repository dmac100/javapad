package javapad.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class PluginManagerTest {
	// a plugin that records its lifecycle and closes a tracked disposable on stop
	static class Fake extends FeaturePlugin {
		int starts;
		int stops;
		final AtomicBoolean disposableClosed = new AtomicBoolean();

		Fake(String id) {
			super(id);
		}

		protected void startPlugin(Ide ide) {
			starts++;
			track(() -> disposableClosed.set(true));
		}

		protected void onStop() {
			stops++;
		}
	}

	@Test
	public void disabledPluginsDoNotStart() throws Exception {
		Fake fake = new Fake("fake");
		PluginManager manager = new PluginManager(Arrays.<Plugin>asList(fake), m -> {
		}, tempFile(), "fake");
		manager.startAll(null);
		assertEquals(0, fake.starts);
		assertFalse(manager.isEnabled("fake"));
	}

	@Test
	public void runtimeDisableStopsAndPersists() throws Exception {
		Fake fake = new Fake("fake");
		File file = tempFile();
		PluginManager manager = new PluginManager(Arrays.<Plugin>asList(fake), m -> {
		}, file, null);
		manager.startAll(null);
		assertEquals(1, fake.starts);
		assertTrue(manager.isEnabled("fake"));
		manager.setEnabled("fake", false);
		assertFalse(manager.isEnabled("fake"));
		assertEquals(1, fake.stops);
		assertTrue("the tracked disposable was closed on stop", fake.disposableClosed.get());
		assertEquals("fake\n", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
		// and enabling again starts it afresh, with the file cleared
		manager.setEnabled("fake", true);
		assertEquals(2, fake.starts);
		assertEquals("", new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
	}

	@Test
	public void disabledListParsing() {
		assertEquals(new java.util.HashSet<String>(Arrays.asList("git", "debugger")), PluginManager.parseDisabled("git, debugger"));
		assertEquals(new java.util.HashSet<String>(Arrays.asList("git", "debugger")), PluginManager.parseDisabled("git\ndebugger\n"));
		assertTrue(PluginManager.parseDisabled(null).isEmpty());
		assertTrue(PluginManager.parseDisabled("").isEmpty());
	}

	private static File tempFile() throws Exception {
		File file = File.createTempFile("javapad-test-disabled", ".txt");
		file.deleteOnExit();
		new File(file.getParent()).mkdirs();
		return file;
	}
}
