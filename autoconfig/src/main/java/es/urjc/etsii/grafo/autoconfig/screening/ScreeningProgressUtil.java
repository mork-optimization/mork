package es.urjc.etsii.grafo.autoconfig.screening;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFileUtil;
import tools.jackson.core.type.TypeReference;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

public final class ScreeningProgressUtil {
    private ScreeningProgressUtil() {}
    public static void update(Path output, String phase, Map<String,?> counts) {
        Path file = output.resolve("screening-progress.json");
        Map<String, Object> value = Files.exists(file) ? AutoLlmFileUtil.read(file, new TypeReference<>() {}) : new LinkedHashMap<>();
        value.putAll(counts);
        value.put("phase", phase);
        value.put("updatedAt", Instant.now().toString());
        AutoLlmFileUtil.write(file, value);
    }
}
