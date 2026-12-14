package javapad.lang;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import javapad.feature.git.engine.LineDiff;
import org.junit.Test;

// Formatting and organizing imports on files with unusual line breaks and blanks.
public class WhitespaceTest {
	static final String SOURCE = "package p;\n\nimport java.util.List;\nimport java.io.File;\n\nclass A\n{\n    List<File> f;\n}\n";

	@Test
	public void organizingKeepsTheCodeOfAFileWithAnyLineBreak() {
		for(String nl : new String[] {"\n", "\r\n", "\r"}) {
			String text = SOURCE.replace("\n", nl);
			String expected = "package p;\n\nimport java.io.File;\nimport java.util.List;\n\nclass A\n{\n    List<File> f;\n}\n".replace("\n", nl);
			assertEquals(expected, ImportEditor.rewrite(text, ImportEditor.imports(text, false), ImportEditor.imports(text, true)));
		}
	}

	@Test
	public void addedImportsUseTheLineBreakOfTheFile() {
		assertEquals("package p;\r\n\r\nimport java.util.Map;\r\n\r\nclass A {}\r\n",
			ImportEditor.apply("package p;\r\n\r\nclass A {}\r\n", ImportEditor.addImport("package p;\r\n\r\nclass A {}\r\n", "java.util.Map", "java.util")));
		assertEquals("// a\rpackage q;\r\rclass A {}", PackageFixer.fix("// a\rclass A {}", "q"));
	}

	@Test
	public void statementsSharingALineAreNotLost() {
		String text = "package p; import b.B; import a.A; class C {}\n";
		assertEquals(Arrays.asList("b.B", "a.A"), ImportEditor.imports(text, false));
		assertEquals("p", ImportEditor.packageOf(text));
		String out = ImportEditor.rewrite(text, ImportEditor.imports(text, false), Collections.<String>emptyList());
		assertEquals(true, out.contains("class C {}"));
	}

	@Test
	public void importsInCommentsAndTextBlocksAreNotImports() {
		String text = "import a.A;\n\nclass C {\n\t/*\n\timport x.X;\n\t*/\n\tString s = \"\"\"\n\timport y.Y;\n\t\"\"\";\n}\n";
		assertEquals(Arrays.asList("a.A"), ImportEditor.imports(text, false));
		assertEquals(text, ImportEditor.rewrite(text, Arrays.asList("a.A"), Collections.<String>emptyList()));
	}

	@Test
	public void formattingKeepsEachLineBreak() {
		assertEquals("class A {\r\tint x;\r}\r", JavaFormatter.format("class A\r{\rint x;\r}\r"));
		assertEquals("class A {\r\n\tint x;\n\tint y;\r}", JavaFormatter.format("class A {\r\n  int x;\n\f int y;\r}"));
	}

	@Test
	public void indentAndDiffSeeLoneCarriageReturnsAsLineBreaks() {
		assertEquals("a\r\tb\r\n\tc", IndentConverter.toTabs("a\r    b\r\n    c", 0, 9));
		assertEquals(Arrays.asList("a", "b", "c"), LineDiff.lines("a\rb\r\nc\r"));
	}

	@Test
	public void randomWhitespaceNeverThrows() {
		String[] pieces = {" ", "\t", "\r", "\n", "\r\n", "\f", "\u000b", "\u00a0", "\u2028", "{", "}", "/*", "*/", "//", "\"", "\"\"\"", "import x.Y;", "else"};
		Random random = new Random(3);
		for(int n = 0; n < 3000; n++) {
			StringBuilder sb = new StringBuilder(SOURCE);
			for(int k = random.nextInt(8); k >= 0; k--) {
				sb.insert(random.nextInt(sb.length() + 1), pieces[random.nextInt(pieces.length)]);
			}
			String text = sb.toString();
			JavaFormatter.format(text);
			JavaFormatter.format(text, random.nextInt(12), random.nextInt(20));
			ImportEditor.rewrite(text, ImportEditor.imports(text, false), ImportEditor.imports(text, true));
			ImportEditor.addImport(text, "q.R", "q");
		}
	}
}
