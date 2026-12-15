package javapad.feature.callhierarchy;

import javapad.plugin.FeaturePlugin;
import javapad.plugin.Ide;
import javapad.ui.Icons;

// The call hierarchy feature: a bottom view listing who calls the method at
// the cursor, opened from Navigate > Call Hierarchy.
public class CallHierarchyPlugin extends FeaturePlugin {
	private CallHierarchyPane pane;

	public CallHierarchyPlugin() {
		super("callhierarchy");
	}

	protected void startPlugin(Ide ide) {
		pane = new CallHierarchyPane(ide.bottomParent(), ide.theme());
		pane.setModelSupplier(() -> ide.assist().model());
		pane.setOpener(ide::openLine);
		ide.navigation().setHierarchy(t -> {
			pane.show(t.key, t.description, t.declaration);
			ide.showBottomView("call");
		});
		track(ide.registerBottomView("call", "Call Hierarchy", pane.getControl(), false, 90, null, Icons.Icon.HIERARCHY));
		track(ide.onRestyle(pane::restyle));
	}

	protected void onStop() {
		ide().navigation().setHierarchy(null);
		pane = null;
	}
}
