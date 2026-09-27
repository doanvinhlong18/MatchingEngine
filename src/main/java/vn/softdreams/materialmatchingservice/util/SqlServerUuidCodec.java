package vn.softdreams.materialmatchingservice.util;

import java.util.UUID;

/** Converts between SQL Server uniqueidentifier text order and the application's UUID order. */
public final class SqlServerUuidCodec {
    private SqlServerUuidCodec() {}

    public static UUID toApplicationUuid(UUID databaseUuid) {
        return swapLeadingFields(databaseUuid);
    }

    public static UUID toDatabaseUuid(UUID applicationUuid) {
        return swapLeadingFields(applicationUuid);
    }

    private static UUID swapLeadingFields(UUID value) {
        if (value == null) {
            return null;
        }
        long mostSignificantBits = value.getMostSignificantBits();
        long swapped =
            ((mostSignificantBits & 0x000000FF00000000L) << 24) |
            ((mostSignificantBits & 0x0000FF0000000000L) << 8) |
            ((mostSignificantBits & 0x00FF000000000000L) >>> 8) |
            ((mostSignificantBits & 0xFF00000000000000L) >>> 24) |
            ((mostSignificantBits & 0x00000000FF000000L) >>> 8) |
            ((mostSignificantBits & 0x0000000000FF0000L) << 8) |
            ((mostSignificantBits & 0x000000000000FF00L) >>> 8) |
            ((mostSignificantBits & 0x00000000000000FFL) << 8);
        return new UUID(swapped, value.getLeastSignificantBits());
    }
}
