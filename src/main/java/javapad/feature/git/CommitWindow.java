package javapad.feature.git;

import javapad.plugin.Ide;
import javapad.ui.Theme;
import javapad.ui.editor.EditorTabs;
import javapad.ui.editor.ReadOnlyText;

import java.util.List;
import javapad.feature.git.engine.ChangedFile;
import javapad.feature.git.engine.Commit;
import javapad.feature.git.engine.GitRepo;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

// One commit in its own window: its details and diff, and the files it changed. Selecting a file shows that file's
// diff; double-clicking it compares the two versions side by side.
public class CommitWindow {
	private final Ide w;
	private final GitActions git;
	private final Theme theme;
	private final GitRepo repo;
	private final Commit commit;
	private final List<ChangedFile> files;
	private final Shell shell;
	private final StyledText details;
	private final DiffView diffView;
	private final Table fileTable;
	private int generation;

	// path: the file to select, if the commit changed it (otherwise the whole diff is shown)
	static void open(Ide w, GitActions git, String hash, String path) {
		GitRepo repo = git.repo();
		if(repo == null) {
			return;
		}
		git.background(() -> {
			Commit c = repo.commit(hash);
			List<ChangedFile> files = c == null ? null : repo.changedFiles(c.hash);
			return () -> {
				if(c == null) {
					w.error("There is no commit " + hash + ".");
				} else {
					new CommitWindow(w, git, repo, c, files, path);
				}
			};
		});
	}

	private CommitWindow(Ide w, GitActions git, GitRepo repo, Commit commit, List<ChangedFile> files, String path) {
		this.w = w;
		this.git = git;
		this.theme = w.theme();
		this.repo = repo;
		this.commit = commit;
		this.files = files;
		shell = new Shell(w.shell(), SWT.SHELL_TRIM);
		shell.setText("Commit " + commit.shortHash() + ": " + commit.subject);
		shell.setLayout(new FillLayout());
		shell.setBackground(theme.chrome);
		SashForm sash = new SashForm(shell, SWT.HORIZONTAL);
		EditorTabs.styleSash(sash);
		fileTable = new Table(sash, SWT.FULL_SELECTION | SWT.SINGLE | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
		fileTable.setHeaderVisible(true);
		String[] titles = {"Changed Files", "State"};
		int[] widths = {220, 80};
		for(int i = 0; i < titles.length; i++) {
			TableColumn c = new TableColumn(fileTable, SWT.NONE);
			c.setText(titles[i]);
			c.setWidth(widths[i]);
		}
		fileTable.setBackground(theme.background);
		fileTable.setForeground(theme.foreground);
		fileTable.setHeaderBackground(theme.chrome);
		fileTable.setHeaderForeground(theme.foreground);
		int selected = -1;
		for(int i = 0; i < files.size(); i++) {
			new TableItem(fileTable, SWT.NONE).setText(new String[] {files.get(i).path, files.get(i).label()});
			if(files.get(i).path.equals(path)) {
				selected = i;
			}
		}
		details = new StyledText(sash, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL | SWT.READ_ONLY);
		details.setFont(theme.font);
		details.setTabs(4);
		details.setBackground(theme.background);
		details.setForeground(theme.foreground);
		ReadOnlyText.installKeys(details);
		diffView = new DiffView(details, theme, () -> showDiff());
		sash.setWeights(new int[] {30, 70});
		fileTable.addListener(SWT.Selection, e -> showDiff());
		fileTable.addListener(SWT.DefaultSelection, e -> {
			int i = fileTable.getSelectionIndex();
			if(i >= 0) {
				new HistoryActions(w, git).compareWithPrevious(commit, files.get(i));
			}
		});
		Rectangle b = w.shell().getBounds();
		shell.setSize(Math.min(1100, Math.max(700, b.width - 80)), Math.min(700, Math.max(400, b.height - 80)));
		Point size = shell.getSize();
		shell.setLocation(b.x + (b.width - size.x) / 2, b.y + (b.height - size.y) / 2);
		shell.open();
		if(selected >= 0) {
			fileTable.setSelection(selected);
		}
		showDiff();
	}

	// the commit's details followed by the diff of the selected file, or of all of it
	private void showDiff() {
		int i = fileTable.getSelectionIndex();
		String path = i < 0 ? null : files.get(i).path;
		String head = HistoryPane.describe(commit);
		int headLines = head.split("\n", -1).length - 1;
		int mine = ++generation;
		boolean ignore = diffView.ignoreWhitespace();
		diffView.show(head, headLines);
		git.background(() -> {
			String diff = HistoryPane.limited(repo.commitDiff(commit.hash, path, ignore));
			return () -> {
				if(mine == generation && !shell.isDisposed()) {
					diffView.show(head + diff, headLines);
					details.setTopIndex(0);
				}
			};
		});
	}
}
