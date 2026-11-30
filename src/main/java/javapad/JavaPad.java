package javapad;

import java.io.File;

import org.eclipse.swt.widgets.Display;

import javapad.ui.CrashHandler;
import javapad.ui.MainWindow;

public class JavaPad {
	public static void main(String[] args) {
		Display display = new Display();
		CrashHandler crashes = new CrashHandler(display);
		crashes.install();
		MainWindow window = new MainWindow(display);
		crashes.setParent(window.getShell());
		window.getShell().open();
		if(args.length > 0) {
			try {
				window.openProject(new File(args[0]));
			} catch(RuntimeException | Error e) {
				crashes.report(e);
			}
		}
		display.asyncExec(() -> window.automate());
		while(!window.getShell().isDisposed()) {
			try {
				if(!display.readAndDispatch()) {
					display.sleep();
				}
			} catch(RuntimeException | Error e) {
				// anything the display's handlers did not take
				crashes.report(e);
			}
		}
		display.dispose();
	}
}
