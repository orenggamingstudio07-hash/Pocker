package com.poker.config;

import com.poker.security.GeoComplianceService;
import com.poker.websocket.JwtStompChannelInterceptor;
import com.poker.websocket.GameSocketConnections;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtStompChannelInterceptor jwtStompChannelInterceptor;
    private final String[] origins;
    private final GameSocketConnections connections;
    private final GeoComplianceService geoComplianceService;

    public WebSocketConfig(JwtStompChannelInterceptor jwtStompChannelInterceptor, GameSocketConnections connections,
                           @Value("${POKER_ALLOWED_ORIGINS:}") String configured, Environment environment) {
        this(jwtStompChannelInterceptor, connections, configured, environment, null);
    }

    @Autowired
    public WebSocketConfig(JwtStompChannelInterceptor jwtStompChannelInterceptor, GameSocketConnections connections,
                           @Value("${POKER_ALLOWED_ORIGINS:}") String configured, Environment environment,
                           GeoComplianceService geoComplianceService) {
        this.jwtStompChannelInterceptor = jwtStompChannelInterceptor;
        this.origins = AllowedOrigins.resolve(configured, environment);
        this.connections = connections;
        this.geoComplianceService = geoComplianceService;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        var endpoint = registry.addEndpoint("/ws").setAllowedOriginPatterns(origins);
        if (geoComplianceService != null) {
            endpoint.addInterceptors(new HandshakeInterceptor() {
                @Override
                public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                               WebSocketHandler wsHandler, Map<String, Object> attributes) {
                    if (request instanceof ServletServerHttpRequest servletRequest) {
                        try {
                            geoComplianceService.checkRequest(servletRequest.getServletRequest());
                        } catch (RuntimeException ex) {
                            response.setStatusCode(HttpStatus.FORBIDDEN);
                            return false;
                        }
                    }
                    return true;
                }

                @Override
                public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                           WebSocketHandler wsHandler, Exception exception) {
                }
            });
        }
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {5_000, 5_000})
                .setTaskScheduler(heartbeatScheduler());
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(jwtStompChannelInterceptor);
        registration.taskExecutor()
                .corePoolSize(8)
                .maxPoolSize(32)
                .queueCapacity(5_000);
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.taskExecutor()
                .corePoolSize(8)
                .maxPoolSize(32)
                .queueCapacity(10_000);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(16 * 1024)
                .setSendBufferSizeLimit(1024 * 1024)
                .setSendTimeLimit(15 * 1000)
                .addDecoratorFactory(handler -> new WebSocketHandlerDecorator(handler) {
                    @Override
                    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                        connections.opened(session);
                        try { super.afterConnectionEstablished(session); }
                        catch (Exception failure) { connections.closed(session.getId()); throw failure; }
                    }

                    @Override
                    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                        connections.closed(session.getId());
                        super.afterConnectionClosed(session, status);
                    }
                });
    }

    private static TaskScheduler heartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("ws-heartbeat-");
        scheduler.initialize();
        return scheduler;
    }
}
