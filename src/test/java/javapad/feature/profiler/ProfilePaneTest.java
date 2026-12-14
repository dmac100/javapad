package javapad.feature.profiler;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import javapad.feature.profiler.Profile;
import org.junit.Test;

public class ProfilePaneTest {
	static final String SOURCE = "package p;\n"
		+ "public class A {\n"
		+ "\tint count;\n"
		+ "\tA() {\n"
		+ "\t}\n"
		+ "\tint add(int left, int right) {\n"
		+ "\t\treturn left + right;\n"
		+ "\t}\n"
		+ "\tstatic class Inner {\n"
		+ "\t\tvoid run() {\n"
		+ "\t\t}\n"
		+ "\t}\n"
		+ "}\n";

	@Test
	public void theBarFillsItsShareOfTheLongestTime() {
		assertEquals(ProfilePane.BAR_WIDTH - 2, ProfilePane.barWidth(10, 10));
		assertEquals((ProfilePane.BAR_WIDTH - 2) / 2, ProfilePane.barWidth(5, 10));
		assertEquals(0, ProfilePane.barWidth(0, 10));
	}

	@Test
	public void theBarStaysInsideItsOutline() {
		assertEquals(ProfilePane.BAR_WIDTH - 2, ProfilePane.barWidth(20, 10));
		assertEquals(1, ProfilePane.barWidth(1, 10_000));
		assertEquals(0, ProfilePane.barWidth(5, 0));
	}

	@Test
	public void findsTheDeclaredMethodOfAType() {
		assertEquals(6, ProfilePane.methodAt(SOURCE, "p.A", "add")[0]);
		assertEquals(4, ProfilePane.methodAt(SOURCE, "p.A", "<init>")[0]);
		assertEquals(10, ProfilePane.methodAt(SOURCE, "p.A$Inner", "run")[0]);
	}

	@Test
	public void anUnwrittenMethodOpensItsType() {
		String source = "package p;\npublic class B {\n\tvoid go() {\n\t}\n}\n";
		assertArrayEquals(new int[] {2, 14}, ProfilePane.methodAt(source, "p.B", "<init>"));
		assertEquals(2, ProfilePane.methodAt(source, "p.B", "missing")[0]);
		assertNull(ProfilePane.methodAt(source, "p.C", "go"));
	}

	@Test
	public void aLambdaOpensTheCodeItWasWrittenIn() {
		String source = "package p;\npublic class A {\n\tvoid go() {\n\t\tRunnable r = () -> {\n\t\t};\n\t}\n}\n";
		// the synthetic method of the lambda belongs to the method holding it
		assertEquals(3, ProfilePane.methodAt(source, "p.A", "lambda$go$0")[0]);
		// the hidden class of the lambda belongs to the class that made it
		assertEquals("p.A", Profile.ownerType("p.A$$Lambda.0x0000000052040210"));
		assertEquals(2, ProfilePane.methodAt(source, "p.A$$Lambda.0x0000000052040210", "run")[0]);
	}
}
