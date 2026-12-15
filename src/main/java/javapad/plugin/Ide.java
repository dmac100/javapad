package javapad.plugin;

import java.io.File;
import java.util.List;
import java.util.function.Consumer;
import javapad.feature.git.engine.GitStatus;
import javapad.model.EclipseProject;
import javapad.ui.Icons;
import javapad.ui.Theme;
import javapad.ui.action.Automation;
import javapad.ui.action.FileActions;
import javapad.ui.action.ImportActions;
import javapad.ui.action.LaunchService;
import javapad.ui.action.NavigationActions;
import javapad.ui.action.RefactorActions;
import javapad.ui.action.SourceActions;
import javapad.ui.dialog.CommandDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.EditorTabs;
import javapad.ui.editor.Location;
import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.ConsolePane;
import javapad.ui.pane.ProblemsPane;
import javapad.ui.pane.ProjectTree;
import javapad.ui.pane.SideTabs;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

// The core IDE as the features see it: the window's services, the places
// features register their views, commands and editor contributions, and the
// events they can listen to. MainWindow implements this; features depend on
// this interface, not on the window.
public interface Ide {
	String SIDE = "side";
	String EDITOR = "editor";
	String BOTTOM = "bottom";

	Display display();

	Shell shell();

	Theme theme();

	EditorTabs editors();

	CodeAssist assist();

	ConsolePane console();

	ProblemsPane problems();

	BottomTabs bottomTabs();

	SideTabs sideTabs();

	// the folder a bottom or side pane is created in
	Composite bottomParent();

	Composite sideParent();

	ProjectTree projectTree();

	ProjectTree sourceTree();

	ProjectTree activeTree();

	EclipseProject project();

	File currentFile();

	NavigationActions navigation();

	ImportActions importActions();

	RefactorActions refactorActions();

	SourceActions sourceActions();

	FileActions files();

	LaunchService launch();

	Commands commands();

	Automation automation();

	PluginManager plugins();

	// every non-binary file under dir that the ignore rules let through (file dialog, search)
	void listFiles(File dir, List<File> out, javapad.model.GitIgnore ignore);

	boolean openProject(File dir);

	void open(Location location);

	void openLine(Location location);

	void openMatch(File file, int line, int column, int length);

	void error(String message);

	void showBottomTab(String name);

	void showBottomView(String id);

	void showSideView(String id);

	void updateBranch(GitStatus status);

	void refreshTrees();

	void setAcceleratorsEnabled(boolean on);

	AutoCloseable onProjectLoaded(Consumer<EclipseProject> listener);

	AutoCloseable onProjectRefreshed(Runnable listener);

	AutoCloseable onFileSaved(Runnable listener);

	AutoCloseable onActivate(Runnable listener);

	AutoCloseable onDispose(Runnable listener);

	AutoCloseable onTabOpened(Consumer<EditorTab> listener);

	AutoCloseable onRestyle(Runnable listener);

	AutoCloseable onBottomSelection(Consumer<String> viewId);

	// Registers a bottom view; closing the handle removes the tab and disposes the control.
	ViewHandle registerBottomView(String id, String title, Control control, boolean open, int showOrder, Runnable onShow);

	// As registerBottomView, with an icon for the tab; null for none.
	default ViewHandle registerBottomView(String id, String title, Control control, boolean open, int showOrder, Runnable onShow, Icons.Icon icon) {
		return registerBottomView(id, title, control, open, showOrder, onShow);
	}

	ViewHandle registerSideView(String id, String title, Control control, int showOrder);

	// As registerSideView, with an icon for the tab; null for none.
	default ViewHandle registerSideView(String id, String title, Control control, int showOrder, Icons.Icon icon) {
		return registerSideView(id, title, control, showOrder);
	}

	List<ViewEntry> views();

	void addViewListener(Consumer<ViewEntry> added, Consumer<ViewEntry> removed);

	AutoCloseable addEditorMenuItem(EditorMenuItem item);

	List<EditorMenuItem> editorMenuItems();

	AutoCloseable addTreeMenuItem(TreeMenuItem item);

	List<TreeMenuItem> treeMenuItems();

	// a whole (top-level) menu a feature fills itself, by menu name ("Git")
	AutoCloseable addMenuContribution(String menu, DynamicMenu contribution);

	List<DynamicMenu> menuContributions(String menu);

	// a cascade (the Git entry) in the sidebar trees' right-click menu
	AutoCloseable addTreeMenuContribution(DynamicMenu contribution);

	List<DynamicMenu> treeMenuContributions();

	// fired when a top-level dynamic menu (by name) appears or goes away
	void addMenuContributionListener(Consumer<String> added, Consumer<String> removed);

	// fired whenever the contributed editor or tree menu items change
	void addEditorMenuListener(Runnable changed);

	void addTreeMenuListener(Runnable changed);

	// the window's own operations, for the core commands and the automation
	void chooseProject();

	void runCommandDialog();

	void runFileDialog();

	void regenerateProject();

	void saveActive();

	void refreshAll();

	void find();

	void gotoLine();

	void contentAssist();

	void goToMatchingBracket();

	void withEditor(Consumer<EditorTab> action);

	void toggleEditorMaximized();

	void maximizeArea(String area);

	void minimizeArea(String area);

	void restoreLayout();

	boolean toolbarShown();

	void showToolbar(boolean shown);

	void showMinimap(boolean shown);

	void showWhitespace(boolean shown);

	void setWordWrap(boolean wrapped);

	void setDark(boolean dark);

	void chooseFont();

	void showProject();

	void showSources();

	void showOutline();

	void showJUnit();

	void showInSidebar();

	void editArguments();

	void runSelected();

	void format(EditorTab tab);

	void goToMethod();

	void selectProjectRoot();

	void showSourcesTree();

	CommandDialog commandDialog();

	void runCommand(String choice);

	void screenshot(String path);
}
