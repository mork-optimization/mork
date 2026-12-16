package es.urjc.etsii.grafo.services;

import es.urjc.etsii.grafo.util.PythonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mockStatic;

class PythonToolsTest {
    @Test
    void failedInstallStopsSelectionAndCleansUpTemporaryResources(@TempDir Path bin) {
        var tools = new PythonTools("");
        String interpreter = bin.resolve("python").toString();
        var failure = new IllegalStateException("pip failed");
        try (var python = mockStatic(PythonUtil.class)) {
            python.when(() -> PythonUtil.getPythonPath(true)).thenReturn(interpreter);
            python.when(() -> PythonUtil.run(eq(interpreter), eq("-m"), eq("pip"), eq("install"), eq("-r"), anyString()))
                    .thenAnswer(call -> {
                        Path requirements = Path.of((String) call.getArgument(5));
                        assertEquals(bin, requirements.getParent().getParent());
                        assertEquals(Files.readString(Path.of("../requirements.txt")), Files.readString(requirements));
                        throw failure;
                    });
            assertSame(failure, assertThrows(IllegalStateException.class, () -> tools.run("instance-selector", List.of())));
            var file = org.mockito.ArgumentCaptor.forClass(String.class);
            python.verify(() -> PythonUtil.getPythonPath(true));
            python.verify(() -> PythonUtil.run(eq(interpreter), eq("-m"), eq("pip"), eq("install"), eq("-r"), file.capture()));
            python.verifyNoMoreInteractions();
            assertFalse(Files.exists(Path.of(file.getValue()).getParent()));
        }
    }

    @Test
    void customInterpreterUsesBundledModulesWithoutInstallingPackages() {
        try (var python = mockStatic(PythonUtil.class)) {
            python.when(() -> PythonUtil.run(eq("custom"), eq("-u"), anyString(), eq("--report"), eq("result.json")))
                    .thenAnswer(call -> {
                        Path script = Path.of((String) call.getArgument(2));
                        assertTrue(Files.isRegularFile(script));
                        assertTrue(Files.isRegularFile(script.resolveSibling("time_stats.py")));
                        assertTrue(Files.isRegularFile(script.resolveSibling("fitting.py")));
                        assertTrue(Files.isRegularFile(script.resolveSibling("dashboard.py")));
                        return null;
                    });
            new PythonTools("custom").run("complexity-analysis", List.of("--report", "result.json"));
            var file = org.mockito.ArgumentCaptor.forClass(String.class);
            python.verify(() -> PythonUtil.run(eq("custom"), eq("-u"), file.capture(), eq("--report"), eq("result.json")));
            python.verifyNoMoreInteractions();
            assertFalse(Files.exists(Path.of(file.getValue()).getParent()));
        }
    }
}
