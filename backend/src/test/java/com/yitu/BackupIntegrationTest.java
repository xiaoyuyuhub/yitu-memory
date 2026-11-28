package com.yitu;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "yitu.auth.initial-username=backup-user", "yitu.auth.initial-password=backup-test-only",
        "spring.ai.model.chat=none", "server.servlet.context-path=/vault", "server.servlet.session.cookie.path=/vault"
})
class BackupIntegrationTest {
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.10-alpine");
    private static final JsonMapper JSON = new JsonMapper();

    @TempDir
    static Path store;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("yitu.assets.dir", () -> store.resolve("media").toString());
        registry.add("yitu.backup.dir", () -> store.resolve("backups").toString());
        registry.add("yitu.backup.max-zip-mb", () -> "1");
        registry.add("yitu.backup.max-expanded-mb", () -> "10");
    }

    @LocalServerPort
    int port;

    @Autowired
    javax.sql.DataSource source;

    @Autowired
    com.yitu.common.web.RestoreGate maintenance;

    @Test
    void maintenanceRejectsRestoreWhileWorkerHoldsPermission() throws Exception {
        var browser = login();
        var held = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            threads.submit(() -> maintenance.work(() -> {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }));
            try {
                assertThat(held.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var denied = validate(browser, bytes("{}"), "application/json");
                assertThat(denied.statusCode()).isEqualTo(503);
                assertThat(denied.headers().firstValue("Retry-After")).contains("2");
            } finally {
                release.countDown();
            }
        }
        assertThat(get(browser, "auth/me").statusCode()).isEqualTo(200);
    }

    @Test
    void portableArchiveRejectsTamperingAndRollsBackPublishedFilesBeforeSessionReset() throws Exception {
        var browser = login();
        var other = login();
        JsonNode note = note(browser, "要保存的知识");
        String id = note.path("id").asText();
        JsonNode draft = data(send(browser, "POST", "notes/" + id + "/manual-draft", null, null), 200);
        String path = "drafts/" + draft.path("id").asText();
        JsonNode complete = data(send(browser, "PUT", path, bytes("""
                {"version":"%s","content":{"title":"带 SVG 的卡片","category":"实验","memoryType":"CONCEPT",
                 "question":"怎么验证？","answer":"恢复后读取素材","mnemonic":"归档校验"}}
                """.formatted(draft.path("version").asText())), "application/json"), 200);
        JsonNode card = data(send(browser, "POST", path + "/confirm",
                bytes("{\"version\":\"" + complete.path("version").asText() + "\"}"), "application/json"), 200);
        String cardId = card.path("id").asText();
        JsonNode drawn = data(send(browser, "PUT", "cards/" + cardId + "/svg", bytes("""
                {"version":"%s","svg":"<svg xmlns=\\"http://www.w3.org/2000/svg\\" viewBox=\\"0 0 20 20\\"><circle cx=\\"10\\" cy=\\"10\\" r=\\"5\\"/></svg>"}
                """.formatted(card.path("version").asText())), "application/json"), 200);
        String assetPath = "assets/" + drawn.asText() + "/content";
        byte[] asset = get(browser, assetPath).body();
        data(get(browser, "palace/scene"), 200);
        var download = get(browser, "backup/export");
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow())
                .matches("attachment; filename=\"YITU_BACKUP_[0-9]{8}_[0-9]{6}[.]zip\"");
        byte[] archive = download.body();
        Map<String, byte[]> entries = unzip(archive);
        assertThat(entries.keySet()).contains("manifest.json", "database/data.json");
        JsonNode contents = JSON.readTree(entries.get("database/data.json"));
        assertThat(contents.path("knowledge_card").size()).isEqualTo(1);
        assertThat(contents.path("card_schedule").size()).isEqualTo(1);
        assertThat(contents.path("palace_object").size()).isEqualTo(8);
        assertThat(contents.toString()).doesNotContain("owner_id", "storage_key", "password_hash", "app_user");

        String file = entries.keySet().stream().filter(name -> name.startsWith("assets/")).findFirst().orElseThrow();
        byte[] original = entries.get(file);
        entries.remove(file);
        assertThat(validate(browser, zip(entries), "application/zip").statusCode()).isEqualTo(400);
        byte[] modified = original.clone();
        modified[modified.length / 2] ^= 1;
        entries.put(file, modified);
        assertThat(validate(browser, zip(entries), "application/zip").statusCode()).isEqualTo(400);
        entries.put(file, original);
        var corruptedRows = (tools.jackson.databind.node.ObjectNode) contents.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) corruptedRows.path("knowledge_card").get(0))
                .put("source_note_id", UUID.randomUUID().toString());
        byte[] edited = JSON.writeValueAsBytes(corruptedRows);
        var manifest = (tools.jackson.databind.node.ObjectNode) JSON.readTree(entries.get("manifest.json"));
        byte[] oldManifest = entries.get("manifest.json");
        var checksum = (tools.jackson.databind.node.ObjectNode) manifest.path("files").path("database/data.json");
        checksum.put("bytes", edited.length).put("sha256", java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(edited)));
        entries.put("database/data.json", edited);
        entries.put("manifest.json", JSON.writeValueAsBytes(manifest));
        assertThat(dataError(validate(browser, zip(entries), "application/zip"), 400)).contains("数据库规则");
        entries.put("database/data.json", JSON.writeValueAsBytes(contents));
        entries.put("manifest.json", oldManifest);
        entries.put("../outside", new byte[]{1});
        assertThat(validate(browser, zip(entries), "application/zip").statusCode()).isEqualTo(400);
        assertThat(validate(browser, new byte[1024 * 1024 + 1], "application/zip").statusCode()).isEqualTo(400);

        JsonNode preview = data(validate(browser, archive, "application/zip"), 200);
        assertThat(preview.path("resourceCount").asInt()).isEqualTo(1);
        assertThat(preview.path("records").path("knowledge_card").asInt()).isEqualTo(1);
        JsonNode temporary = note(browser, "用来检查不中断的数据");
        String tempPath = "notes/" + temporary.path("id").asText();
        String apply = "backup/import/" + preview.path("id").asText() + "/apply";

        // 在预检之后制造可重复的数据库失败，触发已发布文件的事务回滚钩子。
        JdbcClient db = JdbcClient.create(source);
        db.sql("ALTER TABLE knowledge_card ADD CONSTRAINT s5_injected_failure CHECK (false) NOT VALID").update();
        try {
            assertThat(send(browser, "POST", apply, null, null).statusCode()).isEqualTo(500);
            assertThat(get(browser, tempPath).statusCode()).isEqualTo(200);
            assertThat(get(browser, assetPath).body()).isEqualTo(asset);
            try (var paths = Files.list(store.resolve("media/assets"))) {
                assertThat(paths.count()).isEqualTo(1);
            }
        } finally {
            db.sql("ALTER TABLE knowledge_card DROP CONSTRAINT s5_injected_failure").update();
        }
        JsonNode result = data(send(browser, "POST", apply, null, null), 200);
        assertThat(get(browser, "auth/me").statusCode()).isEqualTo(401);
        assertThat(get(other, "auth/me").statusCode()).isEqualTo(401);
        var recovered = login();
        assertThat(get(recovered, tempPath).statusCode()).isEqualTo(404);
        assertThat(get(recovered, assetPath).body()).isEqualTo(asset);
        assertThat(send(recovered, "POST", apply, null, null).statusCode()).isEqualTo(409);
        String recoveryId = result.path("recoveryBackupId").asText();
        assertThat(data(get(recovered, "backup/recovery"), 200).toString()).contains(recoveryId);
        JsonNode previous = JSON.readTree(unzip(get(recovered, "backup/recovery/" + recoveryId).body()).get("database/data.json"));
        assertThat(previous.path("note").toString()).contains("用来检查不中断的数据");

        // 原实例删除后再将新备份恢复，卡片不能退回普通归档状态。
        String cardPath = "cards/" + cardId;
        var restored = data(get(recovered, cardPath), 200);
        assertThat(send(recovered, "DELETE", cardPath + "?version=" + restored.path("version").asText(),
                null, null).statusCode()).isEqualTo(204);
        byte[] withDeletion = get(recovered, "backup/export").body();
        var deletion = data(validate(recovered, withDeletion, "application/zip"), 200);
        data(send(recovered, "POST", "backup/import/" + deletion.path("id").asText() + "/apply", null, null), 200);
        var afterDeletion = login();
        assertThat(get(afterDeletion, cardPath).statusCode()).isEqualTo(404);
        assertThat(data(get(afterDeletion, "cards?archived=true"), 200).path("items").size()).isZero();

        // 模拟升级前的真实形态：V6 清单和没有 deleted_at 属性的成品正文。
        var legacyRows = (tools.jackson.databind.node.ObjectNode) contents.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) legacyRows.path("knowledge_card").get(0)).remove("deleted_at");
        byte[] legacyData = JSON.writeValueAsBytes(legacyRows);
        var legacyEntries = unzip(archive);
        var legacyManifest = (tools.jackson.databind.node.ObjectNode) JSON.readTree(legacyEntries.get("manifest.json"));
        legacyManifest.put("schemaVersion", 6);
        var legacyChecksum = (tools.jackson.databind.node.ObjectNode) legacyManifest.path("files").path("database/data.json");
        legacyChecksum.put("bytes", legacyData.length).put("sha256", java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(legacyData)));
        legacyEntries.put("database/data.json", legacyData);
        legacyEntries.put("manifest.json", JSON.writeValueAsBytes(legacyManifest));
        var legacy = data(validate(afterDeletion, zip(legacyEntries), "application/zip"), 200);
        data(send(afterDeletion, "POST", "backup/import/" + legacy.path("id").asText() + "/apply", null, null), 200);
        assertThat(get(login(), cardPath).statusCode()).isEqualTo(200);
    }

    @Test
    void v6MigrationTranslatesRatingsAndLayoutOnlyPreservesKnowledge() throws Exception {
        var browser = login();
        byte[] original = bytes("""
                {"version":3,"settings":{"max":8,"newMax":3,"retention":0.9},
                 "notes":[{"id":"n-1","title":"旧原文","content":"保留我","created":"2024-01-01",
                   "aiDraft":{"type":"habit","question":"为什么？","answer":"为了记住"}}],
                 "knowledge":[{"id":"old-card","title":"V6 卡","type":"sequence","original":"内容",
                   "image":"data:image/svg+xml;charset=utf-8,%3Csvg%20xmlns%3D%22http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%22%20viewBox%3D%220%200%2020%2020%22%3E%3Ccircle%20cx%3D%2210%22%20cy%3D%2210%22%20r%3D%225%22%2F%3E%3C%2Fsvg%3E",
                   "question":"顺序？","answer":"一二","created":"2024-01-01","due":"2024-02-01"}],
                 "reviews":[{"id":"old-review","knowledgeId":"old-card","at":"2024-01-20T04:05:06Z","grade":0,"interval":1},
                            {"id":"old-hard","knowledgeId":"old-card","at":"2024-01-21T04:05:06Z","grade":1,"interval":2},
                            {"id":"old-good","knowledgeId":"old-card","at":"2024-01-22T04:05:06Z","grade":2,"interval":2},
                            {"id":"old-easy","knowledgeId":"old-card","at":"2024-01-23T04:05:06Z","grade":3,"interval":3}],
                 "history":[{"knowledgeId":"old-card","at":"2024-01-20T04:05:06Z","kind":"action","note":"过去的实践"}],
                 "palace":{"objects":[{"id":"old-label","type":"label","name":"旧牌","rot":1.5707963267948966}]}}
                """);
        JsonNode result = data(validate(browser, original, "application/json"), 200);
        assertThat(result.path("scope").asText()).isEqualTo("FULL");
        assertThat(result.path("warnings").toString()).contains("LEGACY", "0 米");
        data(send(browser, "POST", "backup/import/" + result.path("id").asText() + "/apply", null, null), 200);
        var migrated = login();
        JdbcClient db = JdbcClient.create(source);
        assertThat(db.sql("SELECT rating FROM review_log WHERE source='LEGACY' ORDER BY reviewed_at")
                .query(Integer.class).list()).containsExactly(1, 2, 3, 4);
        assertThat(db.sql("SELECT count(*) FROM review_log WHERE source='LEGACY' AND state_after IS NULL")
                .query(Integer.class).single()).isEqualTo(4);
        assertThat(db.sql("SELECT count(*) FROM card_schedule WHERE state='NEW' AND stability IS NULL AND review_count=0")
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(db.sql("SELECT (due_at AT TIME ZONE 'UTC')::text FROM card_schedule").query(String.class).single()).contains("2024-01-31 16:00:00");
        JsonNode scene = data(get(migrated, "palace/scene"), 200);
        assertThat(scene.path("objects").path(0).path("rotationYDegrees").asDouble()).isEqualTo(90);
        String known = data(get(migrated, "cards"), 200).path("items").path(0).path("id").asText();
        assertThat(data(get(migrated, "cards/" + known + "/reviews"), 200).path(0).path("source").asText()).isEqualTo("LEGACY");

        assertThat(db.sql("SELECT visual_source FROM knowledge_card").query(String.class).single()).isEqualTo("LEGACY_SVG");

        var layout = data(validate(migrated, bytes("""
                {"type":"yitu_palace_layout_v2","objects":[{"type":"glb","name":"旧模型","assetId":"old-mesh","y":1.4},
                {"type":"glb","name":"遗失模型","assetId":"missing"}],
                "meshes":{"old-mesh":{"vertices":[[0,0,0],[1,0,0],[0,1,0]],"color":"#993322"}}}
                """), "application/json"), 200);
        assertThat(layout.path("scope").asText()).isEqualTo("PALACE");
        assertThat(layout.path("warnings").toString()).contains("遗失模型", "旧三角网格");
        data(send(migrated, "POST", "backup/import/" + layout.path("id").asText() + "/apply", null, null), 200);
        var palaceOnly = login();
        assertThat(get(palaceOnly, "cards/" + known).statusCode()).isEqualTo(200);
        var model = data(get(palaceOnly, "palace/scene"), 200).path("objects").path(0);
        assertThat(model.path("name").asText()).isEqualTo("旧模型");
        assertThat(model.path("position").path("y").asDouble()).isEqualTo(1.4);
        assertThat(new String(get(palaceOnly, "assets/" + model.path("assetId").asText() + "/content").body(), 0, 4,
                StandardCharsets.US_ASCII)).isEqualTo("glTF");
        // 恢复为本用例开始前的数据，独立于两个用例的 JUnit 执行顺序。
        var savedIds = data(get(palaceOnly, "backup/recovery"), 200);
        byte[] beforeLegacy = get(palaceOnly, "backup/recovery/" + savedIds.path(1).asText()).body();
        var undo = data(validate(palaceOnly, beforeLegacy, "application/zip"), 200);
        data(send(palaceOnly, "POST", "backup/import/" + undo.path("id").asText() + "/apply", null, null), 200);
    }

    private JsonNode note(HttpClient browser, String title) throws Exception {
        return data(send(browser, "POST", "notes", bytes("""
                {"title":"%s","original":"用户测试原文","category":"实验","requestedType":"AUTO","allowAi":false}
                """.formatted(title)), "application/json"), 201);
    }

    private HttpClient login() throws Exception {
        var browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        assertThat(send(browser, "POST", "auth/login", bytes("username=backup-user&password=backup-test-only"),
                "application/x-www-form-urlencoded").statusCode()).isEqualTo(204);
        return browser;
    }

    private HttpResponse<byte[]> validate(HttpClient browser, byte[] payload, String type) throws Exception {
        return send(browser, "POST", "backup/import/validate", payload, type);
    }

    private HttpResponse<byte[]> get(HttpClient browser, String path) throws Exception {
        return send(browser, "GET", path, null, null);
    }

    private HttpResponse<byte[]> send(HttpClient browser, String method, String path, byte[] body, String contentType)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/vault/api/v1/" + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (contentType != null) request.header("Content-Type", contentType);
        if (!"GET".equals(method)) {
            var csrf = data(get(browser, "auth/csrf"), 200);
            request.header(csrf.path("headerName").asText(), csrf.path("token").asText());
            request.header("Idempotency-Key", UUID.randomUUID().toString());
        }
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private String dataError(HttpResponse<byte[]> reply, int code) {
        assertThat(reply.statusCode()).isEqualTo(code);
        return new String(reply.body(), StandardCharsets.UTF_8);
    }

    private JsonNode data(HttpResponse<byte[]> reply, int code) {
        assertThat(reply.statusCode()).as(new String(reply.body(), StandardCharsets.UTF_8)).isEqualTo(code);
        return JSON.readTree(reply.body()).path("data");
    }

    private static Map<String, byte[]> unzip(byte[] archive) throws Exception {
        try (var entries = new ZipInputStream(new ByteArrayInputStream(archive))) {
            var files = new LinkedHashMap<String, byte[]>();
            for (ZipEntry entry; (entry = entries.getNextEntry()) != null;) files.put(entry.getName(), entries.readAllBytes());
            return files;
        }
    }

    private static byte[] zip(Map<String, byte[]> files) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                output.putNextEntry(new ZipEntry(entry.getKey()));
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
}
