package javapad.plugin;

import java.util.function.BooleanSupplier;

// One item of the sidebar trees' right-click menu, contributed by a feature.
// Items are grouped: "" items first, then each named group in order of first
// appearance, with a separator before a group. enabled is re-read when the
// menu is shown.
public class TreeMenuItem {
	public final String group;
	public final String text;
	public final int order;
	public final boolean separator;
	public BooleanSupplier enabled;
	public final Runnable action;

	public TreeMenuItem(String group, String text, int order, Runnable action) {
		this.group = group;
		this.text = text;
		this.order = order;
		this.separator = false;
		this.action = action;
	}

	private TreeMenuItem(String group, int order) {
		this.group = group;
		this.text = "";
		this.order = order;
		this.separator = true;
		this.action = () -> {
		};
	}

	public static TreeMenuItem separator(String group, int order) {
		return new TreeMenuItem(group, order);
	}

	public TreeMenuItem enabled(BooleanSupplier enabled) {
		this.enabled = enabled;
		return this;
	}
}
