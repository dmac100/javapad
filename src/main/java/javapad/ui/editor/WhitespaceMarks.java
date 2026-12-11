package javapad.ui.editor;

import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.GC;
import org.eclipse.swt.graphics.Point;

// Draws a dot over each space, an arrow over each tab and the kind of line break at the end of each visible line.
public class WhitespaceMarks {
	public static void paint(StyledText text, GC gc, Color color) {
		int lines = text.getLineCount();
		int first = text.getTopIndex();
		int visible = text.getClientArea().height / Math.max(1, text.getLineHeight()) + 2;
		int width = text.getClientArea().width;
		// the text colour, faded: visible on both the dark and the light background
		gc.setForeground(color);
		gc.setBackground(color);
		gc.setAlpha(60);
		for(int line = first; line < Math.min(lines, first + visible); line++) {
			String content = text.getLine(line);
			int start = text.getOffsetAtLine(line);
			int lineHeight = text.getLineHeight(start);
			for(int i = 0; i < content.length(); i++) {
				char c = content.charAt(i);
				if(c != ' ' && c != '\t') {
					continue;
				}
				Point from = text.getLocationAtOffset(start + i);
				Point to = text.getLocationAtOffset(start + i + 1);
				if(to.x < 0 || from.x > width || to.y != from.y) {
					continue;
				}
				// the offset's own y, so marks on a wrapped line follow its rows
				int mid = from.y + lineHeight / 2;
				if(c == ' ') {
					gc.fillRectangle((from.x + to.x) / 2 - 1, mid, 3, 3);
				} else if(to.x - from.x > 4) {
					gc.drawLine(from.x + 2, mid, to.x - 3, mid);
					gc.drawLine(to.x - 6, mid - 3, to.x - 3, mid);
					gc.drawLine(to.x - 6, mid + 3, to.x - 3, mid);
				}
			}
			int end = start + content.length();
			String ending = line + 1 < lines ? text.getText(end, text.getOffsetAtLine(line + 1) - 1) : "";
			String label = ending.replace("\r", "\u2190").replace("\n", "\u2193");
			Point at = text.getLocationAtOffset(end);
			if(!label.isEmpty() && at.x < width) {
				gc.drawString(label, at.x + 4, at.y, true);
			}
		}
		gc.setAlpha(255);
	}
}
