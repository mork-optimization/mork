package es.urjc.etsii.grafo.tsptw.model;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;

import static es.urjc.etsii.grafo.tsptw.model.TSPTWTestUtil.*;
import static org.junit.jupiter.api.Assertions.*;

class TSPTWFractionalWindowsTest {
    @BeforeEach void setUp() { initialize(); }
    @AfterEach void tearDown() { cleanup(); }

    @Test
    void fractionalWindowsPreserveWaitingAndFeasibilityAtTheDeadline() throws Exception {
        var text = """
                4
                0 0.25 0.25 0.25
                0.25 0 0.25 0.25
                0.25 0.25 0 0.25
                0.25 0.25 0.25 0
                0 1.125
                0.375 0.375
                0 0.625
                0 0.875
                """;
        var instance = new TSPTWInstanceImporter().importInstance(
                new BufferedReader(new StringReader(text)), "fractional");
        assertEquals(0.375, instance.getWindowStart(1));
        assertEquals(0.625, instance.getWindowEnd(2));
        assertTrue(instance.isSymmetric());
        assertFalse(instance.isTimeWindowInfeasible(1, 2));
        var solution = tour(instance, 1, 2, 3);
        assertEquals(0, solution.constraint_violations());
        assertEquals(1.0, solution.cost());
        assertEquals(1.125, solution._makespan[4]);
        assertConsistent(solution);
        assertTrue(new TSPTWSolutionValidator().validate(solution).isValid());

        solution.swap(1);
        assertEquals(1, solution.constraint_violations());
        assertEquals(0.125, solution.infeasibility());
        assertConsistent(solution);
    }
}
