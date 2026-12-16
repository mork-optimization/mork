package es.urjc.etsii.grafo.orchestrator;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.util.PythonUtil;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mockStatic;

class InstanceSelectorTest {
    @Test
    void failedInstallStopsSelectionAndCleansUpTemporaryResources() {
        var selector = new InstanceSelector<>(null, new InstanceConfiguration(), null, null);
        var failure = new IllegalStateException("pip failed");
        try (var python = mockStatic(PythonUtil.class)) {
            python.when(() -> PythonUtil.run(eq(true), eq("-m"), eq("pip"), eq("install"), eq("-r"), anyString()))
                    .thenAnswer(call -> {
                        Path requirements = Path.of((String) call.getArgument(5));
                        assertTrue(requirements.isAbsolute());
                        Path directory = requirements.getParent();
                        assertNotEquals(Path.of("").toAbsolutePath(), directory);
                        assertTrue(Files.isRegularFile(directory.resolve("instance-selector.py")));
                        assertEquals(Files.readString(Path.of("../requirements.txt")), Files.readString(requirements));
                        throw failure;
                    });
            assertSame(failure, assertThrows(IllegalStateException.class, selector::selectInstances));
            var file = org.mockito.ArgumentCaptor.forClass(String.class);
            python.verify(() -> PythonUtil.run(eq(true), eq("-m"), eq("pip"), eq("install"), eq("-r"), file.capture()));
            python.verifyNoMoreInteractions();
            assertFalse(Files.exists(Path.of(file.getValue()).getParent()));
        }
    }
}
