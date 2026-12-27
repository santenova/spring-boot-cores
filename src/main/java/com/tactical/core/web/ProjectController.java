package com.tactical.core.web;

import com.tactical.core.service.ProjectManifests;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The project manifests on their own address: GET /api/projects lists the projects every manifest
 * request produced, and GET /api/projects/{id} reads one back with its requirements, its first moves,
 * its actions and the categories and goals it was written for. A manifest is written by
 * POST /api/network/chat when the request asks for win-win situations or names categories or goals;
 * nothing here writes.
 */
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private final ProjectManifests projects;

    /** Wires the store the manifests are read from. */
    public ProjectController(ProjectManifests projects) {
        this.projects = projects;
    }

    @GetMapping
    /** Every stored project, newest first. limit caps the page (50 by default, 500 at most). */
    public Map<String, Object> list(@RequestParam(required = false) Integer limit) {
        return projects.list(limit);
    }

    @GetMapping("/{id}")
    /** One project by its id, with the turn that produced it; 404 when it is not stored. */
    public Map<String, Object> one(@PathVariable String id) {
        return projects.get(id);
    }
}
