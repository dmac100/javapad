package javapad.ui.action;

import javapad.ui.dialog.ChoiceDialog;
import javapad.ui.dialog.ConfirmDialog;
import javapad.ui.dialog.QuickOutlineDialog;
import javapad.ui.editor.CodeAssist;
import javapad.ui.editor.EditorTab;
import javapad.ui.editor.Location;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javapad.lang.CodeModel;
import javapad.lang.JavaAnalyzer;
import javapad.lang.LibrarySource;
import javapad.lang.Navigator;
import javapad.lang.Outline;
import javapad.model.EclipseProject;
import javapad.run.TestFinder;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Shell;

// Open Declaration (F3), Open Implementation (Ctrl+T) and the other jumps. Analysis runs off the UI thread.
public class NavigationActions {
	private final Shell shell;
	private final CodeAssist assist;
	private final Consumer<Location> lineOpener;
	private final Consumer<File> fileOpener;
	private final Supplier<EclipseProject> project;
	private Consumer<Target> hierarchy;
	private Consumer<LibrarySource.View> libraryOpener;
	private final List<Location> backHistory = new ArrayList<Location>();
	private final List<Location> forwardHistory = new ArrayList<Location>();
	private Location currentLocation;
	private boolean recording = true;

	public static class Target {
		public Element element;
		public String key;
		public String description;
		public CodeModel.Place declaration;
		public CodeModel.Place variable;
		public boolean method;
		public boolean constructor;
		public boolean type;
		// set when the declaration is in a library
		public LibrarySource.Ref library;
		public boolean isAbstract;
	}

	public NavigationActions(Shell shell, CodeAssist assist, Consumer<Location> lineOpener, Consumer<File> fileOpener, Supplier<EclipseProject> project) {
		this.shell = shell;
		this.assist = assist;
		this.lineOpener = lineOpener;
		this.fileOpener = fileOpener;
		this.project = project;
	}

	public void setHierarchy(Consumer<Target> hierarchy) {
		this.hierarchy = hierarchy;
	}

	public void setLibraryOpener(Consumer<LibrarySource.View> opener) {
		this.libraryOpener = opener;
	}

	// Finds the source (or disassembles the class) on the worker thread, then shows it.
	void openLibrary(Target target, String title) {
		EclipseProject p = project.get();
		if(p == null) {
			return;
		}
		assist.submit(() -> LibrarySource.find(p, target.library, LibrarySource.defaultCache()), view -> {
			if(shell.isDisposed()) {
				return;
			}
			if(view == null) {
				info(title, "Neither source nor a class file was found for " + target.description + ".");
			} else {
				libraryOpener.accept(view);
			}
		});
	}

	public void callHierarchy(EditorTab tab, int offset) {
		currentLocation = locationOf(tab, offset);
		resolve(tab, offset, false, target -> {
			if(target == null || !target.method || target.key == null) {
				info("Call Hierarchy", "Put the cursor on a method or constructor.");
			} else if(hierarchy != null) {
				hierarchy.accept(target);
			}
		});
	}

	void info(String title, String message) {
		ConfirmDialog.message(shell, title, message, SWT.ICON_INFORMATION);
	}

	// every target is shown with its whole line selected
	void open(CodeModel.Place p) {
		lineOpener.accept(new Location(p.file, p.line, p.column));
	}

	// Finds what is at the offset, on the worker thread.
	void resolve(EditorTab tab, int offset, boolean forTypeHierarchy, Consumer<Target> done) {
		JavaAnalyzer analyzer = assist.analyzer();
		if(analyzer == null) {
			info("Navigate", "Open a project first.");
			return;
		}
		String content = tab.editor.getContent();
		assist.submit(() -> {
			JavaAnalyzer.Result r = analyzer.analyze(tab.file, content);
			if(r == null) {
				return null;
			}
			Element e = Navigator.elementAt(r, offset);
			CodeModel.Place variable = null;
			if(e != null && forTypeHierarchy) {
				Element asType = Navigator.typeOrMethod(e);
				if(asType != e) {
					variable = Navigator.declaration(r, e);
				}
				e = asType;
			}
			if(e == null) {
				return null;
			}
			Target t = new Target();
			t.variable = variable;
			t.element = e;
			t.key = Navigator.keyOf(e, r);
			t.method = e instanceof ExecutableElement;
			t.constructor = e.getKind() == ElementKind.CONSTRUCTOR;
			t.type = e instanceof TypeElement;
			t.description = Navigator.describe(e, r);
			t.declaration = Navigator.declaration(r, e);
			if(t.declaration == null && e != null && e.getKind().isField()) {
				t.declaration = fieldSource(project.get(), e);
			}
			if(t.declaration == null) {
				t.library = LibrarySource.refOf(r, e);
				t.isAbstract = e.getModifiers().contains(Modifier.ABSTRACT);
			}
			return t;
		}, done);
	}

	public void openDeclaration(EditorTab tab, int offset) {
		currentLocation = locationOf(tab, offset);
		resolve(tab, offset, false, target -> {
			if(target == null) {
				info("Open Declaration", "There is no declaration at the cursor.");
			} else if(target.declaration == null) {
				CodeModel model = assist.model();
				CodeModel.Place place = null;
				if(model != null && target.key != null) {
					CodeModel.MethodInfo m = model.method(target.key);
					CodeModel.TypeInfo t = model.type(target.key);
					place = m != null ? m.place : t != null ? t.place : null;
				}
				if(place != null) {
					open(place);
				} else if(target.library != null) {
					openLibrary(target, "Open Declaration");
				} else {
					info("Open Declaration", "There is no declaration to open for " + target.description + ".");
				}
			} else {
				open(target.declaration);
			}
		});
	}

	public void openImplementation(EditorTab tab, int offset) {
		currentLocation = locationOf(tab, offset);
		resolve(tab, offset, true, target -> {
			if(target != null && target.key == null && target.library != null) {
				// a field of a library
				openLibrary(target, "Open Implementation");
				return;
			}
			if(target == null || target.key == null) {
				info("Open Implementation", "Put the cursor on a method or a type.");
				return;
			}
			CodeModel model = assist.model();
			if(model == null) {
				info("Open Implementation", "The project is still being analyzed. Try again in a moment.");
				return;
			}
			if(target.constructor) {
				CodeModel.MethodInfo constructor = model.method(target.key);
				if(target.declaration != null) {
					open(target.declaration);
				} else if(constructor != null) {
					open(constructor.place);
				} else if(target.library != null) {
					openLibrary(target, "Open Implementation");
				} else {
					info("Open Implementation", "No implementation of " + target.description + " was found.");
				}
				return;
			}
			Map<String, CodeModel.Place> found = new LinkedHashMap<String, CodeModel.Place>();
			if(target.method) {
				for(CodeModel.MethodInfo m : model.implementers(target.key)) {
					found.put(label(m.display, m.place), m.place);
				}
			} else {
				for(CodeModel.TypeInfo t : model.allSubtypes(target.key)) {
					found.put(label(t.display, t.place), t.place);
				}
			}
			if(found.isEmpty() && target.variable != null) {
				// a field or variable whose type has no implementations here: go to the field itself
				open(target.variable);
				return;
			}
			if(found.isEmpty() && target.library != null && !inProject(target, model)) {
				openLibrary(target, "Open Implementation");
				return;
			}
			if(found.isEmpty()) {
				info("Open Implementation", "No implementations of " + target.description + " were found in this project.");
				return;
			}
			// a library method with code of its own is an implementation too, besides the project's overrides
			String own = null;
			if(target.method && target.library != null && !target.isAbstract && !inProject(target, model)) {
				own = target.description + "   (library)";
				found.put(own, null);
			}
			if(found.size() == 1) {
				open(found.values().iterator().next());
				return;
			}
			String pick = ChoiceDialog.choose(shell, (target.method ? "Implementations of " : "Subtypes of ") + target.description, new ArrayList<String>(found.keySet()));
			if(pick != null && pick.equals(own)) {
				openLibrary(target, "Open Implementation");
			} else if(pick != null) {
				open(found.get(pick));
			}
		});
	}


	public void visit(Location target) {
		if(!recording) {
			return;
		}
		if(currentLocation != null && !currentLocation.equals(target)) {
			backHistory.add(currentLocation);
			forwardHistory.clear();
		}
		currentLocation = target;
	}

	public void back() {
		if(backHistory.isEmpty()) {
			return;
		}
		recording = false;
		try {
			if(currentLocation != null) {
				forwardHistory.add(currentLocation);
			}
			Location target = backHistory.remove(backHistory.size() - 1);
			currentLocation = target;
			lineOpener.accept(target);
		} finally {
			recording = true;
		}
	}

	public void forward() {
		if(forwardHistory.isEmpty()) {
			return;
		}
		recording = false;
		try {
			if(currentLocation != null) {
				backHistory.add(currentLocation);
			}
			Location target = forwardHistory.remove(forwardHistory.size() - 1);
			currentLocation = target;
			lineOpener.accept(target);
		} finally {
			recording = true;
		}
	}


	private static Location locationOf(EditorTab tab, int offset) {
		StyledText text = tab.editor.getControl();
		int line = text.getLineAtOffset(offset);
		int column = offset - text.getOffsetAtLine(line);
		return new Location(tab.file, line + 1, column + 1);
	}

	// A field declared in another project source file has no Trees path (javac only paths the file being analyzed), so
	// find its declaration by scanning that source file.
	private static CodeModel.Place fieldSource(EclipseProject project, Element e) {
		if(project == null || !(e instanceof VariableElement) || !(e.getEnclosingElement() instanceof TypeElement)) {
			return null;
		}
		TypeElement owner = (TypeElement)e.getEnclosingElement();
		File src = project.sourceFor(owner.getQualifiedName().toString());
		if(src == null || !src.exists()) {
			return null;
		}
		String name = e.getSimpleName().toString();
		try {
			String[] lines = Files.readString(src.toPath()).split("\n", -1);
			int bestLine = -1;
			int bestPos = 0;
			int bestScore = -1;
			for(int i = 0; i < lines.length; i++) {
				String line = lines[i];
				int pos = indexOfWord(line, name);
				if(pos < 0) {
					continue;
				}
				String after = line.substring(pos + name.length()).trim();
				int score = 0;
				if(after.startsWith(";") || after.startsWith("=") || after.startsWith(",")) {
					score += 10;
				}
				String trimmed = line.trim();
				if(trimmed.startsWith("public") || trimmed.startsWith("private") || trimmed.startsWith("protected")
					|| trimmed.contains(" static ") || trimmed.contains(" final ")) {
					score += 2;
				}
				if(score > bestScore) {
					bestScore = score;
					bestLine = i;
					bestPos = pos;
				}
			}
			if(bestLine >= 0) {
				return new CodeModel.Place(src, bestLine + 1, bestPos + 1, name);
			}
		} catch(Exception ex) {
			// fall through to "not found"
		}
		return null;
	}

	private static int indexOfWord(String line, String word) {
		int from = 0;
		while(true) {
			int idx = line.indexOf(word, from);
			if(idx < 0) {
				return -1;
			}
			boolean before = idx == 0 || !Character.isJavaIdentifierPart(line.charAt(idx - 1));
			boolean after = idx + word.length() >= line.length() || !Character.isJavaIdentifierPart(line.charAt(idx + word.length()));
			if(before && after) {
				return idx;
			}
			from = idx + word.length();
		}
	}

	// javac can see a project class only as a class file, in the output folder say; the model knows it has source
	private static boolean inProject(Target target, CodeModel model) {
		return model.method(target.key) != null || model.type(target.key) != null;
	}

	// Ctrl+O: the methods of the file in a popup, filtered as the name is typed, like Eclipse's quick outline.
	public void goToMember(EditorTab tab) {
		currentLocation = locationOf(tab, tab.editor.getControl().getCaretOffset());
		if(!tab.file.getName().endsWith(".java")) {
			info("Go to Method", "Open a Java file first.");
			return;
		}
		QuickOutlineDialog dialog = methodDialog(tab);
		if(dialog.isEmpty()) {
			info("Go to Method", "This file declares no methods.");
			return;
		}
		Outline.Node node = dialog.open();
		if(node != null) {
			lineOpener.accept(new Location(tab.file, node.line, node.column));
		}
	}

	// The popup for the file as it is in the editor now, also used by the headless test runs.
	public QuickOutlineDialog methodDialog(EditorTab tab) {
		List<Outline.Node> methods = Outline.methods(Outline.parse(tab.editor.getContent()));
		return new QuickOutlineDialog(shell, methods, tab.file.getName());
	}

	// Ctrl+Shift+J: swaps between an implementation and its test, or a test and the classes it tests.
	public void openTest(EditorTab tab) {
		currentLocation = locationOf(tab, tab.editor.getControl().getCaretOffset());
		EclipseProject p = project.get();
		if(p == null) {
			info("Open Test", "Open a project first.");
			return;
		}
		File file = tab.file;
		if(!file.getName().endsWith(".java") || !p.isSource(file)) {
			info("Open Test", "Open a Java source file first.");
			return;
		}
		String content = tab.editor.getContent();
		boolean test = TestFinder.isTestClass(content);
		String className = p.classNameOf(file);
		List<File> candidates = new ArrayList<File>();
		if(test) {
			for(String name : TestFinder.testedClasses(className, content)) {
				File source = p.sourceFor(name);
				if(source != null && !candidates.contains(source)) {
					candidates.add(source);
				}
			}
		} else {
			for(File f : TestFinder.testsFor(className, p.sourceFolders)) {
				if(!f.equals(file) && !candidates.contains(f)) {
					candidates.add(f);
				}
			}
		}
		if(candidates.isEmpty()) {
			info("Open Test", test ? "No implementation class was found for " + className + "." : "No test class was found for " + className + ".");
			return;
		}
		if(candidates.size() == 1) {
			fileOpener.accept(candidates.get(0));
			return;
		}
		Map<String, File> found = new LinkedHashMap<String, File>();
		for(File f : candidates) {
			String label = p.relative(f).replace(File.separatorChar, '/');
			found.put(label, f);
		}
		String pick = ChoiceDialog.choose(shell, (test ? "Implementations of " : "Tests for ") + className, new ArrayList<String>(found.keySet()));
		if(pick != null) {
			fileOpener.accept(found.get(pick));
		}
	}

	static String label(String display, CodeModel.Place p) {
		return display + "   (" + p.file.getName() + ":" + p.line + ")";
	}
}
