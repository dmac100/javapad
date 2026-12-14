package javapad.plugin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public class CommandsTest {
	@Test
	public void menuCommandIsInThePaletteByItsMenuPath() throws Exception {
		Commands commands = new Commands();
		AtomicInteger runs = new AtomicInteger();
		AutoCloseable handle = commands.register(new CommandSpec("test.run", "Run Tests").menu("Run", 90).action(runs::incrementAndGet));
		assertEquals(1, commands.forMenu("Run").size());
		assertFalse(commands.palette().find("Run > Run Tests", 10).isEmpty());
		commands.palette().run("Run > Run Tests");
		assertEquals(1, runs.get());
		handle.close();
		assertTrue(commands.forMenu("Run").isEmpty());
		assertTrue(commands.palette().find("Run > Run Tests", 10).isEmpty());
	}

	@Test
	public void checkedCommandFlipsItsState() {
		Commands commands = new Commands();
		AtomicBoolean on = new AtomicBoolean();
		commands.register(new CommandSpec("test.toggle", "Toggle").menu("View", 10).check(on::get, v -> on.set(v)));
		commands.palette().run("View > Toggle");
		assertTrue(on.get());
		commands.palette().run("View > Toggle");
		assertFalse(on.get());
	}

	@Test
	public void paletteOnlyCommandUsesItsOwnLabel() {
		Commands commands = new Commands();
		AtomicInteger runs = new AtomicInteger();
		commands.register(new CommandSpec("test.cursors", "Add Cursors Above").palette("Edit > Add Cursors Above").action(runs::incrementAndGet));
		assertTrue(commands.forMenu("Edit").isEmpty());
		commands.palette().run("Edit > Add Cursors Above");
		assertEquals(1, runs.get());
	}

	@Test
	public void dynamicProvidersAddToADialogList() {
		Commands commands = new Commands();
		commands.addDynamicProvider(list -> list.add("Git > Switch to > main", () -> {
		}));
		javapad.ui.dialog.CommandList dialog = new javapad.ui.dialog.CommandList();
		commands.addDynamic(dialog);
		assertFalse(dialog.find("Switch to > main", 10).isEmpty());
	}
}
