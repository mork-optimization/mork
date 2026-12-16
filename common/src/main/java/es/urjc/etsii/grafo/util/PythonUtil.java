package es.urjc.etsii.grafo.util;

import org.apache.commons.lang3.ArrayUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class PythonUtil {
    private static final Logger log = LoggerFactory.getLogger(PythonUtil.class);

    public static final String VENV_PATH = "venv";
    public static final String PYTHON_PATH_VENV = VENV_PATH + "/bin/python3";
    public static final String PYTHON_PATH_WINDOWS_VENV = VENV_PATH + "/Scripts/python.exe";
    public static final String PYTHON_PATH = "python3";
    public static final String PYTHON_PATH_WINDOW = "python.exe";

    public static Process run(boolean venv, String... args) {
        var command = ArrayUtils.addFirst(args, getPythonPath(venv));
        Process process;
        try {
            process = new ProcessBuilder(command).inheritIO().start();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot start Python interpreter " + command[0], e);
        }
        try {
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IllegalStateException("Python exited with code " + exitCode + " running " + String.join(" ", command));
            }
            return process;
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for Python", e);
        }
    }

    public static String getPythonPath(boolean venv) {
        boolean isWindows = System.getProperty("os.name").toLowerCase().contains("win");
        if (!venv) {
            return isWindows ? PYTHON_PATH_WINDOW : PYTHON_PATH;
        }
        if (!Files.exists(Path.of(VENV_PATH))) {
            log.debug("Creating Python venv at {}", VENV_PATH);
            run(false, "-m", "venv", VENV_PATH);
        }
        return isWindows ? PYTHON_PATH_WINDOWS_VENV : PYTHON_PATH_VENV;
    }
}
