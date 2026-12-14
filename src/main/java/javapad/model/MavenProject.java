package javapad.model;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

// Reads a project's pom.xml and resolves its dependencies, transitively, to jars in the local Maven
// repository (~/.m2/repository, or maven.repo.local / settings.xml when those say otherwise). The same
// resolution, through POMs, is reused for Gradle and sbt dependencies found in their caches.
// The jars are gathered for a Maven classpath container entry (org.eclipse.m2e.MAVEN2_CLASSPATH_CONTAINER):
// the one ProjectGenerator writes into a .classpath it generates for a project with a pom.xml, and one an
// existing .classpath (m2e's, say) carries. Expanding the container puts the jars on the classpath when
// editing (code intelligence), compiling and running. Nothing is downloaded: an artifact that is not in
// the local repository is still listed by path (so it is picked up once downloaded) and reported as a
// warning. Parsed poms are cached across resolves, keyed by path and modification time, so re-resolving
// on a refresh stays cheap.
public class MavenProject {
	private static final Pattern VARIABLE = Pattern.compile("\\$\\{([^}]+)\\}");
	private static final Map<String, Pom> PARSED_POMS = new HashMap<String, Pom>();

	private final ArtifactStore store;
	private final List<String> warnings;
	private final Map<String, EffectivePom> effectivePoms = new HashMap<String, EffectivePom>();
	private final Set<String> loadingPoms = new HashSet<String>();

	MavenProject(ArtifactStore store, List<String> warnings) {
		this.store = store;
		this.warnings = warnings;
	}

	// Where artifacts are found: the Maven local repository layout, or the Gradle cache layout.
	interface ArtifactStore {
		File find(String group, String artifact, String version, String fileName);

		List<String> versions(String group, String artifact);

		String missing(String coordinates);
	}

	static class MavenStore implements ArtifactStore {
		private final File root;
		private final String label;
		private final String hint;

		MavenStore(File root) {
			this(root, "Maven", "run mvn dependency:resolve");
		}

		MavenStore(File root, String label, String hint) {
			this.root = root.toPath().toAbsolutePath().normalize().toFile();
			this.label = label;
			this.hint = hint;
		}

		public File find(String group, String artifact, String version, String fileName) {
			Path path = root.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version).resolve(fileName);
			return path.toAbsolutePath().normalize().toFile();
		}

		public List<String> versions(String group, String artifact) {
			return versionFolders(root.toPath().resolve(group.replace('.', '/')).resolve(artifact).toFile());
		}

		public String missing(String coordinates) {
			return label + " dependency not in local repository: " + coordinates + " (" + hint + ")";
		}
	}

	// The Gradle cache: modules-2/files-2.1/<group>/<artifact>/<version>/<origin hash>/<file>
	static class GradleStore implements ArtifactStore {
		private final File root;

		GradleStore(File root) {
			this.root = root.toPath().toAbsolutePath().normalize().toFile();
		}

		public File find(String group, String artifact, String version, String fileName) {
			File dir = root.toPath().resolve(group.replace('.', '/')).resolve(artifact).resolve(version).toFile();
			File direct = new File(dir, fileName);
			if(direct.isFile()) {
				return direct;
			}
			File[] origins = dir.listFiles();
			if(origins != null) {
				for(File origin : origins) {
					File candidate = new File(origin, fileName);
					if(candidate.isFile()) {
						return candidate;
					}
				}
			}
			return direct;
		}

		public List<String> versions(String group, String artifact) {
			return versionFolders(root.toPath().resolve(group.replace('.', '/')).resolve(artifact).toFile());
		}

		public String missing(String coordinates) {
			return "Gradle dependency not in local repository: " + coordinates + " (run gradle dependencies to download it)";
		}
	}

	static List<String> versionFolders(File folder) {
		List<String> versions = new ArrayList<String>();
		File[] files = folder.listFiles();
		if(files != null) {
			for(File file : files) {
				if(file.isDirectory()) {
					versions.add(file.getName());
				}
			}
		}
		return versions;
	}

	// One dependency from a pom (or dependencyManagement entry), before interpolation unless said otherwise.
	static class Dependency {
		String group = "";
		String artifact = "";
		String version = "";
		String scope = "";
		String type = "jar";
		String classifier = "";
		String systemPath = "";
		boolean optional;
		File baseDir;
		List<String> exclusions = new ArrayList<String>();

		String effectiveClassifier() {
			if(classifier.isEmpty() && type.equals("test-jar")) {
				return "tests";
			}
			return classifier;
		}

		String key() {
			return group + ":" + artifact + ":" + type + ":" + effectiveClassifier();
		}

		String coordinates() {
			return group + ":" + artifact + ":" + version;
		}
	}

	static class Parent {
		String group = "";
		String artifact = "";
		String version = "";
		// null when relativePath is absent (the default ../pom.xml then applies), "" when it is present but empty
		String relativePath;
	}

	// A pom as written, with values still containing ${...} references.
	static class Pom {
		File file;
		String group = "";
		String artifact = "";
		String version = "";
		Parent parent;
		Map<String, String> properties = new LinkedHashMap<String, String>();
		Map<String, Dependency> management = new LinkedHashMap<String, Dependency>();
		List<Dependency> dependencies = new ArrayList<Dependency>();
	}

	// A pom with its parent chain merged in: properties, dependencyManagement and dependencies inherited,
	// coordinates inherited when the pom does not state them. Values are still uninterpolated.
	static class EffectivePom {
		File file;
		String group = "";
		String artifact = "";
		String version = "";
		Map<String, String> properties = new LinkedHashMap<String, String>();
		Map<String, Dependency> management = new LinkedHashMap<String, Dependency>();
		List<Dependency> dependencies = new ArrayList<Dependency>();
	}

	// A dependency being resolved, with the scope it effectively has and the exclusions applying to its children.
	static class Resolution {
		final Dependency dependency;
		final String scope;
		final List<String> exclusions;
		final boolean direct;

		Resolution(Dependency dependency, String scope, List<String> exclusions, boolean direct) {
			this.dependency = dependency;
			this.scope = scope;
			this.exclusions = exclusions;
			this.direct = direct;
		}
	}

	public static boolean hasPom(File root) {
		return new File(root, "pom.xml").isFile();
	}

	// The dependency jars of a folder's pom.xml, resolved in the local Maven repository; empty when it has none.
	public static List<File> dependencyJars(File dir, List<String> warnings) {
		if(!hasPom(dir)) {
			return new ArrayList<File>();
		}
		try {
			return resolve(new File(dir, "pom.xml"), localRepository(), warnings);
		} catch(Exception e) {
			warnings.add("Cannot read pom.xml: " + e.getMessage());
			return new ArrayList<File>();
		}
	}

	// The local Maven repository: -Dmaven.repo.local, then <localRepository> in ~/.m2/settings.xml, then the default.
	static File localRepository() {
		String home = System.getProperty("user.home", "");
		String property = System.getProperty("maven.repo.local");
		if(property != null && !property.isBlank()) {
			return new File(settingsValue(property.trim())).toPath().toAbsolutePath().normalize().toFile();
		}
		File settings = new File(new File(home, ".m2"), "settings.xml");
		if(settings.isFile()) {
			try {
				Element local = child(readXml(settings).getDocumentElement(), "localRepository");
				if(local != null && !local.getTextContent().trim().isEmpty()) {
					return new File(settingsValue(local.getTextContent().trim())).toPath().toAbsolutePath().normalize().toFile();
				}
			} catch(Exception e) {
				// an unreadable settings file leaves the default repository in place
			}
		}
		return new File(new File(home, ".m2"), "repository");
	}

	static String settingsValue(String value) {
		Map<String, String> properties = new HashMap<String, String>();
		properties.put("user.home", System.getProperty("user.home", ""));
		return interpolate(value, properties);
	}

	static List<File> resolve(File pom, File repo, List<String> warnings) throws Exception {
		return new MavenProject(new MavenStore(repo), warnings).resolve(pom);
	}

	// The dependency jars of a pom, nearest declaration winning (Maven's mediation), in breadth-first order.
	List<File> resolve(File pomFile) throws Exception {
		EffectivePom top = effectivePom(pomFile);
		if(top == null) {
			return new ArrayList<File>();
		}
		Map<String, Dependency> topManaged = managed(top);
		List<Dependency> direct = new ArrayList<Dependency>();
		for(Dependency raw : top.dependencies) {
			Dependency dependency = interpolate(raw, top.properties);
			applyManaged(dependency, topManaged, false);
			direct.add(dependency);
		}
		return resolveDependencies(direct, topManaged);
	}

	// The dependency jars of already-declared dependencies (a Gradle or sbt build's), resolved transitively
	// through their POMs in this store, with the project's managed versions (its BOMs) applied over transitives.
	List<File> resolveDependencies(List<Dependency> direct, Map<String, Dependency> topManaged) {
		List<File> jars = new ArrayList<File>();
		Queue<Resolution> queue = new ArrayDeque<Resolution>();
		Set<String> seen = new HashSet<String>();
		for(Dependency dependency : direct) {
			consider(queue, seen, dependency, null, new ArrayList<String>(), true);
		}
		while(!queue.isEmpty()) {
			Resolution node = queue.remove();
			File jar = jarFor(node.dependency);
			if(jar != null && !jars.contains(jar)) {
				jars.add(jar);
			}
			expand(node, topManaged, queue, seen);
		}
		return jars;
	}

	// The pom file of an artifact in this store, or null when it is not there.
	File pomFileFor(String group, String artifact, String version) {
		File pom = artifactFile(group, artifact, version, artifact + "-" + version + ".pom");
		return pom.isFile() ? pom : null;
	}

	// The effective dependencyManagement of a pom file in this store.
	Map<String, Dependency> managementOf(File pomFile) throws Exception {
		EffectivePom pom = effectivePom(pomFile);
		return pom == null ? new LinkedHashMap<String, Dependency>() : managed(pom);
	}

	// Enqueues a dependency unless mediation, optionality, scope or an exclusion rules it out.
	void consider(Queue<Resolution> queue, Set<String> seen, Dependency dependency, Resolution parent, List<String> parentExclusions, boolean direct) {
		if(isExcluded(parentExclusions, dependency)) {
			return;
		}
		if(!direct && dependency.optional) {
			return;
		}
		String declared = dependency.scope.isEmpty() ? "compile" : dependency.scope;
		if(declared.equals("import")) {
			return;
		}
		if(!direct && (declared.equals("provided") || declared.equals("test"))) {
			// a provided or test dependency of another dependency never becomes transitive
			return;
		}
		if(seen.contains(dependency.key())) {
			return;
		}
		String scope = declared;
		if(!direct && parent != null && !parent.scope.equals("compile")) {
			// provided, runtime and test scopes are what the child effectively gets from its parent
			scope = parent.scope;
		}
		List<String> exclusions = new ArrayList<String>(parentExclusions);
		for(String exclusion : dependency.exclusions) {
			if(!exclusions.contains(exclusion)) {
				exclusions.add(exclusion);
			}
		}
		seen.add(dependency.key());
		queue.add(new Resolution(dependency, scope, exclusions, direct));
	}

	static boolean isExcluded(List<String> exclusions, Dependency dependency) {
		for(String exclusion : exclusions) {
			String[] parts = exclusion.split(":", -1);
			String group = parts.length > 0 ? parts[0] : "";
			String artifact = parts.length > 1 ? parts[1] : "";
			if((group.equals("*") || group.equals(dependency.group)) && (artifact.equals("*") || artifact.equals(dependency.artifact))) {
				return true;
			}
		}
		return false;
	}

	// Enqueues the children of a resolved dependency, from its pom in the local repository.
	void expand(Resolution node, Map<String, Dependency> topManaged, Queue<Resolution> queue, Set<String> seen) {
		if(node.dependency.scope.equals("system")) {
			return;
		}
		File pomFile = artifactPomFile(node.dependency);
		if(pomFile == null) {
			return;
		}
		EffectivePom pom;
		try {
			pom = effectivePom(pomFile);
		} catch(Exception e) {
			warn("Cannot read pom for " + node.dependency.coordinates() + ": " + e.getMessage());
			return;
		}
		if(pom == null) {
			return;
		}
		Map<String, Dependency> ownManaged = managed(pom);
		for(Dependency raw : pom.dependencies) {
			Dependency child = interpolate(raw, pom.properties);
			applyManaged(child, ownManaged, false);
			applyManaged(child, topManaged, true);
			consider(queue, seen, child, node, node.exclusions, false);
		}
	}

	// Fills a dependency's version from dependencyManagement (overriding it only when asked, as the
	// project's own management does over transitive versions), its scope when it has none, and exclusions.
	static void applyManaged(Dependency dependency, Map<String, Dependency> managed, boolean overrideVersion) {
		Dependency entry = managed.get(dependency.key());
		if(entry == null) {
			return;
		}
		if((overrideVersion || dependency.version.isEmpty()) && !entry.version.isEmpty()) {
			dependency.version = entry.version;
		}
		if(dependency.scope.isEmpty()) {
			dependency.scope = entry.scope;
		}
		if(entry.optional) {
			dependency.optional = true;
		}
		for(String exclusion : entry.exclusions) {
			if(!dependency.exclusions.contains(exclusion)) {
				dependency.exclusions.add(exclusion);
			}
		}
	}

	// The jar for a dependency in the local repository (its system path for a system dependency), or null
	// for a pom/war/ear type and for one whose version cannot be resolved. The version is settled here.
	File jarFor(Dependency dependency) {
		if(dependency.scope.equals("system")) {
			File file = new File(dependency.systemPath);
			if(!file.isAbsolute()) {
				file = new File(dependency.baseDir, dependency.systemPath);
			}
			file = file.toPath().toAbsolutePath().normalize().toFile();
			if(!file.isFile()) {
				warn("Maven system dependency not found: " + dependency.coordinates() + " at " + file.getPath());
			}
			return file;
		}
		String version = resolveVersion(dependency);
		if(version == null) {
			return null;
		}
		if(dependency.type.equals("pom") || dependency.type.equals("war") || dependency.type.equals("ear") || dependency.type.equals("maven-plugin")) {
			return null;
		}
		File jar = artifactFile(dependency.group, dependency.artifact, version, dependency.artifact + "-" + version + (dependency.effectiveClassifier().isEmpty() ? "" : "-" + dependency.effectiveClassifier()) + ".jar");
		if(!jar.isFile()) {
			warn(store.missing(dependency.coordinates()));
		}
		return jar;
	}

	File artifactPomFile(Dependency dependency) {
		if(dependency.version.isEmpty() || dependency.version.contains("${")) {
			return null;
		}
		File pom = artifactFile(dependency.group, dependency.artifact, dependency.version, dependency.artifact + "-" + dependency.version + ".pom");
		return pom.isFile() ? pom : null;
	}

	File artifactFile(String group, String artifact, String version, String fileName) {
		return store.find(group, artifact, version, fileName);
	}

	// The version to use for a dependency: itself, or the highest locally cached version a range or a
	// dynamic version (1.+, latest.release) allows.
	String resolveVersion(Dependency dependency) {
		String version = dependency.version.trim();
		if(version.isEmpty()) {
			warn("Dependency without a version: " + dependency.group + ":" + dependency.artifact);
			return null;
		}
		if(version.contains("${")) {
			warn("Dependency with an unresolved version: " + dependency.group + ":" + dependency.artifact + ":" + version);
			return null;
		}
		String resolved = null;
		if(version.startsWith("[") || version.startsWith("(")) {
			resolved = resolveRange(dependency.group, dependency.artifact, version);
		} else if(version.equals("latest.release") || version.equals("latest.integration")) {
			resolved = highestVersion(dependency.group, dependency.artifact, "");
		} else if(version.endsWith("+")) {
			resolved = highestVersion(dependency.group, dependency.artifact, version.substring(0, version.length() - 1));
		}
		if(resolved == null && (version.startsWith("[") || version.startsWith("(") || version.endsWith("+") || version.startsWith("latest."))) {
			warn("No locally cached version matches " + dependency.coordinates());
			return null;
		}
		dependency.version = resolved == null ? version : resolved;
		return dependency.version;
	}

	String highestVersion(String group, String artifact, String prefix) {
		String best = null;
		for(String name : store.versions(group, artifact)) {
			if(name.startsWith(prefix) && (best == null || compareVersions(name, best) > 0)) {
				best = name;
			}
		}
		return best;
	}

	String resolveRange(String group, String artifact, String range) {
		String inside = range.substring(1, range.length() - 1);
		boolean lowerInclusive = range.startsWith("[");
		boolean upperInclusive = range.endsWith("]");
		String lower = "";
		String upper = inside;
		int comma = inside.indexOf(',');
		if(comma >= 0) {
			lower = inside.substring(0, comma).trim();
			upper = inside.substring(comma + 1).trim();
		}
		String best = null;
		for(String name : store.versions(group, artifact)) {
			if(!lower.isEmpty() && (compareVersions(name, lower) < 0 || (!lowerInclusive && compareVersions(name, lower) == 0))) {
				continue;
			}
			if(!upper.isEmpty() && (compareVersions(name, upper) > 0 || (!upperInclusive && compareVersions(name, upper) == 0))) {
				continue;
			}
			if(best == null || compareVersions(name, best) > 0) {
				best = name;
			}
		}
		return best;
	}

	// Token by token on '.' and '-', numbers numerically, anything else as text; a missing token counts as 0.
	static int compareVersions(String left, String right) {
		String[] a = left.split("[.]");
		String[] b = right.split("[.]");
		int length = Math.max(a.length, b.length);
		for(int i = 0; i < length; i++) {
			int compared = compareTokens(i < a.length ? a[i] : "", i < b.length ? b[i] : "");
			if(compared != 0) {
				return compared;
			}
		}
		return 0;
	}

	static int compareTokens(String left, String right) {
		String[] a = left.split("-", -1);
		String[] b = right.split("-", -1);
		int length = Math.max(a.length, b.length);
		for(int i = 0; i < length; i++) {
			String x = i < a.length ? a[i] : "";
			String y = i < b.length ? b[i] : "";
			Integer numberX = number(x);
			Integer numberY = number(y);
			int compared;
			if(numberX != null && numberY != null) {
				compared = Integer.compare(numberX, numberY);
			} else if(numberX != null) {
				compared = 1;
			} else if(numberY != null) {
				compared = -1;
			} else {
				compared = x.compareTo(y);
			}
			if(compared != 0) {
				return compared;
			}
		}
		return 0;
	}

	static Integer number(String token) {
		if(token.isEmpty()) {
			return 0;
		}
		try {
			return Integer.valueOf(token);
		} catch(NumberFormatException e) {
			return null;
		}
	}

	void warn(String message) {
		if(!warnings.contains(message)) {
			warnings.add(message);
		}
	}

	// The effective dependencyManagement of a pom: its BOM imports (scope import, type pom) under its explicit entries.
	Map<String, Dependency> managed(EffectivePom pom) {
		return managed(pom, new HashSet<String>());
	}

	Map<String, Dependency> managed(EffectivePom pom, Set<String> boms) {
		Map<String, Dependency> result = new LinkedHashMap<String, Dependency>();
		for(Dependency raw : pom.management.values()) {
			if(!raw.scope.equals("import")) {
				continue;
			}
			Dependency bom = interpolate(raw, pom.properties);
			String version = resolveVersion(bom);
			if(version == null) {
				continue;
			}
			String key = bom.group + ":" + bom.artifact + ":" + version;
			if(!boms.add(key)) {
				continue;
			}
			File bomPom = artifactFile(bom.group, bom.artifact, version, bom.artifact + "-" + version + ".pom");
			if(!bomPom.isFile()) {
				warn("BOM not in local repository: " + bom.coordinates());
			} else {
				try {
					EffectivePom bomEffective = effectivePom(bomPom);
					if(bomEffective != null) {
						for(Map.Entry<String, Dependency> entry : managed(bomEffective, boms).entrySet()) {
							result.putIfAbsent(entry.getKey(), entry.getValue());
						}
					}
				} catch(Exception e) {
					warn("Cannot read BOM " + bom.coordinates() + ": " + e.getMessage());
				}
			}
			boms.remove(key);
		}
		for(Dependency raw : pom.management.values()) {
			if(raw.scope.equals("import")) {
				continue;
			}
			Dependency dependency = interpolate(raw, pom.properties);
			result.put(dependency.key(), dependency);
		}
		return result;
	}

	// A pom with its parent chain merged in (parent from relativePath, else the local repository).
	EffectivePom effectivePom(File file) throws Exception {
		String path = file.toPath().toAbsolutePath().normalize().toString();
		EffectivePom cached = effectivePoms.get(path);
		if(cached != null) {
			return cached;
		}
		if(!loadingPoms.add(path)) {
			return null;
		}
		try {
			Pom pom = parsePom(file);
			EffectivePom parent = null;
			if(pom.parent != null) {
				File parentFile = findParentPom(pom);
				if(parentFile == null) {
					Parent declared = pom.parent;
					warn("Maven parent pom not found: " + interpolate(declared.group, pom.properties) + ":" + interpolate(declared.artifact, pom.properties) + ":" + interpolate(declared.version, pom.properties));
				} else {
					try {
						parent = effectivePom(parentFile);
					} catch(Exception e) {
						warn("Cannot read Maven parent pom " + parentFile.getPath() + ": " + e.getMessage());
					}
				}
			}
			EffectivePom effective = merge(pom, parent);
			effectivePoms.put(path, effective);
			return effective;
		} finally {
			loadingPoms.remove(path);
		}
	}

	EffectivePom merge(Pom pom, EffectivePom parent) {
		EffectivePom effective = new EffectivePom();
		effective.file = pom.file;
		if(parent != null) {
			effective.properties.putAll(parent.properties);
		}
		effective.properties.putAll(pom.properties);
		effective.group = interpolate(pom.group.isEmpty() && parent != null ? parent.group : pom.group, effective.properties);
		effective.artifact = interpolate(pom.artifact, effective.properties);
		effective.version = interpolate(pom.version.isEmpty() && parent != null ? parent.version : pom.version, effective.properties);
		putPredefined(effective, pom, parent);
		if(parent != null) {
			for(String key : parent.management.keySet()) {
				effective.management.put(key, parent.management.get(key));
			}
			for(Dependency dependency : parent.dependencies) {
				effective.dependencies.add(dependency);
			}
		}
		for(Map.Entry<String, Dependency> entry : pom.management.entrySet()) {
			effective.management.put(entry.getKey(), entry.getValue());
		}
		Map<String, Dependency> dependencies = new LinkedHashMap<String, Dependency>();
		for(Dependency dependency : effective.dependencies) {
			dependencies.put(dependency.key(), dependency);
		}
		for(Dependency dependency : pom.dependencies) {
			dependencies.put(dependency.key(), dependency);
		}
		effective.dependencies = new ArrayList<Dependency>(dependencies.values());
		return effective;
	}

	// project.* (and pom.*) built-in properties, over the pom's own properties.
	void putPredefined(EffectivePom effective, Pom pom, EffectivePom parent) {
		Map<String, String> properties = effective.properties;
		properties.put("project.groupId", effective.group);
		properties.put("pom.groupId", effective.group);
		properties.put("project.artifactId", effective.artifact);
		properties.put("pom.artifactId", effective.artifact);
		properties.put("project.version", effective.version);
		properties.put("pom.version", effective.version);
		properties.put("project.basedir", pom.file.getAbsoluteFile().getParent());
		properties.put("pom.basedir", pom.file.getAbsoluteFile().getParent());
		if(parent != null) {
			properties.put("project.parent.groupId", parent.group);
			properties.put("project.parent.artifactId", parent.artifact);
			properties.put("project.parent.version", parent.version);
		} else if(pom.parent != null) {
			properties.put("project.parent.groupId", interpolate(pom.parent.group, properties));
			properties.put("project.parent.artifactId", interpolate(pom.parent.artifact, properties));
			properties.put("project.parent.version", interpolate(pom.parent.version, properties));
		}
	}

	File findParentPom(Pom pom) {
		Parent parent = pom.parent;
		File dir = pom.file.getAbsoluteFile().getParentFile();
		if(parent.relativePath != null && !parent.relativePath.isEmpty()) {
			File candidate = new File(dir, interpolate(parent.relativePath, pom.properties));
			if(candidate.isFile()) {
				return candidate;
			}
			return repositoryPom(parent, pom.properties);
		}
		if(parent.relativePath != null) {
			return repositoryPom(parent, pom.properties);
		}
		File candidate = new File(dir.getParentFile(), "pom.xml");
		if(candidate.isFile() && sameCoordinates(candidate, parent, pom.properties)) {
			return candidate;
		}
		return repositoryPom(parent, pom.properties);
	}

	boolean sameCoordinates(File candidate, Parent parent, Map<String, String> properties) {
		try {
			Pom pom = parsePom(candidate);
			String group = pom.group;
			if(group.isEmpty() && pom.parent != null) {
				group = pom.parent.group;
			}
			return interpolate(pom.artifact, pom.properties).equals(interpolate(parent.artifact, properties)) && interpolate(group, pom.properties).equals(interpolate(parent.group, properties));
		} catch(Exception e) {
			return false;
		}
	}

	File repositoryPom(Parent parent, Map<String, String> properties) {
		String group = interpolate(parent.group, properties);
		String artifact = interpolate(parent.artifact, properties);
		String version = interpolate(parent.version, properties);
		if(group.isEmpty() || artifact.isEmpty() || version.isEmpty() || version.contains("${")) {
			return null;
		}
		File pom = artifactFile(group, artifact, version, artifact + "-" + version + ".pom");
		return pom.isFile() ? pom : null;
	}

	Pom parsePom(File file) throws Exception {
		String path = file.toPath().toAbsolutePath().normalize() + "|" + file.lastModified() + "|" + file.length();
		synchronized(PARSED_POMS) {
			Pom cached = PARSED_POMS.get(path);
			if(cached != null) {
				return cached;
			}
		}
		Element root = readXml(file).getDocumentElement();
		Pom pom = new Pom();
		pom.file = file.toPath().toAbsolutePath().normalize().toFile();
		pom.group = childText(root, "groupId");
		pom.artifact = childText(root, "artifactId");
		pom.version = childText(root, "version");
		Element parent = child(root, "parent");
		if(parent != null) {
			Parent declared = new Parent();
			declared.group = childText(parent, "groupId");
			declared.artifact = childText(parent, "artifactId");
			declared.version = childText(parent, "version");
			Element relativePath = child(parent, "relativePath");
			declared.relativePath = relativePath == null ? null : relativePath.getTextContent().trim();
			pom.parent = declared;
		}
		Element properties = child(root, "properties");
		if(properties != null) {
			NodeList entries = properties.getChildNodes();
			for(int i = 0; i < entries.getLength(); i++) {
				Node entry = entries.item(i);
				if(entry instanceof Element) {
					pom.properties.put(entry.getNodeName(), entry.getTextContent().trim());
				}
			}
		}
		for(Dependency dependency : parseDependencies(child(root, "dependencies"), pom.file)) {
			pom.dependencies.add(dependency);
		}
		Element management = child(root, "dependencyManagement");
		if(management != null) {
			for(Dependency dependency : parseDependencies(child(management, "dependencies"), pom.file)) {
				pom.management.put(dependency.key(), dependency);
			}
		}
		synchronized(PARSED_POMS) {
			PARSED_POMS.put(path, pom);
		}
		return pom;
	}

	static List<Dependency> parseDependencies(Element section, File pomFile) {
		List<Dependency> dependencies = new ArrayList<Dependency>();
		if(section == null) {
			return dependencies;
		}
		for(Element element : children(section, "dependency")) {
			Dependency dependency = new Dependency();
			dependency.baseDir = pomFile.getAbsoluteFile().getParentFile();
			dependency.group = childText(element, "groupId");
			dependency.artifact = childText(element, "artifactId");
			dependency.version = childText(element, "version");
			dependency.scope = childText(element, "scope");
			String type = childText(element, "type");
			dependency.type = type.isEmpty() ? "jar" : type;
			dependency.classifier = childText(element, "classifier");
			dependency.systemPath = childText(element, "systemPath");
			dependency.optional = childText(element, "optional").equalsIgnoreCase("true");
			Element exclusions = child(element, "exclusions");
			if(exclusions != null) {
				for(Element exclusion : children(exclusions, "exclusion")) {
					String group = childText(exclusion, "groupId");
					String artifact = childText(exclusion, "artifactId");
					dependency.exclusions.add((group.isEmpty() ? "*" : group) + ":" + (artifact.isEmpty() ? "*" : artifact));
				}
			}
			dependencies.add(dependency);
		}
		return dependencies;
	}

	static Dependency interpolate(Dependency dependency, Map<String, String> properties) {
		Dependency copy = new Dependency();
		copy.group = interpolate(dependency.group, properties);
		copy.artifact = interpolate(dependency.artifact, properties);
		copy.version = interpolate(dependency.version, properties);
		copy.scope = interpolate(dependency.scope, properties);
		copy.type = interpolate(dependency.type, properties);
		if(copy.type.isEmpty()) {
			copy.type = "jar";
		}
		copy.classifier = interpolate(dependency.classifier, properties);
		copy.systemPath = interpolate(dependency.systemPath, properties);
		copy.optional = dependency.optional;
		copy.baseDir = dependency.baseDir;
		for(String exclusion : dependency.exclusions) {
			copy.exclusions.add(interpolate(exclusion, properties));
		}
		return copy;
	}

	// ${name} from the properties (and ${env.NAME}), repeated until nothing changes any more.
	static String interpolate(String value, Map<String, String> properties) {
		if(value == null) {
			return "";
		}
		String result = value;
		for(int pass = 0; pass < 10; pass++) {
			Matcher matcher = VARIABLE.matcher(result);
			StringBuffer replaced = new StringBuffer();
			boolean changed = false;
			while(matcher.find()) {
				String key = matcher.group(1).trim();
				String replacement = properties.get(key);
				if(replacement == null && key.startsWith("env.")) {
					replacement = System.getenv(key.substring(4));
				}
				if(replacement == null) {
					matcher.appendReplacement(replaced, Matcher.quoteReplacement(matcher.group()));
				} else {
					changed = true;
					matcher.appendReplacement(replaced, Matcher.quoteReplacement(replacement));
				}
			}
			matcher.appendTail(replaced);
			result = replaced.toString();
			if(!changed) {
				break;
			}
		}
		return result;
	}

	static Document readXml(File file) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		try {
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		} catch(Exception e) {
			// the JDK here accepts the feature; without it the parse below still works
		}
		factory.setExpandEntityReferences(false);
		return factory.newDocumentBuilder().parse(file);
	}

	static Element child(Element parent, String name) {
		if(parent == null) {
			return null;
		}
		NodeList children = parent.getChildNodes();
		for(int i = 0; i < children.getLength(); i++) {
			Node node = children.item(i);
			if(node instanceof Element && node.getNodeName().equals(name)) {
				return (Element)node;
			}
		}
		return null;
	}

	static List<Element> children(Element parent, String name) {
		List<Element> result = new ArrayList<Element>();
		if(parent == null) {
			return result;
		}
		NodeList nodes = parent.getChildNodes();
		for(int i = 0; i < nodes.getLength(); i++) {
			Node node = nodes.item(i);
			if(node instanceof Element && node.getNodeName().equals(name)) {
				result.add((Element)node);
			}
		}
		return result;
	}

	static String childText(Element parent, String name) {
		Element element = child(parent, name);
		return element == null ? "" : element.getTextContent().trim();
	}
}
