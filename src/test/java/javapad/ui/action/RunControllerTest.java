package javapad.ui.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import javapad.run.TestResult;
import org.junit.Test;

public class RunControllerTest {
	@Test
	public void stopsWhenEveryTestPasses() {
		assertEquals(RunController.FixOutcome.PASSED, RunController.fixOutcome(0, 3, "", null, new HashSet<String>()));
	}

	@Test
	public void stopsAtTheRoundLimit() {
		assertEquals(RunController.FixOutcome.ROUND_LIMIT,
			RunController.fixOutcome(1, RunController.MAX_FIX_ROUNDS, "failure", null, new HashSet<String>()));
	}

	@Test
	public void stopsWhenTheSameFailuresRepeat() {
		Set<String> seen = new HashSet<String>();
		assertEquals(RunController.FixOutcome.REPEATED, RunController.fixOutcome(1, 2, "failure", "failure", seen));
		seen.add("failure");
		assertEquals(RunController.FixOutcome.REPEATED, RunController.fixOutcome(1, 2, "failure", "other", seen));
	}

	@Test
	public void continuesWhenTheFailuresChanged() {
		assertEquals(RunController.FixOutcome.CONTINUE, RunController.fixOutcome(2, 1, "new failure", "old failure", new HashSet<String>()));
	}

	@Test
	public void signaturesIncludeFailedAndErroredTestsOnly() {
		TestResult failed = new TestResult("b.B", "z", 0, TestResult.FAILED, "m2", "");
		TestResult passed = new TestResult("c.C", "p", 0, TestResult.PASSED, "", "");
		TestResult error = new TestResult("a.A", "x", 0, TestResult.ERROR, "m1", "");
		String signatures = RunController.failureSignatures(Arrays.asList(failed, passed, error));
		assertEquals("a.A#x\n2\nm1\n--\nb.B#z\n1\nm2", signatures);
		assertTrue(signatures.indexOf("c.C") < 0);
	}
}
