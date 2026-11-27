package com.tactical.core.web;

import com.tactical.core.api.Dtos.SolutionRequest;
import com.tactical.core.api.Dtos.SolutionResult;
import com.tactical.core.service.SolutionService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** The solution route: one task in, its enhancement, the expertise it needs and the answer out. */
@RestController
public class SolutionController {

    private final SolutionService solutions;

    /** Wires the service the three-step pipeline runs in. */
    public SolutionController(SolutionService solutions) {
        this.solutions = solutions;
    }

    /**
     * POST /api/solution - Body: task (required), style (balanced, concise, detailed, technical,
     * creative), top (how many areas to rank, 5 by default), optional model. The answer carries
     * the task, its enhancement, expertise_areas, the personas behind them, the solution and its
     * ten point agenda - the run trace is not returned.
     */
    @PostMapping("/api/solution")
    public SolutionResult solve(@RequestBody SolutionRequest request) {
        return solutions.solve(request);
    }
}
