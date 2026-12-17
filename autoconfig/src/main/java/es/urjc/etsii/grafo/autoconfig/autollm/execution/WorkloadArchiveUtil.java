package es.urjc.etsii.grafo.autoconfig.autollm.execution;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFileUtil;
import tools.jackson.core.type.TypeReference;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.*;

/** Portable snapshots with content hashes, permissions and bounded path resolution. */
public final class WorkloadArchiveUtil {
    private static final String MANIFEST = ".mork-transfer.json";
    public record Entry(String sha256, int mode, String link) {}
    private WorkloadArchiveUtil() {}

    public static void addTree(Map<String,Path> files, Path root, Path directory, boolean source) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) {
                if (source && !path.equals(directory) && excluded(path.getFileName().toString())) return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) {
                String name = root.relativize(path).toString().replace('\\', '/');
                if (source && excluded(path.getFileName().toString())) return FileVisitResult.CONTINUE;
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) files.put(name, path);
                return FileVisitResult.CONTINUE;
            }
        });
    }
    private static boolean excluded(String name) { return Set.of(".git", "target", "node_modules", ".codex", ".mork-metadata").contains(name); }

    public static void pack(Path archive, Map<String,Path> files) throws IOException {
        var manifest = new TreeMap<String,Entry>();
        Files.createDirectories(archive.getParent());
        try (var output = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (var item : new TreeMap<>(files).entrySet()) {
                if (item.getKey().equals(MANIFEST)) throw new IllegalArgumentException("Reserved transfer name");
                Path path = item.getValue();
                String link = Files.isSymbolicLink(path) ? Files.readSymbolicLink(path).toString() : null;
                manifest.put(item.getKey(), new Entry(link == null ? AutoLlmFileUtil.hash(path) : null, mode(path), link));
                var entry = new ZipEntry(item.getKey()); entry.setTime(0); output.putNextEntry(entry);
                if (link == null) Files.copy(path, output);
                output.closeEntry();
            }
            var entry = new ZipEntry(MANIFEST); entry.setTime(0); output.putNextEntry(entry);
            output.write(AutoLlmFileUtil.JSON.writeValueAsBytes(manifest)); output.closeEntry();
        }
    }

    /** Content identity is checked before compression, so unchanged layers are prepared only once. */
    public static synchronized String prepareLayer(Path cache, Map<String,Path> files) throws IOException {
        var manifest = new TreeMap<String,Entry>();
        for (var item : files.entrySet()) {
            Path path = item.getValue();
            String link = Files.isSymbolicLink(path) ? Files.readSymbolicLink(path).toString() : null;
            manifest.put(item.getKey(), new Entry(link == null ? AutoLlmFileUtil.hash(path) : null, mode(path), link));
        }
        String identity = AutoLlmFileUtil.hash(new ByteArrayInputStream(AutoLlmFileUtil.JSON.writeValueAsBytes(manifest)));
        Path descriptor = cache.resolve(identity + ".json");
        if (Files.exists(descriptor)) {
            String hash = AutoLlmFileUtil.JSON.readTree(Files.readString(descriptor)).path("sha256").asString();
            if (Files.isRegularFile(cache.resolve(hash + ".zip"))) {
                if (!hash.equals(AutoLlmFileUtil.hash(cache.resolve(hash + ".zip")))) throw new IOException("Cached transfer layer changed");
                return hash;
            }
        }
        Path temporary = cache.resolve(identity + ".tmp");
        pack(temporary, files);
        if (!manifest.equals(verify(temporary, cache))) throw new IOException("Inputs changed while preparing a transfer layer");
        String hash = AutoLlmFileUtil.hash(temporary);
        Files.move(temporary, cache.resolve(hash + ".zip"), StandardCopyOption.REPLACE_EXISTING);
        AutoLlmFileUtil.write(descriptor, Map.of("sha256", hash));
        return hash;
    }

    /** Layers contain immutable data and Git bundles, outside all workload reset paths. */
    public static void installLayer(Path archive, Path root) throws IOException {
        String hash = archive.getFileName().toString().replace(".zip", "");
        Path installed = archive.resolveSibling(hash + ".installed.json");
        if (Files.isRegularFile(installed) && matches(root, verify(archive, root))) return;
        if (!hash.equals(AutoLlmFileUtil.hash(archive))) throw new IOException("Frozen input layer changed");
        unpack(archive, root);
        AutoLlmFileUtil.write(installed, Map.of("sha256", hash));
    }

    public static void unpack(Path archive, Path root) throws IOException {
        Files.createDirectories(root);
        try (var zip = new ZipFile(archive.toFile())) {
            var manifest = verifiedEntries(zip, root);
            for (var item : manifest.entrySet()) {
                Path target = WorkloadPathUtil.inside(root, item.getKey());
                Files.createDirectories(target.getParent());
                if (Files.isSymbolicLink(target)) Files.delete(target);
                if (item.getValue().link() == null) {
                    Path temporary = target.resolveSibling(target.getFileName() + ".transfer-tmp");
                    try (var input = zip.getInputStream(zip.getEntry(item.getKey()))) { Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING); }
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                    permissions(target, item.getValue().mode());
                }
            }
            for (var item : manifest.entrySet()) if (item.getValue().link() != null) {
                Path target = WorkloadPathUtil.inside(root, item.getKey());
                Files.deleteIfExists(target); Files.createSymbolicLink(target, Path.of(item.getValue().link()));
            }
        }
    }

    /** Verify every member without expanding the archive. */
    public static Map<String,Entry> verify(Path archive, Path root) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) { return Map.copyOf(verifiedEntries(zip, root)); }
    }
    public static boolean matches(Path root, Map<String,Entry> entries) throws IOException {
        for (var item : entries.entrySet()) {
            Path path = WorkloadPathUtil.inside(root, item.getKey()); var expected = item.getValue();
            if (expected.link() != null) {
                if (!Files.isSymbolicLink(path) || !Files.readSymbolicLink(path).toString().equals(expected.link())) return false;
            } else if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || !expected.sha256().equals(AutoLlmFileUtil.hash(path))) return false;
        }
        return true;
    }

    private static Map<String,Entry> verifiedEntries(ZipFile zip, Path root) throws IOException {
        var descriptor = zip.getEntry(MANIFEST);
        if (descriptor == null) throw new IOException("Transfer manifest missing");
        Map<String,Entry> manifest;
        try (var input = zip.getInputStream(descriptor)) { manifest = AutoLlmFileUtil.JSON.readValue(input.readAllBytes(), new TypeReference<>() {}); }
        var seen = new HashSet<String>();
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            if (entry.getName().equals(MANIFEST)) continue;
            Entry expected = manifest.get(entry.getName());
            if (expected == null || !seen.add(entry.getName())) throw new IOException("Unexpected or duplicate transfer entry");
            WorkloadPathUtil.inside(root, entry.getName());
            if (expected.link() == null) try (var input = zip.getInputStream(entry)) {
                if (!expected.sha256().equals(AutoLlmFileUtil.hash(input))) throw new IOException("Transfer checksum failed: " + entry.getName());
            } else {
                Path path = WorkloadPathUtil.inside(root, entry.getName());
                if (Path.of(expected.link()).isAbsolute() || !path.getParent().resolve(expected.link()).normalize().startsWith(root)) throw new IOException("Transfer symlink escapes workspace");
            }
        }
        if (!seen.equals(manifest.keySet())) throw new IOException("Incomplete transfer archive");
        return manifest;
    }
    public static void deleteTree(Path path) throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
            try {
                Files.walkFileTree(path, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
                        Files.deleteIfExists(file); return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                        if (error instanceof NoSuchFileException) return FileVisitResult.CONTINUE;
                        throw error;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                        if (error != null) throw error;
                        Files.deleteIfExists(directory); return FileVisitResult.CONTINUE;
                    }
                });
                return;
            } catch (DirectoryNotEmptyException error) {
                if (attempt == 2) throw error;
            }
        }
    }
    private static int mode(Path path) throws IOException {
        try {
            int value = 0;
            for (var permission : Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)) value |= 1 << (8 - permission.ordinal());
            return value;
        } catch (UnsupportedOperationException e) { return Files.isExecutable(path) ? 0755 : 0644; }
    }
    private static void permissions(Path path, int mode) throws IOException {
        try {
            var permissions = EnumSet.noneOf(PosixFilePermission.class);
            for (var permission : PosixFilePermission.values()) if ((mode & (1 << (8 - permission.ordinal()))) != 0) permissions.add(permission);
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException e) {
            if ((mode & 0111) != 0) makeExecutable(path);
        }
    }
    static void makeExecutable(Path path) throws IOException {
        if (!path.toFile().setExecutable(true) && !Files.isExecutable(path))
            throw new IOException("Cannot restore executable permission: " + path);
    }
}
