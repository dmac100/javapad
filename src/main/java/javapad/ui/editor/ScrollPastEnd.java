package javapad.ui.editor;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.StyledText;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.ScrollBar;

// Keeps a page of empty space below the last line, so the editor can scroll past the end of the document.
final class ScrollPastEnd {
	private final StyledText text;
	private final ScrollBar bar;
	// the scroll bar maximum without the extra page, and the page added to it
	private int base = -1;
	private int extra;
	// the last view position, kept when a scroll bar reset clamps the selection
	private int wanted = -1;
	private boolean adjusting;

	ScrollPastEnd(StyledText text) {
		this.text = text;
		bar = text.getVerticalBar();
		if(bar == null) {
			return;
		}
		bar.addListener(SWT.Selection, e -> selection());
		text.addListener(SWT.Resize, e -> extend());
		text.addListener(SWT.Paint, e -> extend());
		text.addExtendedModifyListener(e -> extend());
		extend();
	}

	// Scrolls to the given top pixel, which may lie in the space below the last line.
	void scrollTo(int pixel) {
		if(bar == null) {
			return;
		}
		int target = Math.max(0, Math.min(maxSelection(), pixel));
		bar.setSelection(target);
		// the toolkit only sends Selection for user scrolling, and StyledText listens to it
		adjusting = true;
		try {
			Event event = new Event();
			event.widget = bar;
			bar.notifyListeners(SWT.Selection, event);
		} finally {
			adjusting = false;
		}
		wanted = target;
	}

	void scrollByPage(int direction) {
		scrollTo(text.getTopPixel() + direction * page());
	}

	// Whether the view has reached the bottom of the document, or is already past it.
	boolean atDocumentEnd() {
		return bar != null && text.getTopPixel() >= maxSelection() - (isExtended() ? extra : 0);
	}

	// The top pixel the view can reach, including the page below the last line.
	int maxScroll() {
		return maxSelection();
	}

	private int page() {
		return Math.max(0, text.getClientArea().height);
	}

	private int maxSelection() {
		return bar == null ? 0 : Math.max(0, bar.getMaximum() - bar.getThumb());
	}

	private void selection() {
		if(adjusting || bar == null) {
			return;
		}
		int selection = bar.getSelection();
		if(isExtended()) {
			wanted = selection;
			return;
		}
		// a scroll bar reset clamped the selection; extend it again and put the view back
		int keep = wanted;
		extend();
		if(keep > selection) {
			scrollTo(Math.min(keep, maxSelection()));
		} else {
			wanted = selection;
		}
	}

	private boolean isExtended() {
		return extra > 0 && base >= 0 && bar.getMaximum() == base + extra;
	}

	// Adds the page to the scroll bar again after StyledText recalculated it.
	private void extend() {
		if(bar == null || text.isDisposed()) {
			return;
		}
		int maximum = bar.getMaximum();
		// The document got shorter: StyledText may have clamped the view before we add the page back.
		int oldMax = base >= 0 ? Math.max(0, base - bar.getThumb()) : 0;
		boolean shrank = base >= 0 && maximum < base + extra;
		boolean atEnd = wanted >= oldMax;
		if(base < 0 || maximum != base + extra) {
			base = maximum;
			extra = 0;
		}
		int page = base > bar.getThumb() ? page() : 0;
		if(page != extra) {
			adjusting = true;
			try {
				bar.setMaximum(base + page);
			} finally {
				adjusting = false;
			}
			extra = page;
		}
		if(shrank && atEnd && extra > 0 && text.getTopPixel() < maxSelection()) {
			// keep the view where it was, as far as the shorter document allows, instead of moving it
			scrollTo(Math.min(wanted, maxSelection()));
			return;
		}
		if(extra > 0) {
			// keys and caret movement scroll without a Selection event, so follow the view here
			wanted = text.getTopPixel();
		}
	}
}
