package javapad.ui;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Display;

// Toolbar icons, drawn in code so they need no resource files and look right on light and dark themes
public class Icons {
	// Every toolbar icon by name; the int constants below are their ordinals, kept for callers that still pass ints.
	public enum Icon {
		FOLDER,
		SAVE,
		BUILD,
		RUN,
		TESTS,
		STOP,
		RERUN_ALL,
		RERUN_FAILED,
		SIDEBAR,
		COMMIT,
		FIX,
		DEBUG,
		STEP_INTO,
		STEP_OVER,
		STEP_OUT,
		DROP_FRAME,
		PACKAGE,
		JAVA_FILE,
		FILE,
		PROJECT,
		SOURCE_FOLDER,
		OUTLINE,
		PROBLEMS,
		CONSOLE,
		TERMINAL,
		BUG,
		PROFILE,
		HIERARCHY,
		SEARCH,
		HISTORY,
		CHAT
	}

	public static final int FOLDER = Icon.FOLDER.ordinal();
	public static final int SAVE = Icon.SAVE.ordinal();
	public static final int BUILD = Icon.BUILD.ordinal();
	public static final int RUN = Icon.RUN.ordinal();
	public static final int TESTS = Icon.TESTS.ordinal();
	public static final int STOP = Icon.STOP.ordinal();
	public static final int RERUN_ALL = Icon.RERUN_ALL.ordinal();
	public static final int RERUN_FAILED = Icon.RERUN_FAILED.ordinal();
	public static final int SIDEBAR = Icon.SIDEBAR.ordinal();
	public static final int COMMIT = Icon.COMMIT.ordinal();
	public static final int FIX = Icon.FIX.ordinal();
	public static final int DEBUG = Icon.DEBUG.ordinal();
	public static final int STEP_INTO = Icon.STEP_INTO.ordinal();
	public static final int STEP_OVER = Icon.STEP_OVER.ordinal();
	public static final int STEP_OUT = Icon.STEP_OUT.ordinal();
	public static final int DROP_FRAME = Icon.DROP_FRAME.ordinal();
	public static final int PACKAGE = Icon.PACKAGE.ordinal();
	public static final int JAVA_FILE = Icon.JAVA_FILE.ordinal();
	public static final int FILE = Icon.FILE.ordinal();
	public static final int PROJECT = Icon.PROJECT.ordinal();
	public static final int SOURCE_FOLDER = Icon.SOURCE_FOLDER.ordinal();
	public static final int OUTLINE = Icon.OUTLINE.ordinal();
	public static final int PROBLEMS = Icon.PROBLEMS.ordinal();
	public static final int CONSOLE = Icon.CONSOLE.ordinal();
	public static final int TERMINAL = Icon.TERMINAL.ordinal();
	public static final int BUG = Icon.BUG.ordinal();
	public static final int PROFILE = Icon.PROFILE.ordinal();
	public static final int HIERARCHY = Icon.HIERARCHY.ordinal();
	public static final int SEARCH = Icon.SEARCH.ordinal();
	public static final int HISTORY = Icon.HISTORY.ordinal();
	public static final int CHAT = Icon.CHAT.ordinal();

	static final int SIZE = 20;
	// the size of the tab and tree icons
	public static final int SMALL = 16;
	static final RGB KEY = new RGB(255, 0, 255);

	public static Image create(Display display, int icon) {
		return create(display, Icon.values()[icon]);
	}

	public static Image create(Display display, Icon icon) {
		return create(display, icon, SIZE);
	}

	// An icon at another size (SMALL for tabs and trees); the small icons are drawn at SMALL and centred in a larger image.
	public static Image create(Display display, Icon icon, int size) {
		Image image = new Image(display, size, size);
		GC gc = new GC(image);
		gc.setAntialias(SWT.OFF);
		gc.setBackground(new Color(KEY));
		gc.fillRectangle(0, 0, size, size);
		draw(gc, icon, size);
		gc.dispose();
		ImageData data = image.getImageData();
		data.transparentPixel = data.palette.getPixel(KEY);
		image.dispose();
		return new Image(display, data);
	}

	// These colours belong to no display and hold no native resource, so they are not disposed.
	static void fill(GC gc, int r, int g, int b) {
		Color c = new Color(r, g, b);
		gc.setBackground(c);
		gc.setForeground(c);
	}

	// an arc of almost a full circle that ends in an arrow head: "again"
	static void circularArrow(GC gc) {
		gc.setLineWidth(3);
		gc.drawArc(3, 5, 12, 12, 80, 270);
		gc.setLineWidth(1);
		gc.fillPolygon(new int[] {11, 10, 19, 10, 15, 4});
	}

	// A closed folder of SMALL pixels, its front a lighter shade than its back; o is the margin in a larger image.
	static void folder16(GC gc, int o, int backR, int backG, int backB, int frontR, int frontG, int frontB) {
		fill(gc, backR, backG, backB);
		gc.fillRectangle(o + 2, o + 4, 6, 3);
		gc.fillRectangle(o + 2, o + 6, 12, 9);
		fill(gc, frontR, frontG, frontB);
		gc.fillRectangle(o + 2, o + 8, 12, 7);
	}

	// A sheet of paper of SMALL pixels with its top right corner folded over; o is the margin in a larger image.
	static void document16(GC gc, int o) {
		fill(gc, 120, 130, 150);
		gc.fillRectangle(o + 4, o + 1, 9, 14);
		fill(gc, 242, 242, 242);
		gc.fillRectangle(o + 5, o + 2, 7, 12);
		fill(gc, 205, 210, 220);
		gc.fillPolygon(new int[] {o + 9, o + 2, o + 12, o + 2, o + 9, o + 5});
		fill(gc, 120, 130, 150);
		gc.fillRectangle(o + 11, o + 3, 1, 1);
		gc.fillRectangle(o + 10, o + 4, 1, 1);
	}

	static void draw(GC gc, Icon icon) {
		draw(gc, icon, SIZE);
	}

	static void draw(GC gc, Icon icon, int size) {
		// the margin of a SMALL icon in a larger image, so the small icons can also be drawn at SIZE
		int o = Math.max(0, (size - SMALL) / 2);
		switch(icon) {
			case FOLDER:
				if(size == SMALL) {
					folder16(gc, o, 220, 170, 50, 245, 205, 100);
				} else {
					fill(gc, 220, 170, 50);
					gc.fillRectangle(2, 5, 7, 3);
					gc.fillRectangle(2, 7, 16, 10);
					fill(gc, 245, 205, 100);
					gc.fillRectangle(2, 9, 16, 8);
				}
				break;
			case SAVE:
				fill(gc, 60, 100, 170);
				gc.fillRectangle(3, 3, 14, 14);
				fill(gc, 235, 235, 235);
				gc.fillRectangle(6, 3, 8, 5);
				gc.fillRectangle(6, 11, 8, 6);
				fill(gc, 60, 100, 170);
				gc.fillRectangle(11, 4, 2, 3);
				break;
			case BUILD:
				fill(gc, 120, 130, 150);
				// the teeth are drawn as pixel blocks, mirrored exactly about the centre, and overlap the body so that none float free
				gc.fillRectangle(8, 1, 4, 5);
				gc.fillRectangle(8, 14, 4, 5);
				gc.fillRectangle(1, 8, 5, 4);
				gc.fillRectangle(14, 8, 5, 4);
				// each diagonal tooth is an outer block and an inner block that overlap, and the inner one overlaps the body
				gc.fillRectangle(3, 3, 3, 3);
				gc.fillRectangle(5, 5, 3, 3);
				gc.fillRectangle(14, 3, 3, 3);
				gc.fillRectangle(12, 5, 3, 3);
				gc.fillRectangle(3, 14, 3, 3);
				gc.fillRectangle(5, 12, 3, 3);
				gc.fillRectangle(14, 14, 3, 3);
				gc.fillRectangle(12, 12, 3, 3);
				gc.fillOval(4, 4, 12, 12);
				gc.setBackground(gc.getDevice().getSystemColor(SWT.COLOR_MAGENTA));
				gc.fillOval(7, 7, 6, 6);
				break;
			case RUN:
				fill(gc, 40, 170, 70);
				gc.fillPolygon(new int[] {5, 3, 17, 10, 5, 17});
				break;
			case TESTS:
				fill(gc, 40, 170, 70);
				if(size == SMALL) {
					gc.fillPolygon(new int[] {o + 2, o + 9, o + 5, o + 6, o + 7, o + 8, o + 13, o + 3, o + 15, o + 5, o + 8, o + 14});
				} else {
					gc.fillPolygon(new int[] {3, 10, 6, 7, 8, 10, 15, 3, 18, 6, 8, 16});
				}
				break;
			case RERUN_ALL:
				fill(gc, 40, 170, 70);
				circularArrow(gc);
				break;
			case RERUN_FAILED:
				fill(gc, 210, 50, 50);
				circularArrow(gc);
				break;
			case SIDEBAR:
				fill(gc, 120, 130, 150);
				gc.drawRectangle(2, 3, 15, 13);
				gc.fillRectangle(3, 4, 5, 12);
				gc.fillRectangle(10, 6, 5, 2);
				gc.fillRectangle(10, 10, 5, 2);
				break;
			case COMMIT:
				fill(gc, 230, 120, 40);
				gc.fillRectangle(9, 1, 2, 7);
				gc.fillRectangle(9, 13, 2, 6);
				gc.setLineWidth(3);
				gc.drawOval(6, 6, 8, 8);
				gc.setLineWidth(1);
				break;
			case FIX:
				// a spanner: a diagonal handle with an open jaw facing outward along it
				fill(gc, 220, 150, 30);
				gc.setLineWidth(3);
				gc.drawLine(3, 16, 10, 9);
				gc.setLineWidth(2);
				gc.drawLine(8, 6, 13, 11);
				gc.drawLine(8, 6, 12, 2);
				gc.drawLine(13, 11, 17, 7);
				gc.setLineWidth(1);
				break;
			case DEBUG:
				fill(gc, 40, 170, 70);
				gc.fillPolygon(new int[] {4, 3, 14, 10, 4, 17});
				fill(gc, 220, 50, 50);
				gc.fillOval(12, 12, 6, 6);
				break;
			case STEP_INTO:
				fill(gc, 80, 140, 230);
				gc.fillRectangle(9, 2, 3, 7);
				gc.fillPolygon(new int[] {5, 8, 16, 8, 10, 15});
				fill(gc, 220, 80, 60);
				gc.fillOval(7, 15, 6, 3);
				break;
			case STEP_OVER:
				fill(gc, 80, 140, 230);
				gc.setLineWidth(3);
				gc.drawArc(4, 2, 12, 10, 0, 150);
				gc.setLineWidth(1);
				gc.fillPolygon(new int[] {13, 8, 17, 8, 15, 3});
				fill(gc, 220, 80, 60);
				gc.fillOval(7, 15, 6, 3);
				break;
			case STEP_OUT:
				fill(gc, 80, 140, 230);
				gc.fillRectangle(9, 10, 3, 6);
				gc.fillPolygon(new int[] {5, 9, 16, 9, 10, 3});
				fill(gc, 220, 80, 60);
				gc.fillOval(7, 15, 6, 3);
				break;
			case DROP_FRAME:
				fill(gc, 80, 140, 230);
				gc.fillRectangle(9, 2, 3, 8);
				gc.fillPolygon(new int[] {5, 10, 16, 10, 10, 16});
				gc.fillRectangle(2, 17, 17, 2);
				break;
			case PACKAGE:
				// a box: a diamond top and two sides, lighter to the left
				fill(gc, 235, 195, 125);
				gc.fillPolygon(new int[] {o + 8, o + 2, o + 13, o + 5, o + 8, o + 8, o + 3, o + 5});
				fill(gc, 210, 155, 75);
				gc.fillPolygon(new int[] {o + 3, o + 5, o + 8, o + 8, o + 8, o + 14, o + 3, o + 11});
				fill(gc, 180, 125, 55);
				gc.fillPolygon(new int[] {o + 8, o + 8, o + 13, o + 5, o + 13, o + 11, o + 8, o + 14});
				break;
			case JAVA_FILE:
				document16(gc, o);
				// the J
				fill(gc, 45, 85, 200);
				gc.fillRectangle(o + 6, o + 6, 5, 1);
				gc.fillRectangle(o + 9, o + 6, 2, 5);
				gc.fillRectangle(o + 6, o + 10, 1, 1);
				gc.fillRectangle(o + 7, o + 11, 4, 1);
				break;
			case FILE:
				document16(gc, o);
				fill(gc, 165, 172, 185);
				gc.fillRectangle(o + 6, o + 7, 5, 1);
				gc.fillRectangle(o + 6, o + 9, 5, 1);
				gc.fillRectangle(o + 6, o + 11, 4, 1);
				break;
			case PROJECT:
				folder16(gc, o, 220, 170, 50, 245, 205, 100);
				fill(gc, 50, 80, 160);
				gc.fillRectangle(o + 9, o + 9, 6, 6);
				fill(gc, 255, 255, 255);
				gc.fillRectangle(o + 11, o + 11, 2, 2);
				break;
			case SOURCE_FOLDER:
				folder16(gc, o, 70, 120, 190, 130, 175, 230);
				break;
			case OUTLINE:
				// a list, each line set further in than the one above
				fill(gc, 220, 150, 60);
				gc.fillRectangle(o + 2, o + 3, 2, 2);
				gc.fillRectangle(o + 4, o + 7, 2, 2);
				gc.fillRectangle(o + 6, o + 11, 2, 2);
				fill(gc, 140, 160, 195);
				gc.fillRectangle(o + 5, o + 3, 9, 2);
				gc.fillRectangle(o + 7, o + 7, 7, 2);
				gc.fillRectangle(o + 9, o + 11, 5, 2);
				break;
			case PROBLEMS:
				// a stepped octagon with a bold "!" (the X of the previous version read as separate dots):
				// at tab size a circle's edge dissolves, and curves blend with the transparency key into a pink fringe
				fill(gc, 220, 60, 50);
				gc.fillRectangle(o + 4, o + 2, 8, 1);
				gc.fillRectangle(o + 3, o + 3, 10, 1);
				gc.fillRectangle(o + 2, o + 4, 12, 8);
				gc.fillRectangle(o + 3, o + 12, 10, 1);
				gc.fillRectangle(o + 4, o + 13, 8, 1);
				// the exclamation, its stem two pixels wide so it is centred on the octagon
				fill(gc, 255, 255, 255);
				gc.fillRectangle(o + 7, o + 4, 2, 5);
				gc.fillRectangle(o + 7, o + 10, 2, 2);
				break;
			case CONSOLE:
				// a screen with a prompt and the lines it printed
				fill(gc, 120, 130, 150);
				gc.fillRectangle(o + 1, o + 3, 14, 11);
				fill(gc, 35, 38, 45);
				gc.fillRectangle(o + 2, o + 4, 12, 9);
				fill(gc, 90, 200, 110);
				gc.fillPolygon(new int[] {o + 3, o + 6, o + 7, o + 9, o + 3, o + 12, o + 4, o + 9});
				fill(gc, 190, 195, 205);
				gc.fillRectangle(o + 9, o + 6, 4, 1);
				gc.fillRectangle(o + 9, o + 8, 5, 1);
				gc.fillRectangle(o + 9, o + 10, 3, 1);
				break;
			case TERMINAL:
				// a screen with just its prompt and cursor
				fill(gc, 120, 130, 150);
				gc.fillRectangle(o + 1, o + 2, 14, 13);
				fill(gc, 30, 30, 36);
				gc.fillRectangle(o + 2, o + 3, 12, 11);
				fill(gc, 90, 200, 110);
				gc.fillPolygon(new int[] {o + 3, o + 5, o + 8, o + 8, o + 3, o + 11, o + 4, o + 8});
				gc.fillRectangle(o + 9, o + 11, 4, 2);
				break;
			case BUG:
				fill(gc, 80, 75, 95);
				gc.setLineWidth(2);
				gc.drawLine(o + 6, o + 7, o + 3, o + 10);
				gc.drawLine(o + 10, o + 7, o + 13, o + 10);
				gc.drawLine(o + 6, o + 11, o + 3, o + 14);
				gc.drawLine(o + 10, o + 11, o + 13, o + 14);
				gc.drawLine(o + 6, o + 4, o + 4, o + 1);
				gc.drawLine(o + 10, o + 4, o + 12, o + 1);
				gc.setLineWidth(1);
				fill(gc, 150, 105, 215);
				gc.fillOval(o + 5, o + 5, 6, 9);
				gc.fillOval(o + 5, o + 2, 6, 4);
				fill(gc, 255, 255, 255);
				gc.fillRectangle(o + 6, o + 3, 1, 1);
				gc.fillRectangle(o + 9, o + 3, 1, 1);
				fill(gc, 80, 75, 95);
				gc.fillRectangle(o + 6, o + 9, 4, 1);
				break;
			case PROFILE:
				fill(gc, 140, 160, 195);
				gc.fillRectangle(o + 2, o + 3, 1, 11);
				gc.fillRectangle(o + 2, o + 13, 13, 1);
				fill(gc, 70, 130, 210);
				gc.fillRectangle(o + 4, o + 9, 3, 4);
				fill(gc, 230, 140, 50);
				gc.fillRectangle(o + 8, o + 6, 3, 7);
				fill(gc, 60, 180, 90);
				gc.fillRectangle(o + 12, o + 3, 3, 10);
				break;
			case HIERARCHY:
				// one caller above, the two it calls below, joined by lines
				fill(gc, 140, 160, 195);
				gc.setLineWidth(2);
				gc.drawLine(o + 8, o + 5, o + 8, o + 8);
				gc.drawLine(o + 4, o + 8, o + 12, o + 8);
				gc.drawLine(o + 4, o + 8, o + 4, o + 11);
				gc.drawLine(o + 12, o + 8, o + 12, o + 11);
				gc.setLineWidth(1);
				fill(gc, 230, 140, 50);
				gc.fillRectangle(o + 6, o + 1, 4, 4);
				fill(gc, 70, 130, 210);
				gc.fillRectangle(o + 2, o + 11, 4, 4);
				gc.fillRectangle(o + 10, o + 11, 4, 4);
				break;
			case SEARCH:
				// a square frame for the lens, its handle two blocks stepping down to the right
				fill(gc, 120, 130, 150);
				gc.fillRectangle(o + 9, o + 9, 3, 3);
				gc.fillRectangle(o + 11, o + 11, 3, 3);
				gc.fillRectangle(o + 2, o + 2, 9, 2);
				gc.fillRectangle(o + 2, o + 9, 9, 2);
				gc.fillRectangle(o + 2, o + 2, 2, 9);
				gc.fillRectangle(o + 9, o + 2, 2, 9);
				fill(gc, 255, 255, 255);
				gc.fillRectangle(o + 4, o + 4, 2, 1);
				break;
			case HISTORY:
				// a square clock face: a frame with two hands
				fill(gc, 140, 160, 195);
				gc.fillRectangle(o + 2, o + 2, 12, 2);
				gc.fillRectangle(o + 2, o + 12, 12, 2);
				gc.fillRectangle(o + 2, o + 2, 2, 12);
				gc.fillRectangle(o + 12, o + 2, 2, 12);
				fill(gc, 230, 140, 50);
				gc.fillRectangle(o + 7, o + 4, 2, 5);
				gc.fillRectangle(o + 7, o + 7, 5, 2);
				break;
			case CHAT:
				fill(gc, 60, 130, 220);
				gc.fillRectangle(o + 1, o + 2, 14, 10);
				gc.fillPolygon(new int[] {o + 4, o + 12, o + 5, o + 15, o + 9, o + 12});
				fill(gc, 255, 255, 255);
				gc.fillRectangle(o + 4, o + 6, 2, 2);
				gc.fillRectangle(o + 7, o + 6, 2, 2);
				gc.fillRectangle(o + 10, o + 6, 2, 2);
				break;
			default:
				fill(gc, 210, 50, 50);
				gc.fillRectangle(4, 4, 12, 12);
				break;
		}
	}
}
