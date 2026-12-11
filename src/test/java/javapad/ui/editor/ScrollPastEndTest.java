package javapad.ui.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.Test;

// Checks the extra page below the last line through the actual editor widget.
public class ScrollPastEndTest {
	@Test
	public void deletingALinePastTheEndKeepsTheScrollPosition() {
		assumeTrue(System.getenv("DISPLAY") != null);
		Display display = new Display();
		try {
			Shell shell = new Shell(display);
			shell.setSize(600, 300);
			shell.setLayout(new FillLayout());
			StyledText text = new StyledText(shell, SWT.V_SCROLL | SWT.H_SCROLL);
			ScrollPastEnd pastEnd = new ScrollPastEnd(text);
			StringBuilder content = new StringBuilder();
			for(int i = 0; i < 200; i++) {
				content.append("line ").append(i).append('\n');
			}
			text.setText(content.toString());
			shell.open();
			while(display.readAndDispatch()) {
				// settle
			}
			// in the empty space past the end, but not at its bottom
			int realMax = Math.max(0, text.getLineCount() * text.getLineHeight() - text.getClientArea().height);
			pastEnd.scrollTo(realMax + 100);
			while(display.readAndDispatch()) {
				// settle
			}
			int before = text.getTopPixel();
			assertEquals(realMax + 100, before);
			deleteLine(text, 80);
			while(display.readAndDispatch()) {
				// settle
			}
			// deleting a line does not move the view
			assertEquals(before, text.getTopPixel());
			// at the very bottom it stays as low as the shorter document allows
			pastEnd.scrollTo(pastEnd.maxScroll());
			while(display.readAndDispatch()) {
				// settle
			}
			deleteLine(text, 80);
			while(display.readAndDispatch()) {
				// settle
			}
			assertEquals(pastEnd.maxScroll(), text.getTopPixel());
			shell.dispose();
		} finally {
			display.dispose();
		}
	}

	static void deleteLine(StyledText text, int line) {
		int start = text.getOffsetAtLine(line);
		text.replaceTextRange(start, text.getOffsetAtLine(line + 1) - start, "");
	}
}
