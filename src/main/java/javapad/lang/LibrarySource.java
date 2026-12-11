package javapad.lang;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.TypeParameterTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.module.ModuleFinder;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.spi.ToolProvider;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javapad.model.EclipseProject;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.ModuleElement;
import javax.lang.model.element.NestingKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;

// Something to read for a type or member that comes from a library: its source, from the JDK's src.zip or the sources
// that go with a jar, and otherwise the class disassembled by javap. The text is written to a file in a cache folder.
public class LibrarySource {
	// What to look for, taken from javac's element so that it can be used after the analysis.
	public static class Ref {
		// the class that declares it, as the JVM names it: java.util.Map$Entry
		public String binaryName;
		// the top level class's qualified name, which names the source file
		public String topLevel;
		// the simple names from the top level class down to the declaring one
		public final List<String> classes = new ArrayList<String>();
		// the JDK module, or null for a library of the project
		public String module;
		// the method or field ("<init>" for a constructor), or null for the class itself
		public String member;
		public boolean method;
		// a method's erased parameter types
		public final List<String> parameters = new ArrayList<String>();
		// the member as the class file describes it, such as (I)Ljava/lang/String;
		public String descriptor;
	}

	public static class View {
		public final File file;
		public final int line;
		public final int column;
		public final boolean bytecode;

		View(File file, int line, int column, boolean bytecode) {
			this.file = file;
			this.line = line;
			this.column = column;
			this.bytecode = bytecode;
		}
	}

	public static File defaultCache() {
		return new File(System.getProperty("user.home"), ".javapad/library");
	}

	// Null for what has no class of its own to show, such as a local variable or a package.
	public static Ref refOf(JavaAnalyzer.Result r, Element e) {
		Ref ref = new Ref();
		TypeElement owner;
		if(e instanceof TypeElement) {
			owner = (TypeElement)e;
		} else if(e != null && (e instanceof ExecutableElement || e.getKind().isField()) && e.getEnclosingElement() instanceof TypeElement) {
			owner = (TypeElement)e.getEnclosingElement();
			ref.method = e instanceof ExecutableElement;
			ref.member = e.getKind() == ElementKind.CONSTRUCTOR ? "<init>" : e.getSimpleName().toString();
			if(ref.method) {
				ExecutableElement m = (ExecutableElement)e;
				StringBuilder d = new StringBuilder("(");
				for(VariableElement p : m.getParameters()) {
					TypeMirror erased = r.types.erasure(p.asType());
					ref.parameters.add(erased.toString());
					d.append(descriptor(r, erased));
				}
				ref.descriptor = d.append(')').append(descriptor(r, r.types.erasure(m.getReturnType()))).toString();
			} else {
				ref.descriptor = descriptor(r, r.types.erasure(e.asType()));
			}
		} else {
			return null;
		}
		if(owner.asType().getKind() != TypeKind.DECLARED || owner.getNestingKind() == NestingKind.ANONYMOUS) {
			return null;
		}
		ref.binaryName = r.elements.getBinaryName(owner).toString();
		TypeElement top = owner;
		ref.classes.add(top.getSimpleName().toString());
		while(top.getEnclosingElement() instanceof TypeElement) {
			top = (TypeElement)top.getEnclosingElement();
			ref.classes.add(0, top.getSimpleName().toString());
		}
		ref.topLevel = top.getQualifiedName().toString();
		ModuleElement module = r.elements.getModuleOf(owner);
		if(module != null && !module.isUnnamed()) {
			String name = module.getQualifiedName().toString();
			if(ModuleFinder.ofSystem().find(name).isPresent()) {
				ref.module = name;
			}
		}
		return ref;
	}

	private static String descriptor(JavaAnalyzer.Result r, TypeMirror type) {
		switch(type.getKind()) {
		case BOOLEAN:
			return "Z";
		case BYTE:
			return "B";
		case CHAR:
			return "C";
		case SHORT:
			return "S";
		case INT:
			return "I";
		case LONG:
			return "J";
		case FLOAT:
			return "F";
		case DOUBLE:
			return "D";
		case VOID:
			return "V";
		case ARRAY:
			return "[" + descriptor(r, ((ArrayType)type).getComponentType());
		default:
			Element e = r.types.asElement(type);
			return e instanceof TypeElement ? "L" + r.elements.getBinaryName((TypeElement)e).toString().replace('.', '/') + ";" : "?";
		}
	}

	// Null when there is neither source nor a class file.
	public static View find(EclipseProject project, Ref ref, File cache) {
		File container = ref.module != null ? null : containerOf(project, ref);
		if(ref.module == null && container == null) {
			return null;
		}
		File folder = new File(cache, key(container));
		String path = ref.topLevel.replace('.', '/') + ".java";
		for(File sources : sourcesFor(project, container)) {
			String text = read(sources, ref.module, path);
			int[] at = text == null ? null : locate(text, ref);
			if(at != null) {
				File file = write(new File(folder, path), text);
				return file == null ? null : new View(file, at[0], at[1], false);
			}
		}
		return bytecode(ref, container, folder);
	}

	// the jar or class folder of the project that holds the class
	static File containerOf(EclipseProject project, Ref ref) {
		String entry = ref.binaryName.replace('.', '/') + ".class";
		for(File f : project.classpath()) {
			if(f.isDirectory() && new File(f, entry).isFile()) {
				return f;
			}
			if(f.isFile()) {
				try(ZipFile zip = new ZipFile(f)) {
					if(zip.getEntry(entry) != null) {
						return f;
					}
				} catch(IOException e) {
					// not a jar
				}
			}
		}
		return null;
	}

	// Where the sources of the JDK (container null) or of a library may be, best first.
	static List<File> sourcesFor(EclipseProject project, File container) {
		List<File> found = new ArrayList<File>();
		if(container == null) {
			found.addAll(jdkSources(new File(System.getProperty("java.home")), Runtime.version().feature()));
		} else {
			File attached = project.sourceAttachments.get(container);
			if(attached != null) {
				found.add(attached);
			}
			// the project's own classes are compiled from its source folders
			if(container.equals(project.outputFolder)) {
				found.addAll(project.sourceFolders);
			}
			if(container.isFile()) {
				String base = container.getName().replaceFirst("\\.(jar|zip)$", "");
				for(String suffix : new String[] {"-sources.jar", "-sources.zip", "-src.jar", "-src.zip", "-source.jar"}) {
					found.add(new File(container.getParentFile(), base + suffix));
				}
			}
			// some jars carry their own sources
			found.add(container);
		}
		found.removeIf(f -> !f.exists());
		return found;
	}

	// Some OpenJDK packages put sources in a versioned sibling of the JDK, rather than in the JDK itself.
	static List<File> jdkSources(File home, int feature) {
		List<File> found = new ArrayList<File>();
		List<File> homes = new ArrayList<File>();
		homes.add(home);
		try {
			File real = home.getCanonicalFile();
			if(!homes.contains(real)) {
				homes.add(real);
			}
		} catch(IOException e) {
			// The paths based on java.home are still worth trying.
		}
		for(File dir : homes) {
			found.add(new File(dir, "lib/src.zip"));
			found.add(new File(dir, "src.zip"));
			// Older JDKs may report the embedded JRE as java.home.
			if(dir.getName().equals("jre") && dir.getParentFile() != null) {
				found.add(new File(dir.getParentFile(), "lib/src.zip"));
				found.add(new File(dir.getParentFile(), "src.zip"));
			}
			File parent = dir.getParentFile();
			if(parent != null) {
				File sourceHome = new File(parent, "openjdk-" + feature);
				found.add(new File(sourceHome, "src.zip"));
				found.add(new File(sourceHome, "lib/src.zip"));
			}
		}
		found.removeIf(f -> !f.isFile());
		return found;
	}

	// The text of pkg/Name.java in a folder or archive of sources, also when it lies below some other folder in it.
	static String read(File sources, String module, String path) {
		if(sources.isDirectory()) {
			File f = new File(sources, path);
			try {
				return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : null;
			} catch(IOException e) {
				return null;
			}
		}
		try(ZipFile zip = new ZipFile(sources)) {
			ZipEntry entry = module == null ? null : zip.getEntry(module + "/" + path);
			if(entry == null) {
				entry = zip.getEntry(path);
			}
			if(entry == null && path.indexOf('/') >= 0) {
				for(Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements() && entry == null;) {
					ZipEntry e = all.nextElement();
					if(e.getName().endsWith("/" + path) && !e.getName().startsWith("META-INF/")) {
						entry = e;
					}
				}
			}
			if(entry == null) {
				return null;
			}
			try(InputStream in = zip.getInputStream(entry)) {
				return new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
		} catch(IOException e) {
			return null;
		}
	}

	// {line, column}, both from 1, of the member (or else its class) in the source; null when the class is not in it.
	static int[] locate(String text, Ref ref) {
		TypeInSource in = findType(text, ref);
		if(in == null) {
			return null;
		}
		Tree member = ref.member == null ? null : findMember(in.type, ref, in.variables);
		Tree target = member != null ? member : in.type;
		String name = member == null || ref.member.equals("<init>") ? in.type.getSimpleName().toString() : ref.member;
		long start = in.positions.getStartPosition(in.unit, target);
		// look for the name after the annotations, which may mention it too
		Tree modifiers = target instanceof ClassTree ? ((ClassTree)target).getModifiers()
			: target instanceof MethodTree ? ((MethodTree)target).getModifiers() : ((VariableTree)target).getModifiers();
		long after = Math.max(start, in.positions.getEndPosition(in.unit, modifiers));
		int offset = word(text, name, (int)after);
		if(offset < 0) {
			offset = (int)start;
		}
		LineMap map = in.unit.getLineMap();
		long line = map.getLineNumber(offset);
		return new int[] {(int)line, offset - (int)map.getStartPosition(line) + 1};
	}

	// The parameter names the method's source declares, or null when no source of it is found.
	public static List<String> parameterNames(EclipseProject project, Ref ref) {
		if(ref == null || !ref.method || ref.member == null) {
			return null;
		}
		File container = ref.module != null ? null : containerOf(project, ref);
		if(ref.module == null && container == null) {
			return null;
		}
		String path = ref.topLevel.replace('.', '/') + ".java";
		for(File sources : sourcesFor(project, container)) {
			String text = read(sources, ref.module, path);
			TypeInSource in = text == null ? null : findType(text, ref);
			Tree member = in == null ? null : findMember(in.type, ref, in.variables);
			if(member instanceof MethodTree) {
				List<String> names = new ArrayList<String>();
				for(VariableTree p : ((MethodTree)member).getParameters()) {
					names.add(p.getName().toString());
				}
				return names;
			}
		}
		return null;
	}

	// The class a Ref names in a source text, with what is needed to look up its positions.
	static final class TypeInSource {
		CompilationUnitTree unit;
		ClassTree type;
		Set<String> variables;
		SourcePositions positions;
	}

	private static TypeInSource findType(String text, Ref ref) {
		JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
		if(compiler == null) {
			return null;
		}
		JavaFileObject source = new SimpleJavaFileObject(URI.create("string:///Library.java"), JavaFileObject.Kind.SOURCE) {
			public CharSequence getCharContent(boolean ignoreEncodingErrors) {
				return text;
			}
		};
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		try(StandardJavaFileManager fm = compiler.getStandardFileManager(diagnostics, null, null)) {
			JavacTask task = (JavacTask)compiler.getTask(null, fm, diagnostics, Arrays.asList("-proc:none", "-Xlint:none"), null, Arrays.asList(source));
			SourcePositions positions = Trees.instance(task).getSourcePositions();
			for(CompilationUnitTree unit : task.parse()) {
				Set<String> variables = new HashSet<String>();
				ClassTree type = findClass(unit.getTypeDecls(), ref.classes, 0, variables);
				if(type != null) {
					TypeInSource in = new TypeInSource();
					in.unit = unit;
					in.type = type;
					in.variables = variables;
					in.positions = positions;
					return in;
				}
			}
		} catch(Exception | StackOverflowError e) {
			return null;
		}
		return null;
	}

	// collects the type variables in scope along the way
	private static ClassTree findClass(List<? extends Tree> trees, List<String> names, int depth, Set<String> variables) {
		for(Tree t : trees) {
			if(t instanceof ClassTree && ((ClassTree)t).getSimpleName().contentEquals(names.get(depth))) {
				ClassTree c = (ClassTree)t;
				for(TypeParameterTree p : c.getTypeParameters()) {
					variables.add(p.getName().toString());
				}
				return depth + 1 == names.size() ? c : findClass(c.getMembers(), names, depth + 1, variables);
			}
		}
		return null;
	}

	private static Tree findMember(ClassTree type, Ref ref, Set<String> variables) {
		for(Tree t : type.getMembers()) {
			if(!ref.method) {
				if(t instanceof VariableTree && ((VariableTree)t).getName().contentEquals(ref.member)) {
					return t;
				}
			} else if(t instanceof MethodTree && ((MethodTree)t).getName().contentEquals(ref.member)) {
				MethodTree m = (MethodTree)t;
				if(m.getParameters().size() != ref.parameters.size()) {
					continue;
				}
				Set<String> inScope = new HashSet<String>(variables);
				for(TypeParameterTree p : m.getTypeParameters()) {
					inScope.add(p.getName().toString());
				}
				boolean same = true;
				for(int i = 0; i < ref.parameters.size() && same; i++) {
					same = sameType(String.valueOf(m.getParameters().get(i).getType()), ref.parameters.get(i), inScope);
				}
				if(same) {
					return t;
				}
			}
		}
		return null;
	}

	// whether a type as written in source can be the erased type, going by simple names
	static boolean sameType(String written, String erased, Set<String> variables) {
		String w = written.replaceAll("@[\\w.]+(\\([^()]*\\))?\\s*", "");
		String previous;
		do {
			previous = w;
			w = w.replaceAll("<[^<>]*>", "");
		} while(!w.equals(previous));
		w = w.replaceAll("\\s+", "").replace("...", "[]");
		int dims = w.indexOf('[') < 0 ? 0 : (w.length() - w.indexOf('[')) / 2;
		String base = Names.simple(w.replace("[]", ""));
		int erasedDims = erased.indexOf('[') < 0 ? 0 : (erased.length() - erased.indexOf('[')) / 2;
		// a type variable erases to its bound, whatever that is
		if(variables.contains(base)) {
			return dims <= erasedDims;
		}
		return dims == erasedDims && base.equals(Names.simple(erased.replace("[]", "")));
	}

	private static int word(String text, String name, int from) {
		for(int i = text.indexOf(name, from); i >= 0; i = text.indexOf(name, i + 1)) {
			boolean before = i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1));
			boolean after = i + name.length() >= text.length() || !Character.isJavaIdentifierPart(text.charAt(i + name.length()));
			if(before && after) {
				return i;
			}
		}
		return -1;
	}

	private static View bytecode(Ref ref, File container, File folder) {
		ToolProvider javap = ToolProvider.findFirst("javap").orElse(null);
		if(javap == null) {
			return null;
		}
		List<String> args = new ArrayList<String>(Arrays.asList("-p", "-c", "-s", "-constants"));
		if(container != null) {
			args.add("-classpath");
			args.add(container.getAbsolutePath());
		}
		args.add(ref.binaryName);
		StringWriter out = new StringWriter();
		StringWriter errors = new StringWriter();
		int status = javap.run(new PrintWriter(out), new PrintWriter(errors), args.toArray(new String[0]));
		if(status != 0) {
			return null;
		}
		String where = container == null ? "the JDK module " + ref.module : container.getAbsolutePath();
		String text = "// Disassembled bytecode of " + ref.binaryName + ", from " + where + ". No source was found.\n\n" + out.toString().replace("\r\n", "\n");
		File file = write(new File(folder, ref.binaryName.replace('.', '/') + ".bytecode"), text);
		if(file == null) {
			return null;
		}
		int[] at = locateBytecode(text, ref);
		return new View(file, at[0], at[1], true);
	}

	// {line, column} of the member's declaration in javap's output, or of the class when it is not found
	static int[] locateBytecode(String text, Ref ref) {
		String[] lines = text.split("\n", -1);
		if(ref.member != null) {
			String name = ref.member.equals("<init>") ? ref.binaryName : ref.member;
			int byName = -1;
			for(int i = 1; i < lines.length; i++) {
				if(!lines[i].trim().startsWith("descriptor: ")) {
					continue;
				}
				String declaration = lines[i - 1];
				boolean named = ref.method ? declaration.contains(" " + name + "(") : declaration.matches(".* " + java.util.regex.Pattern.quote(name) + "( = .*)?;");
				if(!named) {
					continue;
				}
				int[] here = {i, declaration.indexOf(" " + name) + 2};
				if(lines[i].trim().equals("descriptor: " + ref.descriptor)) {
					return here;
				}
				// a constructor of an inner class or enum takes more than the source says
				if(byName < 0) {
					byName = i;
				}
			}
			if(byName >= 0) {
				return new int[] {byName, lines[byName - 1].indexOf(" " + name) + 2};
			}
		}
		for(int i = 0; i < lines.length; i++) {
			if(!lines[i].startsWith("//") && lines[i].endsWith("{") && !lines[i].startsWith(" ")) {
				return new int[] {i + 1, 1};
			}
		}
		return new int[] {1, 1};
	}

	// a folder per library file, so that a newer jar of the same classes is not confused with an older one
	private static String key(File container) {
		if(container == null) {
			return "jdk-" + System.getProperty("java.version");
		}
		String identity = container.getAbsolutePath() + "|" + container.length() + "|" + container.lastModified();
		return container.getName() + "-" + Integer.toHexString(identity.hashCode());
	}

	private static File write(File file, String text) {
		try {
			file.getParentFile().mkdirs();
			Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
			return file;
		} catch(IOException e) {
			return null;
		}
	}
}
