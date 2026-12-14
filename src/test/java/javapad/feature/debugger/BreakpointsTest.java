package javapad.feature.debugger;

import java.io.File;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BreakpointsTest {
	private final File a = new File("/tmp/project/src/A.java");
	private final File b = new File("/tmp/project/src/B.java");

	@Test
	public void togglesEachLine() {
		Breakpoints points = new Breakpoints();
		assertTrue(points.toggle(a, 10));
		assertTrue(points.contains(a, 10));
		assertFalse(points.contains(a, 11));
		assertFalse(points.toggle(a, 10));
		assertFalse(points.contains(a, 10));
	}

	@Test
	public void keepsLinesSortedPerFile() {
		Breakpoints points = new Breakpoints();
		points.toggle(a, 30);
		points.toggle(a, 10);
		points.toggle(b, 5);
		assertEquals(Arrays.asList(10, 30), points.linesOf(a));
		assertEquals(Arrays.asList(5), points.linesOf(b));
		assertEquals(3, points.count());
		assertEquals(2, points.files().size());
	}

	@Test
	public void emptyFileIsForgotten() {
		Breakpoints points = new Breakpoints();
		points.toggle(a, 7);
		points.toggle(a, 7);
		assertTrue(points.files().isEmpty());
		points.toggle(a, 1);
		points.clear();
		assertTrue(points.files().isEmpty());
		assertEquals(0, points.count());
	}

	@Test
	public void sameFileByAnotherPath() {
		Breakpoints points = new Breakpoints();
		points.toggle(new File("/tmp/project/src/./A.java"), 3);
		assertTrue(points.contains(a, 3));
	}

	@Test
	public void followsLinesAddedAndRemoved() {
		Breakpoints points = new Breakpoints();
		points.toggle(a, 5);
		points.toggle(a, 10);
		points.toggle(a, 20);
		// two lines added before line 10
		points.shift(a, 8, 0, 2, false);
		assertEquals(Arrays.asList(5, 12, 22), points.linesOf(a));
		// three lines removed starting at line 2: everything below moves up
		points.shift(a, 2, 3, 0, false);
		assertEquals(Arrays.asList(2, 9, 19), points.linesOf(a));
		// the breakpoint's own line is replaced: it stays at the first line of the change
		points.shift(a, 9, 2, 4, false);
		assertEquals(Arrays.asList(2, 9, 21), points.linesOf(a));
		// a line break typed at the very start of the line: the code, and its breakpoint, move down
		points.shift(a, 9, 0, 1, true);
		assertEquals(Arrays.asList(2, 10, 22), points.linesOf(a));
		// another file is not touched
		points.toggle(b, 10);
		points.shift(a, 1, 0, 5, true);
		assertEquals(Arrays.asList(10), points.linesOf(b));
	}
}
