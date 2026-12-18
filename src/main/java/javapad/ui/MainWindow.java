package javapad.ui;

import javapad.plugin.Commands;
import javapad.plugin.DynamicMenu;
import javapad.plugin.EditorMenuItem;
import javapad.plugin.Ide;
import javapad.plugin.PluginManager;
import javapad.plugin.TreeMenuItem;
import javapad.plugin.ViewEntry;
import javapad.plugin.ViewHandle;
import javapad.feature.callhierarchy.CallHierarchyPlugin;
import javapad.feature.chat.ChatPlugin;
import javapad.feature.debugger.DebuggerPlugin;
import javapad.feature.git.GitPlugin;
import javapad.feature.junit.JUnitPlugin;
import javapad.feature.profiler.ProfilerPlugin;
import javapad.feature.search.SearchPlugin;
import javapad.feature.terminal.TerminalPlugin;
import javapad.ui.action.Automation;
import javapad.ui.action.LaunchService;
import javapad.ui.action.FileActions;
import javapad.ui.action.ImportActions;
import javapad.ui.action.MenuBuilder;
import javapad.ui.action.NavigationActions;
import javapad.ui.action.RefactorActions;
import javapad.ui.action.SourceActions;
import javapad.ui.dialog.Prompt;
import javapad.ui.dialog.CommandDialog;
import javapad.ui.dialog.CommandList;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.dialog.FindDialog;
import javapad.ui.dialog.FindInFilesDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.EditorMenu;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.EditorTabs;
import javapad.ui.editor.Location;
import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.OutlinePane;
import javapad.ui.pane.ProblemsPane;
import javapad.ui.pane.ProjectTree;
import javapad.ui.pane.SideTabs;
import javapad.ui.pane.ConsolePane;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javapad.lang.LibrarySource;
import javapad.feature.git.engine.GitStatus;
import javapad.model.EclipseProject;
import javapad.model.GitIgnore;
import javapad.model.Problem;
import javapad.run.LaunchSettings;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.ImageLoader;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.FontDialog;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.ToolBar;

public class MainWindow implements Ide {
	public final Display display;
	public final Shell shell;
	public final Theme theme;
	public final ProjectTree projectTree;
	public final ProjectTree sourceTree;
	final CTabFolder left;
	final SideTabs sideTabs;
	public final SideTabs.Tab projectTab;
	public final SideTabs.Tab sourceTab;
	public final SideTabs.Tab outlineTab;
	public final EditorTabs editors;
	public final ConsolePane console;
	final ProblemsPane problemsPane;
	final OutlinePane outlinePane;
	final CTabFolder bottom;
	public final BottomTabs bottomTabs;
	public final BottomTabs.Tab consoleTab;
	public final BottomTabs.Tab problemsTab;
	private final SashForm horizontal;
	private final SashForm vertical;
	private final ToolBar toolbar;
	private EclipseProject project;
	private LaunchSettings settings;
	private LaunchService launch;
	public FileActions files;
	final CodeAssist assist;
	public ImportActions importActions;
	public RefactorActions refactorActions;
	public SourceActions sourceActions;
	public NavigationActions navigation;
	private FindDialog findDialog;
	private FindDialog consoleFindDialog;
	private MenuBuilder menus;
	private PluginManager plugins;
	private GitPlugin gitPlugin;
	private Automation automation;
	private final Commands commandsReg = new Commands();
	private final List<ViewEntry> viewEntries = new ArrayList<ViewEntry>();
	private final List<Consumer<ViewEntry>> viewAddedListeners = new ArrayList<Consumer<ViewEntry>>();
	private final List<Consumer<ViewEntry>> viewRemovedListeners = new ArrayList<Consumer<ViewEntry>>();
	private final List<EditorMenuItem> editorMenuItemsList = new ArrayList<EditorMenuItem>();
	private final List<Runnable> editorMenuListeners = new ArrayList<Runnable>();
	private final List<TreeMenuItem> treeMenuItemsList = new ArrayList<TreeMenuItem>();
	private final Map<TreeMenuItem, AutoCloseable> treePalette = new LinkedHashMap<TreeMenuItem, AutoCloseable>();
	private final List<Runnable> treeMenuListeners = new ArrayList<Runnable>();
	private final Map<String, List<DynamicMenu>> menuContributions = new LinkedHashMap<String, List<DynamicMenu>>();
	private final List<DynamicMenu> treeMenuContributionsList = new ArrayList<DynamicMenu>();
	private final List<Consumer<String>> menuAddedListeners = new ArrayList<Consumer<String>>();
	private final List<Consumer<String>> menuRemovedListeners = new ArrayList<Consumer<String>>();
	private final List<Consumer<EclipseProject>> projectLoadedListeners = new ArrayList<Consumer<EclipseProject>>();
	private final List<Runnable> projectRefreshedListeners = new ArrayList<Runnable>();
	private final List<Runnable> fileSavedListeners = new ArrayList<Runnable>();
	private final List<Runnable> activateListeners = new ArrayList<Runnable>();
	private final List<Runnable> disposeListeners = new ArrayList<Runnable>();
	private final List<Runnable> restyleListeners = new ArrayList<Runnable>();
	private final List<Consumer<EditorTab>> tabListeners = new ArrayList<Consumer<EditorTab>>();
	private final List<Consumer<String>> bottomSelectionListeners = new ArrayList<Consumer<String>>();
	private CommandList lastCommands = new CommandList();
	private CommandList lastFiles = new CommandList();
	static final Set<String> BINARY = new HashSet<String>(Arrays.asList(
		"class", "jar", "zip", "gz", "png", "jpg", "jpeg", "gif", "bmp", "ico", "so", "dll", "exe", "pdf", "wav", "mp3",
		"ogg", "iso", "grp", "wad", "dylib", "o", "a", "tar", "7z"));

	public MainWindow(Display display) {
		this.display = display;
		theme = new Theme(display);
		assist = new CodeAssist(display);
		shell = new Shell(display);
		shell.setText("JavaPad");
		shell.setSize(1280, 800);
		shell.setLayout(new GridLayout(1, false));
		((GridLayout)shell.getLayout()).marginWidth = 0;
		((GridLayout)shell.getLayout()).marginHeight = 0;
		toolbar = new ToolBar(shell, SWT.FLAT);
		toolbar.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		horizontal = new SashForm(shell, SWT.HORIZONTAL);
		horizontal.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		left = new CTabFolder(horizontal, SWT.BORDER);
		projectTree = new ProjectTree(left, false);
		sourceTree = new ProjectTree(left, true);
		outlinePane = new OutlinePane(left, theme);
		sideTabs = new SideTabs(left, shell);
		projectTab = sideTabs.add("Project", projectTree.getControl(), Icons.Icon.PROJECT);
		sourceTab = sideTabs.add("Sources", sourceTree.getControl(), Icons.Icon.PACKAGE);
		outlineTab = sideTabs.add("Outline", outlinePane.getControl(), Icons.Icon.OUTLINE);
		projectTab.select();
		vertical = new SashForm(horizontal, SWT.VERTICAL);
		editors = new EditorTabs(vertical, theme);
		editors.setAssist(assist);
		navigation = new NavigationActions(shell, assist, loc -> openLine(loc), f -> editors.open(f), () -> project);
		navigation.setLibraryOpener(view -> openLibrary(view));
		editors.setNavigation(navigation);
		editors.setTabHook(tab -> tabOpened(tab));
		editors.setActiveHook(tab -> outlinePane.setEditor(tab));
		outlinePane.setOpener(l -> open(l));
		bottom = new CTabFolder(vertical, SWT.BORDER);
		bottom.setTabPosition(SWT.TOP);
		console = new ConsolePane(bottom, theme);
		problemsPane = new ProblemsPane(bottom);
		bottomTabs = new BottomTabs(bottom, shell);
		problemsTab = registerBottomView("problems", "Problems", problemsPane.getControl(), true, 40, null, Icons.Icon.PROBLEMS).bottomTab();
		consoleTab = registerBottomView("console", "Console", console.getControl(), true, 50, null, Icons.Icon.CONSOLE).bottomTab();
		left.addListener(SWT.Selection, e -> {
			if(sideTabs.selected() == outlineTab) {
				outlinePane.refresh();
			}
		});
		bottom.addListener(SWT.Selection, e -> {
			BottomTabs.Tab selected = bottomTabs.selected();
			if(selected != null) {
				for(Consumer<String> listener : bottomSelectionListeners) {
					listener.accept(selected.name);
				}
			}
		});
		bottomTabs.show(consoleTab);
		horizontal.setWeights(new int[] {20, 80});
		vertical.setWeights(new int[] {70, 30});
		windowControls(left, SIDE);
		windowControls(bottom, BOTTOM);
		editors.setWindowControls(controls(EDITOR));
		launch = new LaunchService(display, shell, editors, console, problemsPane, assist, bottomTabs, consoleTab, problemsTab, () -> currentFile(), () -> refreshSources(), m -> error(m));
		importActions = new ImportActions(shell, assist, () -> project);
		refactorActions = new RefactorActions(shell, assist, loc -> open(loc), () -> refreshTrees(), editors::tabFor);
		sourceActions = new SourceActions(shell, assist, importActions, loc -> open(loc));
		gitPlugin = new GitPlugin();
		plugins = new PluginManager(List.of(new CallHierarchyPlugin(), new ProfilerPlugin(), new SearchPlugin(), new DebuggerPlugin(), new JUnitPlugin(), new TerminalPlugin(), gitPlugin, new ChatPlugin()), m -> error(m));
		automation = new Automation(this);
		plugins.startAll(this);
		menus = new MenuBuilder(this);
		menus.addToolItems(toolbar);
		showToolbar(Theme.loadToolbar());
		files = new FileActions(shell, () -> project, () -> activeTree(), () -> sourceTab.selected(), () -> refreshTrees(), l -> open(l), m -> error(m), editors, () -> gitPlugin.repo(), () -> refreshAll());
		menus.buildMenus();
		editors.setCompileHook(() -> launch.runActive());
		projectTree.setMover((f, dir) -> files.moveInto(f, dir));
		sourceTree.setMover((f, dir) -> files.moveInto(f, dir));
		projectTree.setOpener(f -> open(new Location(f, 1, 1)));
		sourceTree.setOpener(f -> open(new Location(f, 1, 1)));
		editors.setProblemsHook(list -> markErrorFiles(list));
		console.setOpener(l -> openLine(l));
		problemsPane.setOpener(l -> open(l));
		problemsPane.setPreviewer(l -> {
			EditorTab tab = editors.open(l.file);
			if(tab != null) {
				tab.editor.highlightLine(l.line);
			}
		});
		console.setInputSink(s -> {
			launch.sendInput(s);
		});
		shell.addListener(SWT.Close, e -> e.doit = confirmExit());
		shell.addListener(SWT.Dispose, e -> {
			for(Runnable listener : disposeListeners) {
				listener.run();
			}
		});
		shell.addListener(SWT.Activate, e -> {
			for(Runnable listener : activateListeners) {
				listener.run();
			}
		});
		applyTheme();
	}

	public static final String SIDE = "side";
	public static final String EDITOR = "editor";
	public static final String BOTTOM = "bottom";
	private static final int COLLAPSED_WIDTH = 34;
	private String layoutArea;
	private boolean layoutMaximized;
	private int[] savedHorizontal;
	private int[] savedVertical;

	private void windowControls(CTabFolder folder, String area) {
		folder.setMaximizeVisible(true);
		folder.setMinimizeVisible(true);
		EditorTabs.styleButtons(folder);
		folder.addCTabFolder2Listener(controls(area));
	}

	private org.eclipse.swt.custom.CTabFolder2Adapter controls(String area) {
		return new org.eclipse.swt.custom.CTabFolder2Adapter() {
			public void maximize(org.eclipse.swt.custom.CTabFolderEvent e) {
				maximizeArea(area);
			}

			public void minimize(org.eclipse.swt.custom.CTabFolderEvent e) {
				minimizeArea(area);
			}

			public void restore(org.eclipse.swt.custom.CTabFolderEvent e) {
				restoreLayout();
			}
		};
	}

	public void toggleEditorMaximized() {
		if(layoutMaximized && EDITOR.equals(layoutArea)) {
			restoreLayout();
		} else {
			maximizeArea(EDITOR);
		}
	}

	// Gives one of the views (SIDE, EDITOR or BOTTOM) the whole window; the others are hidden.
	public void maximizeArea(String area) {
		restoreLayout();
		saveWeights();
		layoutArea = area;
		layoutMaximized = true;
		if(area.equals(SIDE)) {
			horizontal.setMaximizedControl(left);
		} else {
			horizontal.setMaximizedControl(vertical);
			vertical.setMaximizedControl(area.equals(EDITOR) ? editors.getControl() : bottom);
		}
		showLayoutState();
	}

	// Shrinks one of the views to its tab strip, so the others get its space.
	public void minimizeArea(String area) {
		restoreLayout();
		saveWeights();
		layoutArea = area;
		layoutMaximized = false;
		if(area.equals(SIDE)) {
			collapse(horizontal, 0, COLLAPSED_WIDTH, horizontal.getClientArea().width);
		} else {
			boolean editor = area.equals(EDITOR);
			int tab = (editor ? editors.folders().get(0) : bottom).getTabHeight() + 8;
			collapse(vertical, editor ? 0 : 1, tab, vertical.getClientArea().height);
		}
		showLayoutState();
	}

	public void restoreLayout() {
		horizontal.setMaximizedControl(null);
		vertical.setMaximizedControl(null);
		if(layoutArea != null && savedHorizontal != null) {
			horizontal.setWeights(savedHorizontal);
			vertical.setWeights(savedVertical);
		}
		layoutArea = null;
		showLayoutState();
	}

	private void saveWeights() {
		savedHorizontal = horizontal.getWeights();
		savedVertical = vertical.getWeights();
	}

	private static void collapse(SashForm form, int index, int pixels, int total) {
		int small = Math.max(1, Math.min(500, 1000 * pixels / Math.max(1, total)));
		int[] weights = {1000 - small, 1000 - small};
		weights[index] = small;
		form.setWeights(weights);
	}

	private void showLayoutState() {
		boolean max = layoutArea != null && layoutMaximized;
		boolean min = layoutArea != null && !layoutMaximized;
		left.setMaximized(max && SIDE.equals(layoutArea));
		left.setMinimized(min && SIDE.equals(layoutArea));
		bottom.setMaximized(max && BOTTOM.equals(layoutArea));
		bottom.setMinimized(min && BOTTOM.equals(layoutArea));
		editors.showWindowState(max && EDITOR.equals(layoutArea), min && EDITOR.equals(layoutArea));
		shell.layout(true, true);
	}

	public Shell getShell() {
		return shell;
	}

	void applyTheme() {
		editors.restyle();
		CTabFolder[] folders = {bottom, left};
		for(CTabFolder f : folders) {
			f.setBackground(theme.chrome);
			f.setForeground(theme.foreground);
			f.setSelectionBackground(f == left ? theme.sidebar : theme.background);
			f.setSelectionForeground(f == left ? theme.sidebarText : theme.foreground);
			EditorTabs.styleButtons(f);
		}
		EditorTabs.styleSash(horizontal);
		EditorTabs.styleSash(vertical);
		projectTree.restyle(theme);
		sourceTree.restyle(theme);
		outlinePane.restyle(theme);
		problemsPane.restyle(theme);
		console.restyle();
		for(Runnable listener : restyleListeners) {
			listener.run();
		}
		for(EditorTab tab : editors.tabs()) {
			tab.editor.restyle();
		}
	}

	public boolean toolbarShown() {
		return !((GridData)toolbar.getLayoutData()).exclude;
	}

	public void showToolbar(boolean shown) {
		toolbar.setVisible(shown);
		((GridData)toolbar.getLayoutData()).exclude = !shown;
		shell.layout(true, true);
		Theme.saveToolbar(shown);
	}

	// a new editor tab: its menu and maximize hook, then the features' per-tab wiring
	// (the committed text its changed lines are marked against, breakpoints, hover values)
	void tabOpened(EditorTab tab) {
		new EditorMenu(this).attach(tab);
		tab.editor.setMaximizeHook(() -> toggleEditorMaximized());
		for(Consumer<EditorTab> listener : tabListeners) {
			listener.accept(tab);
		}
	}

	public void showWhitespace(boolean shown) {
		theme.showWhitespace = shown;
		Theme.saveWhitespace(shown);
		for(EditorTab tab : editors.tabs()) {
			tab.editor.redrawWhitespace();
		}
	}

	public void showMinimap(boolean shown) {
		theme.showMinimap = shown;
		Theme.saveMinimap(shown);
		for(EditorTab tab : editors.tabs()) {
			tab.editor.showMinimap(shown);
		}
	}

	public void setWordWrap(boolean wrapped) {
		theme.wordWrap = wrapped;
		Theme.saveWordWrap(wrapped);
		for(EditorTab tab : editors.tabs()) {
			tab.editor.setWordWrap(wrapped);
		}
	}

	public void chooseFont() {
		FontDialog dialog = new FontDialog(shell);
		dialog.setFontList(theme.font.getFontData());
		FontData chosen = dialog.open();
		if(chosen == null) {
			return;
		}
		Font old = theme.changeFont(chosen);
		applyTheme();
		old.dispose();
	}

	public void updateBranch(GitStatus status) {
		projectTree.setBranch(status);
		sourceTree.setBranch(status);
	}

	public void setDark(boolean dark) {
		theme.use(dark);
		theme.savePreference();
		applyTheme();
	}

	public ProjectTree activeTree() {
		return sourceTab.selected() ? sourceTree : projectTree;
	}

	public void showProject() {
		sideTabs.show(projectTab);
	}

	public void showSources() {
		sideTabs.show(sourceTab);
	}

	public void showJUnit() {
		showSideView("junit");
	}

	// Shows the Outline tab, and parses the active file again in case it changed while the tab was closed.
	public void showOutline() {
		sideTabs.show(outlineTab);
		outlinePane.refresh();
	}

	void showSourcesOrProject(boolean sources) {
		if(sources) {
			showSources();
		} else {
			showProject();
		}
	}

	// One-off: select the file of the active editor in the sidebar, switching tab if this one does not list it.
	public void showInSidebar() {
		EditorTab tab = editors.active();
		if(tab == null || project == null) {
			return;
		}
		boolean sources = sourceTab.selected();
		ProjectTree first = sources ? sourceTree : projectTree;
		ProjectTree second = sources ? projectTree : sourceTree;
		if(first.reveal(tab.file)) {
			showSourcesOrProject(sources);
			return;
		}
		if(second.reveal(tab.file)) {
			showSourcesOrProject(!sources);
		}
	}

	// Picks up what changed outside the IDE: open files, the trees, the code analysis, and the git branch, status and history.
	public void refreshAll() {
		if(project == null) {
			return;
		}
		editors.reloadClean();
		refreshTrees();
		assist.setProject(project);
		for(Runnable listener : projectRefreshedListeners) {
			listener.run();
		}
	}

	public void refreshTrees() {
		projectTree.refresh();
		sourceTree.refresh();
	}

	public void chooseProject() {
		DirectoryDialog dd = new DirectoryDialog(shell);
		dd.setMessage("Select an Eclipse Java project folder");
		if(project != null) {
			dd.setFilterPath(project.root.getParent());
		}
		String dir = dd.open();
		if(dir != null) {
			openProject(new File(dir));
		}
	}

	public boolean openProject(File dir) {
		if(!confirmExit()) {
			return false;
		}
		try {
			project = EclipseProject.open(dir);
		} catch(Exception e) {
			e.printStackTrace();
			error("Cannot open project " + dir + ": " + e);
			return false;
		}
		loadProject();
		return true;
	}

	void loadProject() {
		editors.closeAll();
		assist.setProject(project);
		settings = new LaunchSettings(project.root);
		launch.setProject(project, settings);
		projectTree.setProject(project);
		sourceTree.setProject(project);
		console.setProject(project);
		problemsPane.setProject(project);
		problemsPane.setProblems(new ArrayList<Problem>());
		editors.setProblems(new ArrayList<Problem>());
		console.clear();
		shell.setText("JavaPad - " + project.name);
		for(Consumer<EclipseProject> listener : projectLoadedListeners) {
			listener.accept(project);
		}
		for(String w : project.warnings) {
			console.append("warning: " + w + "\n", true);
		}
		for(String n : project.notes) {
			console.append(n + "\n", false);
		}
		console.append("Opened " + project.name + ": " + project.sourceFolders.size() + " source folder(s), "
			+ project.libraries.size() + " classpath entries, output " + project.relative(project.outputFolder) + "\n", false);
	}

	public void regenerateProject() {
		if(project == null) {
			return;
		}
		String question = "Regenerate .project and .classpath for " + project.name + "?\nThe existing files will be overwritten.";
		if(!ConfirmDialog.confirm(shell, "Regenerate Project File", question) || !confirmExit()) {
			return;
		}
		try {
			project = EclipseProject.regenerate(project.root);
		} catch(Exception e) {
			e.printStackTrace();
			error("Cannot regenerate project files: " + e);
			return;
		}
		loadProject();
	}

	// Opens the file with the whole line selected.
	public void openLine(Location loc) {
		if(navigation != null) {
			navigation.visit(loc);
		}
		EditorTab tab = editors.open(loc.file);
		if(tab != null) {
			tab.editor.highlightLine(loc.line);
			tab.editor.getControl().setFocus();
		}
	}

	public void open(Location loc) {
		if(navigation != null) {
			navigation.visit(loc);
		}
		EditorTab tab = editors.open(loc.file);
		if(tab != null) {
			tab.editor.goTo(loc.line, loc.column);
		}
	}

	// shows library source or bytecode at the declaration that was asked for
	void openLibrary(LibrarySource.View view) {
		if(navigation != null) {
			navigation.visit(new Location(view.file, view.line, view.column));
		}
		EditorTab tab = editors.openLibrary(view.file);
		if(tab != null) {
			tab.editor.goTo(view.line, view.column);
		}
	}

	public void error(String message) {
		ConfirmDialog.message(shell, "Error", message, SWT.ICON_ERROR);
	}

	boolean confirmExit() {
		if(!editors.anyDirty()) {
			return true;
		}
		int answer = ConfirmDialog.ask(shell, "Save Modified Files", "Save modified files?");
		if(answer == SWT.CANCEL) {
			return false;
		}
		if(answer == SWT.YES) {
			return editors.saveAll();
		}
		return true;
	}

	public void saveActive() {
		EditorTab tab = editors.active();
		if(tab == null) {
			return;
		}
		try {
			tab.save();
		} catch(Exception e) {
			e.printStackTrace();
			error("Cannot save: " + e.getMessage());
			return;
		}
		for(Runnable listener : fileSavedListeners) {
			listener.run();
		}
		if(project != null && project.isSource(tab.file)) {
			launch.build(null);
		}
	}

	// opens a search result with the match selected
	public void openMatch(File file, int line, int column, int length) {
		if(navigation != null) {
			navigation.visit(new Location(file, line, column));
		}
		EditorTab tab = editors.open(file);
		if(tab != null) {
			tab.editor.goTo(line, column);
			StyledText t = tab.editor.getControl();
			int caret = t.getCaretOffset();
			t.setSelection(caret, Math.min(t.getCharCount(), caret + length));
			t.setFocus();
		}
	}

	public void find() {
		if(console.hasFocus()) {
			if(consoleFindDialog == null) {
				consoleFindDialog = new FindDialog(shell, console::getTextControl, false);
			}
			consoleFindDialog.open();
			return;
		}
		if(editors.active() == null) {
			return;
		}
		if(findDialog == null) {
			findDialog = new FindDialog(shell, () -> {
				EditorTab tab = editors.active();
				return tab == null ? null : tab.editor.getControl();
			});
		}
		findDialog.open();
	}

	public CommandDialog commandDialog() {
		CommandList all = new CommandList();
		for(EditorTab tab : editors.tabs()) {
			String path = project == null ? tab.file.getName() : project.relative(tab.file).replace(File.separatorChar, '/');
			all.add("Tab: " + path + (tab.isDirty() ? " *" : ""), () -> editors.show(tab));
		}
		all.addAll(commandsReg.palette());
		commandsReg.addDynamic(all);
		lastCommands = all;
		return new CommandDialog(shell, text -> all.find(text, 300));
	}

	// Ctrl+Shift+R: every file in the project, by path.
	CommandList fileList() {
		CommandList files = new CommandList();
		if(project != null) {
			List<File> found = new ArrayList<File>();
			listFiles(project.root, found, GitIgnore.of(project.root));
			for(File f : found) {
				files.add(fileLabel(project.relative(f).replace(File.separatorChar, '/')), () -> open(new Location(f, 1, 1)));
			}
		}
		return files;
	}

	// "Name.java - src/pkg": the base name first, then the folder
	static String fileLabel(String path) {
		int slash = path.lastIndexOf('/');
		return slash < 0 ? path : path.substring(slash + 1) + " - " + path.substring(0, slash);
	}

	CommandDialog fileDialog() {
		CommandList files = fileList();
		lastFiles = files;
		return new CommandDialog(shell, text -> files.find(text, 300), "Open File");
	}

	public void runFileDialog() {
		if(project == null) {
			error("Open a project first.");
			return;
		}
		String choice = fileDialog().open();
		if(choice != null) {
			lastFiles.run(choice);
		}
	}

	public void runCommandDialog() {
		String choice = commandDialog().open();
		if(choice != null) {
			lastCommands.run(choice);
		}
	}

	public void listFiles(File dir, List<File> out, GitIgnore ignore) {
		File[] children = dir.listFiles();
		if(children == null || out.size() > 50000) {
			return;
		}
		Arrays.sort(children);
		GitIgnore here = ignore.child(dir);
		File output = project.outputFolder == null ? null : project.outputFolder.getAbsoluteFile();
		for(File f : children) {
			if(f.isDirectory()) {
				if(!f.getName().startsWith(".") && !f.getAbsoluteFile().equals(output) && !here.ignored(f, true)) {
					listFiles(f, out, here);
				}
				continue;
			}
			if(here.ignored(f, false)) {
				continue;
			}
			String name = f.getName();
			int dot = name.lastIndexOf('.');
			String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
			if(!BINARY.contains(ext) && f.length() < 5000000) {
				out.add(f);
			}
		}
	}

	public void gotoLine() {
		EditorTab tab = editors.active();
		if(tab == null) {
			return;
		}
		String s = Prompt.ask(shell, "Go to Line", "Line number:", "");
		if(s == null) {
			return;
		}
		try {
			tab.editor.goTo(Integer.parseInt(s.trim()), 1);
		} catch(NumberFormatException e) {
			// not a line number: stay where we are
		}
	}

	public File currentFile() {
		EditorTab tab = editors.active();
		if(tab != null) {
			return tab.file;
		}
		return activeTree().selected();
	}

	public void runSelected() {
		launch.runFrom(activeTree().selected());
	}

	// Selection if there is one, else the whole file; only Java files have a formatter.
	public void format(EditorTab tab) {
		if(tab.file.getName().endsWith(".java")) {
			tab.editor.format();
		}
	}

	void refreshSources() {
		try {
			if(project.refreshSources()) {
				projectTree.setProject(project);
				sourceTree.setProject(project);
				assist.setProject(project);
				console.append("Updated project: " + project.sourceFolders.size() + " source folder(s), " + project.libraries.size() + " classpath entries\n", false);
			}
		} catch(Exception e) {
			e.printStackTrace();
			error("Cannot update .classpath: " + e);
		}
	}

	public void withEditor(Consumer<EditorTab> action) {
		EditorTab tab = editors.active();
		if(tab != null) {
			action.accept(tab);
		}
	}

	// Ctrl+O: picks a method of the active file by name and goes to it.
	public void goToMethod() {
		withEditor(t -> navigation.goToMember(t));
	}

	public void contentAssist() {
		EditorTab tab = editors.active();
		if(tab != null) {
			tab.editor.getControl().setFocus();
			tab.editor.triggerCompletion(true);
		}
	}

	// the files with errors get a mark in both sidebar trees
	void markErrorFiles(List<Problem> problems) {
		Set<File> files = new HashSet<File>();
		for(Problem p : problems) {
			if(p.error && !p.file.isEmpty()) {
				files.add(new File(p.file));
			}
		}
		projectTree.setErrorFiles(files);
		sourceTree.setErrorFiles(files);
	}

	public void goToMatchingBracket() {
		EditorTab tab = editors.active();
		if(tab != null) {
			tab.editor.goToMatchingBracket();
		}
	}

	public void editArguments() {
		File f = currentFile();
		String cls = project == null || f == null ? null : project.classNameOf(f);
		if(cls == null) {
			return;
		}
		String args = Prompt.ask(shell, "Program Arguments", cls + " arguments:", settings.getArgs(cls));
		if(args == null) {
			return;
		}
		String vm = Prompt.ask(shell, "VM Arguments", cls + " VM arguments:", settings.getVmArgs(cls));
		if(vm == null) {
			return;
		}
		settings.set(cls, args, vm);
	}

	public void screenshot(String path) {
		shell.forceActive();
		display.update();
		Rectangle b = shell.getBounds();
		Image image = new Image(display, b.width, b.height);
		GC gc = new GC(display);
		gc.copyArea(image, b.x, b.y);
		gc.dispose();
		ImageLoader loader = new ImageLoader();
		loader.data = new ImageData[] {image.getImageData()};
		loader.save(path, SWT.IMAGE_PNG);
		image.dispose();
	}

	public void automate() {
		automation.run();
	}

	// Used by Automation: shows one of the views by name (problems, console, call, history, chat, search at the bottom;
	// junit and outline in the sidebar); a closed one is reopened.
	public void showBottomTab(String name) {
		if(name.equals("outline")) {
			showOutline();
			return;
		}
		if(name.equals("junit")) {
			showSideView("junit");
			return;
		}
		showBottomView(name.equals("callhierarchy") ? "call" : name);
	}

	public void showSourcesTree() {
		showSources();
	}

	public void selectProjectRoot() {
		projectTree.selectRoot();
	}

	public void runCommand(String choice) {
		lastCommands.run(choice);
	}

	public EclipseProject project() {
		return project;
	}

	public Display display() {
		return display;
	}

	// ---- Ide: the core services and the features' registries ----

	public Theme theme() {
		return theme;
	}

	public EditorTabs editors() {
		return editors;
	}

	public CodeAssist assist() {
		return assist;
	}

	public ConsolePane console() {
		return console;
	}

	public ProblemsPane problems() {
		return problemsPane;
	}

	public BottomTabs bottomTabs() {
		return bottomTabs;
	}

	public SideTabs sideTabs() {
		return sideTabs;
	}

	public Composite bottomParent() {
		return bottom;
	}

	public Composite sideParent() {
		return left;
	}

	public ProjectTree projectTree() {
		return projectTree;
	}

	public ProjectTree sourceTree() {
		return sourceTree;
	}

	public NavigationActions navigation() {
		return navigation;
	}

	public ImportActions importActions() {
		return importActions;
	}

	public RefactorActions refactorActions() {
		return refactorActions;
	}

	public SourceActions sourceActions() {
		return sourceActions;
	}

	public FileActions files() {
		return files;
	}

	public LaunchService launch() {
		return launch;
	}

	public Commands commands() {
		return commandsReg;
	}

	public Automation automation() {
		return automation;
	}

	public PluginManager plugins() {
		return plugins;
	}

	public Shell shell() {
		return shell;
	}

	public void setAcceleratorsEnabled(boolean on) {
		if(menus != null) {
			menus.setAccelerators(on);
		}
	}

	public AutoCloseable onProjectLoaded(Consumer<EclipseProject> listener) {
		projectLoadedListeners.add(listener);
		return () -> projectLoadedListeners.remove(listener);
	}

	public AutoCloseable onProjectRefreshed(Runnable listener) {
		projectRefreshedListeners.add(listener);
		return () -> projectRefreshedListeners.remove(listener);
	}

	public AutoCloseable onFileSaved(Runnable listener) {
		fileSavedListeners.add(listener);
		return () -> fileSavedListeners.remove(listener);
	}

	public AutoCloseable onActivate(Runnable listener) {
		activateListeners.add(listener);
		return () -> activateListeners.remove(listener);
	}

	public AutoCloseable onDispose(Runnable listener) {
		disposeListeners.add(listener);
		return () -> disposeListeners.remove(listener);
	}

	public AutoCloseable onTabOpened(Consumer<EditorTab> listener) {
		tabListeners.add(listener);
		return () -> tabListeners.remove(listener);
	}

	public AutoCloseable onRestyle(Runnable listener) {
		restyleListeners.add(listener);
		return () -> restyleListeners.remove(listener);
	}

	public AutoCloseable onBottomSelection(Consumer<String> listener) {
		bottomSelectionListeners.add(listener);
		return () -> bottomSelectionListeners.remove(listener);
	}

	public ViewHandle registerBottomView(String id, String title, Control control, boolean open, int showOrder, Runnable onShow) {
		return registerBottomView(id, title, control, open, showOrder, onShow, null);
	}

	public ViewHandle registerBottomView(String id, String title, Control control, boolean open, int showOrder, Runnable onShow, Icons.Icon icon) {
		BottomTabs.Tab tab = bottomTabs.add(id, title, control, open, icon);
		ViewEntry entry = new ViewEntry(id, title, false, showOrder, onShow, control);
		entry.bottomTab = tab;
		viewEntries.add(entry);
		for(Consumer<ViewEntry> listener : viewAddedListeners) {
			listener.accept(entry);
		}
		return new ViewHandle() {
			public BottomTabs.Tab bottomTab() {
				return tab;
			}

			public SideTabs.Tab sideTab() {
				return null;
			}

			public void close() {
				if(viewEntries.remove(entry)) {
					bottomTabs.remove(tab);
					control.dispose();
					for(Consumer<ViewEntry> listener : viewRemovedListeners) {
						listener.accept(entry);
					}
				}
			}
		};
	}

	public ViewHandle registerSideView(String id, String title, Control control, int showOrder) {
		return registerSideView(id, title, control, showOrder, null);
	}

	public ViewHandle registerSideView(String id, String title, Control control, int showOrder, Icons.Icon icon) {
		SideTabs.Tab tab = sideTabs.add(title, control, icon);
		ViewEntry entry = new ViewEntry(id, title, true, showOrder, null, control);
		entry.sideTab = tab;
		viewEntries.add(entry);
		for(Consumer<ViewEntry> listener : viewAddedListeners) {
			listener.accept(entry);
		}
		return new ViewHandle() {
			public BottomTabs.Tab bottomTab() {
				return null;
			}

			public SideTabs.Tab sideTab() {
				return tab;
			}

			public void close() {
				if(viewEntries.remove(entry)) {
					sideTabs.remove(tab);
					control.dispose();
					for(Consumer<ViewEntry> listener : viewRemovedListeners) {
						listener.accept(entry);
					}
				}
			}
		};
	}

	public List<ViewEntry> views() {
		return new ArrayList<ViewEntry>(viewEntries);
	}

	public void addViewListener(Consumer<ViewEntry> added, Consumer<ViewEntry> removed) {
		viewAddedListeners.add(added);
		viewRemovedListeners.add(removed);
	}

	public void showBottomView(String id) {
		for(ViewEntry entry : viewEntries) {
			if(!entry.side && entry.id.equals(id)) {
				bottomTabs.show(entry.bottomTab);
				if(entry.onShow != null) {
					entry.onShow.run();
				}
				return;
			}
		}
	}

	public void showSideView(String id) {
		for(ViewEntry entry : viewEntries) {
			if(entry.side && entry.id.equals(id)) {
				sideTabs.show(entry.sideTab);
				if(entry.onShow != null) {
					entry.onShow.run();
				}
				return;
			}
		}
	}

	public AutoCloseable addEditorMenuItem(EditorMenuItem item) {
		editorMenuItemsList.add(item);
		fireEditorMenuChanged();
		return () -> {
			editorMenuItemsList.remove(item);
			fireEditorMenuChanged();
		};
	}

	public List<EditorMenuItem> editorMenuItems() {
		return new ArrayList<EditorMenuItem>(editorMenuItemsList);
	}

	// contributed editor items changed: re-attach the menus of the open editors
	private void fireEditorMenuChanged() {
		for(Runnable listener : editorMenuListeners) {
			listener.run();
		}
		for(EditorTab tab : editors.tabs()) {
			new EditorMenu(this).attach(tab);
		}
	}

	public AutoCloseable addTreeMenuItem(TreeMenuItem item) {
		treeMenuItemsList.add(item);
		if(!item.separator) {
			// the sidebar menu's items are in the Ctrl+3 list too, as they were when the menu was built by hand
			treePalette.put(item, commandsReg.registerPalette("Sidebar > " + item.text, item.action));
		}
		fireTreeMenuChanged();
		return () -> {
			AutoCloseable palette = treePalette.remove(item);
			if(palette != null) {
				try {
					palette.close();
				} catch(Exception e) {
					e.printStackTrace();
				}
			}
			treeMenuItemsList.remove(item);
			fireTreeMenuChanged();
		};
	}

	public List<TreeMenuItem> treeMenuItems() {
		return new ArrayList<TreeMenuItem>(treeMenuItemsList);
	}

	private void fireTreeMenuChanged() {
		for(Runnable listener : treeMenuListeners) {
			listener.run();
		}
	}

	public AutoCloseable addMenuContribution(String menu, DynamicMenu contribution) {
		menuContributions.computeIfAbsent(menu, m -> new ArrayList<DynamicMenu>()).add(contribution);
		for(Consumer<String> listener : menuAddedListeners) {
			listener.accept(menu);
		}
		return () -> {
			List<DynamicMenu> list = menuContributions.get(menu);
			if(list != null && list.remove(contribution)) {
				for(Consumer<String> listener : menuRemovedListeners) {
					listener.accept(menu);
				}
			}
		};
	}

	public List<DynamicMenu> menuContributions(String menu) {
		List<DynamicMenu> list = menuContributions.get(menu);
		return list == null ? new ArrayList<DynamicMenu>() : new ArrayList<DynamicMenu>(list);
	}

	public AutoCloseable addTreeMenuContribution(DynamicMenu contribution) {
		treeMenuContributionsList.add(contribution);
		fireTreeMenuChanged();
		return () -> {
			treeMenuContributionsList.remove(contribution);
			fireTreeMenuChanged();
		};
	}

	public List<DynamicMenu> treeMenuContributions() {
		return new ArrayList<DynamicMenu>(treeMenuContributionsList);
	}

	public void addMenuContributionListener(Consumer<String> added, Consumer<String> removed) {
		menuAddedListeners.add(added);
		menuRemovedListeners.add(removed);
	}

	public void addEditorMenuListener(Runnable changed) {
		editorMenuListeners.add(changed);
	}

	public void addTreeMenuListener(Runnable changed) {
		treeMenuListeners.add(changed);
	}
}
