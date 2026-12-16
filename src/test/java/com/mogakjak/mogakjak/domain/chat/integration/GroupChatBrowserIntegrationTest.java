package com.mogakjak.mogakjak.domain.chat.integration;

import com.fasterxml.jackson.databind.*;
import com.mogakjak.mogakjak.domain.chat.integration.GroupChatBrowserIntegrationTest.World;
import com.mogakjak.mogakjak.domain.chat.integration.GroupChatBrowserIntegrationTest.FixtureController;
import static com.mogakjak.mogakjak.domain.chat.integration.GroupChatBrowserIntegrationTest.KEY;
import static com.mogakjak.mogakjak.domain.chat.integration.GroupChatBrowserIntegrationTest.JSON;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mogakjak.mogakjak.domain.chat.controller.*;
import com.mogakjak.mogakjak.domain.chat.realtime.*;
import com.mogakjak.mogakjak.domain.chat.security.*;
import com.mogakjak.mogakjak.domain.chat.service.*;
import com.mogakjak.mogakjak.domain.group.entity.Group;
import com.mogakjak.mogakjak.domain.group.repository.GroupRepository;
import com.mogakjak.mogakjak.domain.lounge.service.OfficialLoungePresenceService;
import com.mogakjak.mogakjak.domain.user.entity.*;
import com.mogakjak.mogakjak.domain.user.repository.*;
import com.mogakjak.mogakjak.global.config.*;
import com.mogakjak.mogakjak.global.exception.GlobalExceptionHandler;
import com.mogakjak.mogakjak.global.websocket.util.StompHandler;
import com.mogakjak.mogakjak.global.websocket.service.RedisPubSubService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.*;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.*;
import org.springframework.messaging.simp.config.*;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.cors.*;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.socket.config.annotation.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false)
@Import({GroupChatController.class, GroupChatStateController.class, GroupChatMessageService.class, GroupChatStateService.class,
        AuthorizedGroupChatService.class, GroupChatAccessPolicy.class, GroupChatStorageService.class, TimeConfig.class,
        ChatOutboxWriter.class, ChatOutboxDelivery.class, GroupChatChanges.class, GroupChatBrowserIntegrationTest.RedisConfig.class})
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.datasource.url=${ISSUE119_MYSQL_URL}", "spring.datasource.username=root", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.datasource.hikari.maximum-pool-size=20"})
@EnabledIfEnvironmentVariable(named = "ISSUE119_MYSQL_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/issue119_verify\\?.+")
@EnabledIfEnvironmentVariable(named = "ISSUE119_FRONTEND_DIR", matches = "/.+/mogakjak-fe")
@EnabledIfEnvironmentVariable(named = "ISSUE116_REDIS_PORT", matches = "33616")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GroupChatBrowserIntegrationTest {
    @Autowired GroupChatController controller;
    @Autowired GroupChatStateController states;
    @Autowired GroupChatStorageService storage;
    @Autowired GroupChatAccessPolicy access;
    @Autowired GroupRepository groups;
    @Autowired UserRepository users;
    @Autowired UserGroupRepository memberships;
    @Autowired ChatOutboxDelivery delivery;
    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("chatPubSub") StringRedisTemplate redis;
    @MockBean OfficialLoungePresenceService presence;
    static final String KEY = "issue119-local-test-signing-key-at-least-32-bytes";
    static byte[] bytes(UUID id) { return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test void browserUsesActualControllersStorageRedisAndTwoBrokers() throws Exception {
        var world = new World(); when(presence.contains(any())).thenAnswer(invocation -> world.present.contains(invocation.getArgument(0)));
        var worker = Executors.newSingleThreadScheduledExecutor();
        var output = Files.createTempFile("issue119-playwright-", ".log"); Process process = null;
        try (var first = node(world); var second = node(world)) {
            world.urls.add("http://127.0.0.1:" + first.getWebServer().getPort()); world.urls.add("http://127.0.0.1:" + second.getWebServer().getPort());
            worker.scheduleWithFixedDelay(() -> { if (!world.paused) { try { delivery.deliverPending(20); } catch (RuntimeException ignored) { /* injected downtime */ } } }, 0, 75, TimeUnit.MILLISECONDS);
            var frontend = Path.of(System.getenv("ISSUE119_FRONTEND_DIR")).toRealPath(); assertTrue(Files.isRegularFile(frontend.resolve("e2e/chat/run.mjs")));
            var builder = new ProcessBuilder("node", "e2e/chat/run.mjs").directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(output.toFile());
            builder.environment().put("CHAT_E2E_BACKEND", world.urls.getFirst());
            process = builder.start(); assertTrue(process.waitFor(300, TimeUnit.SECONDS), "Browser suite timed out");
            String log = Files.readString(output); assertEquals(0, process.exitValue(), log.substring(Math.max(0, log.length()-12000)));
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly(); worker.shutdownNow(); worker.awaitTermination(5, TimeUnit.SECONDS); Files.deleteIfExists(output);
        }
    }
    private AnnotationConfigServletWebServerApplicationContext node(World world) {
        var context = new AnnotationConfigServletWebServerApplicationContext(); context.registerBean(World.class, () -> world); context.register(GroupChatBrowserNodeConfig.class); context.refresh(); return context;
    }
    @TestConfiguration(proxyBeanMethods = false)
    static class RedisConfig {
        @Bean LettuceConnectionFactory connection() { return new LettuceConnectionFactory("127.0.0.1",33616); }
        @Bean("chatPubSub") StringRedisTemplate redis(LettuceConnectionFactory connection) { return new StringRedisTemplate(connection); }
    }
    class World {
        final Set<UUID> present = ConcurrentHashMap.newKeySet(); final List<String> urls = new CopyOnWriteArrayList<>(); volatile boolean paused;
        User user(String name) { var user = User.create(UUID.randomUUID()+"@example.com",name); user.agreeTerms(); user.agreePrivacy(); return users.saveAndFlush(user); }
        String token(User user) { return Jwts.builder().issuer("issue119").claim("typ","access").claim("userId",user.getId().toString()).expiration(Date.from(Instant.now().plusSeconds(900))).signWith(Keys.hmacShaKeyFor(KEY.getBytes(StandardCharsets.UTF_8))).compact(); }
        long getHead(UUID groupId) { return storage.snapshotSequence(groupId); }
        void poke(UUID userId) { redis.convertAndSend("poke-notification", ChatEventJson.encode(Map.of("targetUserId",userId))); }
        GroupChatController controller() { return controller; }
        GroupChatStateController states() { return states; }
        GroupChatAccessPolicy access() { return access; }
        UserRepository users() { return users; }
        Map<String,Object> create(int history) {
            paused = false; var owner = user("테스트 방장"); var member = user("테스트 메이트");
            var group = groups.saveAndFlush(Group.builder().name("통합 테스트").build()); var other = groups.saveAndFlush(Group.builder().name("다른 그룹").build());
            var lounge = Group.builder().name("테스트 라운지").build(); lounge.markAsOfficialLounge(20); groups.saveAndFlush(lounge);
            for (var room : List.of(group,other)) { memberships.saveAndFlush(UserGroup.create(owner,room,GroupRole.HOST)); memberships.saveAndFlush(UserGroup.create(member,room,GroupRole.MEMBER)); }
            present.add(owner.getId()); present.add(member.getId());
            for(int i=1;i<=Math.min(history,250);i++) storage.append(group.getId(),member.getId(),UUID.randomUUID(),"이전 대화 "+i);
            if(history==2) {
                jdbc.update("update group_chat_message set sent_at='2026-12-15 23:59:59.999999' where group_id=? and sequence_number=1", bytes(group.getId()));
                jdbc.update("update group_chat_message set sent_at='2026-12-16 00:00:00' where group_id=? and sequence_number=2", bytes(group.getId()));
            }
            return Map.of("groupId",group.getId(),"otherGroupId",other.getId(),"loungeId",lounge.getId(),"urls",urls,
                    "owner",Map.of("userId",owner.getId(),"token",token(owner)),"member",Map.of("userId",member.getId(),"token",token(member)));
        }
        void change(String action, UUID groupId, UUID userId) {
            var tx = new TransactionTemplate(manager);
            tx.executeWithoutResult(status -> {
                switch(action) {
                    case "remove" -> { groups.findByIdForUpdate(groupId).orElseThrow(); memberships.findByUser_IdAndGroup_Id(userId,groupId).ifPresent(memberships::delete); events.publishEvent(new ChatLifecycleEvents.MembershipEnded(groupId,userId,List.of(userId))); }
                    case "delete" -> { groups.findByIdForUpdate(groupId).orElseThrow(); var ids=memberships.findChatUserIdsByGroupId(groupId); groups.deleteById(groupId); events.publishEvent(new ChatLifecycleEvents.GroupDeleted(groupId,ids)); }
                    case "withdraw" -> { users.findById(userId).orElseThrow().softDelete(); events.publishEvent(new ChatLifecycleEvents.AccountDeleted(userId)); }
                    case "profile" -> { var user=users.findById(userId).orElseThrow(); user.updateInfo("변경된 메이트",user.getEmail(),null); events.publishEvent(new ChatLifecycleEvents.ProfileChanged(userId)); }
                    case "host" -> { groups.findByIdForUpdate(groupId).orElseThrow(); jdbc.update("update user_group set role='MEMBER' where group_id=? and role='HOST'",bytes(groupId)); for(var membership:memberships.findByGroupIdWithUserAndProfile(groupId)) { if(membership.getUser().getId().equals(userId)) membership.designateAsNewHost(); }
                        events.publishEvent(new ChatLifecycleEvents.MembershipEnded(groupId,UUID.randomUUID(),List.of(userId))); }
                    case "lounge-leave" -> { present.remove(userId); events.publishEvent(new ChatLifecycleEvents.LoungeLeft(groupId,userId)); }
                    default -> throw new IllegalArgumentException();
                }
            });
        }
    }
    @RestController
    static class FixtureController {
        final World world; FixtureController(World world) { this.world=world; }
        @PostMapping("/fixture/world") Map<String,Object> create(@RequestParam(name="history",defaultValue="0") int history) { return world.create(history); }
        @PostMapping("/fixture/change") void change(@RequestParam("action") String action,@RequestParam("groupId") UUID groupId,@RequestParam("userId") UUID userId) { world.change(action,groupId,userId); }
        @PostMapping("/fixture/pause") void pause(@RequestParam("paused") boolean paused) { world.paused=paused; }
        @GetMapping("/fixture/stats") Map<String,Object> stats(@RequestParam("groupId") UUID groupId) { return Map.of("head",world.getHead(groupId)); }
        @PostMapping("/fixture/poke") void poke(@RequestParam("userId") UUID userId) { world.poke(userId); }
    }
}

    @TestConfiguration(proxyBeanMethods = true)
    @EnableWebMvc @EnableWebSocketMessageBroker
class GroupChatBrowserNodeConfig implements WebSocketMessageBrokerConfigurer {
        @Autowired BeanFactory beans; @Autowired World world;
        @Bean TomcatServletWebServerFactory server() throws Exception { var factory=new TomcatServletWebServerFactory(0); factory.setAddress(InetAddress.getByName("127.0.0.1")); factory.addContextCustomizers(c->c.addServletContainerInitializer(new org.apache.tomcat.websocket.server.WsSci(),null)); return factory; }
        @Bean ServletRegistrationBean<DispatcherServlet> dispatcher(WebApplicationContext context) { var bean=new ServletRegistrationBean<>(new DispatcherServlet(context),"/"); bean.setLoadOnStartup(1); return bean; }
        @Bean GroupChatController messages() { return world.controller(); }
        @Bean GroupChatStateController states() { return world.states(); }
        @Bean GroupChatExceptionAdvice advice() { return new GroupChatExceptionAdvice(); }
        @Bean GlobalExceptionHandler errors() { return new GlobalExceptionHandler(); }
        @Bean FixtureController fixture() { return new FixtureController(world); }
        @Bean ChatTokenAuthenticator tokens() { var config=new JwtConfig(); config.setSecretKey(KEY); config.setIssuer("issue119"); return new ChatTokenAuthenticator(config,Clock.systemUTC()); }
        @Bean ChatSocketSessions sessions() { return new ChatSocketSessions(); }
        @Bean StompHandler inbound() { return new StompHandler(tokens(),world.access(),sessions(),Clock.systemUTC()); }
        @Bean ChatOutboundGuard outbound() { return new ChatOutboundGuard(sessions(),world.access(),Clock.systemUTC()); }
        @Bean ChatSubscriptionReady ready() { return new ChatSubscriptionReady(sessions(),beans); }
        @Bean LettuceConnectionFactory connection() { return new LettuceConnectionFactory("127.0.0.1",33616); }
        @Bean StringRedisTemplate redis() { return new StringRedisTemplate(connection()); }
        @Bean GroupChatRedisSubscriber subscriber(SimpMessagingTemplate template) { return new GroupChatRedisSubscriber(template,world.access(),sessions()); }
        @Bean RedisPubSubService legacy(SimpMessagingTemplate template) { return new RedisPubSubService(redis(),template); }
        @Bean RedisMessageListenerContainer listeners(GroupChatRedisSubscriber subscriber,RedisPubSubService legacy) { var container=new RedisMessageListenerContainer(); container.setConnectionFactory(connection());
            for(var channel:ChatEvents.Channel.values())container.addMessageListener(subscriber,new ChannelTopic(channel.redisName()));
            for(var channel:List.of("poke-notification","cheer-notification","focus-notification","group-timer-event"))container.addMessageListener(legacy,new PatternTopic(channel)); return container; }
        @Bean FilterRegistrationBean<CorsFilter> cors() { var config=new CorsConfiguration(); config.setAllowedOriginPatterns(List.of("http://127.0.0.1:*")); config.setAllowedMethods(List.of("GET","POST","PUT","OPTIONS")); config.setAllowedHeaders(List.of("*")); config.setAllowCredentials(true); var source=new UrlBasedCorsConfigurationSource(); source.registerCorsConfiguration("/**",config); var bean=new FilterRegistrationBean<>(new CorsFilter(source)); bean.setOrder(-20); return bean; }
        @Bean FilterRegistrationBean<ChatRequestOutcomeFilter> outcomes() { var bean=new FilterRegistrationBean<>(new ChatRequestOutcomeFilter());bean.setOrder(-10);return bean; }
        @Bean FilterRegistrationBean<GroupChatHttpFilter> auth() { var bean=new FilterRegistrationBean<>(new GroupChatHttpFilter(tokens(),world.access(),world.users(),JSON));bean.setOrder(0);return bean; }
        @Bean FilterRegistrationBean<SecurityContextHolderAwareRequestFilter> principal() throws Exception { var filter=new SecurityContextHolderAwareRequestFilter();filter.afterPropertiesSet();var bean=new FilterRegistrationBean<>(filter);bean.setOrder(1);return bean; }
        @Override public void registerStompEndpoints(StompEndpointRegistry registry) { registry.setPreserveReceiveOrder(true);registry.addEndpoint("/connect").setAllowedOriginPatterns("http://127.0.0.1:*").withSockJS(); }
        @Override public void configureMessageBroker(MessageBrokerRegistry registry) { registry.enableSimpleBroker("/topic");registry.setPreservePublishOrder(true); }
        @Override public void configureClientInboundChannel(ChannelRegistration channel) { channel.interceptors(inbound(),ready()); }
        @Override public void configureClientOutboundChannel(ChannelRegistration channel) { channel.interceptors(outbound()); }
    }

