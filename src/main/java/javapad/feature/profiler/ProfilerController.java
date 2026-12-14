package javapad.feature.profiler;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import javapad.plugin.Ide;
import javapad.run.Launcher;
import javapad.run.MainFinder;
import javapad.ui.action.LaunchService;
import org.eclipse.swt.widgets.Display;

// Profiling: runs a main class under Java Flight Recorder through the launch
// service and shows the recording in the Profile tab when the program exits.
public class ProfilerController {
	private final Display display;
	private final Ide ide;
	private final LaunchService launch;
	private final ProfilePane profilePane;
	// the recording of the running profiled program; null when it is not a profile run
	private File profileRecording;

	public ProfilerController(Ide ide, ProfilePane profilePane) {
		this.ide = ide;
		this.launch = ide.launch();
		this.display = ide.display();
		this.profilePane = profilePane;
	}

	// Profiles the main class of the active file, or else the project's.
	public void profileActive() {
		profileFrom(ide.currentFile());
	}

	// Profiles a main class, recording its method timings to show in the Profile tab.
	public void profileFrom(File f) {
		if(launch.project() == null) {
			ide.error("Open a project first.");
			return;
		}
		launch.beforeBuild().run();
		launch.runMains(f, mainLaunch());
	}

	public void profileMainClass() {
		if(launch.project() == null) {
			ide.error("Open a project first.");
			return;
		}
		List<MainFinder.Main> mains = launch.allMains();
		if(mains.isEmpty()) {
			ide.error("No class with a main method found in " + launch.project().name);
			return;
		}
		launch.runOneOf(mains, mainLaunch());
	}

	LaunchService.MainLaunch mainLaunch() {
		return new LaunchService.MainLaunch() {
			private File recording;

			public String dialogTitle() {
				return "Profile which main class?";
			}

			public boolean repeatable() {
				return false;
			}

			public void launched(MainFinder.Main main) {
				recording = newProfileFile();
				profileRecording = recording;
				ide.console().append("Profiling " + main.className + ": the profile opens when the program exits.\n", false);
			}

			public List<String> command(Launcher l, MainFinder.Main main) {
				String cls = main.className;
				return l.profileCommand(cls, launch.settings().getVmArgs(cls), launch.settings().getArgs(cls), recording);
			}
		};
	}

	// A recording path without commas, which the JFR launch option cannot take.
	File newProfileFile() {
		try {
			File dir = Files.createTempDirectory("javapad-profile").toFile();
			return new File(dir, "profile.jfr");
		} catch(IOException e) {
			File dir = new File(launch.project().root, ".javapad/profile");
			dir.mkdirs();
			return new File(dir, "profile.jfr");
		}
	}

	// The launch service's finished call: show the recording of the run that just ended, if any.
	public boolean onFinished() {
		File recording = profileRecording;
		profileRecording = null;
		if(recording != null) {
			showProfile(recording);
		}
		return false;
	}

	// Reads the recording off the UI thread and shows its method timings.
	void showProfile(File recording) {
		if(!recording.isFile()) {
			ide.console().append("No profile was written: the program may have been stopped.\n", true);
			return;
		}
		ide.console().append("Reading the profile...\n", false);
		Thread t = new Thread(() -> {
			Profile parsed = null;
			String failure = null;
			try {
				parsed = Profile.read(recording);
				recording.delete();
				recording.getParentFile().delete();
			} catch(Exception e) {
				failure = String.valueOf(e);
			}
			Profile result = parsed;
			String error = failure;
			display.asyncExec(() -> {
				if(profilePane.getControl().isDisposed()) {
					return;
				}
				if(result == null) {
					ide.console().append("Cannot read the profile: " + error + "\n", true);
					return;
				}
				profilePane.setProfile(result);
				ide.showBottomView("profile");
			});
		}, "profile");
		t.setDaemon(true);
		t.start();
	}
}
