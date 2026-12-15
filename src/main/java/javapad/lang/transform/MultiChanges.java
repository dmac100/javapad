package javapad.lang.transform;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

// The outcome of a refactoring that touches several files: the new text of each file it changes,
// and what to select in the focus file, or why nothing can be done.
public class MultiChanges {
	public String error;
	public final Map<File, String> texts = new LinkedHashMap<File, String>();
	// the file whose selection counts, usually the one the refactoring started in
	public File focusFile;
	public int selectStart;
	public int selectLength;

	public static MultiChanges refused(String why) {
		MultiChanges change = new MultiChanges();
		change.error = why;
		return change;
	}
}
