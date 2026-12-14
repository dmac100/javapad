package javapad.model;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// A Gradle build (build.gradle or build.gradle.kts) with no pom.xml: its declared dependencies are
// resolved, transitively through their POMs, to jars in the Gradle cache
// (~/.gradle/caches/modules-2/files-2.1, or gradle.user.home / GRADLE_USER_HOME when those say otherwise),
// for the .classpath JavaPad generates. Version catalogs (gradle/libs.versions.toml), gradle.properties
// and simple ext/val assignments supply versions; platform(...) dependencies act as BOMs. file/files/
// fileTree dependencies become plain lib entries. Project dependencies and multi-project source
// folders are left to the project's own .classpath, if it has one.
public class GradleProject {
	private static final Pattern CONFIGURATION = Pattern.compile("\\b(api|implementation|compileOnly|runtimeOnly|testImplementation|testCompileOnly|testRuntimeOnly|annotationProcessor|testAnnotationProcessor|kapt|compile|runtime|providedCompile|developmentOnly)\\b");
	private static final Pattern PLATFORM = Pattern.compile("^\\s*\\(?\\s*platform\\s*\\(\\s*(?:(['\"])([^'\"]+)\\1|(libs\\.[A-Za-z0-9_.]+))");
	private static final Pattern FILES = Pattern.compile("^\\s*\\(?\\s*(files?|fileTree)\\s*\\(");
	private static final Pattern PROJECT = Pattern.compile("^\\s*\\(?\\s*project\\s*\\(");
	private static final Pattern CATALOG = Pattern.compile("^\\s*\\(?\\s*(libs\\.[A-Za-z0-9_.]+)");
	private static final Pattern QUOTED = Pattern.compile("^\\s*\\(?\\s*(['\"])([^'\"]+)\\1");
	private static final Pattern CONCATENATION = Pattern.compile("^\\s*\\+\\s*(\\$\\{)?([A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*)\\}?");

	// The resolved dependency jars, and the file dependencies to list as written.
	static class Result {
		List<File> jars = new ArrayList<File>();
		List<String> files = new ArrayList<String>();
	}

	// The [versions] and [libraries] tables of a version catalog.
	static class Catalog {
		Map<String, MavenProject.Dependency> libraries = new LinkedHashMap<String, MavenProject.Dependency>();
		Map<String, String> versions = new LinkedHashMap<String, String>();
	}

	public static boolean hasGradle(File dir) {
		return new File(dir, "build.gradle").isFile() || new File(dir, "build.gradle.kts").isFile();
	}

	static File gradleCache() {
		String home = System.getProperty("gradle.user.home");
		if(home == null || home.isBlank()) {
			home = System.getenv("GRADLE_USER_HOME");
		}
		File homeDir = home == null || home.isBlank() ? new File(System.getProperty("user.home", ""), ".gradle") : new File(home);
		return new File(new File(new File(homeDir, "caches"), "modules-2"), "files-2.1");
	}

	public static Result dependencyJars(File dir, List<String> warnings) {
		Result result = new Result();
		File groovy = new File(dir, "build.gradle");
		File kotlin = new File(dir, "build.gradle.kts");
		if(!groovy.isFile() && !kotlin.isFile()) {
			return result;
		}
		try {
			Map<String, String> properties = new LinkedHashMap<String, String>();
			readGradleProperties(dir, properties);
			Catalog catalog = readCatalog(dir);
			for(Map.Entry<String, String> version : catalog.versions.entrySet()) {
				properties.putIfAbsent("libs.versions." + version.getKey(), version.getValue());
			}
			List<MavenProject.Dependency> direct = new ArrayList<MavenProject.Dependency>();
			List<MavenProject.Dependency> boms = new ArrayList<MavenProject.Dependency>();
			List<String> files = new ArrayList<String>();
			if(kotlin.isFile()) {
				parseBuild(kotlin, dir, properties, catalog, direct, boms, files);
			}
			if(groovy.isFile()) {
				parseBuild(groovy, dir, properties, catalog, direct, boms, files);
			}
			MavenProject maven = new MavenProject(new MavenProject.GradleStore(gradleCache()), warnings);
			Map<String, MavenProject.Dependency> managed = managedBoms(maven, boms, warnings);
			for(MavenProject.Dependency dependency : direct) {
				MavenProject.applyManaged(dependency, managed, false);
			}
			result.jars.addAll(maven.resolveDependencies(direct, managed));
			for(String file : files) {
				if(!result.files.contains(file)) {
					result.files.add(file);
				}
			}
		} catch(Exception e) {
			warnings.add("Cannot read Gradle build: " + e.getMessage());
		}
		return result;
	}

	static Map<String, MavenProject.Dependency> managedBoms(MavenProject maven, List<MavenProject.Dependency> boms, List<String> warnings) {
		Map<String, MavenProject.Dependency> managed = new LinkedHashMap<String, MavenProject.Dependency>();
		for(MavenProject.Dependency bom : boms) {
			String version = maven.resolveVersion(bom);
			if(version == null) {
				continue;
			}
			File pomFile = maven.pomFileFor(bom.group, bom.artifact, version);
			if(pomFile == null) {
				warnings.add("BOM not in local repository: " + bom.coordinates());
				continue;
			}
			try {
				for(Map.Entry<String, MavenProject.Dependency> entry : maven.managementOf(pomFile).entrySet()) {
					managed.putIfAbsent(entry.getKey(), entry.getValue());
				}
			} catch(Exception e) {
				warnings.add("Cannot read BOM " + bom.coordinates() + ": " + e.getMessage());
			}
		}
		return managed;
	}

	static void readGradleProperties(File dir, Map<String, String> properties) throws Exception {
		File file = new File(dir, "gradle.properties");
		if(!file.isFile()) {
			return;
		}
		for(String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
			String trimmed = line.trim();
			if(trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
				continue;
			}
			int equals = trimmed.indexOf('=');
			if(equals > 0) {
				properties.put(trimmed.substring(0, equals).trim(), trimmed.substring(equals + 1).trim());
			}
		}
	}

	static void parseBuild(File build, File dir, Map<String, String> properties, Catalog catalog, List<MavenProject.Dependency> direct, List<MavenProject.Dependency> boms, List<String> files) throws Exception {
		String text = stripComments(Files.readString(build.toPath(), StandardCharsets.UTF_8));
		collectAssignments(text, properties);
		if(properties.containsKey("version") && !properties.containsKey("project.version")) {
			properties.put("project.version", properties.get("version"));
		}
		Matcher matcher = CONFIGURATION.matcher(text);
		while(matcher.find()) {
			String config = matcher.group(1);
			String rest = text.substring(matcher.end(), Math.min(text.length(), matcher.end() + 400));
			parseDeclaration(rest, config, dir, properties, catalog, direct, boms, files);
		}
	}

	static void parseDeclaration(String rest, String config, File dir, Map<String, String> properties, Catalog catalog, List<MavenProject.Dependency> direct, List<MavenProject.Dependency> boms, List<String> files) {
		Matcher platform = PLATFORM.matcher(rest);
		if(platform.find()) {
			MavenProject.Dependency bom = platform.group(2) != null ? fromCoordinates(platform.group(2), dir, properties) : fromCatalog(platform.group(3), catalog, properties, config);
			if(bom != null) {
				boms.add(bom);
			}
			return;
		}
		Matcher fileTree = FILES.matcher(rest);
		if(fileTree.find()) {
			parseFiles(fileTree.group(1).equals("fileTree"), rest, dir, properties, files);
			return;
		}
		if(PROJECT.matcher(rest).find()) {
			return;
		}
		Matcher catalogMatcher = CATALOG.matcher(rest);
		if(catalogMatcher.find()) {
			MavenProject.Dependency dependency = fromCatalog(catalogMatcher.group(1), catalog, properties, config);
			if(dependency != null) {
				direct.add(dependency);
			}
			return;
		}
		Matcher quoted = QUOTED.matcher(rest);
		if(quoted.find()) {
			String coordinates = expand(quoted.group(2), properties);
			Matcher concatenation = CONCATENATION.matcher(rest.substring(quoted.end()));
			if(concatenation.find()) {
				coordinates += variableValue(concatenation.group(2), properties, catalog);
			}
			if(coordinates.contains("/") || coordinates.endsWith(".jar")) {
				files.add(coordinates);
				return;
			}
			MavenProject.Dependency dependency = fromCoordinates(coordinates, dir, properties);
			if(dependency != null) {
				dependency.scope = scopeFor(config);
				direct.add(dependency);
			}
			return;
		}
		MavenProject.Dependency dependency = fromMapNotation(rest, dir, properties);
		if(dependency != null) {
			dependency.scope = scopeFor(config);
			direct.add(dependency);
		}
	}

	static void parseFiles(boolean tree, String rest, File dir, Map<String, String> properties, List<String> files) {
		int open = rest.indexOf('(');
		int close = open < 0 ? -1 : rest.indexOf(')', open);
		String args = close < 0 ? rest : rest.substring(open + 1, close);
		if(tree) {
			String target = namedValue(args, "dir");
			if(target == null) {
				target = firstQuoted(args);
			}
			if(target == null) {
				return;
			}
			File base = resolve(dir, expand(target, properties));
			List<String> includes = namedValues(args, "includes");
			if(includes.isEmpty()) {
				includes.add("**/*.jar");
			}
			for(String include : includes) {
				for(File jar : AntProject.matchingFiles(base, expand(include, properties))) {
					files.add(relative(dir, jar));
				}
			}
			return;
		}
		for(String path : quotedStrings(args)) {
			String interpolated = expand(path, properties);
			File file = resolve(dir, interpolated);
			if(file.isDirectory()) {
				for(File jar : AntProject.matchingFiles(file, "*.jar")) {
					files.add(relative(dir, jar));
				}
			} else {
				files.add(interpolated);
			}
		}
	}

	static File resolve(File dir, String path) {
		File file = new File(path);
		return file.isAbsolute() ? file : new File(dir, path);
	}

	static String relative(File dir, File file) {
		try {
			return dir.toPath().toAbsolutePath().normalize().relativize(file.toPath().toAbsolutePath().normalize()).toString();
		} catch(Exception e) {
			return file.getPath();
		}
	}

	static MavenProject.Dependency fromCoordinates(String coordinates, File dir, Map<String, String> properties) {
		MavenProject.Dependency dependency = parseCoordinates(expand(coordinates, properties));
		if(dependency != null) {
			dependency.baseDir = dir;
		}
		return dependency;
	}

	static MavenProject.Dependency parseCoordinates(String coordinates) {
		String cleaned = coordinates.trim();
		int at = cleaned.indexOf('@');
		if(at >= 0) {
			cleaned = cleaned.substring(0, at);
		}
		String[] parts = cleaned.split(":", -1);
		if(parts.length < 2 || parts.length > 4) {
			return null;
		}
		MavenProject.Dependency dependency = new MavenProject.Dependency();
		dependency.group = parts[0].trim();
		dependency.artifact = parts[1].trim();
		dependency.version = parts.length > 2 ? parts[2].trim() : "";
		dependency.classifier = parts.length > 3 ? parts[3].trim() : "";
		if(dependency.group.isEmpty() || dependency.artifact.isEmpty()) {
			return null;
		}
		return dependency;
	}

	static MavenProject.Dependency fromMapNotation(String rest, File dir, Map<String, String> properties) {
		String group = namedValue(rest, "group");
		String name = namedValue(rest, "name");
		if(group == null || name == null) {
			return null;
		}
		MavenProject.Dependency dependency = new MavenProject.Dependency();
		dependency.group = expand(group, properties);
		dependency.artifact = expand(name, properties);
		String version = namedValue(rest, "version");
		dependency.version = version == null ? "" : expand(version, properties);
		dependency.baseDir = dir;
		return dependency;
	}

	static MavenProject.Dependency fromCatalog(String accessor, Catalog catalog, Map<String, String> properties, String config) {
		if(accessor == null || accessor.startsWith("libs.versions.")) {
			return null;
		}
		String path = accessor.substring("libs.".length());
		MavenProject.Dependency prototype = catalog.libraries.get(path);
		if(prototype == null) {
			prototype = catalog.libraries.get(path.replace('.', '-'));
		}
		if(prototype == null) {
			prototype = catalog.libraries.get(path.replace('_', '-'));
		}
		if(prototype == null) {
			return null;
		}
		Map<String, String> all = new LinkedHashMap<String, String>(catalog.versions);
		all.putAll(properties);
		MavenProject.Dependency dependency = MavenProject.interpolate(prototype, all);
		dependency.scope = scopeFor(config);
		return dependency;
	}

	static String scopeFor(String config) {
		if(config.startsWith("test")) {
			return "test";
		}
		if(config.equals("runtimeOnly") || config.equals("runtime")) {
			return "runtime";
		}
		if(config.contains("Only") || config.equals("providedCompile")) {
			return "provided";
		}
		return "compile";
	}

	// ${name} and bare $name (Groovy/Kotlin string templates) from the properties.
	static String expand(String value, Map<String, String> properties) {
		String result = MavenProject.interpolate(value, properties);
		Matcher matcher = Pattern.compile("\\$([A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*)").matcher(result);
		StringBuffer replaced = new StringBuffer();
		while(matcher.find()) {
			String replacement = properties.get(matcher.group(1));
			matcher.appendReplacement(replaced, Matcher.quoteReplacement(replacement == null ? matcher.group() : replacement));
		}
		matcher.appendTail(replaced);
		return replaced.toString();
	}

	static String variableValue(String name, Map<String, String> properties, Catalog catalog) {
		if(name.startsWith("libs.versions.")) {
			return catalog.versions.getOrDefault(name.substring("libs.versions.".length()), "");
		}
		return properties.getOrDefault(name, "");
	}

	// Simple name = 'value' assignments (ext, def, val and plain ones at any level), for version variables.
	static void collectAssignments(String text, Map<String, String> properties) {
		Matcher extra = Pattern.compile("\\bval\\s+([A-Za-z_]\\w*)\\s+by\\s+extra\\s*\\{\\s*(['\"])([^'\"]+)\\2\\s*\\}").matcher(text);
		while(extra.find()) {
			properties.put(extra.group(1), extra.group(2).equals("\"") ? expand(extra.group(3), properties) : extra.group(3));
		}
		Matcher assign = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*=\\s*(['\"])([^'\"]+)\\2").matcher(text);
		while(assign.find()) {
			String value = assign.group(2).equals("\"") ? expand(assign.group(3), properties) : assign.group(3);
			properties.put(assign.group(1), value);
		}
	}

	static Catalog readCatalog(File dir) throws Exception {
		Catalog catalog = new Catalog();
		File toml = new File(new File(dir, "gradle"), "libs.versions.toml");
		if(!toml.isFile()) {
			return catalog;
		}
		Map<String, String> rawLibraries = new LinkedHashMap<String, String>();
		String section = "";
		for(String line : Files.readAllLines(toml.toPath(), StandardCharsets.UTF_8)) {
			String trimmed = line.trim();
			if(trimmed.startsWith("[") && trimmed.endsWith("]")) {
				section = trimmed.substring(1, trimmed.length() - 1).trim();
				continue;
			}
			Matcher entry = Pattern.compile("^([A-Za-z0-9_.\\-]+|\"[^\"]+\"|'[^']+')\\s*=\\s*(.+)$").matcher(trimmed);
			if(!entry.find()) {
				continue;
			}
			String key = unquote(entry.group(1).trim());
			String value = entry.group(2).trim();
			if(section.equals("versions")) {
				String version = firstQuoted(value);
				if(version != null) {
					catalog.versions.put(key, version);
				}
			} else if(section.equals("libraries")) {
				rawLibraries.put(key, value);
			}
		}
		for(Map.Entry<String, String> raw : rawLibraries.entrySet()) {
			MavenProject.Dependency dependency = catalogLibrary(raw.getValue(), catalog.versions, dir);
			if(dependency != null) {
				catalog.libraries.put(raw.getKey(), dependency);
				catalog.libraries.put(raw.getKey().replace('-', '.'), dependency);
				catalog.libraries.put(raw.getKey().replace('_', '-'), dependency);
			}
		}
		return catalog;
	}

	static MavenProject.Dependency catalogLibrary(String value, Map<String, String> versions, File dir) {
		String quoted = firstQuoted(value);
		MavenProject.Dependency dependency = null;
		if(value.startsWith("\"") && quoted != null) {
			dependency = parseCoordinates(quoted);
		} else if(value.startsWith("{")) {
			String module = namedValue(value, "module");
			String group = namedValue(value, "group");
			String name = namedValue(value, "name");
			String version = namedValue(value, "version");
			String versionRef = null;
			Matcher ref = Pattern.compile("version\\.ref\\s*=\\s*\"([^\"]+)\"").matcher(value);
			if(ref.find()) {
				versionRef = ref.group(1);
			}
			if(module != null) {
				String[] parts = module.split(":", -1);
				if(parts.length == 2) {
					group = parts[0];
					name = parts[1];
				}
			}
			if(group != null && name != null) {
				dependency = new MavenProject.Dependency();
				dependency.group = group;
				dependency.artifact = name;
				dependency.version = versionRef != null ? versions.getOrDefault(versionRef, "") : version == null ? "" : version;
			}
		}
		if(dependency != null) {
			dependency.baseDir = dir;
		}
		return dependency;
	}

	static String unquote(String value) {
		String quoted = firstQuoted(value);
		return quoted == null ? value : quoted;
	}

	static String firstQuoted(String text) {
		Matcher matcher = Pattern.compile("['\"]([^'\"]+)['\"]").matcher(text);
		return matcher.find() ? matcher.group(1) : null;
	}

	static List<String> quotedStrings(String text) {
		List<String> strings = new ArrayList<String>();
		Matcher matcher = Pattern.compile("['\"]([^'\"]+)['\"]").matcher(text);
		while(matcher.find()) {
			strings.add(matcher.group(1));
		}
		return strings;
	}

	static String namedValue(String text, String name) {
		Matcher mapOf = Pattern.compile("['\"]" + Pattern.quote(name) + "['\"]\\s+to\\s+['\"]([^'\"]+)['\"]").matcher(text);
		if(mapOf.find()) {
			return mapOf.group(1);
		}
		Matcher plain = Pattern.compile("\\b" + Pattern.quote(name) + "\\b\\s*[:=]\\s*['\"]([^'\"]+)['\"]").matcher(text);
		return plain.find() ? plain.group(1) : null;
	}

	static List<String> namedValues(String text, String name) {
		List<String> values = new ArrayList<String>();
		Matcher matcher = Pattern.compile("\\b" + Pattern.quote(name) + "\\b\\s*[:=]\\s*\\[([^\\]]*)\\]").matcher(text);
		if(matcher.find()) {
			values.addAll(quotedStrings(matcher.group(1)));
		}
		return values;
	}

	// Removes // and block comments, keeping string contents (coordinates live in them) and line breaks.
	static String stripComments(String text) {
		StringBuilder out = new StringBuilder(text.length());
		int i = 0;
		int length = text.length();
		while(i < length) {
			char c = text.charAt(i);
			if(c == '/' && i + 1 < length && text.charAt(i + 1) == '/') {
				while(i < length && text.charAt(i) != '\n') {
					i++;
				}
				continue;
			}
			if(c == '/' && i + 1 < length && text.charAt(i + 1) == '*') {
				i += 2;
				while(i < length && !(text.charAt(i) == '*' && i + 1 < length && text.charAt(i + 1) == '/')) {
					if(text.charAt(i) == '\n') {
						out.append('\n');
					}
					i++;
				}
				i = Math.min(length, i + 2);
				out.append(' ');
				continue;
			}
			if(c == '\'' || c == '"') {
				boolean triple = i + 2 < length && text.charAt(i + 1) == c && text.charAt(i + 2) == c;
				out.append(c);
				i++;
				if(triple) {
					out.append(c).append(c);
					i += 2;
					while(i < length) {
						if(text.charAt(i) == '\\' && i + 1 < length) {
							out.append(text.charAt(i)).append(text.charAt(i + 1));
							i += 2;
							continue;
						}
						if(text.charAt(i) == c && i + 2 < length && text.charAt(i + 1) == c && text.charAt(i + 2) == c) {
							out.append(c).append(c).append(c);
							i += 3;
							break;
						}
						out.append(text.charAt(i));
						i++;
					}
				} else {
					while(i < length) {
						char inside = text.charAt(i);
						out.append(inside);
						i++;
						if(inside == '\\' && i < length) {
							out.append(text.charAt(i));
							i++;
						} else if(inside == c || inside == '\n') {
							break;
						}
					}
				}
				continue;
			}
			out.append(c);
			i++;
		}
		return out.toString();
	}
}
