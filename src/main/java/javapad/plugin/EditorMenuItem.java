package javapad.plugin;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javapad.ui.editor.EditorTab;

// One item of an editor's right-click menu, contributed by a feature. Items in
// the "" group go in the main menu at their order; items sharing a group name
// (the Git cascade) go in that group's submenu. checked/enabled are re-read
// every time the menu is shown.
public class EditorMenuItem {
	public final String group;
	public final String text;
	public final int order;
	public final boolean separator;
	public boolean check;
	public boolean javaOnly;
	public Function<EditorTab, Boolean> checked;
	public Predicate<EditorTab> enabled;
	public Consumer<EditorTab> action;

	public EditorMenuItem(String group, String text, int order, Consumer<EditorTab> action) {
		this.group = group;
		this.text = text;
		this.order = order;
		this.separator = false;
		this.action = action;
	}

	private EditorMenuItem(String group, int order) {
		this.group = group;
		this.text = "";
		this.order = order;
		this.separator = true;
		this.action = tab -> {
		};
	}

	public static EditorMenuItem separator(String group, int order) {
		return new EditorMenuItem(group, order);
	}

	public EditorMenuItem check(Function<EditorTab, Boolean> checked) {
		this.check = true;
		this.checked = checked;
		return this;
	}

	public EditorMenuItem enabled(Predicate<EditorTab> enabled) {
		this.enabled = enabled;
		return this;
	}

	public EditorMenuItem javaOnly() {
		this.javaOnly = true;
		return this;
	}
}
