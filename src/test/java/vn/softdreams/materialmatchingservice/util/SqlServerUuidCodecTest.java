package vn.softdreams.materialmatchingservice.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SqlServerUuidCodecTest {
    @Test
    void convertsSqlServerByteOrderToApplicationUuidAndBack() {
        UUID databaseUuid = UUID.fromString("45adcdbe-f875-ac45-96f1-be2877445642");
        UUID applicationUuid = UUID.fromString("becdad45-75f8-45ac-96f1-be2877445642");

        assertThat(SqlServerUuidCodec.toApplicationUuid(databaseUuid)).isEqualTo(applicationUuid);
        assertThat(SqlServerUuidCodec.toDatabaseUuid(applicationUuid)).isEqualTo(databaseUuid);
    }
}
