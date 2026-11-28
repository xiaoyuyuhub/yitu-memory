package com.yitu;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.imageio.ImageIO;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 使用真实 PostgreSQL 和随机端口的应用验证登录链。
 * 明文凭据只用于本测试的短生命周期数据库，生产初始化仍要求外部参数。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "yitu.auth.initial-username=s0-user",
        "yitu.auth.initial-password=test-only-placeholder",
        "spring.ai.model.chat=none"
})
class AccountIntegrationTest {
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.10-alpine");

    @TempDir
    static Path assetStore;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("yitu.assets.dir", () -> assetStore.toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private javax.sql.DataSource dataSource;

    @Autowired
    private TransactionTemplate transactions;

    @Test
    void flywayCreatesAccountAndTransactionRollbackPreservesData() {
        // JDBC 只用于独立断言真实数据库，正式账号查询仍由 MyBatis 负责。
        JdbcClient db = JdbcClient.create(dataSource);
        assertThat(db.sql("SELECT password_hash FROM app_user").query(String.class).single()).startsWith("$argon2id$");
        assertThat(db.sql("SELECT success FROM flyway_schema_history WHERE version='1'")
                .query(Boolean.class).single()).isTrue();

        transactions.executeWithoutResult(transaction -> {
            assertThat(db.sql("UPDATE app_user SET username = 'rollback'").update()).isEqualTo(1);
            transaction.setRollbackOnly();
        });
        assertThat(db.sql("SELECT username FROM app_user").query(String.class).single()).isEqualTo("s0-user");
    }

    @Test
    void sessionAuthenticationRequiresCsrfAndClearsOnLogout() throws Exception {
        var cookies = new CookieManager();
        var browser = HttpClient.newBuilder().cookieHandler(cookies).build();
        String body = "username=s0-user&password=test-only-placeholder";
        assertThat(send(browser, "me", null, null, null).statusCode()).isEqualTo(401);
        assertThat(send(browser, "login", body, null, null).statusCode()).isEqualTo(403);

        var csrf = csrf(browser);
        assertThat(send(browser, "login", "username=s0-user&password=wrong-password",
                csrf.header(), csrf.token()).statusCode()).isEqualTo(401);
        assertThat(send(browser, "login", body, csrf.header(), csrf.token()).statusCode()).isEqualTo(204);
        assertThat(cookies.getCookieStore().getCookies()).anySatisfy(cookie -> {
            assertThat(cookie.getName()).isEqualTo("YITU_SESSION");
            assertThat(cookie.getPath()).isEqualTo("/yitu");
            assertThat(cookie.isHttpOnly()).isTrue();
        });
        assertThat(send(browser, "me", null, null, null).body()).contains("s0-user");
        assertThat(send(browser, "no-such-api", null, null, null).statusCode()).isEqualTo(404);

        csrf = csrf(browser);
        assertThat(send(browser, "logout", "", csrf.header(), csrf.token()).statusCode()).isEqualTo(204);
        assertThat(send(browser, "me", null, null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void persistsNotesAndDraftThenConfirmsExactlyOneCardWithImageAndSchedule() throws Exception {
        HttpClient browser = loggedIn();
        Csrf token = csrf(browser);
        UUID key = UUID.randomUUID();
        String noteJson = """
                {"title":"房间线索","original":"进入门口回忆线索","category":"生活","requestedType":"AUTO","allowAi":false}
                """;
        var first = business(browser, token, "POST", "notes", noteJson, key);
        JsonNode note = data(first, 201);
        String noteId = note.path("id").asText();
        assertThat(data(business(browser, token, "POST", "notes", noteJson, key), 201).path("id").asText())
                .isEqualTo(noteId);
        assertThat(business(browser, token, "POST", "notes", noteJson.replace("生活", "其他"), key).statusCode())
                .isEqualTo(409);

        JsonNode draft = data(business(browser, token, "POST", "notes/" + noteId + "/manual-draft", null, null), 200);
        String draftPath = "drafts/" + draft.path("id").asText();
        String emptyVersion = draft.path("version").asText();
        assertThat(business(browser, token, "POST", draftPath + "/confirm", version(emptyVersion), UUID.randomUUID())
                .statusCode()).isEqualTo(400);
        String image = uploadPng(browser, token);
        String content = """
                {"title":"房间线索","category":"生活","memoryType":"SCENARIO","question":"哪里开始回忆？",
                "answer":"门口","mnemonic":"拧门把手","practiceScene":"进门前站一下","visualAssetId":"%s"}
                """.formatted(image);
        var saved = data(business(browser, token, "PUT", draftPath,
                "{\"version\":\"%s\",\"content\":%s}".formatted(emptyVersion, content), null), 200);
        String currentVersion = saved.path("version").asText();
        assertThat(saved.path("visualAssetId").asText()).isEqualTo(image);
        assertThat(business(browser, token, "POST", draftPath + "/confirm", version(emptyVersion), UUID.randomUUID())
                .statusCode()).isEqualTo(409);

        UUID confirm = UUID.randomUUID();
        JsonNode card = data(business(browser, token, "POST", draftPath + "/confirm", version(currentVersion), confirm), 200);
        String id = card.path("id").asText();
        assertThat(card.path("allowAi").asBoolean()).isFalse();
        assertThat(card.path("dueAt").asText()).isNotBlank();
        assertThat(data(business(browser, token, "POST", draftPath + "/confirm", version(currentVersion), confirm), 200)
                .path("id").asText()).isEqualTo(id);
        assertThat(business(browser, token, "POST", draftPath + "/confirm", version(currentVersion), UUID.randomUUID())
                .statusCode()).isEqualTo(409);
        JdbcClient db = JdbcClient.create(dataSource);
        assertThat(db.sql("SELECT state FROM card_schedule WHERE card_id = CAST(:id AS uuid)").param("id", id)
                .query(String.class).single()).isEqualTo("NEW");

        String cardVersion = card.path("version").asText();
        String edit = """
                {"version":"%s","content":%s,"original":"进入门口回忆线索","allowAi":false,"resetSchedule":true}
                """.formatted(cardVersion, content.replace("\"" + image + "\"", "null"));
        var edited = data(business(browser, token, "PUT", "cards/" + id, edit, null), 200);
        assertThat(edited.path("visualAssetId").isNull()).isTrue();
        assertThat(db.sql("SELECT generation FROM card_schedule WHERE card_id = CAST(:id AS uuid)").param("id", id)
                .query(Integer.class).single()).isEqualTo(2);

        String archive = "{\"version\":\"%s\",\"archived\":true}".formatted(edited.path("version").asText());
        assertThat(data(business(browser, token, "PUT", "cards/" + id + "/archive", archive, null), 200)
                .path("archived").asBoolean()).isTrue();
        assertThat(business(browser, token, "PUT", "cards/" + id + "/archive", archive, null).statusCode())
                .isEqualTo(409);
        assertThat(data(business(browser, token, "GET", "cards?archived=true&type=SCENARIO", null, null), 200)
                .path("items").get(0).path("id").asText()).isEqualTo(id);
        assertThat(business(browser, token, "GET", "assets/" + image + "/download", null, null)
                .headers().firstValue("Content-Type")).contains("image/png");
    }

    @Test
    void updatesSettingsWithVersionAndSoftDeletesOriginalNotes() throws Exception {
        HttpClient browser = loggedIn();
        Csrf token = csrf(browser);
        JsonNode settings = data(business(browser, token, "GET", "settings", null, null), 200);
        assertThat(settings.path("newLimit").asInt()).isLessThanOrEqualTo(settings.path("dailyLimit").asInt());
        String json = """
                {"dailyLimit":12,"newLimit":4,"desiredRetention":0.95,"zoneId":"Asia/Shanghai","aiEnabled":false,"version":"%s"}
                """.formatted(settings.path("version").asText());
        assertThat(data(business(browser, token, "PUT", "settings", json, null), 200)
                .path("dailyLimit").asInt()).isEqualTo(12);
        assertThat(business(browser, token, "PUT", "settings", json, null).statusCode()).isEqualTo(409);

        UUID key = UUID.randomUUID();
        String original = """
                {"title":"测试删除","original":"可回滚内容","requestedType":"HABIT","allowAi":false}
                """;
        JsonNode created = data(business(browser, token, "POST", "notes", original, key), 201);
        String note = "notes/" + created.path("id").asText();
        JsonNode draft = data(business(browser, token, "POST", note + "/manual-draft", null, null), 200);
        assertThat(business(browser, token, "DELETE", note + "?version=" + created.path("version").asText(), null, null)
                .statusCode()).isEqualTo(204);
        assertThat(business(browser, token, "GET", "drafts/" + draft.path("id").asText(), null, null).statusCode())
                .isEqualTo(404);
        assertThat(business(browser, token, "POST", "notes", original, key).statusCode()).isEqualTo(404);
    }


    @Test
    void passwordChangeInvalidatesOtherBrowserSessions() throws Exception {
        HttpClient first = loggedIn();
        HttpClient other = loggedIn();
        String change = """
                {"currentPassword":"test-only-placeholder","newPassword":"different-test-password"}
                """;
        assertThat(business(first, csrf(first), "PUT", "auth/password", change, null).statusCode()).isEqualTo(204);
        assertThat(send(first, "me", null, null, null).statusCode()).isEqualTo(401);
        assertThat(send(other, "me", null, null, null).statusCode()).isEqualTo(401);
        Csrf token = csrf(first);
        assertThat(send(first, "login", "username=s0-user&password=test-only-placeholder", token.header(), token.token())
                .statusCode()).isEqualTo(401);
        assertThat(send(first, "login", "username=s0-user&password=different-test-password", token.header(), token.token())
                .statusCode()).isEqualTo(204);
        String restore = """
                {"currentPassword":"different-test-password","newPassword":"test-only-placeholder"}
                """;
        assertThat(business(first, csrf(first), "PUT", "auth/password", restore, null).statusCode()).isEqualTo(204);
    }

    @Test
    void trainingResumesAndScoresExactlyOnceWithRealStatistics() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        var card = trainingCard(browser, token, "训练回归卡");
        var baseline = data(business(browser, token, "GET", "dashboard", null, null), 200);
        String input = """
                {"mode":"SINGLE","limit":1,"cardId":"%s"}
                """.formatted(card.path("id").asText());
        UUID createKey = UUID.randomUUID();
        var session = data(business(browser, token, "POST", "training/sessions", input, createKey), 200);
        var current = session.path("current");
        assertThat(current.path("reveal").isNull()).isTrue();
        assertThat(current.toString()).doesNotContain("测试参考答案");
        String path = trainingItemPath(session);
        assertThat(business(browser, token, "POST", path + "/grade", gradeInput(current, "GOOD"),
                UUID.randomUUID()).statusCode()).isEqualTo(409);
        assertThat(business(browser, token, "POST", "training/sessions", input, UUID.randomUUID()).statusCode()).isEqualTo(409);
        var hint = data(business(browser, token, "POST", path + "/hint", version(current.path("version").asText()), null), 200);
        assertThat(hint.path("current").path("hintUsed").asBoolean()).isTrue();
        var deferred = data(business(browser, token, "POST", path + "/skip",
                version(hint.path("current").path("version").asText()), null), 200);
        assertThat(deferred.path("current").path("skipCount").asInt()).isEqualTo(1);
        assertThat(deferred.path("current").path("hintUsed").asBoolean()).isTrue();
        var resumed = data(business(browser, token, "GET", "training/sessions/active", null, null), 200);
        assertThat(resumed.path("current").path("id")).isEqualTo(current.path("id"));
        var revealed = data(business(browser, token, "POST", path + "/reveal",
                version(resumed.path("current").path("version").asText()), null), 200);
        assertThat(revealed.path("current").path("reveal").path("answer").asText()).isEqualTo("测试参考答案");
        var practiced = data(business(browser, token, "PUT", path + "/practice",
                """
                {"version":"%s","text":"在自己的例子上练习"}
                """.formatted(revealed.path("current").path("version").asText()), null), 200);
        String grade = gradeInput(practiced.path("current"), "GOOD");
        UUID key = UUID.randomUUID();
        // 评分日志写入故意失败，验证已开始的排期和队列更新随事务一起撤销。
        JdbcClient db = JdbcClient.create(dataSource);
        UUID cardId = UUID.fromString(card.path("id").asText());
        long originalVersion = db.sql("SELECT version FROM card_schedule WHERE card_id=?")
                .param(cardId).query(Long.class).single();
        db.sql("ALTER TABLE review_log ADD CONSTRAINT injected_grade_failure CHECK (false) NOT VALID").update();
        try {
            var fault = business(browser, token, "POST", path + "/grade", grade, key);
            assertThat(fault.statusCode()).isEqualTo(500);
            assertThat(fault.body()).contains("INTERNAL_ERROR", "requestId").doesNotContain("injected_grade_failure");
            assertThat(db.sql("SELECT version FROM card_schedule WHERE card_id=?").param(cardId)
                    .query(Long.class).single()).isEqualTo(originalVersion);
            assertThat(db.sql("SELECT count(*) FROM review_log WHERE card_id=?").param(cardId)
                    .query(Integer.class).single()).isZero();
            assertThat(data(business(browser, token, "GET", "training/sessions/active", null, null), 200).path("current").path("version"))
                    .isEqualTo(practiced.path("current").path("version"));
        } finally {
            db.sql("ALTER TABLE review_log DROP CONSTRAINT injected_grade_failure").update();
        }
        JsonNode result;
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var submission = executor.submit(() -> business(browser, token, "POST", path + "/grade", grade, key));
            var retry = executor.submit(() -> business(browser, token, "POST", path + "/grade", grade, key));
            result = data(submission.get(), 200);
            assertThat(data(retry.get(), 200)).isEqualTo(result);
        }
        assertThat(result.path("progress").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(java.time.Duration.between(java.time.OffsetDateTime.parse(result.path("reviewedAt").asText()),
                java.time.OffsetDateTime.parse(result.path("nextDueAt").asText())).toMinutes()).isEqualTo(10);
        assertThat(data(business(browser, token, "POST", path + "/grade", grade, key), 200)).isEqualTo(result);
        assertThat(business(browser, token, "POST", path + "/grade", grade.replace("GOOD", "HARD"), key)
                .statusCode()).isEqualTo(409);
        var latest = data(business(browser, token, "GET", "insights/summary", null, null), 200);
        assertThat(latest.path("todayGraded").asInt()).isEqualTo(baseline.path("todayGraded").asInt() + 1);
        assertThat(latest.path("practices").asInt()).isEqualTo(baseline.path("practices").asInt() + 1);
        assertThat(latest.path("independentAccuracy")).isEqualTo(baseline.path("independentAccuracy"));
        for (String endpoint : java.util.List.of("review-trend", "due-forecast")) {
            assertThat(data(business(browser, token, "GET", "insights/" + endpoint, null, null), 200).size()).isEqualTo(7);
        }
        assertThat(data(business(browser, token, "GET", "insights/weak-cards", null, null), 200).isArray()).isTrue();
        assertThat(data(business(browser, token, "GET", "cards/" + card.path("id").asText() + "/reviews",
                null, null), 200).size()).isEqualTo(1);
    }

    @Test
    void trainingEnforcesQuotaAndExpiresYesterdayWithoutGrading() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        var card = trainingCard(browser, token, "跨日回归卡");
        String start = """
                {"mode":"SINGLE","limit":1,"cardId":"%s"}
                """.formatted(card.path("id").asText());
        var first = data(business(browser, token, "POST", "training/sessions", start, UUID.randomUUID()), 200);
        var db = JdbcClient.create(dataSource);
        db.sql("UPDATE training_session SET training_day = training_day - 1 WHERE id = CAST(:id AS uuid)")
                .param("id", first.path("id").asText()).update();
        assertThat(data(business(browser, token, "GET", "training/sessions/active", null, null), 200).isNull()).isTrue();
        var expired = data(business(browser, token, "GET", "training/sessions/" + first.path("id").asText(), null, null), 200);
        assertThat(expired.path("progress").path("status").asText()).isEqualTo("EXPIRED");
        assertThat(expired.path("progress").path("skipped").asInt()).isEqualTo(1);
        db.sql("UPDATE user_settings SET new_limit = 0").update();
        try {
            assertThat(business(browser, token, "POST", "training/sessions", start, UUID.randomUUID()).statusCode())
                    .isEqualTo(409);
        } finally {
            db.sql("UPDATE user_settings SET new_limit = LEAST(3, daily_limit)").update();
        }
    }

    @Test
    void changedCardCannotBeScoredButTheOldItemCanBeSkipped() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        var card = trainingCard(browser, token, "旧版本回归卡");
        String cardPath = "cards/" + card.path("id").asText();
        var created = data(business(browser, token, "POST", "training/sessions", """
                {"mode":"SINGLE","limit":1,"cardId":"%s"}
                """.formatted(card.path("id").asText()), UUID.randomUUID()), 200);
        String item = trainingItemPath(created);
        var revealed = data(business(browser, token, "POST", item + "/reveal",
                version(created.path("current").path("version").asText()), null), 200);
        assertThat(business(browser, token, "PUT", cardPath + "/archive", """
                {"archived":true,"version":"%s"}
                """.formatted(card.path("version").asText()), null).statusCode()).isEqualTo(200);
        assertThat(business(browser, token, "POST", item + "/grade", gradeInput(revealed.path("current"), "GOOD"),
                UUID.randomUUID()).statusCode()).isEqualTo(409);
        var stale = data(business(browser, token, "GET", "training/sessions/active", null, null), 200).path("current");
        assertThat(stale.path("stale").asBoolean()).isTrue();
        assertThat(stale.path("reveal").isNull()).isTrue();
        var deferred = data(business(browser, token, "POST", item + "/skip", version(stale.path("version").asText()), null), 200);
        var finished = data(business(browser, token, "POST", item + "/skip",
                version(deferred.path("current").path("version").asText()), null), 200);
        assertThat(finished.path("progress").path("graded").asInt()).isZero();
        assertThat(finished.path("progress").path("skipped").asInt()).isEqualTo(1);
    }

    @Test
    void deletingKnowledgeCardsHidesBothScopesAndInvalidatesTrainingAndPalaceLinks() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        String title = "删除验证活跃卡";
        var card = trainingCard(browser, token, title);
        String id = card.path("id").asText();
        String cardPath = "cards/" + id;
        String deletion = cardPath + "?version=" + card.path("version").asText();
        var scene = data(business(browser, token, "GET", "palace/scene", null, null), 200);
        var objects = (tools.jackson.databind.node.ArrayNode) scene.path("objects").deepCopy();
        ((tools.jackson.databind.node.ObjectNode) objects.get(0)).put("knowledgeCardId", id);
        var linked = data(business(browser, token, "PUT", "palace/scene",
                palaceSave(scene.path("revision").asText(), objects), null), 200);
        var session = data(business(browser, token, "POST", "training/sessions", """
                {"mode":"SINGLE","limit":1,"cardId":"%s"}
                """.formatted(id), UUID.randomUUID()), 200);
        String item = trainingItemPath(session);
        var shown = data(business(browser, token, "POST", item + "/reveal",
                version(session.path("current").path("version").asText()), null), 200);

        // 将已揭晓的单卡移到队尾，再读时仍保留答案且禁止改写最初的回忆。
        shown = data(business(browser, token, "POST", item + "/skip",
                version(shown.path("current").path("version").asText()), null), 200);
        assertThat(shown.path("current").path("reveal").path("answer").asText()).isEqualTo("测试参考答案");
        assertThat(business(browser, token, "PUT", item + "/recall",
                "{\"version\":\"%s\",\"text\":\"试图重写\"}".formatted(shown.path("current").path("version").asText()),
                null).statusCode()).isEqualTo(409);
        String reworkPath = "notes/" + card.path("sourceNoteId").asText() + "/rework";
        assertThat(business(browser, token, "POST", reworkPath, null, UUID.randomUUID()).statusCode()).isEqualTo(409);

        assertThat(business(browser, new Csrf(token.header(), "invalid"), "DELETE", deletion, null, null).statusCode()).isEqualTo(403);
        assertThat(business(browser, token, "DELETE", cardPath + "?version=0", null, null).statusCode()).isEqualTo(409);
        assertThat(business(browser, token, "GET", cardPath, null, null).statusCode()).isEqualTo(200);
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a = threads.submit(() -> business(browser, token, "DELETE", deletion, null, null));
            var b = threads.submit(() -> business(browser, token, "DELETE", deletion, null, null));
            assertThat(java.util.List.of(a.get().statusCode(), b.get().statusCode())).containsExactlyInAnyOrder(204, 404);
        }
        assertThat(business(browser, token, "GET", cardPath, null, null).statusCode()).isEqualTo(404);
        assertThat(business(browser, token, "GET", cardPath + "/reviews", null, null).statusCode()).isEqualTo(404);
        var note = data(business(browser, token, "GET", "notes/" + card.path("sourceNoteId").asText(), null, null), 200);
        assertThat(note.path("note").path("status").asText()).isEqualTo("CONVERTED");
        assertThat(note.path("cardId").isNull()).isTrue();

        var unlinked = data(business(browser, token, "GET", "palace/scene", null, null), 200);
        assertThat(unlinked.path("revision").asLong()).isEqualTo(linked.path("revision").asLong() + 1);
        assertThat(unlinked.path("objects")).isEqualTo(scene.path("objects"));
        assertThat(business(browser, token, "PUT", "palace/scene",
                palaceSave(linked.path("revision").asText(), objects), null).statusCode()).isEqualTo(409);
        assertThat(business(browser, token, "PUT", "palace/scene",
                palaceSave(unlinked.path("revision").asText(), objects), null).statusCode()).isEqualTo(400);

        assertThat(business(browser, token, "POST", item + "/grade", gradeInput(shown.path("current"), "GOOD"),
                UUID.randomUUID()).statusCode()).isEqualTo(409);
        var stale = data(business(browser, token, "GET", "training/sessions/active", null, null), 200).path("current");
        assertThat(stale.path("stale").asBoolean()).isTrue();
        assertThat(stale.path("question").isNull()).isTrue();
        assertThat(stale.path("reveal").isNull()).isTrue();
        data(business(browser, token, "POST", item + "/skip", version(stale.path("version").asText()), null), 200);

        UUID copyKey = UUID.randomUUID();
        var copied = data(business(browser, token, "POST", reworkPath, null, copyKey), 201);
        String copyId = copied.path("id").asText();
        assertThat(copyId).isNotEqualTo(card.path("sourceNoteId").asText());
        assertThat(copied.path("original").asText()).isEqualTo(note.path("note").path("original").asText());
        assertThat(copied.path("status").asText()).isEqualTo("REVIEW_READY");
        var copiedDetail = data(business(browser, token, "GET", "notes/" + copyId, null, null), 200);
        assertThat(copiedDetail.path("cardId").isNull()).isTrue();
        assertThat(copiedDetail.path("draft").path("answer").asText()).isEmpty();
        assertThat(data(business(browser, token, "POST", reworkPath, null, copyKey), 201)).isEqualTo(copied);

        String archivedTitle = "删除验证归档卡";
        var archivedCard = trainingCard(browser, token, archivedTitle);
        String archivedPath = "cards/" + archivedCard.path("id").asText();
        var archived = data(business(browser, token, "PUT", archivedPath + "/archive",
                "{\"archived\":true,\"version\":\"%s\"}".formatted(archivedCard.path("version").asText()), null), 200);
        assertThat(business(browser, token, "DELETE", archivedPath + "?version=" + archived.path("version").asText(),
                null, null).statusCode()).isEqualTo(204);
        for (boolean archivedFilter : new boolean[]{false, true}) {
            for (String query : java.util.List.of(title, archivedTitle)) {
                var results = data(business(browser, token, "GET",
                        "cards?archived=" + archivedFilter + "&q=" + java.net.URLEncoder.encode(query, StandardCharsets.UTF_8),
                        null, null), 200);
                assertThat(results.path("items").size()).isZero();
            }
        }
    }

    @Test
    void smartPrioritizesDueLearningStepsAndMixWaitsForTheirDueTime() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        var db = JdbcClient.create(dataSource);
        var before = data(business(browser, token, "GET", "training/plan", null, null), 200);
        var waiting = trainingCard(browser, token, "尚未到期的学习步骤");
        var due = trainingCard(browser, token, "已经到期的学习步骤");
        var mature = trainingCard(browser, token, "已过期的长期卡");
        // 只布置选卡需要的关系字段，实际调度计算由固定时钟测试覆盖。
        String scenario = "UPDATE card_schedule SET state=?, due_at=now()+CAST(? AS interval), stability=?, "
                + "last_review_at=now()-interval '30 days' WHERE card_id=?";
        db.sql(scenario).params("LEARNING", "1 hour", 1, UUID.fromString(waiting.path("id").asText())).update();
        db.sql(scenario).params("RELEARNING", "-10 days", 1, UUID.fromString(due.path("id").asText())).update();
        db.sql(scenario).params("REVIEW", "-40 days", .01, UUID.fromString(mature.path("id").asText())).update();
        try {
            var plan = data(business(browser, token, "GET", "training/plan", null, null), 200);
            assertThat(plan.path("learned").asInt()).isEqualTo(before.path("learned").asInt() + 3);
            assertThat(plan.path("mixEligible").asInt()).isEqualTo(before.path("mixEligible").asInt() + 2);
            var session = data(business(browser, token, "POST", "training/sessions", """
                    {"mode":"SMART","limit":1}
                    """, UUID.randomUUID()), 200);
            assertThat(session.path("current").path("cardId").asText()).isEqualTo(due.path("id").asText());
            data(business(browser, token, "POST", "training/sessions/" + session.path("id").asText() + "/end",
                    null, null), 200);
        } finally {
            // 隔离同一测试类中使用卡库的其他回归场景。
            for (var card : java.util.List.of(waiting, due, mature)) {
                db.sql("UPDATE knowledge_card SET archived=true WHERE id=?")
                        .param(UUID.fromString(card.path("id").asText())).update();
            }
        }
    }

    private JsonNode trainingCard(HttpClient browser, Csrf token, String title) throws Exception {
        var note = data(business(browser, token, "POST", "notes", """
                {"title":"%s","original":"测试原文","requestedType":"CONCEPT","allowAi":false}
                """.formatted(title), UUID.randomUUID()), 201);
        var draft = data(business(browser, token, "POST", "notes/" + note.path("id").asText() + "/manual-draft",
                null, null), 200);
        String path = "drafts/" + draft.path("id").asText();
        var saved = data(business(browser, token, "PUT", path, """
                {"version":"%s","content":{"title":"%s","memoryType":"CONCEPT",
                "question":"请回忆这个例子","answer":"测试参考答案"}}
                """.formatted(draft.path("version").asText(), title), null), 200);
        return data(business(browser, token, "POST", path + "/confirm", version(saved.path("version").asText()),
                UUID.randomUUID()), 200);
    }

    private String trainingItemPath(JsonNode session) {
        return "training/sessions/" + session.path("id").asText() + "/items/" + session.path("current").path("id").asText();
    }

    private String gradeInput(JsonNode current, String rating) {
        return """
                {"version":"%s","rating":"%s"}
                """.formatted(current.path("version").asText(), rating);
    }

    @Test
    void offlineSvgEditingUsesSameResourcePipelineAndChecksVersion() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        assertThat(data(business(browser, token, "GET", "ai/status", null, null), 200)
                .path("available").asBoolean()).isFalse();
        var card = trainingCard(browser, token, "手工联想图");
        String path = "cards/" + card.path("id").asText() + "/svg";
        String update = """
                {"version":"%s","svg":"<svg xmlns=\\"http://www.w3.org/2000/svg\\" viewBox=\\"0 0 40 40\\"><path d=\\"M0 0 L40 40\\"/></svg>"}
                """.formatted(card.path("version").asText());
        String asset = data(business(browser, token, "PUT", path, update, null), 200).asText();
        assertThat(business(browser, token, "PUT", path, update, null).statusCode()).isEqualTo(409);
        var content = business(browser, token, "GET", "assets/" + asset + "/content", null, null);
        assertThat(content.statusCode()).isEqualTo(200);
        assertThat(content.headers().firstValue("Content-Type")).contains("image/svg+xml");
        assertThat(content.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
        var gallery = data(business(browser, token, "GET", "images", null, null), 200).path("items");
        assertThat(gallery.toString()).contains(asset);
    }

    @Test
    void palaceSnapshotsRejectConflictingUpdatesAndPreserveLockedObjects() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        String path = "palace/scene";
        JsonNode initial = data(business(browser, token, "GET", path, null, null), 200);
        assertThat(initial.path("objects").size()).isEqualTo(8);
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(initial);
        var objects = (tools.jackson.databind.node.ArrayNode) initial.path("objects").deepCopy();
        var item = (tools.jackson.databind.node.ObjectNode) objects.get(0);
        String lockPath = "palace/objects/" + item.path("id").asText() + "/lock";
        String revision = initial.path("revision").asText();
        item.putObject("position").put("x", .125).put("y", 1.35).put("z", -2.5);
        item.put("rotationYDegrees", 45.0).put("scale", 1.25).put("hidden", true);
        String command = palaceSave(revision, objects);
        // 两个真实 HTTP 请求竞争同一个版本，获胜顺序不影响断言。
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var a = threads.submit(() -> business(browser, token, "PUT", path, command, null));
            var b = threads.submit(() -> business(browser, token, "PUT", path, command, null));
            assertThat(java.util.List.of(a.get().statusCode(), b.get().statusCode())).containsExactlyInAnyOrder(200, 409);
        }
        JsonNode moved = data(business(browser, token, "GET", path, null, null), 200);
        assertThat(moved.path("objects").get(0)).isEqualTo(item);
        revision = moved.path("revision").asText();
        objects.add(item.deepCopy());
        assertThat(business(browser, token, "PUT", path, palaceSave(revision, objects), null).statusCode()).isEqualTo(400);
        objects.remove(objects.size() - 1);
        var point = (tools.jackson.databind.node.ObjectNode) item.path("position");
        point.put("y", 1000.01);
        assertThat(business(browser, token, "PUT", path, palaceSave(revision, objects), null).statusCode()).isEqualTo(400);
        point.put("y", 1.35);
        item.put("knowledgeCardId", UUID.randomUUID().toString());
        assertThat(business(browser, token, "PUT", path, palaceSave(revision, objects), null).statusCode()).isEqualTo(400);
        item.putNull("knowledgeCardId");
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(moved);
        var locked = data(business(browser, token, "PUT", lockPath, palaceLock(revision, true), null), 200);
        revision = locked.path("revision").asText();
        item.put("name", "试图改动已锁定物件");
        assertThat(business(browser, token, "PUT", path, palaceSave(revision, objects), null).statusCode()).isEqualTo(409);
        var none = new JsonMapper().createArrayNode();
        assertThat(business(browser, token, "PUT", path, palaceSave(revision, none), null).statusCode()).isEqualTo(409);
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(locked);
        JsonNode unlocked = data(business(browser, token, "PUT", lockPath, palaceLock(revision, false), null), 200);
        var empty = data(business(browser, token, "PUT", path,
                palaceSave(unlocked.path("revision").asText(), none), null), 200);
        assertThat(empty.path("objects").size()).isZero();
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(empty);
        var maximum = new JsonMapper().createArrayNode();
        for (int idx = 0; idx < 500; idx++) {
            maximum.addObject().put("id", UUID.randomUUID().toString()).put("kind", "BOX").put("name", "方块 " + idx)
                    .put("text", "").put("rotationYDegrees", 0).put("scale", 1).put("anchor", "FLOOR")
                    .put("hidden", false).put("locked", false).putObject("position").put("x", 0).put("y", 0).put("z", 0);
        }
        JsonNode full = data(business(browser, token, "PUT", path, palaceSave(empty.path("revision").asText(), maximum), null), 200);
        assertThat(full.path("objects").size()).isEqualTo(500);
        maximum.add(maximum.get(0));
        String latest = full.path("revision").asText();
        assertThat(business(browser, token, "PUT", path, palaceSave(latest, maximum), null).statusCode()).isEqualTo(400);
        assertThat(data(business(browser, token, "GET", path, null, null), 200).path("objects").size()).isEqualTo(500);
        data(business(browser, token, "PUT", path, palaceSave(latest, none), null), 200);
    }

    @Test
    void palaceLayoutValidatesResourcesAndAppliesOnlyTheConfirmedVersion() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        String path = "palace/scene";
        String validate = "palace/layout/import/validate";
        JsonNode original = data(business(browser, token, "GET", path, null, null), 200);
        String photo = uploadPng(browser, token);
        String model = data(upload(browser, token, "model.glb", "model/gltf-binary",
                glb("{\"asset\":{\"version\":\"2.0\"},\"scenes\":[{}],\"scene\":0}")), 201).path("id").asText();
        var json = new JsonMapper();
        var objects = json.createArrayNode();
        for (String kind : java.util.List.of("IMAGE", "GLB")) {
            var item = objects.addObject();
            item.put("id", UUID.randomUUID().toString()).put("kind", kind).put("name", kind)
                    .put("text", "").put("rotationYDegrees", 0).put("hidden", false).put("locked", false).put("scale", 1).put("anchor", "CENTER").put("assetId", photo);
            item.putObject("position").put("x", 0).put("y", 1).put("z", 0);
        }
        String initialRevision = original.path("revision").asText();
        assertThat(business(browser, token, "PUT", path, palaceSave(initialRevision, objects), null).statusCode()).isEqualTo(400);
        ((tools.jackson.databind.node.ObjectNode) objects.get(1)).put("assetId", model);
        JsonNode scene = data(business(browser, token, "PUT", path, palaceSave(initialRevision, objects), null), 200);
        String payload = data(business(browser, token, "GET", "palace/layout/export", null, null), 200).toString();
        JsonNode layout = json.readTree(payload);
        assertThat(layout.path("resources").size()).isEqualTo(2);
        for (JsonNode resource : layout.path("resources")) {
            assertThat(resource.path("sha256").asText()).matches("[0-9a-f]{64}");
        }
        var tampered = (tools.jackson.databind.node.ObjectNode) layout.path("resources").get(0);
        tampered.put("sha256", "0".repeat(64));
        assertThat(business(browser, token, "POST", validate, layout.toString(), null).statusCode()).isEqualTo(400);
        JsonNode ticket = data(business(browser, token, "POST", validate, payload, null), 200);
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(scene);
        var cleared = data(business(browser, token, "PUT", path,
                palaceSave(scene.path("revision").asText(), json.createArrayNode()), null), 200);
        assertThat(business(browser, token, "POST", palaceApply(ticket), null, null).statusCode()).isEqualTo(409);
        ticket = data(business(browser, token, "POST", validate, payload, null), 200);
        assertThat(ticket.path("revision").asText()).isEqualTo(cleared.path("revision").asText());
        assertThat(ticket.path("resources").asInt()).isEqualTo(2);
        JsonNode applied = data(business(browser, token, "POST", palaceApply(ticket), null, null), 200);
        assertThat(applied.path("objects")).isEqualTo(scene.path("objects"));
        assertThat(business(browser, token, "POST", palaceApply(ticket), null, null).statusCode()).isEqualTo(409);
        JsonNode expired = data(business(browser, token, "POST", validate, payload, null), 200);
        assertThat(JdbcClient.create(dataSource).sql("UPDATE import_job SET expires_at=now()-interval '1 second' WHERE id=?")
                .param(UUID.fromString(expired.path("id").asText())).update()).isEqualTo(1);
        assertThat(business(browser, token, "POST", palaceApply(expired), null, null).statusCode()).isEqualTo(409);
        assertThat(data(business(browser, token, "GET", path, null, null), 200)).isEqualTo(applied);
        // 两个宫殿用例共享应用账号，恢复进入用例前的对象，避免测试顺序影响首次初始化断言。
        data(business(browser, token, "PUT", path,
                palaceSave(applied.path("revision").asText(), original.path("objects")), null), 200);
    }

    private static String palaceSave(String revision, JsonNode objects) {
        return """
                {"expectedRevision":"%s","gridSnap":true,"objects":%s}
                """.formatted(revision, objects);
    }

    private static String palaceLock(String revision, boolean locked) {
        return """
                {"expectedRevision":"%s","locked":%b}
                """.formatted(revision, locked);
    }

    private static String palaceApply(JsonNode ticket) {
        return "palace/layout/import/" + ticket.path("id").asText() + "/apply";
    }

    @Test
    void cleanupRechecksLinksFreshUploadsAndStagedLayoutsBeforeDeletingFiles() throws Exception {
        var browser = loggedIn();
        var token = csrf(browser);
        String unused = uploadPng(browser, token);
        String linkedAfterPreview = uploadPng(browser, token);
        String staged = uploadPng(browser, token);
        String fresh = uploadPng(browser, token);
        JdbcClient sql = JdbcClient.create(dataSource);
        for (String id : java.util.List.of(unused, linkedAfterPreview, staged)) {
            assertThat(sql.sql("UPDATE asset SET created_at=now()-interval '2 days' WHERE id=?")
                    .param(UUID.fromString(id)).update()).isEqualTo(1);
        }
        var json = new JsonMapper();
        var layout = (tools.jackson.databind.node.ObjectNode) data(business(browser, token, "GET",
                "palace/layout/export", null, null), 200).deepCopy();
        var item = ((tools.jackson.databind.node.ArrayNode) layout.path("objects")).addObject();
        item.put("id", UUID.randomUUID().toString()).put("kind", "IMAGE").put("name", "待导入的挂画")
                .put("text", "").put("rotationYDegrees", 0).put("scale", 1).put("anchor", "CENTER")
                .put("hidden", false).put("locked", false).put("assetId", staged);
        item.putObject("position").put("x", 0).put("y", 1).put("z", 0);
        data(business(browser, token, "POST", "palace/layout/import/validate", layout.toString(), null), 200);
        String endpoint = "assets/cleanup";
        var preview = data(business(browser, token, "GET", endpoint, null, null), 200).toString();
        assertThat(preview).contains(unused, linkedAfterPreview).doesNotContain(staged, fresh, "storageKey");
        var note = data(business(browser, token, "POST", "notes", """
                {"title":"清理并发保护","original":"保留已经重新选中的附图","requestedType":"AUTO","allowAi":false}
                """, UUID.randomUUID()), 201);
        var draft = data(business(browser, token, "POST", "notes/" + note.path("id").asText() + "/manual-draft",
                null, null), 200);
        data(business(browser, token, "PUT", "drafts/" + draft.path("id").asText(), """
                {"version":"%s","content":{"title":"新引用","memoryType":"CONCEPT",
                "question":"保留哪张？","answer":"新关联的素材","visualAssetId":"%s"}}
                """.formatted(draft.path("version").asText(), linkedAfterPreview), null), 200);

        var choice = json.createObjectNode();
        choice.putArray("ids").add(unused).add(linkedAfterPreview).add(staged).add(fresh);
        String candidate = choice.toString();
        assertThat(data(business(browser, token, "POST", endpoint, candidate, null), 200).asInt()).isEqualTo(1);
        assertThat(java.nio.file.Files.exists(assetStore.resolve("assets").resolve(unused))).isFalse();
        assertThat(business(browser, token, "GET", "assets/" + unused + "/content", null, null).statusCode()).isEqualTo(404);
        for (String id : java.util.List.of(linkedAfterPreview, staged, fresh)) {
            assertThat(java.nio.file.Files.exists(assetStore.resolve("assets").resolve(id))).isTrue();
            assertThat(business(browser, token, "GET", "assets/" + id + "/content", null, null).statusCode()).isEqualTo(200);
        }
    }

    private HttpClient loggedIn() throws Exception {
        var browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        var token = csrf(browser);
        assertThat(send(browser, "login", "username=s0-user&password=test-only-placeholder",
                token.header(), token.token()).statusCode()).isEqualTo(204);
        return browser;
    }

    private HttpResponse<String> business(HttpClient browser, Csrf token, String method, String path,
            String body, UUID key) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/yitu/api/v1/" + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (!"GET".equals(method)) builder.header(token.header(), token.token());
        if (body != null) builder.header("Content-Type", "application/json");
        if (key != null) builder.header("Idempotency-Key", key.toString());
        return browser.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String uploadPng(HttpClient browser, Csrf token) throws Exception {
        byte[] png = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8RgAAAAASUVORK5CYII=");
        return data(upload(browser, token, "pixel.png", "image/png", png), 201).path("id").asText();
    }

    @Test
    void validatesUploadFormatsAndRejectsExternalGlbBuffers() throws Exception {
        HttpClient browser = loggedIn();
        Csrf token = csrf(browser);
        var pixels = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(pixels, "jpeg", output)).isTrue();
        byte[] jpeg = output.toByteArray();
        assertThat(data(upload(browser, token, "pixel.jpg", "image/jpeg", jpeg), 201).path("width").asInt())
                .isEqualTo(2);
        assertThat(upload(browser, token, "renamed.png", "image/png", jpeg).statusCode()).isEqualTo(400);

        byte[] webp = Base64.getDecoder().decode("UklGRjQAAABXRUJQVlA4ICgAAACQAQCdASoCAAIAAUAmJaACdLoAA5gA/vS+7/5Kf13eUXPd4bVWS0AA");
        assertThat(data(upload(browser, token, "pixel.webp", "image/webp", webp), 201).path("height").asInt())
                .isEqualTo(2);
        String minimal = """
                {"asset":{"version":"2.0"},"scenes":[{}],"scene":0}
                """;
        assertThat(data(upload(browser, token, "empty.glb", "model/gltf-binary", glb(minimal)), 201)
                .path("kind").asText()).isEqualTo("GLB");
        String external = """
                {"asset":{"version":"2.0"},"buffers":[{"byteLength":4,"uri":"/elsewhere.bin"}]}
                """;
        assertThat(upload(browser, token, "external.glb", "model/gltf-binary", glb(external)).statusCode())
                .isEqualTo(400);
    }

    private byte[] glb(String description) {
        byte[] body = description.getBytes(StandardCharsets.UTF_8);
        int padded = (body.length + 3) & ~3;
        var bytes = ByteBuffer.allocate(20 + padded).order(ByteOrder.LITTLE_ENDIAN);
        bytes.putInt(0x46546c67).putInt(2).putInt(20 + padded).putInt(padded).putInt(0x4e4f534a).put(body);
        while (bytes.hasRemaining()) bytes.put((byte) ' ');
        return bytes.array();
    }

    private HttpResponse<String> upload(HttpClient browser, Csrf token, String name, String type, byte[] bytes)
            throws Exception {
        String boundary = "test-boundary";
        byte[] header = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name + "\""
                + "\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] footer = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/yitu/api/v1/assets"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header(token.header(), token.token()).POST(HttpRequest.BodyPublishers.concat(
                        HttpRequest.BodyPublishers.ofByteArray(header), HttpRequest.BodyPublishers.ofByteArray(bytes),
                        HttpRequest.BodyPublishers.ofByteArray(footer))).build();
        return browser.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return new JsonMapper().readTree(response.body()).path("data");
    }

    private static String version(String value) {
        return "{\"version\":\"%s\"}".formatted(value);
    }

    private Csrf csrf(HttpClient browser) throws Exception {
        var response = send(browser, "csrf", null, null, null);
        assertThat(response.statusCode()).isEqualTo(200);
        var data = new JsonMapper().readTree(response.body()).path("data");
        return new Csrf(data.path("headerName").asText(), data.path("token").asText());
    }

    private HttpResponse<String> send(HttpClient browser, String endpoint, String body, String header, String token)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/yitu/api/v1/auth/" + endpoint));
        if (body != null) {
            request.header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        }
        if (header != null) {
            request.header(header, token);
        }
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private record Csrf(String header, String token) {}
}
