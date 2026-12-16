package es.urjc.etsii.grafo.tsptw.model;

import es.urjc.etsii.grafo.io.InstanceImporter;
import es.urjc.etsii.grafo.exception.InstanceImportException;
import es.urjc.etsii.grafo.util.IOUtil;
import org.apache.commons.io.FilenameUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Scanner;

public class TSPTWInstanceImporter extends InstanceImporter<TSPTWInstance> {

    @Override
    public TSPTWInstance importInstance(String instancePath) {
        if (!instancePath.toLowerCase(Locale.ROOT).endsWith(".bin")) {
            return super.importInstance(instancePath);
        }
        try (var input = IOUtil.getInputStream(instancePath)) {
            return importBinary(input.readAllBytes(), FilenameUtils.getName(instancePath));
        } catch (Exception e) {
            throw new InstanceImportException("Error while loading file: " + instancePath, e);
        }
    }

    /** TWS1 stores a symmetric matrix; TWC1 stores Euclidean coordinates. */
    private TSPTWInstance importBinary(byte[] bytes, String name) throws IOException {
        var data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (data.remaining() < 8) {
            throw new IOException("missing binary TSPTW header");
        }
        // ASCII signatures, interpreted as little-endian integers.
        int format = data.getInt();
        if (format != 0x31535754 && format != 0x31435754) {
            throw new IOException("invalid binary TSPTW header (expected TWS1 or TWC1)");
        }
        int n = data.getInt();
        if (n <= 0) {
            throw new IOException("invalid binary node count");
        }
        if (format == 0x31435754) {
            return importCoordinates(data, n, name);
        }
        long values = (long) n * (n - 1) / 2 + 2L * n;
        // Validate before allocating the matrix; avoid overflow when checking size.
        if (data.remaining() % Double.BYTES != 0 || data.remaining() / Double.BYTES != values) {
            throw new IOException("invalid binary payload length");
        }
        var distance = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double value = data.getDouble();
                if (!Double.isFinite(value) || value < 0) {
                    throw new IOException("invalid binary distance");
                }
                distance[i][j] = value;
                distance[j][i] = value;
            }
        }
        var start = new double[n];
        var end = new double[n];
        for (int i = 0; i < n; i++) {
            start[i] = data.getDouble();
            end[i] = data.getDouble();
            if (!Double.isFinite(start[i]) || !Double.isFinite(end[i]) || start[i] > end[i]) {
                throw new IOException("invalid binary time window");
            }
        }
        return new TSPTWInstance(name, n, distance, start, end);
    }

    /** TWC1: n records of float32 (x, y, release, deadline), zero service times. */
    private TSPTWInstance importCoordinates(ByteBuffer data, int n, String name) throws IOException {
        if (data.remaining() != 4L * Float.BYTES * n) {
            throw new IOException("invalid coordinate payload length");
        }
        var x = new double[n];
        var y = new double[n];
        var start = new double[n];
        var end = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = data.getFloat();
            y[i] = data.getFloat();
            start[i] = data.getFloat();
            end[i] = data.getFloat();
            if (!Double.isFinite(x[i]) || !Double.isFinite(y[i])
                    || !Double.isFinite(start[i]) || !Double.isFinite(end[i]) || start[i] > end[i]) {
                throw new IOException("invalid coordinate or time window");
            }
        }
        var distance = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                // Promote coordinates before subtraction; preserve the original binary64 calculation.
                double dx = x[i] - x[j];
                double dy = y[i] - y[j];
                double value = Math.sqrt(dx * dx + dy * dy);
                distance[i][j] = value;
                distance[j][i] = value;
            }
        }
        return new TSPTWInstance(name, n, distance, start, end);
    }

    /**
     * Load instance from file. This method is called by the framework when a new instance is being loaded.
     * Note that instance load time is never considered in the total execution time.
     * @param reader Input buffer, managed by the framework.
     * @param suggestedName Suggested filename for the instance, can be ignored.
     *                      By default, the suggested filename is built by removing the path and extension info.
     *                      For example, for the path "instances/TSP/TSP-1.txt", the suggestedName would be "TSP-1"
     * @return immutable instance
     * @throws IOException If an error is encountered while the instance is being parsed
     */
    @Override
    public TSPTWInstance importInstance(BufferedReader reader, String suggestedName) throws IOException {
        try (Scanner sc = new Scanner(reader)) {
            sc.useLocale(Locale.US);

            // Customer 0 is the depot.
            if (!sc.hasNextInt()) {
                throw new IOException("invalid number of customers (missing/invalid n)");
            }
            int n = sc.nextInt();
            if (n <= 0) {
                throw new IOException("invalid number of customers (n <= 0)");
            }

            // Distance matrix n x n
            double[][] distance = new double[n][n];
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (!sc.hasNextDouble()) {
                        throw new IOException("invalid distance matrix");
                    }
                    distance[i][j] = sc.nextDouble();
                }
            }

            // Time windows: for each i in [0, n) read rtime and ddate
            double[] windowStart = new double[n];
            double[] windowEnd = new double[n];
            for (int i = 0; i < n; i++) {
                if (!sc.hasNextDouble()) {
                    throw new IOException("invalid time windows (missing release time)");
                }
                double rtime = sc.nextDouble();
                if (!sc.hasNextDouble()) {
                    throw new IOException("invalid time windows (missing due date)");
                }
                double ddate = sc.nextDouble();
                windowStart[i] = rtime;
                windowEnd[i] = ddate;
            }

            // Build immutable instance (adapt constructor to your model if needed)
            return new TSPTWInstance(
                    suggestedName,
                    n,
                    distance,
                    windowStart,
                    windowEnd
            );
        }
    }

}
