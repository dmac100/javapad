package javapad.lang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javapad.model.EclipseProject;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import org.junit.Before;
import org.junit.Test;

// Code added after a refresh (what JavaAnalyzer.invalidate and the index and model rebuild do) is analyzed like the
// rest: occurrence highlighting and navigation resolve it, both in the open buffer and in files added meanwhile.
public class RefreshTest {
	private File dir;
	private File main;
	private File helper;
	private EclipseProject project;
	private JavaAnalyzer analyzer;

	@Before
	public void setUp() throws Exception {
		dir = Files.createTempDirectory("refresh").toFile();
		File src = new File(dir, "src/p");
		src.mkdirs();
		main = new File(src, "Main.java");
		helper = new File(src, "Helper.java");
		write(main, "package p;\npublic class Main {\n\tvoid f() {\n\t\tint first = 1;\n\t\tSystem.out.println(first);\n\t}\n}\n");
		project = EclipseProject.open(dir);
		analyzer = new JavaAnalyzer(project);
	}

	static void write(File f, String text) throws Exception {
		f.getParentFile().mkdirs();
		Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
	}

	static List<Integer> starts(List<int[]> ranges) {
		List<Integer> list = new ArrayList<Integer>();
		for(int[] r : ranges) {
			list.add(r[0]);
		}
		return list;
	}

	@Test
	public void occurrencesAndNavigationSeeCodeAddedAfterRefresh() throws Exception {
		String before = new String(Files.readAllBytes(main.toPath()), StandardCharsets.UTF_8);
		assertNotNull(Navigator.elementAt(analyzer.analyze(main, before), before.indexOf("first")));

		String text = "package p;\npublic class Main {\n\tvoid f() {\n\t\tint first = 1;\n\t\tSystem.out.println(first);\n"
			+ "\t\tint added = 2;\n\t\tSystem.out.println(added);\n\t\tString s = \"added\";\n\t\tadded++;\n"
			+ "\t\tHelper helper = new Helper();\n\t\thelper.value = added;\n\t\thelper.value();\n\t}\n}\n";
		write(main, text);
		write(helper, "package p;\nclass Helper {\n\tint value;\n\tint value() {\n\t\treturn value;\n\t}\n}\n");

		// the refresh: cached javac file listings go, and the index and model are rebuilt
		analyzer.invalidate();

		JavaAnalyzer.Result r = analyzer.analyze(main, text);
		assertNotNull(r);
		int added = text.indexOf("added");
		List<Integer> found = starts(Occurrences.find(analyzer, main, text, added, "added".length()));
		assertEquals(found.toString(), 4, found.size());
		assertTrue(found.contains(added));
		assertTrue(found.contains(text.indexOf("added)")));
		assertTrue(found.contains(text.indexOf("added++")));
		assertTrue(found.contains(text.indexOf("= added") + 2));

		Element local = Navigator.elementAt(r, added);
		assertEquals(ElementKind.LOCAL_VARIABLE, local.getKind());
		assertEquals("added", local.getSimpleName().toString());

		int fieldUse = text.indexOf("value = added");
		assertEquals(ElementKind.FIELD, Navigator.elementAt(r, fieldUse).getKind());

		int methodUse = text.indexOf("value()");
		Element method = Navigator.elementAt(r, methodUse);
		assertEquals(ElementKind.METHOD, method.getKind());
		assertEquals("value", method.getSimpleName().toString());
		assertEquals("Helper", method.getEnclosingElement().getSimpleName().toString());

		// the old code still resolves
		List<Integer> first = starts(Occurrences.find(analyzer, main, text, text.indexOf("first"), "first".length()));
		assertEquals(2, first.size());

		// the rebuilt model knows the new file, so Open Implementation can find it
		CodeModel model = CodeModel.build(project);
		assertNotNull(model.type("p.Helper"));
		CodeModel.MethodInfo info = model.method("p.Helper#value()");
		assertNotNull(info);
		assertEquals(helper.getCanonicalFile(), info.place.file.getCanonicalFile());
	}

	@Test
	public void theIndexRebuiltAfterRefreshHasNewTypes() throws Exception {
		assertNull(TypeIndex.build(project.sourceFolders, project.libraries).find("p.Helper"));
		write(helper, "package p;\npublic class Helper {}\n");
		TypeIndex index = TypeIndex.build(project.sourceFolders, project.libraries);
		assertNotNull(index.find("p.Helper"));
		assertEquals(TypeIndex.PROJECT, index.find("p.Helper").origin);
	}
}
