package javapad.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javapad.ui.dialog.CommandList;

// The registry of every command the menus, the toolbar and the Ctrl+3 palette
// are rendered from. Core commands are registered by the menu builder, feature
// commands by their plugins; unregistering (a plugin stopping) removes the
// palette entry and tells listeners (the menu builder) to drop the menu and
// toolbar items.
public class Commands {
	public interface Listener {
		default void added(CommandSpec spec) {
		}

		default void removed(CommandSpec spec) {
		}
	}

	private final List<CommandSpec> specs = new ArrayList<CommandSpec>();
	private final CommandList palette = new CommandList();
	private final List<Listener> listeners = new ArrayList<Listener>();
	private final List<Consumer<CommandList>> dynamicProviders = new ArrayList<Consumer<CommandList>>();

	public AutoCloseable register(CommandSpec spec) {
		specs.add(spec);
		if(spec.inPalette && !spec.separator) {
			palette.add(spec.paletteLabel(), spec::run);
		}
		for(Listener listener : listeners) {
			listener.added(spec);
		}
		return () -> unregister(spec);
	}

	// A palette entry without a spec: for menus a feature builds itself (the Git menu).
	public AutoCloseable registerPalette(String label, Runnable action) {
		palette.add(label, action);
		return () -> palette.remove(label);
	}

	public void unregister(CommandSpec spec) {
		if(specs.remove(spec)) {
			if(spec.inPalette && !spec.separator) {
				palette.remove(spec.paletteLabel());
			}
			for(Listener listener : listeners) {
				listener.removed(spec);
			}
		}
	}

	public void addListener(Listener listener) {
		listeners.add(listener);
	}

	public List<CommandSpec> specs() {
		return new ArrayList<CommandSpec>(specs);
	}

	public List<CommandSpec> forMenu(String menu) {
		List<CommandSpec> result = new ArrayList<CommandSpec>();
		for(CommandSpec spec : specs) {
			if(menu != null && menu.equals(spec.menu)) {
				result.add(spec);
			}
		}
		result.sort((a, b) -> Integer.compare(a.order, b.order));
		return result;
	}

	public List<CommandSpec> toolbar() {
		List<CommandSpec> result = new ArrayList<CommandSpec>();
		for(CommandSpec spec : specs) {
			if(spec.toolbarOrder > 0) {
				result.add(spec);
			}
		}
		result.sort((a, b) -> Integer.compare(a.toolbarOrder, b.toolbarOrder));
		return result;
	}

	public CommandSpec byId(String id) {
		for(CommandSpec spec : specs) {
			if(spec.id.equals(id)) {
				return spec;
			}
		}
		return null;
	}

	// the live palette list (the Git menu and friends add their own entries to it)
	public CommandList palette() {
		return palette;
	}

	public AutoCloseable addDynamicProvider(Consumer<CommandList> provider) {
		dynamicProviders.add(provider);
		return () -> dynamicProviders.remove(provider);
	}

	// lets providers (branch and stash names) add commands to a dialog being built
	public void addDynamic(CommandList list) {
		for(Consumer<CommandList> provider : dynamicProviders) {
			provider.accept(list);
		}
	}
}
