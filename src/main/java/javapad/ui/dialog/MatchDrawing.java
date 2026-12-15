package javapad.ui.dialog;

import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Font;
import org.eclipse.swt.graphics.FontData;
import org.eclipse.swt.graphics.GC;

// Drawing a line of text with the matched ranges (from Names.matchRanges or CommandList.highlights) in
// bold and the rest regular, for the owner-drawn lists: the Ctrl+3 command dialog, the quick outline,
// and code completion. Ranges are {start, end} pairs in the text, sorted and non-overlapping.
public final class MatchDrawing {
	private MatchDrawing() {
	}

	// The bold variant of a font (owned by the caller).
	public static Font boldVariant(Font font) {
		FontData data = font.getFontData()[0];
		return new Font(font.getDevice(), data.getName(), data.getHeight(), data.getStyle() | SWT.BOLD);
	}

	// The width of the text drawn with the matched ranges bold.
	public static int width(GC gc, Font regular, Font bold, String text, List<int[]> ranges) {
		Font was = gc.getFont();
		int width = 0;
		int at = 0;
		for(int[] range : ranges) {
			if(range[0] > at) {
				gc.setFont(regular);
				width += gc.textExtent(text.substring(at, range[0])).x;
			}
			gc.setFont(bold);
			width += gc.textExtent(text.substring(range[0], range[1])).x;
			at = range[1];
		}
		if(at < text.length()) {
			gc.setFont(regular);
			width += gc.textExtent(text.substring(at)).x;
		}
		gc.setFont(was);
		return width;
	}

	// Draws the text at (x, y) with the matched ranges bold, in the current foreground; returns the x after it.
	public static int draw(GC gc, Font regular, Font bold, String text, List<int[]> ranges, int x, int y) {
		int at = 0;
		for(int[] range : ranges) {
			if(range[0] > at) {
				x = segment(gc, regular, text.substring(at, range[0]), x, y);
			}
			x = segment(gc, bold, text.substring(range[0], range[1]), x, y);
			at = range[1];
		}
		if(at < text.length()) {
			x = segment(gc, regular, text.substring(at), x, y);
		}
		gc.setFont(regular);
		return x;
	}

	static int segment(GC gc, Font font, String text, int x, int y) {
		if(text.isEmpty()) {
			return x;
		}
		gc.setFont(font);
		gc.drawText(text, x, y, true);
		return x + gc.textExtent(text).x;
	}
}
