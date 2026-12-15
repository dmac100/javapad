package javapad.ui.pane;

import static org.junit.Assert.assertEquals;

import javapad.model.EclipseProject;
import javapad.ui.Icons;
import java.io.File;
import java.nio.file.Files;
import org.junit.Test;

public class ProjectTreeIconTest {
	@Test
	public void kindsOfItems() throws Exception {
		File root = Files.createTempDirectory("pt").toFile();
		File src = new File(root, "src");
		File pkg = new File(src, "com/example");
		pkg.mkdirs();
		File plain = new File(root, "docs");
		plain.mkdir();
		File java = new File(pkg, "Main.java");
		java.createNewFile();
		File other = new File(root, "README.md");
		other.createNewFile();
		EclipseProject project = new EclipseProject(root);
		project.sourceFolders.add(src);
		assertEquals(Icons.Icon.PROJECT, ProjectTree.kindFor(project, root));
		assertEquals(Icons.Icon.SOURCE_FOLDER, ProjectTree.kindFor(project, src));
		assertEquals(Icons.Icon.PACKAGE, ProjectTree.kindFor(project, pkg));
		assertEquals(Icons.Icon.FOLDER, ProjectTree.kindFor(project, plain));
		assertEquals(Icons.Icon.JAVA_FILE, ProjectTree.kindFor(project, java));
		assertEquals(Icons.Icon.FILE, ProjectTree.kindFor(project, other));
	}

	@Test
	public void withoutAProjectFoldersAndFilesKeepTheirPlainIcons() throws Exception {
		File dir = Files.createTempDirectory("pt").toFile();
		File java = new File(dir, "Main.java");
		java.createNewFile();
		assertEquals(Icons.Icon.FOLDER, ProjectTree.kindFor(null, dir));
		assertEquals(Icons.Icon.JAVA_FILE, ProjectTree.kindFor(null, java));
		assertEquals(Icons.Icon.FILE, ProjectTree.kindFor(null, new File(dir, "notes.txt")));
	}
}
