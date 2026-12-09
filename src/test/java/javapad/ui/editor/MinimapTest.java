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
			Theme theme = new Theme(display);
			CodeEditor editor = new CodeEditor(shell, theme, true);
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
			int lines = text.getLineCount();
			int first = text.getLineIndex(0);
			int visible = text.getLineIndex(text.getClientArea().height - 1) - first + 1;
			double scale = Math.min(3.0, map.getSize().y / (double)Math.min(400, lines));
			double travel = lines * scale * (Math.min(400, lines) - visible) / Math.max(1, lines - visible);
			int range = text.getVerticalBar().getMaximum() - text.getVerticalBar().getThumb();
			double startFraction = range == 0 ? 0 : (double)text.getTopPixel() / range;
			for(int percent : new int[] {25, 75, 50}) {
				drag.y = map.getSize().y * percent / 100 + click.y;
				double fraction = Math.max(0, Math.min(1, startFraction + (drag.y - click.y) / travel));
				map.notifyListeners(SWT.MouseMove, drag);
				assertEquals(fraction * range, text.getTopPixel(), 1.5);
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
			// dragging to the bottom of the minimap scrolls a page past the end
			editor.setContent("int value;\n".repeat(60));
			text.notifyListeners(SWT.Resize, new Event());
			click.y = 2;
			map.notifyListeners(SWT.MouseDown, click);
			drag.y = map.getSize().y;
			map.notifyListeners(SWT.MouseMove, drag);
			map.notifyListeners(SWT.MouseUp, click);
			int realMax = Math.max(0, text.getLineCount() * text.getLineHeight() - text.getClientArea().height);
			assertTrue(text.getTopPixel() > realMax);
			// the highlight is drawn below the preview of the document, not clipped away
			Minimap minimap = editor.getMinimap();
			int[] past = minimap.highlight();
			double previewScale = Math.min(3.0, map.getSize().y / (double)text.getLineCount());
			assertEquals((int)Math.round(text.getLineCount() * previewScale), past[0], 1);
			assertTrue(past[1] > past[0] + 1);
			assertTrue(past[1] <= map.getSize().y);
			// the ruler's marks sit where the map would show their line
			text.setTopIndex(5);
			int[] highlight = minimap.highlight();
			assertEquals(minimap.lineY(5), highlight[0], 1);
			OverviewRuler ruler = new OverviewRuler(editor.getFrame(), text, theme, line -> {});
			ruler.setMinimap(minimap);
			assertEquals(minimap.lineY(29), ruler.markY(30), 1);
			shell.dispose();
		} finally {
			display.dispose();
		}
	}
}
