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
import javapad.ui.pane.SideTabs;
import javapad.ui.terminal.ConsolePane;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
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
import javapad.run.TestFinder;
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
	private final CodeAssist assist;
	private final BottomTabs bottom;
	private final BottomTabs.Tab consoleTab;
	private final BottomTabs.Tab problemsTab;
	private final BottomTabs.Tab debugTab;
	private final SideTabs.Tab junitTab;
	private final DebugPane debugPane;
	// repeats the last main class or test run; null until something has been launched
	private Runnable lastLaunch;
	// the tests of the last test run that was not a re-run of failures, for "Re-run All"
	private List<String> allSpecs;
	private boolean rerunningFailed;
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
	// the breakpoints of every file, shared with the editors
	private final Breakpoints breakpoints = new Breakpoints();
	// the debug session of the running program, null when it was not started for debugging
	private Debugger debugger;
	// the editor showing the line the program is stopped at
	private EditorTab stoppedTab;
	// bumped on every new or closed session, so callbacks of an old one change nothing
	private int debugGeneration;

	public RunController(Display display, Shell shell, EditorTabs editors, ConsolePane console, ProblemsPane problemsPane, JUnitPane junitPane, CodeAssist assist,
		BottomTabs bottom, BottomTabs.Tab consoleTab, BottomTabs.Tab problemsTab, BottomTabs.Tab debugTab, SideTabs.Tab junitTab, DebugPane debugPane,
		Supplier<File> currentFile, Runnable beforeBuild, Consumer<String> errorSink) {
		this.display = display;
		this.shell = shell;
		this.editors = editors;
		this.console = console;
		this.problemsPane = problemsPane;
		this.junitPane = junitPane;
		this.assist = assist;
		this.bottom = bottom;
		this.consoleTab = consoleTab;
		this.problemsTab = problemsTab;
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
		rerunningFailed = true;
		try {
			runSpecs(failed);
		} finally {
			rerunningFailed = false;
		}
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
			return;
		}
		if(!editors.saveAll()) {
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
		runMains(f, false);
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
		runMains(f, true);
	}

	void runMains(File f, boolean debug) {
		List<MainFinder.Main> mains = mainsFor(f);
		if(mains.isEmpty()) {
			error("No class with a main method found in " + project.name);
			return;
		}
		runOneOf(mains, debug);
	}

	// the mains of the file, or else every main of the project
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
		runOneOf(mains, false);
	}

	void runOneOf(List<MainFinder.Main> mains, boolean debug) {
		MainFinder.Main pick = mains.get(0);
		if(mains.size() > 1) {
			List<MainFinder.Main> ordered = new ArrayList<MainFinder.Main>(mains);
			String last = settings.getLastMain();
			ordered.sort((a, b) -> Boolean.compare(!b.className.equals(last), !a.className.equals(last)));
			List<String> labels = new ArrayList<String>();
			for(MainFinder.Main m : ordered) {
				labels.add(m.label());
			}
			String choice = ChoiceDialog.choose(shell, "Run which main class?", labels);
			if(choice == null) {
				return;
			}
			pick = ordered.get(labels.indexOf(choice));
		}
		launchMain(pick, debug);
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
		launchMain(main, false);
	}

	void launchMain(MainFinder.Main main, boolean debug) {
		String cls = main.className;
		lastLaunch = () -> launchMain(main, debug);
		settings.setLastMain(cls);
		build(() -> {
			if(hasErrors()) {
				return;
			}
			startProcess(l -> {
				List<String> command = l.mainCommand(cls, settings.getVmArgs(cls), settings.getArgs(cls));
				return debug ? withDebugger(command) : withHotSwap(command);
			});
		});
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
					if(!pending.isEmpty()) {
						launch(pending.remove(0));
						return;
					}
					finishTestRun();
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
			console.append("No JUnit test classes found in " + project.name + "\n", true);
			error("No JUnit test classes found in " + project.name);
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
		if(project == null) {
			error("Open a project first.");
			return;
		}
		if(specs.isEmpty()) {
			console.append("No tests to run\n", true);
			return;
		}
		lastLaunch = () -> runSpecs(specs);
		if(!rerunningFailed) {
			allSpecs = specs;
		}
		build(() -> {
			if(hasErrors()) {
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
			stop();
			pending.clear();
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
		pending.clear();
		closeHotSwap();
		if(launcher != null && launcher.isRunning()) {
			launcher.stop();
		}
		closeDebugger();
	}
}
