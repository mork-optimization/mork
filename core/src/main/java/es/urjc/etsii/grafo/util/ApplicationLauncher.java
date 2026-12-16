package es.urjc.etsii.grafo.util;

import org.springframework.boot.system.ApplicationHome;

import java.io.File;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

/** Resolve the same solver executable for tools and screening workers, including IDE launches. */
public final class ApplicationLauncher {
    private ApplicationLauncher() {}

    public static List<String> javaCommand(Class<?> applicationType, String... jvmArgs) {
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-da"));
        args.addAll(List.of(jvmArgs));
        File source = applicationSource(applicationType);
        if (source != null && source.isFile()) {
            args.addAll(List.of("-jar", source.getAbsolutePath()));
        } else {
            var entries = new ArrayList<String>();
            for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
                entries.add(Path.of(entry).toAbsolutePath().normalize().toString());
            }
            args.addAll(List.of("-cp", String.join(File.pathSeparator, entries), System.getProperty("sun.java.command").split("\\s+", 2)[0]));
        }
        return args;
    }
    public static File applicationSource(Class<?> applicationType) {
        // A thin executable JAR can load the importer from a dependency. Its code source
        // then identifies that dependency, while the launcher still needs the application JAR.
        String classpath = System.getProperty("java.class.path");
        String launched = System.getProperty("sun.java.command", "");
        try {
            Path entry = Path.of(classpath);
            if (Files.isRegularFile(entry) && (launched.equals(classpath) || launched.startsWith(classpath + " "))) return entry.toAbsolutePath().toFile();
        } catch (InvalidPathException ignored) { /* A multi-entry classpath is not one executable JAR. */ }
        return new ApplicationHome(applicationType).getSource();
    }
}
