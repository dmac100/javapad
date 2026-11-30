package javapad.ui.dialog;

import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

// An unexpected error: what it was, its stack trace to read or copy, and the choice to carry on or leave.
public class ExceptionDialog {
	private final Shell dialog;
	private Button carryOn;

	// parent may be null; exit runs after the dialog closes if Exit was chosen
	public ExceptionDialog(Shell parent, Display display, String message, String trace, Runnable exit) {
		int style = SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL;
		dialog = parent == null ? new Shell(display, style) : new Shell(parent, style);
		dialog.setText("Unexpected Error");
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 14;
		layout.marginHeight = 12;
		layout.horizontalSpacing = 12;
		layout.verticalSpacing = 10;
		dialog.setLayout(layout);
		Label icon = new Label(dialog, SWT.NONE);
		icon.setImage(display.getSystemImage(SWT.ICON_ERROR));
		icon.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, false, false));
		Label label = new Label(dialog, SWT.WRAP);
		label.setText("JavaPad hit an error. You can continue, but save your work first if anything looks wrong.\n\n" + message);
		GridData labelData = new GridData(SWT.FILL, SWT.CENTER, true, false);
		labelData.widthHint = 560;
		label.setLayoutData(labelData);
		Text details = new Text(dialog, SWT.MULTI | SWT.READ_ONLY | SWT.BORDER | SWT.H_SCROLL | SWT.V_SCROLL);
		details.setText(trace);
		GridData detailsData = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
		detailsData.widthHint = 620;
		detailsData.heightHint = 260;
		details.setLayoutData(detailsData);
		Composite buttons = new Composite(dialog, SWT.NONE);
		buttons.setLayoutData(new GridData(SWT.END, SWT.CENTER, true, false, 2, 1));
		GridLayout row = new GridLayout(3, true);
		row.marginWidth = 0;
		row.marginHeight = 0;
		buttons.setLayout(row);
		button(buttons, "Copy", () -> {
			Clipboard clipboard = new Clipboard(display);
			clipboard.setContents(new Object[] {trace}, new Transfer[] {TextTransfer.getInstance()});
			clipboard.dispose();
		});
		button(buttons, "Exit JavaPad", () -> {
			dialog.dispose();
			exit.run();
		});
		carryOn = button(buttons, "Continue", () -> dialog.dispose());
		dialog.setDefaultButton(carryOn);
		dialog.pack();
		Rectangle area = parent == null ? display.getPrimaryMonitor().getClientArea() : parent.getBounds();
		Point size = dialog.getSize();
		dialog.setLocation(area.x + (area.width - size.x) / 2, area.y + (area.height - size.y) / 2);
	}

	private static Button button(Composite parent, String label, Runnable action) {
		Button b = new Button(parent, SWT.PUSH);
		b.setText(label);
		b.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
		b.addListener(SWT.Selection, e -> action.run());
		return b;
	}

	public Shell getShell() {
		return dialog;
	}

	// shows the dialog and returns when it is closed
	public void open() {
		dialog.open();
		carryOn.setFocus();
		Display display = dialog.getDisplay();
		while(!dialog.isDisposed()) {
			if(!display.readAndDispatch()) {
				display.sleep();
			}
		}
	}
}
