package javapad.ui.editor;

import java.util.ArrayList;
import java.util.List;
import javapad.plugin.EditorMenuItem;
import javapad.plugin.Ide;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;

// The editor's right-click menu: the core editing, navigation and import
// items, the Source and Refactor cascades (as in Eclipse), then the items
// features contribute (their main-group items here, each named group as a
// cascade, the Git one among them).
public class EditorMenu {
	private final Ide w;

	public EditorMenu(Ide window) {
		this.w = window;
	}

	MenuItem contextItem(Menu menu, String text, Runnable action) {
		MenuItem item = new MenuItem(menu, SWT.PUSH);
		item.setText(text);
		item.addListener(SWT.Selection, e -> action.run());
		return item;
	}

	MenuItem contributionItem(Menu menu, EditorMenuItem item, EditorTab tab) {
		if(item.separator) {
			return new MenuItem(menu, SWT.SEPARATOR);
		}
		MenuItem mi = new MenuItem(menu, item.check ? SWT.CHECK : SWT.PUSH);
		mi.setText(item.text);
		mi.addListener(SWT.Selection, e -> item.action.accept(tab));
		return mi;
	}

	// A named group of contributed items as a cascade; its items are enabled
	// and checked afresh every time the submenu is shown.
	void addCascade(Menu parent, EditorTab tab, String group) {
		List<EditorMenuItem> items = new ArrayList<EditorMenuItem>();
		for(EditorMenuItem item : w.editorMenuItems()) {
			if(group.equals(item.group)) {
				items.add(item);
			}
		}
		if(items.isEmpty()) {
			return;
		}
		items.sort((a, b) -> Integer.compare(a.order, b.order));
		MenuItem cascade = new MenuItem(parent, SWT.CASCADE);
		cascade.setText(group);
		Menu menu = new Menu(parent);
		cascade.setMenu(menu);
		List<MenuItem> created = new ArrayList<MenuItem>();
		List<EditorMenuItem> specs = new ArrayList<EditorMenuItem>();
		for(EditorMenuItem item : items) {
			MenuItem mi = contributionItem(menu, item, tab);
			if(!item.separator) {
				created.add(mi);
				specs.add(item);
			}
		}
		menu.addListener(SWT.Show, e -> {
			boolean any = false;
			for(int i = 0; i < created.size(); i++) {
				EditorMenuItem item = specs.get(i);
				boolean on = item.enabled == null || item.enabled.test(tab);
				created.get(i).setEnabled(on);
				any |= on;
				if(item.check && item.checked != null) {
					created.get(i).setSelection(item.checked.apply(tab));
				}
			}
			cascade.setEnabled(any);
		});
	}

	private final List<MenuItem> cascades = new ArrayList<MenuItem>();

	// A Source or Refactor cascade in the editor menu; its items are Java-only like the flat ones were.
	Menu cascade(Menu parent, String title, List<MenuItem> javaItems) {
		MenuItem item = new MenuItem(parent, SWT.CASCADE);
		item.setText(title);
		Menu menu = new Menu(parent);
		item.setMenu(menu);
		cascades.add(item);
		return menu;
	}

	MenuItem sourceItem(Menu menu, List<MenuItem> javaItems, String text, Runnable action) {
		MenuItem item = contextItem(menu, text, action);
		javaItems.add(item);
		return item;
	}

	// The editor's right-click menu: editing, navigation and import features with their shortcuts.
	public void attach(EditorTab tab) {
		cascades.clear();
		StyledText t = tab.editor.getControl();
		Menu old = t.getMenu();
		if(old != null) {
			old.dispose();
		}
		boolean java = tab.file.getName().endsWith(".java");
		Menu menu = new Menu(t);
		MenuItem cut = contextItem(menu, "Cut\tCtrl+X", () -> tab.editor.clipboardEdit(false));
		MenuItem copy = contextItem(menu, "Copy\tCtrl+C", () -> t.copy());
		contextItem(menu, "Paste\tCtrl+V", () -> tab.editor.clipboardEdit(true));
		contextItem(menu, "Select All\tCtrl+A", () -> t.selectAll());
		contextItem(menu, "Undo\tCtrl+Z", () -> tab.editor.undo());
		contextItem(menu, "Redo\tCtrl+Y", () -> tab.editor.redo());
		new MenuItem(menu, SWT.SEPARATOR);
		List<MenuItem> javaItems = new ArrayList<MenuItem>();
		contextItem(menu, "Show in Sidebar\tCtrl+Alt+W", () -> w.showInSidebar());
		javaItems.add(contextItem(menu, "Open Declaration\tF3", () -> w.navigation().openDeclaration(tab, t.getCaretOffset())));
		javaItems.add(contextItem(menu, "Open Implementation\tCtrl+T", () -> w.navigation().openImplementation(tab, t.getCaretOffset())));
		javaItems.add(contextItem(menu, "Call Hierarchy\tCtrl+Alt+H", () -> w.navigation().callHierarchy(tab, t.getCaretOffset())));
		new MenuItem(menu, SWT.SEPARATOR);
		javaItems.add(contextItem(menu, "Content Assist\tCtrl+Space", () -> tab.editor.triggerCompletion(true)));
		javaItems.add(contextItem(menu, "Quick Fix\tCtrl+1", () -> w.importActions().quickFix(tab)));
		new MenuItem(menu, SWT.SEPARATOR);
		Menu source = cascade(menu, "Source", javaItems);
		sourceItem(source, javaItems, "Toggle Comment\tCtrl+/", () -> w.sourceActions().toggleComment(tab));
		sourceItem(source, javaItems, "Add Block Comment\tCtrl+Shift+/", () -> w.sourceActions().addBlockComment(tab));
		sourceItem(source, javaItems, "Remove Block Comment\tCtrl+Shift+\\", () -> w.sourceActions().removeBlockComment(tab));
		sourceItem(source, javaItems, "Generate Element Comment\tAlt+Shift+J", () -> w.sourceActions().elementComment(tab));
		new MenuItem(source, SWT.SEPARATOR);
		sourceItem(source, javaItems, "Shift Right", () -> w.sourceActions().shiftRight(tab));
		sourceItem(source, javaItems, "Shift Left", () -> w.sourceActions().shiftLeft(tab));
		sourceItem(source, javaItems, "Correct Indentation\tCtrl+I", () -> w.sourceActions().correctIndentation(tab));
		sourceItem(source, javaItems, "Format\tCtrl+Shift+F", () -> w.format(tab));
		sourceItem(source, javaItems, "Format Element", () -> w.sourceActions().formatElement(tab));
		new MenuItem(source, SWT.SEPARATOR);
		sourceItem(source, javaItems, "Add Import\tCtrl+Shift+M", () -> w.importActions().addImport(tab));
		sourceItem(source, javaItems, "Organize Imports\tCtrl+Shift+O", () -> w.importActions().organize(tab));
		sourceItem(source, javaItems, "Sort Members", () -> w.sourceActions().sortMembers(tab));
		sourceItem(source, javaItems, "Clean Up", () -> w.sourceActions().cleanUp(tab));
		new MenuItem(source, SWT.SEPARATOR);
		sourceItem(source, javaItems, "Generate Getters and Setters...", () -> w.sourceActions().generateGettersAndSetters(tab));
		sourceItem(source, javaItems, "Generate Constructor using Fields...", () -> w.sourceActions().generateConstructorUsingFields(tab));
		sourceItem(source, javaItems, "Add Constructor from Superclass...", () -> w.sourceActions().addConstructorFromSuperclass(tab));
		sourceItem(source, javaItems, "Override/Implement Methods...", () -> w.sourceActions().overrideMethods(tab));
		sourceItem(source, javaItems, "Generate Delegate Methods...", () -> w.sourceActions().delegateMethods(tab));
		sourceItem(source, javaItems, "Generate hashCode() and equals()...", () -> w.sourceActions().generateHashCodeAndEquals(tab));
		sourceItem(source, javaItems, "Generate toString()...", () -> w.sourceActions().generateToString(tab));
		new MenuItem(source, SWT.SEPARATOR);
		sourceItem(source, javaItems, "Surround With...\tAlt+Shift+Z", () -> w.sourceActions().surroundWith(tab));
		sourceItem(source, javaItems, "Externalize Strings...", () -> w.sourceActions().externalizeStrings(tab));
		sourceItem(source, javaItems, "Find Broken Externalized Strings", () -> w.sourceActions().findBrokenExternalizedStrings(tab));
		Menu refactor = cascade(menu, "Refactor", javaItems);
		sourceItem(refactor, javaItems, "Rename\tAlt+Shift+R", () -> w.refactorActions().rename(tab));
		sourceItem(refactor, javaItems, "Extract Local Variable\tShift+Ctrl+L", () -> w.refactorActions().assignToLocal(tab));
		sourceItem(refactor, javaItems, "Extract Method...\tAlt+Shift+M", () -> w.refactorActions().extractMethod(tab));
		sourceItem(refactor, javaItems, "Extract Constant...", () -> w.refactorActions().extractConstant(tab));
		sourceItem(refactor, javaItems, "Inline Local Variable\tAlt+Shift+I", () -> w.refactorActions().inline(tab));
		sourceItem(refactor, javaItems, "Convert Local Variable to Field", () -> w.refactorActions().convertToField(tab));
		sourceItem(refactor, javaItems, "Encapsulate Field", () -> w.refactorActions().encapsulateField(tab));
		sourceItem(refactor, javaItems, "Introduce Parameter...", () -> w.refactorActions().introduceParameter(tab));
		sourceItem(refactor, javaItems, "Pull Up...", () -> w.refactorActions().pullUp(tab));
		sourceItem(refactor, javaItems, "Push Down...", () -> w.refactorActions().pushDown(tab));
		sourceItem(refactor, javaItems, "Extract Superclass...", () -> w.refactorActions().extractSuperclass(tab));
		sourceItem(refactor, javaItems, "Extract Interface...", () -> w.refactorActions().extractInterface(tab));
		sourceItem(refactor, javaItems, "Extract Class...", () -> w.refactorActions().extractClass(tab));
		sourceItem(refactor, javaItems, "Generalize Declared Type...", () -> w.refactorActions().generalizeDeclaredType(tab));
		sourceItem(refactor, javaItems, "Convert Anonymous Class to Nested...", () -> w.refactorActions().convertAnonymousClass(tab));
		sourceItem(refactor, javaItems, "Move Type to New File", () -> w.refactorActions().moveTypeToNewFile(tab));
		new MenuItem(refactor, SWT.SEPARATOR);
		sourceItem(refactor, javaItems, "Add Static Import\tCtrl+Alt+M", () -> w.refactorActions().addStaticImport(tab));
		new MenuItem(menu, SWT.SEPARATOR);
		// the features' items for this part of the menu, in their order
		List<EditorMenuItem> contributed = new ArrayList<EditorMenuItem>();
		for(EditorMenuItem item : w.editorMenuItems()) {
			if(item.group.isEmpty()) {
				contributed.add(item);
			}
		}
		contributed.sort((a, b) -> Integer.compare(a.order, b.order));
		for(EditorMenuItem item : contributed) {
			MenuItem mi = contributionItem(menu, item, tab);
			if(item.javaOnly) {
				javaItems.add(mi);
			}
		}
		javaItems.add(contextItem(menu, "Go to Matching Bracket\tCtrl+Shift+P", () -> tab.editor.goToMatchingBracket()));
		new MenuItem(menu, SWT.SEPARATOR);
		addCascade(menu, tab, "Git");
		t.setMenu(menu);
		// a right click puts the caret where you clicked, unless that is inside the selection
		t.addListener(SWT.MenuDetect, e -> {
			try {
				int offset = t.getOffsetAtPoint(t.toControl(e.x, e.y));
				int[] ranges = t.getSelectionRanges();
				for(int i = 0; i < ranges.length; i += 2) {
					if(offset >= ranges[i] && offset <= ranges[i] + ranges[i + 1]) {
						return;
					}
				}
				if(offset >= 0) {
					t.setCaretOffset(offset);
				}
			} catch(IllegalArgumentException ex) {
				// the click was not over any text
			}
		});
		menu.addListener(SWT.Show, e -> {
			cut.setEnabled(t.getSelectionCount() > 0);
			copy.setEnabled(t.getSelectionCount() > 0);
			for(MenuItem item : javaItems) {
				item.setEnabled(java && !tab.isLibrary());
			}
			for(MenuItem cascade : cascades) {
				cascade.setEnabled(java && !tab.isLibrary());
			}
		});
	}
}
