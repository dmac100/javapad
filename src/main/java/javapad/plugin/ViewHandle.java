package javapad.plugin;

import javapad.ui.pane.BottomTabs;
import javapad.ui.pane.SideTabs;

// The registration of one view. Closing it (a plugin stopping) takes the tab
// out of its panel and disposes the view's control.
public interface ViewHandle extends AutoCloseable {
	BottomTabs.Tab bottomTab();

	SideTabs.Tab sideTab();

	void close();
}
