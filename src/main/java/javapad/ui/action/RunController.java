package javapad.ui.action;

import javapad.ui.FileUtil;
import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.CodeEditor;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.EditorTabs;
import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.DebugPane;
import javapad.ui.pane.JUnitPane;
import javapad.ui.pane.ProblemsPane;
import javapad.ui.pane.ProfilePane;
import javapad.ui.pane.SideTabs;
import javapad.ui.terminal.ConsolePane;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javapad.build.ProjectCompiler;
import javapad.model.EclipseProject;
import javapad.model.Problem;
import javapad.run.Breakpoints;
import javapad.run.Debugger;
import javapad.run.HotSwap;
import javapad.run.JUnitReport;
import javapad.run.LaunchSettings;
import javapad.run.Launcher;
import javapad.run.LiveTail;
import javapad.run.MainFinder;
import javapad.run.OutputListener;
import javapad.run.Profile;
import javapad.run.TestFinder;
import javapad.run.TestFixer;
import javapad.run.TestResult;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.ToolItem;

// Builds the project and runs its programs and tests, feeding output to the console, problems and JUnit panes.
public class RunController {
	private final Display display;
	private final Shell shell;
	private final EditorTabs editors;
	private final ConsolePane console;
	private final ProblemsPane problemsPane;
	private final JUnitPane junitPane;
	private final ProfilePane profilePane;
	private final DebugPane debugPane;
	private final CodeAssist assist;
	private final BottomTabs bottom;
	private final BottomTabs.Tab consoleTab;
	private final BottomTabs.Tab problemsTab;
	private final BottomTabs.Tab profileTab;
	private final BottomTabs.Tab debugTab;
	private final SideTabs.Tab junitTab;
	// Array failures report one differing element per round, so allow enough rounds for a whole array.
	static final int MAX_FIX_ROUNDS = 100;
	// repeats the last main class or test run; null until something has been launched
	private Runnable lastLaunch;
	// the tests of the last test run that was not a re-run of failures, for "Re-run All"
	private List<String> allSpecs;
	// true while a failing test run is updating expected values and re-running the failures
	private boolean fixingTests;
	private int fixRound;
	// the failures of the last round, and every set of failures seen, so a repeated round means no progress
	private String fixSignatures;
	private final Set<String> fixSeen = new HashSet<String>();
	private final Supplier<File> currentFile;
	private final Runnable beforeBuild;
	private final Consumer<String> errorSink;
	private final Set<File> parsedReports = new HashSet<File>();
	private final List<TestResult> allResults = new ArrayList<TestResult>();
	private final ConcurrentLinkedQueue<String[]> liveEvents = new ConcurrentLinkedQueue<String[]>();
	private final List<Function<Launcher, List<String>>> pending = new ArrayList<Function<Launcher, List<String>>>();
	private EclipseProject project;
	private LaunchSettings settings;
	private File testRunDir;
	private LiveTail liveTail;
	private Launcher launcher;
	private ToolItem stopItem;
	private boolean busy;
	private Runnable idleHook;
	// connected to the running main program while hot swap is on; null otherwise
	private HotSwap hotSwap;
	private boolean hotSwapOn = HotSwap.enabled();
	// the recording of the running profiled program; null when it is not a profile run
	private File profileRecording;
	// the breakpoints of every file, shared with the editors
	private final Breakpoints breakpoints = new Breakpoints();
	// the debug session of the running program, null when it was not started for debugging
	private Debugger debugger;
	// the editor showing the line the program is stopped at
	private EditorTab stoppedTab;
	// bumped on every new or closed session, so callbacks of an old one change nothing
	private int debugGeneration;

	public RunController(Display display, Shell shell, EditorTabs editors, ConsolePane console, ProblemsPane problemsPane, JUnitPane junitPane, ProfilePane profilePane, DebugPane debugPane, CodeAssist assist,
		BottomTabs bottom, BottomTabs.Tab consoleTab, BottomTabs.Tab problemsTab, BottomTabs.Tab profileTab, BottomTabs.Tab debugTab, SideTabs.Tab junitTab, Supplier<File> currentFile, Runnable beforeBuild, Consumer<String> errorSink) {
		this.display = display;
		this.shell = shell;
		this.editors = editors;
		this.console = console;
		this.problemsPane = problemsPane;
		this.junitPane = junitPane;
		this.profilePane = profilePane;
		this.assist = assist;
		this.bottom = bottom;
		this.consoleTab = consoleTab;
		this.problemsTab = problemsTab;
		this.profileTab = profileTab;
		this.debugTab = debugTab;
		this.junitTab = junitTab;
		this.debugPane = debugPane;
		this.currentFile = currentFile;
		this.beforeBuild = beforeBuild;
		this.errorSink = errorSink;
	}

	public void setProject(EclipseProject project, LaunchSettings settings) {
		this.project = project;
		this.settings = settings;
		lastLaunch = null;
		fixingTests = false;
		fixRound = 0;
		fixSignatures = null;
		fixSeen.clear();
		closeDebugger();
	}

	void setStopItem(ToolItem item) {
		stopItem = item;
		updateStop();
	}

	// the callback that runs once the build and any process have finished (used by the headless automation)
	void setIdleHook(Runnable hook) {
		idleHook = hook;
	}

	boolean hotSwapOn() {
		return hotSwapOn;
	}

	// Turns hot swapping on or off for the programs started from now on, and remembers the choice.
	void setHotSwap(boolean on) {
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
	public boolean testsRunning() {
		return testRunDir != null && launcher != null && launcher.isRunning();
	}

	public boolean hasTestRun() {
		return allSpecs != null;
	}

	public void rerunAll() {
		if(allSpecs != null) {
			runSpecs(allSpecs);
		}
	}

	// runs again the tests that failed in the last run
	public void rerunFailed() {
		List<String> failed = junitPane.failedSpecs();
		if(failed.isEmpty()) {
			return;
		}
		runSpecs(failed, true);
	}

	public boolean fixingTests() {
		return fixingTests;
	}

	// Runs the tests, replaces the expected values of failed equality assertions with the values that were actual,
	// then runs only the failures again. It stops when they pass, when nothing more can be fixed, or when an identical
	// set of failures comes back.
	public boolean fixTests() {
		if(project == null) {
			error("Open a project first.");
			return false;
		}
		if(fixingTests) {
			console.append("Already fixing tests\n", false);
			return false;
		}
		if(busy || testsRunning()) {
			console.append("Wait for the current build or test run to finish.\n", true);
			return false;
		}
		fixingTests = true;
		fixRound = 0;
		fixSignatures = null;
		fixSeen.clear();
		console.append("Fixing tests: running them to find assertion failures...\n", false);
		runTests();
		return true;
	}

	void updateStop() {
		junitPane.updateToolbar();
		if(stopItem != null && !stopItem.isDisposed()) {
			stopItem.setEnabled(launcher != null && launcher.isRunning());
		}
	}

	public void runActive() {
		runFrom(currentFile.get());
	}

	// Repeats the last main class or test run; the first time, it runs what the active file suggests.
	void runLast() {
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

	// adds the debugging agent to a main program's command and starts attaching to it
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

	void closeHotSwap() {
		if(hotSwap != null) {
			hotSwap.close();
			hotSwap = null;
		}
	}

	// ---- debugging ----

	// Adds the debug agent to a main program's command and starts the debugger on it.
	List<String> withDebugger(List<String> command) {
		closeHotSwap();
		closeDebugger();
		if(HotSwap.hasAgent(command)) {
			console.append("Not debugging: the VM arguments already start a debugger\n", true);
			return command;
		}
		int generation = ++debugGeneration;
		Debugger d = new Debugger(breakpoints, new Debugger.SourceLocator() {
			public File fileFor(String className, String sourceName) {
				if(project == null) {
					return null;
				}
				File found = project.sourceFor(className);
				if(found == null && sourceName != null && !sourceName.isEmpty()) {
					int inner = className.indexOf('$');
					found = project.findSource(inner < 0 ? className : className.substring(0, inner), sourceName);
				}
				return found;
			}

			public String classNameFor(File file) {
				return classNameOf(file);
			}
		}, debugListener(generation));
		debugger = d;
		debugPane.started(d);
		debugPane.running();
		List<String> result = new ArrayList<String>(command);
		result.add(1, d.agentArgument());
		d.attach();
		return result;
	}

	// The class a source file declares; also when the project folder or the file was reached through a link, which
	// makes the editor's canonical path differ from the source folder's.
	String classNameOf(File file) {
		if(project == null) {
			return null;
		}
		String name = project.classNameOf(file);
		if(name != null) {
			return name;
		}
		try {
			String path = file.getCanonicalFile().getPath();
			for(File src : project.sourceFolders) {
				String base = src.getCanonicalFile().getPath() + File.separator;
				if(path.startsWith(base) && path.endsWith(".java")) {
					return path.substring(base.length(), path.length() - 5).replace(File.separatorChar, '.');
				}
			}
		} catch(IOException e) {
			// an unreadable path declares nothing
		}
		return null;
	}

	Debugger.Listener debugListener(int generation) {
		return new Debugger.Listener() {
			public void output(String text, boolean error) {
				display.asyncExec(() -> {
					if(generation == debugGeneration && !console.getControl().isDisposed()) {
						console.append(text, error);
					}
				});
			}

			public void stopped(Debugger.State state) {
				display.asyncExec(() -> {
					if(generation == debugGeneration) {
						showStopped(state);
					}
				});
			}

			public void resumed() {
				display.asyncExec(() -> {
					if(generation == debugGeneration) {
						debugPane.running();
						clearExecutionLine();
					}
				});
			}

			public void finished() {
				display.asyncExec(() -> {
					if(generation == debugGeneration) {
						debugFinished();
					}
				});
			}
		};
	}

	// Shows the stopped program: the Debug tab with the stack, variables and REPL, and the line it is at in its editor.
	void showStopped(Debugger.State state) {
		if(shell.isDisposed() || debugger == null) {
			return;
		}
		bottom.show(debugTab);
		Debugger.Frame top = state.frames.isEmpty() ? null : state.frames.get(0);
		String sourceText = "";
		if(top != null) {
			console.append("Stopped at " + top.className + "." + top.method + " (" + top.sourceName + ":" + top.line + ")\n", false);
			if(top.file != null) {
				EditorTab tab = editors.open(top.file);
				if(tab != null) {
					clearExecutionLine();
					stoppedTab = tab;
					tab.editor.goTo(top.line, 1);
					tab.editor.setExecutionLine(top.line);
					sourceText = tab.editor.getContent();
				}
			}
		}
		debugPane.stopped(state, debugger, sourceText);
	}

	void clearExecutionLine() {
		if(stoppedTab != null) {
			// the tab may have been closed since the stop
			if(!stoppedTab.editor.getControl().isDisposed()) {
				stoppedTab.editor.setExecutionLine(0);
			}
			stoppedTab = null;
		}
	}

	// The program ended or the session was closed: forget the debugger and clear its views.
	void debugFinished() {
		debugGeneration++;
		debugger = null;
		debugPane.clear();
		clearExecutionLine();
	}

	void closeDebugger() {
		debugGeneration++;
		if(debugger != null) {
			debugger.close();
			debugger = null;
		}
		clearExecutionLine();
		if(debugPane != null && !debugPane.getControl().isDisposed()) {
			debugPane.clear();
		}
	}

	public void resumeDebug() {
		if(debugger != null) {
			debugger.resume();
		}
	}

	public void stepInto() {
		if(debugger != null) {
			debugger.step(Debugger.STEP_INTO);
		}
	}

	public void stepOver() {
		if(debugger != null) {
			debugger.step(Debugger.STEP_OVER);
		}
	}

	public void stepOut() {
		if(debugger != null) {
			debugger.step(Debugger.STEP_OUT);
		}
	}

	// Goes back to a caller frame selected in the Debug tab, or to the immediate caller of the top frame.
	public void dropToFrame() {
		if(debugger == null) {
			return;
		}
		int index = debugPane.selectedFrame() > 0 ? debugPane.selectedFrame() : 1;
		Debugger.State state = debugger.dropToFrame(index);
		if(state != null) {
			showStopped(state);
		}
	}

	// bumped on every breakpoint change, so only the last of a burst of edits reinstalls them
	private int breakpointRefresh;

	// The breakpoints of one file, for its editor.
	public CodeEditor.BreakpointSource breakpointSource(File file) {
		return new CodeEditor.BreakpointSource() {
			public boolean isBreakpoint(int line) {
				return breakpoints.contains(file, line);
			}

			public void toggle(int line) {
				toggleBreakpoint(file, line);
			}

			public void linesChanged(int firstLine, int removed, int added, boolean atLineStart) {
				breakpoints.shift(file, firstLine, removed, added, atLineStart);
				breakpointsMoved();
			}
		};
	}

	// Breakpoints moved with edited lines: after a pause in typing, the running debugger gets the new places.
	void breakpointsMoved() {
		if(debugger == null) {
			return;
		}
		int mine = ++breakpointRefresh;
		display.timerExec(400, () -> {
			if(mine == breakpointRefresh && debugger != null) {
				debugger.breakpointsChanged();
			}
		});
	}

	void toggleBreakpoint(File file, int line) {
		boolean on = breakpoints.toggle(file, line);
		if(debugger != null) {
			debugger.breakpointsChanged();
		}
		String where = project == null ? file.getName() : project.relative(file);
		console.append((on ? "Breakpoint set at " : "Breakpoint removed from ") + where + ":" + line + "\n", false);
	}

	// Ctrl+Shift+B: toggles the breakpoint at the caret.
	public void toggleBreakpoint() {
		EditorTab tab = editors.active();
		if(tab == null || tab.isLibrary()) {
			return;
		}
		StyledText text = tab.editor.getControl();
		int line = text.getLineAtOffset(text.getCaretOffset()) + 1;
		toggleBreakpoint(tab.file, line);
		tab.editor.redrawBreakpoints();
	}

	// Run > Remove All Breakpoints: forgets every breakpoint and takes them out of the running program.
	public void clearBreakpoints() {
		breakpoints.clear();
		for(EditorTab tab : editors.tabs()) {
			tab.editor.redrawBreakpoints();
		}
		if(debugger != null) {
			debugger.breakpointsChanged();
		}
		console.append("All breakpoints removed\n", false);
	}

	// The value of a variable under the mouse, while the debugger is stopped.
	public String debugHover(File file, int line, String word) {
		Debugger d = debugger;
		return d == null ? null : d.hoverValue(file, line, word);
	}

	// Runs a snippet in the Debug tab's REPL (used by the headless automation) and returns what it showed.
	public void evaluateInRepl(String source, Consumer<List<String>> done) {
		debugPane.evaluateInRepl(source, done);
	}

	void done() {
		if(idleHook != null && !busy && (launcher == null || !launcher.isRunning())) {
			Runnable r = idleHook;
			idleHook = null;
			r.run();
		}
		// Nothing is building or running: a fix session that ended here must not rewrite a later manual run.
		// testRunDir stays set until the process's finished callback has had its chance to apply fixes.
		if(testRunDir == null && !busy && pending.isEmpty() && (launcher == null || !launcher.isRunning())) {
			fixingTests = false;
		}
	}

	boolean hasErrors() {
		return problemsPane.errorCount() > 0;
	}

	public void runFrom(File f) {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		beforeBuild.run();
		if(f != null && f.isFile() && TestFinder.isTestClass(FileUtil.contentOf(f))) {
			runTestsIn(f);
			return;
		}
		runMains(f, false, false);
	}

	// Profiles the main class of the active file, or else the project's.
	public void profileActive() {
		profileFrom(currentFile.get());
	}

	// Profiles a main class, recording its method timings to show in the Profile tab.
	public void profileFrom(File f) {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		beforeBuild.run();
		runMains(f, true, false);
	}

	// Debug: runs the main classes of the active file (or of the project) under the debugger.
	public void debugActive() {
		debugFrom(currentFile.get());
	}

	void debugFrom(File f) {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		beforeBuild.run();
		if(f != null && f.isFile() && TestFinder.isTestClass(FileUtil.contentOf(f))) {
			error("Debug runs main classes; use Run Tests for " + f.getName());
			return;
		}
		runMains(f, false, true);
	}

	void runMains(File f, boolean profile, boolean debug) {
		List<MainFinder.Main> mains = mainsFor(f);
		if(mains.isEmpty()) {
			error("No class with a main method found in " + project.name);
			return;
		}
		runOneOf(mains, profile, debug);
	}

	public void profileMainClass() {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		List<MainFinder.Main> mains = allMains();
		if(mains.isEmpty()) {
			error("No class with a main method found in " + project.name);
			return;
		}
		runOneOf(mains, true, false);
	}

	// The mains the file has, or else the project's.
	List<MainFinder.Main> mainsFor(File f) {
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

	EditorTab tabFor(File f) {
		for(EditorTab tab : editors.tabs()) {
			if(tab.file.equals(f)) {
				return tab;
			}
		}
		return null;
	}

	// Every main in the project, using the text of files that have unsaved changes.
	List<MainFinder.Main> allMains() {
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
		runOneOf(mains, false, false);
	}

	void runOneOf(List<MainFinder.Main> mains, boolean profile, boolean debug) {
		MainFinder.Main pick = mains.get(0);
		if(mains.size() > 1) {
			List<MainFinder.Main> ordered = new ArrayList<MainFinder.Main>(mains);
			String last = settings.getLastMain();
			ordered.sort((a, b) -> Boolean.compare(!b.className.equals(last), !a.className.equals(last)));
			List<String> labels = new ArrayList<String>();
			for(MainFinder.Main m : ordered) {
				labels.add(m.label());
			}
			String choice = ChoiceDialog.choose(shell, profile ? "Profile which main class?" : "Run which main class?", labels);
			if(choice == null) {
				return;
			}
			pick = ordered.get(labels.indexOf(choice));
		}
		launchMain(pick, profile, debug);
	}

	void runMainClass() {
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
		launchMain(main, false, false);
	}

	void launchMain(MainFinder.Main main, boolean profile, boolean debug) {
		String cls = main.className;
		if(!profile) {
			lastLaunch = () -> launchMain(main, false, debug);
		}
		settings.setLastMain(cls);
		File recording = profile ? newProfileFile() : null;
		build(() -> {
			if(hasErrors()) {
				return;
			}
			if(profile) {
				console.append("Profiling " + cls + ": the profile opens when the program exits.\n", false);
				profileRecording = recording;
				startProcess(l -> l.profileCommand(cls, settings.getVmArgs(cls), settings.getArgs(cls), recording));
			} else {
				startProcess(l -> {
					List<String> command = l.mainCommand(cls, settings.getVmArgs(cls), settings.getArgs(cls));
					return debug ? withDebugger(command) : withHotSwap(command);
				});
			}
		});
	}

	// A recording path without commas, which the JFR launch option cannot take.
	File newProfileFile() {
		try {
			File dir = Files.createTempDirectory("javapad-profile").toFile();
			return new File(dir, "profile.jfr");
		} catch(IOException e) {
			File dir = new File(project.root, ".javapad/profile");
			dir.mkdirs();
			return new File(dir, "profile.jfr");
		}
	}

	// Reads the recording off the UI thread and shows its method timings.
	void showProfile(File recording) {
		if(!recording.isFile()) {
			console.append("No profile was written: the program may have been stopped.\n", true);
			return;
		}
		console.append("Reading the profile...\n", false);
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
					console.append("Cannot read the profile: " + error + "\n", true);
					return;
				}
				profilePane.setProfile(result);
				bottom.show(profileTab);
			});
		}, "profile");
		t.setDaemon(true);
		t.start();
	}

	void startProcess(Function<Launcher, List<String>> command) {
		stop();
		testRunDir = null;
		launch(command);
	}

	void launch(Function<Launcher, List<String>> command) {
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
					closeDebugger();
					collectReports();
					File recording = profileRecording;
					profileRecording = null;
					if(recording != null) {
						showProfile(recording);
					}
					if(!pending.isEmpty()) {
						launch(pending.remove(0));
						return;
					}
					boolean again = fixingTests && fixAndRerun();
					List<String> failed = again ? junitPane.failedSpecs() : null;
					finishTestRun();
					if(again && failed != null && !failed.isEmpty()) {
						runSpecs(failed, true);
						return;
					}
					done();
				});
			}
		});
		launcher.start(command.apply(launcher));
		updateStop();
	}

	File newRunDir() {
		stopLive();
		try {
			testRunDir = Files.createTempDirectory("javapad-tests").toFile();
		} catch(Exception e) {
			testRunDir = new File(project.root, ".javapad/tests");
			testRunDir.mkdirs();
		}
		parsedReports.clear();
		// Each run replaces the previous results; re-running failures must not accumulate stale ones.
		allResults.clear();
		junitPane.beginLive();
		junitTab.setText("JUnit");
		liveEvents.clear();
		liveTail = new LiveTail(Launcher.liveLog(testRunDir), fields -> {
			liveEvents.add(fields);
			display.asyncExec(() -> drainLive());
		});
		liveTail.start();
		return testRunDir;
	}

	void drainLive() {
		String[] fields = liveEvents.poll();
		while(fields != null) {
			if(!junitPane.getControl().isDisposed()) {
				if(!junitTab.selected() && junitPane.total() == 0) {
					junitTab.select();
				}
				junitPane.liveEvent(fields);
			}
			fields = liveEvents.poll();
		}
	}

	void stopLive() {
		if(liveTail != null) {
			liveTail.stop();
			liveTail = null;
		}
		drainLive();
	}

	void collectReports() {
		if(testRunDir == null) {
			return;
		}
		if(liveTail != null) {
			liveTail.flush();
		}
		drainLive();
		List<File> found = new ArrayList<File>();
		findXml(testRunDir, found);
		for(File xml : found) {
			if(parsedReports.add(xml)) {
				try {
					allResults.addAll(JUnitReport.parse(xml));
				} catch(Exception e) {
					e.printStackTrace();
					console.append("Cannot read test report " + xml.getName() + ": " + e + "\n", true);
				}
			}
		}
		if(!allResults.isEmpty() && pending.isEmpty()) {
			junitPane.setResults(new ArrayList<TestResult>(allResults));
		}
	}

	void findXml(File dir, List<File> out) {
		File[] children = dir.listFiles();
		if(children == null) {
			return;
		}
		Arrays.sort(children);
		for(File f : children) {
			if(f.isDirectory()) {
				findXml(f, out);
			} else if(f.getName().endsWith(".xml")) {
				out.add(f);
			}
		}
	}

	// One fix round: when there are still failures and the last round made progress, update their expected values.
	// Returns true when the failed tests should be run again.
	boolean fixAndRerun() {
		int failed = junitPane.failures();
		String signatures = failureSignatures();
		FixOutcome outcome = fixOutcome(failed, fixRound, signatures, fixSignatures, fixSeen);
		if(outcome == FixOutcome.PASSED) {
			console.append("Fixing tests: all tests pass.\n", false);
			fixingTests = false;
			return false;
		}
		if(outcome == FixOutcome.ROUND_LIMIT) {
			console.append("Fixing tests stopped after " + fixRound + " rounds; " + failed + " test(s) still fail.\n", true);
			fixingTests = false;
			return false;
		}
		if(outcome == FixOutcome.REPEATED) {
			console.append("Fixing tests stopped: no progress (" + failed + " test(s) still fail).\n", true);
			fixingTests = false;
			return false;
		}
		int fixed = applyFixes();
		if(fixed == 0) {
			console.append("Fixing tests stopped: no assertion expected values could be updated (" + failed + " test(s) still fail).\n", true);
			fixingTests = false;
			return false;
		}
		fixRound++;
		fixSignatures = signatures;
		fixSeen.add(signatures);
		console.append("Fixing tests: updated " + fixed + " expected value(s); re-running " + failed + " failed test(s)...\n", false);
		return true;
	}

	enum FixOutcome {
		CONTINUE, PASSED, ROUND_LIMIT, REPEATED
	}

	// Decides whether a round can make progress before any source is touched.
	static FixOutcome fixOutcome(int failed, int round, String signatures, String previous, Set<String> seen) {
		if(failed == 0) {
			return FixOutcome.PASSED;
		}
		if(round >= MAX_FIX_ROUNDS) {
			return FixOutcome.ROUND_LIMIT;
		}
		if(signatures.equals(previous) || seen.contains(signatures)) {
			return FixOutcome.REPEATED;
		}
		return FixOutcome.CONTINUE;
	}

	// A stable description of the current failures; when it repeats after a fix round, that round made no progress.
	String failureSignatures() {
		return failureSignatures(allResults);
	}

	static String failureSignatures(List<TestResult> results) {
		List<String> keys = new ArrayList<String>();
		for(TestResult result : results) {
			if(result.bad()) {
				keys.add(result.className + "#" + result.name + "\n" + result.status + "\n" + result.message);
			}
		}
		Collections.sort(keys);
		return String.join("\n--\n", keys);
	}

	// Replaces the expected values of the failed assertions in their source files, saving open editors.
	int applyFixes() {
		Map<File, List<TestResult>> byFile = new LinkedHashMap<File, List<TestResult>>();
		for(TestResult result : allResults) {
			if(result.status != TestResult.FAILED) {
				continue;
			}
			File file = project.sourceFor(result.className);
			if(file != null) {
				byFile.computeIfAbsent(file, f -> new ArrayList<TestResult>()).add(result);
			}
		}
		int total = 0;
		for(Map.Entry<File, List<TestResult>> entry : byFile.entrySet()) {
			File file = entry.getKey();
			EditorTab tab = tabFor(file);
			try {
				String source = tab != null ? tab.editor.getContent() : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
				TestFixer.Result fixed = TestFixer.fix(source, entry.getValue());
				if(!fixed.changed()) {
					continue;
				}
				if(tab != null) {
					tab.editor.replaceContentMinimal(fixed.content);
					tab.save();
				} else {
					Files.write(file.toPath(), fixed.content.getBytes(StandardCharsets.UTF_8));
				}
				total += fixed.count;
				console.append("Updated " + fixed.count + " expected value(s) in " + project.relative(file) + "\n", false);
			} catch(IOException | RuntimeException e) {
				console.append("Cannot update " + project.relative(file) + ": " + e + "\n", true);
			}
		}
		return total;
	}

	void finishTestRun() {
		if(testRunDir == null) {
			return;
		}
		stopLive();
		int failed = junitPane.failures();
		int total = junitPane.total();
		junitTab.setText(total == 0 ? "JUnit" : failed == 0 ? "JUnit (" + total + " passed)" : "JUnit (" + failed + " of " + total + " failed)");
		junitTab.select();
		FileUtil.deleteRecursive(testRunDir);
		testRunDir = null;
		junitPane.updateToolbar();
	}

	void runTests() {
		runTestsIn(currentFile.get());
	}

	void runTestsIn(File target) {
		runTestsIn(Collections.singletonList(target));
	}

	// The tests in all the files and folders; with nothing found in them, every test in the project.
	void runTestsIn(List<File> targets) {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		List<File> files = new ArrayList<File>();
		for(File target : targets) {
			for(File f : TestFinder.find(target, project.sourceFolders)) {
				if(!files.contains(f)) {
					files.add(f);
				}
			}
		}
		if(files.isEmpty()) {
			files = TestFinder.findAll(project.sourceFolders);
		}
		if(files.isEmpty()) {
			fixingTests = false;
			console.append("No JUnit test classes found in " + project.name + "\n", true);
			error("No JUnit test classes found in " + project.name);
			done();
			return;
		}
		List<String> specs = new ArrayList<String>();
		for(File f : files) {
			String cls = project.classNameOf(f);
			if(cls != null) {
				specs.add(cls);
			}
		}
		runSpecs(specs);
	}

	public void runTestAtCursor() {
		EditorTab tab = editors.active();
		String cls = tab == null || project == null ? null : project.classNameOf(tab.file);
		if(cls == null || !TestFinder.isTestClass(tab.editor.getContent())) {
			error("Put the cursor in a JUnit test method.");
			return;
		}
		String method = TestFinder.methodAt(tab.editor.getContent(), tab.editor.getControl().getCaretOffset());
		runSpecs(Arrays.asList(method == null ? cls : cls + "#" + method));
	}

	// specs: class names, or class#method for a single test
	public void runSpecs(List<String> specs) {
		runSpecs(specs, false);
	}

	// keepAllSpecs leaves "Re-run All" on the full suite when only the failures are being run.
	void runSpecs(List<String> specs, boolean keepAllSpecs) {
		if(project == null) {
			error("Open a project first.");
			done();
			return;
		}
		if(specs.isEmpty()) {
			fixingTests = false;
			console.append("No tests to run\n", true);
			done();
			return;
		}
		lastLaunch = () -> runSpecs(specs, keepAllSpecs);
		if(!keepAllSpecs) {
			allSpecs = specs;
		}
		build(() -> {
			if(hasErrors()) {
				fixingTests = false;
				return;
			}
			List<String> four = new ArrayList<String>();
			List<String> five = new ArrayList<String>();
			for(String spec : specs) {
				int hash = spec.indexOf('#');
				File f = project.sourceFor(hash < 0 ? spec : spec.substring(0, hash));
				if(f != null && TestFinder.isJupiter(FileUtil.contentOf(f))) {
					five.add(spec);
				} else {
					four.add(spec);
				}
			}
			stopProcess();
			File runDir = newRunDir();
			if(!five.isEmpty()) {
				pending.add(l -> l.junitCommand(five, true, runDir));
			}
			if(!four.isEmpty()) {
				launch(l -> l.junitCommand(four, false, runDir));
			} else if(!pending.isEmpty()) {
				launch(pending.remove(0));
			}
		});
	}

	public void stop() {
		fixingTests = false;
		stopProcess();
	}

	void stopProcess() {
		pending.clear();
		closeHotSwap();
		if(launcher != null && launcher.isRunning()) {
			launcher.stop();
		}
		closeDebugger();
	}
}
