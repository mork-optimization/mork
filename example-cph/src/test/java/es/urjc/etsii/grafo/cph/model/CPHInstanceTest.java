package es.urjc.etsii.grafo.cph.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CPHInstanceTest {
    @Test
    void distanceWidensCoordinatesBeforeSubtraction() {
        int[][] nodes = {{Integer.MIN_VALUE, 0, 1}, {Integer.MAX_VALUE, 0, 1}, {Integer.MIN_VALUE + 3, 4, 1}};
        var instance = new CPHInstance("wide", nodes.length, 1, 3, nodes);
        assertEquals(Integer.MAX_VALUE, instance.getDistance(0, 1));
        assertEquals(5, instance.getDistance(0, 2));
    }
}
