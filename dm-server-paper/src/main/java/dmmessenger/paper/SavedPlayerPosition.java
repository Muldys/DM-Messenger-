package dmmessenger.paper;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/** Reads the saved player position without depending on version-specific server internals. */
record SavedPlayerPosition(String dimension, UUID worldId, double x, double y, double z, float yaw, float pitch) {
    private static final int MAX_COMPRESSED_BYTES = 4 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 8 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;

    static SavedPlayerPosition read(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_COMPRESSED_BYTES) return null;
            byte[] expanded;
            try (var gzip = new GZIPInputStream(Files.newInputStream(file))) {
                expanded = gzip.readNBytes(MAX_EXPANDED_BYTES + 1);
            }
            if (expanded.length > MAX_EXPANDED_BYTES) return null;
            try (var input = new DataInputStream(new ByteArrayInputStream(expanded))) {
                return parse(input);
            }
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static SavedPlayerPosition parse(DataInputStream input) throws IOException {
        if (input.readUnsignedByte() != 10) return null;
        input.readUTF();
        String dimension = null;
        double[] pos = null;
        float yaw = 0, pitch = 0;
        Long most = null, least = null;
        for (int type; (type = input.readUnsignedByte()) != 0;) {
            String name = input.readUTF();
            if (name.equals("Dimension") && type == 8) dimension = input.readUTF();
            else if (name.equals("WorldUUIDMost") && type == 4) most = input.readLong();
            else if (name.equals("WorldUUIDLeast") && type == 4) least = input.readLong();
            else if (name.equals("Pos") && type == 9) {
                if (input.readUnsignedByte() != 6 || input.readInt() != 3) return null;
                pos = new double[]{input.readDouble(), input.readDouble(), input.readDouble()};
            } else if (name.equals("Rotation") && type == 9) {
                if (input.readUnsignedByte() != 5 || input.readInt() != 2) return null;
                yaw = input.readFloat(); pitch = input.readFloat();
            } else skip(input, type, 1);
        }
        if (pos == null || dimension == null || (most == null) != (least == null)
                || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                || !Double.isFinite(pos[0]) || !Double.isFinite(pos[1]) || !Double.isFinite(pos[2])
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) return null;
        return new SavedPlayerPosition(dimension, most != null && least != null ? new UUID(most, least) : null,
                pos[0], pos[1], pos[2], yaw, pitch);
    }

    private static void skip(DataInputStream input, int type, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT nesting limit");
        switch (type) {
            case 1 -> input.readByte();
            case 2 -> input.readShort();
            case 3, 5 -> input.readInt();
            case 4, 6 -> input.readLong();
            case 7, 11, 12 -> {
                int count = input.readInt();
                long bytes = (long) count * (type == 7 ? 1 : type == 11 ? 4 : 8);
                if (count < 0 || bytes > input.available()) throw new IOException("Invalid NBT array length");
                input.skipNBytes(bytes);
            }
            case 8 -> input.readUTF();
            case 9 -> {
                int element = input.readUnsignedByte(), count = input.readInt();
                if (count < 0 || count > input.available() || (count > 0 && (element < 1 || element > 12)))
                    throw new IOException("Invalid NBT list length or type");
                for (int i = 0; i < count; i++) skip(input, element, depth + 1);
            }
            case 10 -> {
                for (int child; (child = input.readUnsignedByte()) != 0;) {
                    input.readUTF();
                    skip(input, child, depth + 1);
                }
            }
            default -> throw new IOException("Invalid NBT type");
        }
    }
}
