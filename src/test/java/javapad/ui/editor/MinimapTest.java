package javapad.ui.editor;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import javapad.ui.Theme;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.Test;

// Checks navigation and layout through the actual editor widget.
public class MinimapTest {
	@Test
	public void scrollsWithoutMovingCursorsAndReturnsSpaceWhenHidden() {
		assumeTrue(System.getenv("DISPLAY") != null);
		Display display = new Display();
		try {
			Shell shell = new Shell(display);
			shell.setSize(700, 300);
			shell.setLayout(new FillLayout());
			CodeEditor editor = new CodeEditor(shell, new Theme(display), true);
			editor.setContent("int value;\n".repeat(2000));
			editor.showMinimap(true);
			shell.open();
			StyledText text = editor.getControl();
			assertFalse(text.getVerticalBar().getVisible());
			int[] ranges = {3, 0, 14, 0};
			text.setSelectionRanges(ranges);
			// The minimap is the rightmost control, next to the overview ruler.
			Control[] children = editor.getFrame().getChildren();
			Control map = children[children.length - 1];
			Event click = new Event();
			click.button = 1;
			click.y = 2;
			map.notifyListeners(SWT.MouseDown, click);
			assertEquals(0, text.getTopIndex());
			Event drag = new Event();
			drag.stateMask = SWT.BUTTON1;
			for(int percent : new int[] {25, 75, 50}) {
				drag.y = map.getSize().y * percent / 100 + click.y;
				map.notifyListeners(SWT.MouseMove, drag);
				int first = text.getLineIndex(0);
				int visible = text.getLineIndex(text.getClientArea().height - 1) - first + 1;
				double travel = map.getSize().y * (400 - visible) / 400.0;
				double highlightTop = travel * first / (text.getLineCount() - visible);
				assertEquals(click.y, drag.y - highlightTop, 2.0);
			}
			map.notifyListeners(SWT.MouseUp, click);
			text.setTopIndex(0);
			click.y = map.getSize().y / 2;
			map.notifyListeners(SWT.MouseDown, click);
			assertTrue(text.getTopIndex() > 180 && text.getTopIndex() < 201);
			text.setTopIndex(1980);
			map.notifyListeners(SWT.MouseDown, click);
			assertTrue(text.getTopIndex() > 1750 && text.getTopIndex() < 1810);
			assertArrayEquals(ranges, text.getSelectionRanges());
			int width = text.getSize().x;
			editor.showMinimap(false);
			assertFalse(map.getVisible());
			assertTrue(text.getVerticalBar().getVisible());
			assertTrue(text.getSize().x > width);
			editor.showMinimap(true);
			assertFalse(text.getVerticalBar().getVisible());
			assertEquals(width, text.getSize().x);
			shell.dispose();
		} finally {
			display.dispose();
		}
	}
}
