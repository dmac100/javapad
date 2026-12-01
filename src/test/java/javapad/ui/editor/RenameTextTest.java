package javapad.ui.editor;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

// The names the inline rename accepts, apart from the widget.
public class RenameTextTest {
	@Test
	public void onlyIdentifiersAreAccepted() {
		assertTrue(CodeEditor.canUseName("total"));
		assertTrue(CodeEditor.canUseName("count2"));
		assertTrue(!CodeEditor.canUseName(""));
		assertTrue(!CodeEditor.canUseName("class"));
		assertTrue(!CodeEditor.canUseName("not a name"));
		assertTrue(!CodeEditor.canUseName("2count"));
	}
}
