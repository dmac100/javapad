package javapad.feature.debugger;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javapad.model.EclipseProject;
import javapad.plugin.Ide;
import javapad.run.HotSwap;
import javapad.run.Launcher;
import javapad.run.MainFinder;
import javapad.run.TestFinder;
import javapad.ui.FileUtil;
import javapad.ui.action.LaunchService;
import javapad.ui.editor.CodeEditor;
import javapad.ui.editor.EditorTab;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

// The debugger feature's controller: owns the debug session, its breakpoints
// and the editor's debugger hooks (gutter dots, execution line, hover values),
// and launches programs through the launch service with the debug agent added.
public class DebuggerController {
	private final Display display;
	private final Shell shell;
	private final Ide ide;
	private final LaunchService launch;
	private final DebugPane debugPane;
	// the breakpoints of every file, shared with the editors
	private final Breakpoints breakpoints = new Breakpoints();
	// the debug session of the running program, null when it was not started for debugging
	private Debugger debugger;
	// the editor showing the line the program is stopped at
	private EditorTab stoppedTab;
	// bumped on every new or closed session, so callbacks of an old one change nothing
	private int debugGeneration;
	// bumped on every breakpoint change, so only the last of a burst of edits reinstalls them
	private int breakpointRefresh;

	public DebuggerController(Ide ide, DebugPane debugPane) {
		this.ide = ide;
		this.launch = ide.launch();
		this.display = ide.display();
		this.shell = ide.shell();
		this.debugPane = debugPane;
	}

	// Debug: runs the main classes of the active file (or of the project) under the debugger.
	public void debugActive() {
		debugFrom(ide.currentFile());
	}

	void debugFrom(File f) {
		if(launch.project() == null) {
			ide.error("Open a project first.");
			return;
		}
		launch.beforeBuild().run();
		if(f != null && f.isFile() && TestFinder.isTestClass(FileUtil.contentOf(f))) {
			ide.error("Debug runs main classes; use Run Tests for " + f.getName());
			return;
		}
		launch.runMains(f, mainLaunch());
	}

	LaunchService.MainLaunch mainLaunch() {
		return new LaunchService.MainLaunch() {
			public String dialogTitle() {
				return "Run which main class?";
			}

			public List<String> command(Launcher l, MainFinder.Main main) {
				String cls = main.className;
				List<String> command = l.mainCommand(cls, launch.settings().getVmArgs(cls), launch.settings().getArgs(cls));
				return withDebugger(command);
			}
		};
	}

	// Adds the debug agent to a main program's command and starts attaching to it.
	List<String> withDebugger(List<String> command) {
		launch.closeHotSwap();
		closeDebugger();
		if(HotSwap.hasAgent(command)) {
			ide.console().append("Not debugging: the VM arguments already start a debugger\n", true);
			return command;
		}
		int generation = ++debugGeneration;
		Debugger d = new Debugger(breakpoints, new Debugger.SourceLocator() {
			public File fileFor(String className, String sourceName) {
				EclipseProject project = launch.project();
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
		EclipseProject project = launch.project();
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
					if(generation == debugGeneration && !ide.console().getControl().isDisposed()) {
						ide.console().append(text, error);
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
		ide.showBottomView("debug");
		Debugger.Frame top = state.frames.isEmpty() ? null : state.frames.get(0);
		String sourceText = "";
		if(top != null) {
			ide.console().append("Stopped at " + top.className + "." + top.method + " (" + top.sourceName + ":" + top.line + ")\n", false);
			if(top.file != null) {
				EditorTab tab = ide.editors().open(top.file);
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

	public void closeDebugger() {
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

	public void toggleBreakpoint(File file, int line) {
		boolean on = breakpoints.toggle(file, line);
		if(debugger != null) {
			debugger.breakpointsChanged();
		}
		EclipseProject project = launch.project();
		String where = project == null ? file.getName() : project.relative(file);
		ide.console().append((on ? "Breakpoint set at " : "Breakpoint removed from ") + where + ":" + line + "\n", false);
	}

	// Ctrl+Shift+B: toggles the breakpoint at the caret.
	public void toggleBreakpoint() {
		EditorTab tab = ide.editors().active();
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
		for(EditorTab tab : ide.editors().tabs()) {
			tab.editor.redrawBreakpoints();
		}
		if(debugger != null) {
			debugger.breakpointsChanged();
		}
		ide.console().append("All breakpoints removed\n", false);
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
}
