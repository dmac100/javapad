package javapad.lang;

import java.util.ArrayList;
import java.util.List;

// Converts the leading whitespace of lines between tabs and spaces, with a tab as 4 columns. Text after the indentation is left alone.
public class IndentConverter {
	static final int TAB = 4;

	public static String toTabs(String text, int from, int to) {
		return convert(text, from, to, true);
	}

	public static String toSpaces(String text, int from, int to) {
		return convert(text, from, to, false);
	}

	// Converts lines from..to (0-based, inclusive).
	static String convert(String text, int from, int to, boolean tabs) {
		List<String> ends = new ArrayList<String>();
		List<String> lines = LineEndings.split(text, ends);
		for(int i = Math.max(0, from); i < lines.size() && i <= to; i++) {
			lines.set(i, line(lines.get(i), tabs));
		}
		return LineEndings.join(lines, ends);
	}

	static String line(String line, boolean tabs) {
		int width = 0;
		int i = 0;
		while(i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
			width += line.charAt(i) == '\t' ? TAB - width % TAB : 1;
			i++;
		}
		String rest = line.substring(i);
		StringBuilder sb = new StringBuilder();
		if(tabs) {
			for(int k = 0; k < width / TAB; k++) {
				sb.append('\t');
			}
			for(int k = 0; k < width % TAB; k++) {
				sb.append(' ');
			}
		} else {
			for(int k = 0; k < width; k++) {
				sb.append(' ');
			}
		}
		return sb.append(rest).toString();
	}
}
