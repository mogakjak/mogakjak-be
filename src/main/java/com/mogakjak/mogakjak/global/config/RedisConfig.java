package com.mogakjak.mogakjak.global.config;

import com.mogakjak.mogakjak.global.property.RedisProperty;
import com.mogakjak.mogakjak.global.websocket.service.RedisPubSubService;
import com.mogakjak.mogakjak.domain.chat.realtime.ChatEvents;
import com.mogakjak.mogakjak.domain.chat.realtime.GroupChatRedisSubscriber;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;
import org.springframework.data.redis.repository.configuration.EnableRedisRepositories;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

@Configuration
@RequiredArgsConstructor
@EnableRedisRepositories(
        basePackages = "com.mogakjak.mogakjak",
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*\\.repository\\..*Redis.*")
)
public class RedisConfig {

    private final RedisProperty redisProperty;

    @Bean
    public RedisConfiguration redisConfiguration() {

        RedisStandaloneConfiguration redisStandaloneConfiguration = new RedisStandaloneConfiguration();
        redisStandaloneConfiguration.setHostName(redisProperty.getHost());
        redisStandaloneConfiguration.setPort(redisProperty.getPort());
        redisStandaloneConfiguration.setDatabase(redisProperty.getDatabase());

        return redisStandaloneConfiguration;
    }

    @Bean
    public RedisConnectionFactory connectionFactory() {

        return new LettuceConnectionFactory(redisConfiguration());
    }

    @Bean(name = "redisTemplate")
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        template.setKeySerializer(new StringRedisSerializer());
        template.setValueSerializer(new GenericJackson2JsonRedisSerializer());
        return template;
    }

    //    연결기본객체
    @Bean
    @Qualifier("chatPubSub")
    public RedisConnectionFactory chatPubSubFactory(){
        RedisStandaloneConfiguration configuration = new RedisStandaloneConfiguration();
        configuration.setHostName(redisProperty.getHost());
        configuration.setPort(redisProperty.getPort());
//        redis pub/sub에서는 특정 데이터베이스에 의존적이지 않음.
//        configuration.setDatabase(0);
        return new LettuceConnectionFactory(configuration);
    }

    //    publish객체
    @Bean
    @Qualifier("chatPubSub")
//    일반적으로 RedisTemplate<key데이터타입, value데이터타입>을 사용
    public StringRedisTemplate stringRedisTemplate(@Qualifier("chatPubSub") RedisConnectionFactory redisConnectionFactory){
        return  new StringRedisTemplate(redisConnectionFactory);
    }

    //    subscribe객체
    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            @Qualifier("chatPubSub") RedisConnectionFactory redisConnectionFactory,
            MessageListenerAdapter messageListenerAdapter,
            GroupChatRedisSubscriber chatSubscriber
    ){
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redisConnectionFactory);
               container.addMessageListener(messageListenerAdapter, new PatternTopic("chat"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("focus-notification"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("group-member-status"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("official-lounge-presence"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("timer-completion"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("poke-notification"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("cheer-notification"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("invitation-notification"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("invitation-response"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("group-timer-event"));
               container.addMessageListener(messageListenerAdapter, new PatternTopic("user-active-status"));
        for (var channel : ChatEvents.Channel.values()) container.addMessageListener(chatSubscriber, new PatternTopic(channel.redisName()));
        return container;
    }

    //    redis에서 수신된 메시지를 처리하는 객체 생성
    @Bean
    public MessageListenerAdapter messageListenerAdapter(RedisPubSubService redisPubSubService){
//        RedisPubSubService의 특정 메서드가 수신된 메시지를 처리할수 있도록 지정
        return new MessageListenerAdapter(redisPubSubService, "onMessage");

    }

}
