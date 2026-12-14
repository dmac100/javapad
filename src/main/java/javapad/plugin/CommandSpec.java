package javapad.plugin;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javapad.ui.Icons;

// One command: a menu item, a toolbar button and/or a Ctrl+3 palette entry.
// The label shown in the palette is "Menu > Label" unless paletteLabel is set;
// a command with no menu is palette-only (the editor-key commands).
public class CommandSpec {
	public final String id;
	public String label;
	public String menu;
	public String paletteLabel;
	public int order;
	public int accelerator;
	public Icons.Icon icon;
	public int toolbarOrder;
	public boolean separator;
	public boolean inPalette = true;
	public Runnable action;
	public BooleanSupplier checked;
	public Consumer<Boolean> setChecked;
	public BooleanSupplier enabled;

	public CommandSpec(String id, String label) {
		this.id = id;
		this.label = label;
	}

	public static CommandSpec separator(String id, String menu, int order) {
		CommandSpec spec = new CommandSpec(id, "");
		spec.menu = menu;
		spec.order = order;
		spec.separator = true;
		spec.inPalette = false;
		return spec;
	}

	public CommandSpec menu(String menu, int order) {
		this.menu = menu;
		this.order = order;
		return this;
	}

	public CommandSpec accelerator(int accelerator) {
		this.accelerator = accelerator;
		return this;
	}

	public CommandSpec action(Runnable action) {
		this.action = action;
		return this;
	}

	public CommandSpec icon(Icons.Icon icon, int toolbarOrder) {
		this.icon = icon;
		this.toolbarOrder = toolbarOrder;
		return this;
	}

	public CommandSpec check(BooleanSupplier checked, Consumer<Boolean> setChecked) {
		this.checked = checked;
		this.setChecked = setChecked;
		return this;
	}

	public CommandSpec enabled(BooleanSupplier enabled) {
		this.enabled = enabled;
		return this;
	}

	// shown in the Ctrl+3 palette under this name instead of "Menu > Label"
	public CommandSpec palette(String paletteLabel) {
		this.paletteLabel = paletteLabel;
		return this;
	}

	public CommandSpec noPalette() {
		this.inPalette = false;
		return this;
	}

	public String paletteLabel() {
		if(paletteLabel != null) {
			return paletteLabel;
		}
		return menu == null ? label : menu + " > " + label;
	}

	// A checkable command flips its state; a plain one runs its action.
	public void run() {
		if(checked != null && setChecked != null) {
			setChecked.accept(!checked.getAsBoolean());
		} else if(action != null) {
			action.run();
		}
	}

	public boolean isEnabled() {
		return enabled == null || enabled.getAsBoolean();
	}
}
