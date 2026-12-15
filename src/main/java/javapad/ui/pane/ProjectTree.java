package javapad.ui.pane;

import javapad.ui.Icons;
import javapad.ui.Theme;
import javapad.ui.editor.EditorTabs;
import javapad.ui.editor.ProblemMarks;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javapad.feature.git.engine.GitStatus;
import javapad.model.EclipseProject;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DragSource;
import org.eclipse.swt.dnd.DragSourceAdapter;
import org.eclipse.swt.dnd.DragSourceEvent;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;

public class ProjectTree {
	private final Tree tree;
	private final boolean sourcesOnly;
	private EclipseProject project;
	private Consumer<File> opener;
	// set when the project is in a git repository: tells which files are untracked, so their names are greyed
	private Predicate<File> untracked;
	// set when the project is in a git repository: tells which files, and folders holding files, have a merge conflict
	private Predicate<File> conflicts;
	// set when the project is in a git repository: tells which files are modified, so their names are green
	private Predicate<File> modified;
	private Color grey;
	private Theme theme;
	private GitStatus branch;
	// the files with errors and every folder above them, as real paths
	private Set<File> withErrors = new HashSet<File>();
	private final Map<File, File> realPaths = new HashMap<File, File>();
	// the icons of the items, one image per kind, made on first use
	private final Map<Icons.Icon, Image> icons = new EnumMap<Icons.Icon, Image>(Icons.Icon.class);

	public ProjectTree(Composite parent, boolean sourcesOnly) {
		this.sourcesOnly = sourcesOnly;
		tree = new Tree(parent, SWT.BORDER | SWT.MULTI | SWT.V_SCROLL | SWT.H_SCROLL);
		tree.addListener(SWT.PaintItem, e -> {
			paintName(e);
			paintBranch(e);
			paintError(e);
			paintConflict(e);
		});
		tree.addListener(SWT.Expand, e -> fill((TreeItem)e.item));
		tree.addListener(SWT.Dispose, e -> {
			disposeColor();
			for(Image image : icons.values()) {
				image.dispose();
			}
			icons.clear();
		});
		tree.addListener(SWT.DefaultSelection, e -> {
			if(tree.getSelectionCount() != 1) {
				return;
			}
			File f = selected();
			if(f == null) {
				return;
			}
			if(f.isFile() && opener != null) {
				opener.accept(f);
			} else if(f.isDirectory()) {
				toggle(tree.getSelection()[0]);
			}
		});
	}

	// Drag and drop within the tree: dropping a file or folder on a folder (or beside a file, into its folder) calls the mover with the dragged file and the target folder.
	public void setMover(BiConsumer<File, File> mover) {
		Transfer[] types = {TextTransfer.getInstance()};
		DragSource source = new DragSource(tree, DND.DROP_MOVE);
		source.setTransfer(types);
		List<File> dragged = new ArrayList<File>();
		source.addDragListener(new DragSourceAdapter() {
			public void dragStart(DragSourceEvent e) {
				dragged.clear();
				dragged.addAll(topmost(selectedFiles()));
				e.doit = !dragged.isEmpty() && project != null && !dragged.contains(project.root);
			}

			public void dragSetData(DragSourceEvent e) {
				StringBuilder sb = new StringBuilder();
				for(File f : dragged) {
					sb.append(sb.length() == 0 ? "" : "\n").append(f.getPath());
				}
				e.data = sb.toString();
			}
		});
		DropTarget target = new DropTarget(tree, DND.DROP_MOVE);
		target.setTransfer(types);
		target.addDropListener(new DropTargetAdapter() {
			public void dragOver(DropTargetEvent e) {
				e.feedback = DND.FEEDBACK_SELECT | DND.FEEDBACK_SCROLL | DND.FEEDBACK_EXPAND;
				e.detail = dropDir(e) == null ? DND.DROP_NONE : DND.DROP_MOVE;
			}

			public void drop(DropTargetEvent e) {
				File dir = dropDir(e);
				List<File> files = new ArrayList<File>(dragged);
				dragged.clear();
				if(dir != null) {
					for(File f : files) {
						mover.accept(f, dir);
					}
				}
			}

			// the folder the drop lands in, or null when it cannot take every dragged file
			private File dropDir(DropTargetEvent e) {
				TreeItem over = tree.getItem(tree.toControl(e.x, e.y));
				if(dragged.isEmpty() || over == null || !(over.getData() instanceof File)) {
					return null;
				}
				File dir = (File)over.getData();
				if(!dir.isDirectory()) {
					dir = dir.getParentFile();
				}
				if(dir == null) {
					return null;
				}
				boolean anyMoves = false;
				for(File f : dragged) {
					if(dir.toPath().startsWith(f.toPath())) {
						return null;
					}
					anyMoves |= !dir.equals(f.getParentFile());
				}
				return anyMoves ? dir : null;
			}
		});
	}

	// The branch and its commits ahead (up arrow) and behind (down arrow), shown after the name of the project folder; null for none.
	public void setBranch(GitStatus status) {
		branch = status == null || status.branch.isEmpty() ? null : status;
		for(TreeItem top : tree.getItems()) {
			if(project != null && project.root.equals(top.getData())) {
				top.setText(label(top.getData(), top.getText()));
			}
		}
		tree.redraw();
	}

	// the branch and its arrows, in square brackets
	String info() {
		String s = branch.branch;
		if(branch.ahead > 0) {
			s += " \u2191" + branch.ahead;
		}
		if(branch.behind > 0) {
			s += " \u2193" + branch.behind;
		}
		return "[" + s + "]";
	}

	// the name of an item; the project folder's also carries the branch
	String label(Object data, String current) {
		String name = current;
		int gap = name.indexOf("  ");
		if(gap >= 0) {
			name = name.substring(0, gap);
		}
		if(branch == null || project == null || !project.root.equals(data)) {
			return name;
		}
		return name + "  " + info();
	}

	// Where an item's text starts: getBounds(0) starts at its icon, so anything drawn over the text (the
	// coloured names below, the branch, the marks) must start here instead, or it covers the icon and
	// lands over the toolkit's own drawing of the text. The text bounds start at the first glyph's ink,
	// a couple of pixels right of where drawString puts the origin, hence the -2.
	static int textLeft(TreeItem item) {
		return item.getTextBounds(0).x - 2;
	}

	// the branch and arrows are drawn over the plain text in one colour of their own
	// With a paint listener on the tree the toolkit ignores the colour of an item, so the name of a coloured item (untracked, modified) is drawn here.
	void paintName(Event e) {
		if(theme == null || !(e.item instanceof TreeItem) || (e.detail & SWT.SELECTED) != 0) {
			return;
		}
		TreeItem item = (TreeItem)e.item;
		Color color = item.getForeground();
		if(color.equals(tree.getForeground()) || item.getData() == null) {
			return;
		}
		String name = item.getText();
		if(item.getData().equals(project == null ? null : project.root) && name.indexOf("  ") > 0) {
			// the project's name, without the branch that is drawn after it
			name = name.substring(0, name.indexOf("  "));
		}
		Rectangle b = item.getBounds(0);
		int x = textLeft(item);
		Point extent = e.gc.stringExtent(name);
		e.gc.setBackground(theme.sidebar);
		e.gc.fillRectangle(x, b.y, extent.x + 2, b.height);
		e.gc.setForeground(color);
		e.gc.drawString(name, x, b.y + (b.height - extent.y) / 2, true);
	}

	void paintBranch(Event e) {
		if(branch == null || theme == null || project == null || !(e.item instanceof TreeItem)) {
			return;
		}
		TreeItem item = (TreeItem)e.item;
		if(!project.root.equals(item.getData())) {
			return;
		}
		String text = item.getText();
		int gap = text.indexOf("  ");
		if(gap < 0) {
			return;
		}
		String name = text.substring(0, gap);
		String info = text.substring(gap + 2);
		GC gc = e.gc;
		Rectangle b = item.getBounds(0);
		int x = textLeft(item) + gc.stringExtent(name + "  ").x;
		boolean selected = (e.detail & SWT.SELECTED) != 0;
		gc.setBackground(selected ? tree.getDisplay().getSystemColor(SWT.COLOR_LIST_SELECTION) : theme.sidebar);
		gc.fillRectangle(x, b.y, gc.stringExtent(info).x + 2, b.height);
		gc.setForeground(theme.branch);
		gc.drawString(info, x, b.y + 2, true);
	}

	// Marks the files with errors in them, and the folders that hold them.
	public void setErrorFiles(Set<File> files) {
		realPaths.clear();
		Set<File> marked = new HashSet<File>();
		for(File f : files) {
			for(File up = EditorTabs.canonical(f); up != null; up = up.getParentFile()) {
				marked.add(up);
			}
		}
		if(!marked.equals(withErrors)) {
			withErrors = marked;
			tree.redraw();
		}
	}

	File realPath(File f) {
		File real = realPaths.get(f);
		if(real == null) {
			real = EditorTabs.canonical(f);
			realPaths.put(f, real);
		}
		return real;
	}

	// an error sign after the name (and branch) of an item with errors in it
	void paintError(Event e) {
		if(withErrors.isEmpty() || theme == null || !(e.item instanceof TreeItem)) {
			return;
		}
		TreeItem item = (TreeItem)e.item;
		if(!(item.getData() instanceof File) || !withErrors.contains(realPath((File)item.getData()))) {
			return;
		}
		Rectangle b = item.getBounds(0);
		int size = Math.max(7, Math.min(9, b.height - 8));
		int x = textLeft(item) + e.gc.stringExtent(item.getText()).x + 6;
		ProblemMarks.drawError(e.gc, theme, x, b.y + (b.height - size) / 2, size);
	}

	// Marks the files and folders the test calls conflicted; null removes the marks.
	public void setConflictTest(Predicate<File> test) {
		conflicts = test;
		tree.redraw();
	}

	// a sign after the name (and the error sign) of an item with a merge conflict in it
	void paintConflict(Event e) {
		if(conflicts == null || theme == null || !(e.item instanceof TreeItem)) {
			return;
		}
		TreeItem item = (TreeItem)e.item;
		if(!(item.getData() instanceof File) || !conflicts.test((File)item.getData())) {
			return;
		}
		Rectangle b = item.getBounds(0);
		int size = Math.max(7, Math.min(9, b.height - 8));
		int x = textLeft(item) + e.gc.stringExtent(item.getText()).x + 6;
		if(!withErrors.isEmpty() && withErrors.contains(realPath((File)item.getData()))) {
			x += size + 4;
		}
		ProblemMarks.drawConflict(e.gc, theme, x, b.y + (b.height - size) / 2, size);
	}

	public void restyle(Theme theme) {
		this.theme = theme;
		tree.setBackground(theme.sidebar);
		tree.setForeground(theme.sidebarText);
		disposeColor();
		// the name of an untracked file: the text colour half way to the background
		RGB text = theme.sidebarText.getRGB();
		RGB back = theme.sidebar.getRGB();
		grey = new Color(tree.getDisplay(), (text.red + back.red) / 2, (text.green + back.green) / 2, (text.blue + back.blue) / 2);
		for(TreeItem top : tree.getItems()) {
			decorate(top);
		}
	}

	// Greys the names of the files the test calls untracked; null removes the greying.
	public void setUntrackedTest(Predicate<File> test) {
		untracked = test;
		for(TreeItem top : tree.getItems()) {
			decorate(top);
		}
	}

	// Colours the names of the files the test calls modified green; null removes the colour.
	public void setModifiedTest(Predicate<File> test) {
		modified = test;
		for(TreeItem top : tree.getItems()) {
			decorate(top);
		}
		tree.redraw();
	}

	void decorate(TreeItem item) {
		item.setForeground(colorFor(item.getData()));
		for(TreeItem child : item.getItems()) {
			if(child.getData() instanceof File && !((File)child.getData()).getPath().equals(".")) {
				decorate(child);
			}
		}
	}

	Color colorFor(Object data) {
		if(untracked == null || grey == null || !(data instanceof File)) {
			return null;
		}
		if(untracked.test((File)data)) {
			return grey;
		}
		return modified != null && theme != null && modified.test((File)data) ? theme.modified : null;
	}

	void disposeColor() {
		if(grey != null) {
			grey.dispose();
			grey = null;
		}
	}

	// The icon of a file: the project itself, a source folder, a package (a folder inside a source folder),
	// another folder, a Java source file, or any other file.
	static Icons.Icon kindFor(EclipseProject project, File f) {
		if(project != null && project.root.equals(f)) {
			return Icons.Icon.PROJECT;
		}
		if(f.isDirectory()) {
			if(project != null && project.sourceFolders.contains(f)) {
				return Icons.Icon.SOURCE_FOLDER;
			}
			return project != null && project.isSource(f) ? Icons.Icon.PACKAGE : Icons.Icon.FOLDER;
		}
		return f.getName().endsWith(".java") ? Icons.Icon.JAVA_FILE : Icons.Icon.FILE;
	}

	Image iconFor(File f) {
		return icons.computeIfAbsent(kindFor(project, f), kind -> Icons.create(tree.getDisplay(), kind, Icons.SMALL));
	}

	public Tree getControl() {
		return tree;
	}

	public void setOpener(Consumer<File> opener) {
		this.opener = opener;
	}

	public void setProject(EclipseProject project) {
		this.project = project;
		refresh();
	}

	public File selected() {
		TreeItem[] sel = tree.getSelection();
		if(sel.length == 0) {
			return null;
		}
		return (File)sel[0].getData();
	}

	// Every selected file or folder, in tree order.
	public List<File> selectedFiles() {
		List<File> files = new ArrayList<File>();
		for(TreeItem item : tree.getSelection()) {
			if(item.getData() instanceof File) {
				files.add((File)item.getData());
			}
		}
		return files;
	}

	// The files without any folder of the list above them: acting on a folder acts on what is in it.
	public static List<File> topmost(List<File> files) {
		List<File> top = new ArrayList<File>();
		for(File f : files) {
			boolean inside = false;
			for(File other : files) {
				if(other != f && f.toPath().startsWith(other.toPath()) && !f.equals(other)) {
					inside = true;
					break;
				}
			}
			if(!inside && !top.contains(f)) {
				top.add(f);
			}
		}
		return top;
	}

	public void selectRoot() {
		if(tree.getItemCount() > 0) {
			tree.setSelection(tree.getItem(0));
		}
	}

	// Double-click or Enter on a folder opens it if it is closed and closes it if it is open.
	// Opening a folder opens its only subfolder too when it has exactly one, and that one's, down the chain while each has exactly one.
	void toggle(TreeItem item) {
		if(item.getExpanded()) {
			item.setExpanded(false);
			return;
		}
		TreeItem current = item;
		Set<Path> seen = new HashSet<Path>();
		while(current != null) {
			if(current.getData() instanceof File && !seen.add(real((File)current.getData()))) {
				break;
			}
			if(!current.getExpanded()) {
				if(!loaded(current)) {
					fill(current);
				}
				current.setExpanded(true);
			}
			current = onlySubfolder(current);
		}
	}

	// The only subfolder of a folder, or null when it does not have exactly one (files beside it do not matter).
	TreeItem onlySubfolder(TreeItem item) {
		TreeItem only = null;
		for(TreeItem child : item.getItems()) {
			if(!(child.getData() instanceof File)) {
				continue;
			}
			File f = (File)child.getData();
			if(f.getPath().equals(".") || !f.isDirectory()) {
				continue;
			}
			if(only != null) {
				return null;
			}
			only = child;
		}
		return only;
	}

	static boolean loaded(TreeItem item) {
		TreeItem[] kids = item.getItems();
		return !(kids.length == 1 && kids[0].getData() instanceof File && ((File)kids[0].getData()).getPath().equals("."));
	}

	// Expands the folders down to the file and selects it. Returns false when this tree does not show it.
	public boolean reveal(File file) {
		Path target = real(file);
		for(TreeItem top : tree.getItems()) {
			TreeItem found = descend(top, target);
			if(found != null) {
				tree.setSelection(found);
				tree.showItem(found);
				return true;
			}
		}
		return false;
	}

	static Path real(File f) {
		try {
			return f.toPath().toRealPath();
		} catch(IOException e) {
			return f.toPath().toAbsolutePath().normalize();
		}
	}

	TreeItem descend(TreeItem item, Path target) {
		if(!(item.getData() instanceof File)) {
			return null;
		}
		Path here = real((File)item.getData());
		if(here.equals(target)) {
			return item;
		}
		if(!target.startsWith(here)) {
			return null;
		}
		if(!loaded(item)) {
			fill(item);
		}
		item.setExpanded(true);
		for(TreeItem child : item.getItems()) {
			TreeItem found = descend(child, target);
			if(found != null) {
				return found;
			}
		}
		return null;
	}

	// the folders that are open, so a refresh can open them again
	void collectExpanded(TreeItem item, Set<File> into) {
		if(item.getExpanded() && item.getData() instanceof File) {
			into.add((File)item.getData());
			for(TreeItem child : item.getItems()) {
				collectExpanded(child, into);
			}
		}
	}

	void restoreExpanded(TreeItem item, Set<File> open) {
		for(TreeItem child : item.getItems()) {
			if(child.getData() instanceof File && open.contains(child.getData())) {
				fill(child);
				child.setExpanded(true);
				restoreExpanded(child, open);
			}
		}
	}

	// Rebuilds the tree from the disk, keeping the folders that were open.
	public void refresh() {
		Set<File> open = new HashSet<File>();
		for(TreeItem top : tree.getItems()) {
			collectExpanded(top, open);
		}
		List<File> selection = selectedFiles();
		build();
		for(TreeItem top : tree.getItems()) {
			restoreExpanded(top, open);
		}
		List<TreeItem> items = new ArrayList<TreeItem>();
		for(File f : selection) {
			TreeItem found = find(f);
			if(found != null) {
				items.add(found);
			}
		}
		if(!items.isEmpty()) {
			tree.setSelection(items.toArray(new TreeItem[0]));
			tree.showItem(items.get(0));
		}
	}

	TreeItem find(File file) {
		Path target = real(file);
		for(TreeItem top : tree.getItems()) {
			TreeItem found = descend(top, target);
			if(found != null) {
				return found;
			}
		}
		return null;
	}

	void build() {
		tree.removeAll();
		if(project == null) {
			return;
		}
		if(sourcesOnly) {
			for(File src : project.sourceFolders) {
				TreeItem top = new TreeItem(tree, SWT.NONE);
				top.setText(label(src, src.equals(project.root) ? project.name : project.relative(src)));
				top.setData(src);
				top.setImage(iconFor(src));
				top.setForeground(colorFor(src));
				fill(top);
				top.setExpanded(true);
			}
			return;
		}
		TreeItem root = new TreeItem(tree, SWT.NONE);
		root.setText(label(project.root, project.name));
		root.setData(project.root);
		root.setImage(iconFor(project.root));
		root.setForeground(colorFor(project.root));
		fill(root);
		root.setExpanded(true);
		for(TreeItem child : root.getItems()) {
			File f = (File)child.getData();
			if(project.isSource(new File(f, "x")) || project.sourceFolders.contains(f)) {
				child.setExpanded(true);
				fill(child);
			}
		}
	}

	boolean hidden(File f) {
		String n = f.getName();
		if(n.equals(".git") || n.equals(".javapad")) {
			return true;
		}
		return f.equals(project.outputFolder);
	}

	boolean containsJava(File dir) {
		File[] children = dir.listFiles();
		if(children == null) {
			return false;
		}
		for(File f : children) {
			if(hidden(f)) {
				continue;
			}
			if(f.isDirectory() ? containsJava(f) : f.getName().endsWith(".java")) {
				return true;
			}
		}
		return false;
	}

	void fill(TreeItem item) {
		File dir = (File)item.getData();
		if(!dir.isDirectory()) {
			return;
		}
		item.removeAll();
		File[] children = dir.listFiles();
		if(children == null) {
			return;
		}
		Arrays.sort(children, (a, b) -> {
			if(a.isDirectory() != b.isDirectory()) {
				return a.isDirectory() ? -1 : 1;
			}
			return a.getName().compareToIgnoreCase(b.getName());
		});
		for(File f : children) {
			if(hidden(f)) {
				continue;
			}
			if(sourcesOnly && !(f.isDirectory() ? containsJava(f) : f.getName().endsWith(".java"))) {
				continue;
			}
			TreeItem child = new TreeItem(item, SWT.NONE);
			child.setText(f.getName());
			child.setData(f);
			child.setImage(iconFor(f));
			child.setForeground(colorFor(f));
			if(f.isDirectory()) {
				new TreeItem(child, SWT.NONE).setData(new File("."));
			}
		}
	}
}
