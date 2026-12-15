package javapad.ui.dialog;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;

public class CommandDialog {
	private final Shell parent;
	private final Function<String, List<String>> search;
	private Shell shell;
	private Text text;
	private Table list;
	private Font boldFont;
	private String query = "";
	private List<String> currentLabels = new ArrayList<String>();
	private final String title;
	private String result;

	public CommandDialog(Shell parent, Function<String, List<String>> search) {
		this(parent, search, "Run Command");
	}

	public CommandDialog(Shell parent, Function<String, List<String>> search, String title) {
		this.parent = parent;
		this.search = search;
		this.title = title;
	}

	public String open() {
		return open(null);
	}

	public String open(Runnable shown) {
		GridLayout layout = new GridLayout(1, false);
		layout.verticalSpacing = 2;
		layout.marginWidth = 2;
		layout.marginHeight = 2;
		shell = new Shell(parent, SWT.DIALOG_TRIM | SWT.APPLICATION_MODAL | SWT.RESIZE);
		shell.setLayout(layout);
		shell.setSize(560, 380);
		shell.setText(title);
		Rectangle b = parent.getBounds();
		Point size = shell.getSize();
		shell.setLocation(b.x + (b.width - size.x) / 2, b.y + (b.height - size.y) / 3);
		text = new Text(shell, SWT.BORDER);
		list = new Table(shell, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
		list.setHeaderVisible(false);
		list.setLinesVisible(false);
		new TableColumn(list, SWT.NONE);
		boldFont = MatchDrawing.boldVariant(list.getFont());
		shell.addListener(SWT.Dispose, e -> {
			if(boldFont != null && !boldFont.isDisposed()) {
				boldFont.dispose();
			}
		});
		list.addListener(SWT.MeasureItem, e -> measure(e));
		list.addListener(SWT.PaintItem, e -> paint(e));
		text.setLayoutData(new GridData(SWT.FILL, SWT.NONE, true, false));
		list.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		list.addListener(SWT.DefaultSelection, e -> accept());
		list.addListener(SWT.FocusIn, e -> text.setFocus());
		list.addListener(SWT.MouseDoubleClick, e -> accept());
		text.addListener(SWT.Modify, e -> refresh());
		text.addListener(SWT.KeyDown, e -> key(e));
		refresh();
		shell.open();
		text.setFocus();
		if(shown != null) {
			parent.getDisplay().timerExec(400, shown);
		}
		Display display = parent.getDisplay();
		while(!shell.isDisposed()) {
			if(!display.readAndDispatch()) {
				display.sleep();
			}
		}
		return result;
	}

	public void setText(String s) {
		if(text != null && !text.isDisposed()) {
			text.setText(s);
			text.setSelection(s.length());
		}
	}

	public void close() {
		if(shell != null && !shell.isDisposed()) {
			shell.dispose();
		}
	}

	void key(Event e) {
		if(e.keyCode == SWT.ESC) {
			e.doit = false;
			shell.dispose();
		} else if(e.keyCode == SWT.ARROW_UP) {
			e.doit = false;
			move(-1);
		} else if(e.keyCode == SWT.ARROW_DOWN) {
			e.doit = false;
			move(1);
		} else if(e.keyCode == SWT.PAGE_UP) {
			e.doit = false;
			move(-10);
		} else if(e.keyCode == SWT.PAGE_DOWN) {
			e.doit = false;
			move(10);
		} else if(e.keyCode == SWT.CR || e.keyCode == SWT.KEYPAD_CR || e.keyCode == SWT.LF) {
			e.doit = false;
			accept();
		}
	}

	void move(int delta) {
		int count = list.getItemCount();
		if(count == 0) {
			return;
		}
		int index = Math.max(0, Math.min(count - 1, list.getSelectionIndex() + delta));
		list.setSelection(index);
		list.showSelection();
	}

	public void accept() {
		if(list.getItemCount() == 0) {
			return;
		}
		int index = list.getSelectionIndex() >= 0 ? list.getSelectionIndex() : 0;
		result = currentLabels.get(index);
		shell.dispose();
	}

	void refresh() {
		query = text.getText();
		currentLabels = search.apply(query);
		list.removeAll();
		// the items carry no text: the labels are painted (with their matches bold) from currentLabels
		for(int i = 0; i < currentLabels.size(); i++) {
			new TableItem(list, SWT.NONE);
		}
		list.getColumn(0).pack();
		if(list.getItemCount() > 0) {
			list.select(0);
		}
	}

	// The matched parts of each label are drawn bold, in groups where the typed words touched.
	void measure(Event e) {
		int index = list.indexOf((TableItem)e.item);
		if(index < 0 || index >= currentLabels.size()) {
			return;
		}
		String label = currentLabels.get(index);
		e.width = MatchDrawing.width(e.gc, list.getFont(), boldFont, label, CommandList.highlights(query, label)) + 8;
	}

	void paint(Event e) {
		int index = list.indexOf((TableItem)e.item);
		if(index < 0 || index >= currentLabels.size()) {
			return;
		}
		String label = currentLabels.get(index);
		boolean selected = (e.detail & SWT.SELECTED) != 0;
		GC gc = e.gc;
		gc.setFont(list.getFont());
		int y = e.y + Math.max(0, (e.height - gc.getFontMetrics().getHeight()) / 2);
		if(selected) {
			gc.setForeground(list.getDisplay().getSystemColor(SWT.COLOR_LIST_SELECTION_TEXT));
		}
		MatchDrawing.draw(gc, list.getFont(), boldFont, label, CommandList.highlights(query, label), e.x + 3, y);
	}
}
