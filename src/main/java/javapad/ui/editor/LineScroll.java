package javapad.ui.editor;

import java.util.function.IntConsumer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Listener;

// Mouse wheel scrolling in whole lines, instead of the toolkit's pixel by pixel smooth scrolling.
public class LineScroll {
	static final int LINES = 3;

	public static void install(StyledText text) {
		install(text, null);
	}

	// scrollTo scrolls the text to a top pixel; without it scrolling stops at the last line.
	public static void install(StyledText text, IntConsumer scrollTo) {
		install(text, text, scrollTo);
	}

	// The wheel over another control, such as the minimap, scrolls the text beside it.
	static void install(Control widget, StyledText text, IntConsumer scrollTo) {
		Listener wheel = e -> {
			if(e.widget != widget || (e.stateMask & (SWT.SHIFT | SWT.MOD1)) != 0 || e.count == 0) {
				return;
			}
			e.doit = false;
			int lines = Integer.signum(e.count) * LINES;
			if(scrollTo != null) {
				scrollTo.accept(text.getTopPixel() - lines * text.getLineHeight());
				return;
			}
			int top = text.getTopIndex() - lines;
			int max = Math.max(0, text.getLineCount() - 1);
			text.setTopIndex(Math.max(0, Math.min(max, top)));
		};
		Display display = text.getDisplay();
		display.addFilter(SWT.MouseWheel, wheel);
		widget.addListener(SWT.Dispose, e -> display.removeFilter(SWT.MouseWheel, wheel));
	}
}
