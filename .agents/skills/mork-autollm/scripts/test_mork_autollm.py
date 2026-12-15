import contextlib
import importlib.util
import io
import json
from pathlib import Path
from types import SimpleNamespace
import tempfile
import time
import unittest
import zipfile
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("mork_autollm", Path(__file__).with_name("mork_autollm.py"))
client = importlib.util.module_from_spec(spec)
spec.loader.exec_module(client)


class OperatorClientTest(unittest.TestCase):
    def test_only_agent_switch_resets_inherited_generator_and_explicit_overrides_win(self):
        codex = {"agent": "CODEX", "executable": "/custom/codex", "model": "codex-model", "reasoningEffort": "high"}
        claude = {"agent": "CLAUDE_CODE", "executable": "/custom/claude", "model": "claude-model", "reasoningEffort": "low"}
        for defaults, host, override, expected in (
                (codex, "CLAUDE_CODE", {}, {"agent": "CLAUDE_CODE", "executable": "claude"}),
                (claude, "CODEX", {}, {"agent": "CODEX", "executable": "codex"}),
                (codex, "CLAUDE_CODE", {"agent": "CODEX"}, codex),
                (claude, "CLAUDE_CODE", {"reasoningEffort": "high"}, dict(claude, reasoningEffort="high")),
                (codex, "CODEX", claude, claude)):
            with self.subTest(host=host, override=override), tempfile.TemporaryDirectory() as root:
                overrides = Path(root) / "overrides.json"
                overrides.write_text(json.dumps({"generation": override}))
                args = SimpleNamespace(agent=host, overrides=str(overrides), workspace=root, output=str(Path(root) / "config.json"), spring=False)
                config = {"workspace": root, "generation": dict(defaults, maxConcurrentSessions=3)}
                with patch.object(client, "request", side_effect=[config, {"configuration": config}]) as request:
                    client.configuration(args, "http://localhost")
                self.assertEqual(request.call_args.args[2]["generation"], dict(expected, maxConcurrentSessions=3))

    def test_stock_control_cannot_be_silently_discarded_by_an_older_controller(self):
        with tempfile.TemporaryDirectory() as root:
            overrides, output = Path(root) / "overrides.json", Path(root) / "config.json"
            overrides.write_text(json.dumps({"generation": {"stockControl": True}}))
            args = SimpleNamespace(agent="CODEX", overrides=str(overrides), workspace=root, output=str(output), spring=False)
            default = {"workspace": root, "generation": {"model": "chosen"}}
            with patch.object(client, "request", side_effect=[default, {"configuration": default}]):
                with self.assertRaisesRegex(RuntimeError, "stockControl"):
                    client.configuration(args, "http://localhost")
            self.assertFalse(output.exists())

    def test_edit_uses_saved_proposal_configuration_without_loading_agent_defaults(self):
        with tempfile.TemporaryDirectory() as self.root:
            proposal = Path(self.root) / "proposal.json"
            changes = Path(self.root) / "overrides.json"
            output = Path(self.root) / "edited.json"
            generation = {"agent": "CLAUDE_CODE", "executable": "/custom/claude", "model": "chosen"}
            config = {"workspace": self.root, "generation": generation, "trials": 2, "comparison": {"repetitions": 30}}
            proposal.write_text(json.dumps({"digest": "a" * 64, "configuration": config}))
            changes.write_text(json.dumps({"trials": 10, "comparison": {"timeLimitMillis": 10000}}))
            expected = dict(config, trials=10, comparison={"repetitions": 30, "timeLimitMillis": 10000})
            _, _, request = self.cli(["config", "--base", str(proposal), "--overrides", str(changes), "--output", str(output)],
                                     [{"configuration": expected}])
            request.assert_called_once_with("http://localhost", "/effective-config", expected)
            self.assertEqual(json.loads(output.read_text()), expected)
            _, text, request = self.cli(["campaign", "edit", "--id", "old", "--config", str(output)],
                                        [{"id": "new", "accepted": True, "status": "DRAFT"}])
            request.assert_called_once_with("http://localhost", "/campaigns/old/draft", expected, method="PUT", timeout=30)
            self.assertEqual(json.loads(text)["id"], "new")

    def test_dataset_publication_requires_the_reviewed_digest_and_does_not_launch(self):
        with tempfile.TemporaryDirectory() as self.root:
            config = {"workspace": self.root, "project": {"repository": "/repo", "artifact": "module/target/app.jar"}, "trainingPath": "train.index", "comparisonPath": "test.index"}
            file = Path(self.root) / "config.json"
            file.write_text(json.dumps(config))
            digest = "a" * 64
            code, text, request = self.cli(["dataset", "preview", "--config", str(file), "--name", "Reusable"], [{"digest": digest}])
            self.assertEqual(code, 0)
            request.assert_called_once_with("http://localhost", "/datasets/preview", {"configuration": config, "name": "Reusable"}, timeout=120)
            code, text, request = self.cli(["dataset", "publish", "--config", str(file), "--name", "Reusable", "--digest", digest], [{"id": digest}])
            self.assertEqual(code, 0)
            request.assert_called_once_with("http://localhost", "/datasets", {"configuration": config, "name": "Reusable", "digest": digest}, timeout=120)
            code, text, request = self.cli(["dataset", "get", "--config", str(file), "--id", digest], [{"id": digest}])
            self.assertEqual(code, 0)
            self.assertIn("/datasets/" + digest + "?repository=%2Frepo&artifact=module%2Ftarget%2Fapp.jar", request.call_args.args[1])
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
                self.cli(["dataset", "publish", "--config", str(file), "--name", "Reusable"], [])

    def test_dataset_lost_publication_response_is_not_replayed(self):
        with tempfile.TemporaryDirectory() as self.root:
            config = self.configuration_file(Path(self.root))
            with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=RuntimeError("response lost")) as request:
                with self.assertRaisesRegex(RuntimeError, "response lost"):
                    client.main(["--workspace", self.root, "--url", "http://localhost", "dataset", "publish", "--config", config, "--name", "Saved", "--digest", "a" * 64])
            self.assertEqual(request.call_count, 1)

    def test_report_polls_receipt_and_downloads_html_without_repeating_post(self):
        with tempfile.TemporaryDirectory() as self.root:
            queued = {"requestId": "receipt", "state": "QUEUED", "path": None}
            done = {"requestId": "receipt", "state": "SUCCEEDED", "path": "reports/report.html"}
            destination = str(Path(self.root) / "report.html")
            code, text, request = self.cli(["campaign", "report", "--id", "saved", "--objective", "cost", "--mode", "MINIMIZE", "--output", destination], [queued, done, {"output": destination}])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text)["output"], destination)
            self.assertEqual(request.call_count, 3)
            self.assertEqual(request.call_args_list[0].args[1:], ("/campaigns/saved/report", {"objective": "cost", "mode": "MINIMIZE"}))
            self.assertEqual(request.call_args_list[1].args[1], "/campaigns/saved/report?requestId=receipt")
            self.assertEqual(request.call_args_list[2].kwargs["output"], destination)

    def test_report_lost_response_is_never_replayed(self):
        with tempfile.TemporaryDirectory() as self.root:
            with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=RuntimeError("response lost")) as request:
                with self.assertRaisesRegex(RuntimeError, "response lost"):
                    client.main(["--workspace", self.root, "--url", "http://localhost", "campaign", "report", "--id", "saved"])
            self.assertEqual(request.call_count, 1)

    def test_report_requires_an_explicit_direction_with_an_objective(self):
        with tempfile.TemporaryDirectory() as self.root:
            with patch.object(client, "capabilities"), patch.object(client, "request") as request:
                with self.assertRaisesRegex(RuntimeError, "both --objective and --mode"):
                    client.main(["--workspace", self.root, "--url", "http://localhost", "campaign", "report", "--id", "saved", "--objective", "cost"])
            request.assert_not_called()

    def test_storage_inspects_by_default_and_maintenance_is_explicit(self):
        with tempfile.TemporaryDirectory() as self.root:
            result = {"logicalBytes": 123}
            code, text, request = self.cli(["storage", "--campaign", "saved"], [result])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text), result)
            request.assert_called_once_with("http://localhost", "/campaigns/saved/storage", timeout=120, output=None)
            code, text, request = self.cli(["storage", "--campaign", "saved", "--maintain"], [result])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text), result)
            request.assert_called_once_with("http://localhost", "/campaigns/saved/storage/maintain", {}, timeout=3600)

    def test_storage_maintenance_does_not_replay_an_uncertain_response(self):
        with tempfile.TemporaryDirectory() as self.root:
            with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=RuntimeError("response lost")) as request:
                with self.assertRaisesRegex(RuntimeError, "response lost"):
                    client.main(["--workspace", self.root, "--url", "http://localhost", "storage", "--campaign", "saved", "--maintain", "--timeout", "19"])
            request.assert_called_once_with("http://localhost", "/campaigns/saved/storage/maintain", {}, timeout=19)

    def test_campaign_proposal_prints_generation_and_storage_and_preserves_json(self):
        with tempfile.TemporaryDirectory() as self.root:
            line = "Storage (additional peak estimate): controller 1–4 GiB / 2 GiB free. WARNING: may not fit."
            generation = "Generation and repairs: model chosen-model (campaign setting); reasoning effort Codex default (not pinned)."
            value = {"digest": "a" * 64, "generation": {"approvalLine": generation}, "storage": {"approvalLine": line}}
            errors = io.StringIO()
            with contextlib.redirect_stderr(errors):
                code, text, request = self.cli(["campaign", "proposal", "--id", "saved"], [value])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text), value)
            self.assertEqual(errors.getvalue(), generation + "\n" + line + "\n")
            errors = io.StringIO()
            with contextlib.redirect_stderr(errors):
                _, text, _ = self.cli(["--json", "campaign", "proposal", "--id", "saved"], [value])
            self.assertEqual(errors.getvalue(), "")
            self.assertEqual(json.loads(text), value)

    def test_compact_review_prints_the_server_text_without_prompting_or_mutating(self):
        digest = "f" * 64
        review = {"id": "saved", "digest": digest, "ready": False, "blockers": ["Choose a model"],
                  "text": "10 trials · 30 shared seeds\nChoose a model\n" + digest}
        with tempfile.TemporaryDirectory() as self.root, patch.object(client.sys, "stdin", None), contextlib.redirect_stderr(io.StringIO()) as errors:
            command = ["campaign", "proposal", "--id", "saved", "--review"]
            code, text, request = self.cli(command, [review])
            self.assertEqual(code, 0)
            self.assertEqual(text, review["text"] + "\n")
            request.assert_called_once_with("http://localhost", "/campaigns/saved/proposal?view=review", None, timeout=30)
            _, text, _ = self.cli(["--json", *command], [review])
            self.assertEqual(json.loads(text), review)
            self.assertEqual(errors.getvalue(), "")
            for options, expected in (([], review["text"]), (["--json"], json.dumps(review, ensure_ascii=False))):
                path = Path(self.root) / "review"
                _, receipt, _ = self.cli([*options, *command, "--output", str(path)], [review])
                self.assertEqual(path.read_text().rstrip(), expected)
                self.assertEqual(Path(json.loads(receipt)["output"]), path.resolve())

    def test_review_selection_amendment_and_previous_identity_are_explicit(self):
        self.root = "/work"
        previous = "a" * 64
        review = {"id": "new", "digest": "b" * 64, "ready": True, "text": "10 trials · 2 ready hosts"}
        for action, extra, body in (("proposal", ["--target", "a", "--target", "b"], {"targets": ["a", "b"]}),
                                    ("amend-trials", ["--trials", "10"], {"trials": 10})):
            _, text, request = self.cli(["campaign", action, "--id", "new", "--review", "--previous-id", "old",
                                         "--previous-digest", previous, *extra], [review])
            self.assertEqual(text.strip(), review["text"])
            request.assert_called_once_with("http://localhost", "/campaigns/new/" + action
                                            + "?view=review&previousId=old&previousDigest=" + previous, body, timeout=30)
        _, _, request = self.cli(["campaign", "proposal", "--id", "new", "--digest", review["digest"],
                                  "--previous-id", "old", "--previous-digest", previous], [{"digest": review["digest"]}])
        request.assert_called_once_with("http://localhost", "/campaigns/new/proposal?digest=" + review["digest"]
                                        + "&previousId=old&previousDigest=" + previous, None, timeout=30, output=None)

    def test_incomplete_or_wrong_campaign_review_is_never_presented(self):
        self.root = "/work"
        review = {"id": "saved", "digest": "a" * 64, "ready": True, "text": "10 trials"}
        for invalid in (dict(review, id="other"), dict(review, digest="short"), dict(review, text=""), {}, None):
            with self.assertRaisesRegex(RuntimeError, "mismatched approval review"):
                self.cli(["campaign", "proposal", "--id", "saved", "--review"], [invalid])

    def test_final_scope_preview_and_apply_are_distinct_and_never_approve(self):
        self.root = "/work"
        for flag, include in (("--include-trivial", True), ("--undo", False)):
            command = ["campaign", "final-scope", "--id", "saved", flag]
            preview = {"id": "saved", "digest": "e" * 64, "includeTrivial": include, "available": True}
            _, text, request = self.cli(command, [preview])
            self.assertEqual(json.loads(text), preview)
            request.assert_called_once_with("http://localhost", "/campaigns/saved/final-scope?includeTrivial=" + str(include).lower(), timeout=30)
            _, text, request = self.cli([*command, "--apply", preview["digest"]], [{"id": "replacement", "status": "DRAFT"}])
            self.assertEqual(json.loads(text)["id"], "replacement")
            request.assert_called_once_with("http://localhost", "/campaigns/saved/final-scope",
                                            {"includeTrivial": include, "digest": preview["digest"]}, method="PUT", timeout=30)

    def test_legacy_backend_cannot_silently_ignore_review_or_digest_options(self):
        for action in (["proposal", "--review", "--target", "b"], ["proposal", "--digest", "a" * 64],
                       ["amend-trials", "--trials", "10", "--review"], ["final-scope", "--undo"],
                       ["start", "--proposal-sha256", "a" * 64]):
            with self.subTest(action=action), patch.object(client, "capabilities", return_value={"features": []}), patch.object(client, "request") as send:
                with self.assertRaisesRegex(RuntimeError, "APPROVAL_REVIEW"):
                    client.main(["campaign", *action, "--id", "saved"])
                send.assert_not_called()

    def test_artifact_rebuild_returns_verification_without_replaying(self):
        with tempfile.TemporaryDirectory() as self.root:
            output = str(Path(self.root) / "rebuilt executable")
            result = {"artifact": output + "/project.jar", "verification": {"verified": True}}
            code, text, request = self.cli(["artifact", "rebuild", "--campaign", "saved", "--trial", "7", "--output", output], [result])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text), result)
            request.assert_called_once_with("http://localhost", "/campaigns/saved/trials/7/artifact/rebuild", {"output": str(Path(output).resolve())}, timeout=3600)

    def test_source_restore_sends_exact_trial_and_new_output_without_replaying(self):
        with tempfile.TemporaryDirectory() as self.root:
            output = str(Path(self.root) / "restored sources")
            result = {"campaign": "saved", "trial": 7, "output": output, "verified": True}
            code, text, request = self.cli(["source", "restore", "--campaign", "saved", "--trial", "7", "--output", output], [result])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(text), result)
            request.assert_called_once_with("http://localhost", "/campaigns/saved/trials/7/source/restore", {"output": str(Path(output).resolve())}, timeout=3600)

    def test_configuration_keeps_worker_override_and_omits_spring_nulls(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            overrides = root / "overrides.json"
            overrides.write_text(json.dumps({"execution": {"workers": 32, "ssh": {"host": "server", "configFile": None}}}))
            args = SimpleNamespace(agent=None, overrides=overrides, output=root / "remote.yml", spring=True, workspace=root)
            defaults = {"workspace": str(root), "execution": {"workers": -1, "ssh": {"javaExecutable": "java", "configFile": None}}}
            with patch.object(client, "request", side_effect=[defaults, {"configuration": {"workspace": str(root), "execution": {"workers": 32, "ssh": {"javaExecutable": "java"}}, "canonicalFromServer": True}}]):
                result = client.configuration(args, "http://localhost")
            config = json.loads(Path(result["configurationPath"]).read_text())["autollm"]
            self.assertTrue(config["canonicalFromServer"])
            self.assertEqual(config["execution"]["workers"], 32)
            self.assertNotIn("configFile", config["execution"]["ssh"])
            self.assertEqual(config["execution"]["ssh"]["javaExecutable"], "java")
            self.assertEqual(defaults["execution"]["workers"], -1)

    def test_rejects_backend_without_features_or_wrong_workspace(self):
        with patch.object(client, "request", return_value={"mode": "AUTOLLM", "apiVersion": 1}):
            with self.assertRaisesRegex(RuntimeError, "capabilities"):
                client.capabilities("http://localhost")
        info = {"mode": "AUTOLLM", "apiVersion": 8, "checkpointVersion": 9, "runnerProtocol": 8, "workspace": "/other", "features": list(client.FEATURES)}
        with patch.object(client, "request", return_value=info):
            with self.assertRaisesRegex(RuntimeError, "workspace"):
                client.capabilities("http://localhost", "/requested")

    def test_reuses_only_matching_artifact_without_launching(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            jar = root / "app.jar"
            jar.write_bytes(b"frozen executable")
            args = SimpleNamespace(workspace=root, jar=jar, cwd=root, url="http://localhost")
            info = {"mode": "AUTOLLM", "apiVersion": 8, "checkpointVersion": 9, "runnerProtocol": 8, "workspace": str(root), "workingDirectory": str(root), "features": list(client.FEATURES), "artifactSha256": client.fingerprint(jar)}
            with patch.object(client, "request", return_value=info), patch.object(client.subprocess, "Popen") as launch:
                self.assertEqual(client.backend(args), info)
                launch.assert_not_called()
            info["artifactSha256"] = "different"
            with patch.object(client, "request", return_value=info), patch.object(client.subprocess, "Popen") as launch:
                with self.assertRaisesRegex(RuntimeError, "incompatible"):
                    client.backend(args)
                launch.assert_not_called()

    def test_saved_process_distinguishes_reused_and_unreadable_pids(self):
        saved = {"pid": 42, "command": ["java", "-jar", "app.jar", "--autollm"]}
        with patch.object(client.subprocess, "run") as process:
            process.return_value = SimpleNamespace(returncode=0, stdout="java -jar app.jar --autollm")
            self.assertEqual((True, True), client.saved_process(saved))
            process.return_value.stdout = "another command"
            self.assertEqual((True, False), client.saved_process(saved))
            process.return_value.stdout = ""
            self.assertEqual((True, None), client.saved_process(saved))
            process.return_value = SimpleNamespace(returncode=1, stderr="")
            self.assertEqual((False, False), client.saved_process(saved))
            process.return_value.stderr = "ps failed"
            with self.assertRaisesRegex(RuntimeError, "Unable to check"):
                client.saved_process(saved)

    def test_status_reads_saved_work_without_mutation(self):
        campaign = {"id": "saved", "status": "NEEDS_ATTENTION", "checkedAt": "now", "errors": {}, "partial": False, "trials": [{"number": 1, "status": "BLOCKED", "repairTurns": 0}]}
        args = SimpleNamespace(workspace="/work", campaign="saved", timeout=10)
        with patch.object(client, "request", return_value=campaign) as request:
            result = client.status(args, "http://localhost")
        self.assertEqual(result["campaign"], campaign)
        self.assertNotIn("progress", result)
        self.assertNotIn("progressErrors", result)
        request.assert_called_once_with("http://localhost", "/campaigns/saved/observation", timeout=10)

    def test_backend_waits_for_ready_mode_and_starts_without_workloads(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            jar = root / "app.jar"
            jar.write_bytes(b"executable")
            args = SimpleNamespace(workspace=root, jar=jar, cwd=root, url=None, java="java", port=0, timeout=10)
            ready = {"pid": 12345, "mode": "AUTOLLM", "apiVersion": 8, "checkpointVersion": 9, "runnerProtocol": 8, "workspace": str(root), "workingDirectory": str(root), "features": list(client.FEATURES), "artifactSha256": client.fingerprint(jar)}
            launching = dict(ready, mode="STARTING")
            with patch.object(client, "request", side_effect=[RuntimeError("offline"), launching, ready]), patch.object(client.socket, "socket") as socket, patch.object(client.subprocess, "Popen") as launch, patch.object(client.time, "sleep"):
                socket.return_value.__enter__.return_value.getsockname.return_value = ("127.0.0.1", 18081)
                launch.return_value.pid = 12345
                launch.return_value.poll.return_value = None
                self.assertEqual(client.backend(args), ready)
                self.assertIn("--instances.preload=false", launch.call_args.args[0])
                self.assertIn("--solver.benchmark=false", launch.call_args.args[0])
                self.assertTrue(launch.call_args.kwargs["start_new_session"])
                self.assertEqual(launch.call_args.kwargs["stdin"], client.subprocess.DEVNULL)

    def test_explicit_cursor_reads_one_bounded_page_without_draining_the_file(self):
        args = SimpleNamespace(cursor=0, screening=None, campaign="saved", path="stdout.log", follow=False, lines=500, timeout=10)
        pages = [{"text": "α", "nextCursor": 2, "more": True, "reset": False}, {"text": "β\n", "nextCursor": 5, "more": False, "reset": False}]
        output = io.StringIO()
        with patch.object(client, "request", side_effect=pages) as request, contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            client.logs(args, "http://localhost")
        self.assertEqual(output.getvalue(), "α")
        request.assert_called_once()
        self.assertIn("maximumBytes=65536", request.call_args.args[1])

    def test_status_keeps_healthy_trials_when_another_progress_endpoint_fails(self):
        self.root = "/work"
        value = {"id": "saved", "status": "RUNNING", "checkedAt": "now", "errors": {"1": "worker unavailable"}, "partial": True,
                 "trials": [{"number": 1, "status": "TUNING", "targetId": "a"},
                 {"number": 2, "status": "TUNING", "targetId": "b", "progress": {"elapsedMillis": 3600000, "workload": {"budget": {"used": 2500, "maximum": 10000}}}}]}
        output = io.StringIO()
        with patch.object(client, "capabilities"), patch.object(client, "request", return_value=value) as request, contextlib.redirect_stdout(output):
            self.assertEqual(client.main(["--workspace", self.root, "status", "--campaign", "saved"]), 0)
        request.assert_called_once()
        for expected in ("PARTIAL STATUS", "2,500/10,000 (25.0%)", "1h 0m", "worker unavailable"):
            self.assertIn(expected, output.getvalue())

    def test_comparison_keeps_partial_pairs_separate_from_headline_trials(self):
        self.root = "/work"
        row = dict(subset="All final", scheduled=4, returned=3, valid=2, invalid=1, missing=1, sotaMean=100, proposalMean=90)
        unknown = dict.fromkeys(row)
        unknown["subset"] = "Trivial"
        result = {"reference": "SOTA", "trials": [], "excluded": {"2": "Blocked"},
                  "coverage": {"totals": [row, unknown], "byTrial": {"2": [row, unknown]}}}
        args = ["compare", "--campaign", "saved", "--objective", "Cost", "--trial", "2"]
        for fmt in ("markdown", "text"):
            _, output, request = self.cli([*args, "--format", fmt], [result])
            self.assertIn("trials=2", request.call_args.args[1])
            self.assertIn("includeInstances=false", request.call_args.args[1])
            self.assertIn("Excluded trial 2: Blocked", output)
            self.assertIn("2 | All final | 4 | 3 | 2 | 1 | 1 | 100 | 90", output)
            self.assertIn("Total | Trivial | —", output)
        _, output, _ = self.cli([*args, "--coverage", "--format", "csv"], [result])
        self.assertIn("2,All final,4,3,2,1,1,100,90", output)
        self.assertIn("2,Trivial,,,,,,,", output)
        self.assertNotIn("Excluded", output)
        _, output, request = self.cli([*args, "--format", "json"], [result])
        self.assertNotIn("includeInstances", request.call_args.args[1])
        self.assertEqual(result, json.loads(output))
        with self.assertRaisesRegex(RuntimeError, "paired comparison coverage"):
            self.cli(args, [{"trials": []}])
        _, _, request = self.cli([*args, "--instances"], [result])
        self.assertNotIn("includeInstances", request.call_args.args[1])

    def test_trial_recovery_and_requalification_send_only_explicit_saved_ids(self):
        self.root = "/work"
        _, _, request = self.cli(["trial", "actions", "--campaign", "saved", "--number", "9"], [{"trials": {"9": {"fail": {"allowed": True}}}}])
        self.assertEqual(request.call_args.args[1], "/campaigns/saved/recovery")
        _, _, request = self.cli(["trial", "fail", "--campaign", "saved", "--number", "9", "--reason", " Sampling exhausted "], [{}])
        request.assert_called_once_with("http://localhost", "/campaigns/saved/trials/9/fail", {"reason": "Sampling exhausted"}, timeout=30)
        _, _, request = self.cli(["trial", "resume", "--campaign", "saved", "--number", "3"], [{}])
        self.assertEqual(request.call_args.args[1:], ("/campaigns/saved/trials/3/resume", {}))
        _, _, request = self.cli(["target", "requalify", "--campaign", "saved", "--id", "a"], [{}])
        self.assertEqual(request.call_args.args[1:], ("/campaigns/saved/targets/a/requalify", {}))

    def test_local_reconciliation_sends_exact_job_submission_and_explicit_assertion_once(self):
        self.root = "/work"
        _, _, request = self.cli(["trial", "local-jobs", "--campaign", "saved", "--number", "9"], [[]])
        request.assert_called_once_with("http://localhost", "/campaigns/saved/trials/9/local-jobs", timeout=30)
        args = ["trial", "reconcile-local", "--campaign", "saved", "--number", "9", "--job", "job", "--submission", "submission", "--confirm-stopped", "--reason", " Host inspected "]
        _, _, request = self.cli(args, [{}])
        request.assert_called_once_with("http://localhost", "/campaigns/saved/trials/9/local-jobs/job/reconcile",
                                        {"submission": "submission", "confirmStopped": True, "reason": "Host inspected"}, timeout=30)
        with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=RuntimeError("response lost")) as request:
            with self.assertRaisesRegex(RuntimeError, "response lost"):
                client.main(["--workspace", self.root, "--url", "http://localhost"] + args)
        self.assertEqual(request.call_count, 1)

    def test_local_job_inventory_can_be_saved_as_a_json_array(self):
        with tempfile.TemporaryDirectory() as self.root:
            output = Path(self.root) / "local-jobs.json"
            jobs = [{"id": "job", "submission": "submission", "state": "TERMINATION_UNKNOWN"}]
            code, _, _ = self.cli(["trial", "local-jobs", "--campaign", "saved", "--number", "9", "--output", str(output)], [jobs])
            self.assertEqual(code, 0)
            self.assertEqual(json.loads(output.read_text()), jobs)

    def test_collection_maintenance_scopes_the_saved_assignment_and_never_resubmits(self):
        with tempfile.TemporaryDirectory() as self.root:
            directory = Path(self.root) / "campaign/trials/003/assignments/saved"
            directory.mkdir(parents=True)
            descriptor = directory / "remote-job.json"
            descriptor.write_text(json.dumps({"id": "job", "owner": {"operation": "campaign", "assignment": "saved"}}))
            campaign = {"trials": [{"number": 3, "status": "BLOCKED", "activeAssignmentId": "saved", "assignments": [{"id": "saved", "directory": "trials/003/assignments/saved"}]}]}
            args = ["trial", "repair-collection", "--campaign", "campaign", "--number", "3", "--job", "job", "--runner", str(Path(self.root) / "runner.jar")]
            with patch.object(client.subprocess, "run", return_value=SimpleNamespace(returncode=0, stdout='{"state":{"status":"CANCELLED"}}', stderr="")) as process:
                code, _, request = self.cli(args, [campaign])
                self.assertEqual(code, 0)
                self.assertEqual(request.call_count, 1)
                command = process.call_args.args[0]
                self.assertEqual(command[3:5], ["repair-collection", str(descriptor.resolve())])
                self.assertEqual(process.call_count, 1)

    def test_default_logs_use_only_a_tail_and_follow_resumes_at_the_utf8_cursor(self):
        self.root = "/work"
        page = {"text": "recent α", "nextCursor": 123, "truncated": True, "lineCount": 1}
        _, output, request = self.cli(["logs", "--campaign", "saved", "--path", "stdout.log", "--tail", "100"], [page])
        self.assertEqual(output, "recent α")
        self.assertIn("/preview?", request.call_args.args[1]); self.assertIn("lines=100", request.call_args.args[1])
        args = SimpleNamespace(cursor=None, screening=None, campaign="saved", path="stdout.log", follow=True, lines=500, timeout=10)
        output = io.StringIO()
        with patch.object(client, "request", side_effect=[page, {"text": "€", "nextCursor": 126, "reset": False, "more": False}]) as request, patch.object(client.time, "sleep", side_effect=[None, KeyboardInterrupt]), contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(KeyboardInterrupt): client.logs(args, "http://localhost")
        self.assertEqual(output.getvalue(), "recent α€")
        self.assertIn("cursor=123", request.call_args.args[1])

    def test_follow_skips_backlogs_and_restarts_with_a_bounded_tail(self):
        args = SimpleNamespace(cursor=None, screening="screen", campaign=None, path="stdout.log", follow=True, lines=100, timeout=10)
        pages = [{"text": "old\n", "nextCursor": 10, "truncated": False},
                 {"text": "stale backlog", "nextCursor": 50, "reset": False, "more": True},
                 {"text": "latest\n", "nextCursor": 1000000, "truncated": True, "lineCount": 100}]
        output = io.StringIO()
        with patch.object(client, "request", side_effect=pages) as request, patch.object(client.time, "sleep", side_effect=[None, KeyboardInterrupt]), contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(KeyboardInterrupt): client.logs(args, "http://localhost")
        self.assertEqual(output.getvalue(), "old\nlatest\n")
        self.assertIn("/screenings/screen/preview?", request.call_args.args[1])

    def test_trial_diagnostics_filter_evidence_and_enforce_file_and_payload_limits(self):
        with tempfile.TemporaryDirectory() as self.root:
            root = Path(self.root); directory = "targets/a/trials/009"
            saved = {"id": "saved", "trials": [{"number": 9, "directory": directory, "targetId": "a", "problem": {"code": "SAMPLING", "message": "No valid sample"}}, {"number": 10}], "targets": {"a": {}, "b": {}}}
            artifacts = [{"path": directory + name, "size": 100} for name in ["/stdout.log", "/stderr.log", "/failure.json"]] + [{"path": "targets/b/trials/010/stdout.log", "size": 100}]
            def response(base, path, **kwargs):
                if path == "/campaigns/saved": return saved
                if path.partition('?')[0].endswith("/artifacts"):
                    self.assertIn("hashes=false", path); self.assertIn("trial=9", path)
                    return artifacts
                if path == "/capabilities" or path.endswith("/summary"): return {}
                if path.endswith("/progress"): raise RuntimeError("progress unavailable")
                if "/artifact?" in path: return {"code": "SAMPLING"}
                if "/preview?" in path: return {"text": "x" * 5000}
                self.fail(path)
            with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=response) as request, contextlib.redirect_stdout(io.StringIO()):
                client.main(["--workspace", self.root, "diagnose", "--campaign", "saved", "--trial", "9", "--output", str(root / "diag.zip"), "--max-files", "2", "--max-bytes", "4096"])
            with zipfile.ZipFile(root / "diag.zip") as archive:
                summary = json.loads(archive.read("diagnostic-summary.json"))
                self.assertEqual(summary["trial"], 9); self.assertLessEqual(summary["payloadBytes"], 4096)
                self.assertEqual(summary["failureSummary"][0]["code"], "SAMPLING")
                self.assertIn("progress.json", summary["errors"])
                self.assertFalse(any("trials/010" in name for name in archive.namelist()))
                self.assertEqual(len(json.loads(archive.read("campaign.json"))["trials"]), 1)
            self.assertLessEqual(sum("/preview?" in call.args[1] or "/artifact?" in call.args[1] for call in request.call_args_list), 2)

    def cli(self, argv, responses):
        output = io.StringIO()
        with patch.object(client, "capabilities", return_value={"features": ["APPROVAL_REVIEW"]}), patch.object(client, "request", side_effect=responses) as request, contextlib.redirect_stdout(output):
            code = client.main(["--workspace", self.root, "--url", "http://localhost", *argv])
        return code, output.getvalue(), request

    def configuration_file(self, root, spring=False):
        value = {"workspace": str(root), "execution": {"workers": 32, "ssh": {"configFile": None}}}
        path = root / ("config.yml" if spring else "config.json")
        path.write_text(json.dumps({"autollm": value} if spring else value))
        return str(path)

    def test_invalid_campaign_remains_unsuccessful_when_saved(self):
        with tempfile.TemporaryDirectory() as self.root:
            config = self.configuration_file(Path(self.root))
            destination = Path(self.root) / "validation.json"
            result = {"valid": False, "errors": ["missing SOTA"]}
            code, output, _ = self.cli(["campaign", "validate", "--config", config, "--output", str(destination)], [result])
            self.assertEqual(code, 2)
            self.assertEqual(json.loads(output)["output"], str(destination.resolve()))
            self.assertEqual(json.loads(destination.read_text()), result)

    def test_global_json_applies_to_watch_and_compare(self):
        self.root = "/work"
        _, output, _ = self.cli(["--json", "watch", "--screening", "saved", "--once"], [{"status": "DRAFT"}])
        self.assertEqual([json.loads(line)["type"] for line in output.splitlines()], ["status", "watch-ended"])
        result = {"trials": [], "excluded": {}}
        _, output, _ = self.cli(["--json", "compare", "--campaign", "saved", "--objective", "Cost"], [result])
        self.assertEqual(json.loads(output), result)

    def test_campaign_validation_reports_invalid_configuration_with_nonzero_exit(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = self.configuration_file(Path(self.root), spring=True)
            code, output, request = self.cli(["campaign", "validate", "--config", path], [{"valid": False, "errors": ["missing SOTA"]}])
        self.assertEqual(code, 2)
        self.assertEqual(json.loads(output)["errors"], ["missing SOTA"])
        self.assertEqual(request.call_args.args[1], "/validate")
        self.assertEqual(request.call_args.args[2]["execution"]["workers"], 32)
        self.assertNotIn("configFile", request.call_args.args[2]["execution"]["ssh"])

    def test_create_returns_same_saved_draft_without_starting_it(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = self.configuration_file(Path(self.root))
            code, output, request = self.cli(["campaign", "create", "--config", path], [{"id": "saved", "status": "DRAFT"}])
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(output), {"id": "saved", "status": "DRAFT"})
        request.assert_called_once()
        self.assertEqual(request.call_args.args[1], "/campaigns")

    def test_configuration_workspace_mismatch_does_not_create_work(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = Path(self.root) / "config.json"
            path.write_text('{"workspace":"/another-workspace"}')
            with self.assertRaisesRegex(RuntimeError, "workspace"), patch.object(client, "capabilities"), patch.object(client, "request") as request:
                client.main(["--workspace", self.root, "campaign", "create", "--config", str(path)])
            request.assert_not_called()

    def test_campaign_actions_use_explicit_id_and_correct_method_and_timeout(self):
        self.root = "/work"
        for action in ("get", "baseline-check", "summary", "start", "resume", "cancel"):
            with self.subTest(action=action):
                _, _, request = self.cli(["campaign", action, "--id", "saved", "--timeout", "91"], [{"id": "saved"}])
                call = request.call_args
                self.assertEqual(call.args[:2], ("http://localhost", "/campaigns/saved" + ("" if action == "get" else "/" + action)))
                self.assertEqual(call.kwargs["timeout"], 91)
                self.assertEqual(call.args[2:], () if action in ("get", "summary") else ({"targets": []},) if action in ("start", "baseline-check") else ({},))

    def test_start_names_the_qualified_subset_explicitly(self):
        self.root = "/work"
        _, _, request = self.cli(["campaign", "start", "--id", "saved", "--target", "a", "--target", "c"], [{"id": "saved"}])
        self.assertEqual(request.call_args.args[2], {"targets": ["a", "c"]})

    def test_probe_uses_complete_config_and_its_own_deadline(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = self.configuration_file(Path(self.root))
            _, _, request = self.cli(["campaign", "probe", "--config", path, "--timeout", "180"], [{"id": "probe", "status": "SUCCEEDED", "targets": {"a": {"effectiveWorkers": 32}}}])
        self.assertEqual(request.call_args.args[1], "/targets/probe")
        self.assertEqual(request.call_args.kwargs["timeout"], 30)

    def test_probe_polls_saved_results_without_repeating_the_request(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = self.configuration_file(Path(self.root))
            _, output, request = self.cli(["campaign", "probe", "--config", path], [
                {"id": "probe", "status": "RUNNING", "targets": {}},
                {"id": "probe", "status": "SUCCEEDED", "targets": {}}])
        self.assertEqual(request.call_args_list[0].args[1], "/targets/probe")
        self.assertEqual(request.call_args_list[1].args, ("http://localhost", "/targets/probes/probe"))
        self.assertEqual(request.call_count, 2)

    def test_failed_probe_read_preserves_the_saved_id_and_does_not_replay_creation(self):
        pending = {"id": "saved-probe", "status": "RUNNING", "targets": {}}
        with patch.object(client.time, "monotonic", return_value=1), patch.object(client, "request", side_effect=RuntimeError("offline")) as request:
            result = client.wait_target_probe("http://localhost", pending, 10)
        self.assertEqual(result["id"], "saved-probe")
        self.assertEqual(result["status"], "RUNNING")
        self.assertEqual(result["readError"], "offline")
        request.assert_called_once_with("http://localhost", "/targets/probes/saved-probe", timeout=9)

    def test_probe_deadline_keeps_the_saved_id_for_later_inspection(self):
        pending = {"id": "saved-probe", "status": "RUNNING", "targets": {}}
        with patch.object(client.time, "monotonic", return_value=10), patch.object(client, "request") as request:
            self.assertEqual(client.wait_target_probe("http://localhost", pending, 9), pending)
            request.assert_not_called()
        self.root = "/work"
        _, _, request = self.cli(["campaign", "probe-status", "--id", "saved-probe"], [pending])
        self.assertEqual(request.call_args.args, ("http://localhost", "/targets/probes/saved-probe"))

    def test_screening_create_has_full_input_pool_and_does_not_approve(self):
        with tempfile.TemporaryDirectory() as self.root:
            path = self.configuration_file(Path(self.root))
            settings = Path(self.root) / "settings.json"
            settings.write_text('{"python":"/venv/bin/python3"}')
            _, _, request = self.cli(["screening", "create", "--config", path, "--settings", str(settings), "--input", "full-pool.index", "--training-fraction", "0.2"], [{"id": "selection", "status": "DRAFT"}])
        request.assert_called_once()
        body = request.call_args.args[2]
        self.assertEqual(request.call_args.args[1], "/screenings")
        self.assertEqual(body["config"]["execution"]["workers"], 32)
        self.assertEqual(body["settings"], {"python": "/venv/bin/python3"})
        self.assertEqual(body["inputPath"], "full-pool.index")
        self.assertEqual(body["trainingFraction"], 0.2)

    def test_campaign_approval_sends_only_exact_supplied_digest(self):
        self.root = "/work"
        reviewed = "abc123" * 10 + "abcd"
        receipt = {"id": "selection", "accepted": True, "digest": reviewed}
        _, _, request = self.cli(["campaign", "approve", "--id", "selection", "--proposal-sha256", reviewed], [receipt])
        request.assert_called_once_with("http://localhost", "/campaigns/selection/approve", {"digest": reviewed}, timeout=30)
        _, _, request = self.cli(["campaign", "start", "--id", "selection", "--proposal-sha256", reviewed, "--target", "a"],
                                 [{"id": "selection", "accepted": True, "operation": "start", "status": "RUNNING"}])
        request.assert_called_once_with("http://localhost", "/campaigns/selection/start", {"digest": reviewed, "targets": ["a"]}, timeout=30)
        for invalid in (dict(receipt, id="other"), dict(receipt, accepted=False), dict(receipt, digest="f" * 64)):
            with self.assertRaisesRegex(RuntimeError, "Unverified approve receipt"):
                self.cli(["campaign", "approve", "--id", "selection", "--proposal-sha256", reviewed], [invalid])

    def test_parser_rejects_missing_ids_hashes_and_unbounded_watch_before_api_calls(self):
        for argv in (["campaign", "start"], ["screening", "approve", "--id", "selection"],
                     ["campaign", "approve", "--id", "saved", "--proposal-sha256", "a" * 12],
                     ["campaign", "proposal", "--id", "saved", "--review", "--previous-id", "old"],
                     ["campaign", "proposal", "--id", "saved", "--target", "a", "--digest", "a" * 64],
                     ["campaign", "proposal", "--id", "saved", "--target", "  "],
                     ["campaign", "final-scope", "--id", "saved", "--undo", "--include-trivial"],
                     ["config", "--base", "config.json", "--agent", "CODEX", "--output", "out.json"],
                     ["screening", "approve", "--id", "selection", "--proposal-sha256", "latest"],
                     ["backend", "start", "--jar", "app.jar", "--cwd", ".", "--timeout", "nan"],
                     ["backend", "start", "--jar", "app.jar", "--cwd", ".", "--port", "65536"],
                     ["cleanup", "status", "--digest", "../escape"],
                     ["watch", "--timeout", "nan"], ["watch", "--interval", "0"],
                     ["watch", "--campaign", "one", "--screening", "two"],
                     ["trial", "fail", "--campaign", "saved", "--number", "9"],
                     ["trial", "fail", "--campaign", "saved", "--number", "9", "--reason", " "],
                     ["logs", "--campaign", "saved", "--path", "stdout.log", "--tail", "0"],
                     ["diagnose", "--campaign", "saved", "--output", "diag.zip", "--max-files", "100000"]):
            with self.subTest(argv=argv), patch.object(client, "request") as request, contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    client.main(argv)
                self.assertEqual(error.exception.code, 2)
                request.assert_not_called()

    def test_lost_post_response_is_not_replayed(self):
        with patch.object(client, "urlopen", side_effect=TimeoutError("response lost")) as send:
            with self.assertRaisesRegex(RuntimeError, "may have accepted"):
                client.request("http://localhost", "/campaigns/saved/start", {})
        send.assert_called_once()

    def test_bounded_diagnostic_http_reads_reject_oversized_responses(self):
        with patch.object(client, "urlopen") as open_url:
            response = open_url.return_value.__enter__.return_value
            response.read.return_value = b"x" * 101
            with self.assertRaisesRegex(RuntimeError, "diagnostic limit"):
                client.request("http://localhost", "/campaigns/saved/artifact", maximum_bytes=100)
            response.read.assert_called_once_with(101)

    def test_watch_keeps_other_workers_when_an_activity_endpoint_is_unavailable(self):
        self.root = "/work"
        saved = {"status": "RUNNING", "trials": [
            {"number": 1, "targetId": "a", "status": "GENERATION", "generationAttempt": 1, "progress": {"status": "GENERATION"}},
            {"number": 2, "targetId": "b", "status": "GENERATION", "generationAttempt": 1, "progress": {"status": "GENERATION"}}]}
        def response(base, path, **kwargs):
            if path == "/campaigns/saved/observation": return saved
            if "/1/activity?" in path: raise RuntimeError("activity offline")
            if "/2/activity?" in path: return {"text": '{"type":"message","text":"healthy worker"}\n', "nextCursor": 50, "more": False, "reset": False}
            self.fail(path)
        output = io.StringIO()
        with patch.object(client, "capabilities"), patch.object(client, "request", side_effect=response), contextlib.redirect_stdout(output):
            client.main(["--workspace", self.root, "watch", "--campaign", "saved", "--once", "--json"])
        values = [json.loads(line) for line in output.getvalue().splitlines()]
        self.assertIn("1/1", values[0]["activityErrors"])
        self.assertTrue(any(value.get("event", {}).get("text") == "healthy worker" for value in values))

    def test_watch_prefers_active_work_and_pins_it(self):
        args = SimpleNamespace(campaign=None, screening=None, workspace="/missing")
        with patch.object(client, "request", side_effect=[{"active": ""}, {"active": "selection"}]) as request:
            self.assertEqual(client.watch_owner(args, "http://localhost", time.monotonic() + 10), ("screening", "selection"))
        self.assertTrue(all(len(call.args) == 2 for call in request.call_args_list))

    def test_watch_uses_backend_session_when_idle(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "campaign-session.json").write_text('{"campaignId":"saved"}')
            args = SimpleNamespace(campaign=None, screening=None, workspace=root)
            with patch.object(client, "request", return_value={"active": ""}):
                self.assertEqual(client.watch_owner(args, "http://localhost", time.monotonic() + 10), ("campaign", "saved"))

    def test_activity_cursor_handles_partial_json_and_resets_without_mixing_attempts(self):
        event = json.dumps({"type": "item.completed", "text": "message α"}) + "\n"
        pages = [{"text": event[:15], "nextCursor": 15, "more": True, "reset": False},
                 {"text": event[15:], "nextCursor": len(event.encode()), "more": False, "reset": False}]
        cursors = {}
        deadline = time.monotonic() + 10
        with patch.object(client, "request", side_effect=pages) as request:
            events, caught_up = client.watch_activity("http://localhost", "saved", (1, 2), cursors, deadline)
        self.assertTrue(caught_up)
        self.assertEqual([e["event"]["text"] for e in events], ["message α"])
        self.assertIn("cursor=15", request.call_args.args[1])
        empty = {"text": "", "nextCursor": len(event.encode()), "more": False, "reset": False}
        with patch.object(client, "request", return_value=empty):
            self.assertEqual(client.watch_activity("http://localhost", "saved", (1, 2), cursors, deadline), ([], True))
        with patch.object(client, "request", return_value=dict(empty, nextCursor=0)) as request:
            client.watch_activity("http://localhost", "saved", (1, 3), cursors, deadline)
        self.assertIn("attempt=3&cursor=-1", request.call_args.args[1])
        cursors[(1, 2)]["partial"] = "discard me"
        with patch.object(client, "request", return_value=dict(empty, text=event, reset=True)):
            events, caught_up = client.watch_activity("http://localhost", "saved", (1, 2), cursors, deadline)
        self.assertEqual(events[0]["type"], "activity-reset")
        self.assertEqual(events[1]["event"]["text"], "message α")

    def test_watch_pages_are_bounded(self):
        page = {"text": "", "nextCursor": 1, "more": True, "reset": False}
        with patch.object(client, "request", return_value=page) as request:
            _, caught_up = client.watch_activity("http://localhost", "saved", (1, 1), {}, time.monotonic() + 10)
        self.assertEqual(request.call_count, 4)
        self.assertFalse(caught_up)

    def test_watch_keeps_generation_activity_during_preparation(self):
        campaign = {"status": "RUNNING", "trials": [{"number": 1, "status": "PREPARATION", "attempts": [
            {"number": 1, "stage": "GENERATION"}, {"number": 2, "stage": "REPAIR"}, {"number": 3, "stage": "PREPARATION"}]}]}
        campaign["trials"][0].update(generationAttempt=2, progress={"substage": "BUILD"})
        with patch.object(client, "request", return_value=campaign):
            snapshot, source = client.watch_snapshot("http://localhost", "campaign", "saved", time.monotonic() + 10)
        self.assertEqual(source, [(1, 2)])
        self.assertEqual(snapshot["trials"][0]["progress"]["substage"], "BUILD")

    def test_watch_reports_infrastructure_failure_and_stops_without_actions(self):
        self.root = "/work"
        campaign = {"status": "NEEDS_ATTENTION", "problem": {"category": "INFRASTRUCTURE", "code": "BUILD", "message": "framework failure"},
                    "trials": [{"number": 1, "status": "BLOCKED", "generationAttempt": 1, "progress": {"status": "GENERATION"}}]}
        progress = {"attempt": {"stage": "PREPARATION"}, "substage": "BUILD", "repairTurns": 0, "infrastructureRetries": 2,
                    "elapsedMillis": 1000, "remote": {"stageDirectory": "build", "status": "FAILED"}}
        event = {"type": "item.completed", "text": "inspect build log"}
        page = {"text": json.dumps(event) + "\n", "nextCursor": 75, "more": False, "reset": False}
        campaign["trials"][0].update(generationAttempt=1, progress=progress)
        code, output, request = self.cli(["watch", "--campaign", "saved", "--json"], [campaign, page])
        values = [json.loads(line) for line in output.splitlines()]
        self.assertEqual(code, 0)
        self.assertEqual(values[0]["status"], "NEEDS_ATTENTION")
        self.assertEqual(values[0]["trials"][0]["progress"]["repairTurns"], 0)
        self.assertEqual(values[1]["event"], event)
        self.assertEqual(values[-1]["reason"], "status")
        self.assertTrue(all(len(call.args) == 2 for call in request.call_args_list))

    def test_watch_waits_for_cancellation_confirmation_and_times_out(self):
        self.root = "/work"
        states = [{"status": "CANCELLATION_PENDING", "trials": []}, {"status": "CANCELLED", "trials": []}]
        with patch.object(client.time, "sleep"):
            _, output, request = self.cli(["watch", "--campaign", "saved", "--json"], states)
        values = [json.loads(line) for line in output.splitlines()]
        self.assertEqual([v["status"] for v in values if v["type"] == "status"], ["CANCELLATION_PENDING", "CANCELLED"])
        self.assertEqual(request.call_count, 2)
        with patch.object(client.time, "monotonic", side_effect=[0, 0, 2, 2]):
            _, output, request = self.cli(["watch", "--campaign", "saved", "--timeout", "1", "--json"], [{"status": "WAITING_FOR_REMOTE", "trials": []}])
        self.assertEqual(json.loads(output.splitlines()[-1])["reason"], "timeout")
        request.assert_called_once()

    def test_watch_screening_shows_counts_and_stops_for_review(self):
        self.root = "/work"
        state = {"status": "READY_FOR_REVIEW", "activity": {"phase": "SCREENING"}, "progress": {
            "phase": "CONFIRMATIONS", "initialCompleted": 10, "initialTotal": 10, "confirmationsCompleted": 30, "confirmationsTotal": 30}}
        _, output, request = self.cli(["watch", "--screening", "selection"], [state])
        self.assertIn("CONFIRMATIONS", output)
        self.assertIn("initial=10/10", output)
        self.assertIn("confirmations=30/30", output)
        request.assert_called_once()

    def test_readable_watch_uses_observed_counters_and_separate_retry_counts(self):
        snapshot = {"kind": "campaign", "id": "saved", "status": "RUNNING", "trials": [{"number": 1, "targetId": "a", "status": "GENERATION", "progress": {
            "generation": {"state": "ACTIVE", "turns": 2, "commandsStarted": 3, "commandsCompleted": 2, "edits": 1,
                           "messages": 4, "lastActivityAt": "2026-10-21T12:00:00Z"}, "repairTurns": 0, "infrastructureRetries": 2}}]}
        line = client.watch_line(snapshot)
        for expected in ("turns=2", "commands=2/3", "edits=1", "messages=4", "repairs=0 infraRetries=2", "lastActivity=2026-10-21"):
            self.assertIn(expected, line)

    def test_target_mutations_use_explicit_ids_and_http_methods(self):
        with tempfile.TemporaryDirectory() as self.root:
            server = Path(self.root) / "server.json"
            server.write_text('{"id":"b","host":"second","workspace":"/work"}')
            _, _, request = self.cli(["target", "add", "--campaign", "saved", "--id", "b", "--server", str(server)], [{}])
            self.assertEqual(request.call_args.args[1], "/campaigns/saved/targets/b")
            self.assertEqual(request.call_args.kwargs["method"], "PUT")
            _, _, request = self.cli(["target", "remove", "--campaign", "saved", "--id", "b"], [{}])
            self.assertEqual(request.call_args.kwargs["method"], "DELETE")

    def test_watch_reads_all_active_trials_and_keeps_activity_cursors_separate(self):
        saved = {"status":"RUNNING", "poolRevision":2, "targets":{"a":{"status":"BUSY"},"b":{"status":"BUSY"}}, "trials":[
            {"number":1,"targetId":"a","status":"GENERATION","generationAttempt":1},
            {"number":2,"targetId":"b","status":"TUNING","generationAttempt":1}]}
        with patch.object(client, "request", return_value=saved) as request:
            snapshot, sources = client.watch_snapshot("http://localhost", "campaign", "saved", time.monotonic()+10)
        self.assertEqual([t["targetId"] for t in snapshot["trials"]], ["a","b"])
        self.assertEqual(sources, [(1,1),(2,1)])
        request.assert_called_once()
        self.assertIn("server=b:BUSY", client.watch_line(snapshot))



class CampaignV8OutputTest(unittest.TestCase):
    def test_truncated_selection_response_preserves_previous_file_and_warns_against_retry(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "details.json"
            path.write_text("previous")
            response = io.BytesIO(b'{"testing":')
            response.length = 5_000_000
            with patch.object(client, "capabilities"), patch.object(client, "urlopen", return_value=response) as send:
                with self.assertRaisesRegex(RuntimeError, "may have accepted"):
                    client.main(["campaign", "proposal", "--id", "saved", "--target", "a", "--output", str(path)])
            send.assert_called_once()
            self.assertEqual(path.read_text(), "previous")
            self.assertEqual(list(path.parent.iterdir()), [path])

    def test_full_proposals_stream_large_selected_subset_and_amendment_responses(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "details.json"
            for action, extra, body in (("proposal", [], None), ("proposal", ["--target", "a"], {"targets": ["a"]}),
                                        ("amend-trials", ["--trials", "10"], {"trials": 10})):
                with self.subTest(action=action, extra=extra):
                    payload = b'{"testing":["' + b'x' * 4_316_556 + b'"]}'
                    with patch.object(client, "capabilities"), patch.object(client, "urlopen", return_value=io.BytesIO(payload)) as send, contextlib.redirect_stdout(io.StringIO()):
                        self.assertEqual(0, client.main(["campaign", action, "--id", "saved", *extra, "--output", str(path)]))
                    send.assert_called_once()
                    request = send.call_args.args[0]
                    self.assertEqual(request.get_method(), "POST" if body else "GET")
                    self.assertEqual(json.loads(request.data) if request.data else None, body)
                    self.assertEqual(path.read_bytes(), payload)

    def test_large_response_streams_and_interrupted_write_preserves_destination(self):
        import io
        class Response(io.BytesIO):
            def read(self, size=-1):
                self.assert_size(size)
                return super().read(size)
            def assert_size(self, size):
                if size != 65536:
                    raise AssertionError(f"Unbounded read: {size}")
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "large.json"
            payload = b'{"data":"' + b'x' * 3_000_000 + b'"}'
            with patch.object(client, "urlopen", return_value=Response(payload)):
                receipt = client.request("http://localhost", "/campaigns/id", output=path)
            self.assertTrue(receipt["streamed"])
            self.assertEqual(payload, path.read_bytes())
            class Interrupted(Response):
                def read(self, size=-1):
                    if self.tell() > 0:
                        raise OSError("interrupted transfer")
                    return super().read(size)
            with patch.object(client, "urlopen", return_value=Interrupted(payload)):
                with self.assertRaises(RuntimeError):
                    client.request("http://localhost", "/campaigns/id", output=path)
            self.assertEqual(payload, path.read_bytes())
            self.assertEqual([path], list(Path(directory).iterdir()))

    def test_activity_bound_counts_encoded_bytes(self):
        for text in ('é' * 10000, '\\"' * 10000):
            event = client.bounded_activity({"type": "activity", "event": {"text": text}})
            self.assertLessEqual(len(json.dumps(event, ensure_ascii=False).encode()), 4096)
            self.assertTrue(event["event"]["truncated"])

    def test_screening_status_and_progress_retry_details(self):
        args = SimpleNamespace(campaign=None, screening="screening-id", timeout=3)
        with patch.object(client, "request", return_value={"id": "screening-id", "status": "RUNNING"}) as request:
            result = client.status(args, "http://localhost")
        self.assertEqual(result["screening"]["id"], "screening-id")
        self.assertNotIn("Campaign none", client.status_table(result))
        self.assertEqual(request.call_args.args[1], "/screenings/screening-id")
        progress = {"capacityWait": {"retries": 2, "nextRetryAt": "soon", "deadline": "later"}, "quotaRetryAt": "tomorrow"}
        trial = {"number": 1, "status": "WAITING_FOR_CAPACITY", "progress": progress}
        value = {"baseUrl": "localhost", "checkedAt": "now", "partial": False,
                 "campaign": {"id": "id", "status": "RUNNING", "trials": [trial]}}
        self.assertIn("retry 2 at soon", client.status_table(value))
        self.assertIn("tomorrow", client.status_table(value))

    def test_status_and_watch_distinguish_partial_and_stock_portfolios(self):
        campaign = {"kind": "campaign", "id": "test", "status": "SUCCEEDED", "trials": [
            {"number": 1, "status": "SUCCEEDED", "portfolio": {"status": "PARTIAL", "count": 2}},
            {"number": 2, "status": "SUCCEEDED", "portfolio": {"status": "STOCK_CONTROL", "count": 0}}]}
        table = client.status_table({"baseUrl": "localhost", "checkedAt": "now", "campaign": campaign,
                                     "partial": False, "errors": {}})
        self.assertIn("PARTIAL (2 new)", table)
        self.assertIn("STOCK_CONTROL (0 new)", table)
        line = client.watch_line(campaign)
        self.assertIn("portfolio=PARTIAL additions=2", line)
        self.assertIn("portfolio=STOCK_CONTROL additions=0", line)

    def test_cleanup_status_survives_controller_shutdown(self):
        with tempfile.TemporaryDirectory() as directory:
            workspace = Path(directory).resolve() / "removed-workspace"
            key = client.hashlib.sha256(json.dumps(str(workspace)).encode()).hexdigest()
            receipts = workspace.parent / ".mork-cleanup" / key
            digest = "a" * 64
            receipt = {"digest": digest, "status": "PENDING", "completed": [], "pending": {"host": "offline"}}
            client.write_json(receipts / (digest + ".receipt.json"), receipt)
            args = SimpleNamespace(command="cleanup", action="status", digest=digest, workspace=str(workspace))
            self.assertEqual(receipt, client.cleanup_local(args))
            with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                client.main(["--workspace", str(workspace), "cleanup", "apply", "--digest", "../escape"])
            self.assertEqual(error.exception.code, 2)

    def test_remote_assignments_stream_directly_to_combined_output(self):
        import io
        class Response(io.BytesIO):
            def read(self, size=-1):
                if size != 65536:
                    raise AssertionError("Unbounded response read")
                return super().read(size)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "remote.json"
            args = SimpleNamespace(command="remote", campaign="campaign", trial=[1, 2], timeout=10,
                                   assignment=None, all_assignments=True, response_output=str(path))
            payload = b'{"jobs":"' + b'x' * 3_000_000 + b'"}'
            with patch.object(client, "urlopen", side_effect=lambda *a, **k: Response(payload)):
                result = client.remote(args, "http://localhost")
            self.assertTrue(result["streamed"])
            self.assertEqual({"1", "2"}, set(json.loads(path.read_text())))

if __name__ == "__main__":
    unittest.main()
