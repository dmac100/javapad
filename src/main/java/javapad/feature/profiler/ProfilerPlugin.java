package javapad.feature.profiler;

import javapad.plugin.CommandSpec;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;

// The profiler feature: a Profile view and the Run > Profile commands,
// launching programs with Java Flight Recorder through the launch service.
public class ProfilerPlugin extends FeaturePlugin {
	private ProfilePane pane;
	private ProfilerController controller;

	public ProfilerPlugin() {
		super("profiler");
	}

	protected void startPlugin(Ide ide) {
		pane = new ProfilePane(ide.bottomParent(), ide.theme());
		controller = new ProfilerController(ide, pane);
		pane.setOpener(ide::openLine);
		track(ide.registerBottomView("profile", "Profile", pane.getControl(), false, 70, null, Icons.Icon.PROFILE));
		track(ide.commands().register(new CommandSpec("profile.run", "Profile").menu("Run", 60).action(controller::profileActive)));
		track(ide.commands().register(new CommandSpec("profile.main", "Profile Main Class...").menu("Run", 70).action(controller::profileMainClass)));
		track(ide.launch().addFinishedListener(30, code -> controller.onFinished()));
		track(ide.onProjectLoaded(p -> {
			pane.setProject(p);
			pane.clear();
		}));
		track(ide.automation().registerAction("profile", (automation, finish) -> {
			ide.launch().setIdleHook(finish);
			controller.profileActive();
		}));
	}

	protected void onStop() {
		pane = null;
		controller = null;
	}
}
