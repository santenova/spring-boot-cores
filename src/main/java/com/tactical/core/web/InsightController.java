package com.tactical.core.web;

import com.tactical.core.api.Dtos.GapRequest;
import com.tactical.core.api.Dtos.GapResult;
import com.tactical.core.api.Dtos.InventoryRequest;
import com.tactical.core.api.Dtos.InventoryResult;
import com.tactical.core.api.Dtos.KeywordRequest;
import com.tactical.core.api.Dtos.KeywordResult;
import com.tactical.core.api.Dtos.QuestionRequest;
import com.tactical.core.api.Dtos.QuestionResult;
import com.tactical.core.api.Dtos.SummaryRequest;
import com.tactical.core.api.Dtos.SummaryResult;
import com.tactical.core.service.InsightService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The passes beside search: a summary of the hits, the next keywords to try, the questions they
 * leave open, the evidence they lack, and an inventory of what was retrieved. Every one of them
 * accepts an empty hits array and runs the search for the query itself.
 */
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

    /** POST /api/search/questions - the questions the hits leave open, with what each would settle. */
    @PostMapping("/questions")
    public QuestionResult questions(@RequestBody QuestionRequest request) {
        return insights.questions(request);
    }

    /** POST /api/search/gaps - the evidence the set lacks, and the query that would find it. */
    @PostMapping("/gaps")
    public GapResult gaps(@RequestBody GapRequest request) {
        return insights.gaps(request);
    }

    /** POST /api/search/inventory - what was retrieved, by source, by tag and one row per document. */
    @PostMapping("/inventory")
    public InventoryResult inventory(@RequestBody InventoryRequest request) {
        return insights.inventory(request);
    }
}
