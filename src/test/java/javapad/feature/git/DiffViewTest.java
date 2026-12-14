package javapad.feature.git;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DiffViewTest {
	@Test
	public void hunkHeaderGivesTheFirstOldAndNewLine() {
		assertArrayEquals(new int[] {12, 14}, DiffView.hunkStart("@@ -12,5 +14,6 @@ void f() {"));
		assertArrayEquals(new int[] {1, 1}, DiffView.hunkStart("@@ -1 +1 @@"));
		assertNull(DiffView.hunkStart("not a header"));
	}
}
