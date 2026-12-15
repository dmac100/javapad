package javapad.lang;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class Names {
	// How well a typed prefix matches a name: lower is better, -1 means no match.
	// A prefix is best, then the initials of the words ("NPE" matches
	// NullPointerException), then the letters in order anywhere in the name
	// ("sewor" and "wor" match setWord). Matching is one-way case-insensitive:
	// a typed lower-case letter also matches the upper-case letter, but a typed
	// upper-case letter only matches an upper-case one.
	public static int score(String prefix, String name) {
		if(prefix.isEmpty()) {
			return 0;
		}
		if(startsWith(prefix, name)) {
			return 0;
		}
		if(prefix.length() < 2) {
			return -1;
		}
		if(startsWith(prefix, humps(name))) {
			return 1;
		}
		return containsInOrder(prefix, name) ? 2 : -1;
	}

	public static boolean matches(String prefix, String name) {
		return score(prefix, name) >= 0;
	}

	// The parts of the name a typed prefix matched, as {start, end} ranges to emphasize: the prefix itself
	// for a prefix match, the word initials for an initials match (neighbours merged into one range, as
	// in "URL"), or the tightest group of matching letters found in order. Empty when nothing matches.
	public static List<int[]> matchRanges(String prefix, String name) {
		List<int[]> ranges = new ArrayList<int[]>();
		if(prefix.isEmpty() || name.isEmpty()) {
			return ranges;
		}
		if(startsWith(prefix, name)) {
			ranges.add(new int[] {0, Math.min(prefix.length(), name.length())});
			return ranges;
		}
		if(prefix.length() >= 2) {
			List<Integer> at = new ArrayList<Integer>();
			StringBuilder initials = new StringBuilder();
			for(int i = 0; i < name.length(); i++) {
				char c = name.charAt(i);
				if(i == 0 || Character.isUpperCase(c) || name.charAt(i - 1) == '_') {
					at.add(i);
					initials.append(c);
				}
			}
			if(startsWith(prefix, initials.toString())) {
				for(int i = 0; i < prefix.length(); i++) {
					addRange(ranges, at.get(i), at.get(i) + 1);
				}
				return ranges;
			}
		}
		int[] best = bestSubsequence(prefix, name);
		if(best != null) {
			for(int pos : best) {
				addRange(ranges, pos, pos + 1);
			}
		}
		return ranges;
	}

	static void addRange(List<int[]> ranges, int start, int end) {
		if(!ranges.isEmpty() && start <= ranges.get(ranges.size() - 1)[1]) {
			int[] last = ranges.get(ranges.size() - 1);
			last[1] = Math.max(last[1], end);
			return;
		}
		ranges.add(new int[] {start, end});
	}

	// The tightest set of positions matching the prefix in order: smallest span first, then the most
	// neighbouring pairs, so a match that can be read as one group is shown as one group.
	static int[] bestSubsequence(String prefix, String name) {
		int[] best = null;
		int bestSpan = Integer.MAX_VALUE;
		int bestNeighbours = -1;
		for(int start = 0; start < name.length(); start++) {
			if(!sameLetter(prefix.charAt(0), name.charAt(start))) {
				continue;
			}
			int[] positions = new int[prefix.length()];
			int at = start;
			int neighbours = 0;
			boolean complete = true;
			for(int i = 0; i < prefix.length(); i++) {
				int found = -1;
				for(int j = at; j < name.length(); j++) {
					if(sameLetter(prefix.charAt(i), name.charAt(j))) {
						found = j;
						break;
					}
				}
				if(found < 0) {
					complete = false;
					break;
				}
				positions[i] = found;
				if(i > 0 && found == positions[i - 1] + 1) {
					neighbours++;
				}
				at = found + 1;
			}
			if(!complete) {
				continue;
			}
			int span = positions[positions.length - 1] - positions[0];
			if(span < bestSpan || span == bestSpan && neighbours > bestNeighbours) {
				best = positions;
				bestSpan = span;
				bestNeighbours = neighbours;
			}
		}
		return best;
	}

	// The order the proposal list uses: kinds first, then the best matches, then by name.
	public static Comparator<Proposal> order(String prefix) {
		return Comparator.comparingInt((Proposal p) -> p.rank)
			.thenComparingInt(p -> score(prefix, p.name))
			.thenComparing(p -> p.name.toLowerCase())
			.thenComparing(p -> p.label);
	}

	private static String humps(String name) {
		StringBuilder humps = new StringBuilder();
		for(int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if(i == 0 || Character.isUpperCase(c) || name.charAt(i - 1) == '_') {
				humps.append(c);
			}
		}
		return humps.toString();
	}

	// Greedy is complete for a subsequence: matching the earliest possible
	// candidate letter leaves the largest remainder for the typed letters that
	// follow. A DP table would need O(prefix * name) work instead of this single
	// O(name) pass, so there is nothing to gain here. Package-private so the
	// exhaustive test can compare it with a DP oracle.
	static boolean containsInOrder(String prefix, String name) {
		int at = 0;
		for(int i = 0; i < name.length() && at < prefix.length(); i++) {
			if(sameLetter(prefix.charAt(at), name.charAt(i))) {
				at++;
			}
		}
		return at == prefix.length();
	}

	private static boolean startsWith(String prefix, String name) {
		if(name.length() < prefix.length()) {
			return false;
		}
		for(int i = 0; i < prefix.length(); i++) {
			if(!sameLetter(prefix.charAt(i), name.charAt(i))) {
				return false;
			}
		}
		return true;
	}

	// only from lower to upper: "w" finds W, but "W" does not find w
	static boolean sameLetter(char typed, char candidate) {
		if(typed == candidate) {
			return true;
		}
		return Character.isLowerCase(typed) && Character.toUpperCase(typed) == candidate;
	}

	public static String simple(String qualified) {
		int dot = qualified.lastIndexOf('.');
		return dot < 0 ? qualified : qualified.substring(dot + 1);
	}

	// List<java.lang.String> becomes List<String>
	public static String shorten(String type) {
		return type.replaceAll("\\b[a-z_][\\w]*(\\.[a-z_][\\w]*)*\\.(?=[A-Z_])", "");
	}
}
