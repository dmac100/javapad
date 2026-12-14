package javapad.plugin;

// One independent feature of the IDE. A plugin registers views, commands and
// editor contributions with the core (Ide) when it starts, and removes them
// again when it stops, so features can be enabled and disabled independently.
public interface Plugin {
	String id();

	void start(Ide ide);

	default void stop() {
	}
}
