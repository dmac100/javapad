package javapad.ui.editor;

import java.util.Arrays;
import java.util.BitSet;
import org.eclipse.swt.custom.ExtendedModifyListener;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.custom.ST;
import org.eclipse.swt.events.VerifyListener;
import org.eclipse.swt.graphics.Point;

// Line-oriented editing commands on a text widget: smart Home, delete/move/shift lines, and newline with indentation.
public class LineEdits {
	private final StyledText text;

	LineEdits(StyledText text) {
		this.text = text;
	}

	// SWT maintains native multi-selections for ordinary keys. For a JavaPad command,
	// run its single-selection implementation bottom-up and track the other endpoints.
	void atEachCursor(int[] ranges, Runnable command) {
		int[] ends = ranges.clone();
		boolean backwards = ranges[1] > 0 && text.getCaretOffset() == ranges[0];
		for(int i = 0; i < ends.length; i += 2) {
			ends[i + 1] += ends[i];
		}
		ExtendedModifyListener track = e -> {
			int oldEnd = e.start + e.replacedText.length();
			for(int i = 0; i < ends.length; i++) {
				if(ends[i] >= oldEnd) {
					ends[i] += e.length - e.replacedText.length();
				} else if(ends[i] > e.start) {
					ends[i] = e.start + e.length;
				}
			}
		};
		text.setRedraw(false);
		text.addExtendedModifyListener(track);
		try {
			for(int i = ends.length - 2; i >= 0; i -= 2) {
				int start = ends[i];
				int end = ends[i + 1];
				text.setSelectionRange(backwards ? end : start, backwards ? start - end : end - start);
				command.run();
				Point selection = text.getSelection();
				int caret = text.getCaretOffset();
				ends[i] = caret == selection.x ? selection.y : selection.x;
				ends[i + 1] = caret;
			}
			for(int i = 0; i < ends.length; i += 2) {
				ends[i + 1] -= ends[i];
			}
			text.setSelectionRanges(ends);
			text.showSelection();
		} finally {
			text.removeExtendedModifyListener(track);
			text.setRedraw(true);
		}
	}

	private BitSet selectedLines(int[] ranges) {
		BitSet lines = new BitSet();
		for(int i = 0; i < ranges.length; i += 2) {
			int start = ranges[i];
			int last = start + Math.max(0, ranges[i + 1] - 1);
			lines.set(text.getLineAtOffset(start), text.getLineAtOffset(last) + 1);
		}
		return lines;
	}

	// Determine what each native delete would remove before changing the text.
	// Two carets deleting back to the same word boundary must delete it only once.
	void deleteAtCursors(int[] ranges, int action) {
		Point deletion = new Point(0, 0);
		VerifyListener preview = e -> {
			deletion.x = e.start;
			deletion.y = e.end - e.start;
			e.doit = false;
		};
		int[] targets = ranges.clone();
		text.addVerifyListener(preview);
		try {
			for(int i = 0; i < ranges.length; i += 2) {
				if(ranges[i + 1] == 0) {
					deletion.x = ranges[i];
					deletion.y = 0;
					text.setSelectionRange(ranges[i], 0);
					text.invokeAction(action);
					targets[i] = deletion.x;
					targets[i + 1] = deletion.y;
				}
			}
		} finally {
			text.removeVerifyListener(preview);
		}
		text.setSelectionRanges(targets);
		if(text.getSelectionCount() > 0) {
			// With selections, SWT's Backspace deletes from the end of the document
			// first, so earlier deletions cannot invalidate the remaining offsets.
			text.invokeAction(ST.DELETE_PREVIOUS);
		}
	}

	void deleteLines(int[] ranges) {
		BitSet lines = selectedLines(ranges);
		// from the bottom up, one edit per run of lines so one undo brings the run back
		for(int last = lines.length() - 1; last >= 0;) {
			int first = lines.previousClearBit(last) + 1;
			int start = text.getOffsetAtLine(first);
			int end = last + 1 < text.getLineCount() ? text.getOffsetAtLine(last + 1) : text.getOffsetAtLine(last) + text.getLine(last).length();
			text.replaceTextRange(start, end - start, "");
			last = lines.previousSetBit(first - 1);
		}
	}

	void moveLines(int[] ranges, boolean up) {
		BitSet lines = selectedLines(ranges);
		int[] blocks = new int[ranges.length];
		int count = 0;
		for(int line = lines.nextSetBit(0); line >= 0;) {
			int last = lines.nextClearBit(line) - 1;
			int start = text.getOffsetAtLine(line);
			blocks[count++] = start;
			blocks[count++] = text.getOffsetAtLine(last) + text.getLine(last).length() - start;
			line = lines.nextSetBit(last + 1);
		}
		atEachCursor(Arrays.copyOf(blocks, count), () -> moveLines(up));
	}

	void shiftLines(int[] ranges, boolean outdent) {
		BitSet lines = selectedLines(ranges);
		for(int line = lines.length() - 1; line >= 0; line = lines.previousSetBit(line - 1)) {
			String content = text.getLine(line);
			int start = text.getOffsetAtLine(line);
			if(outdent) {
				String indent = Indenter.indentOf(content);
				int keep = Indenter.dedentOnce(indent).length();
				text.replaceTextRange(start + keep, indent.length() - keep, "");
			} else if(!content.isEmpty()) {
				text.replaceTextRange(start, 0, "\t");
			}
		}
	}

	void smartHome(boolean select) {
		int caret = text.getCaretOffset();
		Point range = text.getSelectionRange();
		int anchor = caret == range.x ? range.x + range.y : range.x;
		int line = text.getLineAtOffset(caret);
		int lineStart = text.getOffsetAtLine(line);
		String content = text.getLine(line);
		int firstText = Indenter.indentOf(content).length();
		int target = lineStart;
		if(select) {
			if(caret - lineStart > firstText && lineStart + firstText != anchor) {
				target = lineStart + firstText;
			}
		} else if(caret - lineStart != firstText) {
			target = lineStart + firstText;
		}
		if(select) {
			text.setSelection(anchor, target);
		} else {
			text.setCaretOffset(target);
		}
		text.showSelection();
	}

	// the line break after a line: whatever lies between its text and the next line, or the widget's default after the last line
	String delimiterOf(int line) {
		if(line + 1 >= text.getLineCount()) {
			return line > 0 ? delimiterOf(line - 1) : text.getLineDelimiter();
		}
		int end = text.getOffsetAtLine(line) + text.getLine(line).length();
		return text.getText(end, text.getOffsetAtLine(line + 1) - 1);
	}

	void moveLines(boolean up) {
		Point sel = text.getSelection();
		int first = text.getLineAtOffset(sel.x);
		int last = text.getLineAtOffset(sel.y);
		if(last > first && sel.y == text.getOffsetAtLine(last)) {
			last--;
		}
		if(up && first == 0) {
			return;
		}
		if(!up && last + 1 >= text.getLineCount()) {
			return;
		}
		int from = up ? first - 1 : first;
		int to = up ? last : last + 1;
		String delimiter = delimiterOf(first);
		StringBuilder block = new StringBuilder();
		for(int l = first; l <= last; l++) {
			if(l > first) {
				block.append(delimiter);
			}
			block.append(text.getLine(l));
		}
		String other = text.getLine(up ? first - 1 : last + 1);
		String result = up ? block + delimiter + other : other + delimiter + block;
		int start = text.getOffsetAtLine(from);
		int end = text.getOffsetAtLine(to) + text.getLine(to).length();
		text.replaceTextRange(start, end - start, result);
		int newFirst = up ? first - 1 : first + 1;
		int newLast = up ? last - 1 : last + 1;
		text.setSelection(text.getOffsetAtLine(newFirst), text.getOffsetAtLine(newLast) + text.getLine(newLast).length());
	}

	void newline() {
		Point sel = text.getSelection();
		int line = text.getLineAtOffset(sel.x);
		int lineStart = text.getOffsetAtLine(line);
		String before = text.getTextRange(lineStart, sel.x - lineStart);
		String indent = Indenter.newlineIndent(before);
		String insert = delimiterOf(line) + indent;
		text.replaceTextRange(sel.x, sel.y - sel.x, insert);
		text.setCaretOffset(sel.x + insert.length());
		text.showSelection();
	}

	void shiftLines(boolean outdent) {
		Point sel = text.getSelection();
		int first = text.getLineAtOffset(sel.x);
		int last = text.getLineAtOffset(sel.y);
		if(last > first && sel.y == text.getOffsetAtLine(last)) {
			last--;
		}
		int start = text.getOffsetAtLine(first);
		int end = text.getOffsetAtLine(last) + text.getLine(last).length();
		StringBuilder result = new StringBuilder();
		int firstDelta = 0;
		int total = 0;
		for(int l = first; l <= last; l++) {
			String line = text.getLine(l);
			String shifted = outdent ? Indenter.outdentLines(line) : Indenter.indentLines(line);
			result.append(shifted);
			if(l < last) {
				result.append(delimiterOf(l));
			}
			if(l == first) {
				firstDelta = shifted.length() - line.length();
			}
			total += shifted.length() - line.length();
		}
		text.replaceTextRange(start, end - start, result.toString());
		int x = Math.max(start, sel.x + firstDelta);
		int y = Math.max(x, sel.y + total);
		text.setSelection(x, y);
	}
}
