package javapad.feature.git.engine;

// One line of git blame output.
public class BlameLine {
	public final String hash;
	public final String author;
	public final long authorTime;
	public final String summary;

	public BlameLine(String hash, String author, long authorTime, String summary) {
		this.hash = hash;
		this.author = author;
		this.authorTime = authorTime;
		this.summary = summary;
	}
}
