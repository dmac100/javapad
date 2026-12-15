package javapad.feature.terminal;

import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;

// The terminal feature: a bottom view with the login shell on a
// pseudo-terminal. While it has the keyboard the menu accelerators are off,
// so shortcuts like Ctrl+R reach the shell.
public class TerminalPlugin extends FeaturePlugin {
	private TerminalPane pane;

	public TerminalPlugin() {
		super("terminal");
	}

	protected void startPlugin(Ide ide) {
		pane = new TerminalPane(ide.bottomParent(), ide.theme());
		pane.setFocusListener(focus -> ide.setAcceleratorsEnabled(!focus));
		track(ide.registerBottomView("terminal", "Terminal", pane.getControl(), true, 110, pane::ensureStarted, Icons.Icon.TERMINAL));
		track(ide.onBottomSelection(id -> {
			if(id.equals("terminal")) {
				pane.ensureStarted();
			}
		}));
		track(ide.onProjectLoaded(p -> pane.setProject(p)));
		track(ide.onRestyle(pane::restyle));
		track(ide.onDispose(pane::stop));
	}

	protected void onStop() {
		if(pane != null) {
			pane.stop();
		}
		pane = null;
	}
}
