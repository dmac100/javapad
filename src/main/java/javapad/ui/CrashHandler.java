package javapad.ui;

import javapad.ui.dialog.ExceptionDialog;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.function.Consumer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

// Keeps JavaPad running after an exception nobody caught, whether it comes from an event handler or a worker thread:
// the stack trace goes to stderr and is shown in a dialog.
public class CrashHandler {
	// an error that comes straight back after its dialog closes (from painting, say) is only logged for this long
	static final long QUIET_MILLIS = 3000;

	private final Display display;
	private final Consumer<Throwable> shower;
	private Shell parent;
	private volatile boolean showing;
	private String lastSignature = "";
	private long lastClosed;

	public CrashHandler(Display display) {
		this.display = display;
		this.shower = null;
	}

	// for the tests: what to do instead of opening the dialog
	CrashHandler(Consumer<Throwable> shower) {
		this.display = null;
		this.shower = shower;
	}

	public void install() {
		display.setRuntimeExceptionHandler(e -> report(e));
		display.setErrorHandler(e -> report(e));
		Thread.setDefaultUncaughtExceptionHandler((thread, e) -> report(e));
	}

	public void setParent(Shell shell) {
		parent = shell;
	}

	// Safe to call from any thread. The dialog opens later, not inside the failing event.
	public void report(Throwable e) {
		e.printStackTrace();
		if(display == null) {
			show(e);
		} else if(!display.isDisposed()) {
			display.asyncExec(() -> show(e));
		}
	}

	void show(Throwable e) {
		String signature = signature(e);
		// one dialog at a time: whatever fails while it is open is in the log
		if(showing || signature.equals(lastSignature) && System.currentTimeMillis() - lastClosed < QUIET_MILLIS) {
			return;
		}
		showing = true;
		try {
			if(shower != null) {
				shower.accept(e);
			} else {
				dialog(e).open();
			}
		} catch(Throwable again) {
			// the dialog itself failed: the log is all there is
			again.printStackTrace();
		} finally {
			showing = false;
			lastSignature = signature;
			lastClosed = System.currentTimeMillis();
		}
	}

	public ExceptionDialog dialog(Throwable e) {
		Shell owner = parent == null || parent.isDisposed() ? null : parent;
		// closing the main window asks about unsaved files first
		return new ExceptionDialog(owner, display, e.toString(), trace(e), () -> {
			if(parent != null && !parent.isDisposed()) {
				parent.close();
			}
		});
	}

	static String signature(Throwable e) {
		StackTraceElement[] stack = e.getStackTrace();
		return e.getClass().getName() + (stack.length > 0 ? " " + stack[0] : "");
	}

	static String trace(Throwable e) {
		StringWriter out = new StringWriter();
		e.printStackTrace(new PrintWriter(out, true));
		return out.toString();
	}
}
