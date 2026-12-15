package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.JavaAnalyzer;
import javapad.lang.Navigator;
import javapad.lang.Occurrences;
import javapad.lang.SourceChange;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeKind;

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

	// The identifier's ranges in every file given, when it resolves semantically: key is its identity
	// across files (null when it does not resolve, so only the cursor file's textual ranges are known).
	public static class AllRanges {
		public String error;
		public String key;
		public String oldName;
		public File cursor;
		public boolean semantic;
		public final Map<File, List<int[]>> byFile = new LinkedHashMap<File, List<int[]>>();

		public boolean elsewhere() {
			for(File f : byFile.keySet()) {
				if(!f.equals(cursor)) {
					return true;
				}
			}
			return false;
		}
	}

	public static AllRanges rangesAll(JavaAnalyzer analyzer, Map<File, String> contents, File cursor, int start, int end) {
		AllRanges all = new AllRanges();
		all.cursor = cursor;
		String cursorText = contents.get(cursor);
		if(cursorText == null || analyzer == null) {
			all.error = "The file could not be analyzed.";
			return all;
		}
		JavaAnalyzer.Result cr = analyzer.analyze(cursor, cursorText);
		Ranges cur = ranges(cr, start, end);
		if(cur.error != null) {
			all.error = cur.error;
			return all;
		}
		all.oldName = cursorText.substring(start, end);
		all.byFile.put(cursor, cur.ranges);
		Element target = Navigator.elementAt(cr, start);
		if(target == null && end - start > 1) {
			target = Navigator.elementAt(cr, start + 1);
		}
		if(target == null) {
			return all;
		}
		Element wanted = target.getKind() == ElementKind.CONSTRUCTOR ? target.getEnclosingElement() : target;
		if(wanted == null || wanted.getKind() == ElementKind.OTHER || wanted.getKind() == ElementKind.PACKAGE
			|| wanted instanceof TypeElement && ((TypeElement)wanted).asType().getKind() == TypeKind.ERROR
			|| !wanted.getSimpleName().contentEquals(all.oldName)) {
			return all;
		}
		all.key = Occurrences.keyOf(target);
		all.semantic = true;
		for(Map.Entry<File, String> entry : contents.entrySet()) {
			if(entry.getKey().equals(cursor)) {
				continue;
			}
			JavaAnalyzer.Result r = analyzer.analyze(entry.getKey(), entry.getValue());
			if(r == null) {
				continue;
			}
			List<int[]> found = Occurrences.semantic(r, all.oldName, all.key);
			if(found != null && !found.isEmpty()) {
				all.byFile.put(entry.getKey(), found);
			}
		}
		return all;
	}

	// The same rename in every file rangesAll found, or why the new name cannot be used.
	public static MultiChanges renameAll(AllRanges all, Map<File, String> contents, String newName) {
		if(all.error != null) {
			return MultiChanges.refused(all.error);
		}
		if(!SourceVersion.isIdentifier(newName) || SourceVersion.isKeyword(newName)) {
			return MultiChanges.refused("'" + newName + "' is not a valid Java identifier.");
		}
		if(all.oldName.equals(newName)) {
			return MultiChanges.refused("The identifier already has that name.");
		}
		MultiChanges out = new MultiChanges();
		out.focusFile = all.cursor;
		for(Map.Entry<File, List<int[]>> entry : all.byFile.entrySet()) {
			String text = contents.get(entry.getKey());
			if(text == null) {
				continue;
			}
			StringBuilder sb = new StringBuilder(text);
			List<int[]> ranges = entry.getValue();
			for(int i = ranges.size() - 1; i >= 0; i--) {
				int[] range = ranges.get(i);
				sb.replace(range[0], range[1], newName);
			}
			out.texts.put(entry.getKey(), sb.toString());
			if(entry.getKey().equals(all.cursor)) {
				out.selectStart = ranges.get(0)[0];
				out.selectLength = newName.length();
			}
		}
		return out;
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
