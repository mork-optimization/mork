# Screening trivial instances

Screening is an explicit preparation option when a new selection is needed. Configured nonempty training/comparison datasets and approved project selections skip screening and splitting, locally and over SSH. See the [dataset library](autollm.md#approved-project-dataset-library). Screening uses a fixed SOTA and proposes fresh indexes without changing the original dataset.

## Dashboard and durable jobs

For a local solver, open [Mork Tools](../tools/python.md#launch-tools-from-the-dashboard) and choose **Instance screening**. Supply the original instance pool, a fixed SOTA JSON file, the fast threshold in milliseconds and the training percentage. Review the report, decisions and proposed membership files. The dashboard provides the [separate approval command](#review-and-approve) with the proposal digest. Use the same JAR from the same working directory. Running a job alone never publishes the indexes.

The AutoLLM dashboard can prepare datasets locally or over SSH before a campaign exists. Choose the execution host, committed project/build/artifact and fixed SOTA, then provide the full original pool and training fraction. The dashboard shows build, warmup, initial measurements, confirmations, selection and approval phases, including completed/total measurement counts and last synchronization. It provides the report, every instance decision and downloadable membership lists for campaign review or optional publication to the approved project dataset library.

For programmatic use, `POST /api/autollm/screenings` accepts:

```json
{
  "config": { "project": { "repository": "/absolute/repository", "ref": "COMMIT", "buildCommand": ["./mvnw", "package"], "artifact": "target/project.jar" }, "workspace": "/absolute/controller-workspace", "sotaFile": "/absolute/sota.json", "execution": { "target": "LOCAL", "workers": 32 } },
  "settings": { "python": "/absolute/selector-venv/bin/python3" },
  "inputPath": "/absolute/full-pool.index",
  "trainingFraction": 0.15
}
```

Creation saves a `DRAFT` and returns its ID. Save that ID before `POST /screenings/{id}/resume`. Inspect `GET /screenings` or `/screenings/{id}` after an uncertain response; reuse that job instead of submitting a duplicate. Job settings, mirrors, remote IDs and progress persist under the controller workspace. The same executor and workspace reservation are shared with campaigns. Persistent infrastructure faults pause in `NEEDS_ATTENTION`; resume reattaches saved jobs, and cancellation reconciles their termination and evidence before releasing the reservation.

`GET /screenings/{id}/review` returns the completed report, full decisions, proposed counts, evidence paths and `proposalSha256`. A completed job remains `READY_FOR_REVIEW`; the screening API has no `/approve` operation. Use the mirror's `proposal/proposed-train.index` and `proposal/proposed-test.index` in the campaign draft, then review and approve the campaign. To retain the selection across workspaces and cleanup, use the separate dataset preview/publish workflow. Standalone CLI screening approval remains available below.

The [operator helper](autollm.md#backend-discovery-and-operator-helper) wraps these APIs. Append the following to `python3 .agents/skills/mork-autollm/scripts/mork_autollm.py --workspace /absolute/controller-workspace`:

```text
screening create --config /absolute/campaign.json --settings /absolute/screening-settings.json --input /absolute/full-pool.index --training-fraction 0.15
screening resume --id SAVED_ID
watch --screening SAVED_ID
screening review --id SAVED_ID
```

`--settings` accepts a JSON object such as `{"python":"/absolute/selector-venv/bin/python3"}` and may be omitted to use backend defaults. Creating a job saves a draft. The job finishes at `READY_FOR_REVIEW`; campaign approval or optional library publication follows a separate review. `screening get`, `list` and `cancel` inspect or manage the same saved jobs.

## Choose the final comparison population

Fresh screening uses retained cases for tuning selection and **all retained cases, including training**, for the final comparison. Inconclusive cases remain eligible. If you also need results for trivial cases, use the campaign's final-only option before qualification. The original screening indexes and any saved library entry stay unchanged.

In the dashboard, inspect the proposed case counts and extra work. Keep the existing scope or add the eligible cases. The campaign review also offers **Review trivial cases**. The helper uses the same preview and apply operations. Substitute the current draft ID, then supply the digest from the preview only if you want to make the change.

```text
campaign final-scope --id ID --include-trivial
campaign final-scope --id ID --include-trivial --apply PREVIEW_SHA256
campaign baseline-check --id RETURNED_ID
campaign proposal --id RETURNED_ID --review
```

The preview digest authorizes only the dataset edit. Follow the returned ID, qualify the intended hosts and [review the campaign](autollm.md#review-a-campaign) for a separate approval. To undo, preview with `campaign final-scope --id RETURNED_ID --undo`, then repeat with `--apply` and that new preview digest. Undo removes only cases added by this option. Training order, earlier final order and unrelated manual exclusions are preserved. Added cases follow original-pool order.

For 10 trials and 30 paired repetitions, expanding 448 final cases to 543 adds 28,500 pairs and 57,000 solver runs. With 68 shared training cases, the count outside training rises from 380 to 475. The main comparison uses the entire selected final set. Time limits for added cases and storage estimates need qualification.

An incomplete split, missing original payloads or unverifiable classifications disable the bulk change. Supplied and published datasets keep their exact membership. A selection without verified original screening evidence cannot infer exclusions. Use the row editor for a custom selection and account for every original input. Never edit the original screening indexes in place.

The API uses `GET /api/autollm/campaigns/{id}/final-scope?includeTrivial=true` to preview and `PUT` on the same path with `{"includeTrivial":true,"digest":"PREVIEW_SHA256"}` to apply. Use `false` on both requests for undo. A stale preview requires a new review.

## Remote screening

Choose local or remote workload execution before any measurements. Local preparation and approval continue to use the commands below. For SSH, use the same `autollm.project` and `autollm.execution` settings as the intended campaign, as described in [remote execution](autollm.md#remote-execution-over-ssh).

Run the local application JAR with `--instance-screening`, the additional SSH configuration, an absolute local SOTA file, the full local input pool and an output directory outside that pool. Set `instance-screening.python` to the prepared **remote** Python interpreter. Use `--server.port=0` when the local dashboard already occupies its usual port.

The controller clones the selected committed source locally, transfers Git/submodule snapshots and original archive containers, and builds/tests the baseline remotely. Baseline selection pins the exact commit before the first build. Each fresh build attempt uses an isolated pristine checkout; failed attempts remain as evidence, while unfinished remote jobs rejoin their original identity. Incremental output or corrections inside a failed checkout cannot qualify a baseline. Fix missing sources/resources on a reviewable project branch and select that commit in a new screening job. A committed-baseline receipt binds the commit, tree, submodules, source inputs, command, host, build evidence and executable hash; screening resume and standalone approval verify that receipt. It freezes that executable, then runs the unchanged sequential screening/selection protocol on the server. Remote jobs retain their watchdogs and can be rejoined after connectivity loss. Resume the same command and output directory; do not duplicate a running job.

The command prints the actual local mirror directory, under `<output>/remote-<identity>/proposal`, with the completed report, full lists, proposed indexes and reviewed proposal hash. Its sibling `remote-screening.json` identifies the source commit, frozen JAR, SOTA and execution settings. Preserve this directory, its data and build evidence together; relative published indexes work in the local mirror without editing the reviewed bytes.

Review these completed artifacts locally. Only after explicit user agreement, rerun the local application with `--instance-screening-approve`, the **original output directory**, the same SSH configuration and `--instance-screening.review-sha256=<reviewed hash>`. Approval is delegated to the same server, which checks its host, exact executable and input hashes. The resulting `approved.json` and indexes are mirrored and verified locally.

Set campaign training/comparison paths to the proposed or published indexes, or save their membership in the project library. Campaigns build and validate their selected baseline independently; changing hardware, baseline or SOTA does not force rescreening. Historical timings and exclusions retain their original context. Changing the selected payloads invalidates their saved hashes. Screening itself still uses one sequential JVM even when tuning requests 32 workers.

## Criterion

By default, SOTA runs for **1 second on every input**. An input qualifies for confirmation if it first reaches its best objective within 30 ms (three times the 10 ms fast threshold). Each candidate gets up to 30 fresh runs of **100 ms each**. The initial run can still discover a better objective later in its full second.

For other fast thresholds, the default confirmation limit is ten times the threshold, rounded up to whole milliseconds and capped at the initial limit. Set `instance-screening.confirmation-horizon-millis` (API setting `confirmationHorizonMillis`) to override it. The override must cover the fast threshold and fit within the initial limit. 

For each candidate, take the best objective observed across the initial and confirmation runs. Exclude the input only when strictly more than 95% of confirmation runs reach this **same observed best** before 10 ms: at least 29 of 30, excluding the initial run from that count. Equality uses the declared objective's comparison rules. A better result discovered late changes the common target and can prevent exclusion.

After each completed confirmation, recompute the common target and every completed run's fast-hit status. Stop confirming and retain an instance once exclusion is impossible even if every remaining run were a fast hit. With the defaults, two completed misses are enough: at most 28 of 30 could be fast hits. A later, better target cannot restore those misses. Potentially trivial instances still require all 30 valid confirmations. 

Time to best (TTB) is the first time the objective curve reaches the final best value. A constructive can overrun its budget while finishing a feasible solution. If the worker accepts the run, screening uses the actual timestamp, including in timing summaries. For example, a best value first reached at 3 seconds on the initial run retains the instance immediately. On a confirmation it counts as a miss and can set a better common target for all seeds. An overrun that returns a best value already reached at 5 ms keeps its 5 ms TTB. Failed runs, missing curves and inconsistent timestamps still yield an inconclusive decision. The criterion describes the selected SOTA and host over the completed runs. Better solutions may exist.

## Prepare

Build the chosen example with its autoconfig dependency and a solution validator. For local standalone screening, Mork can prepare its managed Python environment. For a fixed environment or a remote campaign, follow the [Python setup for framework users](../tools/python.md#framework-users) on the execution host and supply the interpreter explicitly. Screening checks that interpreter before measurement and leaves its packages unchanged. Avoid competing measurement jobs.

Verify and record the environment before timing measurements.

```bash
/absolute/path/venv/bin/python3 -c 'import numpy,pandas,sklearn,yellowbrick,matplotlib,seaborn'
/absolute/path/venv/bin/python3 -m pip freeze > /absolute/selector-requirements-frozen.txt
```

Pass the same interpreter to the screening command.

```bash
java -da -jar target/project.jar --instance-screening \
  --instance-screening.sota-file=/absolute/path/sota.json \
  --instances.for-selection=/absolute/path/full-pool.index \
  --instance-screening.output=/absolute/path/screening/run-01 \
  --instance-screening.python=/absolute/path/venv/bin/python3 \
  --event.webserver.stop-on-execution-end=true
```

`sota-file` contains one component JSON object, not a seed array. For these examples, use the previously identified frozen SOTA specification; do not substitute a generated proposal. Input selection defaults to `instances.path.default` when `instances.for-selection` is absent. Files, directories, indexes and archive entries use normal Mork load semantics. Keep output outside the input dataset directory.

One sequential, assertions-disabled worker JVM handles the complete initial pass and all subsequent confirmations. It performs five one-second warm-up runs once, before the first uncached measurement, and reuses the warmed JVM across instances and both phases. Every run builds a fresh algorithm and resets its random seed, metrics and time limit. Loading, algorithm construction, validation and reporting are outside measured time. The SOTA has the same outer restart policy used by AutoLLM comparisons. The worker has the existing AutoLLM process watchdog and heap settings. A process crash or watchdog termination stops preparation without publishing a partial selection; resume the same command to reuse completed measurements in a newly warmed worker.

| Property | Default |
| --- | ---: |
| `instance-screening.threshold-millis` | 10 |
| `instance-screening.candidate-multiplier` | 3 |
| `instance-screening.horizon-millis` | `max(1000, ceil(threshold-millis * candidate-multiplier))` |
| `instance-screening.confirmation-horizon-millis` | `min(horizon-millis, ceil(10 * threshold-millis))` |
| `instance-screening.confirmation-runs` | 30 |
| `instance-screening.fast-fraction` | 0.95 |
| `instance-screening.warmup-repetitions` | 5 |
| `instance-screening.warmup-millis` | 1000 |
| `instances.preliminar-percentage` | 0.15 |
| `solver.seed` | 1234 |

The initial run uses the base seed. Confirmations use base+1 through base+30; warm-up seeds are separate. Resume the same command and output directory to reuse completed runs. Changed inputs, SOTA, executable, host or settings require a new directory. The fingerprint includes the actual input contents, including archive-entry payloads. A directory lock prevents simultaneous writers. Do not rebuild the executable between screening and approval.

After filtering, the existing property-based selector chooses `ceil(15% × retained inputs)` for training. Final testing contains **all retained inputs, including the training inputs**. Training is a subset of testing; overlap is intentional. Small or constant-feature pools use a deterministic bounded-clustering fallback. An empty retained pool or a failed selector produces a report without an approvable selection. A single retained input can belong to both sets.

## Review and approve

The preparation command prints the summary and writes:

- `report.md` and `instances.csv`: criteria, host and SOTA identity, counts, every retained/excluded/inconclusive input, fast-hit counts and reasons. Median, p95 and maximum confirmation TTB summarize only runs attaining the common target; the attainment count identifies unreached targets separately.
- `runs/`: per-run seeds, objectives, runtime and objective curves; `jobs/` retains worker logs and ownership/deadline evidence.
- `manifest.json` and `proposal.json`: frozen provenance and hashes of the reviewed artifacts.
- `proposed-retained.index`, `proposed-train.index`, `proposed-test.index`: portable proposed selections. Original files and indexes remain untouched.

Show the user the summary and detailed lists, obtain explicit agreement, and use the proposal SHA-256 printed by preparation:

```bash
java -da -jar target/project.jar --instance-screening-approve \
  --instance-screening.output=/absolute/path/screening/run-01 \
  --instance-screening.review-sha256=THE_REVIEWED_PROPOSAL_SHA256 \
  --event.webserver.stop-on-execution-end=true
```

Approval verifies the reviewed hashes, original inputs, SOTA, executable and host, checks that testing covers every retained input and includes training, then publishes `retained.index`, `train.index`, `test.index` and `approved.json`. An approval command is an explicit acceptance action; agents must not invoke it without the user's agreement. Changes after review invalidate that acceptance and require review again.

After approval, configure AutoLLM `trainingPath` with `train.index` and `comparisonPath` with `test.index`. Standalone AutoConfig uses `--instances.path.irace=/absolute/path/screening/run-01/train.index`; normal final experiments use their instance path setting with the approved testing index. Index entries are relative to their index files and preserve archive-entry names.

Freeze the reviewed selection across all campaign trials. Approving a selection does not authorize starting a campaign. Never rescreen based on generated algorithm performance. Timings remain specific to the screening host. Requalify the baseline on new hardware and request a new screening only when the study calls for a new selection.

AutoLLM v3 selects one `execution.ssh.screening-server-id` from the configured server list. Only that server needs selector dependencies. Reviewed manifests include the `QUALIFIED_SERVER_POOL` reuse scope: their frozen selection may be shared by independently qualified servers, while screening timings and exclusions retain the original host provenance. Qualification does not establish timing equivalence across machines. Historical approvals remain with their original controller.
