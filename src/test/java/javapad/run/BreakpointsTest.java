package javapad.run;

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
}
