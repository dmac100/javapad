package javapad.feature.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ChatSettingsTest {
	@Rule
	public TemporaryFolder temp = new TemporaryFolder();

	@Test
	public void theDefaultsAreTheSettingsTheChatHasAlwaysUsed() {
		ChatSettings s = new ChatSettings();
		assertEquals("claude", s.machine);
		assertEquals("multipass", s.command);
		assertEquals(Assistant.CLAUDE, s.assistant);
		assertEquals("claude", s.claudeCommand);
		assertEquals("auto", s.permissionMode);
		assertEquals("~/.opencode/bin/opencode", s.opencodeCommand);
		assertTrue(s.opencodeAuto);
		assertNull(s.validate());
	}

	@Test
	public void savedSettingsSurviveALoad() throws Exception {
		File file = temp.newFile("chat.properties");
		ChatSettings s = new ChatSettings();
		s.machine = "work";
		s.command = "/usr/local/bin/multipass";
		s.assistant = Assistant.OPENCODE;
		s.claudeCommand = "/opt/claude-code";
		s.permissionMode = "plan";
		s.opencodeCommand = "opencode";
		s.opencodeAuto = false;
		s.save(file);
		ChatSettings loaded = ChatSettings.load(file);
		assertEquals("work", loaded.machine);
		assertEquals("/usr/local/bin/multipass", loaded.command);
		assertEquals(Assistant.OPENCODE, loaded.assistant);
		assertEquals("/opt/claude-code", loaded.claudeCommand);
		assertEquals("plan", loaded.permissionMode);
		assertEquals("opencode", loaded.opencodeCommand);
		assertFalse(loaded.opencodeAuto);
	}

	@Test
	public void savingCreatesTheFolderForThePreferences() throws Exception {
		File file = new File(temp.getRoot(), "sub/chat.properties");
		ChatSettings s = new ChatSettings();
		s.machine = "work";
		s.save(file);
		assertTrue(file.isFile());
		assertEquals("work", ChatSettings.load(file).machine);
	}

	@Test
	public void aMissingOrPartialFileFallsBackToTheDefaults() throws Exception {
		ChatSettings missing = ChatSettings.load(new File(temp.getRoot(), "nope.properties"));
		assertEquals("claude", missing.machine);
		assertEquals(Assistant.CLAUDE, missing.assistant);
		File file = temp.newFile("chat.properties");
		Files.writeString(file.toPath(), "machine=work\nassistant=OPENCODE\n");
		ChatSettings partial = ChatSettings.load(file);
		assertEquals("work", partial.machine);
		assertEquals(Assistant.OPENCODE, partial.assistant);
		assertEquals("multipass", partial.command);
		assertEquals("auto", partial.permissionMode);
		assertTrue(partial.opencodeAuto);
	}

	@Test
	public void unusableSettingsAreRejected() {
		ChatSettings s = new ChatSettings();
		s.machine = " ";
		assertNotNull(s.validate());
		s.machine = "my vm";
		assertNotNull(s.validate());
		s.machine = "work";
		s.command = "";
		assertNotNull(s.validate());
		s.command = "multipass";
		s.claudeCommand = "my claude";
		assertNotNull(s.validate());
		s.claudeCommand = "claude";
		s.opencodeCommand = " ";
		assertNotNull(s.validate());
		s.opencodeCommand = "opencode";
		s.permissionMode = "whatever";
		assertNotNull(s.validate());
		s.permissionMode = "plan";
		assertNull(s.validate());
	}

	@Test
	public void onlyTheConnectionDecidesWhetherTheSessionsStillFit() {
		ChatSettings s = new ChatSettings();
		ChatSettings other = new ChatSettings();
		other.assistant = Assistant.OPENCODE;
		other.permissionMode = "plan";
		other.opencodeAuto = false;
		assertTrue(s.sameConnection(other));
		other.machine = "work";
		assertFalse(s.sameConnection(other));
		other.machine = "claude";
		other.claudeCommand = "/opt/claude-code";
		assertFalse(s.sameConnection(other));
		other.claudeCommand = "claude";
		other.opencodeCommand = "~/bin/opencode";
		assertFalse(s.sameConnection(other));
		other.opencodeCommand = "~/.opencode/bin/opencode";
		other.command = "/snap/bin/multipass";
		assertFalse(s.sameConnection(other));
	}

	@Test
	public void savedAssistantNamesAreReadBack() {
		assertEquals(Assistant.CLAUDE, Assistant.withName("CLAUDE"));
		assertEquals(Assistant.OPENCODE, Assistant.withName("opencode"));
		assertNull(Assistant.withName("nope"));
		assertNull(Assistant.withName(null));
	}
}
