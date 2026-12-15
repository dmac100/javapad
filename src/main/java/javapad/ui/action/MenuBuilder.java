package javapad.ui.action;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javapad.plugin.CommandSpec;
import javapad.plugin.Commands;
import javapad.plugin.DynamicMenu;
import javapad.plugin.Ide;
import javapad.plugin.TreeMenuItem;
import javapad.plugin.ViewEntry;
import javapad.ui.Icons;
import javapad.ui.dialog.CommandList;
import javapad.lang.LineEndings;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;

// The menu bar, the toolbar and the sidebar tree menu, rendered from the
// command registry: the core commands are registered here, the features'
// commands by their plugins, and View > Show from the registered views.
// Registering or unregistering a command (a feature starting or stopping)
// adds or removes its menu and toolbar items to match.
public class MenuBuilder {
	private static final String[] TOP_ORDER = {"File", "Edit", "View", "Source", "Refactor", "Navigate", "Git", "Run"};

	private final Ide w;
	private final Map<String, MenuItem> menuItems = new LinkedHashMap<String, MenuItem>();
	private final Map<String, CommandSpec> menuSpecs = new LinkedHashMap<String, CommandSpec>();
	private final Map<String, ToolItem> toolItems = new LinkedHashMap<String, ToolItem>();
	private final Map<String, CommandSpec> toolSpecs = new LinkedHashMap<String, CommandSpec>();
	private final Map<String, Menu> menusByName = new LinkedHashMap<String, Menu>();
	private final Map<String, MenuItem> topItems = new LinkedHashMap<String, MenuItem>();
	private final Map<Menu, String> menuNames = new LinkedHashMap<Menu, String>();
	private final Map<String, MenuItem> showItems = new LinkedHashMap<String, MenuItem>();
	private final Map<String, Integer> showOrders = new LinkedHashMap<String, Integer>();
	private final Map<String, AutoCloseable> showPalette = new LinkedHashMap<String, AutoCloseable>();
	private final List<MenuItem> accelerated = new ArrayList<MenuItem>();
	private final List<Integer> accelerators = new ArrayList<Integer>();
	private Menu bar;
	private Menu showMenu;
	private Menu treeMenu;
	private ToolBar toolbar;
	private ToolItem stopItem;
	private boolean built;

	public MenuBuilder(Ide window) {
		this.w = window;
		registerCore();
		w.commands().addListener(new Commands.Listener() {
			public void added(CommandSpec spec) {
				if(!built) {
					return;
				}
				if(spec.menu != null) {
					Menu menu = menusByName.get(spec.menu);
					if(menu == null) {
						menu = createTopMenu(spec.menu);
						renderSpecs(spec.menu, menu);
						buildDynamic(spec.menu, menu);
					} else {
						createMenuItem(spec, menu, insertIndex(spec));
					}
				}
				if(spec.toolbarOrder > 0 && toolbar != null) {
					createToolItem(spec, toolInsertIndex(spec));
				}
			}

			public void removed(CommandSpec spec) {
				if(!built) {
					return;
				}
				MenuItem mi = menuItems.remove(spec.id);
				menuSpecs.remove(spec.id);
				if(mi != null && !mi.isDisposed()) {
					mi.dispose();
				}
				ToolItem ti = toolItems.remove(spec.id);
				toolSpecs.remove(spec.id);
				if(ti != null && !ti.isDisposed()) {
					ti.dispose();
				}
				if(spec.id.equals("core.stop")) {
					stopItem = null;
					w.launch().setStopItem(null);
				}
				if(spec.menu != null && w.commands().forMenu(spec.menu).isEmpty() && w.menuContributions(spec.menu).isEmpty()) {
					disposeTopMenu(spec.menu);
				}
			}
		});
		w.addMenuContributionListener(name -> {
			if(built && menusByName.get(name) == null) {
				Menu menu = createTopMenu(name);
				renderSpecs(name, menu);
				buildDynamic(name, menu);
			}
		}, name -> {
			if(!built) {
				return;
			}
			Menu menu = menusByName.get(name);
			if(menu == null) {
				return;
			}
			if(w.commands().forMenu(name).isEmpty()) {
				disposeTopMenu(name);
			} else {
				clearMenu(menu);
				renderSpecs(name, menu);
				buildDynamic(name, menu);
			}
		});
		w.addViewListener(entry -> {
			if(built && showMenu != null) {
				createShowItem(entry);
			}
		}, entry -> {
			MenuItem mi = showItems.remove(entry.id);
			showOrders.remove(entry.id);
			if(mi != null && !mi.isDisposed()) {
				mi.dispose();
			}
			AutoCloseable palette = showPalette.remove(entry.id);
			if(palette != null) {
				try {
					palette.close();
				} catch(Exception e) {
					e.printStackTrace();
				}
			}
		});
		w.addTreeMenuListener(() -> {
			if(built && treeMenu != null) {
				clearMenu(treeMenu);
				renderTreeMenu(treeMenu);
			}
		});
	}

	public CommandList commands() {
		return w.commands().palette();
	}

	// The core commands, in their menus' order; the features' commands (Run > Profile, the Git menu, ...)
	// are registered by their plugins and land at their order positions here. The menus follow Eclipse's
	// arrangement: Source holds editing and generation, Refactor the transformations of existing code.
	private void registerCore() {
		Consumer<CommandSpec> reg = spec -> w.commands().register(spec);
		registerFile(reg);
		registerEdit(reg);
		registerView(reg);
		registerSource(reg);
		registerRefactor(reg);
		registerNavigate(reg);
		registerRun(reg);
		w.addTreeMenuItem(new TreeMenuItem("", "Run", 10, () -> w.runSelected()));
		w.addTreeMenuItem(new TreeMenuItem("", "New File...", 30, () -> w.files().newFile()));
		w.addTreeMenuItem(new TreeMenuItem("", "New Folder...", 40, () -> w.files().newFolder()));
		w.addTreeMenuItem(new TreeMenuItem("", "Rename / Move...", 50, () -> w.files().renameSelected()));
		w.addTreeMenuItem(new TreeMenuItem("", "Delete", 60, () -> w.files().deleteSelected()));
		w.addTreeMenuItem(new TreeMenuItem("", "Refresh", 70, () -> w.refreshAll()));
	}

	private void registerFile(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.openProject", "Open Project...").menu("File", 10).accelerator(SWT.MOD1 | SWT.ALT | 'O').icon(Icons.Icon.FOLDER, 10).action(() -> w.chooseProject()));
		reg.accept(new CommandSpec("core.runCommand", "Run Command...").menu("File", 20).accelerator(SWT.MOD1 | '3').action(() -> w.runCommandDialog()));
		reg.accept(new CommandSpec("core.openFile", "Open File...").menu("File", 30).accelerator(SWT.MOD1 | SWT.SHIFT | 'R').action(() -> w.runFileDialog()));
		reg.accept(new CommandSpec("core.regenerate", "Regenerate Project File...").menu("File", 40).action(() -> w.regenerateProject()));
		reg.accept(new CommandSpec("core.save", "Save").menu("File", 50).accelerator(SWT.MOD1 | 'S').action(() -> w.saveActive()));
		reg.accept(new CommandSpec("core.saveAll", "Save All").menu("File", 60).accelerator(SWT.MOD1 | SWT.SHIFT | 'S').icon(Icons.Icon.SAVE, 20).action(() -> w.editors().saveAll()));
		reg.accept(new CommandSpec("core.closeTab", "Close Tab").menu("File", 70).accelerator(SWT.MOD1 | 'W').action(() -> w.editors().closeActive()));
		reg.accept(new CommandSpec("core.refresh", "Refresh").menu("File", 80).accelerator(SWT.F5).action(() -> w.refreshAll()));
		reg.accept(new CommandSpec("core.exit", "Exit").menu("File", 90).action(() -> w.shell().close()));
	}

	private void registerEdit(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.find", "Find...").menu("Edit", 10).accelerator(SWT.MOD1 | 'F').action(() -> w.find()));
		reg.accept(new CommandSpec("core.quickFix", "Quick Fix").menu("Edit", 20).accelerator(SWT.MOD1 | '1').action(() -> w.withEditor(t -> w.importActions().quickFix(t))));
		reg.accept(new CommandSpec("core.gotoLine", "Go to Line...").menu("Edit", 30).accelerator(SWT.MOD1 | 'L').action(() -> w.gotoLine()));
		reg.accept(new CommandSpec("core.contentAssist", "Content Assist").menu("Edit", 40).action(() -> w.contentAssist()));
		reg.accept(new CommandSpec("core.matchingBracket", "Go to Matching Bracket").menu("Edit", 50).accelerator(SWT.MOD1 | SWT.SHIFT | 'P').action(() -> w.goToMatchingBracket()));
		// Alt+Shift+Up and Alt+Shift+Down are handled by the editor itself
		reg.accept(new CommandSpec("core.expandSelection", "Expand Selection").menu("Edit", 60).action(() -> w.withEditor(t -> t.editor.expandSelection())));
		reg.accept(new CommandSpec("core.shrinkSelection", "Shrink Selection").menu("Edit", 70).action(() -> w.withEditor(t -> t.editor.shrinkSelection())));
		// no commands for adding cursors above/below: the editor keys (Ctrl+Shift+Up/Down) and Ctrl+click run them
	}

	private void registerView(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.darkMode", "Dark Mode").menu("View", 10).check(() -> w.theme().dark, on -> w.setDark(on)));
		// no menu items: the tab strip's buttons (and Ctrl+M for the editor) run these, and the command list has them
		reg.accept(new CommandSpec("core.maximizeEditor", "Maximize / Restore Editor").palette("View > Maximize / Restore Editor").action(() -> w.toggleEditorMaximized()));
		reg.accept(new CommandSpec("core.maximizeSide", "Maximize Side View").palette("View > Maximize Side View").action(() -> w.maximizeArea(Ide.SIDE)));
		reg.accept(new CommandSpec("core.maximizeBottom", "Maximize Bottom View").palette("View > Maximize Bottom View").action(() -> w.maximizeArea(Ide.BOTTOM)));
		reg.accept(new CommandSpec("core.minimizeSide", "Minimize Side View").palette("View > Minimize Side View").action(() -> w.minimizeArea(Ide.SIDE)));
		reg.accept(new CommandSpec("core.minimizeBottom", "Minimize Bottom View").palette("View > Minimize Bottom View").action(() -> w.minimizeArea(Ide.BOTTOM)));
		reg.accept(new CommandSpec("core.restoreLayout", "Restore Layout").palette("View > Restore Layout").action(() -> w.restoreLayout()));
		reg.accept(CommandSpec.separator("core.viewSeparator", "View", 80));
		reg.accept(new CommandSpec("core.showToolbar", "Show Toolbar").menu("View", 90).check(() -> w.toolbarShown(), on -> w.showToolbar(on)));
		reg.accept(new CommandSpec("core.showMinimap", "Show Minimap").menu("View", 100).check(() -> w.theme().showMinimap, on -> w.showMinimap(on)));
		reg.accept(new CommandSpec("core.showWhitespace", "Show Whitespace").menu("View", 110).check(() -> w.theme().showWhitespace, on -> w.showWhitespace(on)));
		reg.accept(new CommandSpec("core.wordWrap", "Word Wrap").menu("View", 120).check(() -> w.theme().wordWrap, on -> w.setWordWrap(on)));
		reg.accept(new CommandSpec("core.editorFont", "Editor Font...").menu("View", 130).action(() -> w.chooseFont()));
		// rendered as the Show cascade of registered views, not a plain item
		CommandSpec show = new CommandSpec("view.show", "Show").menu("View", 140).noPalette();
		reg.accept(show);
	}

	private void registerSource(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.toggleComment", "Toggle Comment").menu("Source", 10).accelerator(SWT.MOD1 | '/').action(() -> w.withEditor(t -> w.sourceActions().toggleComment(t))));
		reg.accept(new CommandSpec("core.addBlockComment", "Add Block Comment").menu("Source", 20).accelerator(SWT.MOD1 | SWT.SHIFT | '/').action(() -> w.withEditor(t -> w.sourceActions().addBlockComment(t))));
		reg.accept(new CommandSpec("core.removeBlockComment", "Remove Block Comment").menu("Source", 30).accelerator(SWT.MOD1 | SWT.SHIFT | '\\').action(() -> w.withEditor(t -> w.sourceActions().removeBlockComment(t))));
		reg.accept(new CommandSpec("core.elementComment", "Generate Element Comment").menu("Source", 40).accelerator(SWT.ALT | SWT.SHIFT | 'J').action(() -> w.withEditor(t -> w.sourceActions().elementComment(t))));
		reg.accept(CommandSpec.separator("core.sourceSeparator1", "Source", 50));
		reg.accept(new CommandSpec("core.shiftRight", "Shift Right").menu("Source", 60).action(() -> w.withEditor(t -> w.sourceActions().shiftRight(t))));
		reg.accept(new CommandSpec("core.shiftLeft", "Shift Left").menu("Source", 70).action(() -> w.withEditor(t -> w.sourceActions().shiftLeft(t))));
		reg.accept(new CommandSpec("core.correctIndentation", "Correct Indentation").menu("Source", 80).accelerator(SWT.MOD1 | 'I').action(() -> w.withEditor(t -> w.sourceActions().correctIndentation(t))));
		reg.accept(new CommandSpec("core.format", "Format").menu("Source", 90).accelerator(SWT.MOD1 | SWT.SHIFT | 'F').action(() -> w.withEditor(t -> w.format(t))));
		reg.accept(new CommandSpec("core.formatElement", "Format Element").menu("Source", 100).action(() -> w.withEditor(t -> w.sourceActions().formatElement(t))));
		reg.accept(CommandSpec.separator("core.sourceSeparator2", "Source", 110));
		reg.accept(new CommandSpec("core.addImport", "Add Import").menu("Source", 120).accelerator(SWT.MOD1 | SWT.SHIFT | 'M').action(() -> w.withEditor(t -> w.importActions().addImport(t))));
		reg.accept(new CommandSpec("core.organizeImports", "Organize Imports").menu("Source", 130).accelerator(SWT.MOD1 | SWT.SHIFT | 'O').action(() -> w.withEditor(t -> w.importActions().organize(t))));
		reg.accept(new CommandSpec("core.sortMembers", "Sort Members").menu("Source", 140).action(() -> w.withEditor(t -> w.sourceActions().sortMembers(t))));
		reg.accept(new CommandSpec("core.cleanUp", "Clean Up").menu("Source", 150).action(() -> w.withEditor(t -> w.sourceActions().cleanUp(t))));
		reg.accept(CommandSpec.separator("core.sourceSeparator3", "Source", 160));
		reg.accept(new CommandSpec("core.generateGettersSetters", "Generate Getters and Setters...").menu("Source", 170).action(() -> w.withEditor(t -> w.sourceActions().generateGettersAndSetters(t))));
		reg.accept(new CommandSpec("core.generateConstructorFields", "Generate Constructor using Fields...").menu("Source", 180).action(() -> w.withEditor(t -> w.sourceActions().generateConstructorUsingFields(t))));
		reg.accept(new CommandSpec("core.addConstructorSuper", "Add Constructor from Superclass...").menu("Source", 190).action(() -> w.withEditor(t -> w.sourceActions().addConstructorFromSuperclass(t))));
		reg.accept(new CommandSpec("core.overrideMethods", "Override/Implement Methods...").menu("Source", 200).action(() -> w.withEditor(t -> w.sourceActions().overrideMethods(t))));
		reg.accept(new CommandSpec("core.generateDelegates", "Generate Delegate Methods...").menu("Source", 210).action(() -> w.withEditor(t -> w.sourceActions().delegateMethods(t))));
		reg.accept(new CommandSpec("core.generateHashEquals", "Generate hashCode() and equals()...").menu("Source", 220).action(() -> w.withEditor(t -> w.sourceActions().generateHashCodeAndEquals(t))));
		reg.accept(new CommandSpec("core.generateToString", "Generate toString()...").menu("Source", 230).action(() -> w.withEditor(t -> w.sourceActions().generateToString(t))));
		reg.accept(CommandSpec.separator("core.sourceSeparator4", "Source", 240));
		reg.accept(new CommandSpec("core.surroundWith", "Surround With...").menu("Source", 250).accelerator(SWT.ALT | SWT.SHIFT | 'Z').action(() -> w.withEditor(t -> w.sourceActions().surroundWith(t))));
		reg.accept(new CommandSpec("core.externalizeStrings", "Externalize Strings...").menu("Source", 252).action(() -> w.withEditor(t -> w.sourceActions().externalizeStrings(t))));
		reg.accept(new CommandSpec("core.findBrokenStrings", "Find Broken Externalized Strings").menu("Source", 254).action(() -> w.withEditor(t -> w.sourceActions().findBrokenExternalizedStrings(t))));
		reg.accept(CommandSpec.separator("core.sourceSeparator5", "Source", 260));
		reg.accept(new CommandSpec("core.spacesToTabs", "Convert Spaces to Tabs").menu("Source", 270).action(() -> w.withEditor(t -> t.editor.convertIndent(true))));
		reg.accept(new CommandSpec("core.tabsToSpaces", "Convert Tabs to Spaces").menu("Source", 280).action(() -> w.withEditor(t -> t.editor.convertIndent(false))));
		reg.accept(new CommandSpec("core.endingsUnix", "Convert Line Endings to Unix (LF)").menu("Source", 290).action(() -> w.withEditor(t -> t.editor.convertLineEndings(LineEndings.UNIX))));
		reg.accept(new CommandSpec("core.endingsWindows", "Convert Line Endings to Windows (CRLF)").menu("Source", 300).action(() -> w.withEditor(t -> t.editor.convertLineEndings(LineEndings.WINDOWS))));
	}

	private void registerRefactor(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.rename", "Rename").menu("Refactor", 10).accelerator(SWT.ALT | SWT.SHIFT | 'R').action(() -> w.withEditor(t -> w.refactorActions().rename(t))));
		reg.accept(new CommandSpec("core.assignLocal", "Extract Local Variable").menu("Refactor", 20).accelerator(SWT.SHIFT | SWT.CTRL | 'L').action(() -> w.withEditor(t -> w.refactorActions().assignToLocal(t))));
		reg.accept(new CommandSpec("core.extractMethod", "Extract Method...").menu("Refactor", 30).accelerator(SWT.ALT | SWT.SHIFT | 'M').action(() -> w.withEditor(t -> w.refactorActions().extractMethod(t))));
		reg.accept(new CommandSpec("core.extractConstant", "Extract Constant...").menu("Refactor", 40).action(() -> w.withEditor(t -> w.refactorActions().extractConstant(t))));
		reg.accept(new CommandSpec("core.inline", "Inline Local Variable").menu("Refactor", 50).accelerator(SWT.ALT | SWT.SHIFT | 'I').action(() -> w.withEditor(t -> w.refactorActions().inline(t))));
		reg.accept(new CommandSpec("core.convertToField", "Convert Local Variable to Field").menu("Refactor", 60).action(() -> w.withEditor(t -> w.refactorActions().convertToField(t))));
		reg.accept(new CommandSpec("core.encapsulateField", "Encapsulate Field").menu("Refactor", 70).action(() -> w.withEditor(t -> w.refactorActions().encapsulateField(t))));
		reg.accept(new CommandSpec("core.introduceParameter", "Introduce Parameter...").menu("Refactor", 80).action(() -> w.withEditor(t -> w.refactorActions().introduceParameter(t))));
		reg.accept(CommandSpec.separator("core.refactorSeparator", "Refactor", 85));
		reg.accept(new CommandSpec("core.addStaticImport", "Add Static Import").menu("Refactor", 90).accelerator(SWT.MOD1 | SWT.ALT | 'M').action(() -> w.withEditor(t -> w.refactorActions().addStaticImport(t))));
		reg.accept(CommandSpec.separator("core.refactorSeparator2", "Refactor", 95));
		reg.accept(new CommandSpec("core.pullUp", "Pull Up...").menu("Refactor", 100).action(() -> w.withEditor(t -> w.refactorActions().pullUp(t))));
		reg.accept(new CommandSpec("core.pushDown", "Push Down...").menu("Refactor", 110).action(() -> w.withEditor(t -> w.refactorActions().pushDown(t))));
		reg.accept(new CommandSpec("core.extractSuperclass", "Extract Superclass...").menu("Refactor", 120).action(() -> w.withEditor(t -> w.refactorActions().extractSuperclass(t))));
		reg.accept(new CommandSpec("core.extractInterface", "Extract Interface...").menu("Refactor", 130).action(() -> w.withEditor(t -> w.refactorActions().extractInterface(t))));
		reg.accept(new CommandSpec("core.extractClass", "Extract Class...").menu("Refactor", 140).action(() -> w.withEditor(t -> w.refactorActions().extractClass(t))));
		reg.accept(new CommandSpec("core.generalizeType", "Generalize Declared Type...").menu("Refactor", 150).action(() -> w.withEditor(t -> w.refactorActions().generalizeDeclaredType(t))));
		reg.accept(new CommandSpec("core.convertAnonymous", "Convert Anonymous Class to Nested...").menu("Refactor", 160).action(() -> w.withEditor(t -> w.refactorActions().convertAnonymousClass(t))));
		reg.accept(new CommandSpec("core.moveType", "Move Type to New File").menu("Refactor", 170).action(() -> w.withEditor(t -> w.refactorActions().moveTypeToNewFile(t))));
	}

	private void registerNavigate(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.showInSidebar", "Show Current File in Sidebar").menu("Navigate", 10).accelerator(SWT.MOD1 | SWT.ALT | 'W').icon(Icons.Icon.SIDEBAR, 30).action(() -> w.showInSidebar()));
		reg.accept(new CommandSpec("core.gotoMethod", "Go to Method in File...").menu("Navigate", 20).accelerator(SWT.MOD1 | 'O').action(() -> w.goToMethod()));
		reg.accept(new CommandSpec("core.openDeclaration", "Open Declaration").menu("Navigate", 30).accelerator(SWT.F3).action(() -> w.withEditor(t -> w.navigation().openDeclaration(t, t.editor.getControl().getCaretOffset()))));
		reg.accept(new CommandSpec("core.openImplementation", "Open Implementation").menu("Navigate", 40).accelerator(SWT.MOD1 | 'T').action(() -> w.withEditor(t -> w.navigation().openImplementation(t, t.editor.getControl().getCaretOffset()))));
		reg.accept(new CommandSpec("core.back", "Back").menu("Navigate", 50).accelerator(SWT.ALT | SWT.ARROW_LEFT).action(() -> w.navigation().back()));
		reg.accept(new CommandSpec("core.forward", "Forward").menu("Navigate", 60).accelerator(SWT.ALT | SWT.ARROW_RIGHT).action(() -> w.navigation().forward()));
		reg.accept(new CommandSpec("core.callHierarchy", "Call Hierarchy").menu("Navigate", 70).accelerator(SWT.MOD1 | SWT.ALT | 'H').action(() -> w.withEditor(t -> w.navigation().callHierarchy(t, t.editor.getControl().getCaretOffset()))));
		reg.accept(new CommandSpec("core.openTest", "Open Test").menu("Navigate", 80).accelerator(SWT.MOD1 | SWT.SHIFT | 'J').action(() -> w.withEditor(t -> w.navigation().openTest(t))));
	}

	private void registerRun(Consumer<CommandSpec> reg) {
		reg.accept(new CommandSpec("core.build", "Build").menu("Run", 10).accelerator(SWT.MOD1 | 'B').icon(Icons.Icon.BUILD, 50).action(() -> w.launch().build(null)));
		reg.accept(new CommandSpec("core.runLast", "Run Last Launched").menu("Run", 20).accelerator(SWT.F11).action(() -> w.launch().runLast()));
		reg.accept(new CommandSpec("core.buildAndRun", "Build and Run").menu("Run", 30).action(() -> w.launch().runActive()));
		reg.accept(new CommandSpec("core.run", "Run").menu("Run", 40).accelerator(SWT.MOD1 | 'R').icon(Icons.Icon.RUN, 60).action(() -> w.launch().runActive()));
		reg.accept(new CommandSpec("core.runMainClass", "Run Main Class...").menu("Run", 50).action(() -> w.launch().runMainClass()));
		reg.accept(new CommandSpec("core.programArguments", "Program Arguments...").menu("Run", 140).action(() -> w.editArguments()));
		reg.accept(new CommandSpec("core.stop", "Stop").menu("Run", 150).icon(Icons.Icon.STOP, 90).action(() -> w.launch().stop()));
		reg.accept(CommandSpec.separator("core.runSeparator1", "Run", 160));
		reg.accept(CommandSpec.separator("core.runSeparator2", "Run", 240));
		reg.accept(new CommandSpec("core.hotSwap", "Hot Swap on Save").menu("Run", 250).check(() -> w.launch().hotSwapOn(), on -> w.launch().setHotSwap(on)));
		CommandSpec toolbarSep = CommandSpec.separator("core.toolbarSeparator", null, 0);
		toolbarSep.icon(null, 45);
		reg.accept(toolbarSep);
	}

	public void addToolItems(ToolBar bar) {
		this.toolbar = bar;
		for(CommandSpec spec : w.commands().toolbar()) {
			createToolItem(spec, -1);
		}
	}

	// index -1 appends; otherwise inserts after the tracked items of lower toolbar order
	private int toolInsertIndex(CommandSpec spec) {
		int index = 0;
		for(CommandSpec other : toolSpecs.values()) {
			if(other.toolbarOrder < spec.toolbarOrder) {
				index++;
			}
		}
		return index;
	}

	private void createToolItem(CommandSpec spec, int index) {
		ToolItem item;
		if(spec.separator) {
			item = index < 0 ? new ToolItem(toolbar, SWT.SEPARATOR) : new ToolItem(toolbar, SWT.SEPARATOR, index);
		} else {
			item = index < 0 ? new ToolItem(toolbar, SWT.PUSH) : new ToolItem(toolbar, SWT.PUSH, index);
			Image image = Icons.create(w.display(), spec.icon);
			item.setImage(image);
			item.setToolTipText(spec.label);
			item.addListener(SWT.Selection, e -> spec.run());
			item.addListener(SWT.Dispose, e -> image.dispose());
			if(spec.id.equals("core.stop")) {
				stopItem = item;
				item.setEnabled(false);
				w.launch().setStopItem(item);
			}
		}
		toolItems.put(spec.id, item);
		toolSpecs.put(spec.id, spec);
	}

	public void buildMenus() {
		bar = new Menu(w.shell(), SWT.BAR);
		w.shell().setMenuBar(bar);
		for(String name : TOP_ORDER) {
			if(w.commands().forMenu(name).isEmpty() && w.menuContributions(name).isEmpty()) {
				continue;
			}
			Menu menu = createTopMenu(name);
			renderSpecs(name, menu);
			buildDynamic(name, menu);
		}
		treeMenu = new Menu(w.shell(), SWT.POP_UP);
		w.projectTree().getControl().setMenu(treeMenu);
		w.sourceTree().getControl().setMenu(treeMenu);
		renderTreeMenu(treeMenu);
		built = true;
	}

	private Menu createTopMenu(String name) {
		int wanted = indexOfTop(name);
		int index = 0;
		for(String existing : topItems.keySet()) {
			if(indexOfTop(existing) < wanted) {
				index++;
			}
		}
		MenuItem mi = new MenuItem(bar, SWT.CASCADE, index);
		mi.setText(name);
		Menu menu = new Menu(w.shell(), SWT.DROP_DOWN);
		mi.setMenu(menu);
		topItems.put(name, mi);
		menusByName.put(name, menu);
		menuNames.put(menu, name);
		menu.addListener(SWT.Show, e -> refreshMenu(menu));
		return menu;
	}

	private static int indexOfTop(String name) {
		for(int i = 0; i < TOP_ORDER.length; i++) {
			if(TOP_ORDER[i].equals(name)) {
				return i;
			}
		}
		return TOP_ORDER.length;
	}

	private void disposeTopMenu(String name) {
		Menu menu = menusByName.remove(name);
		MenuItem mi = topItems.remove(name);
		if(menu != null) {
			menuNames.remove(menu);
			clearTracked(menu);
			if(!menu.isDisposed()) {
				menu.dispose();
			}
		}
		if(mi != null && !mi.isDisposed()) {
			mi.dispose();
		}
	}

	private void clearTracked(Menu menu) {
		String name = menuNames.get(menu);
		List<String> ids = new ArrayList<String>(menuSpecs.keySet());
		for(String id : ids) {
			if(name != null && name.equals(menuSpecs.get(id).menu)) {
				MenuItem mi = menuItems.remove(id);
				menuSpecs.remove(id);
				if(mi != null && !mi.isDisposed()) {
					mi.dispose();
				}
			}
		}
	}

	private void clearMenu(Menu menu) {
		clearTracked(menu);
		for(MenuItem item : menu.getItems()) {
			Menu sub = item.getMenu();
			if(sub != null && !sub.isDisposed()) {
				sub.dispose();
			}
			if(!item.isDisposed()) {
				item.dispose();
			}
		}
	}

	private void buildDynamic(String name, Menu menu) {
		for(DynamicMenu contribution : w.menuContributions(name)) {
			contribution.build(menu);
		}
	}

	private void renderSpecs(String name, Menu menu) {
		for(CommandSpec spec : w.commands().forMenu(name)) {
			createMenuItem(spec, menu, -1);
		}
	}

	private int insertIndex(CommandSpec spec) {
		int index = 0;
		for(CommandSpec other : menuSpecs.values()) {
			if(spec.menu.equals(other.menu) && other.order < spec.order) {
				index++;
			}
		}
		return index;
	}

	private MenuItem createMenuItem(CommandSpec spec, Menu menu, int index) {
		MenuItem mi;
		if(spec.separator) {
			mi = index < 0 ? new MenuItem(menu, SWT.SEPARATOR) : new MenuItem(menu, SWT.SEPARATOR, index);
		} else if(spec.id.equals("view.show")) {
			mi = index < 0 ? new MenuItem(menu, SWT.CASCADE) : new MenuItem(menu, SWT.CASCADE, index);
			mi.setText(spec.label);
			showMenu = new Menu(w.shell(), SWT.DROP_DOWN);
			mi.setMenu(showMenu);
			List<ViewEntry> entries = new ArrayList<ViewEntry>(w.views());
			entries.sort((a, b) -> Integer.compare(a.showOrder, b.showOrder));
			for(ViewEntry entry : entries) {
				createShowItem(entry);
			}
		} else if(spec.checked != null) {
			mi = index < 0 ? new MenuItem(menu, SWT.CHECK) : new MenuItem(menu, SWT.CHECK, index);
			mi.setText(spec.accelerator == 0 ? spec.label : spec.label + "\t" + accelName(spec.accelerator));
			mi.setSelection(spec.checked.getAsBoolean());
			mi.addListener(SWT.Selection, e -> spec.run());
			trackAccelerator(mi, spec);
		} else {
			mi = index < 0 ? new MenuItem(menu, SWT.PUSH) : new MenuItem(menu, SWT.PUSH, index);
			mi.setText(spec.accelerator == 0 ? spec.label : spec.label + "\t" + accelName(spec.accelerator));
			mi.addListener(SWT.Selection, e -> spec.run());
			trackAccelerator(mi, spec);
		}
		menuItems.put(spec.id, mi);
		menuSpecs.put(spec.id, spec);
		return mi;
	}

	private void trackAccelerator(MenuItem mi, CommandSpec spec) {
		if(spec.accelerator != 0) {
			mi.setAccelerator(spec.accelerator);
			accelerated.add(mi);
			accelerators.add(spec.accelerator);
		}
	}

	// checked states and enablement are re-read each time a menu is shown
	private void refreshMenu(Menu menu) {
		for(Map.Entry<String, MenuItem> entry : menuItems.entrySet()) {
			CommandSpec spec = menuSpecs.get(entry.getKey());
			MenuItem mi = entry.getValue();
			if(spec == null || mi.isDisposed() || !spec.menu.equals(menuNames.get(menu))) {
				continue;
			}
			if(spec.checked != null) {
				mi.setSelection(spec.checked.getAsBoolean());
			}
			if(spec.enabled != null) {
				mi.setEnabled(spec.isEnabled());
			}
		}
	}

	private void createShowItem(ViewEntry entry) {
		Runnable show = () -> {
			if(entry.side) {
				w.showSideView(entry.id);
			} else {
				w.showBottomView(entry.id);
			}
		};
		int index = 0;
		for(Integer order : showOrders.values()) {
			if(order < entry.showOrder) {
				index++;
			}
		}
		MenuItem mi = new MenuItem(showMenu, SWT.PUSH, index);
		mi.setText(entry.title);
		mi.addListener(SWT.Selection, e -> show.run());
		showItems.put(entry.id, mi);
		showOrders.put(entry.id, entry.showOrder);
		showPalette.put(entry.id, w.commands().registerPalette("View > Show > " + entry.title, show));
	}

	private void renderTreeMenu(Menu menu) {
		Map<String, List<TreeMenuItem>> groups = new LinkedHashMap<String, List<TreeMenuItem>>();
		List<TreeMenuItem> items = new ArrayList<TreeMenuItem>(w.treeMenuItems());
		items.sort((a, b) -> Integer.compare(a.order, b.order));
		for(TreeMenuItem item : items) {
			groups.computeIfAbsent(item.group, g -> new ArrayList<TreeMenuItem>()).add(item);
		}
		// the unnamed group first, then the named ones in order of their first item
		List<String> names = new ArrayList<String>(groups.keySet());
		names.sort((a, b) -> a.isEmpty() ? -1 : b.isEmpty() ? 1 : Integer.compare(groups.get(a).get(0).order, groups.get(b).get(0).order));
		boolean first = true;
		List<MenuItem> created = new ArrayList<MenuItem>();
		List<TreeMenuItem> specs = new ArrayList<TreeMenuItem>();
		for(String name : names) {
			if(!first) {
				new MenuItem(menu, SWT.SEPARATOR);
			}
			first = false;
			for(TreeMenuItem item : groups.get(name)) {
				if(item.separator) {
					new MenuItem(menu, SWT.SEPARATOR);
				} else {
					MenuItem mi = new MenuItem(menu, SWT.PUSH);
					mi.setText(item.text);
					mi.addListener(SWT.Selection, e -> item.action.run());
					created.add(mi);
					specs.add(item);
				}
			}
		}
		if(!w.treeMenuContributions().isEmpty()) {
			new MenuItem(menu, SWT.SEPARATOR);
			for(DynamicMenu contribution : w.treeMenuContributions()) {
				contribution.attach(menu);
			}
		}
		menu.addListener(SWT.Show, e -> {
			for(int i = 0; i < created.size(); i++) {
				TreeMenuItem item = specs.get(i);
				if(item.enabled != null && !created.get(i).isDisposed()) {
					created.get(i).setEnabled(item.enabled.getAsBoolean());
				}
			}
		});
	}

	// While the terminal has the keyboard the shortcuts are off, so Ctrl+R, Ctrl+W and the like reach the shell.
	public void setAccelerators(boolean on) {
		for(int i = 0; i < accelerated.size(); i++) {
			if(!accelerated.get(i).isDisposed()) {
				accelerated.get(i).setAccelerator(on ? accelerators.get(i) : 0);
			}
		}
	}

	static String accelName(int accel) {
		String s = "";
		if((accel & SWT.MOD1) != 0) {
			s += "Ctrl+";
		}
		if((accel & SWT.SHIFT) != 0) {
			s += "Shift+";
		}
		if((accel & SWT.ALT) != 0) {
			s += "Alt+";
		}
		int key = accel & ~(SWT.MOD1 | SWT.SHIFT | SWT.ALT);
		if(key >= SWT.F1 && key <= SWT.F12) {
			return s + "F" + (key - SWT.F1 + 1);
		}
		if(key == '\\') {
			// a single backslash is read by the menu as an escape and shown as the key's name
			return s + "\\\\";
		}
		return s + (char)key;
	}
}
