package com.tactical.core.web;

import com.tactical.core.api.Dtos.KeywordRequest;
import com.tactical.core.api.Dtos.KeywordResult;
import com.tactical.core.api.Dtos.SummaryRequest;
import com.tactical.core.api.Dtos.SummaryResult;
import com.tactical.core.service.InsightService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The two AI passes beside search: a summary of the hits, and the next keywords to try. */
@RestController
@RequestMapping("/api/search")
public class InsightController {

    private final InsightService insights;

    /** Wires the insight service. */
    public InsightController(InsightService insights) {
        this.insights = insights;
    }

    /** POST /api/search/summary - the hits grouped into themes, with no citations. */
    @PostMapping("/summary")
    public SummaryResult summary(@RequestBody SummaryRequest request) {
        return insights.summarize(request);
    }

    /** POST /api/search/keywords - searchable terms the findings never carried. */
    @PostMapping("/keywords")
    public KeywordResult keywords(@RequestBody KeywordRequest request) {
        return insights.related(request);
    }
}
