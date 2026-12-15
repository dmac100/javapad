package javapad.feature.search;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javapad.model.GitIgnore;
import javapad.plugin.CommandSpec;
import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;
import javapad.ui.dialog.FindInFilesDialog;
import javapad.ui.editor.EditorTab;
import org.eclipse.swt.SWT;

// The search feature: the Search view and Edit > Find in Files, searching
// every project file (using unsaved editor text for the files being edited).
public class SearchPlugin extends FeaturePlugin {
	private SearchPane pane;
	private String lastSearch = "";
	private boolean searchCase;
	private boolean searchRegex;
	private int searchGeneration;
	private Runnable stopSearch = () -> {
	};

	public SearchPlugin() {
		super("search");
	}

	protected void startPlugin(Ide ide) {
		pane = new SearchPane(ide.bottomParent(), ide.theme());
		pane.setOpener((f, line, column, length) -> ide.openMatch(f, line, column, length));
		pane.setOnStop(() -> stopSearch.run());
		track(ide.registerBottomView("search", "Search", pane.getControl(), false, 100, null, Icons.Icon.SEARCH));
		track(ide.commands().register(new CommandSpec("search.findInFiles", "Find in Files...").menu("Edit", 20).accelerator(SWT.MOD1 | SWT.SHIFT | 'H').action(this::findInFiles)));
		track(ide.onProjectLoaded(p -> pane.setProject(p)));
		track(ide.onRestyle(pane::restyle));
	}

	protected void onStop() {
		stopSearch.run();
		pane = null;
	}

	// Edit > Find in Files: asks what to look for, searches every project file and lists the lines in the Search tab.
	void findInFiles() {
		Ide ide = ide();
		if(ide.project() == null) {
			ide.error("Open a project first.");
			return;
		}
		String initial = lastSearch;
		EditorTab active = ide.editors().active();
		if(active != null) {
			String selected = active.editor.getControl().getSelectionText();
			if(!selected.isEmpty() && selected.indexOf('\n') < 0 && selected.length() <= 200) {
				initial = selected;
			}
		}
		FindInFilesDialog.Request req = new FindInFilesDialog(ide.shell()).open(initial, searchCase, searchRegex);
		if(req == null) {
			return;
		}
		lastSearch = req.query;
		searchCase = req.caseSensitive;
		searchRegex = req.regex;
		Pattern pattern = FileSearch.pattern(req.query, req.caseSensitive, req.regex);
		Map<File, String> unsaved = new HashMap<File, String>();
		for(EditorTab tab : ide.editors().tabs()) {
			if(tab.isDirty()) {
				unsaved.put(tab.file, tab.editor.getContent());
			}
		}
		int mine = ++searchGeneration;
		AtomicBoolean stopped = new AtomicBoolean();
		stopSearch = () -> stopped.set(true);
		pane.searching(req.query);
		ide.showBottomView("search");
		Thread t = new Thread(() -> {
			List<File> found = new ArrayList<File>();
			ide.listFiles(ide.project().root, found, GitIgnore.of(ide.project().root));
			FileSearch.Result result = FileSearch.search(found, unsaved, pattern, stopped::get);
			ide.display().asyncExec(() -> {
				if(!ide.shell().isDisposed() && mine == searchGeneration && pane != null) {
					pane.show(req.query, result);
				}
			});
		}, "find-in-files");
		t.setDaemon(true);
		t.start();
	}
}
