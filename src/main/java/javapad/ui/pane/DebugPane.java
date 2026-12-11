package javapad.ui.pane;

import javapad.ui.Icons;
import javapad.ui.Theme;
import javapad.ui.editor.Location;
import javapad.run.Debugger;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.ToolBar;
import org.eclipse.swt.widgets.ToolItem;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeColumn;
import org.eclipse.swt.widgets.TreeItem;

// The debugger's view of a suspended program: the call stack of the stopped thread, the parameters and local
// variables of the selected frame with their values, and the buttons that continue or step it.
public class DebugPane {
	private final Composite composite;
	private final ToolBar toolbar;
	private final ToolItem resume;
	private final ToolItem into;
	private final ToolItem over;
	private final ToolItem out;
	private final ToolItem stop;
	private final Label status;
	private final Tree stack;
	private final Tree variables;
	private Runnable resumeHandler;
	private Runnable intoHandler;
	private Runnable overHandler;
	private Runnable outHandler;
	private Runnable stopHandler;
	private Consumer<Location> opener;
	// the debugger of the session on show, null when nothing is stopped
	private Debugger debugger;
	private List<Debugger.Frame> frames;

	public DebugPane(Composite parent, Theme theme) {
		composite = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 4;
		layout.marginHeight = 2;
		layout.verticalSpacing = 3;
		composite.setLayout(layout);
		toolbar = new ToolBar(composite, SWT.FLAT);
		toolbar.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		resume = tool("Continue (F8)", Icons.RUN, () -> fire(resumeHandler));
		into = tool("Step Into (Shift+F5)", Icons.STEP_INTO, () -> fire(intoHandler));
		over = tool("Step Over (F6)", Icons.STEP_OVER, () -> fire(overHandler));
		out = tool("Step Out (F7)", Icons.STEP_OUT, () -> fire(outHandler));
		stop = tool("Stop", Icons.STOP, () -> fire(stopHandler));
		status = new Label(composite, SWT.NONE);
		status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		SashForm sash = new SashForm(composite, SWT.VERTICAL);
		sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		stack = new Tree(sash, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		stack.setHeaderVisible(true);
		TreeColumn frameColumn = new TreeColumn(stack, SWT.NONE);
		frameColumn.setText("Call Stack");
		frameColumn.setWidth(760);
		variables = new Tree(sash, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		variables.setHeaderVisible(true);
		TreeColumn name = new TreeColumn(variables, SWT.NONE);
		name.setText("Variable");
		name.setWidth(220);
		TreeColumn value = new TreeColumn(variables, SWT.NONE);
		value.setText("Value");
		value.setWidth(380);
		TreeColumn type = new TreeColumn(variables, SWT.NONE);
		type.setText("Type");
		type.setWidth(160);
		sash.setWeights(new int[] {50, 50});
		stack.addListener(SWT.Selection, e -> selected());
		variables.addListener(SWT.Expand, e -> expanded((TreeItem)e.item));
		restyle(theme);
		clear();
	}

	ToolItem tool(String label, int icon, Runnable action) {
		ToolItem item = new ToolItem(toolbar, SWT.PUSH);
		Image image = Icons.create(toolbar.getDisplay(), icon);
		item.setImage(image);
		item.setToolTipText(label);
		item.addListener(SWT.Selection, e -> action.run());
		item.addListener(SWT.Dispose, e -> image.dispose());
		return item;
	}

	static void fire(Runnable action) {
		if(action != null) {
			action.run();
		}
	}

	public Control getControl() {
		return composite;
	}

	public void setOpener(Consumer<Location> opener) {
		this.opener = opener;
	}

	public void setActions(Runnable resume, Runnable into, Runnable over, Runnable out, Runnable stop) {
		resumeHandler = resume;
		intoHandler = into;
		overHandler = over;
		outHandler = out;
		stopHandler = stop;
	}

	public void restyle(Theme theme) {
		composite.setBackground(theme.chrome);
		status.setBackground(theme.chrome);
		status.setForeground(theme.foreground);
		for(Tree tree : new Tree[] {stack, variables}) {
			tree.setBackground(theme.background);
			tree.setForeground(theme.foreground);
			tree.setHeaderBackground(theme.chrome);
			tree.setHeaderForeground(theme.foreground);
		}
	}

	// Shows where the program stopped: the frames of the thread, and the variables of the top frame.
	public void stopped(Debugger.State state, Debugger debugger) {
		this.debugger = debugger;
		frames = state.frames;
		Debugger.Frame top = frames.isEmpty() ? null : frames.get(0);
		status.setText(top == null ? "Suspended" : "Stopped in " + top.method + " (" + top.sourceName + ":" + top.line + ")");
		stack.setRedraw(false);
		try {
			stack.removeAll();
			TreeItem thread = new TreeItem(stack, SWT.NONE);
			thread.setText("Thread: " + state.thread);
			thread.setExpanded(true);
			TreeItem selected = null;
			for(Debugger.Frame frame : frames) {
				TreeItem item = new TreeItem(thread, SWT.NONE);
				item.setData(Integer.valueOf(frame.index));
				item.setText(frame.method + "  (" + frame.sourceName + ":" + frame.line + ")");
				if(frame.index == 0) {
					selected = item;
				}
			}
			if(selected != null) {
				stack.setSelection(selected);
			}
		} finally {
			stack.setRedraw(true);
		}
		showVariables(0);
		setEnabled(true);
	}

	public void running() {
		status.setText("Running");
		setEnabled(false);
		stop.setEnabled(true);
	}

	public void clear() {
		debugger = null;
		frames = null;
		stack.removeAll();
		variables.removeAll();
		status.setText("Not debugging");
		setEnabled(false);
	}

	void setEnabled(boolean stopped) {
		resume.setEnabled(stopped);
		into.setEnabled(stopped);
		over.setEnabled(stopped);
		out.setEnabled(stopped);
	}

	// Selecting a frame shows its variables and opens its file.
	void selected() {
		TreeItem[] selection = stack.getSelection();
		if(selection.length == 0 || !(selection[0].getData() instanceof Integer) || frames == null) {
			return;
		}
		int index = (Integer)selection[0].getData();
		showVariables(index);
		if(opener != null && index >= 0 && index < frames.size()) {
			Debugger.Frame frame = frames.get(index);
			if(frame.file != null) {
				opener.accept(new Location(frame.file, frame.line, 1));
			}
		}
	}

	// The parameters and locals of a frame, with "this" on its own and the fields of objects below them.
	void showVariables(int index) {
		variables.setRedraw(false);
		try {
			variables.removeAll();
			if(debugger == null) {
				return;
			}
			List<Debugger.Variable> parameters = new ArrayList<Debugger.Variable>();
			List<Debugger.Variable> locals = new ArrayList<Debugger.Variable>();
			List<Debugger.Variable> all = debugger.variables(index);
			for(Debugger.Variable v : all) {
				if(v.name.equals("this")) {
					addVariable(variables, v);
				} else if(v.argument) {
					parameters.add(v);
				} else {
					locals.add(v);
				}
			}
			group("Parameters", parameters);
			group("Locals", locals);
			if(all.isEmpty()) {
				new TreeItem(variables, SWT.NONE).setText(new String[] {"No variables", "", ""});
			}
		} finally {
			variables.setRedraw(true);
		}
	}

	void group(String name, List<Debugger.Variable> list) {
		if(list.isEmpty()) {
			return;
		}
		TreeItem group = new TreeItem(variables, SWT.NONE);
		group.setText(new String[] {name + " (" + list.size() + ")", "", ""});
		group.setExpanded(true);
		for(Debugger.Variable v : list) {
			addVariable(group, v);
		}
	}

	void expanded(TreeItem item) {
		if(debugger == null || !(item.getData() instanceof Debugger.Variable) || item.getData("filled") != null) {
			return;
		}
		item.setData("filled", Boolean.TRUE);
		item.removeAll();
		for(Debugger.Variable child : debugger.children((Debugger.Variable)item.getData())) {
			addVariable(item, child);
		}
	}

	void addVariable(Tree parent, Debugger.Variable variable) {
		fill(new TreeItem(parent, SWT.NONE), variable);
	}

	void addVariable(TreeItem parent, Debugger.Variable variable) {
		fill(new TreeItem(parent, SWT.NONE), variable);
	}

	void fill(TreeItem item, Debugger.Variable variable) {
		item.setData(variable);
		item.setText(new String[] {variable.name, variable.value, variable.type});
		if(variable.expandable()) {
			new TreeItem(item, SWT.NONE).setText("...");
		}
	}
}
