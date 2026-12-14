package javapad.feature.git;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class DiffRulerTest {
	@Test
	public void theFallbackPlacesRowsProportionally() {
		assertEquals(0, DiffRuler.markY(0, 100, 600));
		assertEquals(300, DiffRuler.markY(50, 100, 600));
		assertEquals(600, DiffRuler.markY(100, 100, 600));
	}

	@Test
	public void theFallbackClampsToTheStrip() {
		assertEquals(600, DiffRuler.markY(150, 100, 600));
		assertEquals(0, DiffRuler.markY(-5, 100, 600));
	}
}
