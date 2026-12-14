package javapad.feature.git.engine;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

// Which commit each line of a file comes from ("git blame --porcelain"), and the colour that shows how recent it is.
public class Blame {
	// The shades from the oldest commit of a file to the newest, the others in between: orange to brown, kept close to
	// the editor's background so that they do not stand out too much. One set for a white and one for a dark background.
	static final int[][] LIGHT_SHADES = {{252, 238, 218}, {243, 216, 182}, {229, 191, 149}, {212, 166, 120}};
	static final int[][] DARK_SHADES = {{108, 80, 54}, {89, 64, 43}, {70, 51, 36}, {53, 40, 31}};

	// the commit a line comes from; one object is shared by all the lines of a commit in the same file
	public static class Origin {
		public final String hash;
		public String author = "";
		public String email = "";
		// seconds since 1970, and the author's offset such as "+0100"
		public long time;
		public String zone = "+0000";
		public String summary = "";
		// the name the file had in that commit
		public String path = "";

		Origin(String hash) {
			this.hash = hash;
		}

		public String shortHash() {
			return hash.length() > 8 ? hash.substring(0, 8) : hash;
		}

		// when it was written, "2026-01-02 03:04" on the author's clock
		public String date() {
			ZoneOffset offset;
			try {
				offset = ZoneOffset.of(zone);
			} catch(DateTimeException e) {
				offset = ZoneOffset.UTC;
			}
			return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochSecond(time).atOffset(offset));
		}
	}

	// one entry per line of the file, null for a line that is not committed
	private final List<Origin> lines;
	// how recent each commit is, 0 for the oldest in the file and 1 for the newest
	private final Map<String, Double> recency = new HashMap<String, Double>();

	Blame(List<Origin> lines) {
		this.lines = lines;
		// ranked by time rather than in proportion to it, so commits made close together still look different
		TreeSet<Long> times = new TreeSet<Long>();
		for(Origin o : lines) {
			if(o != null) {
				times.add(o.time);
			}
		}
		Map<Long, Integer> rank = new HashMap<Long, Integer>();
		for(Long t : times) {
			rank.put(t, rank.size());
		}
		for(Origin o : lines) {
			if(o != null) {
				recency.put(o.hash, times.size() < 2 ? 1.0 : rank.get(o.time) / (double)(times.size() - 1));
			}
		}
	}

	public int size() {
		return lines.size();
	}

	// the commit of a line (from 0), or null if the line is not committed
	public Origin line(int index) {
		return index < 0 || index >= lines.size() ? null : lines.get(index);
	}

	// whether the line belongs to the same block as the one above it
	public boolean continues(int index) {
		Origin a = line(index - 1);
		Origin b = line(index);
		return a != null && b != null && a.hash.equals(b.hash);
	}

	// {red, green, blue} for the commit of a line, darker the more recent it is
	// dark: for the dark theme
	public int[] shade(Origin o, boolean dark) {
		Double value = recency.get(o.hash);
		return shade(value == null ? 1.0 : value, dark);
	}

	static int[] shade(double recent, boolean dark) {
		int[][] shades = dark ? DARK_SHADES : LIGHT_SHADES;
		double at = Math.max(0, Math.min(1, recent)) * (shades.length - 1);
		int i = Math.min(shades.length - 2, (int)at);
		double part = at - i;
		int[] result = new int[3];
		for(int c = 0; c < 3; c++) {
			result[c] = (int)Math.round(shades[i][c] + (shades[i + 1][c] - shades[i][c]) * part);
		}
		return result;
	}

	// The blame after an edit that replaced line "first" and the "removed" lines after it with line "first" and "added"
	// lines after it. It stands in until git has been asked again; the new lines count as not committed.
	public Blame edited(int first, int removed, int added) {
		if((removed == 0 && added == 0) || first < 0 || first >= lines.size()) {
			return this;
		}
		List<Origin> result = new ArrayList<Origin>(lines.subList(0, first));
		int last = Math.min(lines.size() - 1, first + removed);
		result.add(lines.get(first));
		for(int i = 1; i <= added; i++) {
			result.add(i == added && removed > 0 ? lines.get(last) : null);
		}
		result.addAll(lines.subList(last + 1, lines.size()));
		return new Blame(result);
	}

	// whether both put the same commit on every line
	public boolean sameAs(Blame other) {
		if(other == null || other.lines.size() != lines.size()) {
			return false;
		}
		for(int i = 0; i < lines.size(); i++) {
			if(!Objects.equals(hashAt(i), other.hashAt(i))) {
				return false;
			}
		}
		return true;
	}

	private String hashAt(int i) {
		return lines.get(i) == null ? null : lines.get(i).hash;
	}

	// The output of "git blame --porcelain": for each line a "hash original final [count]" header, the commit's details
	// the first time it appears, and the line itself after a tab.
	public static Blame parse(String text) {
		List<Origin> lines = new ArrayList<Origin>();
		// the latest origin of each commit; a commit that has the line under two names gets one for each
		Map<String, Origin> commits = new HashMap<String, Origin>();
		Origin current = null;
		boolean header = true;
		for(String s : text.split("\n")) {
			if(header) {
				String hash = s.split(" ", 2)[0];
				if(hash.isEmpty()) {
					continue;
				}
				current = commits.get(hash);
				if(current == null) {
					current = new Origin(hash);
					commits.put(hash, current);
				}
				header = false;
			} else if(s.startsWith("\t")) {
				// the all-zero hash stands for what is not committed yet
				lines.add(current.hash.matches("0+") ? null : current);
				header = true;
			} else {
				int space = s.indexOf(' ');
				String key = space < 0 ? s : s.substring(0, space);
				String value = space < 0 ? "" : s.substring(space + 1);
				if(key.equals("author")) {
					current.author = value;
				} else if(key.equals("author-mail")) {
					current.email = value.replace("<", "").replace(">", "");
				} else if(key.equals("author-time")) {
					current.time = Long.parseLong(value.trim());
				} else if(key.equals("author-tz")) {
					current.zone = value.trim();
				} else if(key.equals("summary")) {
					current.summary = value;
				} else if(key.equals("filename")) {
					if(!current.path.isEmpty() && !current.path.equals(value)) {
						Origin other = new Origin(current.hash);
						other.author = current.author;
						other.email = current.email;
						other.time = current.time;
						other.zone = current.zone;
						other.summary = current.summary;
						current = other;
						commits.put(current.hash, current);
					}
					current.path = value;
				}
			}
		}
		return new Blame(Collections.unmodifiableList(lines));
	}
}
