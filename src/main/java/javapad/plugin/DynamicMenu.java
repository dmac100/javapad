package javapad.plugin;

import org.eclipse.swt.widgets.Menu;

// A menu a feature fills itself, for the menus whose items are dynamic
// (the Git menu and its Stashes/Switch-to submenus): build() fills a menu
// that already exists, attach() adds a cascade labelled by the feature.
public interface DynamicMenu {
	void build(Menu menu);

	void attach(Menu parent);
}
