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
 * The four writing modes, each one prompt over the same chat client: correct, translate,
 * improve, variation. A mode carries named passes - a grammar fix, a bias check, a
 * transcreation, an SEO pass, an audience rewrite and the rest - so one endpoint covers every
 * edit a writing tool needs. The model is asked for a JSON answer carrying the result, any
 * alternatives and its notes; when a local model answers in prose instead, that prose becomes
 * the result, so a transform never fails because the format was ignored.
 */
@Service
public class TextTransformService {

    /** The modes, in the order the sheet lists them: id to what it does. */
    public static final Map<String, String> MODES = modes();

    /** Every named pass of every mode, in menu order; the first pass of a mode is its default. */
    public static final Map<String, List<Focus>> FOCUSES = focuses();

    /** One named pass inside a mode: what it does, what it needs from the body, and its prompt. */
    public record Focus(String id, String label, String what, String needs, String instruction) {
    }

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

    /** The four modes and what each one does, in the order the menu shows them. */
    private static Map<String, String> modes() {
        Map<String, String> modes = new LinkedHashMap<>();
        modes.put("correct", "Fix the text: grammar, consistency, formatting, clarity or bias");
        modes.put("translate", "Translate it word for word, or transcreate it for the same effect");
        modes.put("improve", "Cut, expand, smooth, sharpen the words, or weave in keywords");
        modes.put("variation", "Rewrite it in another tone, for another reader, as another format, "
                + "or as several hooks to test");
        return Collections.unmodifiableMap(modes);
    }

    /** The named passes of every mode, in the order the sheet lists them. */
    private static Map<String, List<Focus>> focuses() {
        Map<String, List<Focus>> all = new LinkedHashMap<>();
        all.put("correct", List.of(
                new Focus("grammar", "Spelling & Grammar Fix",
                        "Corrects typos, punctuation and grammar without changing the meaning", "",
                        "Correct spelling, grammar, punctuation and agreement. Keep the meaning, the "
                                + "tone, the language and the formatting exactly as they are. Put one "
                                + "short line per correction in notes."),
                new Focus("consistency", "Fact-Checking & Consistency",
                        "Aligns dates, names and terminology so the text stays accurate and uniform", "",
                        "Check names, dates, numbers and terminology against each other and make them "
                                + "consistent throughout, correcting only what the text itself "
                                + "contradicts. Never invent a fact: when something cannot be checked "
                                + "from the text, say so in notes instead of changing it."),
                new Focus("format", "Formatting & Capitalization",
                        "Fixes headings, bullets, spacing and title case, leaving the wording alone", "",
                        "Fix formatting only: headings, bullet and list markers, spacing, quotation "
                                + "marks and capitalisation, including title case for headings. Leave "
                                + "the wording untouched. Put what you regularised in notes."),
                new Focus("clarity", "Clarity & Ambiguity Removal",
                        "Rewrites confusing sentences so there is only one clear reading", "",
                        "Rewrite the sentences that can be read more than one way so each has exactly "
                                + "one clear meaning. Keep the length close to the original and keep "
                                + "every fact. Put the ambiguous phrase and your reading of it in notes."),
                new Focus("bias", "Bias & Inclusivity Check",
                        "Replaces exclusionary or outdated phrasing with neutral, inclusive wording", "",
                        "Replace exclusionary, outdated or loaded phrasing with neutral, inclusive "
                                + "wording that says the same thing. Keep names, quotations and "
                                + "technical terms as they are, and put each replacement in notes.")));
        all.put("translate", List.of(
                new Focus("direct", "Direct / Literal Translation",
                        "Translates word for word, keeping the exact structure", "target",
                        "Translate the text into {target} word for word, preserving the sentence "
                                + "structure, the order of ideas and the formatting. Keep names, numbers "
                                + "and units. Put the terms you deliberately left untranslated in notes."),
                new Focus("transcreation", "Transcreation",
                        "Rewrites creative copy so it lands with the same emotional impact", "target",
                        "Transcreate the text into {target}: keep the message, the intent and the "
                                + "emotional effect, but rewrite idiom, rhythm and imagery so it reads "
                                + "as if written natively for that market. Do not translate literally. "
                                + "Put what you changed, and why, in notes.")));
        all.put("improve", List.of(
                new Focus("concise", "Conciseness & Summarization",
                        "Trims fluff, redundancies and wordiness so the message is shorter and punchier", "",
                        "Make the text shorter and punchier without losing a single fact. Remove "
                                + "throat-clearing openers, hedges, empty qualifiers, filler phrases, "
                                + "redundant pairs (\"each and every\", \"in order to\") and anything "
                                + "said twice, and tighten every sentence to its essential words. Keep "
                                + "the meaning, the tone, the facts and the formatting, and aim for at "
                                + "least a quarter fewer words. In notes, list what you cut and which "
                                + "sentences got shorter."),
                new Focus("expand", "Expansion & Elaboration",
                        "Adds depth: context, examples or supporting detail to flesh out brief notes", "",
                        "Flesh out the brief text. Add the context a reader needs to follow it, one "
                                + "concrete example, and the supporting detail the text implies but "
                                + "leaves out, so each point is understood rather than assumed. Keep "
                                + "every fact that is already there, contradict nothing, invent "
                                + "nothing, and keep the author's voice. In notes, name each sentence "
                                + "you added and what it adds."),
                new Focus("flow", "Flow & Readability Optimization",
                        "Improves transitions, varies sentence length and breaks up dense blocks of text", "",
                        "Improve the reading flow. Add or repair the transitions between sentences "
                                + "and paragraphs so each idea leads into the next, vary the sentence "
                                + "length so a short sentence lands between longer ones, and break "
                                + "dense blocks into shorter paragraphs or a list wherever the content "
                                + "already divides that way. Keep every fact, the tone and the order "
                                + "of ideas, and add no new content. In notes, list the structural "
                                + "changes you made."),
                new Focus("vocabulary", "Vocabulary & Impact Enhancement",
                        "Replaces weak verbs and repetitive words with stronger, more vivid phrasing", "",
                        "Sharpen the wording. Replace weak verbs (be, do, make, get, have, go) with "
                                + "precise action verbs, cut filler adjectives and adverbs, and replace "
                                + "repeated words with varied phrasing that carries more meaning. Keep "
                                + "the register, the facts and the author's voice, and choose words the "
                                + "reader will not have to look up. In notes, list the notable swaps as "
                                + "old word to new word."),
                new Focus("seo", "SEO & Keyword Integration",
                        "Weaves the target search terms into the text and its headings", "keywords",
                        "Weave the keywords {keywords} naturally into the text and, where the text has "
                                + "headings, into the headings, without stuffing and without hurting "
                                + "readability. Keep every fact and put the placements in notes.")));
        all.put("variation", List.of(
                new Focus("tone", "Tone & Voice Shifting",
                        "Rewrites the same message in another tone of voice", "tone",
                        "Write {count} variations of the text in a {tone} tone, each carrying the same "
                                + "meaning and the same facts. Put the first variation in result and the "
                                + "others in alternatives."),
                new Focus("audience", "Audience Adaptation",
                        "Retunes complexity and framing for a different reader", "audience",
                        "Write {count} variations of the text for {audience}, adjusting complexity, "
                                + "framing and examples to that reader, each carrying the same facts. Put "
                                + "the first variation in result and the others in alternatives."),
                new Focus("format", "Format Conversion",
                        "Turns a paragraph into bullets, an email into a post, a script into an article", "format",
                        "Rewrite the text as {format}, keeping every fact and the same intent. Put the "
                                + "first version in result and any further versions in alternatives."),
                new Focus("hooks", "Paraphrasing & A/B Hook Generation",
                        "Writes distinct versions of a headline, intro or call to action to test", "",
                        "Write {count} distinct versions of the text's opening line, headline or call "
                                + "to action, each taking a different angle so they can be A/B tested, "
                                + "all true to the same message. Put the first in result and the others "
                                + "in alternatives.")));
        return Collections.unmodifiableMap(all);
    }

    /**
     * The mode sheet: each mode, what it does, whether it needs a target language, its default
     * pass and every named pass it carries, so a client builds its whole menu from the service.
     */
    public List<Map<String, Object>> sheet() {
        List<Map<String, Object>> rows = new ArrayList<>();
        MODES.forEach((id, description) -> {
            List<Map<String, Object>> passes = new ArrayList<>();
            for (Focus focus : FOCUSES.get(id)) {
                Map<String, Object> pass = new LinkedHashMap<>();
                pass.put("focus", focus.id());
                pass.put("label", focus.label());
                pass.put("what", focus.what());
                pass.put("needs", focus.needs());
                passes.add(pass);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mode", id);
            row.put("description", description);
            row.put("needsTarget", "translate".equals(id));
            row.put("defaultFocus", FOCUSES.get(id).get(0).id());
            row.put("focuses", passes);
            rows.add(row);
        });
        return rows;
    }

    /**
     * One transform. The mode defaults to correct and the pass to that mode's first focus.
     * translate refuses a body with no target rather than guessing a language, and the passes
     * that cannot run without a field - seo without keywords, audience without a reader, format
     * without a shape - are refused the same way. An unknown mode or focus is refused with the
     * list that exists, so a client never receives a silent no-op.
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
        List<Focus> passes = FOCUSES.get(mode);
        String wanted = value(request.focus()).toLowerCase(Locale.ROOT);
        Focus focus = null;
        for (Focus pass : passes) {
            if (pass.id().equals(wanted)) {
                focus = pass;
            }
        }
        if (focus == null && !wanted.isBlank()) {
            throw new ApiException(400, "Unknown focus \"" + wanted + "\" for mode " + mode
                    + " - use " + ids(passes));
        }
        if (focus == null) {
            focus = passes.get(0);
        }
        String target = value(request.target());
        String keywords = value(request.keywords());
        String audience = value(request.audience());
        String format = value(request.format());
        if ("translate".equals(mode) && target.isBlank()) {
            throw new ApiException(400, "translate needs a target language, e.g. "
                    + "{\"text\":\"...\",\"mode\":\"translate\",\"target\":\"German\"}");
        }
        if ("seo".equals(focus.id()) && keywords.isBlank()) {
            throw new ApiException(400, "the seo focus needs keywords, e.g. "
                    + "\"microplastics, marine conservation\"");
        }
        if ("audience".equals(focus.id()) && audience.isBlank()) {
            throw new ApiException(400, "the audience focus needs an audience, e.g. \"a 12 year old\"");
        }
        if ("format".equals(focus.id()) && format.isBlank()) {
            throw new ApiException(400, "the format focus needs a target format, e.g. "
                    + "\"five bullet points\"");
        }
        int count = request.count() == null ? 3 : Math.max(1, Math.min(request.count(), MAX_ALTERNATIVES));
        String model = request.model() == null || request.model().isBlank()
                ? props.ollama().chatModel()
                : request.model();
        long started = System.currentTimeMillis();
        String instruction = filled(focus, target, request.tone(), audience, format, keywords, count);
        String answer = ollama.chat(messages(instruction, text), model, true);
        JsonNode json = parse(answer);
        String result = json == null ? "" : json.path("result").asText("").trim();
        if (result.isBlank()) {
            // Prose instead of JSON: the answer itself is the transform
            result = answer.trim();
        }
        return new TextResult(mode, focus.id(), result, values(json, "alternatives"), values(json, "notes"),
                model, System.currentTimeMillis() - started);
    }

    /** The system directive plus the one instruction that makes the pass. */
    private List<Map<String, String>> messages(String instruction, String text) {
        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(entry("system", SYSTEM + "\n\n" + instruction));
        messages.add(entry("user", text));
        return messages;
    }

    /** The pass instruction with its placeholders filled from the body, defaults where absent. */
    private static String filled(Focus focus, String target, String tone, String audience,
                                 String format, String keywords, int count) {
        return focus.instruction()
                .replace("{target}", target.isBlank() ? "the target language" : target)
                .replace("{tone}", tone == null || tone.isBlank() ? "neutral" : tone.trim())
                .replace("{audience}", audience.isBlank() ? "a general audience" : audience)
                .replace("{format}", format.isBlank() ? "five bullet points" : format)
                .replace("{keywords}", keywords.isBlank() ? "the topic" : keywords)
                .replace("{count}", String.valueOf(count));
    }

    /** A body field as trimmed text, empty when it was not sent. */
    private static String value(String field) {
        return field == null ? "" : field.trim();
    }

    /** The focus ids of one mode, for the refusal that lists them. */
    private static String ids(List<Focus> passes) {
        List<String> ids = new ArrayList<>();
        for (Focus pass : passes) {
            ids.add(pass.id());
        }
        return String.join(", ", ids);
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
