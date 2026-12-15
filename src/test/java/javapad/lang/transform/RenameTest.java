package javapad.lang.transform;


import javapad.lang.JavaAnalyzer;
import javapad.lang.SourceChange;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.nio.file.Files;
import javapad.model.EclipseProject;
import org.junit.BeforeClass;
import org.junit.Test;

// Renaming the identifier at a position and its other uses in the file.
public class RenameTest {
	static JavaAnalyzer analyzer;
	static File file;

	static final String SRC = "package p;\n"
		+ "public class Main {\n"
		+ "\tint count;\n"
		+ "\tvoid a() {\n"
		+ "\t\tint count = 1;\n"
		+ "\t\tcount++;\n"
		+ "\t\tthis.count = count + 2;\n"
		+ "\t\tSystem.out.println(\"count \" + count); // count\n"
		+ "\t}\n"
		+ "}\n";

	@BeforeClass
	public static void setUp() throws Exception {
		File dir = Files.createTempDirectory("rename").toFile();
		file = new File(dir, "src/p/Main.java");
		file.getParentFile().mkdirs();
		Files.write(file.toPath(), SRC.getBytes());
		analyzer = new JavaAnalyzer(EclipseProject.open(dir));
	}

	static SourceChange rename(String text, String marker, String newName) {
		int at = text.indexOf(marker);
		int[] range = Renamer.wordAt(text, at);
		return Renamer.rename(analyzer.analyze(file, text), range[0], range[1], newName);
	}

	@Test
	public void aLocalVariableIsRenamedWithoutTouchingTheFieldOrText() {
		SourceChange c = rename(SRC, "count = 1", "total");
		assertNull(c.error);
		assertEquals(SRC.replace("int count = 1", "int total = 1")
			.replace("count++;", "total++;")
			.replace("= count + 2", "= total + 2")
			.replace("\"count \" + count", "\"count \" + total"), c.text);
		assertEquals("total", c.text.substring(c.selectStart, c.selectStart + c.selectLength));
	}

	@Test
	public void aMethodIsRenamedEverywhereItIsCalled() {
		int at = SRC.indexOf("void a()") + 5;
		SourceChange c = Renamer.rename(analyzer.analyze(file, SRC), at, at + 1, "run");
		assertNull(c.error);
		assertEquals(SRC.replace("void a()", "void run()").replace("a();", "run();").replace("this.a()", "this.run()"), c.text);
	}

	@Test
	public void theIdentifierUnderTheCaretIsFound() {
		int at = SRC.indexOf("count++") + 2;
		int[] range = Renamer.identifierAt(SRC, at, at);
		assertNotNull(range);
		assertEquals("count", SRC.substring(range[0], range[1]));
		int inString = SRC.indexOf("\"count \"") + 1;
		assertNotNull(Renamer.rename(analyzer.analyze(file, SRC), inString, inString + 5, "total").error);
	}

	@Test
	public void theUsesAreFoundBeforeRenaming() {
		int at = SRC.indexOf("count = 1");
		Renamer.Ranges found = Renamer.ranges(analyzer.analyze(file, SRC), at, at + 5);
		assertNull(found.error);
		assertEquals(4, found.ranges.size());
		assertEquals(at, found.ranges.get(0)[0]);
		assertNotNull(Renamer.ranges(analyzer.analyze(file, SRC), SRC.indexOf("\"count \""), SRC.indexOf("\"count \"") + 5).error);
	}

	@Test
	public void invalidNamesAreRefused() {
		int at = SRC.indexOf("count = 1");
		assertNotNull(Renamer.rename(analyzer.analyze(file, SRC), at, at + 5, "class").error);
		assertNotNull(Renamer.rename(analyzer.analyze(file, SRC), at, at + 5, "not a name").error);
		assertNotNull(Renamer.rename(analyzer.analyze(file, SRC), at, at + 5, "count").error);
	}
}
