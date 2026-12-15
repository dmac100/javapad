package javapad.feature.chat;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.Properties;

// What the AI chat needs to know to reach its AIs: the multipass VM they run in, the commands that start them there,
// and which AI to start with. Saved as properties in ~/.javapad/chat.properties; the defaults are the settings the
// chat has always used, so a missing or unreadable file changes nothing.
public class ChatSettings {
	static final File PREFERENCE = new File(System.getProperty("user.home"), ".javapad/chat.properties");
	static final String DEFAULT_MACHINE = "claude";
	static final String DEFAULT_COMMAND = "multipass";
	static final String DEFAULT_CLAUDE_COMMAND = "claude";
	static final String DEFAULT_OPENCODE_COMMAND = "~/.opencode/bin/opencode";
	static final String DEFAULT_PERMISSION_MODE = "auto";
	// the values of Claude Code's --permission-mode; "auto" lets it work without being asked at every step
	static final String[] PERMISSION_MODES = {"default", "acceptEdits", "plan", "auto", "bypassPermissions"};

	// the multipass instance both AIs run in
	public String machine = DEFAULT_MACHINE;
	// the multipass executable on this machine: a name on the PATH or a full path
	public String command = DEFAULT_COMMAND;
	// the AI the dropdown starts on
	public Assistant assistant = Assistant.CLAUDE;
	// the Claude Code command inside the VM: a name on its PATH or a full path there
	public String claudeCommand = DEFAULT_CLAUDE_COMMAND;
	// how Claude Code treats permissions (--permission-mode)
	public String permissionMode = DEFAULT_PERMISSION_MODE;
	// the OpenCode command inside the VM: a name on its PATH or a full path there ("run" is added to it)
	public String opencodeCommand = DEFAULT_OPENCODE_COMMAND;
	// whether OpenCode approves its actions without being asked (--auto)
	public boolean opencodeAuto = true;

	static ChatSettings loadPreference() {
		return load(PREFERENCE);
	}

	void savePreference() {
		save(PREFERENCE);
	}

	// the saved settings in file, or the defaults for whichever of them the file does not (or cannot) supply
	static ChatSettings load(File file) {
		ChatSettings settings = new ChatSettings();
		Properties props = new Properties();
		try(InputStream in = Files.newInputStream(file.toPath())) {
			props.load(in);
		} catch(Exception e) {
			// no saved preferences yet, or they cannot be read: use the defaults
			return settings;
		}
		settings.machine = value(props, "machine", settings.machine);
		settings.command = value(props, "command", settings.command);
		settings.claudeCommand = value(props, "claudeCommand", settings.claudeCommand);
		settings.permissionMode = value(props, "permissionMode", settings.permissionMode);
		settings.opencodeCommand = value(props, "opencodeCommand", settings.opencodeCommand);
		Assistant chosen = Assistant.withName(props.getProperty("assistant"));
		if(chosen != null) {
			settings.assistant = chosen;
		}
		String auto = props.getProperty("opencodeAuto");
		if(auto != null) {
			settings.opencodeAuto = !auto.trim().equalsIgnoreCase("false");
		}
		return settings;
	}

	static String value(Properties props, String key, String fallback) {
		String found = props.getProperty(key);
		return found == null || found.trim().isEmpty() ? fallback : found.trim();
	}

	void save(File file) {
		Properties props = new Properties();
		props.setProperty("machine", machine);
		props.setProperty("command", command);
		props.setProperty("assistant", assistant.name());
		props.setProperty("claudeCommand", claudeCommand);
		props.setProperty("permissionMode", permissionMode);
		props.setProperty("opencodeCommand", opencodeCommand);
		props.setProperty("opencodeAuto", String.valueOf(opencodeAuto));
		try {
			File parent = file.getAbsoluteFile().getParentFile();
			if(parent != null) {
				parent.mkdirs();
			}
			try(OutputStream out = Files.newOutputStream(file.toPath())) {
				props.store(out, null);
			}
		} catch(Exception e) {
			// the preferences are optional: the settings simply are not remembered when the file cannot be written
		}
	}

	// whether prompts still go to the same VM with the same commands, so that the conversations kept for the AIs
	// (their sessions in that VM) are still usable; the AI and the permission choices do not affect that
	boolean sameConnection(ChatSettings other) {
		return machine.equals(other.machine)
			&& command.equals(other.command)
			&& claudeCommand.equals(other.claudeCommand)
			&& opencodeCommand.equals(other.opencodeCommand);
	}

	// what is wrong with these settings, in words for the preferences dialog, or null when they can be used
	String validate() {
		if(blank(machine) || hasWhitespace(machine)) {
			return "Enter the Multipass VM name (one word, no spaces).";
		}
		if(blank(command)) {
			return "Enter the multipass command.";
		}
		if(blank(claudeCommand) || hasWhitespace(claudeCommand)) {
			return "Enter the Claude Code command in the VM (a name or a path, no spaces).";
		}
		if(blank(opencodeCommand) || hasWhitespace(opencodeCommand)) {
			return "Enter the OpenCode command in the VM (a name or a path, no spaces).";
		}
		boolean known = false;
		for(String mode : PERMISSION_MODES) {
			if(mode.equals(permissionMode)) {
				known = true;
			}
		}
		if(!known) {
			return "Choose a Claude permission mode.";
		}
		return null;
	}

	static boolean blank(String text) {
		return text == null || text.trim().isEmpty();
	}

	static boolean hasWhitespace(String text) {
		for(int i = 0; i < text.length(); i++) {
			if(Character.isWhitespace(text.charAt(i)) || Character.isSpaceChar(text.charAt(i))) {
				return true;
			}
		}
		return false;
	}
}
