package javapad.ui.dialog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CommandList {
	private final Map<String, Runnable> commands = new LinkedHashMap<String, Runnable>();

	public void add(String label, Runnable action) {
		commands.put(label, action);
	}

	public void remove(String label) {
		commands.remove(label);
	}

	public void addAll(CommandList other) {
		commands.putAll(other.commands);
	}

	public void run(String label) {
		Runnable action = commands.get(label);
		if(action != null) {
			action.run();
		}
	}

	public List<String> find(String text, int limit) {
		String[] words = text.toLowerCase().trim().split("\\s+");
		Pattern[] tokens = new Pattern[words.length];
		for(int i = 0; i < words.length; i++) {
			tokens[i] = token(words[i]);
		}
		List<String> best = new ArrayList<String>();
		List<String> good = new ArrayList<String>();
		List<String> rest = new ArrayList<String>();
		for(String label : commands.keySet()) {
			String lower = label.toLowerCase();
			boolean all = true;
			for(Pattern token : tokens) {
				if(!token.matcher(lower).find()) {
					all = false;
					break;
				}
			}
			if(!all) {
				continue;
			}
			String name = namePart(lower);
			if(tokens[0].matcher(name).lookingAt()) {
				best.add(label);
			} else if(tokens[0].matcher(name).find()) {
				good.add(label);
			} else {
				rest.add(label);
			}
		}
		List<String> result = new ArrayList<String>(best);
		result.addAll(good);
		result.addAll(rest);
		return result.size() > limit ? new ArrayList<String>(result.subList(0, limit)) : result;
	}

	// The parts of a label the typed words matched, as {start, end} ranges to emphasize: every occurrence
	// of every word (overlapping ones included), merged where they touch, so each matching word and each
	// run of overlapping matches reads as one group rather than scattered characters.
	public static List<int[]> highlights(String query, String label) {
		List<int[]> ranges = new ArrayList<int[]>();
		String lower = label.toLowerCase();
		for(String word : query.toLowerCase().trim().split("\\s+")) {
			if(word.isEmpty()) {
				continue;
			}
			if(word.indexOf('*') < 0 && word.indexOf('?') < 0) {
				int at = lower.indexOf(word);
				while(at >= 0) {
					ranges.add(new int[] {at, at + word.length()});
					at = lower.indexOf(word, at + 1);
				}
			} else {
				// only the literal runs are bolded: the characters a '*' or '?' swallowed are not part of the typed words around them
				Matcher matcher = highlightPattern(word).matcher(lower);
				int from = 0;
				while(from <= lower.length()) {
					matcher.region(from, lower.length());
					if(!matcher.find()) {
						break;
					}
					for(int group = 1; group <= matcher.groupCount(); group++) {
						if(matcher.end(group) > matcher.start(group)) {
							ranges.add(new int[] {matcher.start(group), matcher.end(group)});
						}
					}
					from = matcher.start() + 1;
				}
			}
		}
		ranges.sort((a, b) -> Integer.compare(a[0], b[0]));
		List<int[]> merged = new ArrayList<int[]>();
		for(int[] range : ranges) {
			if(!merged.isEmpty() && range[0] <= merged.get(merged.size() - 1)[1]) {
				int[] last = merged.get(merged.size() - 1);
				last[1] = Math.max(last[1], range[1]);
			} else {
				merged.add(range);
			}
		}
		return merged;
	}

	// The word as a pattern with each literal run captured, so its spans are the ones to bold.
	static Pattern highlightPattern(String word) {
		StringBuilder sb = new StringBuilder();
		StringBuilder literal = new StringBuilder();
		for(char c : word.toCharArray()) {
			if(c == '*' || c == '?') {
				if(literal.length() > 0) {
					sb.append('(').append(Pattern.quote(literal.toString())).append(')');
					literal.setLength(0);
				}
				sb.append(c == '*' ? ".*" : ".");
			} else {
				literal.append(c);
			}
		}
		if(literal.length() > 0) {
			sb.append('(').append(Pattern.quote(literal.toString())).append(')');
		}
		return Pattern.compile(sb.toString());
	}

	// a typed word as a pattern: '*' stands for any characters, '?' for one, everything else is literal
	static Pattern token(String word) {
		StringBuilder sb = new StringBuilder();
		for(char c : word.toCharArray()) {
			if(c == '*') {
				sb.append(".*");
			} else if(c == '?') {
				sb.append('.');
			} else {
				sb.append(Pattern.quote(String.valueOf(c)));
			}
		}
		return Pattern.compile(sb.toString());
	}

	static String namePart(String label) {
		// a file shown as "Name.java - folder"
		int dash = label.indexOf(" - ");
		if(dash > 0 && !label.contains(" > ")) {
			return label.substring(0, dash);
		}
		int cut = Math.max(label.lastIndexOf(" > ") + 2, Math.max(label.lastIndexOf('/'), label.lastIndexOf(": ") + 1));
		return cut < 0 ? label : label.substring(cut + 1);
	}
}
