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
// items, then the items features contribute (their main-group items here,
// each named group as a cascade, the Git one among them).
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

	// The editor's right-click menu: editing, navigation and import features with their shortcuts.
	public void attach(EditorTab tab) {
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
		javaItems.add(contextItem(menu, "Add Import\tCtrl+Shift+M", () -> w.importActions().addImport(tab)));
		javaItems.add(contextItem(menu, "Format\tCtrl+Shift+F", () -> w.format(tab)));
		javaItems.add(contextItem(menu, "Organize Imports\tCtrl+Shift+O", () -> w.importActions().organize(tab)));
		new MenuItem(menu, SWT.SEPARATOR);
		javaItems.add(contextItem(menu, "Assign Selection to Local Variable\tShift+Ctrl+L", () -> w.refactorActions().assignToLocal(tab)));
		javaItems.add(contextItem(menu, "Add Static Import\tCtrl+Alt+M", () -> w.refactorActions().addStaticImport(tab)));
		javaItems.add(contextItem(menu, "Rename\tShift+Alt+R", () -> w.refactorActions().rename(tab)));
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
		});
	}
}
