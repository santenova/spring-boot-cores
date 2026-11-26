package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.api.Dtos.PromptResult;
import com.tactical.core.api.Dtos.RouteCandidate;
import com.tactical.core.api.Dtos.SolutionArea;
import com.tactical.core.api.Dtos.SolutionRequest;
import com.tactical.core.api.Dtos.SolutionResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * A task in, a solution out, as one pipeline: the task is sharpened, the sharpened task is
 * matched against the expertise areas of the persona registry, and the solution is written in the
 * voice of the persona whose expertise decided it. Every step is a pipeline step, so the answer
 * carries the trace of the run next to the structured fields.
 */
@Service
public class SolutionService {

    private final PipelineRunner runner;

    /** Wires the runner the three steps are executed by. */
    public SolutionService(PipelineRunner runner) {
        this.runner = runner;
    }

    /**
     * The pipeline this endpoint runs, as a document the runner understands: enhance, expertise,
     * then one completion that speaks as the top-ranked persona. It is the same shape a stored
     * pipeline has, so it can be reproduced through /api/pipeline step for step.
     */
    public static Map<String, Object> definition(String style, int top) {
        List<Map<String, Object>> steps = new ArrayList<>();
        Map<String, Object> enhance = new LinkedHashMap<>();
        enhance.put("id", "s1");
        enhance.put("type", "enhance");
        enhance.put("style", style);
        steps.add(enhance);
        Map<String, Object> expertise = new LinkedHashMap<>();
        expertise.put("id", "s2");
        expertise.put("type", "expertise");
        expertise.put("top", top);
        steps.add(expertise);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("id", "s3");
        answer.put("type", "llm");
        answer.put("persona", "auto");
        answer.put("prompt", "You solve tasks. The task, sharpened for you:\n\n{{enhanced}}\n\n"
                + "The expertise areas that decide it, best first:\n\n{{input}}\n\n"
                + "Write the solution: what to do, in the order to do it, what to watch out for, "
                + "and how to tell it worked. Be concrete, keep every number and name the task "
                + "carries, and invent none.");
        steps.add(answer);
        Map<String, Object> pipeline = new LinkedHashMap<>();
        pipeline.put("id", "solution-from-task");
        pipeline.put("name", "Task to solution");
        pipeline.put("description", "Sharpen the task, rank the expertise it needs, then write the solution.");
        pipeline.put("steps", steps);
        return pipeline;
    }

    /**
     * One solution. The style defaults to balanced and is checked against the five the prompt
     * endpoint publishes, top is capped at twenty areas, and a blank task is refused rather than
     * sent to the model. The answer holds the enhancement, the ranked areas, the personas behind
     * them, the solution, and every step of the run with its own time.
     */
    public SolutionResult solve(SolutionRequest request) {
        String task = request == null || request.task() == null ? "" : request.task().trim();
        if (task.isBlank()) {
            throw new ApiException(400, "Send the task to solve");
        }
        String style = request.style() == null || request.style().isBlank()
                ? "balanced"
                : request.style().trim().toLowerCase(Locale.ROOT);
        if (!PromptEnhanceService.STYLES.containsKey(style)) {
            throw new ApiException(400, "Unknown style \"" + style + "\" - use "
                    + String.join(", ", PromptEnhanceService.STYLES.keySet()));
        }
        int top = request.top() == null ? 5 : Math.max(1, Math.min(20, request.top()));
        String model = request.model() == null ? "" : request.model().trim();

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", task);
        if (!model.isBlank()) {
            input.put("model", model);
        }
        Map<String, Object> trace = runner.run(definition(style, top), input);
        if (!Boolean.TRUE.equals(trace.get("ok"))) {
            throw new ApiException(502, String.valueOf(trace.get("error")));
        }

        List<Map<String, Object>> traceSteps = steps(trace);
        Object enhanceStep = output(traceSteps, "s1");
        Object expertiseStep = output(traceSteps, "s2");
        Object solutionStep = output(traceSteps, "s3");
        PromptResult enhanced = enhanceStep instanceof PromptResult result ? result : null;
        ExpertiseRanker.Rank rank = expertiseStep instanceof ExpertiseRanker.Rank value
                ? value
                : new ExpertiseRanker.Rank(List.of(), List.of());
        List<RouteCandidate> personas = rank.personas();
        return new SolutionResult(task, enhanced == null ? task : enhanced.prompt(), style,
                rank.areas(), personas, personas.isEmpty() ? null : personas.get(0).persona(),
                solutionStep == null ? "" : String.valueOf(solutionStep),
                enhanced == null ? (model.isBlank() ? null : model) : enhanced.model(),
                millis(trace.get("tookMs")), traceSteps, trace);
    }

    /** One step's output by the id it was given, or null when the run never reached it. */
    private static Object output(List<Map<String, Object>> steps, String id) {
        for (Map<String, Object> step : steps) {
            if (id.equals(step.get("step"))) {
                return step.get("output");
            }
        }
        return null;
    }

    /** The step results of a run, in the order they executed. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(Map<String, Object> trace) {
        Object value = trace.get("steps");
        return value instanceof List<?> list ? (List<Map<String, Object>>) list : new ArrayList<>();
    }

    /** A count read as a long, with a missing value as zero. */
    private static long millis(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
