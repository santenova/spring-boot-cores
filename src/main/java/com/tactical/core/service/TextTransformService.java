package com.tactical.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.TextRequest;
import com.tactical.core.api.Dtos.TextResult;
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
 * The four writing passes, each one prompt over the same chat client: correct, translate,
 * improve, variation. The model is asked for a JSON answer carrying the result, any
 * alternatives and its notes; when a local model answers in prose instead, that prose becomes
 * the result, so a transform never fails because the format was ignored.
 */
@Service
public class TextTransformService {

    /** The modes, in the order the sheet lists them: id to what it does. */
    public static final Map<String, String> MODES = modes();

    /** Variation returns the first rewrite as the result, so this caps the alternatives. */
    private static final int MAX_ALTERNATIVES = 5;

    private static final String SYSTEM = """
            You are a precise text editor. Answer with one JSON object and nothing else:
            {"result":"the transformed text","alternatives":["..."],"notes":["..."]}
            All three fields are required; use an empty array where nothing applies. Never add
            facts that are not in the text, and never explain your work outside the JSON.""";

    private final OllamaClient ollama;
    private final TacticalProperties props;
    private final ObjectMapper mapper;

    /** Wires the model client, the default model and the JSON reader. */
    public TextTransformService(OllamaClient ollama, TacticalProperties props, ObjectMapper mapper) {
        this.ollama = ollama;
        this.props = props;
        this.mapper = mapper;
    }

    /** The four passes and what each one does, in the order the menu shows them. */
    private static Map<String, String> modes() {
        Map<String, String> modes = new LinkedHashMap<>();
        modes.put("correct", "Fix spelling, grammar and punctuation, changing nothing else");
        modes.put("translate", "Translate into the target language, keeping names and numbers");
        modes.put("improve", "Sharpen clarity and flow without adding facts");
        modes.put("variation", "Rewrite the same text several ways, in a given tone");
        return Collections.unmodifiableMap(modes);
    }

    /** The mode sheet: each id, what it does, and whether it needs a target language. */
    public List<Map<String, Object>> sheet() {
        List<Map<String, Object>> rows = new ArrayList<>();
        MODES.forEach((id, description) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mode", id);
            row.put("description", description);
            row.put("needsTarget", "translate".equals(id));
            rows.add(row);
        });
        return rows;
    }

    /**
     * One transform. The mode defaults to correct; translate refuses a body with no target
     * rather than guessing a language, and an unknown mode is refused with the list of the
     * four that exist.
     */
    public TextResult transform(TextRequest request) {
        String text = request == null ? null : request.text();
        if (text == null || text.isBlank()) {
            throw new ApiException(400, "Send the text to transform");
        }
        String mode = request.mode() == null || request.mode().isBlank()
                ? "correct"
                : request.mode().trim().toLowerCase(Locale.ROOT);
        if (!MODES.containsKey(mode)) {
            throw new ApiException(400, "Unknown mode \"" + mode + "\" - use " + String.join(", ", MODES.keySet()));
        }
        String target = request.target() == null ? "" : request.target().trim();
        if ("translate".equals(mode) && target.isBlank()) {
            throw new ApiException(400, "translate needs a target language, e.g. "
                    + "{\"text\":\"...\",\"mode\":\"translate\",\"target\":\"German\"}");
        }
        int count = request.count() == null ? 3 : Math.max(1, Math.min(request.count(), MAX_ALTERNATIVES));
        String model = request.model() == null || request.model().isBlank()
                ? props.ollama().chatModel()
                : request.model();
        long started = System.currentTimeMillis();
        String answer = ollama.chat(messages(mode, text, target, request.tone(), count), model, true);
        JsonNode json = parse(answer);
        String result = json == null ? "" : json.path("result").asText("").trim();
        if (result.isBlank()) {
            // Prose instead of JSON: the answer itself is the transform
            result = answer.trim();
        }
        return new TextResult(mode, result, values(json, "alternatives"), values(json, "notes"),
                model, System.currentTimeMillis() - started);
    }

    /** The system directive plus the one instruction that makes the mode. */
    private List<Map<String, String>> messages(String mode, String text, String target, String tone, int count) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", SYSTEM + "\n\n" + instruction(mode, target, tone, count)));
        messages.add(entry("user", text));
        return messages;
    }

    /** What the model is told to do, in the words of the mode it was given. */
    private static String instruction(String mode, String target, String tone, int count) {
        return switch (mode) {
            case "correct" -> "Correct spelling, grammar, punctuation and agreement. Keep the "
                    + "meaning, the tone, the language and the formatting exactly as they are. "
                    + "Put one short line per correction in notes.";
            case "translate" -> "Translate the text into " + target + ". Keep names, numbers, "
                    + "units and formatting. Put the terms you deliberately left untranslated in notes.";
            case "improve" -> "Improve clarity, flow and word choice without adding or removing "
                    + "facts. Keep the author's voice. Put what you changed, and why, in notes.";
            default -> "Write " + count + " variations of the text"
                    + (tone == null || tone.isBlank() ? "" : " in a " + tone + " tone")
                    + ", each carrying the same meaning and the same facts. Put the first "
                    + "variation in result and the others in alternatives.";
        };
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
