package es.urjc.etsii.grafo.autoconfig.autollm;

import org.springframework.stereotype.Service;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

@Service
public class AutoLlmCampaignStore {
    private final Path root;
    private final Map<Path, CachedHash> hashes = new java.util.concurrent.ConcurrentHashMap<>();
    private record CachedHash(long size, long modified, String hash) {}
    public AutoLlmCampaignStore(AutoLlmConfig config) { this.root = AutoLlmNormalization.localPath(Path.of(config.workspace())); }
    public Path root() { return root; }
    public synchronized void requireReservation(String id) {
        if (AutoLlmCleanup.requested(root.resolve(id))) throw new IllegalStateException("Cleanup is pending; new execution is disabled");
        verifyReservation(id);
    }
    private void verifyReservation(String id) {
        Path file = root.resolve("operation-reservation.json");
        if (Files.exists(file)) {
            String owner = (String) AutoLlmFileUtil.read(file, Map.class).get("id");
            if (!id.equals(owner)) throw new IllegalStateException("Reconcile or cancel saved operation " + owner + " before starting another workload");
        }
    }
    public synchronized void reserve(String id) { requireReservation(id); AutoLlmFileUtil.write(root.resolve("operation-reservation.json"), Map.of("id", id)); }
    /** Acquire both ownership resources before exposing an active operation. */
    public OperationLease acquire(String id, Path directory) {
        var lock = lock();
        try {
            reserve(id);
            return new OperationLease(id, directory, lock);
        } catch (RuntimeException | Error e) {
            lock.close();
            throw e;
        }
    }
    public final class OperationLease implements AutoCloseable {
        private final String id;
        private final Path directory;
        private final ExecutionLock lock;
        private boolean closed;
        private OperationLease(String id, Path directory, ExecutionLock lock) {
            this.id = id; this.directory = directory; this.lock = lock;
        }
        /** Detach on controller shutdown: retain the reservation for recovery. */
        public synchronized void detach() {
            if (closed) return;
            closed = true;
            lock.close();
        }
        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            try { releaseReservation(id, directory); }
            finally { lock.close(); }
        }
    }
    public synchronized void releaseReservation(String id, Path directory) {
        verifyReservation(id);
        if (hasUncollectedJobs(directory)) return;
        try { Files.deleteIfExists(root.resolve("operation-reservation.json")); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public static boolean hasUncollectedJobs(Path directory) {
        for (Path path : AutoLlmFileUtil.ownedFiles(directory, "remote-job.json")) if (!Files.exists(path.getParent().resolve("collection-completed.json")) && !Files.exists(path.getParent().resolve("collection-discarded.json"))) return true;
        for (Path path : AutoLlmFileUtil.ownedFiles(directory, "local-job.json")) {
            Path output = path.getParent();
            if (AutoLlmLocalRecovery.unconfirmed(output) || Files.exists(output.resolve("workload-result.json"))
                    && !Files.exists(output.resolve("collection-completed.json")) && !Files.exists(output.resolve("collection-discarded.json"))) return true;
        }
        return false;
    }
    public Path directory(String id) {
        if (!id.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("Invalid campaign id");
        return root.resolve(id);
    }
    public synchronized void save(AutoLlmCampaign campaign) {
        AutoLlmFileUtil.write(directory(campaign.id).resolve("campaign.json"), campaign);
        AutoLlmFileUtil.write(directory(campaign.id).resolve("status.json"), campaign.statusSnapshot());
        var state = new LinkedHashMap<String,Object>(); state.put("campaignId", campaign.id); state.put("status", campaign.status);
        state.put("configurationPath", directory(campaign.id).resolve("control/config.json").toString()); state.put("targets", campaign.targets);
        state.put("updatedAt", Instant.now().toString()); AutoLlmFileUtil.write(root.resolve("campaign-session.json"), state);
    }
    public synchronized AutoLlmCampaign load(String id) {
        Path file = directory(id).resolve("campaign.json");
        if (!Files.exists(file)) throw new NoSuchElementException("Campaign does not exist: " + id);
        var campaign = AutoLlmFileUtil.read(file, AutoLlmCampaign.class);
        if (campaign.schemaVersion != AutoLlmCampaign.SCHEMA_VERSION) throw new IllegalStateException("Unsupported campaign schema " + campaign.schemaVersion + "; use a fresh workspace. Historical evidence remains available with the original controller.");
        return campaign;
    }
    public synchronized AutoLlmCampaign status(String id) {
        return AutoLlmFileUtil.read(directory(id).resolve("status.json"), AutoLlmCampaign.class);
    }
    public record Entry(String id, String createdAt, AutoLlmCampaign.CampaignStatus status) {}
    private record CachedEntry(java.nio.file.attribute.FileTime modified, Entry entry) {}
    private final Map<String, CachedEntry> entries = new HashMap<>();
    public synchronized List<Entry> entries() {
        var result = new ArrayList<Entry>();
        if (!Files.isDirectory(root)) return result;
        try (var directories = Files.list(root)) {
            for (Path dir : directories.toList()) {
                Path file = dir.resolve("status.json");
                if (!Files.isRegularFile(file)) continue;
                String id = dir.getFileName().toString();
                var modified = Files.getLastModifiedTime(file);
                var cached = entries.get(id);
                if (cached == null || !modified.equals(cached.modified())) {
                    var campaign = status(id);
                    cached = new CachedEntry(modified, new Entry(id, campaign.createdAt, campaign.status));
                    entries.put(id, cached);
                }
                result.add(cached.entry());
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        result.sort(Comparator.comparing(Entry::createdAt).reversed());
        return result;
    }
    public synchronized List<AutoLlmCampaign> statuses() {
        var result = new ArrayList<AutoLlmCampaign>();
        if (!Files.isDirectory(root)) return result;
        try (var directories = Files.list(root)) {
            for (Path directory : directories.toList()) if (Files.isRegularFile(directory.resolve("status.json"))) result.add(status(directory.getFileName().toString()));
        } catch (IOException e) { throw new UncheckedIOException(e); }
        result.sort(Comparator.comparing((AutoLlmCampaign c) -> c.createdAt).reversed());
        return result;
    }
    public synchronized List<AutoLlmCampaign> list() {
        var campaigns = new ArrayList<AutoLlmCampaign>();
        if (!Files.isDirectory(root)) return campaigns;
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.toList()) if (Files.isRegularFile(dir.resolve("campaign.json"))) campaigns.add(load(dir.getFileName().toString()));
        } catch (IOException e) { throw new UncheckedIOException(e); }
        campaigns.sort(Comparator.comparing((AutoLlmCampaign c) -> c.createdAt).reversed());
        return campaigns;
    }
    public synchronized void event(String id, String kind, Object detail) {
        AutoLlmFileUtil.append(directory(id).resolve("campaign-events.jsonl"), Map.of("timestamp", Instant.now().toString(), "kind", kind, "detail", detail));
    }
    public record Artifact(String path, long size, String sha256) {}
    public List<Artifact> artifacts(String id, String relativeDirectory, boolean includeHashes) {
        Path base = directory(id);
        Path search = relativeDirectory == null ? base : AutoLlmFileUtil.inside(base, relativeDirectory);
        var artifacts = new ArrayList<Artifact>();
        if (!Files.isDirectory(search)) return artifacts;
        try {
            for (Path path : AutoLlmEvidenceFiles.files(search)) {
                String name = base.relativize(path).toString().replace('\\', '/');
                if (AutoLlmEvidenceFiles.exists(path) && downloadable(name)) {
                    var attributes = AutoLlmEvidenceFiles.attributes(path);
                    long size = attributes.size(), modified = attributes.modified().toMillis();
                    var cached = hashes.get(path);
                    if (includeHashes && (cached == null || cached.size != size || cached.modified != modified)) {
                        cached = new CachedHash(size, modified, AutoLlmFileUtil.hash(path)); hashes.put(path, cached);
                    }
                    artifacts.add(new Artifact(name, size, includeHashes ? cached.hash : null));
                }
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        artifacts.sort(Comparator.comparing(Artifact::path));
        return artifacts;
    }
    private boolean downloadable(String name) {
        return !name.matches("(?:.*/)?\\.(?:transport|transfer|source-bundles|evidence)/.*")
                && !AutoLlmFileUtil.excluded(name) && !name.endsWith("owner.json") && !name.endsWith("readiness.json") && !name.endsWith("scenario.txt") && !name.endsWith("runner.R") && !name.endsWith(".lock") && !name.endsWith(".tmp");
    }
    public Path artifact(String id, String relative) {
        Path path = AutoLlmFileUtil.inside(directory(id), relative);
        if (!downloadable(relative) || !AutoLlmEvidenceFiles.exists(path)) throw new NoSuchElementException("Artifact unavailable");
        for (Path physical : List.of(path, AutoLlmEvidenceFiles.archive(path))) {
            try {
                var attributes = Files.readAttributes(physical, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isRegularFile()) throw new NoSuchElementException("Artifact unavailable");
                if (!physical.toRealPath().startsWith(directory(id).toRealPath())) throw new IllegalArgumentException("Artifact escapes campaign directory");
                return path;
            } catch (NoSuchFileException ignored) { /* Compaction can replace a loose file with its published archive. */ }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
        throw new NoSuchElementException("Artifact unavailable");
    }
    public ExecutionLock lock() {
        try {
            Files.createDirectories(root);
            var channel = FileChannel.open(root.resolve("execution.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                var lock = channel.tryLock();
                if (lock == null) throw new IllegalStateException("Another campaign is active");
                es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkspaceState.reconcileActivity(root);
                return new ExecutionLock(channel, lock);
            } catch (IOException | RuntimeException | Error failure) {
                try { channel.close(); }
                catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
                if (failure instanceof java.nio.channels.OverlappingFileLockException) {
                    throw new IllegalStateException("Another campaign is active", failure);
                }
                throw failure;
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public record ExecutionLock(FileChannel channel, FileLock lock) implements AutoCloseable {
        public void close() {
            // Closing the dedicated channel also releases its file lock.
            try { channel.close(); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
}
