package com.tactical.core.web;

import com.tactical.core.api.Dtos.ConversationRequest;
import com.tactical.core.api.Dtos.ConversationTurn;
import com.tactical.core.service.ConversationChat;
import com.tactical.core.service.ConversationService;
import com.tactical.core.service.PersonaNetwork;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Conversations in the OpenAI shape: POST creates, GET reads one or lists them, POST with an id
 * updates it, DELETE removes it. Every answer carries id, object, created_at in epoch seconds,
 * metadata and messages; a missing id is a 404 in OpenAI's error envelope rather than the flat
 * error the rest of the API uses.
 */
@RestController
@RequestMapping("/api/chat/conversation")
public class ConversationController {

    private final ConversationService conversations;
    private final ConversationChat chat;
    private final PersonaNetwork network;
    private final boolean networkByDefault;

    /**
     * Wires the store, the single voice a turn is answered by when the network is off, and the
     * persona network that answers it otherwise. tactical.network.enabled=false turns the network
     * back off for every conversation.
     */
    public ConversationController(ConversationService conversations, ConversationChat chat,
                                  PersonaNetwork network, Environment env) {
        this.conversations = conversations;
        this.chat = chat;
        this.network = network;
        this.networkByDefault = env.getProperty("tactical.network.enabled", Boolean.class, Boolean.TRUE);
    }

    @PostMapping
    /**
     * Creates a conversation; metadata, messages and the persona are all optional. A body that
     * ends on a user message is answered by the persona it names, or by the persona routed from
     * that message, and the answer comes back as the last turn.
     */
    public Map<String, Object> create(@RequestBody(required = false) ConversationRequest request) {
        ConversationRequest body = request == null ? empty() : request;
        List<Map<String, Object>> messages = turns(body.messages());
        String id = ConversationService.newId();
        Map<String, Object> trace = new LinkedHashMap<>();
        Map<String, Object> conversation = conversations.create(body.metadata(), messages,
                reply(id, body, messages, answered(body), trace), id);
        if (!trace.isEmpty()) {
            conversation.put("network", trace);
        }
        return conversation;
    }

    @GetMapping
    /** The newest conversations first, wrapped in the list envelope. */
    public Map<String, Object> list(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        List<Map<String, Object>> data = conversations.list(limit);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("object", "list");
        response.put("data", data);
        response.put("first_id", data.isEmpty() ? null : data.get(0).get("id"));
        response.put("last_id", data.isEmpty() ? null : data.get(data.size() - 1).get("id"));
        response.put("has_more", false);
        return response;
    }

    @GetMapping("/{id}")
    /** One conversation, or 404 in the OpenAI error envelope. */
    public ResponseEntity<Map<String, Object>> retrieve(@PathVariable String id) {
        return conversations.find(id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> missing(id));
    }

    @PostMapping("/{id}")
    /**
     * Grows the conversation: the turns the body carries are appended after the ones already
     * stored, and when the last of them is the user's it is answered in the voice the conversation
     * already has. A follow-up therefore sends the new turn alone, never the whole thread again,
     * and the model reads the whole exchange before it answers.
     */
    public ResponseEntity<Map<String, Object>> update(@PathVariable String id,
                                                      @RequestBody(required = false) ConversationRequest request) {
        Map<String, Object> stored = conversations.find(id).orElse(null);
        if (stored == null) {
            return missing(id);
        }
        ConversationRequest body = request == null ? empty() : request;
        List<Map<String, Object>> messages = turns(body.messages());
        List<Map<String, Object>> thread = new ArrayList<>(ConversationService.thread(stored));
        if (messages != null) {
            thread.addAll(messages);
        }
        Map<String, Object> trace = new LinkedHashMap<>();
        return conversations.update(id, body.metadata(), messages,
                        reply(id, body, thread, answered(body) && messages != null && !messages.isEmpty(), trace))
                .map(conversation -> {
                    if (!trace.isEmpty()) {
                        conversation.put("network", trace);
                    }
                    return ResponseEntity.ok(conversation);
                })
                .orElseGet(() -> missing(id));
    }

    /**
     * The answer to the last user turn: the persona network by default, so a request no single
     * context window holds is still answered, and the single voice when the body turns the network
     * off with network=false. The trace of a network turn is handed back to the caller to add to
     * the response, never written into the messages.
     */
    private ConversationChat.Reply reply(String id, ConversationRequest body, List<Map<String, Object>> messages,
                                         boolean enabled, Map<String, Object> trace) {
        if (!enabled) {
            return null;
        }
        if (networkByDefault || Boolean.TRUE.equals(body.network())) {
            PersonaNetwork.Result result = network.answer(id, messages, body.persona(), body.model(), null,
                    null, null, null, null, null);
            if (result != null) {
                trace.putAll(PersonaNetwork.describe(result));
                return new ConversationChat.Reply(result.persona(), result.personaName(), result.reason(),
                        result.answer(), result.model());
            }
        }
        return chat.reply(body.persona(), messages, body.model(), enabled);
    }

    @DeleteMapping("/{id}")
    /** Deletes a conversation and reports the id with deleted true, as OpenAI does. */
    public ResponseEntity<Map<String, Object>> delete(@PathVariable String id) {
        if (!conversations.delete(id)) {
            return missing(id);
        }
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("id", id);
        response.put("object", "conversation.deleted");
        response.put("deleted", true);
        return ResponseEntity.ok(response);
    }

    /** The turns a body carries, as the store keeps them; null means the body named none. */
    private List<Map<String, Object>> turns(List<ConversationTurn> messages) {
        if (messages == null) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (ConversationTurn message : messages) {
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("role", message.role());
            turn.put("content", message.content());
            out.add(turn);
        }
        return out;
    }

    /** An empty body, so a call that sends none reads like one that sent no fields. */
    private static ConversationRequest empty() {
        return new ConversationRequest(null, null, null, null, null, null);
    }

    /** Whether the last user turn is answered: on unless the body turns it off with reply=false. */
    private static boolean answered(ConversationRequest body) {
        return body.reply() == null || body.reply();
    }

    /** OpenAI's error envelope: message, type, parameter and a stable code. */
    private ResponseEntity<Map<String, Object>> missing(String id) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", "No conversation found with id '" + id + "'.");
        error.put("type", "invalid_request_error");
        error.put("param", "id");
        error.put("code", "conversation_not_found");
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("error", error);
        return ResponseEntity.status(404).body(response);
    }
}
