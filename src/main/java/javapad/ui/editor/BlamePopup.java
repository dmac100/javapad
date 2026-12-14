package javapad.ui.editor;

import javapad.ui.Theme;

import javapad.feature.git.engine.Blame;
import javapad.feature.git.engine.Commit;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;

// The details of a commit next to its blame block, with links to show it. It stays open while the mouse is on the
// block or on the popup. It never takes the keyboard focus from the editor.
class BlamePopup {
	private static final int SHOW_DELAY = 350;
	// long enough to cross from the block to the popup
	private static final int HIDE_DELAY = 400;
	private static final int WIDTH = 460;
	private static final int MESSAGE_HEIGHT = 220;

	private final StyledText text;
	private final Theme theme;
	private final CodeEditor.BlameSource source;
	private final Display display;
	private final Listener watcher = e -> watch(e.type, e.widget instanceof Control ? (Control)e.widget : null);
	private final int[] watched = {SWT.MouseDown, SWT.MouseWheel, SWT.KeyDown, SWT.MouseEnter, SWT.MouseMove, SWT.MouseExit};
	private final Runnable hide = () -> close();
	private Shell shell;
	private Font bold;
	// the commit the popup shows, and the one it is about to show
	private Blame.Origin shown;
	private Blame.Origin wanted;
	private Point wantedAt;
	private boolean hiding;
	private final Runnable show = () -> open();

	BlamePopup(StyledText text, Theme theme, CodeEditor.BlameSource source) {
		this.text = text;
		this.theme = theme;
		this.source = source;
		this.display = text.getDisplay();
		text.addListener(SWT.Dispose, e -> close());
	}

	// the mouse is on the block of a commit; at: where the popup would go, in display coordinates
	void hover(Blame.Origin origin, Point at) {
		if(shown == origin) {
			stay();
			wanted = null;
			display.timerExec(-1, show);
			return;
		}
		if(wanted != origin) {
			wanted = origin;
			// an open popup is given the time to be reached before another replaces it
			display.timerExec(shell == null ? SHOW_DELAY : HIDE_DELAY, show);
		}
		wantedAt = at;
	}

	// the mouse is on no block
	void leave() {
		wanted = null;
		display.timerExec(-1, show);
		if(shell != null && !hiding) {
			hiding = true;
			display.timerExec(HIDE_DELAY, hide);
		}
	}

	// keeps the popup open
	private void stay() {
		hiding = false;
		display.timerExec(-1, hide);
	}

	void close() {
		wanted = null;
		shown = null;
		hiding = false;
		if(!display.isDisposed()) {
			display.timerExec(-1, show);
			display.timerExec(-1, hide);
		}
		if(shell != null) {
			for(int type : watched) {
				display.removeFilter(type, watcher);
			}
			Shell old = shell;
			shell = null;
			old.dispose();
			bold.dispose();
		}
	}

	private boolean inside(Control c) {
		return c != null && !c.isDisposed() && shell != null && c.getShell() == shell;
	}

	private void watch(int type, Control c) {
		if(shell == null) {
			return;
		}
		if(inside(c)) {
			if(type == SWT.MouseEnter || type == SWT.MouseMove) {
				stay();
				wanted = null;
				display.timerExec(-1, show);
			} else if(type == SWT.MouseExit) {
				// moving between the parts of the popup is followed at once by an enter, which cancels this
				leave();
			}
		} else if(type == SWT.MouseDown || type == SWT.MouseWheel || type == SWT.KeyDown) {
			close();
		}
	}

	private void open() {
		Blame.Origin origin = wanted;
		Point at = wantedAt;
		close();
		if(origin == null || text.isDisposed() || text.getShell() != display.getActiveShell()) {
			return;
		}
		shown = origin;
		shell = new Shell(text.getShell(), SWT.ON_TOP | SWT.TOOL | SWT.NO_TRIM);
		GridLayout outer = new GridLayout(1, false);
		outer.marginWidth = 1;
		outer.marginHeight = 1;
		shell.setLayout(outer);
		// shows as a one pixel border around the panel
		shell.setBackground(theme.gutter);
		Composite panel = new Composite(shell, SWT.NONE);
		panel.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
		GridLayout layout = new GridLayout(2, false);
		layout.marginWidth = 10;
		layout.marginHeight = 8;
		layout.horizontalSpacing = 16;
		panel.setLayout(layout);
		panel.setBackground(theme.background);
		FontData[] fd = text.getShell().getFont().getFontData();
		for(FontData d : fd) {
			d.setStyle(SWT.BOLD);
		}
		bold = new Font(display, fd);
		label(panel, "Commit " + origin.shortHash()).setFont(bold);
		label(panel, origin.author + (origin.email.isEmpty() ? "" : " <" + origin.email + ">"));
		label(panel, origin.date());
		StyledText message = new StyledText(panel, SWT.MULTI | SWT.WRAP | SWT.READ_ONLY | SWT.V_SCROLL);
		message.setBackground(theme.background);
		message.setForeground(theme.foreground);
		message.setAlwaysShowScrollBars(false);
		message.setCaret(null);
		message.setText(origin.summary);
		GridData messageData = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
		messageData.widthHint = WIDTH;
		messageData.verticalIndent = 6;
		message.setLayoutData(messageData);
		link(panel, "Show Commit", () -> source.showCommit(origin));
		link(panel, "Show in History", () -> source.showInHistory(origin));
		for(int type : watched) {
			display.addFilter(type, watcher);
		}
		place(at, message);
		shell.setVisible(true);
		// blame has only the first line of the message, so the rest is read now
		Shell mine = shell;
		source.details(origin, commit -> {
			if(shell == mine && !mine.isDisposed() && commit != null && !commit.body.isEmpty()) {
				message.setText(full(commit));
				place(at, message);
			}
		});
	}

	static String full(Commit c) {
		return c.subject + "\n\n" + c.body;
	}

	// sizes the popup to its message (up to a limit) and keeps it on the screen
	private void place(Point at, StyledText message) {
		GridData data = (GridData)message.getLayoutData();
		data.heightHint = Math.min(MESSAGE_HEIGHT, message.computeSize(WIDTH, SWT.DEFAULT).y);
		shell.layout(true, true);
		Point size = shell.computeSize(SWT.DEFAULT, SWT.DEFAULT);
		Rectangle screen = text.getMonitor().getClientArea();
		int x = Math.max(screen.x, Math.min(at.x, screen.x + screen.width - size.x));
		int y = Math.max(screen.y, Math.min(at.y, screen.y + screen.height - size.y));
		shell.setBounds(x, y, size.x, size.y);
	}

	private Label label(Composite parent, String value) {
		Label label = new Label(parent, SWT.NONE);
		label.setText(value.replace("&", "&&"));
		label.setBackground(theme.background);
		label.setForeground(theme.foreground);
		label.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
		return label;
	}

	private void link(Composite parent, String value, Runnable action) {
		Link link = new Link(parent, SWT.NONE);
		link.setText("<a>" + value + "</a>");
		link.setBackground(theme.background);
		link.setLinkForeground(theme.branch);
		GridData data = new GridData(SWT.LEFT, SWT.CENTER, false, false);
		data.verticalIndent = 6;
		link.setLayoutData(data);
		// after the click is done with, as it disposes the link
		link.addListener(SWT.Selection, e -> display.asyncExec(() -> {
			close();
			if(!text.isDisposed()) {
				action.run();
			}
		}));
	}
}
