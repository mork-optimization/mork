package es.urjc.etsii.grafo.algorithms;

import es.urjc.etsii.grafo.algorithms.multistart.MultiStartAlgorithmBuilder;
import es.urjc.etsii.grafo.config.SolverConfig;
import es.urjc.etsii.grafo.create.builder.SolutionBuilder;
import es.urjc.etsii.grafo.exception.InvalidSolutionException;
import es.urjc.etsii.grafo.solution.Objective;
import es.urjc.etsii.grafo.solution.SolutionValidator;
import es.urjc.etsii.grafo.solution.ValidationResult;
import es.urjc.etsii.grafo.testutil.TestInstance;
import es.urjc.etsii.grafo.testutil.TestMove;
import es.urjc.etsii.grafo.testutil.TestSolution;
import es.urjc.etsii.grafo.util.Context;
import es.urjc.etsii.grafo.util.TimeControl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.*;

class MultiStartAlgorithmTest {

    private final TestInstance testInstance = new TestInstance("testinstance");
    private final TestSolution testSolution = new TestSolution(testInstance);
    private static final Objective<?,TestSolution,TestInstance> maxObj = Objective.ofMaximizing("TestMax", TestSolution::getScore, TestMove::getScoreChange);
    private static final Objective<?,TestSolution,TestInstance> minObj = Objective.ofMinimizing("TestMin", TestSolution::getScore, TestMove::getScoreChange);
    private Algorithm<TestSolution, TestInstance> algorithm;
    private final List<Double> checkedScores = new ArrayList<>();

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUpAlgorithm() {
        Context.reset();
        Context.Configurator.setObjectives(maxObj);
        algorithm = Mockito.mock(Algorithm.class);
        when(algorithm.algorithm(testInstance)).thenReturn(testSolution);
    }

    @AfterEach
    void cleanUp() {
        TimeControl.remove();
        Context.reset();
    }

    private void requirePositiveScore() {
        Context.Configurator.setValidator(new SolutionValidator<TestSolution, TestInstance>() {
            @Override
            public ValidationResult validate(TestSolution solution) {
                checkedScores.add(solution.getScore());
                return solution.getScore() > 0 ? ValidationResult.ok() : ValidationResult.fail("Nonpositive score");
            }
        });
    }

    private TestSolution minimize(int patience) {
        return new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterations(10)
                .withMaxIterationsWithoutImproving(patience)
                .withObjective(minObj)
                .build(algorithm).algorithm(testInstance);
    }

    @Test
    void onlyPotentialImprovementsNeedValidation() {
        requirePositiveScore();
        var starts = List.of(0, 5, 5, 8, 3, -1, 3, 5).iterator();
        when(algorithm.algorithm(testInstance)).thenAnswer(call -> new TestSolution(testInstance, starts.next()));

        Assertions.assertEquals(3, minimize(3).getScore());
        Assertions.assertEquals(List.of(0.0, 5.0, 3.0, -1.0), checkedScores);
    }

    @Test
    void invalidStartsCannotBlockFeasibleImprovementsOrResetPatience() {
        requirePositiveScore();
        when(algorithm.algorithm(testInstance))
                .thenReturn(new TestSolution(testInstance, 0), new TestSolution(testInstance, 5),
                        new TestSolution(testInstance, 3), new TestSolution(testInstance, -1));

        Assertions.assertEquals(3, minimize(1).getScore());
        verify(algorithm, times(4)).algorithm(testInstance);
    }

    @Test
    void acceptsFeasibleImprovementThatFinishesAfterExpiryAndStopsRestarting() {
        requirePositiveScore();
        when(algorithm.algorithm(testInstance)).thenReturn(new TestSolution(testInstance, 5)).thenAnswer(call -> {
            TimeControl.setMaxExecutionTime(-1, TimeUnit.NANOSECONDS);
            TimeControl.start();
            return new TestSolution(testInstance, 3);
        });

        Assertions.assertEquals(3, minimize(5).getScore());
        verify(algorithm, times(2)).algorithm(testInstance);
    }

    @Test
    void allInvalidStartsRemainInvalidForFinalValidation() {
        requirePositiveScore();
        var result = minimize(2);
        verify(algorithm, times(3)).algorithm(testInstance);
        var failure = Assertions.assertThrows(InvalidSolutionException.class, () -> Context.validate(result));
        Assertions.assertTrue(failure.getMessage().contains("Nonpositive score"));
    }

    @Test
    void disablingRestartValidationAppliesOnlyToTheSelectedWrapper() {
        requirePositiveScore();
        var unchecked = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withObjective(minObj)
                .withRestartValidation(false)
                .withMaxIterations(3)
                .build(algorithm);
        var scores = List.of(4, -1, 2).iterator();
        when(algorithm.algorithm(testInstance)).thenAnswer(call -> {
            testSolution.setScore(scores.next());
            return testSolution;
        });

        var result = unchecked.algorithm(testInstance);
        Assertions.assertEquals(-1, result.getScore());
        Assertions.assertThrows(InvalidSolutionException.class, () -> Context.validate(result));

        doReturn(new TestSolution(testInstance, 4), new TestSolution(testInstance, -1)).when(algorithm).algorithm(testInstance);
        Assertions.assertEquals(4, minimize(1).getScore());
    }

    @Test
    void manualWrapperKeepsItsDefaultWhenAutomaticRestartValidationIsOff() {
        var environment = new MockEnvironment().withProperty("solver.validate-restarts", "false");
        var solver = Binder.get(environment).bind("solver", SolverConfig.class).get();
        Context.Configurator.setSolverConfig(solver);
        requirePositiveScore();
        when(algorithm.algorithm(testInstance)).thenReturn(new TestSolution(testInstance, 4), new TestSolution(testInstance, -1));

        Assertions.assertFalse(solver.isValidateRestarts());
        Assertions.assertEquals(4, minimize(1).getScore());
        Assertions.assertEquals(List.of(4.0, -1.0), checkedScores);
    }

    @Test
    void withoutValidatorUsesOnlyTheObjective() {
        when(algorithm.algorithm(testInstance)).thenReturn(new TestSolution(testInstance, 1), new TestSolution(testInstance, -1));
        Assertions.assertEquals(-1, minimize(1).getScore());
    }

    @Test
    void disablingContextChecksDoesNotOverrideRestartValidation() {
        requirePositiveScore();
        Context.Configurator.disableValidation();
        when(algorithm.algorithm(testInstance)).thenReturn(new TestSolution(testInstance, 1), new TestSolution(testInstance, -1));
        Assertions.assertEquals(1, minimize(1).getScore());
        Assertions.assertEquals(List.of(1.0, -1.0), checkedScores);
    }

    @Test
    void testIllegalParameters() {
        // Legal
        int minNumberOfIterations = 1;
        int maxNumberOfIterations = 100;
        int maxIterWithoutImprovement = 100;

        // Illegal
        int _minNumberOfIterations = -1;
        int _maxNumberOfIterations = 0;
        int _maxIterWithoutImprovement = 0;
        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(_maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(_minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(_maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(_maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(null)
                .build(algorithm));

        Assertions.assertDoesNotThrow(() -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertThrows(IllegalArgumentException.class, () -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMinIterations(51)
                .withMaxIterations(50)
                .build(algorithm));

        Assertions.assertDoesNotThrow(() -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMinIterations(50)
                .withMaxIterations(50)
                .withObjective(maxObj)
                .build(algorithm));

        Assertions.assertDoesNotThrow(() -> new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMinIterations(50)
                .withMaxIterations(50)
                .withObjective(minObj)
                .build(algorithm));

    }

    @Test
    void checkMinimumAndMaxNumberOfIterations() {
        int minNumberOfIterations = 30;
        int maxNumberOfIterations = 80;
        int maxIterWithoutImprovement = 1000;
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm);
        multistart.algorithm(testInstance);
        verify(algorithm, atLeast(minNumberOfIterations)).algorithm(testInstance);
        verify(algorithm, atMost(maxNumberOfIterations)).algorithm(testInstance);
    }

    @Test
    void checkMinimumStopNotImprovement() {
        int minNumberOfIterations = 30;
        int maxNumberOfIterations = 10_000_000;
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(1)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm);
        multistart.algorithm(testInstance);
        verify(algorithm, times(minNumberOfIterations)).algorithm(testInstance);
    }

    @Test
    void checkMaxNumberOfIterations() {
        int minNumberOfIterations = 1;
        int maxNumberOfIterations = 100;
        int maxIterWithoutImprovement = 100;
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMinIterations(minNumberOfIterations)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm);
        multistart.algorithm(testInstance);
        verify(algorithm, times(maxNumberOfIterations)).algorithm(testInstance);
    }

    @Test
    void checkStopByMaxTime() {
        int maxNumberOfIterations = 10_000_000;
        int maxIterWithoutImprovement = 10_000_000;
        int maxTime = 10;
        TimeUnit timeUnit = TimeUnit.MILLISECONDS;
        TimeControl.setMaxExecutionTime(maxTime, timeUnit);
        TimeControl.start();
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withMaxIterations(maxNumberOfIterations)
                .withObjective(maxObj)
                .build(algorithm);
        long startTime = System.nanoTime();
        multistart.algorithm(testInstance);
        long endTime = System.nanoTime();
        long ellapsed = (endTime - startTime) / 1_000_000;
        TimeControl.remove();
        Assertions.assertTrue(ellapsed < 50, "Does not stop after 10 millis");
        Assertions.assertTrue(ellapsed > 5, "Stops in less than 5 millis");
    }

    @Test
    void checkStopByMaxIterWithoutImprovement() {
        int maxIterWithoutImprovement = 1;
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(maxIterWithoutImprovement)
                .withObjective(maxObj)
                .build(algorithm);
        multistart.algorithm(testInstance);
        // Execute twice: First solution is null, improves, second time does not improve, end
        verify(algorithm, times(2)).algorithm(testInstance);
    }

    @Test
    void checkSetsBuilder(){
        var multistart = new MultiStartAlgorithmBuilder<TestSolution, TestInstance>()
                .withMaxIterationsWithoutImproving(100)
                .withObjective(maxObj)
                .build(algorithm);
        SolutionBuilder<TestSolution, TestInstance> builder = new SolutionBuilder<>() {
            @Override
            public TestSolution initializeSolution(TestInstance instance) {
                return new TestSolution(instance);
            }
        };
        verify(algorithm, times(0)).setBuilder(any());
        multistart.setBuilder(builder);
        verify(algorithm, times(1)).setBuilder(any());
    }

}
