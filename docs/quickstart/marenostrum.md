# Run a Mork project on MareNostrum 5

In this example we will see how to prepare an experiment submission to a SLURM based cluster such as Marenostrum 5. This example runs one repetition of `ConstructiveExperiment` on the 51-city instance `eil51.tsp`. All commands in this example should be run in the same local terminal, at the Mork repository root or your project root.

## Set up the cluster paths

Set `login` to your SSH login server. Run `bsc_queues` to see which Slurm accounts and queues (QoS) you can use.

```bash
login=YOUR_USERNAME@alogin1.bsc.es
ssh "$login" bsc_queues
```

In this example we will use an accelerated-partition login node and the `acc_debug` queue for a short run.

Replace the account and GPFS paths below with those assigned to your project. Keep the JDK in project storage so you can reuse it across experiments. Use a scratch or temp folder for inputs and run output.

```bash
account=YOUR_SLURM_ACCOUNT
qos=acc_debug
software=/gpfs/projects/YOUR_PROJECT/YOUR_USERNAME/software
work=/gpfs/scratch/YOUR_PROJECT/YOUR_USERNAME/mork-tsp
ssh "$login" "mkdir -p '$software' '$work/instances'"
```

## Install JDK 25 on GPFS once

We will use a recent Java JDK (25) which usually are not configured or set up on the remote servers. If the cluster's Java modules are older, download a **Linux x64 JDK** on your workstation and copy it to GPFS (if the remote has internet access you can download it directly, but that is not usually the case). For example, we will set up An Adoption or Temurin JDK ([Temurin archive installation guide](https://adoptium.net/installation/archives/)):

```bash
release=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2
archive=OpenJDK25U-jdk_x64_linux_hotspot_25.0.5.1_2.tar.gz
jdk="$software/jdk-25.0.5.1+2"
download=$(mktemp -d)

curl -fL "$release/$archive" -o "$download/$archive"
curl -fL "$release/$archive.sha256.txt" -o "$download/$archive.sha256.txt"
scp "$download/$archive" "$download/$archive.sha256.txt" "$login:$software/"
ssh "$login" "cd '$software' && sha256sum -c '$archive.sha256.txt' &&
  tar -xzf '$archive' && '$jdk/bin/java' -version && '$jdk/bin/javac' -version"
```

The checksum check should print `OK`, and both Java commands should report `25.0.5.1`. Change the Java version to your liking.

## Build and upload the TSP example

Build and upload the project and the instances to use for the experiment: 
```bash
./mvnw -version
# use "./mvnw clean package" directly if your project only has one Maven module (default)
./mvnw -pl example-tsp -am -DskipTests package
# Upload compiled JAR
scp example-tsp/target/tsp-0.23-SNAPSHOT.jar "$login:$work/project.jar"
# Upload your instances, you may need to use -r to recurse folders
scp example-tsp/instances/small/eil51.tsp "$login:$work/instances/"
```


## Submit the experiment

Create the batch script in the remote working directory. Its first argument is the GPFS JDK path. It passes the remaining arguments to Mork and writes results in a separate directory for each Slurm job. The following example will need to be adapted to your project, review all configuration parameters carefully.

```bash
ssh "$login" "cat > '$work/mork.sbatch'" <<'SLURM'
#!/bin/bash
#SBATCH --job-name=mork-tsp
#SBATCH --nodes=1
#SBATCH --ntasks=1
#SBATCH --cpus-per-task=1
#SBATCH --time=00:05:00

set -euo pipefail
export JAVA_HOME="${1:?Pass the GPFS JDK directory as the first argument}"
export PATH="$JAVA_HOME/bin:$PATH"
shift
project="$SLURM_SUBMIT_DIR"
mkdir -p "$project/runs/$SLURM_JOB_ID"
cd "$project/runs/$SLURM_JOB_ID"

exec "$JAVA_HOME/bin/java" -Xmx1g -XX:ActiveProcessorCount="$SLURM_CPUS_PER_TASK" \
  -jar "$project/project.jar" --instances.path.default="$project/instances" \
  --server.address=127.0.0.1 --server.port=0 --event.webserver.stop-on-execution-end=true \
  --solver.parallel-executor=true --solver.n-workers="$SLURM_CPUS_PER_TASK" "$@"
SLURM

job=$(ssh "$login" "cd '$work' &&
  sbatch --parsable --account='$account' --qos='$qos' mork.sbatch '$jdk' \
    --solver.experiments=ConstructiveExperiment --solver.repetitions=1 --solver.benchmark=false")
job=${job%%;*}
echo "$job"
```

## Check the run and retrieve the results

Use `squeue` while the job is queued or running. After it finishes, look for `COMPLETED` and exit code `0:0` in `sacct`. The Slurm log should also show that Mork finished the experiment.

```bash
ssh "$login" "squeue -j '$job'"
ssh "$login" "sacct -j '$job' --format=JobID,State,ExitCode,Elapsed"
ssh "$login" "tail '$work/slurm-$job.out'"
scp -r "$login:$work/runs/$job/results" "./mork-results-$job"
```

The TSP example produces an Excel workbook. In the reference run, the local and cluster runs both reported a tour length of `1646.757142182194`.

For the next experiment, you can reuse the JDK and stage that project's executable JAR, instances, and any auxiliary data in a fresh scratch directory. Remember that a standalone Maven project can be build directly with `./mvnw package`. Pass its experiment name and repetition count to the batch script. Adjust the Slurm time limit, CPU count, and JVM heap to suit the workload, and the Mork configuration parameters to execute the correct experiment with an appropiate number of repetitions and configuration parameters. You can also upload an application.yml file with specific configuration parameters for the remote cluster, or set custom config values as environment variables. See [the config page](../features/config.md) for more details.
