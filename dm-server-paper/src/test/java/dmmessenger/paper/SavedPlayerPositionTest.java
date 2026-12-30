package dmmessenger.paper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class SavedPlayerPositionTest {
    @TempDir Path directory;
    @FunctionalInterface interface Writer { void write(DataOutputStream out) throws Exception; }

    private Path data(Writer tags) throws Exception {
        Path file = directory.resolve(UUID.randomUUID() + ".dat");
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            out.writeByte(10); out.writeUTF("");
            tags.write(out);
            out.writeByte(0);
        }
        return file;
    }

    private static void position(DataOutputStream out, double x) throws Exception {
        out.writeByte(8); out.writeUTF("Dimension"); out.writeUTF("minecraft:the_nether");
        out.writeByte(9); out.writeUTF("Pos"); out.writeByte(6); out.writeInt(3);
        out.writeDouble(x); out.writeDouble(64.5); out.writeDouble(-20);
        out.writeByte(9); out.writeUTF("Rotation"); out.writeByte(5); out.writeInt(2);
        out.writeFloat(90); out.writeFloat(-15);
    }

    @Test void readsPositionAndBukkitWorldIdentityWhileSkippingUnrelatedTags() throws Exception {
        UUID world = UUID.randomUUID();
        Path file = data(out -> {
            out.writeByte(10); out.writeUTF("InventoryMetadata");
            out.writeByte(12); out.writeUTF("unrelated"); out.writeInt(2); out.writeLong(1); out.writeLong(2); out.writeByte(0);
            position(out, 12.25);
            out.writeByte(4); out.writeUTF("WorldUUIDMost"); out.writeLong(world.getMostSignificantBits());
            out.writeByte(4); out.writeUTF("WorldUUIDLeast"); out.writeLong(world.getLeastSignificantBits());
        });
        var saved = SavedPlayerPosition.read(file);
        assertNotNull(saved);
        assertEquals("minecraft:the_nether", saved.dimension());
        assertEquals(world, saved.worldId());
        assertEquals(12.25, saved.x()); assertEquals(64.5, saved.y()); assertEquals(-20, saved.z());
        assertEquals(90, saved.yaw()); assertEquals(-15, saved.pitch());
    }

    @Test void unavailableTruncatedAndNonFiniteDataFailSafely() throws Exception {
        assertNull(SavedPlayerPosition.read(directory.resolve("missing.dat")));
        Path invalid = directory.resolve("invalid.dat"); Files.write(invalid, new byte[]{1, 2, 3});
        assertNull(SavedPlayerPosition.read(invalid));
        assertNull(SavedPlayerPosition.read(data(out -> position(out, Double.NaN))));
        assertNull(SavedPlayerPosition.read(data(out -> position(out, Double.POSITIVE_INFINITY))));
        assertNull(SavedPlayerPosition.read(data(out -> { out.writeByte(8); out.writeUTF("Dimension"); })));
    }

    @Test void oversizedCompressedAndExpandedDataAreRejected() throws Exception {
        Path large = directory.resolve("large.dat"); Files.write(large, new byte[4 * 1024 * 1024 + 1]);
        assertNull(SavedPlayerPosition.read(large));
        Path bomb = data(out -> out.write(new byte[8 * 1024 * 1024 + 1]));
        assertNull(SavedPlayerPosition.read(bomb));
    }

    @Test void negativeAndExcessiveArrayAndListLengthsAreRejected() throws Exception {
        for (int type : new int[]{7, 9, 11, 12}) {
            for (int count : new int[]{-1, Integer.MAX_VALUE}) {
                assertNull(SavedPlayerPosition.read(data(out -> {
                    position(out, 1);
                    out.writeByte(type); out.writeUTF("payload");
                    if (type == 9) out.writeByte(10);
                    out.writeInt(count);
                })));
            }
        }
    }

    @Test void excessiveNestingAndWrongPositionShapeAreRejected() throws Exception {
        assertNull(SavedPlayerPosition.read(data(out -> {
            position(out, 1);
            for (int i = 0; i < 80; i++) { out.writeByte(10); out.writeUTF("nested"); }
            for (int i = 0; i < 80; i++) out.writeByte(0);
        })));
        assertNull(SavedPlayerPosition.read(data(out -> {
            out.writeByte(8); out.writeUTF("Dimension"); out.writeUTF("minecraft:overworld");
            out.writeByte(9); out.writeUTF("Pos"); out.writeByte(5); out.writeInt(3);
            out.writeFloat(1); out.writeFloat(2); out.writeFloat(3);
        })));
    }
}
