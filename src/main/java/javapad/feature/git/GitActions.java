package javapad.feature.git;

import javapad.plugin.Ide;
import javapad.ui.dialog.Prompt;
import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.editor.CodeEditor;
import javapad.ui.editor.EditorTab;

import java.io.File;
import javapad.ui.pane.ProjectTree;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javapad.feature.git.engine.Blame;
import javapad.feature.git.engine.Commit;
import javapad.feature.git.engine.FileChange;
import javapad.feature.git.engine.GitRepo;
import javapad.feature.git.engine.GitResult;
import javapad.feature.git.engine.GitStatus;
import javapad.feature.git.engine.Stash;
import javapad.model.EclipseProject;
import org.eclipse.swt.widgets.Shell;

// The project's git repository and the git commands of the sidebar menu. Git runs on a worker thread; the UI is updated on the UI thread.
public class GitActions {
	private final Ide w;
	private GitRepo repo;
	private GitStatus status;
	private HistoryPane history;

	private boolean polling;
	private boolean stopped;

	public GitActions(Ide window) {
		this.w = window;
		w.display().timerExec(POLL_MS, this::poll);
	}

	// The History view of the same feature, set by its plugin once the view exists.
	public void setHistory(HistoryPane history) {
		this.history = history;
	}

	private void refreshHistory() {
		if(history != null) {
			history.refresh();
		}
	}

	// The feature was disabled: the status poll timer stops rescheduling itself.
	public void stop() {
		stopped = true;
	}

	// How often the status is re-read, to notice changes made outside JavaPad (the terminal, the AI chat, other tools).
	private static final int POLL_MS = 5000;

	private void poll() {
		if(stopped || w.shell().isDisposed()) {
			return;
		}
		w.display().timerExec(POLL_MS, this::poll);
		if(repo == null || polling) {
			return;
		}
		polling = true;
		GitRepo r = repo;
		background(() -> {
			GitStatus s = r.status(false);
			return () -> {
				polling = false;
				if(r == repo && !s.sameAs(status)) {
					status = s;
					decorate();
					refreshHistory();
				}
			};
		});
	}

	public GitRepo repo() {
		return repo;
	}

	GitStatus status() {
		return status;
	}

	// ---- keeping track of the repository

	// Looks for the repository of the current project.
	public void projectChanged() {
		EclipseProject project = w.project();
		repo = null;
		status = null;
		decorate();
		if(project == null) {
			return;
		}
		File root = project.root;
		background(() -> {
			GitRepo found = GitRepo.find(root);
			GitStatus s = found == null ? null : found.status(false);
			return () -> {
				repo = found;
				status = s;
				decorate();
				refreshHistory();
			};
		});
	}

	// Re-reads the status and updates the question-mark boxes in the trees.
	public void refresh() {
		if(repo == null) {
			return;
		}
		GitRepo r = repo;
		background(() -> {
			GitStatus s = r.status(false);
			return () -> {
				if(r == repo) {
					status = s;
					decorate();
				}
			};
		});
	}

	void decorate() {
		w.updateBranch(repo == null ? null : status);
		if(repo == null || status == null) {
			w.projectTree().setUntrackedTest(null);
			w.sourceTree().setUntrackedTest(null);
			w.projectTree().setConflictTest(null);
			w.sourceTree().setConflictTest(null);
			w.projectTree().setModifiedTest(null);
			w.sourceTree().setModifiedTest(null);
			updateBaselines();
			return;
		}
		GitRepo r = repo;
		GitStatus s = status;
		Predicate<File> test = f -> {
			String rel = r.relative(f);
			return rel != null && !rel.isEmpty() && s.untracked(rel);
		};
		w.projectTree().setUntrackedTest(test);
		w.sourceTree().setUntrackedTest(test);
		Predicate<File> conflicts = f -> {
			String rel = r.relative(f);
			return rel != null && s.conflicted(rel);
		};
		w.projectTree().setConflictTest(conflicts);
		w.sourceTree().setConflictTest(conflicts);
		Predicate<File> changed = f -> {
			String rel = r.relative(f);
			return rel != null && s.modified(rel);
		};
		w.projectTree().setModifiedTest(changed);
		w.sourceTree().setModifiedTest(changed);
		updateBaselines();
	}

	// Gives every open editor the committed text of its file, to mark the modified lines against.
	void updateBaselines() {
		for(EditorTab tab : w.editors().tabs()) {
			loadBaseline(tab);
		}
	}

	public void loadBaseline(EditorTab tab) {
		GitRepo r = repo;
		GitStatus s = status;
		String path = r == null || s == null ? null : r.relative(tab.file);
		if(path == null || path.isEmpty() || s.untracked(path)) {
			tab.editor.hideBlame();
			tab.editor.setBaseline(null);
			return;
		}
		// a commit, checkout or the like may have moved lines to other commits
		tab.editor.reloadBlame();
		background(() -> {
			String head = r.show("HEAD", path);
			return () -> tab.editor.setBaseline(head);
		});
	}

	// ---- blame

	// Shows or hides who last changed each line, in the margin of the editor.
	public void toggleBlame(EditorTab tab) {
		if(tab == null) {
			return;
		}
		if(tab.editor.blameShown()) {
			tab.editor.hideBlame();
			return;
		}
		if(!ready() || pathOf(tab.file) == null) {
			return;
		}
		tab.editor.showBlame(new CodeEditor.BlameSource() {
			// whether git has answered once, so that only the first failure is reported
			private boolean loaded;

			public void load(String text, Consumer<Blame> done) {
				GitRepo r = repo;
				// the tab may have followed its file to a new name since the view was opened
				String path = pathOf(tab.file);
				if(r == null || path == null) {
					return;
				}
				background(() -> {
					GitResult result = r.blame(path, text);
					Blame blame = result.ok() ? Blame.parse(result.out) : null;
					return () -> {
						if(r != repo || tab.editor.getControl().isDisposed()) {
							return;
						}
						if(blame != null) {
							loaded = true;
							done.accept(blame);
						} else if(!loaded && tab.editor.blameShown()) {
							tab.editor.hideBlame();
							w.error("Blame failed:\n\n" + result.message());
						}
					};
				});
			}

			public void details(Blame.Origin origin, Consumer<Commit> done) {
				GitRepo r = repo;
				if(r != null) {
					background(() -> {
						Commit c = r.commit(origin.hash);
						return () -> done.accept(c);
					});
				}
			}

			public void showCommit(Blame.Origin origin) {
				CommitWindow.open(w, GitActions.this, origin.hash, origin.path);
			}

			public void showInHistory(Blame.Origin origin) {
				String path = pathOf(tab.file);
				if(path != null) {
					history.showCommit(path, origin.hash);
				}
			}
		});
	}

	// After a command: the files on disk may have changed, so open editors and trees are brought up to date.
	void changed(boolean files) {
		if(files) {
			w.editors().reloadClean();
			w.refreshTrees();
		}
		refresh();
		refreshHistory();
	}

	// ---- running commands

	interface Work {
		Runnable run();
	}

	// Runs work on a thread; the Runnable it returns runs on the UI thread.
	void background(Work work) {
		Thread t = new Thread(() -> {
			Runnable done = work.run();
			w.display().asyncExec(() -> {
				if(!w.shell().isDisposed()) {
					done.run();
				}
			});
		}, "git");
		t.setDaemon(true);
		t.start();
	}

	boolean ready() {
		if(repo == null) {
			w.error("This project is not in a git repository. Use Git > Init in the sidebar menu.");
			return false;
		}
		return true;
	}

	// Runs a git command and reports a failure; files: whether it can change files on disk.
	void run(String title, Function<GitRepo, GitResult> command, boolean files) {
		run(title, command, files, null);
	}

	void run(String title, Function<GitRepo, GitResult> command, boolean files, Runnable onSuccess) {
		if(!ready()) {
			return;
		}
		GitRepo r = repo;
		background(() -> {
			GitResult result = command.apply(r);
			return () -> {
				if(result.ok()) {
					report(title, result);
					if(onSuccess != null) {
						onSuccess.run();
					}
				} else {
					w.error(title + " failed:\n\n" + result.message());
				}
				changed(files);
			};
		});
	}

	void report(String title, GitResult result) {
		String text = result.message();
		if(!text.isEmpty()) {
			w.console().append("git " + title.toLowerCase() + ": " + text + "\n", false);
		}
	}

	// ---- the sidebar menu

	// the selected file or folder in the sidebar, relative to the repository; "." for the repository itself
	String selectedPath() {
		return pathOf(selectedFile());
	}

	File selectedFile() {
		return w.activeTree().selected();
	}

	// the repository paths of every selected file or folder, those inside a selected folder left out
	List<String> selectedPaths() {
		List<String> paths = new ArrayList<String>();
		for(File f : ProjectTree.topmost(w.activeTree().selectedFiles())) {
			String path = pathOf(f);
			if(path != null) {
				paths.add(path);
			}
		}
		return paths;
	}

	void init() {
		EclipseProject project = w.project();
		if(project == null || repo != null) {
			return;
		}
		File root = project.root;
		background(() -> {
			GitResult r = GitRepo.init(root);
			return () -> {
				if(!r.ok()) {
					w.error(r.message());
				}
				projectChanged();
			};
		});
	}

	public void commit() {
		commit(null);
	}

	public void commit(String selected) {
		if(!ready()) {
			return;
		}
		CommitDialog.Request req = new CommitDialog(w.shell(), repo, repo.status(true), (parent, change) -> compareWithHead(parent, change)).open(selected);
		if(req == null) {
			return;
		}
		run("Commit", r -> r.commit(req.message, req.author, req.committer, req.amend, req.paths), false, req.push ? () -> pushOrigin() : null);
	}

	// Shows a changed file next to its last committed version; parent is the dialog it was asked from.
	public void compareWithHead(Shell parent, FileChange change) {
		GitRepo r = repo;
		CompareWindow.Entry entry = new CompareWindow.Entry(change.path, change.label(), null);
		CompareWindow.open(w, this, parent, change.path + ": last commit and working tree", "Last commit (HEAD)", "Working tree", Arrays.asList(entry),
			e -> new String[] {HistoryActions.orEmpty(r.show("HEAD", e.path)), r.working(e.path)});
	}

	void pushOrigin() {
		run("Push", r -> r.push("origin", "HEAD"), false);
	}

	void fetchOrigin() {
		run("Fetch", r -> r.fetch("origin"), false);
	}

	void pull() {
		run("Pull", r -> r.pull(), true);
	}

	void pushBranch() {
		String branch = chooseBranch("Push which branch?", false, true);
		if(branch != null) {
			run("Push", r -> r.push("origin", branch), false);
		}
	}

	// Asks for a branch; the current one first. remote: include remote branches; currentOnTop: list the current branch first.
	String chooseBranch(String title, boolean remote, boolean currentOnTop) {
		if(!ready()) {
			return null;
		}
		List<String> list = repo.branches();
		String current = status == null ? "" : status.branch;
		if(currentOnTop && list.remove(current)) {
			list.add(0, current);
		}
		if(remote) {
			list.addAll(repo.remoteBranches());
		}
		if(list.isEmpty()) {
			w.error("There are no branches yet.");
			return null;
		}
		return ChoiceDialog.choose(w.shell(), title, list);
	}

	void switchTo(String branch) {
		run("Switch", r -> r.checkout(branch), true);
	}

	void switchToNew() {
		if(!ready()) {
			return;
		}
		String name = Prompt.ask(w.shell(), "New Branch", "Name of the new branch (created from the current commit):", "");
		if(name != null && !name.trim().isEmpty()) {
			run("Switch", r -> r.switchNew(name.trim(), null), true);
		}
	}

	// the branches other than the current one, then the remote branches
	String chooseOther(String title) {
		if(!ready()) {
			return null;
		}
		List<String> list = repo.branches();
		list.remove(status == null ? "" : status.branch);
		list.addAll(repo.remoteBranches());
		if(list.isEmpty()) {
			w.error("There is no other branch.");
			return null;
		}
		return ChoiceDialog.choose(w.shell(), title, list);
	}

	void merge() {
		String branch = chooseOther("Merge which branch into the current one?");
		if(branch != null) {
			run("Merge", r -> r.merge(branch), true);
		}
	}

	void rebase() {
		String branch = chooseOther("Rebase the current branch onto:");
		if(branch != null) {
			run("Rebase", r -> r.rebase(branch), true);
		}
	}

	void reset() {
		if(!ready()) {
			return;
		}
		String rev = Prompt.ask(w.shell(), "Reset", "Reset the current branch to (a commit, branch or HEAD~1):", "HEAD");
		if(rev != null && !rev.trim().isEmpty()) {
			reset(rev.trim());
		}
	}

	// asks for soft, mixed or hard and resets the current branch to the revision
	void reset(String rev) {
		String mode = ChoiceDialog.choose(w.shell(), "Reset to " + rev, Arrays.asList("mixed (keep files, unstage changes)", "soft (keep files and the index)", "hard (discard all changes)"));
		if(mode == null) {
			return;
		}
		String kind = mode.substring(0, mode.indexOf(' '));
		if(kind.equals("hard") && !ConfirmDialog.confirm(w.shell(), "Reset", "Discard all uncommitted changes and reset to " + rev + "? This cannot be undone.")) {
			return;
		}
		run("Reset", r -> r.reset(kind, rev), true);
	}

	// the path relative to the repository, "." for the repository itself, null if there is no repository or the file is outside it
	public String pathOf(File f) {
		if(f == null || repo == null) {
			return null;
		}
		String rel = repo.relative(f);
		return rel == null ? null : rel.isEmpty() ? "." : rel;
	}

	public void addToIndex() {
		List<String> paths = selectedPaths();
		if(!paths.isEmpty()) {
			run("Add", r -> r.add(paths), false);
		}
	}

	public void addToIndex(File f) {
		String path = pathOf(f);
		if(path != null) {
			run("Add", r -> r.add(Arrays.asList(path)), false);
		}
	}

	public void untrack() {
		List<String> paths = selectedPaths();
		if(!paths.isEmpty() && ConfirmDialog.confirm(w.shell(), "Untrack", "Stop tracking " + (paths.size() == 1 ? paths.get(0) : paths.size() + " items") + "? The files stay on disk.")) {
			run("Untrack", r -> r.untrack(paths), false);
		}
	}

	public void untrack(File f) {
		String path = pathOf(f);
		if(path != null && ConfirmDialog.confirm(w.shell(), "Untrack", "Stop tracking " + path + "? The files stay on disk.")) {
			run("Untrack", r -> r.untrack(Arrays.asList(path)), false);
		}
	}

	// Whether the selected file (or the files in the selected folder) are flagged as assumed unchanged.
	boolean selectedAssumedUnchanged() {
		return assumedUnchanged(selectedFile());
	}

	public boolean assumedUnchanged(File f) {
		String path = pathOf(f);
		return path != null && repo.assumedUnchanged(path);
	}

	// Flips the "assume unchanged" flag of the selected file or folder.
	public void toggleAssumeUnchanged() {
		List<String> paths = selectedPaths();
		if(paths.isEmpty()) {
			return;
		}
		// the first selected item decides whether the flag goes on or off for all of them
		boolean on = !repo.assumedUnchanged(paths.get(0));
		run(on ? "Assume Unchanged" : "No Longer Assume Unchanged", r -> {
			GitResult last = new GitResult(0, "", "");
			for(String path : paths) {
				last = r.assumeUnchanged(path, on);
				if(!last.ok()) {
					break;
				}
			}
			return last;
		}, false);
	}

	public void toggleAssumeUnchanged(File f) {
		String path = pathOf(f);
		if(path == null) {
			return;
		}
		boolean on = !repo.assumedUnchanged(path);
		run(on ? "Assume Unchanged" : "No Longer Assume Unchanged", r -> r.assumeUnchanged(path, on), false);
	}

	public void ignore() {
		List<File> files = new ArrayList<File>();
		for(File f : ProjectTree.topmost(w.activeTree().selectedFiles())) {
			String path = pathOf(f);
			if(path != null && !path.equals(".")) {
				files.add(f);
			}
		}
		if(files.isEmpty()) {
			return;
		}
		run("Ignore", r -> {
			GitResult last = new GitResult(0, "", "");
			for(File f : files) {
				last = r.ignore(pathOf(f), f.isDirectory());
				if(!last.ok()) {
					break;
				}
			}
			return last;
		}, false);
	}

	public void ignore(File f) {
		String path = pathOf(f);
		if(path != null && !path.equals(".")) {
			run("Ignore", r -> r.ignore(path, f.isDirectory()), false);
		}
	}

	// head: the last commit; otherwise the version before the last change to the file
	public void replaceWith(boolean head) {
		List<String> paths = new ArrayList<String>(selectedPaths());
		paths.remove(".");
		if(paths.size() > 1) {
			if(!ConfirmDialog.confirm(w.shell(), "Replace", "Replace " + paths.size() + " items with the " + (head ? "head" : "previous") + " revision? Local changes are lost.")) {
				return;
			}
			run("Replace", r -> {
				GitResult last = new GitResult(0, "", "");
				for(String path : paths) {
					last = restorePath(r, path, head);
					if(!last.ok()) {
						break;
					}
				}
				return last;
			}, true);
			return;
		}
		replaceWith(selectedFile(), head, null);
	}

	static GitResult restorePath(GitRepo r, String path, boolean head) {
		if(head) {
			return r.restore("HEAD", Arrays.asList(path));
		}
		List<Commit> log = r.log(path, 2, false);
		if(log.size() < 2) {
			return new GitResult(1, "", "There is no previous revision of " + path + ".");
		}
		return r.restore(log.get(1).hash, Arrays.asList(path));
	}

	// after: runs when the file has been replaced (an editor showing it can reload then)
	public void replaceWith(File f, boolean head, Runnable after) {
		String path = pathOf(f);
		if(path == null || path.equals(".")) {
			return;
		}
		if(!ConfirmDialog.confirm(w.shell(), "Replace", "Replace " + path + " with the " + (head ? "head" : "previous") + " revision? Local changes are lost.")) {
			return;
		}
		run("Replace", r -> restorePath(r, path, head), true, after);
	}

	void comparePreviousOfSelected() {
		compareWithPrevious(selectedFile());
	}

	// The working tree file next to the version before its last change (the one "Replace with Previous Revision" would restore).
	public void compareWithPrevious(File f) {
		String path = pathOf(f);
		if(path == null || path.equals(".") || !ready()) {
			return;
		}
		GitRepo r = repo;
		background(() -> {
			List<Commit> log = r.log(path, 2, false);
			return () -> {
				if(log.size() < 2) {
					w.error("There is no previous revision of " + path + ".");
					return;
				}
				String hash = log.get(1).hash;
				CompareWindow.open(w, this, w.shell(), path + ": previous revision and working tree", log.get(1).shortHash() + " (previous revision)", "Working tree", Arrays.asList(new CompareWindow.Entry(path, "", null)),
					e -> new String[] {HistoryActions.orEmpty(r.show(hash, e.path)), r.working(e.path)});
			};
		});
	}

	public void showInHistory() {
		showInHistory(selectedFile());
	}

	public void showInHistory(File f) {
		String path = pathOf(f);
		if(path != null) {
			history.showPath(path.equals(".") ? null : path);
		}
	}

	// The file next to its last committed version.
	public void compareWithHead(File f) {
		String path = pathOf(f);
		if(path != null && !path.equals(".")) {
			GitRepo r = repo;
			CompareWindow.open(w, this, w.shell(), path + ": last commit and working tree", "Last commit (HEAD)", "Working tree", Arrays.asList(new CompareWindow.Entry(path, "", null)),
				e -> new String[] {HistoryActions.orEmpty(r.show("HEAD", e.path)), r.working(e.path)});
		}
	}

	void stash() {
		if(!ready()) {
			return;
		}
		String message = Prompt.ask(w.shell(), "Stash Changes", "Message (optional):", "");
		if(message != null) {
			run("Stash", r -> r.stash(message), true);
		}
	}

	List<Stash> stashes() {
		return repo == null ? new ArrayList<Stash>() : repo.stashes();
	}

	void stashApply(String ref) {
		run("Stash apply", r -> r.stashApply(ref), true);
	}

	void stashPop(String ref) {
		run("Stash pop", r -> r.stashPop(ref), true);
	}

	void stashDrop(String ref) {
		if(ConfirmDialog.confirm(w.shell(), "Drop Stash", "Delete " + ref + "?")) {
			run("Stash drop", r -> r.stashDrop(ref), false);
		}
	}
}
