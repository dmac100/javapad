package javapad.ui.dialog;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import org.junit.Test;

public class CommandListTest {
	@Test
	public void matchesAllTokensAndRanksNamesFirst() {
		CommandList list = new CommandList();
		list.add("File > Save", () -> {});
		list.add("Run > Build and Run", () -> {});
		list.add("Open: src/app/Builder.java", () -> {});
		list.add("Open: docs/build/notes.txt", () -> {});
		assertEquals(Arrays.asList("Run > Build and Run", "Open: src/app/Builder.java", "Open: docs/build/notes.txt"), list.find("build", 10));
		assertEquals(Arrays.asList("Open: src/app/Builder.java"), list.find("src builder", 10));
		assertEquals(Arrays.asList("File > Save"), list.find("SAVE", 10));
		assertEquals(2, list.find("", 2).size());
	}

	@Test
	public void starIsAWildcard() {
		CommandList list = new CommandList();
		list.add("src/app/FooTest.java", () -> {});
		list.add("src/app/Foo.java", () -> {});
		list.add("docs/notes.txt", () -> {});
		assertEquals(Arrays.asList("src/app/FooTest.java"), list.find("foo*test", 10));
		assertEquals(Arrays.asList("docs/notes.txt"), list.find("*.txt", 10));
		assertEquals(Arrays.asList("src/app/FooTest.java", "src/app/Foo.java"), list.find("src/*/foo*", 10));
		assertEquals(Arrays.asList("docs/notes.txt"), list.find("n?tes", 10));
	}

	@Test
	public void highlightsKeepEachMatchTogether() {
		assertEquals("9-12,18-21", ranges(CommandList.highlights("gen get", "Source > Generate Getters and Setters...")));
		// overlapping occurrences of one word merge into a single group
		assertEquals("0-3", ranges(CommandList.highlights("aa", "aaa")));
		// words that overlap each other merge too
		assertEquals("0-7", ranges(CommandList.highlights("get getters", "Getters")));
		// every occurrence is shown, each as its own group
		assertEquals("1-3,9-11", ranges(CommandList.highlights("et", "Getters setting")));
		assertEquals("", ranges(CommandList.highlights("", "Getters")));
		assertEquals("", ranges(CommandList.highlights("zzz", "Getters")));
		// wildcards match as they do when filtering, but only the literal parts are bolded:
		// what the '*' or '?' swallowed is not part of the typed word
		assertEquals("0-1,6-7", ranges(CommandList.highlights("g*s", "Getters")));
		assertEquals("1-2,3-6", ranges(CommandList.highlights("n?tes", "xnotesx")));
		assertEquals("", ranges(CommandList.highlights("*", "Getters")));
		assertEquals("6-7", ranges(CommandList.highlights("*s", "Getters")));
		assertEquals("0-3", ranges(CommandList.highlights("get*", "Getters")));
	}

	static String ranges(java.util.List<int[]> ranges) {
		StringBuilder sb = new StringBuilder();
		for(int[] range : ranges) {
			if(sb.length() > 0) {
				sb.append(',');
			}
			sb.append(range[0]).append('-').append(range[1]);
		}
		return sb.toString();
	}

	@Test
	public void runsTheChosenCommand() {
		CommandList list = new CommandList();
		int[] count = {0};
		list.add("A > B", () -> count[0]++);
		list.run("A > B");
		list.run("missing");
		assertEquals(1, count[0]);
	}

	@Test
	public void filesShowTheirNameFirst() {
		CommandList list = new CommandList();
		list.add("Bar.java - src/foo", () -> {});
		list.add("Foo.java - src/bar", () -> {});
		assertEquals(Arrays.asList("Foo.java - src/bar", "Bar.java - src/foo"), list.find("foo", 10));
	}
}
