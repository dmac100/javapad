package javapad.plugin;

import java.util.ArrayList;
import java.util.List;

// Base class for the built-in feature plugins. Everything a plugin registers
// with the core returns an AutoCloseable; track() remembers it here so stop()
// removes every contribution (views, commands, menu items, automation
// actions) in reverse order, and the plugin can be started again later.
public abstract class FeaturePlugin implements Plugin {
	private final String id;
	private Ide ide;
	private final List<AutoCloseable> disposables = new ArrayList<AutoCloseable>();

	protected FeaturePlugin(String id) {
		this.id = id;
	}

	public final String id() {
		return id;
	}

	protected abstract void startPlugin(Ide ide);

	protected void onStop() {
	}

	public final void start(Ide ide) {
		this.ide = ide;
		startPlugin(ide);
	}

	public final void stop() {
		for(int i = disposables.size() - 1; i >= 0; i--) {
			try {
				disposables.get(i).close();
			} catch(Exception e) {
				e.printStackTrace();
			}
		}
		disposables.clear();
		try {
			onStop();
		} finally {
			ide = null;
		}
	}

	protected Ide ide() {
		return ide;
	}

	// Registers a contribution to be removed by stop(); returns it for keeping references.
	protected final <T extends AutoCloseable> T track(T disposable) {
		disposables.add(disposable);
		return disposable;
	}
}
