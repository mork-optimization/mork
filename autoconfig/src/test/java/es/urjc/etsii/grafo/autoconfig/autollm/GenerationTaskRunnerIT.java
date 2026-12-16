package es.urjc.etsii.grafo.autoconfig.autollm;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import java.nio.file.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GenerationTaskRunnerIT {
    @TempDir Path temp;
    @ParameterizedTest @ValueSource(strings = {"success", "failure", "timeout", "cancel", "quota", "quota-archive", "capacity", "capacity-archive"})
    void archivesAndAccountsAfterEveryProcessOutcome(String outcome) throws Exception {
        Path home = temp.resolve("codex-home"), checkout = temp.resolve("checkout"), output = temp.resolve("attempt");
        Files.createDirectories(checkout);
        Path cli = temp.resolve("codex-fixture");
        Files.writeString(cli, "#!/bin/sh\nexport CODEX_HOME='" + home + "'\nexec '" + Path.of(System.getProperty("java.home"), "bin/java") + "' -cp '" + System.getProperty("java.class.path").replace("'", "'\\''") + "' " + AutoLlmCodexFixture.class.getName() + " \"$@\"\n");
        assertTrue(cli.toFile().setExecutable(true));
        var config = new AutoLlmConfig(null, null, null, null, null, null, null, null, null,
                new AutoLlmConfig.Generation(null, cli.toString(), null, null, outcome.startsWith("capacity") ? "capacity-fixture" : outcome.startsWith("quota") ? "quota-fixture" : outcome.equals("failure") ? "fail-fixture" : outcome.equals("success") ? null : "hang-fixture", null, null, false), null, null, null,
                new AutoLlmConfig.Execution(1, 50L, 2000L, 5000L, 5000L, 5000L, 5000L, 5000L, "128m", null, null));
        var runner = spy(new GenerationTaskRunner(new AutoLlmProcessRunner(), new MockEnvironment().withProperty("CODEX_HOME", home.toString())));
        Runnable task = () -> runner.run(config, checkout, output, "custom fixture prompt", null, () -> {
            if (!outcome.equals("cancel")) return false;
            try { return Files.readString(output.resolve("stdout.log")).contains("fixture.ready"); } catch (Exception e) { return false; }
        });
        if (outcome.endsWith("-archive")) {
            doThrow(new GenerationEvidence.ArchiveException("fixture archive failed", null)).when(runner).archive(any(), any(), any());
            assertThrows(GenerationEvidence.ArchiveException.class, task::run);
            return;
        }
        if (outcome.equals("success")) assertDoesNotThrow(task::run);
        else if (outcome.equals("cancel")) assertThrows(CancellationException.class, task::run);
        else if (outcome.equals("capacity")) assertThrows(GenerationCapacityUtil.CapacityException.class, task::run);
        else if (outcome.equals("quota")) {
            var quota = assertThrows(GenerationQuotaUtil.QuotaLimitException.class, task::run);
            assertTrue(quota.retryAt().isAfter(java.time.Instant.now().plusSeconds(3000)));
            assertEquals(AutoLlmFailureUtil.Category.QUOTA, AutoLlmFailureUtil.describe(quota, output).category());
        }
        else assertThrows(IllegalStateException.class, task::run);
        var evidence = AutoLlmFileUtil.read(output.resolve("evidence.json"), GenerationEvidence.Evidence.class);
        assertEquals("ARCHIVED", evidence.status()); assertEquals("COMPLETE", evidence.usage().status()); assertEquals(20L, evidence.usage().tokens().totalTokens());
        String sourceInstructions;
        try (var input = getClass().getResourceAsStream("/autollm/source-instructions.txt")) {
            sourceInstructions = new String(java.util.Objects.requireNonNull(input).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String expectedPrompt = Files.readString(output.resolve("prompt.txt"));
        assertTrue(expectedPrompt.startsWith("custom fixture prompt"));
        assertTrue(expectedPrompt.contains("write-check.py"));
        assertTrue(expectedPrompt.endsWith(sourceInstructions));
        assertTrue(Files.readString(output.resolve(evidence.conversations().getFirst().path())).contains("custom fixture prompt"));
        var owner = AutoLlmFileUtil.read(output.resolve("owner.json"), java.util.Map.class);
        var command = assertInstanceOf(java.util.List.class, owner.get("command"));
        assertEquals(expectedPrompt, command.getLast());
        if (config.generation().model() != null) assertEquals(config.generation().model(), command.get(command.indexOf("--model") + 1));
        assertFalse(ProcessHandle.of(((Number) owner.get("pid")).longValue()).map(ProcessHandle::isAlive).orElse(false));
        if (outcome.equals("success")) {
            assertNotNull(runner.recoveredResult(output, evidence.sessionId()));
            Files.writeString(output.resolve("manifest.json"), "{}");
            assertNull(runner.recoveredResult(output, evidence.sessionId()));
            assertEquals("{}", Files.readString(output.resolve("manifest.json")));
            Path resumed = temp.resolve("resumed-attempt");
            var result = runner.run(config, checkout, resumed, "custom continuation", evidence.sessionId(), () -> false);
            assertEquals(evidence.sessionId(), result.sessionId());
            String resumedPrompt = Files.readString(resumed.resolve("prompt.txt"));
            assertTrue(resumedPrompt.startsWith("custom continuation"));
            assertTrue(resumedPrompt.contains(resumed.resolve("write-check.py").toString()));
            assertTrue(resumedPrompt.endsWith(sourceInstructions));
            var resumedOwner = AutoLlmFileUtil.read(resumed.resolve("owner.json"), java.util.Map.class);
            var resumedCommand = assertInstanceOf(java.util.List.class, resumedOwner.get("command"));
            assertEquals(java.util.List.of("exec", "--sandbox", "workspace-write", "resume"), resumedCommand.subList(1, 5));
            assertTrue(GenerationWriteCheck.verified(resumed));
            assertEquals(evidence.sessionId(), resumedCommand.get(resumedCommand.indexOf("resume") + 1));
            assertEquals("fixture-model", resumedCommand.get(resumedCommand.indexOf("--model") + 1));
            var selection = AutoLlmFileUtil.read(resumed.resolve("model-selection.json"), java.util.Map.class);
            assertEquals("fixture-model", selection.get("resolvedModel")); assertNull(selection.get("resolvedProvider"));
            assertEquals("PARTIAL", selection.get("observation"));
            assertEquals(resumedPrompt, resumedCommand.getLast());

            var readOnly = new AutoLlmConfig(null, null, null, null, null, null, null, null, null,
                    new AutoLlmConfig.Generation(null, cli.toString(), null, null, "readonly-resume-fixture", null, null, false),
                    null, null, null, config.execution());
            Path blocked = temp.resolve("blocked-resume");
            var failure = assertThrows(AutoLlmFailureUtil.StageException.class, () ->
                    runner.run(readOnly, checkout, blocked, "another continuation", evidence.sessionId(), () -> false));
            assertEquals("GENERATION_WRITE_UNVERIFIED", failure.failure().code());
            assertFalse(GenerationWriteCheck.verified(blocked));
            assertNull(runner.recoveredResult(blocked, evidence.sessionId()));
            assertTrue(GenerationWriteCheck.verified(resumed));
            assertTrue(Files.exists(blocked.resolve("evidence.json")));
        }
    }
}
