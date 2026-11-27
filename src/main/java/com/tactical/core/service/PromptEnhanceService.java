package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.PromptRequest;
import com.tactical.core.api.Dtos.PromptResult;
import com.tactical.core.config.TacticalProperties;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Rewrites a rough prompt into one a model can act on: the role to take, the context it needs,
 * the constraints that matter and the format of the answer. It never answers the prompt it is
 * given, and it reports what it added, so a rewrite can be judged instead of trusted.
 */
@Service
public class PromptEnhanceService {

    /** The styles, in the order the sheet lists them: id to what it changes. */
    public static final Map<String, String> STYLES = styles();

    private static final String SYSTEM = """
            You rewrite prompts; you never answer them. Answer with one JSON object and nothing else:
            {"prompt":"the rewritten prompt","improvements":["what you added, one line each"]}
            Keep every fact the original carries, invent no names, numbers or sources, and never add
            an instruction about the subject the prompt is about.""";

    /** The instruction of /api/prompt/expand: a fragment in, a complete brief out. */
    private static final String EXPAND = "Rewrite the prompt as a complete brief a model can act "
            + "on first time: the role to take, the context and the material it needs, what to do "
            + "step by step, the constraints and the edge cases, and the exact format of the answer. "
            + "Keep the intent and every fact of the original, invent nothing, and turn a fragment "
            + "into a task a model can start on.";

    private final OllamaClient ollama;
    private final TacticalProperties props;
    private final ObjectMapper mapper;

    /** Wires the model client, the default model and the JSON reader. */
    public PromptEnhanceService(OllamaClient ollama, TacticalProperties props, ObjectMapper mapper) {
        this.ollama = ollama;
        this.props = props;
        this.mapper = mapper;
    }

    /** The five rewrite styles and what each one changes, in the order the menu shows them. */
    private static Map<String, String> styles() {
        Map<String, String> styles = new LinkedHashMap<>();
        styles.put("balanced", "Keeps the intent and the rough length; adds role, context, constraints and format");
        styles.put("concise", "Cuts the prompt to its essentials: one goal, one format, no preamble");
        styles.put("detailed", "Expands it into a full brief: role, context, steps, constraints and format");
        styles.put("technical", "Makes it precise: inputs, units, edge cases and the shape of the answer");
        styles.put("creative", "Opens the space: subject, mood, the constraints that matter, room to invent");
        return Collections.unmodifiableMap(styles);
    }

    /** The style sheet: each id and what it changes about the rewrite. */
    public List<Map<String, Object>> sheet() {
        List<Map<String, Object>> rows = new ArrayList<>();
        STYLES.forEach((id, description) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("style", id);
            row.put("description", description);
            rows.add(row);
        });
        return rows;
    }

    /**
     * One rewrite. The style defaults to balanced; an unknown style is refused with the list of
     * the five that exist, and a blank prompt is refused rather than sent to the model.
     */
    public PromptResult enhance(PromptRequest request) {
        String prompt = request == null ? null : request.prompt();
        if (prompt == null || prompt.isBlank()) {
            throw new ApiException(400, "Send the prompt to enhance");
        }
        String style = request.style() == null || request.style().isBlank()
                ? "balanced"
                : request.style().trim().toLowerCase(Locale.ROOT);
        if (!STYLES.containsKey(style)) {
            throw new ApiException(400, "Unknown style \"" + style + "\" - use " + String.join(", ", STYLES.keySet()));
        }
        String model = request.model() == null || request.model().isBlank()
                ? props.ollama().chatModel()
                : request.model();
        long started = System.currentTimeMillis();
        String answer = ollama.chat(messages(style, prompt, request.audience()), model, true);
        JsonNode json = parse(answer);
        String rewritten = json == null ? "" : json.path("prompt").asText("").trim();
        if (rewritten.isBlank()) {
            // Prose instead of JSON: the answer itself is the rewrite
            rewritten = answer.trim();
        }
        return new PromptResult(style, rewritten, values(json, "improvements"),
                model, System.currentTimeMillis() - started);
    }

    /**
     * One expansion: the shortest prompt a caller has, turned into a complete brief. It is the
     * detailed rewrite under its own name, so a client that only wants expansion names no style;
     * prompt is required, audience and model are optional, and a blank prompt is refused.
     */
    public PromptResult expand(PromptRequest request) {
        String prompt = request == null ? null : request.prompt();
        if (prompt == null || prompt.isBlank()) {
            throw new ApiException(400, "Send the prompt to expand");
        }
        String model = request.model() == null || request.model().isBlank()
                ? props.ollama().chatModel()
                : request.model();
        String instruction = EXPAND;
        if (request.audience() != null && !request.audience().isBlank()) {
            instruction = instruction + " The answer the prompt will produce is for "
                    + request.audience().trim() + ".";
        }
        long started = System.currentTimeMillis();
        String answer = ollama.chat(messagesWith(instruction, prompt), model, true);
        JsonNode json = parse(answer);
        String expanded = json == null ? "" : json.path("prompt").asText("").trim();
        if (expanded.isBlank()) {
            // Prose instead of JSON: the answer itself is the expansion
            expanded = answer.trim();
        }
        return new PromptResult("expanded", expanded, values(json, "improvements"),
                model, System.currentTimeMillis() - started);
    }

    /** The system directive plus the one instruction that makes the style. */
    private List<Map<String, String>> messages(String style, String prompt, String audience) {
        return messagesWith(instruction(style, audience), prompt);
    }

    /** The system directive plus one instruction already written, and the prompt as the user turn. */
    private List<Map<String, String>> messagesWith(String instruction, String prompt) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", SYSTEM + "\n\n" + instruction));
        messages.add(entry("user", prompt));
        return messages;
    }

    /** What the model is told to do, in the words of the style it was given. */
    private static String instruction(String style, String audience) {
        String base = switch (style) {
            case "concise" -> "Rewrite the prompt in as few words as it takes: the goal, the "
                    + "constraints that matter and the format of the answer. Drop everything else.";
            case "detailed" -> "Rewrite the prompt as a complete brief: the role to take, the "
                    + "context it needs, what to do step by step, the constraints, and the exact "
                    + "format of the answer.";
            case "technical" -> "Rewrite the prompt for an expert: name the inputs and their "
                    + "units, the edge cases to handle, the precision required, and the shape of "
                    + "the answer.";
            case "creative" -> "Rewrite the prompt as a creative brief: the subject, the mood and "
                    + "style, the constraints that matter, and the room left to invent.";
            default -> "Rewrite the prompt so a model can act on it first time: the role to take, "
                    + "the context it needs, the constraints that matter and the format of the "
                    + "answer, in about the length of the original.";
        };
        if (audience == null || audience.isBlank()) {
            return base;
        }
        return base + " The answer the prompt will produce is for " + audience.trim() + ".";
    }

    /** The JSON object inside the answer, or null when the model did not send one. */
    private JsonNode parse(String answer) {
        int start = answer.indexOf('{');
        int end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return mapper.readTree(answer.substring(start, end + 1));
        } catch (IOException error) {
            return null;
        }
    }

    /** One string array of the answer, empty when the field is missing or not an array. */
    private static List<String> values(JsonNode json, String field) {
        List<String> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        JsonNode node = json.path(field);
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = item.asText("").trim();
                if (!value.isBlank()) {
                    out.add(value);
                }
            }
        }
        return out;
    }

    /** One message in the OpenAI wire shape, built in order so the JSON stays readable. */
    private static Map<String, String> entry(String role, String content) {
        Map<String, String> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }
}
