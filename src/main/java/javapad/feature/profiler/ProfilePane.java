package javapad.feature.profiler;

import javapad.lang.Outline;
import javapad.feature.profiler.Profile;
import javapad.ui.FileUtil;
import javapad.ui.Theme;
import javapad.ui.editor.Location;

import java.io.File;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javapad.model.EclipseProject;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeColumn;
import org.eclipse.swt.widgets.TreeItem;

// The call tree of a profiled run: each thread, its entry point and the methods it called, with a bar
// for the time each item took (including what it called) and the time as text.
public class ProfilePane {
	static final int BAR_WIDTH = 180;
	static final int BAR_HEIGHT = 12;

	private final Composite composite;
	private final Label summary;
	private final Tree tree;
	private final Theme theme;
	// the bar image of each width, shared by the items with that width
	private final Map<Integer, Image> bars = new HashMap<Integer, Image>();
	private Profile profile;
	private EclipseProject project;
	private Consumer<Location> opener;

	public ProfilePane(Composite parent, Theme theme) {
		this.theme = theme;
		composite = new Composite(parent, SWT.NONE);
		GridLayout layout = new GridLayout(1, false);
		layout.marginWidth = 4;
		layout.marginHeight = 2;
		layout.verticalSpacing = 3;
		composite.setLayout(layout);
		summary = new Label(composite, SWT.NONE);
		summary.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
		tree = new Tree(composite, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
		tree.setFont(theme.font);
		tree.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		tree.setHeaderVisible(true);
		TreeColumn method = new TreeColumn(tree, SWT.LEFT);
		method.setText("Method");
		method.setWidth(340);
		TreeColumn bar = new TreeColumn(tree, SWT.LEFT);
		bar.setText("Time");
		bar.setWidth(BAR_WIDTH + 10);
		TreeColumn self = new TreeColumn(tree, SWT.RIGHT);
		self.setText("Self");
		self.setWidth(80);
		TreeColumn total = new TreeColumn(tree, SWT.RIGHT);
		total.setText("Total");
		total.setWidth(80);
		tree.addListener(SWT.Dispose, e -> disposeBars());
		tree.addListener(SWT.DefaultSelection, e -> {
			TreeItem[] selected = tree.getSelection();
			if(selected.length > 0 && selected[0].getItemCount() > 0) {
				selected[0].setExpanded(!selected[0].getExpanded());
			}
		});
		Menu menu = new Menu(tree);
		MenuItem open = new MenuItem(menu, SWT.PUSH);
		open.setText("Open in Editor");
		open.addListener(SWT.Selection, e -> openSelected());
		menu.addListener(SWT.Show, e -> open.setEnabled(locationOf(selectedNode()) != null));
		tree.setMenu(menu);
		clear();
	}

	// Where the selected method is declared is opened by the main editor.
	public void setOpener(Consumer<Location> opener) {
		this.opener = opener;
	}

	public void setProject(EclipseProject project) {
		this.project = project;
	}

	public Control getControl() {
		return composite;
	}

	public void clear() {
		profile = null;
		tree.removeAll();
		disposeBars();
		summary.setText("No profile yet: Run > Profile runs the project's main class under the profiler.");
	}

	// Shows the call tree: threads first, then each thread's entry points and the methods they called.
	public void setProfile(Profile profile) {
		this.profile = profile;
		tree.setRedraw(false);
		disposeBars();
		try {
			tree.removeAll();
			// the longest total time, which fills the bar's outline
			long max = 1;
			for(Profile.ThreadNode thread : profile.threads()) {
				max = Math.max(max, thread.total);
			}
			for(Profile.ThreadNode thread : profile.threads()) {
				TreeItem threadItem = item(null, thread.name, -1, thread.total, max);
				for(Profile.Node entry : thread.entries()) {
					TreeItem entryItem = item(threadItem, entry.label(), entry.self, entry.total, max);
					entryItem.setData(entry);
					addChildren(entryItem, entry, max);
					entryItem.setExpanded(true);
				}
				threadItem.setExpanded(true);
			}
		} finally {
			tree.setRedraw(true);
		}
		summary.setText(profile.samples() + " samples, " + Profile.duration(profile.cpuNanos()) + " on the CPU");
	}

	// Fills the calls below an item, without recursing, so deep stacks cannot overflow the stack.
	private void addChildren(TreeItem rootItem, Profile.Node rootNode, long max) {
		Deque<TreeItem> items = new ArrayDeque<TreeItem>();
		Deque<Profile.Node> nodes = new ArrayDeque<Profile.Node>();
		items.push(rootItem);
		nodes.push(rootNode);
		while(!items.isEmpty()) {
			TreeItem parent = items.pop();
			for(Profile.Node child : nodes.pop().children()) {
				TreeItem childItem = item(parent, child.label(), child.self, child.total, max);
				childItem.setData(child);
				items.push(childItem);
				nodes.push(child);
			}
		}
	}

	// A row; self is -1 where it does not apply, such as for a thread.
	private TreeItem item(TreeItem parent, String label, long self, long total, long max) {
		TreeItem item = parent == null ? new TreeItem(tree, SWT.NONE) : new TreeItem(parent, SWT.NONE);
		item.setText(0, label);
		item.setImage(1, bar(total, max));
		item.setText(2, self < 0 ? "" : Profile.duration(profile.timeOf(self)));
		item.setText(3, Profile.duration(profile.timeOf(total)));
		return item;
	}

	// The selected method, or null when a thread or nothing is selected.
	Profile.Node selectedNode() {
		TreeItem[] selected = tree.getSelection();
		if(selected.length == 0 || !(selected[0].getData() instanceof Profile.Node)) {
			return null;
		}
		return (Profile.Node)selected[0].getData();
	}

	void openSelected() {
		Location location = locationOf(selectedNode());
		if(location != null && opener != null) {
			opener.accept(location);
		}
	}

	// Where the method is declared in the project's source, or null when it is not there.
	Location locationOf(Profile.Node node) {
		if(node == null || project == null) {
			return null;
		}
		File file = project.sourceFor(Profile.ownerType(node.type));
		if(file == null) {
			return null;
		}
		int[] at = methodAt(FileUtil.contentOf(file), node.type, node.method);
		return at == null ? null : new Location(file, at[0], at[1]);
	}

	// {line, column} of the method declared in a source text, or of the type or enclosing method when it is
	// not written there (an implicit constructor, a lambda), or null. The type may name a nested or hidden
	// class, as the profiler writes it (p.Outer$Inner, p.Outer$$Lambda.0x...).
	static int[] methodAt(String content, String type, String method) {
		type = Profile.ownerType(type);
		List<Outline.Node> declarations = Outline.flatten(Outline.parse(content));
		String simple = type.substring(type.lastIndexOf('.') + 1);
		simple = simple.substring(simple.lastIndexOf('$') + 1);
		int[] found = declared(declarations, simple, method, false);
		if(found != null) {
			return found;
		}
		// a lambda's synthetic method: open the method it was written in
		String enclosing = lambdaOwner(method);
		if(enclosing != null) {
			found = declared(declarations, simple, enclosing, false);
			if(found != null) {
				return found;
			}
		}
		// nothing written under that name: open where the type is declared
		return declared(declarations, simple, null, true);
	}

	static int[] declared(List<Outline.Node> declarations, String simple, String method, boolean typeOnly) {
		for(Outline.Node declaration : declarations) {
			if(typeOnly) {
				if(declaration.kind == Outline.Kind.TYPE && declaration.name.equals(simple)) {
					return new int[] {declaration.line, declaration.column};
				}
			} else if(simple.equals(declaration.owner)) {
				boolean matches = method.equals("<init>")
					? declaration.kind == Outline.Kind.CONSTRUCTOR
					: declaration.kind == Outline.Kind.METHOD && declaration.name.equals(method);
				if(matches) {
					return new int[] {declaration.line, declaration.column};
				}
			}
		}
		return null;
	}

	// The method a lambda's synthetic method belongs to ("lambda$main$0" runs inside main), or null.
	static String lambdaOwner(String method) {
		if(!method.startsWith("lambda$")) {
			return null;
		}
		int last = method.lastIndexOf('$');
		String owner = method.substring("lambda$".length(), last);
		return owner.isEmpty() || owner.indexOf('$') >= 0 ? null : owner;
	}

	// The filled width of a bar: the share of the longest total time, inside the outline.
	static int barWidth(long total, long max) {
		if(max <= 0 || total <= 0) {
			return 0;
		}
		// a time that rounds to nothing still shows as a line
		return (int)Math.max(1, Math.min(BAR_WIDTH - 2, Math.round((double)total / max * (BAR_WIDTH - 2))));
	}

	// A bar in its outline: the filled part is the share of the longest total time.
	private Image bar(long total, long max) {
		int width = barWidth(total, max);
		Image cached = bars.get(width);
		if(cached == null) {
			cached = new Image(tree.getDisplay(), BAR_WIDTH, BAR_HEIGHT);
			GC gc = new GC(cached);
			try {
				gc.setBackground(theme.background);
				gc.fillRectangle(0, 0, BAR_WIDTH, BAR_HEIGHT);
				gc.setForeground(theme.gutter);
				gc.drawRectangle(0, 0, BAR_WIDTH - 1, BAR_HEIGHT - 1);
				if(width > 0) {
					gc.setBackground(theme.branch);
					gc.fillRectangle(1, 1, width, BAR_HEIGHT - 2);
				}
			} finally {
				gc.dispose();
			}
			bars.put(width, cached);
		}
		return cached;
	}

	private void disposeBars() {
		for(Image image : bars.values()) {
			if(!image.isDisposed()) {
				image.dispose();
			}
		}
		bars.clear();
	}
}
