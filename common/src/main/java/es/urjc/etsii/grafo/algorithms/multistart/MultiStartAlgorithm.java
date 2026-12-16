package es.urjc.etsii.grafo.algorithms.multistart;

import es.urjc.etsii.grafo.algorithms.Algorithm;
import es.urjc.etsii.grafo.annotations.IntegerParam;
import es.urjc.etsii.grafo.annotations.ProvidedParam;
import es.urjc.etsii.grafo.create.builder.SolutionBuilder;
import es.urjc.etsii.grafo.exception.IllegalAlgorithmConfigException;
import es.urjc.etsii.grafo.io.Instance;
import es.urjc.etsii.grafo.solution.Objective;
import es.urjc.etsii.grafo.solution.Solution;
import es.urjc.etsii.grafo.util.Context;
import es.urjc.etsii.grafo.util.TimeControl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Repeat an algorithm and keep the best solution that passes the configured validator.
 *
 * @param <S> Solution class
 * @param <I> Instance class
 */
public class MultiStartAlgorithm<S extends Solution<S,I>, I extends Instance> extends Algorithm<S, I> {

    private static final Logger log = LoggerFactory.getLogger(MultiStartAlgorithm.class);

    /**
     * Algorithm
     */
    protected final Algorithm<S, I> algorithm;

    /**
     * Maximum number of iterations
     */
    protected final int maxIterations;

    /**
     * Minimum number of iterations
     */
    protected final int minIterations;

    /**
     * Maximum number of iteration without improving. When the algorithm has been executed this number of time
     * without finding a new best solution, the multistart procedure ends.
     */
    protected final int maxIterationsWithoutImproving;

    /**
     * Objective to optimize in the multistart algorithm
     */
    protected final Objective<?,S,I> objective;
    private final boolean validateRestarts;

    /**
     * Use the {@link MultiStartAlgorithmBuilder} class to generate a MultiStart Algorithm
     *
     * @param algorithmName                 algorithm name
     * @param algorithm                     algorithm
     * @param maxIterations                 maximum number of iterations
     * @param minIterations                 minimum number of iteration the algorithm will be run. Must be less or equatl than the maximum number of iterations.
     * @param maxIterationsWithoutImproving number of iterations the algorithm should be run without improving before stop
     */
    // always used in autoconfig context, wrapping the generated algorithms, because we may have free time at the end of the run
    public MultiStartAlgorithm(
            @ProvidedParam String algorithmName,
            Objective<?,S,I> objective,
            Algorithm<S, I> algorithm,
            @IntegerParam(min = 1, max = 1_000_000) int maxIterations,
            @IntegerParam(min = 1, max = 1_000_000) int minIterations,
            @IntegerParam(min = 1, max = 1_000_000) int maxIterationsWithoutImproving
    ) {
        this(algorithmName, objective, algorithm, maxIterations, minIterations, maxIterationsWithoutImproving, true);
    }

    /** Set validateRestarts to false to skip candidate checks in this wrapper only. */
    public MultiStartAlgorithm(String algorithmName, Objective<?,S,I> objective, Algorithm<S,I> algorithm,
                               int maxIterations, int minIterations, int maxIterationsWithoutImproving,
                               boolean validateRestarts) {
        super(algorithmName);
        checkParameters(maxIterations, minIterations, maxIterationsWithoutImproving);
        this.objective = objective;
        this.algorithm = algorithm;
        this.maxIterations = maxIterations;
        this.minIterations = minIterations;
        this.maxIterationsWithoutImproving = maxIterationsWithoutImproving;
        this.validateRestarts = validateRestarts;
    }

    /**
     * Method to check if the termination criteria of the multistart procedure are correct.
     *
     * @param maxIterations                 maximum number of iterations
     * @param minIterations                 minimum number of iteration the algorithm will be run. Must be less or equatl than the maximum number of iterations.
     * @param maxIterationsWithoutImproving number of iterations the algorithm should be run without improving before stop
     */
    private void checkParameters(int maxIterations, int minIterations, int maxIterationsWithoutImproving) {
        if (minIterations <= 0) {
            throw new IllegalAlgorithmConfigException("The minimum number should be greater than 0");
        }
        if (maxIterationsWithoutImproving <= 0) {
            throw new IllegalAlgorithmConfigException("The number of iterations without improving should be greater than 0");
        }
        if (maxIterations <= 0) {
            throw new IllegalAlgorithmConfigException("The number of iterations should be greater than 0");
        }
        if (minIterations > maxIterations) {
            throw new IllegalAlgorithmConfigException("The minimum number of iterations should be lower than the maximum number of iterations");
        }
    }


    /**
     * Evaluate each completed start before deciding whether there is time for another one.
     * The wrapper's own setting controls whether potential improvements need validation.
     */
    @Override
    public S algorithm(I instance) {
        S best = null;
        S candidate;
        int iteration = 0;
        int lastImprovement = 1;
        do {
            iteration++;
            candidate = algorithm.algorithm(instance);
            boolean improves = best == null || objective.isBetter(candidate, best);
            if (improves && passesRestartValidation(candidate)) {
                // A restart may reuse and mutate its previous solution.
                best = candidate.cloneSolution();
                lastImprovement = iteration;
            }
            printStatus(iteration, best);
        } while (!shouldStop(iteration, iteration - lastImprovement));

        // If every start failed, preserve the validator's reason for the caller's final check.
        return best != null ? best : candidate;
    }

    private boolean passesRestartValidation(S candidate) {
        if (!validateRestarts) {
            return true;
        }
        var validator = Context.Configurator.<S,I>getValidator();
        return validator == null || validator.validate(candidate).isValid();
    }

    private boolean shouldStop(int iteration, int iterationsWithoutImprovement) {
        if (TimeControl.isTimeUp() || iteration >= maxIterations) {
            return true;
        }
        return iteration >= minIterations && iterationsWithoutImprovement >= maxIterationsWithoutImproving;
    }

    /** {@inheritDoc} */
    @Override
    public String toString() {
        return "MA{" +
                "name=" + getName() +
                ", maxIter=" + maxIterations +
                ", minIter=" + minIterations +
                ", maxIterWoutImp=" + maxIterationsWithoutImproving +
                ", alg=" + algorithm +
                "}";
    }

    /** Log the current iteration and the best solution, or null until one is accepted. */
    protected void printStatus(int iteration, S solution) {
        log.debug("\t\t{}: {}", iteration, solution);
    }

    /**
     * {@inheritDoc}
     *
     * This method propagates the builder so that it can be used by other algorithms.
     */
    @Override
    public void setBuilder(SolutionBuilder<S, I> builder) {
        super.setBuilder(builder);
        this.algorithm.setBuilder(builder);
    }
}
