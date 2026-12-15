package es.urjc.etsii.grafo.metrics;

import es.urjc.etsii.grafo.solution.Objective;
import es.urjc.etsii.grafo.solution.SolutionValidator;
import es.urjc.etsii.grafo.solution.ValidationResult;
import es.urjc.etsii.grafo.testutil.TestInstance;
import es.urjc.etsii.grafo.testutil.TestSolution;
import es.urjc.etsii.grafo.util.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObjectiveRecordingTest {
    private final TestInstance instance = new TestInstance("test");
    private int validations;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        Context.reset();
        Metrics.enableMetrics();
        var cost = Objective.<TestSolution, TestInstance>ofMinimizing("cost", s -> s.getScore(0));
        var profit = Objective.<TestSolution, TestInstance>ofMaximizing("profit", s -> s.getScore(1));
        Context.Configurator.setObjectives(true, new Objective[]{cost, profit});
        Metrics.register("cost", time -> new DeclaredObjective("cost", cost.getFMode(), time));
        Metrics.register("profit", time -> new DeclaredObjective("profit", profit.getFMode(), time));
        Metrics.resetMetrics();
        Context.Configurator.setValidator(new SolutionValidator<TestSolution, TestInstance>() {
            @Override
            public ValidationResult validate(TestSolution solution) {
                validations++;
                return solution.getScore(0) > 0 ? ValidationResult.ok() : ValidationResult.fail("Invalid cost");
            }
        });
    }

    @AfterEach
    void tearDown() {
        Metrics.disableMetrics();
        Context.reset();
    }

    private void record(double cost, double profit) {
        Metrics.addCurrentObjectives(new TestSolution(instance, new double[]{cost, profit}));
    }

    @Test
    void validateOnceWhenAnyObjectiveImprovesAndSkipTiesAndWorseResults() {
        record(5, 10);
        record(5, 10);
        record(6, 9);
        assertEquals(1, validations);

        record(6, 11);
        record(4, 12);
        assertEquals(3, validations);
        assertEquals(2, Metrics.get("cost").getValues().size());
        assertEquals(3, Metrics.get("profit").getValues().size());
    }

    @Test
    void invalidCandidatesCannotSeedOrImproveAnyCurve() {
        record(0, 20);
        assertTrue(Metrics.get("cost").getValues().isEmpty());
        assertTrue(Metrics.get("profit").getValues().isEmpty());

        record(5, 10);
        record(0, 20);
        record(4, 11);
        assertEquals(4, Metrics.get("cost").getValues().last().value());
        assertEquals(11, Metrics.get("profit").getValues().last().value());
    }
}
