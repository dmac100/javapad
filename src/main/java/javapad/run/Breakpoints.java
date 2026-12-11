package javapad.run;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

// The lines the debugger stops at, per source file. The editors, the menus and the debugger all share one of these.
public class Breakpoints {
	private final Map<File, TreeSet<Integer>> lines = new HashMap<File, TreeSet<Integer>>();

	// the same file may be reached by different paths
	static File key(File file) {
		return file.toPath().toAbsolutePath().normalize().toFile();
	}

	// Sets or clears the breakpoint; returns true if it is now set.
	public synchronized boolean toggle(File file, int line) {
		File f = key(file);
		TreeSet<Integer> set = lines.get(f);
		if(set == null) {
			set = new TreeSet<Integer>();
			lines.put(f, set);
		}
		boolean added;
		if(set.remove(line)) {
			added = false;
		} else {
			set.add(line);
			added = true;
		}
		if(set.isEmpty()) {
			lines.remove(f);
		}
		return added;
	}

	public synchronized boolean contains(File file, int line) {
		TreeSet<Integer> set = lines.get(key(file));
		return set != null && set.contains(line);
	}

	public synchronized List<Integer> linesOf(File file) {
		TreeSet<Integer> set = lines.get(key(file));
		return set == null ? Collections.<Integer>emptyList() : new ArrayList<Integer>(set);
	}

	public synchronized List<File> files() {
		return new ArrayList<File>(lines.keySet());
	}

	public synchronized int count() {
		int n = 0;
		for(TreeSet<Integer> set : lines.values()) {
			n += set.size();
		}
		return n;
	}

	public synchronized void clear() {
		lines.clear();
	}
}
