---
name: mork-autollm
description: Prepare, run, inspect, diagnose, and resume Mork AutoLLM campaigns locally or over SSH.
---

# Mork AutoLLM

If assigned generation or repair within a trial, follow that task’s prompt in the assigned checkout. Run the supplied write check first on every turn, including resumes. If it fails, return `BLOCKED` with the diagnostic. Report the full current catalog of new algorithm components and any limitations. Leave campaign operations and approval to the operator.

For campaign work, use [the helper](scripts/mork_autollm.py). Mork owns generation, repairs, execution and checkpoints. Read this entrypoint once, then use command help or relevant sections of the [AutoLLM guide](../../../docs/features/autollm.md) and [screening guide](../../../docs/features/instance-screening.md). Resolve guides in the checkout when installed separately.

## Prepare and approve

Reuse established hosts, workspaces, resource limits and authorization. Preserve the user's checkout. Trials use committed source. Keep generation agents, credentials and transcripts local. For a new configuration, pass `config --agent CODEX` when this skill runs in Codex, or `config --agent CLAUDE_CODE` when it runs in Claude Code. Explicit user settings take precedence. Never infer the agent from installed binaries. Preserve the saved generator when opening a draft from another client. An explicit agent switch clears the inherited model and effort.

Identify the requested action, repository/module, build argument array, executable, fixed SOTA, seeds, study size and original input pool. Ask together about missing decisions, including ambiguous tuning versus final limits. Preserve the requested trial count independently of available hosts. Set `generation.stockControl=true` only for an explicitly requested control that tunes the unchanged baseline without an agent. Never use it to bypass a generation failure.

Use `backend status` to distinguish the saved address from live health; `backend start` discovers or launches a compatible controller. Restart through saved metadata with `backend restart`. Preserve unrelated controllers and use the matching operator for historical checkpoint versions.

Check the explicitly configured training and comparison datasets first (`autollm.training-path` / `comparison-path`, or named `instances.path.irace` / `autollm-comparison`). When both are valid, preserve their exact membership and skip screening and splitting, for LOCAL and SSH. Sets may be disjoint or overlapping. Do not infer a selection from the default raw pool or silently replace missing indexes.

Use `dataset list --config FILE` to discover approved project selections across workspaces. `dataset get --config FILE --id ID` verifies a saved entry and returns reusable paths. To save a supplied or screened selection, run `dataset preview --config FILE --name NAME`, show the exact membership, provenance and digest, obtain explicit user approval, then `dataset publish --config FILE --name NAME --digest DIGEST`. Library payloads survive campaign cleanup; saving a selection does not approve a campaign. Baseline/SOTA/host changes permit dataset reuse, while each campaign still builds and validates its own baseline. Historical screening timings retain their original context.

Only when a new selection is needed, build the selected committed baseline from a pristine checkout, then screen the original pool using Mork’s warmed-worker protocol. Put baseline corrections on a reviewable branch and select its commit. Use the proposed indexes directly without requiring library publication. Keep inconclusive inputs. Fresh comparisons default to all retained cases, including training.

Create a draft from the server-returned canonical configuration. Before qualification, offer to include verified trivial cases in finals only. Preview `campaign final-scope --id ID --include-trivial` or `--undo` for prior additions. Show the impact and any unavailable reason. For a requested change, repeat with `--apply PREVIEW_SHA256`. Keep training fixed and follow the returned draft ID.

Run `campaign baseline-check --id ID` with repeated `--target` options for the intended subset. Preserve SOTA and all supplied seeds when pruning. Surface failed hosts and select a healthy subset explicitly.

## Review the exact revision

1. Use `campaign proposal --id ID --review` to inspect the saved selection. Add repeated `--target` only to change it. For an active trial increase, use `campaign amend-trials --id ID --trials TOTAL --review`. Prefix with `--json` for structured output. These operations need the controller’s `APPROVAL_REVIEW` capability.
2. In chat, Codex CLI and Claude Code, show the backend’s review text in the visible reply. Compare it with the requested study. Include model, effort, provider and fallback policy, budgets, repetitions, trivial cases, hosts, storage, changes and warnings. Resolve blockers before offering approval. Except for stock controls, a missing `generation.model` requires the user’s choice. Keep the controller, campaign ID, full digest and selected targets. Offer details, edits or leaving it pending.
3. Use `campaign proposal --id ID --digest SHA --output DETAILS.json` for exact membership, exclusions, per-host information and configuration. Edit via `config --base DETAILS.json --overrides CHANGES.json --output EDITED.json` and `campaign edit --id ID --config EDITED.json`. Follow replacement IDs and requalify the intended subset. Add `--previous-id OLD_ID --previous-digest OLD_SHA` to the new review or details command and show the differences. Any edit, even one accompanying approval, needs renewed review.
4. Wait for explicit approval of that revision, even for “improve SOTA”. Shell permissions and dataset publication do not authorize a campaign. In one-shot `codex exec` or `claude -p` sessions with an unapproved proposal, return the pending review and its full identity, then stop. If context is lost or the digest is stale, present a fresh review. Never silently substitute a newer digest.
5. On explicit approval use `campaign approve --id ID --proposal-sha256 SHA`. Verify the receipt. For an authorized draft launch, use `campaign start --id ID --proposal-sha256 SHA` with the same digest. Approving an active amendment may dispatch work immediately, so never start it again. Verify status, total trials, approved hosts and the first observed generator when available. Preserve approval on unchanged resume or reconnect.

Leave concurrency at its configured default unless requested otherwise. Generation and local build/metadata preparation can precede worker assignment; probes, pilot and measurements run on the selected worker. Detailed component timing is opt-in.

## Observe and recover

Start with compact `status --campaign ID`. Use explicit `--json` or `campaign get` for needed detail, bounded `logs`/`diagnose` for evidence, and `watch` for generation activity. Watch starts at a recent tail and bounds activity to 4 KiB per event/256 KiB per invocation; use `--history` or `--unlimited-output` explicitly. Use `--output FILE` for large responses. Keep unavailable progress unknown; remote contact timestamps are not evaluation progress. Distinguish tuning finished, evidence collected and comparison finished; process existence alone is not progress.

Mork replays rejected frozen seeds on the unchanged baseline before requesting repairs. For `BASELINE_SEED_PROBE`, report the seed, instance, failure and timing settings from `diagnose`. For `INVALID_AUC`, compare the first recorded cost with the scoring start. Keep the approved settings and repair budget intact.

Use `remote --campaign ID --trial N` for stale, blocked or contradictory remote observations; add `--assignment ID` or `--all-assignments` for recorded historical owners. Use backend recovery eligibility and scoped `recover --campaign ID --trial N` (repeat for selected trials); resume a stopped campaign first. Rejoin saved jobs and retain seeds/assignments. Infrastructure failures do not consume component repairs. Never mark a blocked trial failed merely for slowness.

Do not replay a mutation after an uncertain response: inspect saved state first. WAITING_FOR_REMOTE does not establish failure; CANCELLATION_PENDING does not confirm termination. Reconcile and collect evidence before conflicting work. Repair collection/reporting without repeating completed experiments.

Run under the existing user/SSH account. Workspaces create their own `.mork` ownership metadata automatically; no system registry, provisioning or administrator access is required. Remote preflight and execution hold the configured workspace's `execution.lock`; collection does not. Separate workspaces can run concurrently even on the same machine. SSH aliases pointing at the same workspace share its lock and persistent workspace ID. WAITING_FOR_WORKSPACE is retryable contention, not host failure or a component repair. A crashed supervisor's uncertain child processes block reuse until reconciled. Use checkpoint-version-9 controllers and version-8 runners for new work; retain matching controllers for historical campaigns.

For complete deletion, use `cleanup plan --kind campaign|screening|probe|workspace`, review its scope/digest, then `cleanup apply --digest DIGEST` within the user's authorized scope. The plan exposes retained shared assets and unresolved ownership. Cleanup cancels and reconciles selected work without requiring disposable archives to be downloaded. Export diagnostics only when requested (`--export`); native transcripts require exact exclusive ownership. Offline hosts remain pending; resume apply and inspect status. `--shutdown` is for a complete workspace only. Keep `storage --maintain` as conservative compaction. When reusing workers, confirm termination/collection and preserve per-host resource/toolchain settings.

Use `compare` for saved journal results. Report scheduled, returned, mutually valid, invalid and missing pairs. Use `compare --coverage` for matched means and denominators by trial and subset. Outside-training rows can overlap screening subsets. Preserve exclusions and use only complete host-matched comparisons for headline results. Choose an explicit ranking method before claiming a single best proposal. Do not parse spreadsheets or load curves for routine comparison tables.

Return observed status, IDs, configuration/proposal location, dashboard URL and relevant evidence. Token usage and progress must come from available observations.
