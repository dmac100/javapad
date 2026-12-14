package javapad.model;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

// An Ant build (build.xml) with no pom.xml and no Gradle build: the jars it explicitly puts on a
// classpath — pathelement locations and filesets, with ${...} properties from its <property>
// elements and property files — for the .classpath JavaPad generates. (lib/*.jar jars are listed
// separately, as for every project.)
public class AntProject {
	// The referenced jar paths, as written for a .classpath lib entry (relative to the project, or absolute).
	static class Result {
		List<String> libraries = new ArrayList<String>();
	}

	public static boolean hasAnt(File dir) {
		return new File(dir, "build.xml").isFile();
	}

	public static Result references(File dir, List<String> warnings) {
		Result result = new Result();
		File build = new File(dir, "build.xml");
		if(!build.isFile()) {
			return result;
		}
		try {
			Element root = MavenProject.readXml(build).getDocumentElement();
			Map<String, String> properties = new LinkedHashMap<String, String>();
			properties.put("basedir", dir.getAbsoluteFile().getPath());
			properties.put("ant.file", build.getAbsoluteFile().getPath());
			String name = root.getAttribute("name");
			if(!name.isEmpty()) {
				properties.put("ant.project.name", name);
			}
			collectProperties(root, dir, properties);
			collect(root, dir, properties, result.libraries, new HashSet<String>());
		} catch(Exception e) {
			warnings.add("Cannot read build.xml: " + e.getMessage());
		}
		return result;
	}

	static void collectProperties(Element root, File dir, Map<String, String> properties) throws Exception {
		for(Element element : MavenProject.children(root, "property")) {
			String file = element.getAttribute("file");
			if(!file.isEmpty()) {
				File propertyFile = new File(MavenProject.interpolate(file, properties));
				if(!propertyFile.isAbsolute()) {
					propertyFile = new File(dir, propertyFile.getPath());
				}
				if(propertyFile.isFile()) {
					Properties loaded = new Properties();
					FileInputStream in = new FileInputStream(propertyFile);
					loaded.load(in);
					in.close();
					for(String key : loaded.stringPropertyNames()) {
						properties.put(key, loaded.getProperty(key));
					}
				}
			}
			String key = element.getAttribute("name");
			String value = element.getAttribute("value");
			if(!key.isEmpty() && !value.isEmpty()) {
				properties.put(key, MavenProject.interpolate(value, properties));
			}
		}
	}

	static void collect(Element element, File dir, Map<String, String> properties, List<String> libraries, Set<String> seen) {
		if(element.getNodeName().equals("pathelement")) {
			String location = element.getAttribute("location");
			if(!location.isEmpty()) {
				add(libraries, seen, dir, new File(MavenProject.interpolate(location, properties)));
			}
		} else if(element.getNodeName().equals("fileset")) {
			collectFileset(element, dir, properties, libraries, seen);
		}
		NodeList children = element.getChildNodes();
		for(int i = 0; i < children.getLength(); i++) {
			Node child = children.item(i);
			if(child instanceof Element) {
				collect((Element)child, dir, properties, libraries, seen);
			}
		}
	}

	static void collectFileset(Element element, File dir, Map<String, String> properties, List<String> libraries, Set<String> seen) {
		String base = element.getAttribute("dir");
		File baseDir = new File(base.isEmpty() ? "." : MavenProject.interpolate(base, properties));
		if(!baseDir.isAbsolute()) {
			baseDir = new File(dir, baseDir.getPath());
		}
		List<String> includes = split(element.getAttribute("includes"));
		if(includes.isEmpty()) {
			includes.add("**/*.jar");
		}
		List<String> excludes = split(element.getAttribute("excludes"));
		for(String include : includes) {
			for(File file : matchingFiles(baseDir, MavenProject.interpolate(include, properties))) {
				String relative = relativeTo(baseDir, file);
				boolean excluded = false;
				for(String exclude : excludes) {
					if(matches(relative, MavenProject.interpolate(exclude, properties))) {
						excluded = true;
					}
				}
				if(!excluded) {
					add(libraries, seen, dir, file);
				}
			}
		}
	}

	static void add(List<String> libraries, Set<String> seen, File dir, File file) {
		File resolved = file.isAbsolute() ? file : new File(dir, file.getPath());
		if(!resolved.isFile()) {
			return;
		}
		String normalized = resolved.toPath().toAbsolutePath().normalize().toString();
		if(seen.add(normalized)) {
			libraries.add(relativeTo(dir, resolved));
		}
	}

	static String relativeTo(File dir, File file) {
		try {
			return dir.toPath().toAbsolutePath().normalize().relativize(file.toPath().toAbsolutePath().normalize()).toString();
		} catch(Exception e) {
			return file.getPath();
		}
	}

	static List<String> split(String value) {
		List<String> parts = new ArrayList<String>();
		if(value != null) {
			for(String part : value.split(",")) {
				String trimmed = part.trim();
				if(!trimmed.isEmpty()) {
					parts.add(trimmed);
				}
			}
		}
		return parts;
	}

	// The files under base matching an Ant-style pattern (* within a directory, ** across them).
	static List<File> matchingFiles(File base, String pattern) {
		List<File> files = new ArrayList<File>();
		if(base == null || !base.isDirectory()) {
			return files;
		}
		String normalized = pattern.replace('\\', '/');
		try(Stream<File> walk = Files.walk(base.toPath()).filter(Files::isRegularFile).map(Path::toFile)) {
			walk.forEach(file -> {
				if(matches(relativeTo(base, file).replace('\\', '/'), normalized)) {
					files.add(file);
				}
			});
		} catch(Exception e) {
			// an unreadable folder simply matches nothing
		}
		files.sort((a, b) -> a.getPath().compareTo(b.getPath()));
		return files;
	}

	static boolean matches(String path, String pattern) {
		return Pattern.matches(globRegex(pattern), path);
	}

	static String globRegex(String pattern) {
		StringBuilder regex = new StringBuilder("^");
		int i = 0;
		while(i < pattern.length()) {
			if(pattern.startsWith("**/", i)) {
				regex.append("(?:.*/)?");
				i += 3;
			} else if(pattern.startsWith("**", i)) {
				regex.append(".*");
				i += 2;
			} else if(pattern.charAt(i) == '*') {
				regex.append("[^/]*");
				i++;
			} else if(pattern.charAt(i) == '?') {
				regex.append("[^/]");
				i++;
			} else {
				regex.append(Pattern.quote(pattern.substring(i, i + 1)));
				i++;
			}
		}
		return regex.append("$").toString();
	}
}
