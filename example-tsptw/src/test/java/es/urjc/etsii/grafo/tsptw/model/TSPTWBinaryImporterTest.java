package es.urjc.etsii.grafo.tsptw.model;

import es.urjc.etsii.grafo.exception.InstanceImportException;
import es.urjc.etsii.grafo.util.IOUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class TSPTWBinaryImporterTest {
    @TempDir Path temp;

    private static final String TEXT = """
            4
            0 1.25 2.5 3.75
            1.25 0 4.5 5.25
            2.5 4.5 0 6.5
            3.75 5.25 6.5 0
            0 100
            0.375 20
            0 30
            0 40
            """;

    private static byte[] binary() {
        var data = ByteBuffer.allocate(8 + (6 + 8) * 8).order(ByteOrder.LITTLE_ENDIAN);
        data.put(new byte[]{'T', 'W', 'S', '1'}).putInt(4);
        for (double value : new double[]{1.25, 2.5, 3.75, 4.5, 5.25, 6.5,
                0, 100, 0.375, 20, 0, 30, 0, 40}) {
            data.putDouble(value);
        }
        return data.array();
    }

    private static byte[] coordinates() {
        var data = ByteBuffer.allocate(8 + 4 * 16).order(ByteOrder.LITTLE_ENDIAN);
        data.put(new byte[]{'T', 'W', 'C', '1'}).putInt(4);
        for (float value : new float[]{0, 0, 0, 100, 0.75f, 1, 0.375f, 20,
                0.75f, 0, 0, 30, 0, 1, 0, 40}) {
            data.putFloat(value);
        }
        return data.array();
    }

    private static void assertSameInstance(TSPTWInstance expected, TSPTWInstance actual) {
        assertEquals(expected.n(), actual.n());
        assertTrue(actual.isSymmetric());
        assertArrayEquals(expected.getWindowStart(), actual.getWindowStart());
        assertArrayEquals(expected.getWindowEnd(), actual.getWindowEnd());
        for (int i = 0; i < expected.n(); i++) {
            assertArrayEquals(expected.getDistance()[i], actual.getDistance()[i]);
            for (int j = 0; j < expected.n(); j++) {
                assertEquals(expected.isTimeWindowInfeasible(i, j), actual.isTimeWindowInfeasible(i, j));
            }
        }
    }

    @Test
    void loadsTextAndBinaryFilesAndMembersOfTheSameZip() throws Exception {
        var importer = new TSPTWInstanceImporter();
        Path text = Files.writeString(temp.resolve("instance.txt"), TEXT);
        Path bin = Files.write(temp.resolve("instance.bin"), binary());
        var expected = importer.importInstance(text.toString());
        assertSameInstance(expected, importer.importInstance(bin.toString()));

        Path zip = temp.resolve("instances.zip");
        try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
            output.putNextEntry(new ZipEntry("nested/instance.txt"));
            output.write(TEXT.getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new ZipEntry("nested/instance.bin"));
            output.write(binary());
            output.closeEntry();
        }
        try (var paths = IOUtil.expandIfContainer(zip)) {
            var entries = paths.toList();
            assertEquals(2, entries.size());
            for (String path : entries) {
                assertSameInstance(expected, importer.importInstance(path));
            }
        }
        // The legacy reader continues to accept extensionless files and a UTF-8 BOM.
        assertSameInstance(expected, importer.importInstance(
                Files.writeString(temp.resolve("legacy"), "\uFEFF" + TEXT).toString()));
    }

    @Test
    void rejectsInvalidHeadersCountsAndPayloadLengths() throws Exception {
        byte[] badVersion = binary();
        badVersion[3] = '2';
        byte[] zeroNodes = binary();
        ByteBuffer.wrap(zeroNodes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 0);
        byte[] excessiveNodes = binary();
        ByteBuffer.wrap(excessiveNodes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, Integer.MAX_VALUE);
        for (byte[] payload : new byte[][]{new byte[0], badVersion, zeroNodes, excessiveNodes,
                Arrays.copyOf(binary(), binary().length - 1), Arrays.copyOf(binary(), binary().length + 8)}) {
            assertRejected(payload);
        }
    }

    @Test
    void rejectsInvalidDistancesAndWindows() throws Exception {
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            byte[] payload = binary();
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putDouble(8, invalid);
            assertRejected(payload);
        }
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, 101}) {
            byte[] payload = binary();
            ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putDouble(8 + 6 * 8, invalid);
            assertRejected(payload);
        }
    }

    @Test
    void reconstructsEuclideanMatrixFromCoordinatesInFilesAndZips() throws Exception {
        String text = """
                4
                0 1.25 0.75 1
                1.25 0 1 0.75
                0.75 1 0 1.25
                1 0.75 1.25 0
                0 100
                0.375 20
                0 30
                0 40
                """;
        var importer = new TSPTWInstanceImporter();
        var expected = importer.importInstance(Files.writeString(temp.resolve("coordinates.txt"), text).toString());
        Path path = Files.write(temp.resolve("coordinates.bin"), coordinates());
        assertSameInstance(expected, importer.importInstance(path.toString()));
        Path zip = temp.resolve("coordinates.zip");
        try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
            output.putNextEntry(new ZipEntry("nested/coordinates.bin"));
            output.write(coordinates());
            output.closeEntry();
        }
        assertSameInstance(expected, importer.importInstance(zip + "!nested/coordinates.bin"));
    }

    @Test
    void computesDistancesInDoublePrecisionAfterPromotingCoordinates() throws Exception {
        var payload = ByteBuffer.allocate(8 + 2 * 16).order(ByteOrder.LITTLE_ENDIAN);
        payload.put(new byte[]{'T', 'W', 'C', '1'}).putInt(2);
        for (float value : new float[]{0.1f, 0.2f, 0, 10, 0.3f, 0.7f, 0, 10}) {
            payload.putFloat(value);
        }
        Path path = Files.write(temp.resolve("precision.bin"), payload.array());
        var instance = new TSPTWInstanceImporter().importInstance(path.toString());
        // Golden IEEE-754 value from the original NumPy float64 distance calculation.
        assertEquals(0x3fe13b86e4c79627L, Double.doubleToRawLongBits(instance.dist(0, 1)));
        assertEquals(instance.dist(0, 1), instance.dist(1, 0));
    }

    @Test
    void rejectsInvalidCoordinatePayloads() throws Exception {
        byte[] badVersion = coordinates();
        badVersion[3] = '2';
        byte[] hugeCount = coordinates();
        ByteBuffer.wrap(hugeCount).order(ByteOrder.LITTLE_ENDIAN).putInt(4, Integer.MAX_VALUE);
        for (byte[] payload : new byte[][]{badVersion, hugeCount,
                Arrays.copyOf(coordinates(), coordinates().length - 1),
                Arrays.copyOf(coordinates(), coordinates().length + 4)}) {
            assertRejected(payload);
        }
        for (int offset : new int[]{8, 12, 16, 20}) {
            for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY}) {
                byte[] payload = coordinates();
                ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putFloat(offset, invalid);
                assertRejected(payload);
            }
        }
        byte[] reversedWindow = coordinates();
        ByteBuffer.wrap(reversedWindow).order(ByteOrder.LITTLE_ENDIAN).putFloat(16, 101);
        assertRejected(reversedWindow);
    }

    private void assertRejected(byte[] payload) throws Exception {
        Path path = Files.write(temp.resolve("invalid.bin"), payload);
        assertThrows(InstanceImportException.class, () -> new TSPTWInstanceImporter().importInstance(path.toString()));
    }
}
