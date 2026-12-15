package javapad.feature.git;

import java.io.IOException;
import javapad.feature.git.engine.GitRepo;
import javapad.plugin.CommandSpec;
import javapad.plugin.EditorMenuItem;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;
import javapad.ui.action.Automation;
import javapad.ui.editor.EditorTab;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Event;

// The Git feature: the Git menu, the History view, blame and modified-line
// marks in the editors, and the sidebar's git status colours and menus.
public class GitPlugin extends FeaturePlugin {
	private GitActions git;
	private HistoryPane history;

	public GitPlugin() {
		super("git");
	}

	// The repository of the current project, for the core file actions; null while stopped.
	public GitRepo repo() {
		return git == null ? null : git.repo();
	}

	protected void startPlugin(Ide ide) {
		git = new GitActions(ide);
		history = new HistoryPane(ide.bottomParent(), ide.theme(), ide, git);
		git.setHistory(history);
		track(ide.registerBottomView("history", "History", history.getControl(), true, 120, null, Icons.Icon.HISTORY));
		java.util.function.BiConsumer<String, Runnable> palette = (label, action) -> track(ide.commands().registerPalette(label, action));
		GitMenu mainMenu = new GitMenu(ide, git, palette);
		track(ide.addMenuContribution("Git", mainMenu));
		GitMenu treeMenu = new GitMenu(ide, git, palette);
		track(ide.addTreeMenuContribution(treeMenu));
		track(ide.commands().addDynamicProvider(list -> mainMenu.addDynamic(list)));
		track(ide.commands().register(new CommandSpec("git.commit", "Commit...").icon(Icons.Icon.COMMIT, 40).noPalette().action(() -> git.commit())));
		addEditorItems(ide);
		track(ide.onTabOpened(tab -> git.loadBaseline(tab)));
		track(ide.onProjectLoaded(p -> git.projectChanged()));
		track(ide.onProjectRefreshed(() -> git.projectChanged()));
		track(ide.onFileSaved(() -> git.refresh()));
		track(ide.onActivate(() -> git.refresh()));
		track(ide.onRestyle(() -> history.restyle()));
		track(ide.automation().registerAction("blame", (automation, finish) -> blame(automation, finish)));
		track(ide.automation().registerAction("compare", (automation, finish) -> ide.display().timerExec(4000, () -> {
			// once the project has been analyzed
			EditorTab tab = ide.editors().active();
			if(tab != null) {
				automation.pick(tab, automation.property(Automation.PICK, ""));
				git.compareWithHead(tab.file);
			}
			finish.run();
		})));
	}

	protected void onStop() {
		if(git != null) {
			git.stop();
		}
		git = null;
		history = null;
	}

	// The Git cascade of the editor's right-click menu, for the file of that editor.
	private void addEditorItems(Ide ide) {
		java.util.function.Predicate<EditorTab> inRepo = tab -> git.pathOf(tab.file) != null;
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Compare with HEAD", 900, tab -> git.compareWithHead(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Compare with Previous Revision", 910, tab -> git.compareWithPrevious(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Show in History", 920, tab -> git.showInHistory(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Blame", 930, tab -> git.toggleBlame(tab)).check(tab -> tab.editor.blameShown()).enabled(inRepo)));
		track(ide.addEditorMenuItem(EditorMenuItem.separator("Git", 940)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Add to Index", 950, tab -> git.addToIndex(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Commit...", 960, tab -> git.commit(git.pathOf(tab.file))).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Untrack", 970, tab -> git.untrack(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Ignore", 980, tab -> git.ignore(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Assume Unchanged", 990, tab -> git.toggleAssumeUnchanged(tab.file)).check(tab -> git.assumedUnchanged(tab.file)).enabled(inRepo)));
		track(ide.addEditorMenuItem(EditorMenuItem.separator("Git", 1000)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Replace with Head Revision", 1010, tab -> git.replaceWith(tab.file, true, () -> reload(tab))).enabled(inRepo)));
		track(ide.addEditorMenuItem(new EditorMenuItem("Git", "Replace with Previous Revision", 1020, tab -> git.replaceWith(tab.file, false, () -> reload(tab))).enabled(inRepo)));
	}

	// shows what is now on disk, dropping unsaved edits (the caller has asked for that)
	private void reload(EditorTab tab) {
		try {
			tab.reload();
		} catch(IOException e) {
			e.printStackTrace();
			ide().error("Cannot reload " + tab.file.getName() + ": " + e.getMessage());
		}
	}

	// action=blame: the blame view of the open file, and with javapad.hover the popup of a line, as for a real mouse.
	private void blame(Automation automation, Runnable finish) {
		Ide ide = ide();
		EditorTab tab = ide.editors().active();
		if(tab == null) {
			finish.run();
			return;
		}
		git.toggleBlame(tab);
		int line = automation.intProperty(Automation.HOVER, 0);
		if(line <= 0) {
			finish.run();
			return;
		}
		ide.display().timerExec(1500, () -> {
			ide.shell().forceActive();
			StyledText text = tab.editor.getControl();
			Event move = new Event();
			move.x = text.getLeftMargin() + 8;
			move.y = text.getLinePixel(line - 1) + text.getLineHeight() / 2;
			text.notifyListeners(SWT.MouseMove, move);
			ide.display().timerExec(1500, () -> {
				String link = automation.property(Automation.LINK, "");
				if(!link.isEmpty() && !Automation.follow(ide.shell().getShells(), link)) {
					System.err.println("No link " + link + " in a popup");
				}
				finish.run();
			});
		});
	}
}
