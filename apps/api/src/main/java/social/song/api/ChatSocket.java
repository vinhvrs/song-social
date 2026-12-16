package social.song.api;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.session.SessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.SubProtocolCapable;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
class ChatSocket extends TextWebSocketHandler implements SubProtocolCapable {
    static final String PROTOCOL = "song-social.v1";
    static final String TICKET_PREFIX = "ticket.";
    static final String GRANT = "song.chat.grant";
    private static final TextMessage READY = new TextMessage("ready");
    private static final TextMessage CHANGE = new TextMessage("messages.changed");
    private static final TextMessage PONG = new TextMessage("pong");
    private static final int MAX_PENDING_TICKETS = 4096;

    record MessageCommitted(UUID sender, UUID recipient) {}
    record Grant(UUID user, String sessionId, Instant expiresAt) {}

    private final SessionRepository<?> sessions;
    private final TaskExecutor notifications;
    private final ConcurrentHashMap<String, Grant> tickets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, WebSocketSession>> sockets = new ConcurrentHashMap<>();

    ChatSocket(SessionRepository<?> sessions, @Qualifier("chatNotifications") TaskExecutor notifications) {
        this.sessions = sessions;
        this.notifications = notifications;
    }

    synchronized String issue(UUID user, String sessionId) {
        Instant now = Instant.now();
        tickets.values().removeIf(grant -> !grant.expiresAt().isAfter(now));
        if (tickets.size() >= MAX_PENDING_TICKETS)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Hiện chưa thể mở kết nối tin nhắn.");
        String token = UUID.randomUUID().toString();
        tickets.put(token, new Grant(user, sessionId, now.plusSeconds(30)));
        return token;
    }

    Grant consume(String token) {
        Grant grant = tickets.remove(token);
        return grant != null && grant.expiresAt().isAfter(Instant.now()) && sessionValid(grant) ? grant : null;
    }

    @Override public List<String> getSubProtocols() {
        return List.of(PROTOCOL);
    }

    @Override public void afterConnectionEstablished(WebSocketSession session) {
        Grant grant = (Grant) session.getAttributes().get(GRANT);
        session.setTextMessageSizeLimit(64);
        var socket = new ConcurrentWebSocketSessionDecorator(session, 1000, 2048);
        sockets.compute(grant.user(), (user, current) -> {
            var connections = current == null ? new ConcurrentHashMap<String, WebSocketSession>() : current;
            connections.put(session.getId(), socket);
            return connections;
        });
        send(socket, READY);
    }

    @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        remove(session);
    }

    @Override public void handleTransportError(WebSocketSession session, Throwable error) {
        disconnect(session, CloseStatus.SERVER_ERROR);
    }

    @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Grant grant = (Grant) session.getAttributes().get(GRANT);
        var connections = sockets.get(grant.user());
        var socket = connections == null ? null : connections.get(session.getId());
        if (socket != null && "ping".equals(message.getPayload())) send(socket, PONG);
    }

    @TransactionalEventListener
    void afterCommit(MessageCommitted event) {
        try {
            notifications.execute(() -> {
                notifyUser(event.sender());
                notifyUser(event.recipient());
            });
        } catch (TaskRejectedException ignored) {
            // Periodic HTTP reconciliation will recover updates during a burst.
        }
    }

    private void notifyUser(UUID user) {
        var connections = sockets.get(user);
        if (connections != null) connections.values().forEach(socket -> send(socket, CHANGE));
    }

    private boolean sessionValid(Grant grant) {
        return sessions.findById(grant.sessionId()) != null;
    }

    private void send(WebSocketSession socket, TextMessage event) {
        try {
            Grant grant = (Grant) socket.getAttributes().get(GRANT);
            if (!sessionValid(grant)) {
                disconnect(socket, CloseStatus.POLICY_VIOLATION);
            } else if (socket.isOpen()) {
                socket.sendMessage(event);
            } else {
                remove(socket);
            }
        } catch (IOException | RuntimeException error) {
            // HTTP persistence has committed. A disconnected device will catch up via HTTP.
            LoggerFactory.getLogger(ChatSocket.class).debug("Could not notify a chat connection", error);
            disconnect(socket, CloseStatus.SERVER_ERROR);
        }
    }

    private void disconnect(WebSocketSession socket, CloseStatus status) {
        remove(socket);
        try {
            socket.close(status);
        } catch (IOException | RuntimeException ignored) {
            // Connection is already absent from the recipient registry.
        }
    }

    private void remove(WebSocketSession session) {
        Grant grant = (Grant) session.getAttributes().get(GRANT);
        if (grant != null) sockets.computeIfPresent(grant.user(), (user, connections) -> {
            connections.remove(session.getId());
            return connections.isEmpty() ? null : connections;
        });
    }
}
