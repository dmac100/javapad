package javapad.plugin;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

// Starts and stops the built-in feature plugins. A plugin is disabled by
// listing its id in ~/.javapad/disabled-plugins (one per line or comma
// separated), in the javapad.disabled system property (comma separated), or
// at runtime with setEnabled (used by the headless automation; there is no
// UI for it). Runtime changes are persisted to the file.
public class PluginManager {
	public static final String DISABLED_PROPERTY = "javapad.disabled";
	static final File DISABLED_FILE = new File(System.getProperty("user.home"), ".javapad/disabled-plugins");

	private final Map<String, Plugin> plugins = new LinkedHashMap<String, Plugin>();
	private final Set<String> running = new HashSet<String>();
	private final Set<String> disabled;
	private final File disabledFile;
	private final Consumer<String> errorSink;
	private Ide ide;

	public PluginManager(List<Plugin> plugins, Consumer<String> errorSink) {
		this(plugins, errorSink, DISABLED_FILE, System.getProperty(DISABLED_PROPERTY));
	}

	PluginManager(List<Plugin> plugins, Consumer<String> errorSink, File disabledFile, String disabledProperty) {
		for(Plugin plugin : plugins) {
			this.plugins.put(plugin.id(), plugin);
		}
		this.errorSink = errorSink;
		this.disabledFile = disabledFile;
		disabled = new HashSet<String>(readDisabled(disabledFile));
		disabled.addAll(parseDisabled(disabledProperty));
	}

	// The disabled ids in a file's text (one per line, or comma separated).
	static Set<String> parseDisabled(String text) {
		Set<String> ids = new HashSet<String>();
		if(text == null) {
			return ids;
		}
		for(String part : text.split("[,\\s]+")) {
			String id = part.trim();
			if(!id.isEmpty()) {
				ids.add(id);
			}
		}
		return ids;
	}

	private static Set<String> readDisabled(File file) {
		try {
			return parseDisabled(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
		} catch(Exception e) {
			return new HashSet<String>();
		}
	}

	public void startAll(Ide ide) {
		this.ide = ide;
		for(Plugin plugin : plugins.values()) {
			if(!disabled.contains(plugin.id())) {
				startOne(plugin);
			}
		}
	}

	private void startOne(Plugin plugin) {
		try {
			plugin.start(ide);
			running.add(plugin.id());
			disabled.remove(plugin.id());
		} catch(Throwable t) {
			t.printStackTrace();
			errorSink.accept("The " + plugin.id() + " feature failed to start:\n" + t);
		}
	}

	// Starts a stopped plugin or stops a running one, and remembers the choice.
	public void setEnabled(String id, boolean enabled) {
		Plugin plugin = plugins.get(id);
		if(plugin == null) {
			return;
		}
		if(enabled) {
			disabled.remove(id);
			if(!running.contains(id)) {
				startOne(plugin);
			}
		} else {
			disabled.add(id);
			if(running.remove(id)) {
				try {
					plugin.stop();
				} catch(Throwable t) {
					t.printStackTrace();
					errorSink.accept("Stopping the " + id + " feature failed:\n" + t);
				}
			}
		}
		saveDisabled();
	}

	private void saveDisabled() {
		try {
			disabledFile.getParentFile().mkdirs();
			List<String> ids = new ArrayList<String>(disabled);
			ids.sort(null);
			Files.write(disabledFile.toPath(), (String.join("\n", ids) + (ids.isEmpty() ? "" : "\n")).getBytes(StandardCharsets.UTF_8));
		} catch(Exception e) {
			e.printStackTrace();
		}
	}

	public boolean isEnabled(String id) {
		return running.contains(id);
	}

	public Plugin get(String id) {
		return plugins.get(id);
	}

	public List<Plugin> plugins() {
		return new ArrayList<Plugin>(plugins.values());
	}

	// the ids disabled at start-up (file and property), for tests and diagnostics
	Set<String> disabledIds() {
		return new HashSet<String>(disabled);
	}
}
