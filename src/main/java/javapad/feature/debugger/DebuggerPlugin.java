package javapad.feature.debugger;

import java.util.List;
import javapad.plugin.CommandSpec;
import javapad.plugin.EditorMenuItem;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;
import javapad.ui.action.Automation;
import javapad.ui.editor.EditorTab;
import org.eclipse.swt.SWT;

// The debugger feature: the Debug view (stack, variables and the REPL), the
// Run > Debug commands, breakpoints and hover values in the editors, all on
// top of the launch service.
public class DebuggerPlugin extends FeaturePlugin {
	private DebugPane pane;
	private DebuggerController controller;

	public DebuggerPlugin() {
		super("debugger");
	}

	protected void startPlugin(Ide ide) {
		pane = new DebugPane(ide.bottomParent(), ide.theme());
		controller = new DebuggerController(ide, pane);
		pane.setOpener(ide::openLine);
		pane.setClasspath(() -> ide.project() == null ? "" : ide.project().classpathString());
		pane.setCompleter((file, text, offset, done) -> ide.assist().complete(file, text, offset, done));
		pane.setActions(controller::resumeDebug, controller::stepInto, controller::stepOver, controller::stepOut, controller::dropToFrame, () -> ide.launch().stop());
		track(ide.registerBottomView("debug", "Debug", pane.getControl(), false, 60, null, Icons.Icon.BUG));
		track(ide.commands().register(new CommandSpec("debug.run", "Debug").menu("Run", 80).accelerator(SWT.F9).icon(Icons.Icon.DEBUG, 70).action(controller::debugActive)));
		track(ide.commands().register(new CommandSpec("debug.toggleBreakpoint", "Toggle Breakpoint").menu("Run", 170).accelerator(SWT.MOD1 | SWT.SHIFT | 'B').action(controller::toggleBreakpoint)));
		track(ide.commands().register(new CommandSpec("debug.clearBreakpoints", "Remove All Breakpoints").menu("Run", 180).action(controller::clearBreakpoints)));
		track(ide.commands().register(new CommandSpec("debug.continue", "Continue").menu("Run", 190).accelerator(SWT.F8).action(controller::resumeDebug)));
		track(ide.commands().register(new CommandSpec("debug.stepInto", "Step Into").menu("Run", 200).accelerator(SWT.SHIFT | SWT.F5).action(controller::stepInto)));
		track(ide.commands().register(new CommandSpec("debug.stepOver", "Step Over").menu("Run", 210).accelerator(SWT.F6).action(controller::stepOver)));
		track(ide.commands().register(new CommandSpec("debug.stepOut", "Step Out").menu("Run", 220).accelerator(SWT.F7).action(controller::stepOut)));
		track(ide.commands().register(new CommandSpec("debug.dropToFrame", "Drop to Frame").menu("Run", 230).action(controller::dropToFrame)));
		track(ide.addEditorMenuItem(new EditorMenuItem("", "Debug\tF9", 224, tab -> controller.debugActive()).javaOnly()));
		track(ide.addEditorMenuItem(new EditorMenuItem("", "Toggle Breakpoint\tCtrl+Shift+B", 226, tab -> controller.toggleBreakpoint()).javaOnly()));
		track(ide.onTabOpened(tab -> {
			if(!tab.isLibrary()) {
				tab.editor.setBreakpoints(controller.breakpointSource(tab.file));
				tab.editor.addDebugHover((line, word) -> controller.debugHover(tab.file, line, word));
			}
		}));
		track(ide.launch().addFinishedListener(10, code -> {
			controller.closeDebugger();
			return false;
		}));
		track(ide.launch().addStopListener(controller::closeDebugger));
		track(ide.onProjectLoaded(p -> controller.closeDebugger()));
		track(ide.onRestyle(() -> pane.restyle(ide.theme())));
		track(ide.automation().registerAction("debug", (automation, finish) -> debug(automation, finish)));
	}

	protected void onStop() {
		if(controller != null) {
			controller.closeDebugger();
		}
		pane = null;
		controller = null;
	}

	// action=debug: an optional breakpoint first, then debug, with the hover
	// word and REPL snippets the headless properties ask for.
	private void debug(Automation automation, Runnable finish) {
		Ide ide = ide();
		EditorTab tab = ide.editors().active();
		int line = automation.intProperty(Automation.BREAKPOINT, 0);
		if(tab != null && line > 0) {
			controller.toggleBreakpoint(tab.file, line);
			tab.editor.redrawBreakpoints();
		}
		controller.debugActive();
		String word = automation.property(Automation.DEBUG_WORD, "");
		if(!word.isEmpty()) {
			int wait = automation.intProperty(Automation.WAIT, 1200);
			ide.display().timerExec(Math.max(2000, wait / 2), () -> automation.hoverWord(word));
		}
		String replCode = automation.property(Automation.REPL, "");
		if(!replCode.isEmpty()) {
			int wait = automation.intProperty(Automation.WAIT, 1200);
			ide.display().timerExec(Math.max(2500, wait / 2), () -> runRepl(replCode.split("\n---\n"), 0));
		}
		String shot = automation.property(Automation.SHOT, null);
		if(shot != null) {
			int wait = automation.intProperty(Automation.WAIT, 1200);
			ide.display().timerExec(wait, () -> {
				ide.screenshot(shot);
				ide.launch().stop();
				ide.shell().dispose();
			});
		}
	}

	// Runs REPL snippets one after the other, printing what each showed (javapad.repl, separated by --- lines).
	private void runRepl(String[] codes, int at) {
		if(at >= codes.length) {
			return;
		}
		String code = codes[at].trim();
		controller.evaluateInRepl(code, lines -> {
			System.err.println("repl " + code + ": " + lines);
			runRepl(codes, at + 1);
		});
	}
}
