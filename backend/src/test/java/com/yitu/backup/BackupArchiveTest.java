package com.yitu.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class BackupArchiveTest {
    @TempDir
    Path temp;

    @Test
    void configurableCountsAndBoundsUseUncompressedUtf8() throws Exception {
        var json = JsonMapper.builder().findAndAddModules().build();
        var rows = json.createObjectNode();
        for (BackupData.Table table : BackupData.Table.values()) rows.putArray(table.relation);
        rows.withArray(BackupData.Table.NOTE.relation).addObject().put("original", "忆".repeat(375_000));
        var narrow = new BackupArchive(json, Clock.systemUTC(), null, 2, 5, 1);
        var normal = new BackupArchive(json, Clock.systemUTC(), null, 2, 5, 2);
        Path archive = temp.resolve("snapshot.zip");
        assertThatThrownBy(() -> narrow.write(archive, rows, Map.of()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("超过 1 MiB");
        normal.write(archive, rows, Map.of());
        assertThat(Files.size(archive)).isLessThan(10 * 1024L);
        assertThatThrownBy(() -> narrow.read(archive, Files.createDirectory(temp.resolve("narrow"))))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("大小限制");
        var verified = normal.read(archive, Files.createDirectory(temp.resolve("normal")));
        assertThat(verified.rows()).isEqualTo(rows);
        assertThat(verified.manifest().files().get("database/data.json").bytes()).isGreaterThan(1024L * 1024);
    }
}
