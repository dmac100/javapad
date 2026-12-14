package javapad.feature.junit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class JUnitControllerTest {
	@Test
	public void stopsWhenEveryTestPasses() {
		assertEquals(JUnitController.FixOutcome.PASSED, JUnitController.fixOutcome(0, 3, "", null, new HashSet<String>()));
	}

	@Test
	public void stopsAtTheRoundLimit() {
		assertEquals(JUnitController.FixOutcome.ROUND_LIMIT,
			JUnitController.fixOutcome(1, JUnitController.MAX_FIX_ROUNDS, "failure", null, new HashSet<String>()));
	}

	@Test
	public void stopsWhenTheSameFailuresRepeat() {
		Set<String> seen = new HashSet<String>();
		assertEquals(JUnitController.FixOutcome.REPEATED, JUnitController.fixOutcome(1, 2, "failure", "failure", seen));
		seen.add("failure");
		assertEquals(JUnitController.FixOutcome.REPEATED, JUnitController.fixOutcome(1, 2, "failure", "other", seen));
	}

	@Test
	public void continuesWhenTheFailuresChanged() {
		assertEquals(JUnitController.FixOutcome.CONTINUE, JUnitController.fixOutcome(2, 1, "new failure", "old failure", new HashSet<String>()));
	}

	@Test
	public void signaturesIncludeFailedAndErroredTestsOnly() {
		TestResult failed = new TestResult("b.B", "z", 0, TestResult.FAILED, "m2", "");
		TestResult passed = new TestResult("c.C", "p", 0, TestResult.PASSED, "", "");
		TestResult error = new TestResult("a.A", "x", 0, TestResult.ERROR, "m1", "");
		String signatures = JUnitController.failureSignatures(Arrays.asList(failed, passed, error));
		assertEquals("a.A#x\n2\nm1\n--\nb.B#z\n1\nm2", signatures);
		assertTrue(signatures.indexOf("c.C") < 0);
	}
}
