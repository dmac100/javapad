package javapad.lang.transform;

import java.util.ArrayList;
import java.util.List;

// A set of non-overlapping text replacements, applied back to front so earlier offsets stay valid.
public class Edits {
	public static class Edit {
		public int start;
		public int end;
		public String replacement;

		public Edit(int start, int end, String replacement) {
			this.start = start;
			this.end = end;
			this.replacement = replacement;
		}
	}

	public static String apply(String text, List<Edit> edits) {
		List<Edit> sorted = new ArrayList<Edit>(edits);
		sorted.sort((a, b) -> Integer.compare(b.start, a.start));
		StringBuilder sb = new StringBuilder(text);
		for(Edit edit : sorted) {
			sb.replace(edit.start, edit.end, edit.replacement);
		}
		return sb.toString();
	}

	// Where an offset in the old text lands in the new one (an edit starting at it counts as before it).
	public static int map(List<Edit> edits, int offset) {
		int delta = 0;
		for(Edit edit : edits) {
			if(edit.end <= offset) {
				delta += edit.replacement.length() - (edit.end - edit.start);
			}
		}
		return offset + delta;
	}
}
