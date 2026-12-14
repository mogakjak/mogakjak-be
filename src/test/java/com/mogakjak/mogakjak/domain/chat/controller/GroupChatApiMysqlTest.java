package com.mogakjak.mogakjak.domain.chat.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.service.*;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.config.*;
import com.mogakjak.mogakjak.global.exception.GlobalExceptionHandler;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@DataJpaTest(showSql = false)
@Import({GroupChatController.class, GroupChatMessageService.class, AuthorizedGroupChatService.class,
        GroupChatAccessPolicy.class, GroupChatStorageService.class, TimeConfig.class,
        com.mogakjak.mogakjak.domain.chat.realtime.ChatOutboxWriter.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE115_MYSQL_URL}", "spring.datasource.username=root",
        "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=12"})
@EnabledIfEnvironmentVariable(named = "ISSUE115_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue115_verify\\?.+")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatApiMysqlTest {
    @Autowired GroupChatController controller;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired GroupChatStorageService storage;
    @Autowired GroupChatAccessPolicy access;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @MockBean OfficialLoungePresenceService presence;
    private final String key = "issue115-api-test-secret-at-least-32-bytes";
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private MockMvc mvc;
    private User me;
    private Group group;
    private String base;
    @BeforeEach void setup() throws Exception {
        me = user("me");
        group = groups.saveAndFlush(Group.builder().name("api").build());
        memberships.saveAndFlush(UserGroup.create(me, group, GroupRole.MEMBER));
        base = "/api/groups/" + group.getId() + "/chat";
        var config = new JwtConfig(); config.setSecretKey(key); config.setIssuer("issue115");
        var filter = new GroupChatHttpFilter(new ChatTokenAuthenticator(config, Clock.systemUTC()), access, users, mapper);
        var requestWrapper = new SecurityContextHolderAwareRequestFilter(); requestWrapper.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GroupChatExceptionAdvice(), new GlobalExceptionHandler())
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(mapper))
                .addFilters(filter, requestWrapper).build();
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private User user(String name) {
        var user = User.create(UUID.randomUUID() + "@example.com", name); user.agreeTerms(); user.agreePrivacy();
        return users.saveAndFlush(user);
    }
    private String token(User user) {
        return "Bearer " + Jwts.builder().issuer("issue115").claim("typ", "access").claim("userId", user.getId().toString())
                .expiration(Date.from(Instant.now().plusSeconds(600)))
                .signWith(Keys.hmacShaKeyFor(key.getBytes(StandardCharsets.UTF_8))).compact();
    }
    private MvcResult send(User user, UUID request, String text) throws Exception {
        return mvc.perform(post(base + "/messages").header("Authorization", token(user)).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("clientMessageId", request, "content", text)))).andReturn();
    }
    private JsonNode json(MvcResult result) throws Exception { return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)); }
    private MvcResult history(String query) throws Exception {
        return mvc.perform(get(base + "/messages" + query).header("Authorization", token(me))).andReturn();
    }

    @Test void createsAndReplaysSameStableMessageAndRejectsConflictingBody() throws Exception {
        UUID id = UUID.randomUUID(); String body = " \r\n**가** e\u0301 😀\t ";
        var first = send(me, id, body); var replay = send(me, id, body);
        assertEquals(201, first.getResponse().getStatus()); assertEquals(200, replay.getResponse().getStatus());
        assertEquals(json(first).get("data"), json(replay).get("data"));
        var message = json(first).get("data");
        assertEquals(body, message.get("content").textValue());
        assertTrue(message.get("sequence").isTextual()); assertEquals("1", message.get("sequence").textValue());
        assertEquals(me.getId().toString(), message.path("sender").path("userId").textValue());
        assertEquals(ZoneOffset.ofHours(9), OffsetDateTime.parse(message.get("sentAt").textValue()).getOffset());
        assertTrue(message.path("sender").has("profileUrl")); assertTrue(message.path("sender").get("profileUrl").isNull());
        assertTrue(message.path("sender").has("isDeleted")); assertFalse(message.path("sender").has("email"));
        var conflict = send(me, id, "different");
        assertEquals(409, conflict.getResponse().getStatus()); assertEquals("CHAT_IDEMPOTENCY_CONFLICT", json(conflict).get("code").textValue());
        assertTrue(json(conflict).has("data")); assertTrue(json(conflict).get("data").isNull());
    }
    @Test void simultaneousHttpRetriesStoreOneMessage() throws Exception {
        UUID id = UUID.randomUUID(); var pool = Executors.newFixedThreadPool(6); var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<MvcResult>>();
            for (int i = 0; i < 6; i++) futures.add(pool.submit(() -> { start.await(); try { return send(me, id, "concurrent"); } finally { SecurityContextHolder.clearContext(); } }));
            start.countDown(); int created = 0; JsonNode original = null;
            for (var future : futures) {
                var response = future.get(20, TimeUnit.SECONDS); int status = response.getResponse().getStatus();
                assertTrue(status == 200 || status == 201); if (status == 201) created++;
                var data = json(response).get("data"); if (original == null) original = data; else assertEquals(original, data);
            }
            assertEquals(1, created); assertEquals(1, storage.page(group.getId(), null, null, null, 50).items().size());
        } finally { start.countDown(); pool.shutdownNow(); }
    }
    @Test void validatesTwoThousandCodePointsAndRejectsBlankMalformedAndSpoofedRequests() throws Exception {
        assertEquals(201, send(me, UUID.randomUUID(), "😀".repeat(2000)).getResponse().getStatus());
        for (String text : List.of("", " \r\n\u00a0\u200b", "😀".repeat(2001))) assertEquals(400, send(me, UUID.randomUUID(), text).getResponse().getStatus());
        for (String body : List.of("{}", "{\"clientMessageId\":\"" + UUID.randomUUID() + "\",\"content\":123}",
                "{\"clientMessageId\":\"1-1-1-1-1\",\"content\":\"x\"}",
                "{\"clientMessageId\":\"" + UUID.randomUUID() + "\",\"content\":\"x\",\"senderId\":\"" + UUID.randomUUID() + "\"}",
                "{\"clientMessageId\":\"" + UUID.randomUUID() + "\",\"content\":\"\\ud800\"}")) {
            var result = mvc.perform(post(base + "/messages").header("Authorization", token(me)).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
            assertEquals(400, result.getResponse().getStatus(), body);
        }
        assertEquals(1, storage.snapshotSequence(group.getId()));
    }
    @Test void cursorPagesAreAscendingAndRecoveryRetainsFixedUpperBound() throws Exception {
        for (int i = 1; i <= 105; i++) storage.append(group.getId(), me.getId(), UUID.randomUUID(), "m" + i);
        var latest = json(history("?limit=5")).get("data");
        assertEquals("101", latest.path("items").get(0).get("sequence").textValue());
        assertEquals("105", latest.path("items").get(4).get("sequence").textValue());
        assertEquals("101", latest.get("nextBeforeSequence").textValue()); assertTrue(latest.get("nextAfterSequence").isNull());
        var older = json(history("?beforeSequence=101&limit=5")).get("data");
        assertEquals("96", older.path("items").get(0).get("sequence").textValue());
        var first = json(history("?afterSequence=0&limit=100")).get("data");
        assertEquals("105", first.get("snapshotSequence").textValue()); assertEquals("100", first.get("nextAfterSequence").textValue());
        storage.append(group.getId(), me.getId(), UUID.randomUUID(), "after snapshot");
        var end = json(history("?afterSequence=100&snapshotSequence=105&limit=100")).get("data");
        assertEquals(5, end.get("items").size()); assertFalse(end.get("hasMore").booleanValue()); assertTrue(end.get("nextAfterSequence").isNull());
        for (String query : List.of("?limit=", "?limit=101", "?limit=1.5", "?afterSequence=-1", "?afterSequence=9223372036854775808",
                "?beforeSequence=1&afterSequence=0", "?snapshotSequence=1", "?afterSequence=106&snapshotSequence=105")) {
            assertEquals(400, history(query).getResponse().getStatus(), query);
        }
    }
    @Test void emptyStateUsesRequiredNullCursorsAndLargeSequenceIsNeverJsonNumber() throws Exception {
        var empty = json(history("")).get("data"); assertEquals(0, empty.get("items").size());
        assertEquals("0", empty.get("snapshotSequence").textValue()); assertTrue(empty.get("nextBeforeSequence").isNull());
        storage.resetReadStateOnJoin(group.getId(), me.getId());
        jdbc.update("update group_chat_sequence set last_sequence=9007199254740992 where group_id=?", binary(group.getId()));
        var large = json(send(me, UUID.randomUUID(), "large")).get("data");
        assertTrue(large.get("sequence").isTextual()); assertEquals("9007199254740993", large.get("sequence").textValue());
    }
    @Test void currentAndDepartedSenderInformationAndWithdrawnAnonymityAreAppliedToHistory() throws Exception {
        var author = user("old name"); var membership = memberships.saveAndFlush(UserGroup.create(author, group, GroupRole.HOST));
        assertEquals(201, send(author, UUID.randomUUID(), "kept").getResponse().getStatus());
        memberships.deleteById(membership.getId());
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var u = users.findById(author.getId()).orElseThrow(); u.updateInfo("latest", u.getEmail(), "https://example.com/latest.png");
        });
        var sender = json(history("")).path("data").path("items").get(0).get("sender");
        assertEquals("latest", sender.get("nickname").textValue()); assertTrue(sender.get("groupRole").isNull());
        assertEquals("https://example.com/latest.png", sender.get("profileUrl").textValue());
        new TransactionTemplate(manager).executeWithoutResult(status -> users.findById(author.getId()).orElseThrow().softDelete());
        sender = json(history("")).path("data").path("items").get(0).get("sender");
        assertEquals("탈퇴한 사용자", sender.get("nickname").textValue()); assertTrue(sender.get("isDeleted").booleanValue()); assertTrue(sender.get("profileUrl").isNull());
    }
    @Test void newMemberSeesPastMessagesAndSenderLookupRejectsUnrelatedOrDuplicateIds() throws Exception {
        storage.append(group.getId(), me.getId(), UUID.randomUUID(), "before join");
        var joined = user("new member"); storage.resetReadStateOnJoin(group.getId(), joined.getId());
        memberships.saveAndFlush(UserGroup.create(joined, group, GroupRole.MEMBER));
        var old = mvc.perform(get(base + "/messages").header("Authorization", token(joined))).andReturn();
        assertEquals(200, old.getResponse().getStatus()); assertEquals("before join", json(old).path("data").path("items").get(0).get("content").textValue());
        assertFalse(storage.readSnapshot(group.getId(), joined.getId()).hasNew());
        var senders = mvc.perform(get(base + "/senders").param("userIds", me.getId().toString()).header("Authorization", token(me))).andReturn();
        assertEquals(200, senders.getResponse().getStatus()); assertEquals(1, json(senders).path("data").path("items").size());
        for (String ids : List.of(UUID.randomUUID().toString(), me.getId() + "," + me.getId(), "bad", "")) {
            var result = mvc.perform(get(base + "/senders").param("userIds", ids).header("Authorization", token(me))).andReturn();
            assertEquals(400, result.getResponse().getStatus()); assertEquals("CHAT_INVALID_SENDER", json(result).get("code").textValue());
        }
    }
    @Test void authenticationAndMembershipApplyBeforeRequestsReachController() throws Exception {
        assertEquals(401, mvc.perform(get(base + "/messages")).andReturn().getResponse().getStatus());
        var outsider = user("outsider");
        assertEquals(403, send(outsider, UUID.randomUUID(), "no access").getResponse().getStatus());
        assertEquals(403, mvc.perform(get(base + "/messages").header("Authorization", token(outsider))).andReturn().getResponse().getStatus());
        groups.deleteById(group.getId()); assertEquals(404, history("").getResponse().getStatus());
    }
    @Test void unsupportedMethodAndContentTypeKeepTheirHttpStatus() throws Exception {
        var method = mvc.perform(patch(base + "/messages").header("Authorization", token(me))).andReturn();
        assertEquals(405, method.getResponse().getStatus()); assertEquals(405, json(method).get("statusCode").intValue());
        assertNotNull(method.getResponse().getHeader("Allow"));
        var type = mvc.perform(post(base + "/messages").header("Authorization", token(me))
                .contentType(MediaType.TEXT_PLAIN).content("plain")).andReturn();
        assertEquals(415, type.getResponse().getStatus()); assertEquals(415, json(type).get("statusCode").intValue());
    }
    private byte[] binary(UUID id) { return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
}
