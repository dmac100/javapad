package javapad.ui.dialog;

import java.util.ArrayList;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.ScrolledComposite;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

// Pick any number of entries from a checklist (the fields and methods a generation command offers),
// with Select All / None and, when given, one button per group that selects only that group's entries
// (the getters/setters dialog's Getters Only and Setters Only). Returns the chosen entries in list
// order, or null when cancelled.
public class MultiChoiceDialog {
	// A named subset of the entries; its button selects exactly these and nothing else.
	public static class Group {
		public final String label;
		public final List<Integer> indexes;

		public Group(String label, List<Integer> indexes) {
			this.label = label;
			this.indexes = indexes;
		}
	}

	public static List<String> choose(Shell parent, String title, List<String> items, List<Boolean> preselected) {
		return choose(parent, title, items, preselected, new ArrayList<Group>());
	}

	public static List<String> choose(Shell parent, String title, List<String> items, List<Boolean> preselected, List<Group> groups) {
		List<String> result = new ArrayList<String>();
		boolean[] cancelled = {true};
		Shell dialog = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL);
		dialog.setText(title);
		dialog.setLayout(new GridLayout(1, false));
		ScrolledComposite scroll = new ScrolledComposite(dialog, SWT.V_SCROLL | SWT.BORDER);
		GridData sd = new GridData(SWT.FILL, SWT.FILL, true, true);
		sd.widthHint = groups == null || groups.isEmpty() ? 460 : 580;
		sd.heightHint = Math.min(320, Math.max(90, items.size() * 26 + 12));
		scroll.setLayoutData(sd);
		scroll.setExpandHorizontal(true);
		scroll.setExpandVertical(true);
		Composite content = new Composite(scroll, SWT.NONE);
		content.setLayout(new GridLayout(1, false));
		List<Button> buttons = new ArrayList<Button>();
		for(int i = 0; i < items.size(); i++) {
			Button button = new Button(content, SWT.CHECK);
			button.setText(items.get(i));
			button.setSelection(preselected != null && i < preselected.size() && preselected.get(i));
			button.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			buttons.add(button);
		}
		scroll.setContent(content);
		scroll.setMinSize(content.computeSize(SWT.DEFAULT, SWT.DEFAULT));
		List<Group> groupList = groups == null ? new ArrayList<Group>() : groups;
		Composite row = new Composite(dialog, SWT.NONE);
		row.setLayout(new GridLayout(4 + groupList.size(), true));
		row.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		Button all = new Button(row, SWT.PUSH);
		all.setText("Select All");
		all.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		all.addListener(SWT.Selection, e -> {
			for(Button b : buttons) {
				b.setSelection(true);
			}
		});
		Button none = new Button(row, SWT.PUSH);
		none.setText("Select None");
		none.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		none.addListener(SWT.Selection, e -> {
			for(Button b : buttons) {
				b.setSelection(false);
			}
		});
		for(Group group : groupList) {
			Button only = new Button(row, SWT.PUSH);
			only.setText(group.label);
			only.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
			only.addListener(SWT.Selection, e -> {
				for(int i = 0; i < buttons.size(); i++) {
					buttons.get(i).setSelection(group.indexes.contains(i));
				}
			});
		}
		Button ok = new Button(row, SWT.PUSH);
		ok.setText("OK");
		ok.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		ok.addListener(SWT.Selection, e -> {
			cancelled[0] = false;
			for(int i = 0; i < buttons.size(); i++) {
				if(buttons.get(i).getSelection()) {
					result.add(items.get(i));
				}
			}
			dialog.dispose();
		});
		Button cancel = new Button(row, SWT.PUSH);
		cancel.setText("Cancel");
		cancel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
		cancel.addListener(SWT.Selection, e -> dialog.dispose());
		dialog.setDefaultButton(ok);
		dialog.pack();
		Shell p = parent;
		dialog.setLocation(p.getLocation().x + 80, p.getLocation().y + 80);
		dialog.open();
		Display display = parent.getDisplay();
		while(!dialog.isDisposed()) {
			if(!display.readAndDispatch()) {
				display.sleep();
			}
		}
		return cancelled[0] ? null : result;
	}
}
