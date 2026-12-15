package javapad.ui.action;

import javapad.plugin.Ide;
import javapad.ui.dialog.CommandDialog;
import javapad.ui.dialog.QuickOutlineDialog;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.Location;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import javapad.lang.Outline;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;

// Scripted start-up for headless runs and screenshots, driven by -Djavapad.* system properties.
public class Automation {
	static final String OPEN = "javapad.open";
	static final String FILE = "javapad.file";
	static final String LINE = "javapad.line";
	static final String SELECT = "javapad.select";
	static final String ACTION = "javapad.action";
	public static final String SHOT = "javapad.shot";
	public static final String WAIT = "javapad.wait";
	static final String TREE = "javapad.tree";
	static final String TAB = "javapad.tab";
	static final String EARLY = "javapad.early";
	static final String COMMAND_TEXT = "javapad.commandtext";
	static final String COMMAND_RUN = "javapad.commandrun";
	// text of the open file to select before an action; a "|" in it puts the cursor there instead
	public static final String PICK = "javapad.pick";
	// with action=debug: the line of the open file to set a breakpoint at before debugging
	public static final String BREAKPOINT = "javapad.breakpoint";
	// with action=debug: rests the mouse on this word (on the javapad.hover line, if given) and prints its tooltip
	public static final String DEBUG_WORD = "javapad.debugword";
	// with action=debug: evaluates this in the Debug tab's REPL and prints what it showed
	public static final String REPL = "javapad.repl";
	// with action=blame: the line whose blame block the mouse rests on, and the popup link to follow then
	public static final String HOVER = "javapad.hover";
	public static final String LINK = "javapad.link";

	private final Ide window;
	private final Display display;

	// A headless action a feature registers for itself (debug, profile, blame, ...);
	// the core actions below stay here.
	public interface Action {
		void run(Automation automation, Runnable finish);
	}

	private final Map<String, Action> actions = new LinkedHashMap<String, Action>();

	public Automation(Ide window) {
		this.window = window;
		this.display = window.display();
		registerAction("disableplugin", (automation, finish) -> {
			String id = automation.property("javapad.plugin", null);
			if(id != null) {
				window.plugins().setEnabled(id, false);
			}
			finish.run();
		});
		registerAction("enableplugin", (automation, finish) -> {
			String id = automation.property("javapad.plugin", null);
			if(id != null) {
				window.plugins().setEnabled(id, true);
			}
			finish.run();
		});
	}

	public AutoCloseable registerAction(String name, Action action) {
		actions.put(name, action);
		return () -> actions.remove(name, action);
	}

	public String property(String key, String fallback) {
		return System.getProperty(key, fallback);
	}

	public int intProperty(String key, int fallback) {
		return Integer.getInteger(key, fallback);
	}

	public void run() {
		String open = System.getProperty(OPEN);
		if(open != null) {
			window.openProject(new File(open));
		}
		String file = System.getProperty(FILE);
		if(file != null) {
			File f = new File(file);
			if(!f.isAbsolute() && window.project() != null) {
				f = new File(window.project().root, file);
			}
			window.open(new Location(f, Integer.getInteger(LINE, 1), 1));
		}
		if(System.getProperty(SELECT, "").equals("root")) {
			window.selectProjectRoot();
		}
		String action = System.getProperty(ACTION, "");
		String shot = System.getProperty(SHOT);
		Runnable finish = finisher(shot, Integer.getInteger(WAIT, 1200));
		if(System.getProperty(TREE, "").equals("sources")) {
			window.showSourcesTree();
		}
		window.showBottomTab(System.getProperty(TAB, ""));
		earlyShots(shot);
		Action registered = actions.get(action);
		if(registered != null) {
			registered.run(this, finish);
			return;
		}
		LaunchService run = window.launch();
		if(action.equals("build")) {
			run.build(finish);
		} else if(action.equals("cursors")) {
			EditorTab tab = window.editors().active();
			if(tab != null) {
				StyledText text = tab.editor.getControl();
				int first = text.getLineAtOffset(text.getCaretOffset());
				int count = Math.min(3, text.getLineCount() - first);
				int[] ranges = new int[count * 2];
				for(int i = 0; i < count; i++) {
					ranges[2 * i] = text.getOffsetAtLine(first + i) + text.getLine(first + i).length();
				}
				text.setSelectionRanges(ranges);
				text.setFocus();
			}
			finish.run();
		} else if(action.equals("command")) {
			command(shot);
			finish.run();
		} else if(action.equals("declaration") || action.equals("implementation") || action.equals("local") || action.equals("staticimport")
			|| action.equals("format") || action.equals("organize") || action.equals("togglecomment") || action.equals("sortmembers")
			|| action.equals("inline") || action.equals("elementcomment") || action.equals("encapsulate") || action.equals("extractmethod") || action.equals("surround")
			|| action.equals("generalize") || action.equals("convertanon") || action.equals("movetype") || action.equals("externalize") || action.equals("completion")) {
			// once the project has been analyzed
			display.timerExec(4000, () -> {
				editorAction(action);
				finish.run();
			});
		} else if(action.equals("crash")) {
			display.timerExec(1000, () -> {
				// the dialog runs its own event loop, so the shot is arranged first
				finish.run();
				throw new IllegalStateException("A test crash from -Djavapad.action=crash");
			});
		} else if(action.equals("method")) {
			method(shot);
			finish.run();
		} else if(action.equals("f11")) {
			run.setIdleHook(finish);
			press(SWT.F11);
		} else if(action.equals("consolefind")) {
			// Ctrl+F in the console: the find dialog searches the console text, not the editor
			window.showBottomTab("console");
			window.console().append("console search target\n", false);
			StyledText text = window.console().getTextControl();
			int at = window.console().getText().indexOf("search target");
			text.setSelection(at, at + "search target".length());
			text.setFocus();
			window.find();
			finish.run();
		} else if(action.equals("run")) {
			run.setIdleHook(finish);
			run.runActive();
		} else if(shot != null) {
			finish.run();
		}
	}

	void editorAction(String action) {
		EditorTab tab = window.editors().active();
		if(tab == null) {
			return;
		}
		pick(tab, System.getProperty(PICK, ""));
		int offset = tab.editor.getControl().getCaretOffset();
		if(action.equals("declaration")) {
			window.navigation().openDeclaration(tab, offset);
		} else if(action.equals("implementation")) {
			window.navigation().openImplementation(tab, offset);
		} else if(action.equals("local")) {
			window.refactorActions().assignToLocal(tab);
		} else if(action.equals("staticimport")) {
			window.refactorActions().addStaticImport(tab);
		} else if(action.equals("format")) {
			window.format(tab);
		} else if(action.equals("organize")) {
			window.importActions().organize(tab);
		} else if(action.equals("togglecomment")) {
			window.sourceActions().toggleComment(tab);
		} else if(action.equals("sortmembers")) {
			window.sourceActions().sortMembers(tab);
		} else if(action.equals("inline")) {
			window.refactorActions().inline(tab);
		} else if(action.equals("elementcomment")) {
			window.sourceActions().elementComment(tab);
		} else if(action.equals("encapsulate")) {
			window.refactorActions().encapsulateField(tab);
		} else if(action.equals("extractmethod")) {
			window.refactorActions().extractMethod(tab);
		} else if(action.equals("surround")) {
			window.sourceActions().surroundWith(tab);
		} else if(action.equals("generalize")) {
			window.refactorActions().generalizeDeclaredType(tab);
		} else if(action.equals("convertanon")) {
			window.refactorActions().convertAnonymousClass(tab);
		} else if(action.equals("movetype")) {
			window.refactorActions().moveTypeToNewFile(tab);
		} else if(action.equals("externalize")) {
			window.sourceActions().externalizeStrings(tab);
		} else if(action.equals("completion")) {
			tab.editor.triggerCompletion(true);
		}
	}

	// selects the link with the text, wherever it is in the controls
	public static boolean follow(Control[] controls, String name) {
		for(Control c : controls) {
			if(c instanceof Link && ((Link)c).getText().contains(">" + name + "<")) {
				c.notifyListeners(SWT.Selection, new Event());
				return true;
			}
			if(c instanceof Composite && follow(((Composite)c).getChildren(), name)) {
				return true;
			}
		}
		return false;
	}

	public void pick(EditorTab tab, String pick) {
		int bar = pick.indexOf('|');
		String wanted = pick.replace("|", "");
		int at = wanted.isEmpty() ? -1 : tab.editor.getContent().indexOf(wanted);
		if(at < 0) {
			return;
		}
		if(bar >= 0) {
			tab.editor.getControl().setSelection(at + bar);
		} else {
			tab.editor.getControl().setSelection(at, at + wanted.length());
		}
		tab.editor.getControl().showSelection();
	}

	// shows the bottom tab, waits, then takes the screenshot and closes the window
	Runnable finisher(String shot, int wait) {
		return () -> {
			window.showBottomTab(System.getProperty(TAB, ""));
			display.timerExec(wait, () -> {
				if(shot != null) {
					window.screenshot(shot);
					window.shell().dispose();
				}
			});
		};
	}

	// extra screenshots at the given milliseconds (comma separated), taken while a run is still going
	void earlyShots(String shot) {
		String early = System.getProperty(EARLY, "");
		if(shot == null || early.isEmpty()) {
			return;
		}
		for(String ms : early.split(",")) {
			display.timerExec(Integer.parseInt(ms.trim()), () -> window.screenshot(shot + ".early" + ms.trim() + ".png"));
		}
	}

	void command(String shot) {
		CommandDialog dialog = window.commandDialog();
		String text = System.getProperty(COMMAND_TEXT, "");
		boolean choose = Boolean.getBoolean(COMMAND_RUN);
		String choice = dialog.open(() -> {
			dialog.setText(text);
			display.timerExec(300, () -> {
				if(choose) {
					dialog.accept();
				} else {
					if(shot != null) {
						window.screenshot(shot + ".dlg.png");
					}
					dialog.close();
				}
			});
		});
		if(choice != null) {
			window.runCommand(choice);
		}
	}

	// Ctrl+O: shows the go-to-method popup, filtered by javapad.commandtext, and opens the choice with javapad.commandrun
	void method(String shot) {
		EditorTab tab = window.editors().active();
		if(tab == null) {
			return;
		}
		QuickOutlineDialog dialog = window.navigation().methodDialog(tab);
		String text = System.getProperty(COMMAND_TEXT, "");
		boolean choose = Boolean.getBoolean(COMMAND_RUN);
		Outline.Node chosen = dialog.open(() -> {
			dialog.setText(text);
			display.timerExec(300, () -> {
				if(choose) {
					dialog.accept();
				} else {
					if(shot != null) {
						window.screenshot(shot + ".dlg.png");
					}
					dialog.close();
				}
			});
		});
		if(chosen != null) {
			window.open(new Location(tab.file, chosen.line, chosen.column));
		}
	}

	// Rests the mouse on a word of the active file (on the javapad.hover line when given) and prints the tooltip it
	// gets, so a headless run can check the debugger's variable values.
	public void hoverWord(String word) {
		EditorTab tab = window.editors().active();
		if(tab == null) {
			return;
		}
		StyledText text = tab.editor.getControl();
		String content = tab.editor.getContent();
		int line = Integer.getInteger(HOVER, 0);
		int from = line > 0 && line <= text.getLineCount() ? text.getOffsetAtLine(line - 1) : 0;
		int to = line > 0 && line <= text.getLineCount() ? from + text.getLine(line - 1).length() : content.length();
		int at = content.indexOf(word, from);
		if(at < 0 || at + word.length() > to) {
			System.err.println("debug hover " + word + ": not found");
			return;
		}
		Point where = text.getLocationAtOffset(at + 1);
		Event move = new Event();
		move.x = where.x;
		move.y = where.y + text.getLineHeight() / 2;
		text.notifyListeners(SWT.MouseMove, move);
		System.err.println("debug hover " + word + ": " + text.getToolTipText());
	}

	void press(int keyCode) {
		Event down = new Event();
		down.type = SWT.KeyDown;
		down.keyCode = keyCode;
		display.post(down);
		Event up = new Event();
		up.type = SWT.KeyUp;
		up.keyCode = keyCode;
		display.post(up);
	}
}
