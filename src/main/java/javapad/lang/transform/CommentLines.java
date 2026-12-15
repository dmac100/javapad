package javapad.lang.transform;


import javapad.lang.CodeMask;
import javapad.lang.LineEndings;
import java.util.ArrayList;
import java.util.List;

// Commenting whole lines: Toggle Comment, Add Block Comment and Remove Block Comment over the lines a
// selection touches. All three return the new text, or null when there is nothing to do (reason in the caller).
public class CommentLines {
	// The first and last line touched by [start, end); a selection ending at a line start does not touch that line.
	public static int[] lines(String text, int start, int end) {
		List<String> ends = new ArrayList<String>();
		List<String> lines = LineEndings.split(text, ends);
		int first = lineAt(lines, ends, start);
		int last = lineAt(lines, ends, Math.max(start, end - 1));
		return new int[] {first, last};
	}

	static int lineAt(List<String> lines, List<String> ends, int offset) {
		int at = 0;
		for(int i = 0; i < lines.size(); i++) {
			int next = at + lines.get(i).length() + ends.get(i).length();
			if(offset < next || i == lines.size() - 1) {
				return i;
			}
			at = next;
		}
		return lines.size() - 1;
	}

	static String indentOf(String line) {
		int i = 0;
		while(i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
			i++;
		}
		return line.substring(0, i);
	}

	// Comments the lines, or uncomment them when every non-blank line is already a // comment.
	public static String toggle(String text, int start, int end) {
		List<String> ends = new ArrayList<String>();
		List<String> lines = LineEndings.split(text, ends);
		int[] range = lines(text, start, end);
		boolean uncomment = true;
		boolean any = false;
		for(int i = range[0]; i <= range[1]; i++) {
			String line = lines.get(i);
			if(line.trim().isEmpty()) {
				continue;
			}
			any = true;
			if(!line.substring(indentOf(line).length()).startsWith("//")) {
				uncomment = false;
			}
		}
		if(!any) {
			return null;
		}
		for(int i = range[0]; i <= range[1]; i++) {
			String line = lines.get(i);
			if(line.trim().isEmpty()) {
				continue;
			}
			String indent = indentOf(line);
			String rest = line.substring(indent.length());
			if(uncomment) {
				rest = rest.substring(2);
				if(rest.startsWith(" ")) {
					rest = rest.substring(1);
				}
			} else {
				rest = rest.startsWith("//") ? rest : "// " + rest;
			}
			lines.set(i, indent + rest);
		}
		return LineEndings.join(lines, ends);
	}

	// The block comments of the text as {open, afterClose} pairs, ignoring markers in strings and line comments.
	public static List<int[]> blockComments(String text) {
		List<int[]> out = new ArrayList<int[]>();
		int state = CodeMask.NORMAL;
		int open = -1;
		int i = 0;
		while(i < text.length()) {
			char c = text.charAt(i);
			if(state == CodeMask.BLOCK_COMMENT) {
				if(c == '*' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
					out.add(new int[] {open, i + 2});
					state = CodeMask.NORMAL;
					i += 2;
					continue;
				}
				i++;
			} else if(state == CodeMask.TEXT_BLOCK) {
				if(c == '\\') {
					i += 2;
				} else if(text.startsWith("\"\"\"", i)) {
					state = CodeMask.NORMAL;
					i += 3;
				} else {
					i++;
				}
			} else if(c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
				int nl = text.indexOf('\n', i);
				i = nl < 0 ? text.length() : nl;
			} else if(c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
				open = i;
				state = CodeMask.BLOCK_COMMENT;
				i += 2;
			} else if(text.startsWith("\"\"\"", i)) {
				state = CodeMask.TEXT_BLOCK;
				i += 3;
			} else if(c == '"' || c == '\'') {
				i++;
				while(i < text.length() && text.charAt(i) != c) {
					if(text.charAt(i) == '\\') {
						i++;
					}
					i++;
				}
				i++;
			} else {
				i++;
			}
		}
		return out;
	}

	// Wraps the lines in /* at the start of the first and a closing marker at the end of the last.
	public static String addBlock(String text, int start, int end) {
		List<String> ends = new ArrayList<String>();
		List<String> lines = LineEndings.split(text, ends);
		int[] range = lines(text, start, end);
		int from = 0;
		for(int i = 0; i < range[0]; i++) {
			from += lines.get(i).length() + ends.get(i).length();
		}
		int to = from;
		for(int i = range[0]; i <= range[1]; i++) {
			to += lines.get(i).length() + ends.get(i).length();
		}
		for(int[] pair : blockComments(text)) {
			if(pair[0] >= from && pair[0] < to) {
				return null;
			}
		}
		int first = range[0];
		int last = range[1];
		String firstLine = lines.get(first);
		String indent = indentOf(firstLine);
		lines.set(first, indent + "/* " + firstLine.substring(indent.length()));
		lines.set(last, lines.get(last) + " */");
		return LineEndings.join(lines, ends);
	}

	// Removes the markers of the block comment around the selection.
	public static String removeBlock(String text, int start, int end) {
		int from = Math.min(start, end);
		int to = Math.max(start, end);
		for(int[] pair : blockComments(text)) {
			int open = pair[0];
			int after = pair[1];
			int close = after - 2;
			if(open <= to && from <= after) {
				StringBuilder sb = new StringBuilder(text);
				sb.delete(close, after);
				if(close > open + 2 && sb.charAt(close - 1) == ' ') {
					sb.deleteCharAt(close - 1);
				}
				sb.delete(open, open + 2);
				if(open < sb.length() && sb.charAt(open) == ' ') {
					sb.deleteCharAt(open);
				}
				return sb.toString();
			}
		}
		return null;
	}
}
