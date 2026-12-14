package javapad.feature.git.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class BlameTest {
	private static final String A = "1111111111111111111111111111111111111111";
	private static final String B = "2222222222222222222222222222222222222222";
	private static final String NONE = "0000000000000000000000000000000000000000";

	static String details(String author, long time, String summary) {
		return "author " + author + "\nauthor-mail <" + author + "@example.com>\nauthor-time " + time + "\nauthor-tz +0100\nsummary " + summary + "\nfilename a.txt\n";
	}

	// lines: A, A, B, not committed, A
	static Blame sample() {
		return Blame.parse(A + " 1 1 2\n" + details("ann", 1000, "first") + "\tone\n" + A + " 2 2\n\ttwo\n" + B + " 3 3 1\n" + details("bob", 2000, "second") + "\t\tindented\n"
			+ NONE + " 4 4 1\n" + details("External file (--contents)", 3000, "x") + "\t\n" + A + " 3 5 1\n\tauthor not a header\n");
	}

	@Test
	public void parsesLinesAndCommitDetails() {
		Blame b = sample();
		assertEquals(5, b.size());
		assertEquals(A, b.line(0).hash);
		assertSame(b.line(0), b.line(4));
		assertEquals("bob", b.line(2).author);
		assertEquals("bob@example.com", b.line(2).email);
		assertEquals("second", b.line(2).summary);
		assertEquals("a.txt", b.line(2).path);
		assertEquals("1970-01-01 01:33", b.line(2).date());
		assertNull(b.line(3));
		assertNull(b.line(-1));
		assertNull(b.line(5));
	}

	@Test
	public void blocksAreRunsOfOneCommit() {
		Blame b = sample();
		assertFalse(b.continues(0));
		assertTrue(b.continues(1));
		assertFalse(b.continues(2));
		assertFalse(b.continues(3));
		assertFalse(b.continues(4));
	}

	@Test
	public void newerCommitsAreDarker() {
		Blame b = sample();
		for(boolean dark : new boolean[] {false, true}) {
			int[][] shades = dark ? Blame.DARK_SHADES : Blame.LIGHT_SHADES;
			assertArrayEquals(shades[0], b.shade(b.line(0), dark));
			assertArrayEquals(shades[shades.length - 1], b.shade(b.line(2), dark));
			int previous = Integer.MAX_VALUE;
			for(int i = 0; i <= 10; i++) {
				int[] c = Blame.shade(i / 10.0, dark);
				int sum = c[0] + c[1] + c[2];
				assertTrue(sum < previous);
				previous = sum;
			}
		}
	}

	@Test
	public void editsShiftTheLines() {
		Blame b = sample();
		assertSame(b, b.edited(1, 0, 0));
		// Enter in line 2
		Blame added = b.edited(1, 0, 2);
		assertEquals(7, added.size());
		assertEquals(A, added.line(1).hash);
		assertNull(added.line(2));
		assertNull(added.line(3));
		assertEquals(B, added.line(4).hash);
		// joining lines 1 to 3 into one
		Blame removed = b.edited(0, 2, 0);
		assertEquals(3, removed.size());
		assertEquals(A, removed.line(0).hash);
		assertNull(removed.line(1));
		assertEquals(A, removed.line(2).hash);
		assertTrue(b.sameAs(sample()));
		assertFalse(b.sameAs(removed));
		assertFalse(b.sameAs(null));
	}
}
