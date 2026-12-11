package javapad.ui.editor;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import javapad.ui.Theme;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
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
			Minimap minimap = editor.getMinimap();
			// a click scrolls the row under the pointer to the top, not to the middle
			text.setTopIndex(0);
			click.y = map.getSize().y / 2;
			int clickedRow = minimap.rowAt(click.y);
			map.notifyListeners(SWT.MouseDown, click);
			assertEquals(clickedRow, text.getTopIndex());
			assertEquals(clickedRow * text.getLineHeight(), text.getTopPixel());
			text.setTopIndex(1980);
			clickedRow = minimap.rowAt(click.y);
			map.notifyListeners(SWT.MouseDown, click);
			assertEquals(clickedRow, text.getTopIndex());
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

	@Test
	public void scrollWheelOverTheMinimapScrollsTheEditor() {
		assumeTrue(System.getenv("DISPLAY") != null);
		Display display = new Display();
		try {
			Shell shell = new Shell(display);
			shell.setSize(700, 300);
			shell.setLayout(new FillLayout());
			Theme theme = new Theme(display);
			CodeEditor editor = new CodeEditor(shell, theme, true);
			editor.setContent("int value;\n".repeat(200));
			editor.showMinimap(true);
			shell.open();
			while(display.readAndDispatch()) {
				// let the editor lay out
			}
			StyledText text = editor.getControl();
			Control[] children = editor.getFrame().getChildren();
			Control map = children[children.length - 1];
			text.setTopIndex(50);
			int before = text.getTopPixel();
			int step = LineScroll.LINES * text.getLineHeight();
			Event wheel = new Event();
			wheel.count = -1;
			map.notifyListeners(SWT.MouseWheel, wheel);
			assertEquals(before + step, text.getTopPixel());
			wheel.count = 1;
			map.notifyListeners(SWT.MouseWheel, wheel);
			assertEquals(before, text.getTopPixel());
			shell.dispose();
		} finally {
			display.dispose();
		}
	}

	@Test
	public void paintsPastTheEndOfALongFileWithoutLeavingThePreview() {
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
			while(display.readAndDispatch()) {
				// let the editor lay out
			}
			StyledText text = editor.getControl();
			Control[] children = editor.getFrame().getChildren();
			Control map = children[children.length - 1];
			Event click = new Event();
			click.button = 1;
			click.y = 2;
			map.notifyListeners(SWT.MouseDown, click);
			Event drag = new Event();
			drag.stateMask = SWT.BUTTON1;
			drag.y = map.getSize().y;
			map.notifyListeners(SWT.MouseMove, drag);
			map.notifyListeners(SWT.MouseUp, click);
			while(display.readAndDispatch()) {
				// settle on the past-the-end position
			}
			int realMax = Math.max(0, text.getLineCount() * text.getLineHeight() - text.getClientArea().height);
			assertTrue(text.getTopPixel() > realMax);
			// The file is longer than the map's 400-row window and the view is past
			// the end. Painting used to read past the bottom of the cached preview.
			Image image = new Image(display, map.getSize().x, map.getSize().y);
			GC gc = new GC(image);
			Event paint = new Event();
			paint.gc = gc;
			try {
				map.notifyListeners(SWT.Paint, paint);
			} finally {
				gc.dispose();
				image.dispose();
			}
			shell.dispose();
		} finally {
			display.dispose();
		}
	}

	@Test
	public void wrappedLinesShareTheirRowsWithTheMapAndRuler() {
		assumeTrue(System.getenv("DISPLAY") != null);
		Display display = new Display();
		try {
			Shell shell = new Shell(display);
			shell.setSize(500, 320);
			shell.setLayout(new FillLayout());
			Theme theme = new Theme(display);
			CodeEditor editor = new CodeEditor(shell, theme, true);
			StringBuilder content = new StringBuilder();
			content.append("int a = ").append("1 + ".repeat(120)).append("0;\n");
			content.append("int b = ").append("1 + ".repeat(60)).append("0;\n");
			content.append("int c;\n");
			editor.setContent(content.toString());
			editor.showMinimap(true);
			editor.setWordWrap(true);
			shell.open();
			while(display.readAndDispatch()) {
				// let the editor lay out its wrapped lines
			}
			StyledText text = editor.getControl();
			VisualLines visual = new VisualLines(text);
			assertTrue(visual.totalRows() > text.getLineCount());
			assertTrue(visual.rowsInLine(0) > 1);
			assertEquals(visual.rowsInLine(0), visual.rowOfLine(1));
			assertEquals(1, visual.lineAtRow(visual.rowOfLine(1)));
			// the row starts split the line into the same rows the geometry counts
			int[] starts = visual.rowStarts(0);
			assertEquals(visual.rowsInLine(0) + 1, starts.length);
			assertEquals(0, starts[0]);
			assertEquals(text.getLine(0).length(), starts[starts.length - 1]);
			StringBuilder joined = new StringBuilder();
			for(int i = 0; i < starts.length - 1; i++) {
				joined.append(text.getLine(0), starts[i], starts[i + 1]);
			}
			assertEquals(text.getLine(0), joined.toString());
			Minimap minimap = editor.getMinimap();
			assertEquals(visual.totalRows(), minimap.rowsIn(0, visual.totalRows()).size());
			assertTrue(minimap.lineY(1) > minimap.lineY(0));
			Shell rulerShell = new Shell(display);
			rulerShell.setLayout(new FillLayout());
			OverviewRuler ruler = new OverviewRuler(rulerShell, text, theme, visual, line -> {});
			rulerShell.setSize(20, 300);
			rulerShell.open();
			while(display.readAndDispatch()) {
				// let the ruler get its size
			}
			ruler.setMinimap(minimap);
			assertEquals(minimap.lineY(1), ruler.markY(2), 1);
			// without the map the ruler still places marks by visual rows, not lines
			ruler.setMinimap(null);
			assertTrue(ruler.markY(2) > ruler.markY(1));
			assertTrue(ruler.markY(3) > ruler.markY(2));
			rulerShell.dispose();
			shell.dispose();
		} finally {
			display.dispose();
		}
	}
}
