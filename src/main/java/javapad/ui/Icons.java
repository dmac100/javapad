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
		DROP_FRAME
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

	static final int SIZE = 20;
	static final RGB KEY = new RGB(255, 0, 255);

	public static Image create(Display display, int icon) {
		return create(display, Icon.values()[icon]);
	}

	public static Image create(Display display, Icon icon) {
		Image image = new Image(display, SIZE, SIZE);
		GC gc = new GC(image);
		gc.setAntialias(SWT.OFF);
		gc.setBackground(new Color(KEY));
		gc.fillRectangle(0, 0, SIZE, SIZE);
		draw(gc, icon);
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

	static void draw(GC gc, Icon icon) {
		switch(icon) {
			case FOLDER:
				fill(gc, 220, 170, 50);
				gc.fillRectangle(2, 5, 7, 3);
				gc.fillRectangle(2, 7, 16, 10);
				fill(gc, 245, 205, 100);
				gc.fillRectangle(2, 9, 16, 8);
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
				gc.fillPolygon(new int[] {3, 10, 6, 7, 8, 10, 15, 3, 18, 6, 8, 16});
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
			default:
				fill(gc, 210, 50, 50);
				gc.fillRectangle(4, 4, 12, 12);
				break;
		}
	}
}
