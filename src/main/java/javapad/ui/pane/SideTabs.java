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

// The tabs of the side panel. They can be closed, and show() brings a closed one back at its original place.
// A folder cannot move its items, so dragging a tab makes a new item in the new place; a Tab stays the same object.
public class SideTabs implements TabDrag.Host {
	private final CTabFolder folder;
	// in display order, closed tabs included
	private final List<Tab> tabs = new ArrayList<Tab>();

	public static class Tab {
		public final Control control;
		public String text;
		// the tab's icon, made into an image on first use and disposed when the tab goes for good
		public Icons.Icon icon;
		public Image image;
		// null while the tab is closed
		public CTabItem item;

		public Tab(String text, Control control) {
			this(text, control, null);
		}

		public Tab(String text, Control control, Icons.Icon icon) {
			this.text = text;
			this.control = control;
			this.icon = icon;
		}

		public boolean isOpen() {
			return item != null && !item.isDisposed();
		}

		public void setText(String text) {
			this.text = text;
			if(isOpen()) {
				item.setText(text);
			}
		}

		public void setIcon(Icons.Icon icon) {
			this.icon = icon;
			if(image != null && !image.isDisposed()) {
				image.dispose();
				image = null;
			}
			if(isOpen()) {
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

		public boolean selected() {
			return isOpen() && item.getParent().getSelection() == item;
		}

		// selects the tab if it is open; a closed tab stays closed until show() is used
		public void select() {
			if(isOpen()) {
				item.getParent().setSelection(item);
			}
		}
	}

	public SideTabs(CTabFolder folder, Shell shell) {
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

	// Adds a tab after the existing ones, open.
	public Tab add(String text, Control control) {
		return add(text, control, null);
	}

	public Tab add(String text, Control control, Icons.Icon icon) {
		Tab tab = new Tab(text, control, icon);
		tabs.add(tab);
		open(tab);
		return tab;
	}

	Tab tabOf(Object item) {
		if(item == null) {
			return null;
		}
		for(Tab t : tabs) {
			if(t.item == item) {
				return t;
			}
		}
		return null;
	}

	// the open tab that is showing, or null
	public Tab selected() {
		return tabOf(folder.getSelection());
	}

	// opens the tab if it was closed, in its original place among the others
	void open(Tab tab) {
		if(tab.isOpen()) {
			return;
		}
		int index = 0;
		for(Tab t : tabs) {
			if(t == tab) {
				break;
			}
			if(t.isOpen()) {
				index++;
			}
		}
		tab.item = new CTabItem(folder, SWT.CLOSE, index);
		tab.item.setText(tab.text);
		tab.item.setImage(tab.image());
		tab.item.setControl(tab.control);
	}

	public void show(Tab tab) {
		open(tab);
		folder.setSelection(tab.item);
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

	public List<CTabFolder> folders() {
		List<CTabFolder> list = new ArrayList<CTabFolder>();
		list.add(folder);
		return list;
	}

	public boolean splits() {
		return false;
	}

	// Moves an open tab, so that it is at the index among the open tabs (as numbered once it has left its old place).
	// A closed tab later comes back at this new place.
	public void drop(CTabItem item, CTabFolder target, int zone, int index) {
		Tab tab = tabOf(item);
		if(tab == null || zone != TabDrag.INSERT) {
			return;
		}
		List<Tab> others = new ArrayList<Tab>();
		for(Tab t : tabs) {
			if(t != tab && t.isOpen()) {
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
}
