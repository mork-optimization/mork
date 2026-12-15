---
name: mork-autollm
description: Prepare, approve, run, compare, diagnose and resume Mork AutoLLM campaigns locally or over SSH.
---

# Mork AutoLLM

**Generating or repairing a trial?** Follow the trial prompt in its assigned checkout. Run the supplied write check first on every turn, including resumes. If it fails, return `BLOCKED` with the diagnostic. Report the full current catalog of new algorithm components and limitations. Leave all campaign operations and approval to the operator. Stop reading here.

## Operate a campaign

Mork owns generation, repairs, execution and checkpoints. Use the [helper](scripts/mork_autollm.py) from the checkout or installed skill. From the repository root, prefix commands with `python3 .agents/skills/mork-autollm/scripts/mork_autollm.py --workspace WORKSPACE`. Put `--json` before the command for structured output. Use command-specific `--help` and consult the [guide](../../../docs/features/autollm.md) in the checkout. sIf docs are not available locally, check the public documentation at https://docs.mork-optimization.com/features/autollm/ as needed.

1. Reuse existing workspaces, host limits and authorization. Keep credentials, agents and transcripts local. Use `backend status` to check live health and identity. Use `backend start --jar JAR --cwd MODULE` to connect or launch, or `backend restart` for saved launch settings. Preserve unrelated controllers and use the matching version for historical checkpoints.
2. Confirm committed source, module, build arguments, executable, fixed SOTA, seeds, trial count, tuning budget, final repetitions and limits. Ask together about missing choices. Preserve the user's checkout and trial count regardless of host count. Keep default concurrency unless requested.
3. For a new campaign use `config --agent CODEX --overrides CHOICES.json --output CONFIG.json` in Codex or `--agent CLAUDE_CODE` in Claude Code. Explicit user settings win. Never infer the generator from installed binaries. Preserve saved generators across clients. Switching agents clears inherited model and effort. Use `generation.stockControl=true` only for an explicitly requested unchanged baseline control.
4. Preserve valid training and comparison paths exactly, even if they overlap. Check `autollm.training-path` and `autollm.comparison-path` or named `instances.path.irace` and `instances.path.autollm-comparison`. Never silently replace missing indexes. Use `dataset list` and `dataset get` with `--config CONFIG.json` for [reuse](../../../docs/features/autollm.md#approved-project-dataset-library). Publishing is optional and requires separate explicit approval of preview membership, provenance and digest.
5. Only for a fresh selection, [screen](../../../docs/features/instance-screening.md) the original pool with Mork's warmed workers and a pristine committed baseline. Keep inconclusive inputs. Finals default to all retained cases including training. Use the resulting indexes directly.
6. Run `campaign validate` then `campaign create` with `--config CONFIG.json`. Stop at a validated draft for configuration-only requests. Offer verified trivial cases for finals only. Preview `campaign final-scope --id ID --include-trivial` or `--undo`. Show the impact or unavailable reason. For a requested change repeat with `--apply PREVIEW_SHA256`. Follow the returned ID. Keep training fixed.
7. Run `campaign baseline-check --id ID` with repeated `--target` for the intended subset. Preserve SOTA and all supplied seeds during pruning. Report failed hosts and explicitly select a healthy subset.

## Review and approve the exact revision

- Run `campaign proposal --id ID --review`. Omit `--target` unless changing the selection. For an active increase use `campaign amend-trials --id ID --trials TOTAL --review`.
- **Show the backend review text in the visible chat or CLI reply.** Check model, effort, provider, fallback, budgets, repetitions, trivial cases, hosts, storage, differences and warnings against the request. Resolve blockers first. Except for stock controls, ask the user to choose any missing model.
- Offer [details or edits](../../../docs/features/autollm.md#edit-and-compare-revisions). Fetch `campaign proposal --id ID --digest SHA --output DETAILS.json`. Edit with `config --base DETAILS.json --overrides CHANGES.json --output EDITED.json` then `campaign edit --id ID --config EDITED.json`. Follow replacement IDs, requalify and review with `--previous-id OLD_ID --previous-digest OLD_SHA`. Show differences. Any edit requires fresh approval.
- Wait for explicit approval of this controller, campaign ID, full digest and selected targets. Shell permission, dataset approval and “improve SOTA” do not authorize launch. In one-shot `codex exec` or `claude -p`, return the pending review and identity, then stop. Review again after lost context or a stale digest.
- Run `campaign approve --id ID --proposal-sha256 SHA`. Verify ID, acceptance and digest. For an authorized draft launch run `campaign start --id ID --proposal-sha256 SHA` with that same digest. Active amendments can dispatch immediately. Never start them again. Verify status, trial total, targets and first observed generator.

## Observe and recover

Use `status --campaign ID`, `watch`, bounded `logs` and `diagnose`. Save large responses with `--output FILE`. Report observed progress, IDs, configuration, dashboard URL and evidence. Keep unavailable values unknown. Distinguish contact, tuning, collection and comparison.

For `BASELINE_SEED_PROBE`, report the seed, instance, failure and limits. For `INVALID_AUC`, check when the first cost was recorded against the scoring start.

Inspect saved state before retrying uncertain mutations. Use `remote` and eligible `recover` with `--campaign ID --trial N`. Resume stopped campaigns first. Preserve unchanged approvals, assignments, seeds and repairs. Reconcile pending work before reuse. Never fail slow trials or repeat completed measurements to fix collection. See [SSH recovery](../../../docs/features/autollm.md#remote-execution-over-ssh), [seed failures](../../../docs/features/autollm.md#replaying-rejected-frozen-seeds) and [cleanup](../../../docs/features/autollm.md#complete-cleanup). Review cleanup scope and digest before authorized deletion.

Use `compare --campaign ID --objective NAME` and `--coverage` for scheduled, returned, mutually valid, invalid and missing pairs, matched means and denominators. Subsets may overlap. Preserve exclusions. Use only complete host-matched comparisons for headline results and an explicit ranking method for a single winner.
