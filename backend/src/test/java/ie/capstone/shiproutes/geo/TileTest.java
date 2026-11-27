package ie.capstone.shiproutes.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class TileTest {

    @Test
    void usesTheGridOfTheEverGivenTest() {
        // data.py keys: longitude bands from -180, latitude bands from -85.
        assertEquals("100,-5,110,5", Tile.containing(104.36, 1.38, 10).key());
        assertEquals("30,25,40,35", Tile.containing(32.59, 29.70, 10).key());
        assertEquals("0,45,10,55", Tile.containing(4.0, 51.98, 10).key());
        assertEquals("-10,35,0,45", Tile.containing(-5.6, 36.0, 10).key());
    }

    @Test
    void parsesAndPrintsKeys() {
        Tile t = Tile.parse("-20,15,-10,25");
        assertEquals(-20, t.west());
        assertEquals(15, t.south());
        assertEquals(10, t.size());
        assertEquals("-20,15,-10,25", t.key());
        assertEquals(-15, t.centreLon());
        assertEquals(20, t.centreLat());
    }

    @Test
    void ringsHaveEightThenSixteenTiles() {
        Tile t = Tile.parse("50,5,60,15");
        assertEquals(8, t.ring(1).size());
        assertEquals(16, t.ring(2).size());
        assertEquals(8, new HashSet<>(t.ring(1)).size());
        assertTrue(t.ring(1).contains(Tile.parse("40,5,50,15")));
    }

    @Test
    void ringsWrapAcrossTheAntimeridian() {
        List<Tile> ring = Tile.parse("170,-5,180,5").ring(1);
        assertTrue(ring.contains(Tile.parse("-180,-5,-170,5")));
        assertTrue(ring.contains(Tile.parse("-180,5,-170,15")));
    }

    @Test
    void ringsStopAtThePolarCaps() {
        Tile top = Tile.parse("0,75,10,85");
        assertTrue(top.ring(1).stream().allMatch(t -> t.north() <= 85));
        assertEquals(5, top.ring(1).size());
    }

    @Test
    void quartersCoverTheTile() {
        Tile t = Tile.parse("40,5,50,15");
        List<Tile> q = t.quarters();
        assertEquals(4, q.size());
        assertEquals("40,5,45,10", q.get(0).key());
        assertEquals("45,10,50,15", q.get(3).key());
        assertEquals("40,5,42.5,7.5", q.get(0).quarters().get(0).key());
        assertEquals(t, q.get(3).parent10());
    }

    @Test
    void containsAndLongitudeHelpers() {
        Tile t = Tile.parse("-180,-5,-170,5");
        assertTrue(t.contains(180, 0));
        assertFalse(t.contains(-170, 0));
        assertEquals(-20, Tile.deltaLon(175, 155));
        assertEquals(20, Tile.deltaLon(170, -170));
    }

    @Test
    void seaMaskSkipsTilesThatAreAllLand() {
        SeaTiles sea = new SeaTiles();
        assertTrue(sea.isSea(Tile.parse("100,-5,110,5")));   // Singapore Strait
        assertTrue(sea.isSea(Tile.parse("30,15,40,25")));    // Red Sea
        assertFalse(sea.isSea(Tile.parse("10,15,20,25")));   // Sahara
        assertTrue(sea.isSea(Tile.parse("30,15,35,20")));    // sub-tiles follow their parent
        assertTrue(sea.count() > 500);
    }
}
