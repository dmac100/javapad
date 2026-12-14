package javapad.model;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ProjectGenerator {
	public static List<String> ensure(File dir) throws Exception {
		List<String> notes = new ArrayList<String>();
		if(!new File(dir, ".project").exists()) {
			writeProject(dir);
			notes.add("Created .project");
		}
		if(!new File(dir, ".classpath").exists()) {
			List<String> problems = new ArrayList<String>();
			notes.add("Created .classpath (" + writeClasspath(dir, problems) + ")");
			notes.addAll(problems);
		}
		return notes;
	}

	// A project created empty gets a .classpath without source folders; once Java files exist, give it some.
	// Only a .classpath with no src entry at all is touched.
	public static boolean addMissingSources(File dir) throws Exception {
		File file = new File(dir, ".classpath");
		if(!file.exists()) {
			return false;
		}
		String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
		if(text.contains("kind=\"src\"") || sourceFolders(dir).isEmpty()) {
			return false;
		}
		writeClasspath(dir, new ArrayList<String>());
		return true;
	}

	public static List<String> regenerate(File dir) throws Exception {
		List<String> notes = new ArrayList<String>();
		writeProject(dir);
		notes.add("Regenerated .project");
		List<String> problems = new ArrayList<String>();
		notes.add("Regenerated .classpath (" + writeClasspath(dir, problems) + ")");
		notes.addAll(problems);
		return notes;
	}

	public static List<String> sourceFolders(File dir) {
		List<String> sources = new ArrayList<String>();
		if(new File(dir, "src/main/java").isDirectory()) {
			String[] maven = {"src/main/java", "src/main/resources", "src/test/java", "src/test/resources"};
			for(String path : maven) {
				if(new File(dir, path).isDirectory()) {
					sources.add(path);
				}
			}
			return sources;
		}
		for(String path : new String[] {"src", "test"}) {
			if(new File(dir, path).isDirectory()) {
				sources.add(path);
			}
		}
		if(sources.isEmpty() && hasJavaFiles(dir)) {
			// no src folder: the source files sit in the project folder itself (Eclipse writes that as an empty path)
			sources.add("");
		}
		return sources;
	}

	static boolean hasJavaFiles(File dir) {
		File[] files = dir.listFiles();
		if(files != null) {
			for(File f : files) {
				if(f.isFile() && f.getName().endsWith(".java")) {
					return true;
				}
			}
		}
		return false;
	}

	public static List<String> libraries(File dir) {
		List<String> jars = new ArrayList<String>();
		File[] files = new File(dir, "lib").listFiles();
		if(files == null) {
			return jars;
		}
		Arrays.sort(files);
		for(File f : files) {
			if(f.isFile() && f.getName().toLowerCase().endsWith(".jar")) {
				jars.add("lib/" + f.getName());
			}
		}
		return jars;
	}

	// The .classpath written for a project: its lib jars, plus its build tool's dependencies when it has a
	// recognised build file and no pom.xml (the first found of Gradle, sbt and Ant wins). For Maven the
	// dependencies go in as a classpath container entry, expanded from the pom.xml when the .classpath is
	// read (by JavaPad, or by m2e in Eclipse), so the file itself lists no individual Maven jars; the other
	// tools' jars are listed, resolved in their local caches. Problems (an artifact not yet downloaded, say)
	// go to problems.
	static String writeClasspath(File dir, List<String> problems) throws Exception {
		List<String> sources = sourceFolders(dir);
		List<String> entries = new ArrayList<String>(libraries(dir));
		Set<File> seen = new HashSet<File>();
		for(String entry : entries) {
			seen.add(new File(dir, entry).getAbsoluteFile().toPath().normalize().toFile());
		}
		boolean maven = MavenProject.hasPom(dir);
		String kind = maven ? ", Maven dependencies" : "";
		if(!maven && GradleProject.hasGradle(dir)) {
			GradleProject.Result result = GradleProject.dependencyJars(dir, problems);
			for(String file : result.files) {
				addEntry(entries, seen, dir, file);
			}
			for(File jar : result.jars) {
				if(seen.add(jar)) {
					entries.add(jar.getPath());
				}
			}
			kind = ", Gradle dependencies";
		} else if(!maven && SbtProject.hasSbt(dir)) {
			for(File jar : SbtProject.dependencyJars(dir, problems)) {
				if(seen.add(jar)) {
					entries.add(jar.getPath());
				}
			}
			kind = ", sbt dependencies";
		} else if(!maven && AntProject.hasAnt(dir)) {
			boolean added = false;
			for(String library : AntProject.references(dir, problems).libraries) {
				added |= addEntry(entries, seen, dir, library);
			}
			if(added) {
				kind = ", Ant dependencies";
			}
		}
		StringBuilder sb = new StringBuilder();
		sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<classpath>\n");
		sb.append("\t<classpathentry kind=\"con\" path=\"org.eclipse.jdt.launching.JRE_CONTAINER\"/>\n");
		for(String src : sources) {
			sb.append("\t<classpathentry kind=\"src\" path=\"" + src + "\"/>\n");
		}
		for(String entry : entries) {
			sb.append("\t<classpathentry kind=\"lib\" path=\"" + escape(entry) + "\"/>\n");
		}
		if(maven) {
			sb.append("\t<classpathentry kind=\"con\" path=\"org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER\"/>\n");
		}
		sb.append("\t<classpathentry kind=\"output\" path=\"bin\"/>\n</classpath>\n");
		Files.write(new File(dir, ".classpath").toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
		return sources.size() + " source folder(s), " + entries.size() + " jar(s)" + kind;
	}

	static boolean addEntry(List<String> entries, Set<File> seen, File dir, String entry) {
		File file = new File(entry);
		File resolved = file.isAbsolute() ? file : new File(dir, entry);
		if(!seen.add(resolved.getAbsoluteFile().toPath().normalize().toFile())) {
			return false;
		}
		entries.add(entry);
		return true;
	}

	static void writeProject(File dir) throws Exception {
		String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<projectDescription>\n\t<name>" + escape(dir.getAbsoluteFile().getName())
			+ "</name>\n\t<comment></comment>\n\t<projects>\n\t</projects>\n\t<buildSpec>\n\t\t<buildCommand>\n"
			+ "\t\t\t<name>org.eclipse.jdt.core.javabuilder</name>\n\t\t\t<arguments>\n\t\t\t</arguments>\n\t\t</buildCommand>\n"
			+ "\t</buildSpec>\n\t<natures>\n\t\t<nature>org.eclipse.jdt.core.javanature</nature>\n\t</natures>\n</projectDescription>\n";
		Files.write(new File(dir, ".project").toPath(), xml.getBytes(StandardCharsets.UTF_8));
	}

	static String escape(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
