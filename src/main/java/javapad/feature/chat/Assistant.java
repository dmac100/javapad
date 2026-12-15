package javapad.feature.chat;

// The chat AIs that can be used from the pane. Both run in the configured multipass virtual machine.
public enum Assistant {
	CLAUDE("Claude Code", "claude"),
	OPENCODE("OpenCode", "opencode");

	public final String label;
	public final String cli;

	Assistant(String label, String cli) {
		this.label = label;
		this.cli = cli;
	}

	// the choice shown in a dropdown, defaulting to Claude Code for an unknown label
	static Assistant withLabel(String label) {
		for(Assistant a : values()) {
			if(a.label.equals(label)) {
				return a;
			}
		}
		return CLAUDE;
	}

	// the AI of a saved setting (its enum name), or null for an unknown one so that the default is kept
	static Assistant withName(String name) {
		if(name == null) {
			return null;
		}
		for(Assistant a : values()) {
			if(a.name().equalsIgnoreCase(name.trim())) {
				return a;
			}
		}
		return null;
	}
}
