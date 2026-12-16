package es.urjc.etsii.grafo.vrpod.model.solution;

import es.urjc.etsii.grafo.vrpod.model.instance.VRPODInstanceProfitODDependant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VRPODSolutionTest {
    @Test
    void incumbentCopyKeepsTheOriginalImprovementTime() {
        var instance = new VRPODInstanceProfitODDependant("od1rho0.2zeta1.1_C101.txt", 1, 10, 1);
        var solution = new VRPODSolution(instance);
        solution.notifyUpdate(123L);

        assertEquals(123L, solution.cloneSolution().getLastModifiedTime());
    }
}
