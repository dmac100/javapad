package javapad.feature.chat;

import javapad.plugin.CommandSpec;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.plugin.ViewHandle;
import javapad.ui.Icons;

// The AI chat feature: a bottom view running Claude Code or OpenCode in the
// multipass VM, and its Clear and Preferences commands.
public class ChatPlugin extends FeaturePlugin {
	private ChatPane pane;

	public ChatPlugin() {
		super("chat");
	}

	protected void startPlugin(Ide ide) {
		pane = new ChatPane(ide.bottomParent(), ide.theme());
		ViewHandle view = track(ide.registerBottomView("chat", "AI Chat", pane.getControl(), true, 130, pane::focusInput, Icons.Icon.CHAT));
		pane.setWaitingHook(waiting -> ide.bottomTabs().setText(view.bottomTab(), waiting ? "AI Chat (waiting)" : "AI Chat"));
		track(ide.commands().register(new CommandSpec("chat.clear", "Clear").palette("AI Chat > Clear").action(pane::clear)));
		track(ide.commands().register(new CommandSpec("chat.preferences", "Preferences...").palette("AI Chat > Preferences").action(pane::showPreferences)));
		track(ide.onProjectLoaded(p -> pane.setProject(p)));
		track(ide.onRestyle(pane::restyle));
	}

	protected void onStop() {
		pane = null;
	}
}
