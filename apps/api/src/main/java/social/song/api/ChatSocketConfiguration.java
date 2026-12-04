package social.song.api;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Arrays;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
class ChatSocketConfiguration implements WebSocketConfigurer {
    private final ChatSocket socket;
    private final String url;
    private final String[] origins;

    ChatSocketConfiguration(ChatSocket socket, @Value("${song.chat-websocket-url}") String url,
                            @Value("${song.chat-websocket-origins}") String origins) {
        this.socket = socket;
        this.url = url.strip();
        this.origins = Arrays.stream(origins.split(",")).map(String::strip).filter(value -> !value.isEmpty()).toArray(String[]::new);
        if (!this.url.isEmpty()) {
            URI endpoint = URI.create(this.url);
            if (endpoint.getHost() == null || (!"ws".equals(endpoint.getScheme()) && !"wss".equals(endpoint.getScheme()))
                    || this.origins.length == 0 || Arrays.stream(this.origins).anyMatch(origin -> origin.contains("*"))) {
                throw new IllegalArgumentException("CHAT_WEBSOCKET_URL requires a ws/wss endpoint and exact allowed origins.");
            }
        }
    }

    @Bean(defaultCandidate = false)
    static ThreadPoolTaskExecutor chatNotifications() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("chat-notify-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(512);
        return executor;
    }

    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        if (url.isEmpty()) return;
        registry.addHandler(socket, "/ws/messages").setAllowedOrigins(origins).addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                           WebSocketHandler handler, Map<String, Object> attributes) {
                if (!Arrays.asList(origins).contains(request.getHeaders().getOrigin())) {
                    response.setStatusCode(HttpStatus.FORBIDDEN);
                    return false;
                }
                var protocols = request.getHeaders().getValuesAsList("Sec-WebSocket-Protocol");
                if (protocols.contains(ChatSocket.PROTOCOL)) {
                    String token = protocols.stream().filter(value -> value.startsWith(ChatSocket.TICKET_PREFIX))
                            .map(value -> value.substring(ChatSocket.TICKET_PREFIX.length())).findFirst().orElse("");
                    var grant = socket.consume(token);
                    if (grant != null) {
                        attributes.put(ChatSocket.GRANT, grant);
                        return true;
                    }
                }
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                return false;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler handler, Exception error) {
                // Tickets are consumed before accepting the upgrade.
            }
        });
    }

    record Ticket(String url, String token) {}

    @RestController
    static class TicketEndpoint {
        private final ChatSocketConfiguration configuration;
        private final ChatSocket socket;

        TicketEndpoint(ChatSocketConfiguration configuration, ChatSocket socket) {
            this.configuration = configuration;
            this.socket = socket;
        }

        @PostMapping("/api/v1/auth/chat-ticket")
        ResponseEntity<Ticket> issue(Authentication auth, HttpServletRequest request) {
            var user = SocialService.requireUser(SocialService.viewer(auth));
            if (configuration.url.isEmpty()) return ResponseEntity.noContent().build();
            var session = request.getSession(false);
            if (session == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            return ResponseEntity.ok().header("Cache-Control", "no-store")
                    .body(new Ticket(configuration.url, socket.issue(user, session.getId())));
        }
    }
}
