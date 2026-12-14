package javapad.feature.profiler;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class ProfileTest {
	static final long MS = TimeUnit.MILLISECONDS.toNanos(1);

	// frames from the leaf method to the entry point, written as type#method
	static List<Profile.Frame> stack(String... frames) {
		List<Profile.Frame> list = new ArrayList<Profile.Frame>();
		for(String frame : frames) {
			int hash = frame.indexOf('#');
			list.add(new Profile.Frame(frame.substring(0, hash), frame.substring(hash + 1)));
		}
		return list;
	}

	static Profile.ThreadNode thread(Profile p, String name) {
		for(Profile.ThreadNode t : p.threads()) {
			if(t.name.equals(name)) {
				return t;
			}
		}
		return null;
	}

	@Test
	public void buildsACallTreePerThread() {
		Profile p = new Profile();
		p.add(1, "main", 0, stack("b.B#m", "a.A#n"));
		p.add(1, "main", 10 * MS, stack("b.B#m", "a.A#n"));
		p.add(1, "main", 20 * MS, stack("a.A#n"));
		assertEquals(3, p.samples());
		assertEquals(10 * MS, p.periodNanos());
		Profile.ThreadNode main = thread(p, "main");
		assertEquals(3, main.total);
		Profile.Node entry = main.entries().get(0);
		assertEquals("a.A.n", entry.label());
		// the entry point includes the two calls as well as the one sample of its own
		assertEquals(3, entry.total);
		assertEquals(1, entry.self);
		Profile.Node call = entry.children().get(0);
		assertEquals("b.B.m", call.label());
		assertEquals(2, call.total);
		assertEquals(2, call.self);
		assertEquals(30 * MS, p.cpuNanos());
	}

	@Test
	public void threadsAndCallsComeLongestFirst() {
		Profile p = new Profile();
		p.add(1, "main", 0, stack("a.A#m"));
		p.add(2, "worker", 0, stack("b.B#n", "a.A#m"));
		p.add(2, "worker", 10 * MS, stack("c.C#o", "a.A#m"));
		assertEquals("worker", p.threads().get(0).name);
		Profile.Node entry = thread(p, "worker").entries().get(0);
		assertEquals("b.B.n", entry.children().get(0).label());
		assertEquals("c.C.o", entry.children().get(1).label());
	}

	@Test
	public void anItemsTimeIncludesItsSubitems() {
		Profile p = new Profile();
		p.add(1, "main", 0, stack("a.A#m", "a.A#m", "b.B#n"));
		p.add(1, "main", 10 * MS, stack("c.C#o", "b.B#n"));
		for(Profile.ThreadNode t : p.threads()) {
			for(Profile.Node entry : t.entries()) {
				checkInclusive(entry);
			}
		}
	}

	static void checkInclusive(Profile.Node node) {
		long children = 0;
		for(Profile.Node child : node.children()) {
			children += child.total;
			checkInclusive(child);
		}
		assertEquals(node.label(), node.total, node.self + children);
	}

	@Test
	public void durationsUseTheLargestUnit() {
		assertEquals("1.50 s", Profile.duration(1_500_000_000L));
		assertEquals("12.5 ms", Profile.duration(12_500_000L));
		assertEquals("2.0 us", Profile.duration(2_000L));
		assertEquals("50 ns", Profile.duration(50));
	}

	@Test
	public void readsTheExecutionSamplesOfARecording() throws Exception {
		File file = File.createTempFile("profile", ".jfr");
		file.deleteOnExit();
		jdk.jfr.Recording recording = new jdk.jfr.Recording();
		try {
			recording.enable("jdk.ExecutionSample").withPeriod(java.time.Duration.ofMillis(10));
			recording.start();
			long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
			while(System.nanoTime() < end) {
				busy();
			}
			recording.stop();
			recording.dump(file.toPath());
		} finally {
			recording.close();
		}
		Profile p = Profile.read(file);
		assertTrue("no samples", p.samples() > 0);
		assertTrue(p.periodNanos() > 0);
		assertTrue(!p.threads().isEmpty());
		assertTrue(!p.threads().get(0).entries().isEmpty());
	}

	// work the JIT cannot remove
	static volatile long sink;

	static void busy() {
		long x = 0;
		for(int i = 0; i < 100_000; i++) {
			x += i;
		}
		sink = x;
	}
}
