package es.urjc.etsii.grafo.mdp.util;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.*;

class RotateListViewTest {
    @Test
    void emptyViewIsExhaustedFromTheStart() {
        var it = new RotateListView<>(List.of()).iterator();
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
    }

    @Test
    void resumesAtTheCursorAndStopsAfterOneRotation() {
        var view = new RotateListView<>(List.of("a", "b", "c"));
        assertEquals("a", view.iterator().next());
        var it = view.iterator();
        assertEquals("b", it.next());
        assertEquals("c", it.next());
        assertEquals("a", it.next());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
        assertEquals("b", view.iterator().next());
    }
}
