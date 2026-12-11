package javapad.ui.editor;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import javapad.ui.Theme;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

// Exercises the editor's mouse and keyboard listeners under Xvfb.
public class MultiCursorTest {
	private static Display display;
	private Shell shell;
	private CodeEditor editor;
	private StyledText text;

	@BeforeClass
	public static void openDisplay() {
		assumeTrue(System.getenv("DISPLAY") != null);
		display = new Display();
	}

	@Before
	public void open() {
		shell = new Shell(display);
		shell.setLayout(new FillLayout());
		editor = new CodeEditor(shell, new Theme(display), true);
		text = editor.getControl();
		shell.setSize(640, 320);
		shell.open();
	}

	@After
	public void close() {
		shell.dispose();
	}

	@AfterClass
	public static void closeDisplay() {
		if(display != null) {
			display.dispose();
		}
	}

	private void click(int offset) {
		Point location = text.getLocationAtOffset(offset);
		Event e = new Event();
		e.button = 1;
		e.count = 1;
		e.x = location.x;
		e.y = location.y + text.getLineHeight() / 2;
		e.stateMask = SWT.CTRL;
		text.notifyListeners(SWT.MouseDown, e);
		text.notifyListeners(SWT.MouseUp, e);
	}

	private void key(int key, char character, int modifiers) {
		Event e = new Event();
		e.keyCode = key;
		e.character = character;
		e.stateMask = modifiers;
		text.notifyListeners(SWT.KeyDown, e);
		text.notifyListeners(SWT.KeyUp, e);
	}

	@Test
	public void clickMoveSelectReplaceUndoAndEscape() {
		editor.setContent("one two\nred six");
		click(8);
		click(8);
		assertArrayEquals(new int[] {0, 0, 8, 0}, text.getSelectionRanges());
		key(SWT.ARROW_RIGHT, '\0', SWT.CTRL);
		key(SWT.ARROW_RIGHT, '\0', SWT.SHIFT);
		key('x', 'x', 0);
		assertEquals("onextwo\nredxsix", text.getText());
		editor.undo();
		assertEquals("one two\nred six", text.getText());
		editor.redo();
		assertArrayEquals(new int[] {4, 0, 12, 0}, text.getSelectionRanges());
		key(SWT.ESC, SWT.ESC, 0);
		key('!', '!', 0);
		assertEquals("onex!two\nredxsix", text.getText());
	}

	@Test
	public void arrowsDeletionAndReadOnly() {
		editor.setContent("abcd\nABCD\n0123");
		text.setSelection(1);
		click(3);
		key(SWT.ARROW_DOWN, '\0', 0);
		key(SWT.ARROW_LEFT, '\0', 0);
		assertArrayEquals(new int[] {5, 0, 7, 0}, text.getSelectionRanges());
		key('d', (char)4, SWT.CTRL);
		assertEquals("abcd\n0123", text.getText());
		key('z', (char)26, SWT.CTRL);
		assertArrayEquals(new int[] {5, 0, 7, 0}, text.getSelectionRanges());
		editor.setReadOnly();
		key('d', (char)4, SWT.CTRL);
		key('x', 'x', 0);
		key(SWT.BS, SWT.BS, 0);
		assertEquals("abcd\nABCD\n0123", text.getText());
	}

	@Test
	public void ctrlDDeletesEverySelectedLine() {
		editor.setContent("one\ntwo\nthree\nfour");
		// from the middle of the second line to the middle of the fourth
		text.setSelection(text.getOffsetAtLine(1) + 1, text.getOffsetAtLine(3) + 2);
		key('d', (char)4, SWT.CTRL);
		assertEquals("one\n", text.getText());
		key('z', (char)26, SWT.CTRL);
		assertEquals("one\ntwo\nthree\nfour", text.getText());
	}

	@Test
	public void addCursorsAboveAndBelowEachCurrentCursor() {
		editor.setContent("abc\r\ndef\r\nghi\r\njkl");
		text.setSelection(6);
		key(SWT.ARROW_UP, '\0', SWT.CTRL | SWT.SHIFT);
		assertArrayEquals(new int[] {1, 0, 6, 0}, text.getSelectionRanges());
		click(13);
		key(SWT.ARROW_DOWN, '\0', SWT.CTRL | SWT.SHIFT);
		assertArrayEquals(new int[] {1, 0, 6, 0, 11, 0, 13, 0, 18, 0}, text.getSelectionRanges());
		key('x', 'x', 0);
		assertEquals("axbc\r\ndxef\r\ngxhix\r\njklx", text.getText());
		key(SWT.ESC, SWT.ESC, 0);
		assertEquals(2, text.getSelectionRanges().length);
	}

	@Test
	public void addCursorUsesVisualColumnAndStopsAtDocumentEdges() {
		editor.setContent("\tfoo\n    foo\nx");
		text.setSelection(1);
		key(SWT.ARROW_UP, '\0', SWT.CTRL | SWT.SHIFT);
		for(int i = 0; i < 3; i++) {
			key(SWT.ARROW_DOWN, '\0', SWT.CTRL | SWT.SHIFT);
		}
		assertArrayEquals(new int[] {1, 0, 9, 0, 14, 0}, text.getSelectionRanges());
	}

	@Test
	public void repeatedBackspaceKeepsAllCursorsForTypingAndUndo() {
		editor.setContent("abc\r\ndef\r\nghi");
		text.setSelection(3);
		click(8);
		click(13);
		key(SWT.BS, SWT.BS, 0);
		assertEquals("ab\r\nde\r\ngh", text.getText());
		key(SWT.BS, SWT.BS, 0);
		assertEquals("a\r\nd\r\ng", text.getText());
		key('x', 'x', 0);
		assertEquals("ax\r\ndx\r\ngx", text.getText());
		editor.undo();
		editor.undo();
		assertEquals("ab\r\nde\r\ngh", text.getText());
		assertArrayEquals(new int[] {2, 0, 6, 0, 10, 0}, text.getSelectionRanges());
	}

	@Test
	public void overlappingWordDeletionsOnlyRemoveTheirUnion() {
		editor.setContent("one hello");
		text.setSelection(6);
		click(8);
		key(SWT.BS, SWT.BS, SWT.CTRL);
		assertEquals("one o", text.getText());
		editor.undo();
		assertEquals("one hello", text.getText());
		assertArrayEquals(new int[] {6, 0, 8, 0}, text.getSelectionRanges());
	}

	@Test
	public void enterIndentsEachCursorAndUndoRestoresBoth() {
		editor.setContent("if(x) {\r\n\tcall();");
		text.setSelection(7);
		click(text.getCharCount());
		key(SWT.CR, SWT.CR, 0);
		assertEquals("if(x) {\r\n\t\r\n\tcall();\r\n\t", text.getText());
		editor.undo();
		assertEquals("if(x) {\r\n\tcall();", text.getText());
		assertArrayEquals(new int[] {7, 0, 17, 0}, text.getSelectionRanges());
	}
}
