package com.tactical.core.web;

import com.tactical.core.api.Dtos.PromptRequest;
import com.tactical.core.api.Dtos.PromptResult;
import com.tactical.core.service.PromptEnhanceService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Prompt enhancement: one rough prompt in, one prompt a model can act on out. */
@RestController
@RequestMapping("/api/prompt")
public class PromptEnhanceController {

    private final PromptEnhanceService prompts;

    /** Wires the enhancement service. */
    public PromptEnhanceController(PromptEnhanceService prompts) {
        this.prompts = prompts;
    }

    /** The styles a rewrite can take, and what each one changes. */
    @GetMapping("/styles")
    public Map<String, Object> styles() {
        List<Map<String, Object>> styles = prompts.sheet();
        return Map.of("styles", styles, "count", styles.size());
    }

    /**
     * One rewrite. Body: prompt (required), style (balanced, concise, detailed, technical,
     * creative), audience (who the answer is for), optional model. The answer carries the
     * rewritten prompt, what was added, the style, the model used and the elapsed time.
     */
    @PostMapping("/enhance")
    public PromptResult enhance(@RequestBody PromptRequest request) {
        return prompts.enhance(request);
    }

    /**
     * One expansion. Body: prompt (required), optional audience and model. It is the same rewrite
     * fixed to the full brief, and the answer has the shape /api/prompt/enhance returns, with
     * style "expanded".
     */
    @PostMapping("/expand")
    public PromptResult expand(@RequestBody PromptRequest request) {
        return prompts.expand(request);
    }
}
