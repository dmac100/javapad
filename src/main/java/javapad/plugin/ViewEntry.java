package javapad.plugin;

import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.SideTabs;
import org.eclipse.swt.widgets.Control;

// One registered side or bottom view. The View > Show menu is generated from
// these, ordered by showOrder.
public class ViewEntry {
	public final String id;
	public final String title;
	public final boolean side;
	public final int showOrder;
	public final Runnable onShow;
	public final Control control;
	public BottomTabs.Tab bottomTab;
	public SideTabs.Tab sideTab;

	public ViewEntry(String id, String title, boolean side, int showOrder, Runnable onShow, Control control) {
		this.id = id;
		this.title = title;
		this.side = side;
		this.showOrder = showOrder;
		this.onShow = onShow;
		this.control = control;
	}
}
