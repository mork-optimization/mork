# App configuration

Instead of hardcoding different values during app compilation, an easy to use configuration mechanism is provided to easily swap different config parameters, experiments, algorithms, etc., at runtime without recompiling the application.
There are multiple ways to pass configuration parameters. For a list of generic available parameters, see the default application.yml provided below.

## How to provide or change configuration at runtime
There are multiple ways to pass config values or override existing ones if already specified. From more priority to less, the following are available:

### Using the command line
```bash
java -jar myproject.jar --seed=1235 --instances.path.default=/results
```
or using Java properties

```
java -Dseed=1235 -Dinstances.path.default=/results -jar myproject.jar
```

> Remember: command line config properties always take precedence over any configuration file. If any property is already specified for example in the application.yml, the corresponding value is overriden.

### Using environment variables
```bash
export INSTANCES_PATH_DEFAULT="/results"
java -jar myproject.jar
```
Note that the equivalent environment variable for a property is calculated as: `-` are removed, `.` replaced with `_`, and the string is uppercased.
Environment variables can useful for configuring a given environment for all experiments. Example: if I have a powerful server with 96 real cores (no hyper-threading)
I can export the property `SOLVER_NWORKERS`, and `SOLVER_PARALLELEXECUTOR`, such as:
```bash
export SOLVER_PARALLELEXECUTOR=true
export SOLVER_NWORKERS=96
```
This way, any experiment launched in this machine will automatically use the parallel executor with 96 cores. This can be automated using `.bashrc` if using Bash, or `.zshrc` if using zsh.

### Using a configuration file
Place an `application.yml` on the same folder as the jar. Any property or configuration parameter in this `application.yml` overrides the corresponding value of the packaged `application.yml` inside the jar.

## Extending the configuration or adding custom values

You may add and use any custom config property inside your implementation. The value for the custom config parameter can be provided with any of the methods explained above. In order to retrieve the config value for any given key at runtime, use the static methods inside the `ConfigService` class.

## Advanced

The app configuration system is inherited from Spring Boot. Everything that can be done as specified in the Spring Boot docs can be done in Mork. See https://docs.spring.io/spring-boot/docs/current/reference/html/features.html#features.external-config for a full reference.

## Reference configuration
The following is a reference configuration as can be found in the generated project. All properties should be properly documented, open an issue or a PR if something is not clear to modify the default configuration file.

```yml
# Defines any custom property or configuration for the current problem.
# The config values can be retrieved at runtime, for example inside the experiment
# See https://docs.mork-optimization.com/dev/features/config/ for more details
custom:
  my-property: 'myvalue'

instances:

  # Loads all instances in RAM before starting each experiment.
  # Can be disabled for example in problems where instances are huge in order to save some RAM.
  # Warning: Disabling it reverts instance solve order to instance path (lexicographically)
  preload: true

  path:
    # Default instance path for all experiments, can be overridden.
    default: 'instances'

    # Shared instance for JVM warm-up and AutoLLM probes. Empty selects the fastest to load.
    reference: ''

    # Override default instance path only for the experiment declared in file PreliminarExperiment.java
    # If an experiment does not have a specific path the default will be used. Example:
    # PreliminarExperiment: './instances/preliminar'


solver:
  # Global random seed to ensure reproducibility
  seed: 1234

  # Random generator provider, see RandomType enum for a full list of available implementations
  random-type: default

  # Which experiments should be executed? .* --> All.
  # Experiment names default to the class name in which they are declared unless overridden.
  # Tip, you may use a Regex, example: Preeliminar.*
  experiments: '.*'

  # How many times should each experiment be repeated. Recommended a minimum of 30
  repetitions: 100

  # Use parallel executor DISABLE IF THE ALGORITHM IS ALREADY PARALLELIZED
  # Valid Values: true, false
  parallelExecutor: false

  # Number of workers to use if parallelExecutor is enabled
  # any number between 1 and MAX_INT, or -1 to automatically decide at runtime (available threads / 2)
  nWorkers: -1

  # Reuse or run SciMark in this JVM before solving. False skips benchmark access entirely.
  benchmark: true

  # JVM warm-up before measured experiment executions.
  # Uses instances.path.reference, or the fastest-loading configured instance.
  warmup:
    enabled: false
    repetitions: 5
    # Optional warm-up time limit in milliseconds. Set 0 to use normal time control behavior.
    max-millis: 0

  # Autoconfig properties
  ## Tree depth when using automatic configuration
  tree-depth: 1000
  ## Max derivation repetitions when using automatic configuration.
  ## If 0, disables recursion.
  max-derivation-repetition: 1
  ## Number of experiments to execute for each parameter available for tuning after transformed into irace space.
  experiments-per-parameter: 200
  ## Minimum number of experiments to run.
  minimum-number-of-experiments: 10000
  ## For each solution generated by any algorithm, ignore this millis in the area calculation.
  ## WARNING: Any algorithm that does not report an o.f value before this limit is reached is considered invalid
  ignore-initial-millis: 10000
  ## Area will be measured in interval [ignoreInitialMillis, ignoreInitialMillis+intervalDurationMillis]
  ## Automatic tuning uses the sum of the two durations as a cooperative execution budget.
  interval-duration-millis: 50000
  ## Scale o.f AUC using natural logarithm
  log-scale-area: true
  ## Restart algorithms that finish early during automatic tuning, sharing the same deadline.
  autorestart: true
  # End autoconfig properties

  # Validate automatic restarts in tuning, AutoLLM and screening. Manual wrappers have their own setting.
  validate-restarts: true

  # Enable or disable metrics tracking. Force enabled if using autoconfig.
  metrics: false

# IRACE integration configuration. To enable IRACE tuning mode, run with --irace or --autoconfig.
irace:
  # Note: The 'enabled' property is deprecated and no longer used.
  # Use --irace or --autoconfig to activate IRACE tuning mode, or --follower for controller-only mode.
  # enabled: false

  # Maximum number of algorithm executions
  maxExperiments: 10000

  # Enable the TimeLimitCalculator budget during manual tuning. A calculator is required if true.
  # Automatic tuning always uses its own cooperative execution budget.
  timecontrol: false

# Event system integrations/configuration
event:
  # Stop webserver after all work is done?
  # If true, app will stop after all experiments finish executing, and front end will stop loading. (DEFAULT)
  # If false, webserver will keep executing, and front will be available until manually stopped by the user.
  webserver:
    stopOnExecutionEnd: true

  # Enable message notifications to any given user on experiment end. See
  telegram:
    # If false bot is completely disabled
    enabled: false
    # Token returned by @BotFather
    token: ''
    # Chat where we will send notifications
    chatId: ''

# Experiment execution DOES NOT (usually) END if an uncontrolled exception is propagated
# The error is logged, and we try to keep solving
errors:
  # Write exceptions and errors with their context to disk?
  errorsToFile: true

  # Path where all errors or exceptions encountered during experiment execution will be exported
  folder: 'errors'

# Set default server port (change if there is multiple Mork instances running)
server:
  port : 8080
```

## JVM benchmark

When `solver.benchmark` is enabled, Mork reads `.mork/.benchmark` relative to the
working directory. A valid measurement is reused; missing, invalid, or incompatible
data causes a new SciMark measurement. Invalid files are removed before measurement.
The old working-directory `.benchmark` file is ignored.

SciMark executes synchronously in the current JVM, before solving, using the existing
single-pass, small-dataset configuration and two-second minimum kernel timing target.
It uses `solver.seed` converted to a 32-bit integer, as before. No additional warmup,
repetitions, worker JVM, refresh option, or time limit is introduced. The timing target
is not a bound on total benchmark duration.

The versioned JSON file stores the effective seed, SciMark version and problem sizes,
measurement timestamp, individual kernel scores, and composite score. Reuse requires
matching hostname, CPU model, processor count, operating system, Java/JVM versions,
maximum heap, and a fingerprint of JVM startup arguments. The arguments themselves
are not saved, because they can contain credentials. If host identity cannot be
determined, Mork measures without saving or reusing a file. There is no automatic
expiry; changes to recorded inputs or environment trigger remeasurement.

Writes use a temporary sibling file and atomic replacement. There are no locks or
`tmp`/`cache` subdirectories; a project is expected to run once at a time. A storage
failure still leaves the measured result available for the current report. An
ordinary benchmark failure is reported as unavailable and solving continues.
`mvn clean -Pultraclean` removes benchmark data specifically, preserving the other
contents of `.mork`, including approved datasets and AutoLLM ownership information.

Excel reports use the measurement selected for the execution, including whether it
was reused, its timestamp, and its per-kernel scores. System information remains
available when benchmarking is disabled. Offline reports use explicitly supplied
execution metadata and show **Not recorded** when no measurement was saved with the
execution; they never substitute a benchmark from the reporting machine.

Scores are approximate MFLOPS for single-threaded numerical Java workloads, not a
solver-performance guarantee or a conversion factor for experiment runtimes. See
the [SciMark documentation](https://math.nist.gov/scimark2/about.html).
