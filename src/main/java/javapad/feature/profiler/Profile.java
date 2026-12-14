package javapad.feature.profiler;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

// The call tree of a program run, from the execution samples of a Java Flight Recorder file: each thread,
// the entry point it ran, and the methods called below it, with the time each item took including its calls.
public class Profile {
	// samples are taken at a fixed period; used when a recording does not show one
	static final long DEFAULT_PERIOD = 10_000_000L;
	// ignore longer gaps when guessing the period: a sleeping thread is not a slower sampler
	static final long MAX_PERIOD = 100_000_000L;

	// One frame of a stack.
	public static class Frame {
		public final String type;
		public final String method;

		public Frame(String type, String method) {
			this.type = type;
			this.method = method;
		}
	}

	// A method called in a thread: the samples through it, and those that ended in it.
	public static class Node {
		public final String type;
		public final String method;
		public long self;
		public long total;
		private final Map<String, Node> children = new LinkedHashMap<String, Node>();

		Node(String type, String method) {
			this.type = type;
			this.method = method;
		}

		Node child(Frame frame) {
			String key = frame.type + '#' + frame.method;
			Node found = children.get(key);
			if(found == null) {
				found = new Node(frame.type, frame.method);
				children.put(key, found);
			}
			return found;
		}

		// The methods it called, the longest first.
		public List<Node> children() {
			List<Node> list = new ArrayList<Node>(children.values());
			list.sort(ORDER);
			return list;
		}

		public String label() {
			return type + "." + method;
		}
	}

	// The methods of one thread: the entry points it ran, each the base of a call tree.
	public static class ThreadNode {
		public final String name;
		public long total;
		private final Map<String, Node> entries = new LinkedHashMap<String, Node>();

		ThreadNode(String name) {
			this.name = name;
		}

		Node entry(Frame frame) {
			String key = frame.type + '#' + frame.method;
			Node found = entries.get(key);
			if(found == null) {
				found = new Node(frame.type, frame.method);
				entries.put(key, found);
			}
			return found;
		}

		// The entry points, the longest first.
		public List<Node> entries() {
			List<Node> list = new ArrayList<Node>(entries.values());
			list.sort(ORDER);
			return list;
		}
	}

	// The longest first, then by name.
	static final Comparator<Node> ORDER = (a, b) -> a.total != b.total ? Long.compare(b.total, a.total) : a.label().compareTo(b.label());

	private final Map<Long, ThreadNode> threads = new LinkedHashMap<Long, ThreadNode>();
	private final Map<Long, Long> lastSample = new HashMap<Long, Long>();
	private long samples;
	private long period;

	public static Profile read(File file) throws IOException {
		Profile profile = new Profile();
		try(RecordingFile recording = new RecordingFile(file.toPath())) {
			while(recording.hasMoreEvents()) {
				RecordedEvent event = recording.readEvent();
				if(!event.getEventType().getName().equals("jdk.ExecutionSample")) {
					continue;
				}
				if(event.getStackTrace() == null) {
					continue;
				}
				// the field, not getThread(): that one is the thread that emitted the event, which a file loses
				Object sampled = event.getValue("sampledThread");
				RecordedThread thread = sampled instanceof RecordedThread ? (RecordedThread)sampled : null;
				String name = thread == null || thread.getJavaName() == null ? "Thread" : thread.getJavaName();
				long id = thread == null ? 0 : thread.getJavaThreadId();
				List<Frame> frames = new ArrayList<Frame>();
				for(RecordedFrame frame : event.getStackTrace().getFrames()) {
					RecordedMethod method = frame.getMethod();
					if(method != null && method.getType() != null) {
						frames.add(new Frame(method.getType().getName(), method.getName()));
					}
				}
				profile.add(id, name, nanos(event.getStartTime()), frames);
			}
		}
		return profile;
	}

	static long nanos(Instant time) {
		return time.getEpochSecond() * 1_000_000_000L + time.getNano();
	}

	// Adds one sample: the frames of one stack, from the method that ran to the entry point.
	void add(long thread, String name, long time, List<Frame> frames) {
		if(frames.isEmpty()) {
			return;
		}
		samples++;
		Long last = lastSample.put(thread, time);
		if(last != null) {
			long delta = time - last;
			if(delta > 0 && delta <= MAX_PERIOD && (period == 0 || delta < period)) {
				period = delta;
			}
		}
		ThreadNode threadNode = threads.computeIfAbsent(thread, id -> new ThreadNode(name));
		threadNode.total++;
		Node node = null;
		for(int i = frames.size() - 1; i >= 0; i--) {
			Frame frame = frames.get(i);
			node = node == null ? threadNode.entry(frame) : node.child(frame);
			node.total++;
		}
		node.self++;
	}

	public long samples() {
		return samples;
	}

	public long periodNanos() {
		return period == 0 ? DEFAULT_PERIOD : period;
	}

	// The CPU time the samples stand for.
	public long cpuNanos() {
		return timeOf(samples);
	}

	public long timeOf(long sampleCount) {
		return sampleCount * periodNanos();
	}

	// The threads, the busiest first.
	public List<ThreadNode> threads() {
		List<ThreadNode> list = new ArrayList<ThreadNode>(threads.values());
		list.sort((a, b) -> a.total != b.total ? Long.compare(b.total, a.total) : a.name.compareTo(b.name));
		return list;
	}

	// The class that declares a method: hidden lambda classes belong to the class that made them.
	public static String ownerType(String type) {
		int lambda = type.indexOf("$$Lambda");
		return lambda < 0 ? type : type.substring(0, lambda);
	}

	public static String duration(long nanos) {
		if(nanos >= 1_000_000_000L) {
			return String.format(Locale.ROOT, "%.2f s", nanos / 1e9);
		}
		if(nanos >= 1_000_000L) {
			return String.format(Locale.ROOT, "%.1f ms", nanos / 1e6);
		}
		if(nanos >= 1_000L) {
			return String.format(Locale.ROOT, "%.1f us", nanos / 1e3);
		}
		return nanos + " ns";
	}
}
