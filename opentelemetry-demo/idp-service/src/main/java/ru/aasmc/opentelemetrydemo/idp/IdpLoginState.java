package ru.aasmc.opentelemetrydemo.idp;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Ограниченное состояние демо: в памяти остаются только хеши авторизационных кодов. */
@Component
class IdpLoginState {

    private static final int MAX_SESSIONS = 1_000;
    private static final int MAX_AUTHORIZATION_CODES = 1_000;

    private final Map<String, SessionState> sessions = new LinkedHashMap<>();
    private final Map<String, AuthorizationCodeState> authorizationCodes = new LinkedHashMap<>();

    synchronized void saveSession(String sessionId, SessionState session) {
        sessions.put(sessionId, session);
        evictEldest(sessions, MAX_SESSIONS);
    }

    synchronized @Nullable SessionState session(String sessionId) {
        return sessions.get(sessionId);
    }

    synchronized void removeSession(String sessionId) {
        sessions.remove(sessionId);
    }

    synchronized void saveAuthorizationCode(String codeHash, AuthorizationCodeState state) {
        authorizationCodes.put(codeHash, state);
        evictEldest(authorizationCodes, MAX_AUTHORIZATION_CODES);
    }

    synchronized @Nullable AuthorizationCodeState consumeAuthorizationCode(String codeHash, String clientId) {
        AuthorizationCodeState state = authorizationCodes.get(codeHash);
        if (state == null || !state.clientId().equals(clientId)) {
            return null;
        }
        authorizationCodes.remove(codeHash);
        return state;
    }

    private static void evictEldest(Map<String, ?> state, int maximumSize) {
        Iterator<?> iterator = state.keySet().iterator();
        while (state.size() > maximumSize && iterator.hasNext()) {
            iterator.next();
            iterator.remove();
        }
    }

    static final class SessionState {
        private final String userId;
        private final String clientId;
        private final Object monitor = new Object();

        SessionState(String userId, String clientId) {
            this.userId = userId;
            this.clientId = clientId;
        }

        String userId() {
            return userId;
        }

        String clientId() {
            return clientId;
        }

        Object monitor() {
            return monitor;
        }
    }

    record AuthorizationCodeState(String userId, String clientId) {}
}
