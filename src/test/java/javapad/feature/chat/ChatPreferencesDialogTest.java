package javapad.feature.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ChatPreferencesDialogTest {
	@Test
	public void aProblemIsSentToThePanelHoldingTheField() {
		ChatSettings s = new ChatSettings();
		s.machine = "my vm";
		assertEquals(0, ChatPreferencesDialog.panelForProblem(s));
		s.machine = "work";
		s.command = "";
		assertEquals(0, ChatPreferencesDialog.panelForProblem(s));
		s.command = "multipass";
		s.claudeCommand = "my claude";
		assertEquals(1, ChatPreferencesDialog.panelForProblem(s));
		s.claudeCommand = "claude";
		s.permissionMode = "whatever";
		assertEquals(1, ChatPreferencesDialog.panelForProblem(s));
		s.permissionMode = "auto";
		s.opencodeCommand = "";
		assertEquals(2, ChatPreferencesDialog.panelForProblem(s));
	}
}
