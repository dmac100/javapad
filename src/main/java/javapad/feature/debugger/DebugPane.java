package javapad.feature.debugger;

import javapad.ui.Icons;
import javapad.ui.Theme;
import javapad.ui.editor.Location;
import javapad.feature.debugger.Debugger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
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
	private final ToolItem drop;
	private final ToolItem stop;
	private final Label status;
	private final Tree stack;
	private final Tree variables;
	private final ReplPane repl;
	private Runnable resumeHandler;
	private Runnable intoHandler;
	private Runnable overHandler;
	private Runnable outHandler;
	private Runnable dropHandler;
	private Runnable stopHandler;
	private Consumer<Location> opener;
	// the debugger of the session on show, null when nothing is stopped
	private Debugger debugger;
	private List<Debugger.Frame> frames;
	private int selectedFrame;
	// the status without a notice, which a notice is added to
	private String statusBase = "Not debugging";
	// the variable paths that are open, so a step keeps them open with their new values
	private final Set<String> openPaths = new HashSet<String>();
	// the groups the user closed: groups start open, unlike variables
	private final Set<String> closedGroups = new HashSet<String>();
	// set while the variables tree is rebuilt, when its items' collapse events are not the user's
	private boolean rebuilding;

	public DebugPane(Composite parent, Theme theme) {
		composite = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 4;
		layout.marginHeight = 2;
		layout.verticalSpacing = 3;
		composite.setLayout(layout);
		toolbar = new ToolBar(composite, SWT.FLAT);
		toolbar.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		resume = tool("Continue (F8)", Icons.Icon.RUN, () -> fire(resumeHandler));
		into = tool("Step Into (Shift+F5)", Icons.Icon.STEP_INTO, () -> fire(intoHandler));
		over = tool("Step Over (F6)", Icons.Icon.STEP_OVER, () -> fire(overHandler));
		out = tool("Step Out (F7)", Icons.Icon.STEP_OUT, () -> fire(outHandler));
		drop = tool("Drop to Frame", Icons.Icon.DROP_FRAME, () -> fire(dropHandler));
		stop = tool("Stop", Icons.Icon.STOP, () -> fire(stopHandler));
		status = new Label(composite, SWT.NONE);
		status.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		// the REPL on the left, the stack and its variables on the right
		SashForm split = new SashForm(composite, SWT.HORIZONTAL);
		split.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		repl = new ReplPane(split, theme);
		repl.setAfterEval(() -> showVariables(selectedFrame));
		repl.setNotice(message -> status.setText(statusBase + " - " + message));
		SashForm right = new SashForm(split, SWT.VERTICAL);
		stack = new Tree(right, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		stack.setHeaderVisible(true);
		TreeColumn frameColumn = new TreeColumn(stack, SWT.NONE);
		frameColumn.setText("Call Stack");
		frameColumn.setWidth(360);
		variables = new Tree(right, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		variables.setHeaderVisible(true);
		TreeColumn name = new TreeColumn(variables, SWT.NONE);
		name.setText("Variable");
		name.setWidth(160);
		TreeColumn value = new TreeColumn(variables, SWT.NONE);
		value.setText("Value");
		value.setWidth(260);
		TreeColumn type = new TreeColumn(variables, SWT.NONE);
		type.setText("Type");
		type.setWidth(120);
		split.setWeights(new int[] {55, 45});
		right.setWeights(new int[] {45, 55});
		stack.addListener(SWT.Selection, e -> selected());
		variables.addListener(SWT.Expand, e -> expanded((TreeItem)e.item));
		variables.addListener(SWT.Collapse, e -> collapsed((TreeItem)e.item));
		restyle(theme);
		clear();
	}

	ToolItem tool(String label, Icons.Icon icon, Runnable action) {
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

	public void setClasspath(Supplier<String> classpath) {
		repl.setClasspath(classpath);
	}

	public void setCompleter(ReplPane.Completer completer) {
		repl.setCompleter(completer);
	}

	// Runs a snippet in the REPL (used by the headless automation).
	public void evaluateInRepl(String source, Consumer<List<String>> done) {
		repl.evaluate(source, done);
	}

	public void setActions(Runnable resume, Runnable into, Runnable over, Runnable out, Runnable drop, Runnable stop) {
		resumeHandler = resume;
		intoHandler = into;
		overHandler = over;
		outHandler = out;
		dropHandler = drop;
		stopHandler = stop;
	}

	// The frame whose variables are shown, 0 being the innermost.
	public int selectedFrame() {
		return selectedFrame;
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
		repl.restyle(theme);
	}

	// Shows where the program stopped: the frames of the thread, the variables of the top frame and a REPL that
	// knows its imports and variables.
	public void stopped(Debugger.State state, Debugger debugger, String sourceText) {
		this.debugger = debugger;
		frames = state.frames;
		Debugger.Frame top = frames.isEmpty() ? null : frames.get(0);
		setStatus(top == null ? "Suspended" : "Stopped in " + top.method + " (" + top.sourceName + ":" + top.line + ")");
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
		repl.prepare(top == null ? null : top.file, top == null ? "" : top.className, sourceText, debugger, 0);
		setEnabled(true);
	}

	// A debug session starts, before the first stop.
	public void started(Debugger debugger) {
		repl.started(debugger);
	}

	public void running() {
		setStatus("Running");
		setEnabled(false);
		stop.setEnabled(true);
	}

	public void clear() {
		debugger = null;
		frames = null;
		openPaths.clear();
		closedGroups.clear();
		stack.removeAll();
		variables.removeAll();
		repl.clear();
		setStatus("Not debugging");
		setEnabled(false);
	}

	// set while the program is stopped, so the buttons of the selected frame can be enabled
	private boolean stoppedState;

	void setStatus(String text) {
		statusBase = text;
		status.setText(text);
	}

	void setEnabled(boolean stopped) {
		stoppedState = stopped;
		resume.setEnabled(stopped);
		into.setEnabled(stopped);
		over.setEnabled(stopped);
		out.setEnabled(stopped);
		// there must be a caller to drop to
		drop.setEnabled(stopped && frames != null && frames.size() > 1);
		// Stop is live only while a session exists: stopped here, or running before the first stop
		// (when the pane has no debugger yet and running() enables it instead)
		stop.setEnabled(stopped || debugger != null);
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
		selectedFrame = index;
		if(drop != null && !drop.isDisposed()) {
			drop.setEnabled(stoppedState && frames != null && frames.size() > 1);
		}
		variables.setRedraw(false);
		rebuilding = true;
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
			rebuilding = false;
		}
		restoreExpansion();
	}

	// Opens again what was open before the step, after the tree is built: parents first, so a nested item is
	// expanded inside an expanded parent.
	void restoreExpansion() {
		if(openPaths.isEmpty()) {
			return;
		}
		variables.getDisplay().asyncExec(() -> {
			if(variables.isDisposed()) {
				return;
			}
			variables.setRedraw(false);
			try {
				expand(variables.getItems());
			} finally {
				variables.setRedraw(true);
			}
		});
	}

	void expand(TreeItem[] items) {
		for(TreeItem item : items) {
			String path = pathOf(item);
			if(item.getData("group") != null) {
				if(!closedGroups.contains(path) && item.getItemCount() > 0) {
					item.setExpanded(true);
				}
			} else if(openPaths.contains(path) && item.getItemCount() > 0) {
				item.setExpanded(true);
			}
			expand(item.getItems());
		}
	}

	void group(String name, List<Debugger.Variable> list) {
		if(list.isEmpty()) {
			return;
		}
		TreeItem group = new TreeItem(variables, SWT.NONE);
		group.setText(new String[] {name + " (" + list.size() + ")", "", ""});
		group.setData("path", name);
		group.setData("group", Boolean.TRUE);
		for(Debugger.Variable v : list) {
			addVariable(group, v);
		}
		// after the children: expanding an empty item does not open the row. A group the user closed stays closed.
		group.setExpanded(!closedGroups.contains(name));
	}

	// The path of an item in the variables tree, by name: Locals/box/value
	static String pathOf(TreeItem item) {
		Object path = item.getData("path");
		return path == null ? "" : (String)path;
	}

	static String childPath(String parent, String name) {
		return parent.isEmpty() ? name : parent + "/" + name;
	}

	void expanded(TreeItem item) {
		if(item.getData("group") != null) {
			if(!rebuilding) {
				closedGroups.remove(pathOf(item));
			}
			return;
		}
		if(!(item.getData() instanceof Debugger.Variable)) {
			return;
		}
		String path = pathOf(item);
		// the tree can report a collapse when the placeholder is replaced: it is not the user's
		boolean was = rebuilding;
		rebuilding = true;
		try {
			fillVariable(item, (Debugger.Variable)item.getData(), path);
		} finally {
			rebuilding = was;
		}
		openPaths.add(path);
	}

	// A closed item stays closed after a step.
	void collapsed(TreeItem item) {
		if(rebuilding) {
			return;
		}
		if(item.getData("group") != null) {
			closedGroups.add(pathOf(item));
		} else {
			openPaths.remove(pathOf(item));
		}
	}

	void fillVariable(TreeItem item, Debugger.Variable variable, String path) {
		if(item.getData("filled") != null || debugger == null) {
			return;
		}
		item.setData("filled", Boolean.TRUE);
		item.removeAll();
		for(Debugger.Variable child : debugger.children(variable)) {
			addVariable(item, child);
		}
	}

	void addVariable(Tree parent, Debugger.Variable variable) {
		fill(new TreeItem(parent, SWT.NONE), variable, "");
	}

	void addVariable(TreeItem parent, Debugger.Variable variable) {
		fill(new TreeItem(parent, SWT.NONE), variable, pathOf(parent));
	}

	void fill(TreeItem item, Debugger.Variable variable, String parentPath) {
		String path = childPath(parentPath, variable.name);
		item.setData(variable);
		item.setData("path", path);
		item.setText(new String[] {variable.name, variable.value, variable.type});
		if(variable.expandable()) {
			if(openPaths.contains(path)) {
				// it was open before the step: fill it, restoreExpansion opens it again with the new value
				fillVariable(item, variable, path);
			} else {
				new TreeItem(item, SWT.NONE).setText("...");
			}
		}
	}
}
