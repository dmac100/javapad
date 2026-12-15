package javapad.ui.pane;

import javapad.ui.Icons;
import javapad.ui.editor.TabDrag;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabFolder2Adapter;
import org.eclipse.swt.custom.CTabFolderEvent;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Shell;

// The tabs of the bottom panel. They can be closed, and show() brings a closed one back at its original place.
public class BottomTabs implements TabDrag.Host {
	private final CTabFolder folder;
	// in display order
	private final List<Tab> tabs = new ArrayList<Tab>();

	public static class Tab {
		public final String name;
		public final Control control;
		public String text;
		// the tab's icon, made into an image on first use and disposed when the tab goes for good
		public Icons.Icon icon;
		public Image image;
		// null while the tab is closed
		public CTabItem item;

		public Tab(String name, String text, Control control) {
			this(name, text, control, null);
		}

		public Tab(String name, String text, Control control, Icons.Icon icon) {
			this.name = name;
			this.text = text;
			this.control = control;
			this.icon = icon;
		}

		public void setIcon(Icons.Icon icon) {
			this.icon = icon;
			if(image != null && !image.isDisposed()) {
				image.dispose();
				image = null;
			}
			if(item != null && !item.isDisposed()) {
				item.setImage(image());
			}
		}

		// the tab's icon at tab size, or null when it has none
		Image image() {
			if(image == null && icon != null) {
				image = Icons.create(control.getDisplay(), icon, Icons.SMALL);
			}
			return image;
		}
	}

	public BottomTabs(CTabFolder folder, Shell shell) {
		this.folder = folder;
		new TabDrag(shell, this).attach(folder);
		folder.addCTabFolder2Listener(new CTabFolder2Adapter() {
			public void close(CTabFolderEvent e) {
				Tab tab = tabOf(e.item);
				if(tab != null) {
					// the folder disposes the item; the control stays in the folder for later
					tab.item = null;
					tab.control.setVisible(false);
				}
			}
		});
		folder.addListener(SWT.Dispose, e -> {
			for(Tab t : tabs) {
				if(t.image != null && !t.image.isDisposed()) {
					t.image.dispose();
				}
			}
		});
	}

	// Adds a tab after the existing ones, open or closed.
	public Tab add(String name, String text, Control control, boolean open) {
		return add(name, text, control, open, null);
	}

	public Tab add(String name, String text, Control control, boolean open, Icons.Icon icon) {
		Tab tab = new Tab(name, text, control, icon);
		tabs.add(tab);
		if(open) {
			open(tab);
		} else {
			control.setVisible(false);
		}
		return tab;
	}

	Tab tabOf(Object item) {
		for(Tab t : tabs) {
			if(t.item == item) {
				return t;
			}
		}
		return null;
	}

	public Tab named(String name) {
		for(Tab t : tabs) {
			if(t.name.equals(name)) {
				return t;
			}
		}
		return null;
	}

	boolean isOpen(Tab tab) {
		return tab.item != null && !tab.item.isDisposed();
	}

	// the open tab that is showing, or null
	public Tab selected() {
		return tabOf(folder.getSelection());
	}

	// opens the tab if it was closed, in its original place among the others
	void open(Tab tab) {
		if(isOpen(tab)) {
			return;
		}
		int index = 0;
		for(Tab t : tabs) {
			if(t == tab) {
				break;
			}
			if(isOpen(t)) {
				index++;
			}
		}
		tab.item = new CTabItem(folder, SWT.CLOSE, index);
		tab.item.setText(tab.text);
		tab.item.setImage(tab.image());
		tab.item.setControl(tab.control);
	}

	public List<CTabFolder> folders() {
		List<CTabFolder> list = new ArrayList<CTabFolder>();
		list.add(folder);
		return list;
	}

	public boolean splits() {
		return false;
	}

	// Moves an open tab, so that it is at the index among the open tabs (as numbered once it has left its old place). A closed tab later comes back at this new place.
	public void drop(CTabItem item, CTabFolder target, int zone, int index) {
		Tab tab = tabOf(item);
		if(tab == null || zone != TabDrag.INSERT) {
			return;
		}
		List<Tab> others = new ArrayList<Tab>();
		for(Tab t : tabs) {
			if(t != tab && isOpen(t)) {
				others.add(t);
			}
		}
		int at = Math.max(0, Math.min(index, others.size()));
		tabs.remove(tab);
		int position = tabs.size();
		if(at < others.size()) {
			position = tabs.indexOf(others.get(at));
		} else if(!others.isEmpty()) {
			position = tabs.indexOf(others.get(others.size() - 1)) + 1;
		}
		tabs.add(position, tab);
		boolean selected = folder.getSelection() == item;
		item.dispose();
		tab.item = new CTabItem(folder, SWT.CLOSE, at);
		tab.item.setText(tab.text);
		tab.item.setImage(tab.image());
		tab.item.setControl(tab.control);
		if(selected) {
			folder.setSelection(tab.item);
		}
	}

	// opens the tab if needed and makes it the one showing
	public void show(Tab tab) {
		open(tab);
		folder.setSelection(tab.item);
	}

	public void setText(Tab tab, String text) {
		tab.text = text;
		if(isOpen(tab)) {
			tab.item.setText(text);
		}
	}

	public void setIcon(Tab tab, Icons.Icon icon) {
		tab.setIcon(icon);
	}

	// Takes a tab out for good (its feature was disabled); the caller disposes the control.
	public void remove(Tab tab) {
		tabs.remove(tab);
		if(tab.item != null && !tab.item.isDisposed()) {
			tab.item.dispose();
		}
		tab.item = null;
		if(tab.image != null && !tab.image.isDisposed()) {
			tab.image.dispose();
			tab.image = null;
		}
	}
}
