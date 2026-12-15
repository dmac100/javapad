package javapad.lang;

// The outcome of a refactoring: the new text of the file and what to select in it, or why nothing can be done.
public class SourceChange {
	public final String text;
	public final int selectStart;
	public final int selectLength;
	public final String error;

	private SourceChange(String text, int selectStart, int selectLength, String error) {
		this.text = text;
		this.selectStart = selectStart;
		this.selectLength = selectLength;
		this.error = error;
	}

	public static SourceChange of(String text, int selectStart, int selectLength) {
		return new SourceChange(text, selectStart, selectLength, null);
	}

	public static SourceChange refused(String why) {
		return new SourceChange(null, 0, 0, why);
	}
}
