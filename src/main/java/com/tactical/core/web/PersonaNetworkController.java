package com.tactical.core.web;

import com.tactical.core.api.ApiException;
import com.tactical.core.service.NetworkLog;
import com.tactical.core.service.PersonaNetwork;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The persona network on its own address: POST /api/network/chat answers one request through the
 * network without storing a conversation, and GET /api/network/state/{conversation} reads back the
 * summary, the last plan and the last handoffs. The conversation endpoints run the same network by
 * default, so this is the way in for a client that wants the trace and nothing else.
 */
@RestController
@RequestMapping("/api/network")
public class PersonaNetworkController {

    private final PersonaNetwork network;
    private final NetworkLog networkLog;

    /** Wires the network the endpoints answer from, and the trail it writes. */
    public PersonaNetworkController(PersonaNetwork network, NetworkLog networkLog) {
        this.network = network;
        this.networkLog = networkLog;
    }

    @PostMapping("/chat")
    /**
     * One turn: prompt or messages, an optional persona, model and the two bounds, the categories and
     * goals a manifest request is written for, and the tools it binds to single subtasks. endpoint
     * pins the turn to one host of the index - an id from GET /api/llm/endpoints - and without it the
     * turn runs on the fastest host the speed test found, never on a slow host just because it is the
     * active one. The answer comes back with the host it ran on, the plan, the tools it ran, every
     * handoff and the size of the context it was built from.
     */
    public Map<String, Object> chat(@RequestBody(required = false) Map<String, Object> request) {
        Map<String, Object> body = request == null ? Map.of() : request;
        List<Map<String, Object>> thread = turns(body.get("messages"));
        String prompt = PersonaNetwork.str(body.get("prompt"));
        if (!prompt.isEmpty()) {
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("role", "user");
            turn.put("content", prompt);
            thread.add(turn);
        }
        if (thread.isEmpty()) {
            throw new ApiException(400, "Send a prompt or the messages of the conversation");
        }
        PersonaNetwork.Result result = network.answer(PersonaNetwork.str(body.get("conversation")), thread,
                PersonaNetwork.str(body.get("persona")), PersonaNetwork.str(body.get("model")),
                number(body.get("budgetChars")), number(body.get("chunkChars")),
                PersonaNetwork.lists(body.get("categories")), PersonaNetwork.lists(body.get("goals")),
                PersonaNetwork.toolUses(body.get("tools")), PersonaNetwork.str(body.get("endpoint")));
        if (result == null) {
            throw new ApiException(400, "The last message is not the user's, so there is nothing to answer");
        }
        return PersonaNetwork.describe(result);
    }

    @GetMapping("/state/{conversation}")
    /** The state one conversation's network keeps: its summary, the last plan and the handoffs. */
    public Map<String, Object> state(@PathVariable String conversation) {
        return network.state(conversation);
    }

    @GetMapping("/log")
    /**
     * The trail of the network out of knowledge_network_log: one conversation, one kind of event or
     * one turn, newest first. Every turn is written as it runs - the request, each batch it was cut
     * into, the plan with the vital list, each persona's prompt and answer, the merge and the answer.
     */
    public Map<String, Object> log(@RequestParam(required = false) String conversation,
                                   @RequestParam(required = false) String kind,
                                   @RequestParam(required = false) String turn,
                                   @RequestParam(required = false) Integer limit) {
        return networkLog.read(conversation, kind, turn, limit);
    }

    /** The messages a body carries, as the network reads them. */
    private static List<Map<String, Object>> turns(Object raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String content = PersonaNetwork.str(row.get("content"));
            if (content.isEmpty()) {
                continue;
            }
            String role = PersonaNetwork.str(row.get("role"));
            Map<String, Object> turn = new LinkedHashMap<>();
            turn.put("role", role.isEmpty() ? "user" : role);
            turn.put("content", content);
            out.add(turn);
        }
        return out;
    }

    /** A bound sent in the body, or null so the configured one is used. */
    private static Integer number(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = PersonaNetwork.str(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
