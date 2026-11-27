package com.tactical.core.web;

import com.tactical.core.api.Dtos.TextRequest;
import com.tactical.core.api.Dtos.TextResult;
import com.tactical.core.service.TextTransformService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The writing passes: correction, translation, improvement and variation, one call each. */
@RestController
@RequestMapping("/api/text")
public class TextController {

    private final TextTransformService text;

    /** Wires the transform service. */
    public TextController(TextTransformService text) {
        this.text = text;
    }

    /** The four modes, what each one does, which needs a target language, and every named pass. */
    @GetMapping("/modes")
    public Map<String, Object> modes() {
        List<Map<String, Object>> modes = text.sheet();
        return Map.of("modes", modes, "count", modes.size());
    }

    /**
     * One transform. Body: text (required), mode (correct, translate, improve, variation), focus
     * (the named pass inside that mode, the mode's first when omitted), target (a language, for
     * translate), tone and count (for variation), audience, format and keywords (for the passes
     * that need them), optional model.
     * The answer carries the transformed text, any alternatives, the notes the model made,
     * the model used and the elapsed time.
     */
    @PostMapping("/transform")
    public TextResult transform(@RequestBody TextRequest request) {
        return text.transform(request);
    }
}
