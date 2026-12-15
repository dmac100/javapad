package javapad.lang;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class NamesTest {
	@Test
	public void lowerCasePrefixMatchesUpperLetters() {
		assertTrue(Names.matches("setword", "setWord"));
		assertFalse(Names.matches("SETWORD", "setWord"));
		assertEquals(0, Names.score("setword", "setWord"));
	}

	@Test
	public void lowerCaseLettersFindUpperLettersInOrder() {
		assertTrue(Names.matches("sewor", "setWord"));
		assertTrue(Names.matches("wor", "setWord"));
		assertTrue(Names.matches("swd", "setWord"));
		assertFalse(Names.matches("SEWOR", "setWord"));
		assertEquals(2, Names.score("sewor", "setWord"));
	}

	@Test
	public void partialMatchesKeepTheLetterOrder() {
		assertFalse(Names.matches("wors", "setWord"));
		assertFalse(Names.matches("sewra", "setWord"));
		assertFalse(Names.matches("xyz", "setWord"));
	}

	@Test
	public void initialsMatch() {
		assertTrue(Names.matches("NPE", "NullPointerException"));
		assertTrue(Names.matches("npe", "NullPointerException"));
		assertEquals(1, Names.score("NPE", "NullPointerException"));
	}

	@Test
	public void upperCaseDoesNotMatchLowerLetters() {
		assertFalse(Names.matches("Npe", "nullPointerException"));
		assertFalse(Names.matches("SEWOR", "setWord"));
	}

	@Test
	public void singleLettersOnlyMatchTheStart() {
		assertTrue(Names.matches("s", "setWord"));
		assertFalse(Names.matches("w", "setWord"));
	}

	@Test
	public void matchRangesKeepMatchesTogether() {
		assertEquals("0-3", ranges(Names.matchRanges("get", "getWindow")));
		assertEquals("0-1,3-4", ranges(Names.matchRanges("gw", "getWindow")));
		assertEquals("0-1,4-5,11-12", ranges(Names.matchRanges("npe", "NullPointerException")));
		assertEquals("0-3", ranges(Names.matchRanges("url", "URLReader")));
		// a contiguous occurrence is preferred over a scattered one
		assertEquals("3-6", ranges(Names.matchRanges("win", "getWindow")));
		assertEquals("1-3", ranges(Names.matchRanges("ab", "aab")));
		assertEquals("0-2,3-6", ranges(Names.matchRanges("sewor", "setWord")));
		// one group only, the first tightest: not every occurrence scattered through the name
		assertEquals("1-2", ranges(Names.matchRanges("a", "banana")));
		assertEquals("", ranges(Names.matchRanges("xyz", "getWindow")));
		assertEquals("", ranges(Names.matchRanges("", "getWindow")));
		// every range the matcher reports really matches, and every match reports ranges
		for(String prefix : new String[] {"s", "se", "set", "swd", "word", "getwindow"}) {
			assertEquals(prefix, Names.matches(prefix, "setWord"), !Names.matchRanges(prefix, "setWord").isEmpty());
		}
	}

	static String ranges(List<int[]> ranges) {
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
	public void exactPrefixesComeBeforePartialMatches() {
		List<Proposal> list = new ArrayList<Proposal>();
		list.add(new Proposal(Proposal.METHOD, "aab", "aab", "", "aab", null, false, 10));
		list.add(new Proposal(Proposal.METHOD, "abX", "abX", "", "abX", null, false, 10));
		list.sort(Names.order("ab"));
		assertEquals("abX", list.get(0).name);
	}

	@Test
	public void greedyInOrderCheckAgreesWithDynamicProgramming() {
		char[] alphabet = {'a', 'A', 'b', 'B'};
		for(int prefixLength = 0; prefixLength <= 3; prefixLength++) {
			for(String prefix : words(alphabet, prefixLength)) {
				for(int nameLength = 0; nameLength <= 4; nameLength++) {
					for(String name : words(alphabet, nameLength)) {
						assertEquals(prefix + " in " + name, dpInOrder(prefix, name), Names.containsInOrder(prefix, name));
					}
				}
			}
		}
	}

	// The reference implementation the production check is compared with.
	private static boolean dpInOrder(String prefix, String name) {
		boolean[] reachable = new boolean[prefix.length() + 1];
		reachable[0] = true;
		for(int i = 0; i < name.length(); i++) {
			char candidate = name.charAt(i);
			for(int j = prefix.length() - 1; j >= 0; j--) {
				if(reachable[j] && Names.sameLetter(prefix.charAt(j), candidate)) {
					reachable[j + 1] = true;
				}
			}
		}
		return reachable[prefix.length()];
	}

	private static List<String> words(char[] alphabet, int length) {
		List<String> out = new ArrayList<String>();
		out.add("");
		for(int i = 0; i < length; i++) {
			List<String> next = new ArrayList<String>();
			for(String word : out) {
				for(char c : alphabet) {
					next.add(word + c);
				}
			}
			out = next;
		}
		return out;
	}
}
