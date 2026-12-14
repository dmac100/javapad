package javapad.feature.git;

import javapad.plugin.Ide;
import javapad.ui.dialog.CommandList;

import java.util.ArrayList;
import java.util.List;
import javapad.feature.git.engine.Stash;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

// The "Git" entry of the sidebar's right-click menu.
public class GitMenu implements javapad.plugin.DynamicMenu {
	private final Ide w;
	private final List<MenuItem> needRepo = new ArrayList<MenuItem>();
	private final List<MenuItem> needPath = new ArrayList<MenuItem>();
	private MenuItem init;
	private MenuItem assume;
	private final GitActions git;
	private final java.util.function.BiConsumer<String, Runnable> palette;

	// palette: every item is also added to the Ctrl+3 command list under this label
	public GitMenu(Ide window, GitActions git, java.util.function.BiConsumer<String, Runnable> palette) {
		this.w = window;
		this.git = git;
		this.palette = palette;
	}

	// Adds a "Git" cascade to a pop-up menu.
	public void attach(Menu parent) {
		MenuItem cascade = new MenuItem(parent, SWT.CASCADE);
		cascade.setText("Git");
		Menu menu = new Menu(parent);
		cascade.setMenu(menu);
		build(menu);
	}

	// Fills a menu with the git items.
	public void build(Menu menu) {
		init = entry(menu, "Git", "Init", () -> git.init());
		new MenuItem(menu, SWT.SEPARATOR);
		Menu stashes = cascade(menu, "Stashes");
		palette.accept("Git > Stashes > Stash Changes...", () -> git.stash());
		stashes.addListener(SWT.Show, e -> fillStashes(stashes));
		needRepo.add(stashes.getParentItem());
		needRepo.add(entry(menu, "Git", "Commit...", () -> git.commit()));
		// for the file in the active editor, so it is in the command dialog but not in this menu
		palette.accept("Git > Blame", () -> git.toggleBlame(w.editors().active()));
		new MenuItem(menu, SWT.SEPARATOR);
		needRepo.add(entry(menu, "Git", "Push to Origin", () -> git.pushOrigin()));
		needRepo.add(entry(menu, "Git", "Fetch from Origin", () -> git.fetchOrigin()));
		needRepo.add(entry(menu, "Git", "Push Branch...", () -> git.pushBranch()));
		needRepo.add(entry(menu, "Git", "Pull", () -> git.pull()));
		new MenuItem(menu, SWT.SEPARATOR);
		Menu switchTo = cascade(menu, "Switch to");
		palette.accept("Git > Switch to > New Branch...", () -> git.switchToNew());
		switchTo.addListener(SWT.Show, e -> fillBranches(switchTo));
		needRepo.add(switchTo.getParentItem());
		needRepo.add(entry(menu, "Git", "Merge...", () -> git.merge()));
		needRepo.add(entry(menu, "Git", "Rebase...", () -> git.rebase()));
		needRepo.add(entry(menu, "Git", "Reset...", () -> git.reset()));
		new MenuItem(menu, SWT.SEPARATOR);
		needPath.add(entry(menu, "Git", "Add to Index", () -> git.addToIndex()));
		needPath.add(entry(menu, "Git", "Untrack", () -> git.untrack()));
		needPath.add(entry(menu, "Git", "Ignore", () -> git.ignore()));
		assume = new MenuItem(menu, SWT.CHECK);
		assume.setText("Assume Unchanged");
		assume.addListener(SWT.Selection, e -> git.toggleAssumeUnchanged());
		palette.accept("Git > Assume Unchanged", () -> git.toggleAssumeUnchanged());
		needPath.add(assume);
		Menu replace = cascade(menu, "Replace with");
		entry(replace, "Git > Replace with", "Head Revision", () -> git.replaceWith(true));
		entry(replace, "Git > Replace with", "Previous Revision", () -> git.replaceWith(false));
		needPath.add(replace.getParentItem());
		new MenuItem(menu, SWT.SEPARATOR);
		needPath.add(entry(menu, "Git", "Compare with HEAD", () -> git.compareWithHead(git.selectedFile())));
		needPath.add(entry(menu, "Git", "Compare with Previous Revision", () -> git.comparePreviousOfSelected()));
		needPath.add(entry(menu, "Git", "Show in History", () -> git.showInHistory()));
		menu.addListener(SWT.Show, e -> {
			boolean repo = git.repo() != null;
			boolean path = repo && git.selectedPath() != null;
			init.setEnabled(!repo && w.project() != null);
			for(MenuItem mi : needRepo) {
				mi.setEnabled(repo);
			}
			for(MenuItem mi : needPath) {
				mi.setEnabled(path);
			}
			assume.setSelection(path && git.selectedAssumedUnchanged());
		});
	}

	// a menu item that is also listed in the command dialog as "path > text"
	MenuItem entry(Menu menu, String path, String text, Runnable action) {
		palette.accept(path + " > " + text, action);
		return item(menu, text, action);
	}

	static MenuItem item(Menu menu, String text, Runnable action) {
		MenuItem mi = new MenuItem(menu, SWT.PUSH);
		mi.setText(text);
		mi.addListener(SWT.Selection, e -> action.run());
		return mi;
	}

	// The commands that depend on the repository's current branches and stashes; call it each time the command dialog is built.
	public void addDynamic(CommandList list) {
		if(git.repo() == null) {
			return;
		}
		for(String b : git.repo().branches()) {
			list.add("Git > Switch to > " + b, () -> git.switchTo(b));
		}
		for(Stash s : git.stashes()) {
			list.add("Git > Stashes > " + s + " > Apply", () -> git.stashApply(s.ref));
			list.add("Git > Stashes > " + s + " > Pop", () -> git.stashPop(s.ref));
			list.add("Git > Stashes > " + s + " > Drop...", () -> git.stashDrop(s.ref));
		}
	}

	static Menu cascade(Menu menu, String text) {
		MenuItem mi = new MenuItem(menu, SWT.CASCADE);
		mi.setText(text);
		Menu sub = new Menu(menu);
		mi.setMenu(sub);
		return sub;
	}

	static void clear(Menu menu) {
		for(MenuItem mi : menu.getItems()) {
			mi.dispose();
		}
	}

	void fillStashes(Menu menu) {
		clear(menu);
		item(menu, "Stash Changes...", () -> git.stash());
		List<Stash> list = git.stashes();
		if(!list.isEmpty()) {
			new MenuItem(menu, SWT.SEPARATOR);
		}
		for(Stash s : list) {
			Menu one = cascade(menu, s.toString().replace("&", "&&"));
			item(one, "Apply", () -> git.stashApply(s.ref));
			item(one, "Pop", () -> git.stashPop(s.ref));
			item(one, "Drop...", () -> git.stashDrop(s.ref));
		}
	}

	void fillBranches(Menu menu) {
		clear(menu);
		item(menu, "New Branch...", () -> git.switchToNew());
		if(git.repo() == null) {
			return;
		}
		String current = git.status() == null ? "" : git.status().branch;
		List<String> branches = git.repo().branches();
		if(!branches.isEmpty()) {
			new MenuItem(menu, SWT.SEPARATOR);
		}
		for(String b : branches) {
			MenuItem mi = new MenuItem(menu, SWT.RADIO);
			mi.setText(b.replace("&", "&&"));
			mi.setSelection(b.equals(current));
			mi.addListener(SWT.Selection, e -> {
				if(mi.getSelection() && !b.equals(current)) {
					git.switchTo(b);
				}
			});
		}
	}
}
