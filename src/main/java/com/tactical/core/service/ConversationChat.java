package com.tactical.core.service;

import com.tactical.core.api.Dtos.Persona;
import com.tactical.core.config.TacticalProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * The voice of a conversation turn: the persona the body names, or the persona the last user
 * message is routed to, and the answer that voice gives to the whole thread. Routing reads the
 * persona index /api/personas/route reads first, so it costs one embedding instead of a
 * completion; the configured default persona answers when the index matches nothing.
 */
@Service
public class ConversationChat {

    /** One answered turn: the persona, its name, why that one, the answer and the model used. */
    public record Reply(String persona, String personaName, String reason, String answer, String model) {
    }

    private final OllamaClient ollama;
    private final PersonaService personas;
    private final PersonaIndexer index;
    private final TacticalProperties props;

    /** Wires the model client, the registry, the persona index and the default model. */
    public ConversationChat(OllamaClient ollama, PersonaService personas, PersonaIndexer index,
                            TacticalProperties props) {
        this.ollama = ollama;
        this.personas = personas;
        this.index = index;
        this.props = props;
    }

    /**
     * The reply to the last turn of a conversation, or null when reply is off or the last turn is
     * not the user's. A persona named in the body answers as it is and an unknown one is refused;
     * without one the last message picks the voice, and the whole thread is what gets answered.
     */
    public Reply reply(String explicit, List<Map<String, Object>> messages, String model, boolean enabled) {
        if (!enabled) {
            return null;
        }
        String prompt = lastUser(messages);
        if (prompt == null) {
            return null;
        }
        String chosenModel = model == null || model.isBlank() ? ollama.chatModel() : model;
        Persona persona;
        String reason;
        if (explicit != null && !explicit.isBlank()) {
            persona = personas.require(explicit);
            reason = "named in the request";
        } else {
            PersonaIndexer.Match nearest = nearest(prompt);
            persona = nearest == null ? personas.defaultPersona() : personas.find(nearest.id());
            if (persona == null) {
                reason = "no persona matched the message";
            } else if (nearest == null) {
                reason = "the configured default persona";
            } else {
                reason = "closest by vector similarity to " + persona.name() + " ("
                        + String.format("%.2f", nearest.score()) + ")";
            }
        }
        String answer = ollama.chat(turns(messages, persona), chosenModel, false);
        return new Reply(persona == null ? null : persona.id(),
                persona == null ? null : persona.name(), reason, answer, chosenModel);
    }

    /** The nearest persona the index holds for this text, or null when it holds no vector. */
    private PersonaIndexer.Match nearest(String prompt) {
        List<PersonaIndexer.Match> matches = index.nearest(prompt, 1);
        return matches.isEmpty() ? null : matches.get(0);
    }

    /** The text of the last turn, when that turn is the user's. */
    private static String lastUser(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        Map<String, Object> last = messages.get(messages.size() - 1);
        Object role = last.get("role");
        if (role != null && !"user".equals(String.valueOf(role))) {
            return null;
        }
        Object content = last.get("content");
        String text = content == null ? "" : String.valueOf(content).trim();
        return text.isEmpty() ? null : text;
    }

    /**
     * The stored turns as the model takes them, with the persona's instructions element in front
     * as the system message when one frames the answer, so the whole exchange is answered in one
     * voice exactly as that voice was written.
     */
    private static List<Map<String, String>> turns(List<Map<String, Object>> messages, Persona persona) {
        List<Map<String, String>> out = new ArrayList<>();
        String instruction = instruction(persona);
        if (!instruction.isBlank()) {
            Map<String, String> directive = new LinkedHashMap<>();
            directive.put("role", "system");
            directive.put("content", instruction);
            out.add(directive);
        }
        if (messages != null) {
            for (Map<String, Object> message : messages) {
                Object content = message.get("content");
                if (content == null || String.valueOf(content).isBlank()) {
                    continue;
                }
                Object role = message.get("role");
                Map<String, String> turn = new LinkedHashMap<>();
                turn.put("role", role == null || String.valueOf(role).isBlank() ? "user" : String.valueOf(role));
                turn.put("content", String.valueOf(content));
                out.add(turn);
            }
        }
        return out;
    }

    /**
     * The persona's instructions element, sent as the system message exactly as it was imported.
     * A persona that carries none is described from its other fields instead, so every persona
     * still frames the turn with a system message.
     */
    private static String instruction(Persona persona) {
        if (persona == null) {
            return "";
        }
        String instructions = persona.instructions();
        if (instructions != null && !instructions.isBlank()) {
            return instructions;
        }
        return persona.systemPrompt() == null ? "" : persona.systemPrompt();
    }
}
