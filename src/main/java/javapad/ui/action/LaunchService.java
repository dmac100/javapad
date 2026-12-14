package javapad.ui.action;

import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.EditorTabs;
import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.ConsolePane;
import javapad.ui.pane.ProblemsPane;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javapad.build.ProjectCompiler;
import javapad.model.EclipseProject;
import javapad.model.Problem;
import javapad.run.HotSwap;
import javapad.run.LaunchSettings;
import javapad.run.Launcher;
import javapad.run.MainFinder;
import javapad.run.OutputListener;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.ToolItem;

// The core launch service: builds the project and runs its programs, feeding
// output to the console and the problems list, and owns the one running
// process. How a program is launched (run, profiled, debugged) and what
// happens when it finishes are contributions from the features: a MainLaunch
// builds the command, and finished/stop/idle listeners run in priority order.
public class LaunchService {
	// How one main class is launched: the dialog title when several mains
	// could be meant, and the command to run.
	public interface MainLaunch {
		String dialogTitle();

		List<String> command(Launcher launcher, MainFinder.Main main);

		// a profiled run does not become the repeatable "last launch"
		default boolean repeatable() {
			return true;
		}

		// runs just before the process starts (the profiler opens its recording here)
		default void launched(MainFinder.Main main) {
		}
	}

	// Runs when a process finishes; return true when a follow-up process was
	// launched (the test fixer re-running failures), so done() is skipped.
	public interface FinishedListener {
		boolean finished(int exitCode);
	}

	private static class FinishedReg {
		final int priority;
		final FinishedListener listener;

		FinishedReg(int priority, FinishedListener listener) {
			this.priority = priority;
			this.listener = listener;
		}
	}

	private final Display display;
	private final Shell shell;
	private final EditorTabs editors;
	private final ConsolePane console;
	private final ProblemsPane problemsPane;
	private final CodeAssist assist;
	private final BottomTabs bottom;
	private final BottomTabs.Tab consoleTab;
	private final BottomTabs.Tab problemsTab;
	private final Supplier<File> currentFile;
	private final Runnable beforeBuild;
	private final Consumer<String> errorSink;
	private final List<FinishedReg> finishedListeners = new ArrayList<FinishedReg>();
	private final List<Runnable> stopListeners = new ArrayList<Runnable>();
	private final List<Runnable> idleListeners = new ArrayList<Runnable>();
	private final List<Runnable> launchListeners = new ArrayList<Runnable>();
	private final List<Runnable> startListeners = new ArrayList<Runnable>();
	private EclipseProject project;
	private LaunchSettings settings;
	private Launcher launcher;
	private ToolItem stopItem;
	private boolean busy;
	private Runnable idleHook;
	// connected to the running main program while hot swap is on; null otherwise
	private HotSwap hotSwap;
	private boolean hotSwapOn = HotSwap.enabled();
	// repeats the last main class launch; null until something has been launched
	private Runnable lastLaunch;
	private Predicate<File> testFile;
	private Consumer<File> testRunner;

	public LaunchService(Display display, Shell shell, EditorTabs editors, ConsolePane console, ProblemsPane problemsPane, CodeAssist assist,
		BottomTabs bottom, BottomTabs.Tab consoleTab, BottomTabs.Tab problemsTab, Supplier<File> currentFile, Runnable beforeBuild, Consumer<String> errorSink) {
		this.display = display;
		this.shell = shell;
		this.editors = editors;
		this.console = console;
		this.problemsPane = problemsPane;
		this.assist = assist;
		this.bottom = bottom;
		this.consoleTab = consoleTab;
		this.problemsTab = problemsTab;
		this.currentFile = currentFile;
		this.beforeBuild = beforeBuild;
		this.errorSink = errorSink;
	}

	public void setProject(EclipseProject project, LaunchSettings settings) {
		this.project = project;
		this.settings = settings;
		lastLaunch = null;
	}

	public EclipseProject project() {
		return project;
	}

	public LaunchSettings settings() {
		return settings;
	}

	public Runnable beforeBuild() {
		return beforeBuild;
	}

	public boolean isRunning() {
		return launcher != null && launcher.isRunning();
	}

	public boolean busy() {
		return busy;
	}

	public void setStopItem(ToolItem item) {
		stopItem = item;
		updateStop();
	}

	// the callback that runs once the build and any process have finished (used by the headless automation)
	public void setIdleHook(Runnable hook) {
		idleHook = hook;
	}

	public boolean hotSwapOn() {
		return hotSwapOn;
	}

	// Turns hot swapping on or off for the programs started from now on, and remembers the choice.
	public void setHotSwap(boolean on) {
		hotSwapOn = on;
		HotSwap.setEnabled(on);
		console.append(on ? "Hot swap on: saved changes go into the running program (restart a program started before this)\n" : "Hot swap off\n", false);
	}

	public void sendInput(String text) {
		if(launcher != null) {
			launcher.sendInput(text);
		}
	}

	void error(String message) {
		errorSink.accept(message);
	}

	// the stop button is only live while a process is running
	void updateStop() {
		if(stopItem != null && !stopItem.isDisposed()) {
			stopItem.setEnabled(launcher != null && launcher.isRunning());
		}
	}

	// closing the returned handle takes the listener out again (its feature stopped)
	public AutoCloseable addFinishedListener(int priority, FinishedListener listener) {
		FinishedReg reg = new FinishedReg(priority, listener);
		finishedListeners.add(reg);
		finishedListeners.sort((a, b) -> Integer.compare(a.priority, b.priority));
		return () -> finishedListeners.remove(reg);
	}

	public AutoCloseable addStopListener(Runnable listener) {
		stopListeners.add(listener);
		return () -> stopListeners.remove(listener);
	}

	public AutoCloseable addIdleListener(Runnable listener) {
		idleListeners.add(listener);
		return () -> idleListeners.remove(listener);
	}

	public AutoCloseable addLaunchListener(Runnable listener) {
		launchListeners.add(listener);
		return () -> launchListeners.remove(listener);
	}

	// Runs when a main program is started with startProcess (not for a feature's own launches).
	public AutoCloseable addStartListener(Runnable listener) {
		startListeners.add(listener);
		return () -> startListeners.remove(listener);
	}

	public void setLastLaunch(Runnable lastLaunch) {
		this.lastLaunch = lastLaunch;
	}

	// The JUnit feature runs a file itself when it is a test class; runFrom asks it first.
	public void setTestLauncher(Predicate<File> testFile, Consumer<File> testRunner) {
		this.testFile = testFile;
		this.testRunner = testRunner;
	}

	public void runActive() {
		runFrom(currentFile.get());
	}

	// Repeats the last main class or test run; the first time, it runs what the active file suggests.
	public void runLast() {
		if(lastLaunch == null) {
			runActive();
			return;
		}
		beforeBuild.run();
		lastLaunch.run();
	}

	public void build(Runnable then) {
		if(project == null) {
			done();
			return;
		}
		if(!editors.saveAll()) {
			done();
			return;
		}
		beforeBuild.run();
		if(busy) {
			return;
		}
		busy = true;
		console.append("Building " + project.name + "...\n", false);
		EclipseProject p = project;
		Thread t = new Thread(() -> {
			List<Problem> problems = ProjectCompiler.compile(p);
			display.asyncExec(() -> {
				busy = false;
				showProblems(problems);
				if(then == null) {
					hotSwapAfterBuild();
				}
				if(then != null) {
					then.run();
				}
				done();
			});
		}, "compile");
		t.setDaemon(true);
		t.start();
	}

	void showProblems(List<Problem> problems) {
		problemsPane.setProblems(problems);
		editors.setProblems(problems);
		int errors = problemsPane.errorCount();
		bottom.setText(problemsTab, "Problems (" + problemsPane.count() + ")");
		console.append(errors == 0 ? "Build OK\n" : "Build failed: " + errors + " error(s)\n", errors > 0);
		assist.refresh();
		if(errors > 0) {
			bottom.show(problemsTab);
		}
	}

	// after a save or Ctrl+B, puts the new code into the running program
	void hotSwapAfterBuild() {
		if(hotSwap == null || launcher == null || !launcher.isRunning()) {
			return;
		}
		if(hasErrors()) {
			console.append("Not hot-swapped: the build has errors\n", true);
			return;
		}
		hotSwap.swap();
	}

	// Adds the hot-swap agent to a main program's command and attaches to it.
	List<String> withHotSwap(List<String> command) {
		closeHotSwap();
		if(!hotSwapOn || HotSwap.hasAgent(command)) {
			return command;
		}
		HotSwap swap = new HotSwap(project.outputFolder, (text, error) -> display.asyncExec(() -> {
			if(!console.getControl().isDisposed()) {
				console.append(text, error);
			}
		}));
		List<String> result = new ArrayList<String>(command);
		result.add(1, swap.agentArgument());
		hotSwap = swap;
		swap.attach();
		return result;
	}

	public void closeHotSwap() {
		if(hotSwap != null) {
			hotSwap.close();
			hotSwap = null;
		}
	}

	public void done() {
		for(Runnable listener : idleListeners) {
			listener.run();
		}
		if(idleHook != null && !busy && (launcher == null || !launcher.isRunning())) {
			Runnable r = idleHook;
			idleHook = null;
			r.run();
		}
	}

	public boolean hasErrors() {
		return problemsPane.errorCount() > 0;
	}

	public void runFrom(File f) {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		beforeBuild.run();
		if(f != null && f.isFile() && testFile != null && testFile.test(f)) {
			testRunner.accept(f);
			return;
		}
		runMains(f, runMain());
	}

	// The plain run: the main command, hot-swapped when that is on.
	public MainLaunch runMain() {
		return new MainLaunch() {
			public String dialogTitle() {
				return "Run which main class?";
			}

			public List<String> command(Launcher l, MainFinder.Main main) {
				String cls = main.className;
				return withHotSwap(l.mainCommand(cls, settings.getVmArgs(cls), settings.getArgs(cls)));
			}
		};
	}

	public void runMains(File f, MainLaunch launch) {
		List<MainFinder.Main> mains = mainsFor(f);
		if(mains.isEmpty()) {
			error("No class with a main method found in " + project.name);
			return;
		}
		runOneOf(mains, launch);
	}

	// The mains the file has, or else the project's.
	public List<MainFinder.Main> mainsFor(File f) {
		List<MainFinder.Main> mains = new ArrayList<MainFinder.Main>();
		if(f != null && f.isFile() && f.getName().endsWith(".java")) {
			EditorTab tab = tabFor(f);
			mains = tab != null ? MainFinder.inSource(f, tab.editor.getContent()) : MainFinder.inFile(f);
		}
		if(mains.isEmpty()) {
			mains = allMains();
		}
		return mains;
	}

	public EditorTab tabFor(File f) {
		for(EditorTab tab : editors.tabs()) {
			if(tab.file.equals(f)) {
				return tab;
			}
		}
		return null;
	}

	// Every main in the project, using the text of files that have unsaved changes.
	public List<MainFinder.Main> allMains() {
		Map<File, String> unsaved = new HashMap<File, String>();
		for(EditorTab tab : editors.tabs()) {
			if(tab.isDirty() && tab.file.getName().endsWith(".java")) {
				unsaved.put(tab.file, tab.editor.getContent());
			}
		}
		return MainFinder.inProject(project.sourceFolders, unsaved);
	}

	// Runs the only candidate, or asks which one; the last choice is offered first.
	void runOneOf(List<MainFinder.Main> mains) {
		runOneOf(mains, runMain());
	}

	public void runOneOf(List<MainFinder.Main> mains, MainLaunch launch) {
		MainFinder.Main pick = mains.get(0);
		if(mains.size() > 1) {
			List<MainFinder.Main> ordered = new ArrayList<MainFinder.Main>(mains);
			String last = settings.getLastMain();
			ordered.sort((a, b) -> Boolean.compare(!b.className.equals(last), !a.className.equals(last)));
			List<String> labels = new ArrayList<String>();
			for(MainFinder.Main m : ordered) {
				labels.add(m.label());
			}
			String choice = ChoiceDialog.choose(shell, launch.dialogTitle(), labels);
			if(choice == null) {
				return;
			}
			pick = ordered.get(labels.indexOf(choice));
		}
		launchMain(pick, launch);
	}

	public void runMainClass() {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		List<MainFinder.Main> mains = allMains();
		if(mains.isEmpty()) {
			error("No class with a main method found in " + project.name);
			return;
		}
		runOneOf(mains);
	}

	void launchMain(MainFinder.Main main) {
		launchMain(main, runMain());
	}

	public void launchMain(MainFinder.Main main, MainLaunch launch) {
		if(launch.repeatable()) {
			lastLaunch = () -> launchMain(main, launch);
		}
		settings.setLastMain(main.className);
		build(() -> {
			if(hasErrors()) {
				return;
			}
			launch.launched(main);
			startProcess(l -> launch.command(l, main));
		});
	}

	public void startProcess(Function<Launcher, List<String>> command) {
		stop();
		for(Runnable listener : startListeners) {
			listener.run();
		}
		launch(command);
	}

	public void launch(Function<Launcher, List<String>> command) {
		bottom.show(consoleTab);
		Launcher[] self = new Launcher[1];
		self[0] = launcher = new Launcher(project, new OutputListener() {
			public void output(String text, boolean error) {
				display.asyncExec(() -> {
					if(!console.getControl().isDisposed()) {
						console.append(text, error);
					}
				});
			}

			public void finished(int exitCode) {
				display.asyncExec(() -> {
					if(console.getControl().isDisposed()) {
						return;
					}
					console.append("\n<exited with code " + exitCode + ">\n", false);
					updateStop();
					if(launcher != self[0]) {
						return;
					}
					closeHotSwap();
					boolean handled = false;
					for(FinishedReg reg : finishedListeners) {
						handled |= reg.listener.finished(exitCode);
					}
					if(!handled) {
						done();
					}
				});
			}
		});
		launcher.start(command.apply(launcher));
		updateStop();
		for(Runnable listener : launchListeners) {
			listener.run();
		}
	}

	public void stop() {
		stopProcess();
	}

	public void stopProcess() {
		closeHotSwap();
		if(launcher != null && launcher.isRunning()) {
			launcher.stop();
		}
		for(Runnable listener : stopListeners) {
			listener.run();
		}
	}
}
