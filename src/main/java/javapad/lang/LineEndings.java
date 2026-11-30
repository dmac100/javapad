package javapad.lang;

import java.util.ArrayList;
import java.util.List;

// Line ending conversion: every "\r\n", "\r" and "\n" in a text becomes the same ending.
public class LineEndings {
	public static final String UNIX = "\n";
	public static final String WINDOWS = "\r\n";

	// The first line break in the text, which is what new lines added to it should use.
	public static String of(String text) {
		for(int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if(c == '\n') {
				return UNIX;
			}
			if(c == '\r') {
				return i + 1 < text.length() && text.charAt(i + 1) == '\n' ? WINDOWS : "\r";
			}
		}
		return UNIX;
	}

	// Splits at every "\r\n", "\r" and "\n", the way the editor does. ends receives the break after each line, "" after the last.
	public static List<String> split(String text, List<String> ends) {
		List<String> lines = new ArrayList<String>();
		int start = 0;
		int i = 0;
		while(i < text.length()) {
			char c = text.charAt(i);
			if(c == '\r' || c == '\n') {
				int length = c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n' ? 2 : 1;
				lines.add(text.substring(start, i));
				ends.add(text.substring(i, i + length));
				i += length;
				start = i;
			} else {
				i++;
			}
		}
		lines.add(text.substring(start));
		ends.add("");
		return lines;
	}

	public static String join(List<String> lines, List<String> ends) {
		StringBuilder sb = new StringBuilder();
		for(int i = 0; i < lines.size(); i++) {
			sb.append(lines.get(i)).append(ends.get(i));
		}
		return sb.toString();
	}

	public static String convert(String text, String ending) {
		StringBuilder sb = new StringBuilder(text.length() + 16);
		int i = 0;
		while(i < text.length()) {
			char c = text.charAt(i);
			if(c == '\r') {
				sb.append(ending);
				if(i + 1 < text.length() && text.charAt(i + 1) == '\n') {
					i++;
				}
			} else if(c == '\n') {
				sb.append(ending);
			} else {
				sb.append(c);
			}
			i++;
		}
		return sb.toString();
	}
}
