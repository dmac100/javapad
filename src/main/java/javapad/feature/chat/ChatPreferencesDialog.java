package javapad.feature.chat;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.custom.StackLayout;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

// The AI chat preferences, arranged like Eclipse's: a list on the left (the general settings, then one entry per
// AI) and the selected entry's settings in a panel on the right. Opened with the current settings; OK returns
// the new ones (the caller saves and applies them), Cancel returns null.
public class ChatPreferencesDialog {
	private final Shell parent;
	private ChatSettings result;

	public ChatPreferencesDialog(Shell parent) {
		this.parent = parent;
	}

	// current: the settings to start from; the result is a new ChatSettings, or null when cancelled
	public ChatSettings open(ChatSettings current) {
		Shell dialog = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
		dialog.setText("AI Chat Preferences");
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 12;
		layout.marginHeight = 12;
		layout.horizontalSpacing = 10;
		layout.verticalSpacing = 10;
		dialog.setLayout(layout);
		Composite body = new Composite(dialog, SWT.NONE);
		body.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1));
		GridLayout bodyLayout = new GridLayout(2, false);
		bodyLayout.marginWidth = 0;
		bodyLayout.marginHeight = 0;
		bodyLayout.horizontalSpacing = 10;
		body.setLayout(bodyLayout);
		// the list on the left: General on its own above a separator, then one entry per AI below it
		// (two lists, so that the separator between them is a real one and cannot be selected)
		Composite entries = new Composite(body, SWT.BORDER);
		GridData entriesData = new GridData(SWT.FILL, SWT.FILL, false, true);
		entriesData.widthHint = 150;
		entries.setLayoutData(entriesData);
		GridLayout entriesLayout = new GridLayout(1, false);
		entriesLayout.marginWidth = 0;
		entriesLayout.marginHeight = 0;
		entriesLayout.verticalSpacing = 1;
		entries.setLayout(entriesLayout);
		// both lists and the padding around the separator get the one list background, so that they always match;
		// the separator itself is drawn (below) rather than left to the theme's groove, which vanishes on a dark list
		Color listBackground = dialog.getDisplay().getSystemColor(SWT.COLOR_LIST_BACKGROUND);
		entries.setBackground(listBackground);
		List generalEntry = new List(entries, SWT.SINGLE);
		generalEntry.setItems(new String[] {"General"});
		generalEntry.select(0);
		generalEntry.setToolTipText("Whose settings to show");
		generalEntry.setBackground(listBackground);
		generalEntry.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		Canvas separator = separator(entries, listBackground);
		List agentEntries = new List(entries, SWT.SINGLE);
		agentEntries.setItems(new String[] {Assistant.CLAUDE.label, Assistant.OPENCODE.label});
		agentEntries.setToolTipText("Whose settings to show");
		agentEntries.setBackground(listBackground);
		agentEntries.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		Composite side = new Composite(body, SWT.NONE);
		side.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		StackLayout stack = new StackLayout();
		stack.marginWidth = 0;
		stack.marginHeight = 0;
		side.setLayout(stack);
		Composite general = panel(side);
		label(general, "Multipass VM name:", "The Multipass instance both AIs run in, e.g. claude");
		Text machine = field(general, current.machine, "The Multipass instance both AIs run in, e.g. claude");
		label(general, "Multipass command:", "The multipass executable on this machine: a name on the PATH or a full path");
		Text command = field(general, current.command, "The multipass executable on this machine: a name on the PATH or a full path");
		label(general, "Default AI:", "The AI selected when the chat opens");
		Combo ai = combo(general, assistantLabels(), current.assistant.ordinal(), "The AI selected when the chat opens");
		Composite claudePanel = panel(side);
		label(claudePanel, "Claude Code command (in VM):", "The claude command inside the VM: a name on its PATH or a full path there");
		Text claude = field(claudePanel, current.claudeCommand, "The claude command inside the VM: a name on its PATH or a full path there");
		label(claudePanel, "Claude permission mode:", "How Claude Code treats permissions; auto lets it work without asking at every step");
		Combo permission = combo(claudePanel, ChatSettings.PERMISSION_MODES, indexOf(ChatSettings.PERMISSION_MODES, current.permissionMode, ChatSettings.DEFAULT_PERMISSION_MODE), "How Claude Code treats permissions; auto lets it work without asking at every step");
		Composite opencodePanel = panel(side);
		label(opencodePanel, "OpenCode command (in VM):", "~/.opencode/bin/opencode, or opencode for the one on the VM's PATH");
		Text opencode = field(opencodePanel, current.opencodeCommand, "~/.opencode/bin/opencode, or opencode for the one on the VM's PATH");
		Button auto = new Button(opencodePanel, SWT.CHECK);
		auto.setText("Approve OpenCode actions automatically (--auto)");
		auto.setToolTipText("Passes --auto to OpenCode run, so it does not stop to ask");
		auto.setSelection(current.opencodeAuto);
		auto.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false, 2, 1));
		final Composite[] panels = {general, claudePanel, opencodePanel};
		stack.topControl = panels[0];
		generalEntry.addListener(SWT.Selection, e -> {
			if(generalEntry.getSelectionIndex() == 0) {
				agentEntries.deselectAll();
				stack.topControl = panels[0];
				side.layout();
			}
		});
		agentEntries.addListener(SWT.Selection, e -> {
			int selected = agentEntries.getSelectionIndex();
			if(selected >= 0 && selected + 1 < panels.length) {
				generalEntry.deselectAll();
				stack.topControl = panels[selected + 1];
				side.layout();
			}
		});
		// only in the layout while it has something to say: empty, its row (and the spacing around it) would
		// leave a larger gap between the list and the buttons than between anything else
		Label error = new Label(dialog, SWT.WRAP);
		final GridData errorData = new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1);
		errorData.exclude = true;
		error.setLayoutData(errorData);
		// one row: reset at the left, the closing buttons at the right
		Composite row = new Composite(dialog, SWT.NONE);
		row.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		GridLayout rl = new GridLayout(2, false);
		rl.marginWidth = 0;
		rl.marginHeight = 0;
		row.setLayout(rl);
		Button reset = new Button(row, SWT.PUSH);
		reset.setText("Reset to Defaults");
		reset.setToolTipText("Put back the values the chat started with");
		reset.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
		Composite buttons = new Composite(row, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.END, SWT.CENTER, false, false));
		GridLayout bl = new GridLayout(2, true);
		bl.marginWidth = 0;
		bl.marginHeight = 0;
		buttons.setLayout(bl);
		Button ok = new Button(buttons, SWT.PUSH);
		ok.setText("OK");
		ok.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button cancel = new Button(buttons, SWT.PUSH);
		cancel.setText("Cancel");
		cancel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		reset.addListener(SWT.Selection, e -> {
			ChatSettings defaults = new ChatSettings();
			machine.setText(defaults.machine);
			command.setText(defaults.command);
			ai.select(defaults.assistant.ordinal());
			claude.setText(defaults.claudeCommand);
			permission.select(indexOf(ChatSettings.PERMISSION_MODES, defaults.permissionMode, ChatSettings.DEFAULT_PERMISSION_MODE));
			opencode.setText(defaults.opencodeCommand);
			auto.setSelection(defaults.opencodeAuto);
			error.setText("");
			errorData.exclude = true;
			generalEntry.select(0);
			agentEntries.deselectAll();
			stack.topControl = panels[0];
			side.layout();
			dialog.pack();
		});
		ok.addListener(SWT.Selection, e -> {
			ChatSettings next = new ChatSettings();
			next.machine = machine.getText().trim();
			next.command = command.getText().trim();
			next.assistant = Assistant.withLabel(ai.getText());
			next.claudeCommand = claude.getText().trim();
			next.permissionMode = permission.getText().trim();
			next.opencodeCommand = opencode.getText().trim();
			next.opencodeAuto = auto.getSelection();
			String problem = next.validate();
			if(problem != null) {
				error.setText(problem);
				errorData.exclude = false;
				error.setForeground(dialog.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
				// show the panel holding the field at fault, and put the cursor in it
				int panel = panelForProblem(next);
				if(panel == 0) {
					generalEntry.select(0);
					agentEntries.deselectAll();
				} else {
					generalEntry.deselectAll();
					agentEntries.select(panel - 1);
				}
				stack.topControl = panels[panel];
				side.layout();
				dialog.pack();
				if(panel == 0 && (ChatSettings.blank(next.machine) || ChatSettings.hasWhitespace(next.machine))) {
					machine.setFocus();
					machine.selectAll();
				} else if(panel == 0) {
					command.setFocus();
					command.selectAll();
				} else if(panel == 1 && (ChatSettings.blank(next.claudeCommand) || ChatSettings.hasWhitespace(next.claudeCommand))) {
					claude.setFocus();
					claude.selectAll();
				} else if(panel == 2) {
					opencode.setFocus();
					opencode.selectAll();
				}
				return;
			}
			result = next;
			dialog.dispose();
		});
		cancel.addListener(SWT.Selection, e -> dialog.dispose());
		dialog.setDefaultButton(ok);
		dialog.pack();
		Rectangle bounds = parent.getBounds();
		Point size = dialog.getSize();
		dialog.setLocation(bounds.x + (bounds.width - size.x) / 2, bounds.y + (bounds.height - size.y) / 2);
		dialog.open();
		machine.setFocus();
		machine.selectAll();
		Display display = parent.getDisplay();
		while(!dialog.isDisposed()) {
			if(!display.readAndDispatch()) {
				display.sleep();
			}
		}
		return result;
	}

	// the panel (0 general, 1 Claude Code, 2 OpenCode) holding what validate() complains about first
	static int panelForProblem(ChatSettings settings) {
		if(ChatSettings.blank(settings.machine) || ChatSettings.hasWhitespace(settings.machine) || ChatSettings.blank(settings.command)) {
			return 0;
		}
		if(ChatSettings.blank(settings.claudeCommand) || ChatSettings.hasWhitespace(settings.claudeCommand)) {
			return 1;
		}
		if(ChatSettings.blank(settings.opencodeCommand) || ChatSettings.hasWhitespace(settings.opencodeCommand)) {
			return 2;
		}
		// only the permission mode is left to be wrong
		return 1;
	}

	// a horizontal line between the entries, drawn on the lists' background in a colour blended away from it
	// (toward white on a dark list, toward black on a light one), so that it stays visible in either theme;
	// the label separator the theme draws instead is shaded from the background and disappears on a dark one
	static Canvas separator(Composite parent, Color background) {
		Canvas separator = new Canvas(parent, SWT.NONE);
		Color line = contrast(background);
		separator.setBackground(background);
		separator.addPaintListener(e -> {
			int y = (e.height - 1) / 2;
			e.gc.setForeground(line);
			e.gc.drawLine(0, y, e.width - 1, y);
		});
		separator.addListener(SWT.Dispose, e -> line.dispose());
		GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
		data.heightHint = 5;
		separator.setLayoutData(data);
		return separator;
	}

	// background moved part-way toward white or black, whichever is away from it; the caller owns (and disposes) it
	static Color contrast(Color background) {
		int luma = (299 * background.getRed() + 587 * background.getGreen() + 114 * background.getBlue()) / 1000;
		int target = luma < 128 ? 255 : 0;
		int red = background.getRed() + (target - background.getRed()) * 45 / 100;
		int green = background.getGreen() + (target - background.getGreen()) * 45 / 100;
		int blue = background.getBlue() + (target - background.getBlue()) * 45 / 100;
		return new Color((Display) background.getDevice(), red, green, blue);
	}

	// one entry's settings, a two-column panel for the stacked side of the dialog
	static Composite panel(Composite parent) {
		Composite panel = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 0;
		layout.marginHeight = 0;
		layout.horizontalSpacing = 10;
		layout.verticalSpacing = 10;
		panel.setLayout(layout);
		return panel;
	}

	static String[] assistantLabels() {
		String[] labels = new String[Assistant.values().length];
		for(int i = 0; i < labels.length; i++) {
			labels[i] = Assistant.values()[i].label;
		}
		return labels;
	}

	// where value sits in items (the default when it is not one of them, so an unknown saved mode still opens sanely)
	static int indexOf(String[] items, String value, String fallback) {
		for(int i = 0; i < items.length; i++) {
			if(items[i].equals(value)) {
				return i;
			}
		}
		for(int i = 0; i < items.length; i++) {
			if(items[i].equals(fallback)) {
				return i;
			}
		}
		return 0;
	}

	static void label(Composite parent, String text, String tip) {
		Label l = new Label(parent, SWT.NONE);
		l.setText(text);
		l.setToolTipText(tip);
		l.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
	}

	static Text field(Composite parent, String text, String tip) {
		Text t = new Text(parent, SWT.BORDER);
		t.setText(text);
		t.setToolTipText(tip);
		GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
		data.widthHint = 340;
		t.setLayoutData(data);
		return t;
	}

	static Combo combo(Composite parent, String[] items, int selected, String tip) {
		Combo c = new Combo(parent, SWT.DROP_DOWN | SWT.READ_ONLY);
		c.setItems(items);
		c.select(selected);
		c.setToolTipText(tip);
		c.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		return c;
	}
}
