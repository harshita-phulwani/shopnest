package com.shopnest.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopnest.common.Ids;
import com.shopnest.common.Json;
import com.shopnest.refund.QuoteService.Customer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Binds each turn to the signed-in customer and keeps conversation state between turns. Only typed
 * selections are stored. What the customer wrote is passed on once and then forgotten.
 */
public class ChatService {
    private static final int MAX_MODEL_CALLS = 12;
    private static final int MAX_STATE_CHARS = 2_000;

    private final JdbcTemplate db;
    private final PrincipalTokens tokens;
    private final ChatbotClient chatbot;

    public ChatService(JdbcTemplate db, PrincipalTokens tokens, ChatbotClient chatbot) {
        this.db = db;
        this.tokens = tokens;
        this.chatbot = chatbot;
    }

    public static final class StaleConversation extends RuntimeException {}

    public record Reply(String conversationId, long version, List<JsonNode> messages, JsonNode ui, String locale,
                        boolean fallback) {}

    private record Stored(long version, String turnId, int modelCalls, String state) {}

    public Reply turn(Customer customer, String conversationId, long version, String turnId, String locale, String text,
                      Map<String, Object> event) {
        String id = conversationId;
        if (id == null) {
            id = Ids.next("S");
            db.update("INSERT INTO conversation (id, customer_id, session_id) VALUES (?, ?, ?)", id, customer.id(), customer.sessionId());
        }
        List<Stored> found = db.query("""
                SELECT version, turn_id, model_calls, state::text AS state FROM conversation
                 WHERE id = ? AND customer_id = ? AND session_id = ?""",
                (rs, i) -> new Stored(rs.getLong("version"), rs.getString("turn_id"), rs.getInt("model_calls"), rs.getString("state")),
                id, customer.id(), customer.sessionId());
        if (found.isEmpty() || found.get(0).version() != version || turnId.equals(found.get(0).turnId())) {
            throw new StaleConversation();
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("locale", locale);
        payload.put("state", Json.read(found.get(0).state(), JsonNode.class));
        payload.put("model_allowed", found.get(0).modelCalls() < MAX_MODEL_CALLS);
        if (text != null) {
            payload.put("text", text);
        }
        if (event != null) {
            payload.put("event", event);
        }
        Optional<JsonNode> answer = chatbot.turn(tokens.mint(customer), payload);
        String state = answer.map(a -> a.path("state").toString()).orElse(found.get(0).state());
        if (state.length() > MAX_STATE_CHARS || !state.startsWith("{")) {
            state = "{}";
        }
        int calls = answer.map(a -> a.path("model_called").asBoolean(false) ? 1 : 0).orElse(0);
        // Two replies racing for the same turn: only the first is kept.
        int saved = db.update("""
                UPDATE conversation SET version = version + 1, turn_id = ?, model_calls = model_calls + ?, state = ?::jsonb,
                       updated_at = now() WHERE id = ? AND version = ?""", turnId, calls, state, id, version);
        if (saved == 0) {
            throw new StaleConversation();
        }
        if (answer.isEmpty()) {
            return new Reply(id, version + 1, List.of(), null, locale, true);
        }
        List<JsonNode> messages = new java.util.ArrayList<>();
        answer.get().path("messages").forEach(messages::add);
        JsonNode ui = answer.get().get("ui");
        return new Reply(id, version + 1, messages, ui == null || ui.isNull() ? null : ui,
                answer.get().path("locale").asText(locale), false);
    }
}
