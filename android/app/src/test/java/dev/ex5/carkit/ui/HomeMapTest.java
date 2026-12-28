package dev.ex5.carkit.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Which map pictures "Show on a map" asks for (0.8.7). */
public class HomeMapTest {
    @Test public void the_tile_of_a_known_place() {
        // the worked example of the OpenStreetMap wiki's "Slippy map tilenames": 35.6590699, 139.7006793 at zoom 18
        HomeMap.Part p = new HomeMap.Part(35.6590699, 139.7006793, 10, 600);
        assertEquals(18, p.zoom);
        assertEquals(232798, (int) p.x);
        assertEquals(103246, (int) p.y);
    }

    @Test public void the_circle_fits_and_few_pictures_are_asked_for() {
        for (int radius : new int[] { 30, 50, 150, 300, 750, 2000 }) {
            HomeMap.Part p = new HomeMap.Part(52.3731, 4.8926, radius, 600);
            double wide = 2 * radius / p.metersPerPx;
            assertTrue(radius + ": " + wide, wide <= 480 && (wide > 239 || p.zoom == 18));
            int n = (HomeMap.Part.last(p.x, 1088) - HomeMap.Part.first(p.x, 1088) + 1) * (HomeMap.Part.last(p.y, 600) - HomeMap.Part.first(p.y, 600) + 1);
            assertTrue(radius + ": " + n + " pictures", n >= 4 && n <= 12);
        }
        assertEquals(16, new HomeMap.Part(52.3731, 4.8926, 150, 600).zoom);
    }
}
