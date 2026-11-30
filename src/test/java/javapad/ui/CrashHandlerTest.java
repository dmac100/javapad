package javapad.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class CrashHandlerTest {
	@Test
	public void onlyOneDialogIsOpenAtATime() {
		List<Throwable> shown = new ArrayList<Throwable>();
		CrashHandler[] handler = new CrashHandler[1];
		handler[0] = new CrashHandler(e -> {
			shown.add(e);
			if(shown.size() == 1) {
				handler[0].show(new IllegalStateException("while the dialog is open"));
			}
		});
		handler[0].show(new RuntimeException("first"));
		assertEquals(1, shown.size());
	}

	@Test
	public void anErrorThatComesStraightBackIsNotShownAgain() {
		List<Throwable> shown = new ArrayList<Throwable>();
		CrashHandler handler = new CrashHandler(e -> shown.add(e));
		RuntimeException repeated = new RuntimeException("paint");
		handler.show(repeated);
		handler.show(repeated);
		handler.show(new Error("another"));
		assertEquals(2, shown.size());
	}

	@Test
	public void aFailingDialogDoesNotStopLaterOnes() {
		int[] calls = {0};
		CrashHandler handler = new CrashHandler(e -> {
			calls[0]++;
			throw new IllegalStateException("no dialog");
		});
		handler.show(new RuntimeException("a"));
		handler.show(new Error("b"));
		assertEquals(2, calls[0]);
	}

	@Test
	public void theTraceNamesTheError() {
		assertTrue(CrashHandler.trace(new RuntimeException("boom")).startsWith("java.lang.RuntimeException: boom"));
	}
}
