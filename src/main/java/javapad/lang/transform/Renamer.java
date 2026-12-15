package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.JavaAnalyzer;
import javapad.lang.Occurrences;
import javapad.lang.SourceChange;
import java.util.ArrayList;
import java.util.List;
import javax.lang.model.SourceVersion;

// Rename the identifier at a position, and every other use of the same local, field, method or class in the file.
public class Renamer {
	// The identifier at the position, or the one the selection covers. Null when there is none.
	public static int[] identifierAt(String text, int start, int end) {
		while(start < end && Character.isWhitespace(text.charAt(start))) {
			start++;
		}
		while(end > start && Character.isWhitespace(text.charAt(end - 1))) {
			end--;
		}
		if(end > start && isWord(text, start, end)) {
			return new int[] {start, end};
		}
		return wordAt(text, start);
	}

	// The whole word around the offset, if it is an identifier.
	public static int[] wordAt(String text, int offset) {
		int at = Math.max(0, Math.min(offset, text.length()));
		if(at < text.length() && Character.isJavaIdentifierPart(text.charAt(at))) {
			// on the identifier; keep at
		} else if(at > 0 && Character.isJavaIdentifierPart(text.charAt(at - 1))) {
			at--;
		} else {
			return null;
		}
		int start = at;
		int end = at + 1;
		while(start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
			start--;
		}
		while(end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) {
			end++;
		}
		return isWord(text, start, end) ? new int[] {start, end} : null;
	}

	static boolean isWord(String text, int start, int end) {
		if(start < 0 || end > text.length() || end <= start || !Character.isJavaIdentifierStart(text.charAt(start))) {
			return false;
		}
		for(int i = start; i < end; i++) {
			if(!Character.isJavaIdentifierPart(text.charAt(i))) {
				return false;
			}
		}
		String word = text.substring(start, end);
		return !SourceVersion.isKeyword(word);
	}

	// The identifier and its other uses, in source order. error says why there are none.
	public static class Ranges {
		public final List<int[]> ranges;
		public final String error;

		Ranges(List<int[]> ranges, String error) {
			this.ranges = ranges;
			this.error = error;
		}
	}

	public static Ranges ranges(JavaAnalyzer.Result r, int start, int end) {
		if(r == null) {
			return new Ranges(null, "The file could not be analyzed.");
		}
		if(start < 0 || end > r.text.length() || end <= start || !isWord(r.text, start, end)) {
			return new Ranges(null, "Put the cursor on an identifier first.");
		}
		boolean[] code = CodeMask.flags(r.text);
		if(start >= code.length || !code[start]) {
			return new Ranges(null, "Put the cursor on an identifier in code, not in a string or comment.");
		}
		String oldName = r.text.substring(start, end);
		List<int[]> found = Occurrences.semantic(r, oldName, start, end - start);
		if(found == null) {
			found = Occurrences.textual(r.text, oldName);
		}
		List<int[]> ranges = new ArrayList<int[]>();
		boolean includesSelection = false;
		for(int[] range : found) {
			ranges.add(range);
			includesSelection |= range[0] == start && range[1] == end;
		}
		if(!includesSelection) {
			ranges.add(new int[] {start, end});
		}
		ranges.sort((a, b) -> Integer.compare(a[0], b[0]));
		return new Ranges(ranges, null);
	}

	public static SourceChange rename(JavaAnalyzer.Result r, int start, int end, String newName) {
		Ranges found = ranges(r, start, end);
		if(found.error != null) {
			return SourceChange.refused(found.error);
		}
		String oldName = r.text.substring(start, end);
		if(!SourceVersion.isIdentifier(newName) || SourceVersion.isKeyword(newName)) {
			return SourceChange.refused("'" + newName + "' is not a valid Java identifier.");
		}
		if(oldName.equals(newName)) {
			return SourceChange.refused("The identifier already has that name.");
		}
		List<int[]> ranges = found.ranges;
		StringBuilder text = new StringBuilder(r.text);
		for(int i = ranges.size() - 1; i >= 0; i--) {
			int[] range = ranges.get(i);
			text.replace(range[0], range[1], newName);
		}
		return SourceChange.of(text.toString(), ranges.get(0)[0], newName.length());
	}
}
