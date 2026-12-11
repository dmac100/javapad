package javapad.lang;

import java.util.Comparator;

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
