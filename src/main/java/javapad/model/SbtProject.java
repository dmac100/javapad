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

// An sbt build (build.sbt) with no pom.xml and no Gradle build: its libraryDependencies are resolved,
// transitively through their POMs, to jars in the Coursier cache sbt uses
// (~/.cache/coursier/v1/https/repo1.maven.org/maven2, or COURSIER_CACHE / -Dcoursier.cache),
// for the .classpath JavaPad generates.
public class SbtProject {
	private static final Pattern DEPENDENCY = Pattern.compile("\"([^\"]+)\"\\s*(%%?)\\s*\"([^\"]+)\"\\s*%\\s*(?:\"([^\"]+)\"|([A-Za-z_]\\w*))(?:\\s*%\\s*\"([^\"]+)\")?");

	public static boolean hasSbt(File dir) {
		return new File(dir, "build.sbt").isFile();
	}

	// The Coursier cache's Maven repository root: -Dcoursier.cache, then $COURSIER_CACHE/v1/... (the
	// cache root COURSIER_CACHE names), then the default under ~/.cache/coursier.
	static File coursierRepository() {
		String property = System.getProperty("coursier.cache");
		if(property != null && !property.isBlank()) {
			return new File(property.trim());
		}
		String environment = System.getenv("COURSIER_CACHE");
		File cache = environment == null || environment.isBlank() ? new File(new File(System.getProperty("user.home", ""), ".cache"), "coursier") : new File(environment);
		return new File(new File(new File(new File(cache, "v1"), "https"), "repo1.maven.org"), "maven2");
	}

	public static List<File> dependencyJars(File dir, List<String> warnings) {
		File build = new File(dir, "build.sbt");
		if(!build.isFile()) {
			return new ArrayList<File>();
		}
		try {
			String text = GradleProject.stripComments(Files.readString(build.toPath(), StandardCharsets.UTF_8));
			Map<String, String> variables = new LinkedHashMap<String, String>();
			Matcher values = Pattern.compile("\\bval\\s+([A-Za-z_]\\w*)\\s*=\\s*\"([^\"]+)\"").matcher(text);
			while(values.find()) {
				variables.put(values.group(1), values.group(2));
			}
			String scalaBinary = scalaBinaryVersion(text);
			List<MavenProject.Dependency> direct = new ArrayList<MavenProject.Dependency>();
			Matcher matcher = DEPENDENCY.matcher(text);
			while(matcher.find()) {
				MavenProject.Dependency dependency = dependency(matcher, scalaBinary, variables, dir, warnings);
				if(dependency != null) {
					direct.add(dependency);
				}
			}
			MavenProject maven = new MavenProject(new MavenProject.MavenStore(coursierRepository(), "sbt", "run sbt update to download it"), warnings);
			return maven.resolveDependencies(direct, new LinkedHashMap<String, MavenProject.Dependency>());
		} catch(Exception e) {
			warnings.add("Cannot read build.sbt: " + e.getMessage());
			return new ArrayList<File>();
		}
	}

	static String scalaBinaryVersion(String text) {
		Matcher direct = Pattern.compile("scalaBinaryVersion\\s*:=\\s*\"([^\"]+)\"").matcher(text);
		if(direct.find()) {
			return direct.group(1);
		}
		Matcher version = Pattern.compile("scalaVersion\\s*:=\\s*\"(\\d+)\\.(\\d+)[^\"]*\"").matcher(text);
		return version.find() ? version.group(1) + "." + version.group(2) : null;
	}

	static MavenProject.Dependency dependency(Matcher matcher, String scalaBinary, Map<String, String> variables, File dir, List<String> warnings) {
		String group = matcher.group(1);
		boolean scala = matcher.group(2).equals("%%");
		String artifact = matcher.group(3);
		if(scala) {
			if(scalaBinary == null) {
				warnings.add("sbt dependency " + group + ":" + artifact + " uses %% but no scalaVersion was found in build.sbt");
				return null;
			}
			artifact += "_" + scalaBinary;
		}
		String version = matcher.group(4) != null ? matcher.group(4) : variables.get(matcher.group(5));
		if(version == null) {
			warnings.add("sbt dependency " + group + ":" + artifact + " has an unresolved version in build.sbt");
			return null;
		}
		MavenProject.Dependency dependency = new MavenProject.Dependency();
		dependency.group = group;
		dependency.artifact = artifact;
		dependency.version = version;
		dependency.baseDir = dir;
		String extra = matcher.group(6);
		if(extra != null) {
			if(extra.equals("test") || extra.equals("provided") || extra.equals("runtime") || extra.equals("compile")) {
				dependency.scope = extra;
			} else if(extra.equals("optional")) {
				dependency.scope = "compile";
				dependency.optional = true;
			} else {
				dependency.classifier = extra;
			}
		}
		return dependency;
	}
}
