package es.urjc.etsii.grafo.autoconfig.autollm;

import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The agent's shell runs this check. A controller-side write would miss a read-only agent sandbox. */
record GenerationWriteCheck(Path checkout, Path attempt, String token) {
    static GenerationWriteCheck prepare(Path checkout, Path attempt) throws IOException {
        var check = new GenerationWriteCheck(checkout.toRealPath(), attempt, UUID.randomUUID().toString());
        String script = """
                from pathlib import Path
                import tempfile
                root = Path(%s)
                if Path.cwd().resolve() != root:
                    raise SystemExit("Run this check from the assigned trial checkout")
                mailbox = root / ".mork-metadata"
                mailbox.mkdir(exist_ok=True)
                if mailbox.is_symlink():
                    raise SystemExit("Expected the trial's own metadata directory")
                token = "%s"
                with tempfile.NamedTemporaryFile(dir=root) as probe:
                    probe.write(token.encode())
                    probe.flush()
                    assert Path(probe.name).read_text() == token
                marker = mailbox / (token + ".write-check")
                with marker.open("x") as output:
                    output.write(token)
                print("Verified checkout and metadata writes")
                """.formatted(AutoLlmFileUtil.JSON.writeValueAsString(check.checkout.toString()), check.token);
        Files.writeString(attempt.resolve("write-check.py"), script);
        return check;
    }

    String instruction() {
        return "First run this command in the trial checkout, including on resume, before editing or requesting metadata:\npython3 "
                + es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadPathUtil.quote(attempt.resolve("write-check.py").toAbsolutePath().toString())
                + "\nIf it fails, stop and return generationStatus BLOCKED with the diagnostic in limitations.";
    }

    void collect() throws IOException {
        Path mailbox = checkout.resolve(".mork-metadata");
        Path marker = mailbox.resolve(token + ".write-check");
        boolean verified = Files.isDirectory(mailbox, NOFOLLOW_LINKS) && Files.isRegularFile(marker, NOFOLLOW_LINKS)
                && Files.size(marker) == token.length() && Files.readString(marker).equals(token);
        AutoLlmFileUtil.write(attempt.resolve("write-check.json"), Map.of("verified", verified, "token", token));
        if (verified) Files.delete(marker);
    }

    static boolean verified(Path attempt) {
        Path receipt = attempt.resolve("write-check.json");
        return Files.isRegularFile(receipt, NOFOLLOW_LINKS)
                && Boolean.TRUE.equals(AutoLlmFileUtil.read(receipt, Map.class).get("verified"));
    }
}
