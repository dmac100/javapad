package javapad.build;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javapad.lang.CodeMask;
import javapad.model.EclipseProject;
import javapad.model.Problem;
import javapad.run.MainFinder;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

public class ProjectCompiler {
	private static int lowest;
	private static final Pattern PACKAGE_DECL = Pattern.compile("\\bpackage\\s+([A-Za-z_$][\\w.$]*)\\s*;");
	private static final Pattern TYPE_DECL = Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][A-Za-z0-9_$]*)");

	public static List<Problem> compile(EclipseProject project) {
		List<Problem> problems = new ArrayList<Problem>();
		JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
		if(compiler == null) {
			problems.add(new Problem("", 0, 0, true, "No Java compiler available; run JavaPad with a JDK"));
			return problems;
		}
		List<File> sources = project.sourceFiles();
		project.outputFolder.mkdirs();
		DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<JavaFileObject>();
		StandardJavaFileManager fm = compiler.getStandardFileManager(diagnostics, null, null);
		try {
			List<String> options = new ArrayList<String>();
			options.add("-d");
			options.add(project.outputFolder.getAbsolutePath());
			options.add("-cp");
			options.add(project.classpathString());
			options.add("-g");
			options.add("-encoding");
			options.add("UTF-8");
			options.add("-proc:none");
			options.add("-Xlint:-options");
			int feature = Runtime.version().feature();
			project.preview = feature >= 21 && feature < 25 && MainFinder.needsPreview(MainFinder.inProject(project.sourceFolders, null));
			int release = project.release;
			int lowest = lowestRelease(compiler);
			if(project.preview) {
				// instance and no-argument mains are preview features here; they need the JDK's own language level
				options.add("--enable-preview");
				options.add("-source");
				options.add(String.valueOf(feature));
				problems.add(new Problem("", 0, 0, false, "Compiling with Java " + feature + " preview features for the newer main method style"));
				release = 0;
			} else if(release > 0 && release < lowest) {
				problems.add(new Problem("", 0, 0, false, "Java " + release + " is no longer supported by this JDK; compiling for Java " + lowest + " instead"));
				release = lowest;
			}
			if(release > 0) {
				// like Eclipse: language level and class version from the project, but the running JDK's
				// libraries, so modules outside the Java SE API (jdk.jshell etc.) still resolve
				options.add("-source");
				options.add(String.valueOf(release));
				options.add("-target");
				options.add(String.valueOf(release));
			}
			// Incremental: compile only the stale sources (changed, new, or depending on a changed or
			// deleted type) against the classes already in the output folder, which is on the classpath.
			String signature = signature(project, options);
			Plan plan = plan(project, sources, signature);
			for(File orphan : plan.orphans) {
				// before compiling, so a dependent of the deleted type reports the missing type
				orphan.delete();
			}
			if(!plan.stale.isEmpty()) {
				Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(plan.stale);
				compiler.getTask(null, fm, diagnostics, options, null, units).call();
			}
			writeManifest(project, signature);
		} finally {
			try {
				fm.close();
			} catch(IOException e) {
				// closing is best effort
			}
		}
		for(Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
			if(d.getKind() == Diagnostic.Kind.NOTE) {
				continue;
			}
			String file = d.getSource() == null ? "" : new File(d.getSource().toUri()).getAbsolutePath();
			boolean error = d.getKind() == Diagnostic.Kind.ERROR;
			String message = d.getMessage(Locale.ENGLISH);
			int nl = message.indexOf('\n');
			if(nl > 0) {
				message = message.substring(0, nl);
			}
			problems.add(new Problem(file, (int)d.getLineNumber(), column(d), error, message));
		}
		copyResources(project);
		return problems;
	}

	static int column(Diagnostic<? extends JavaFileObject> d) {
		int fallback = (int)d.getColumnNumber();
		if(d.getSource() == null || d.getPosition() < 0) {
			return fallback;
		}
		try {
			CharSequence content = d.getSource().getCharContent(true);
			int pos = (int)d.getPosition();
			int start = pos;
			while(start > 0 && content.charAt(start - 1) != '\n') {
				start--;
			}
			return pos - start + 1;
		} catch(IOException e) {
			return fallback;
		}
	}

	// The project's language level, raised to the lowest one this JDK still accepts; 0 when the project sets none.
	public static int effectiveRelease(int release, JavaCompiler compiler) {
		return release > 0 ? Math.max(release, lowestRelease(compiler)) : 0;
	}

	// Asks the compiler itself which language levels it accepts (JDK 21 dropped 7 and below).
	static synchronized int lowestRelease(JavaCompiler compiler) {
		if(lowest == 0) {
			lowest = Runtime.version().feature();
			for(int n = 5; n < Runtime.version().feature(); n++) {
				StringWriter sink = new StringWriter();
				JavaFileObject probe = new SimpleJavaFileObject(URI.create("string:///Probe.java"), JavaFileObject.Kind.SOURCE) {
					public CharSequence getCharContent(boolean ignoreEncodingErrors) {
						return "class Probe {}";
					}
				};
				List<String> flags = Arrays.asList("-source", String.valueOf(n), "-target", String.valueOf(n), "-proc:none", "-Xlint:-options", "-d", System.getProperty("java.io.tmpdir"));
				boolean ok;
				try {
					ok = compiler.getTask(sink, null, null, flags, null, Arrays.asList(probe)).call();
				} catch(RuntimeException e) {
					ok = false;
				}
				File made = new File(System.getProperty("java.io.tmpdir"), "Probe.class");
				made.delete();
				if(ok) {
					lowest = n;
					break;
				}
			}
		}
		return lowest;
	}

	// What an incremental build has to do: the stale sources to compile, and the orphan class files
	// (their source is gone) to delete first. full means the recorded build signature changed or is
	// missing, so everything is stale.
	static class Plan {
		boolean full;
		final List<File> stale = new ArrayList<File>();
		final List<File> orphans = new ArrayList<File>();
	}

	static class SourceTexts {
		final Map<File, String> raw = new HashMap<File, String>();
		final Map<File, String> masked = new HashMap<File, String>();

		String of(File f) {
			String text = raw.get(f);
			if(text == null) {
				try {
					text = Files.readString(f.toPath(), StandardCharsets.UTF_8);
				} catch(IOException e) {
					text = "";
				}
				raw.put(f, text);
			}
			return text;
		}

		String maskedOf(File f) {
			String text = masked.get(f);
			if(text == null) {
				String original = of(f);
				boolean[] code = CodeMask.flags(original);
				char[] copy = original.toCharArray();
				for(int i = 0; i < copy.length && i < code.length; i++) {
					if(!code[i]) {
						copy[i] = ' ';
					}
				}
				text = new String(copy);
				masked.put(f, text);
			}
			return text;
		}
	}

	static Plan plan(EclipseProject project, List<File> sources, String signature) {
		Plan plan = new Plan();
		plan.orphans.addAll(orphanClasses(project));
		if(!signature.equals(readManifest(project))) {
			plan.full = true;
			plan.stale.addAll(sources);
			return plan;
		}
		SourceTexts texts = new SourceTexts();
		Set<File> stale = new LinkedHashSet<File>();
		for(File f : sources) {
			File cls = classFileFor(project, f, texts);
			if(!cls.isFile() || f.lastModified() >= cls.lastModified()) {
				stale.add(f);
			}
		}
		// The closure of dependents: a file that names a changed (or deleted) type, or sits in its
		// package (where it may use the type through var or inherited members without naming it),
		// is recompiled too, and its own types then trigger their dependents in turn.
		Set<String> names = new HashSet<String>();
		Set<String> packages = new HashSet<String>();
		for(File f : stale) {
			names.addAll(declaredNames(f, texts));
			packages.add(packageOf(f, texts));
		}
		for(File orphan : plan.orphans) {
			names.add(orphanName(orphan));
			packages.add(orphanPackage(project, orphan));
		}
		if(!names.isEmpty() || !packages.isEmpty()) {
			Map<String, Pattern> words = new HashMap<String, Pattern>();
			for(String n : names) {
				words.put(n, Pattern.compile("\\b" + Pattern.quote(n) + "\\b"));
			}
			boolean added = true;
			while(added) {
				added = false;
				for(File f : sources) {
					if(stale.contains(f)) {
						continue;
					}
					String masked = texts.maskedOf(f);
					boolean depends = packages.contains(packageOf(f, texts));
					for(Pattern word : words.values()) {
						if(depends) {
							break;
						}
						depends = word.matcher(masked).find();
					}
					if(depends) {
						stale.add(f);
						added = true;
						for(String n : declaredNames(f, texts)) {
							if(names.add(n)) {
								words.put(n, Pattern.compile("\\b" + Pattern.quote(n) + "\\b"));
							}
						}
						packages.add(packageOf(f, texts));
					}
				}
			}
		}
		for(File f : sources) {
			if(stale.contains(f)) {
				plan.stale.add(f);
			}
		}
		return plan;
	}

	static String signature(EclipseProject project, List<String> options) {
		StringBuilder sb = new StringBuilder(Runtime.version().toString());
		for(String option : options) {
			sb.append('\n').append(option);
		}
		for(File src : project.sourceFolders) {
			sb.append('\n').append(src.getAbsolutePath());
		}
		return sb.toString();
	}

	static String readManifest(EclipseProject project) {
		try {
			return Files.readString(project.outputFolder.toPath().resolve(".javapad-build"), StandardCharsets.UTF_8);
		} catch(IOException e) {
			return null;
		}
	}

	static void writeManifest(EclipseProject project, String signature) {
		try {
			Files.writeString(project.outputFolder.toPath().resolve(".javapad-build"), signature, StandardCharsets.UTF_8);
		} catch(IOException e) {
			// a manifest that cannot be written only means the next build compiles everything
		}
	}

	// The class file a source produces, by its declared package (the file's own name for its top type).
	static File classFileFor(EclipseProject project, File source, SourceTexts texts) {
		String pkg = packageOf(source, texts);
		String base = source.getName();
		base = base.substring(0, base.length() - ".java".length()) + ".class";
		String rel = pkg.isEmpty() ? base : pkg.replace('.', '/') + "/" + base;
		return project.outputFolder.toPath().resolve(rel).toFile();
	}

	static String packageOf(File f, SourceTexts texts) {
		Matcher m = PACKAGE_DECL.matcher(texts.maskedOf(f));
		return m.find() ? m.group(1) : "";
	}

	// The simple names of the types a file declares (top-level and nested alike), plus its file name.
	static Set<String> declaredNames(File f, SourceTexts texts) {
		Set<String> names = new HashSet<String>();
		Matcher m = TYPE_DECL.matcher(texts.maskedOf(f));
		while(m.find()) {
			names.add(m.group(1));
		}
		String base = f.getName();
		names.add(base.substring(0, base.length() - ".java".length()));
		return names;
	}

	// Class files in the output folder whose top-level source no longer exists.
	static List<File> orphanClasses(EclipseProject project) {
		List<File> orphans = new ArrayList<File>();
		Path base = project.outputFolder.toPath();
		if(!Files.isDirectory(base)) {
			return orphans;
		}
		try(Stream<Path> walk = Files.walk(base)) {
			walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".class")).forEach(p -> {
				String rel = base.relativize(p).toString();
				String top = rel.substring(0, rel.length() - ".class".length());
				int dollar = top.indexOf('$');
				if(dollar >= 0) {
					top = top.substring(0, dollar);
				}
				boolean exists = false;
				for(File src : project.sourceFolders) {
					if(src.toPath().resolve(top + ".java").toFile().isFile()) {
						exists = true;
						break;
					}
				}
				if(!exists) {
					orphans.add(p.toFile());
				}
			});
		} catch(IOException e) {
			// an unreadable output folder has no orphans to clean
		}
		return orphans;
	}

	static String orphanName(File orphan) {
		String name = orphan.getName();
		name = name.substring(0, name.length() - ".class".length());
		int dollar = name.indexOf('$');
		return dollar >= 0 ? name.substring(0, dollar) : name;
	}

	static String orphanPackage(EclipseProject project, File orphan) {
		Path rel = project.outputFolder.toPath().relativize(orphan.toPath());
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < rel.getNameCount() - 1; i++) {
			if(sb.length() > 0) {
				sb.append('.');
			}
			sb.append(rel.getName(i).toString());
		}
		return sb.toString();
	}

	static void copyResources(EclipseProject project) {
		for(File src : project.sourceFolders) {
			if(src.equals(project.root)) {
				continue;
			}
			Path base = src.toPath();
			try(Stream<Path> walk = Files.walk(base)) {
				walk.filter(Files::isRegularFile).forEach(p -> {
					String name = p.getFileName().toString();
					if(name.endsWith(".java") || name.endsWith(".class")) {
						return;
					}
					Path target = project.outputFolder.toPath().resolve(base.relativize(p));
					try {
						Files.createDirectories(target.getParent());
						Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
					} catch(IOException e) {
						// a resource that cannot be copied is left out of the output folder; compile errors are reported separately
					}
				});
			} catch(IOException e) {
				// an unreadable resource folder is skipped
			}
		}
	}
}
