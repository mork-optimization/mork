package es.urjc.etsii.grafo.services;

import es.urjc.etsii.grafo.util.PythonUtil;
import org.apache.commons.io.FileUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Executes packaged tools with either a user-supplied interpreter or Mork's local environment. */
@Service
public class PythonTools {
    private final String interpreter;

    public PythonTools(@Value("${tools.python:}") String interpreter) {
        this.interpreter = interpreter;
    }

    /** Explicit interpreters are never modified. The managed venv lives in the launch directory. */
    public String prepare() {
        if (!interpreter.isBlank()) return interpreter;
        String python = PythonUtil.getPythonPath(true);
        try {
            var directory = Files.createTempDirectory(Path.of(python).getParent(), "mork-pip-");
            try {
                var requirements = directory.resolve("requirements.txt");
                extract("instance-selector/requirements.txt", requirements);
                PythonUtil.run(python, "-m", "pip", "install", "-r", requirements.toString());
            } finally {
                FileUtils.deleteDirectory(directory.toFile());
            }
            return python;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare the Python environment", e);
        }
    }

    /** Extract a fixed module set together so sibling imports work in a packaged solver. */
    public void run(String tool, List<String> arguments) {
        var python = prepare();
        try {
            var directory = Files.createTempDirectory("mork-tool-");
            try {
                var files = switch (tool) {
                    case "instance-selector" -> List.of("instance-selector.py");
                    case "complexity-analysis" -> List.of("complexity-analysis.py", "time_stats.py", "fitting.py", "dashboard.py");
                    default -> throw new IllegalArgumentException("Unknown Python tool " + tool);
                };
                for (String file : files) extract(tool + "/" + file, directory.resolve(file));
                var args = new ArrayList<>(List.of("-u", directory.resolve(files.getFirst()).toString()));
                args.addAll(arguments);
                PythonUtil.run(python, args.toArray(String[]::new));
            } finally {
                FileUtils.deleteDirectory(directory.toFile());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot extract " + tool, e);
        }
    }

    private static void extract(String name, Path target) throws IOException {
        try (var source = PythonTools.class.getResourceAsStream("/" + name)) {
            if (source == null) throw new IOException("Missing bundled resource " + name);
            Files.copy(source, target);
        }
    }
}
