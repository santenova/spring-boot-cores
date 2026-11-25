package com.tactical.core.web;

import com.tactical.core.api.Dtos.RouteRequest;
import com.tactical.core.api.Dtos.RouteResult;
import com.tactical.core.service.PersonaRouter;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Automatic persona routing: the persona a prompt should be answered by. */
@RestController
@RequestMapping("/api/personas")
public class PersonaRouteController {

    private final PersonaRouter router;

    /** Wires the router, which reads the same registry the persona endpoints do. */
    public PersonaRouteController(PersonaRouter router) {
        this.router = router;
    }

    /**
     * POST /api/personas/route - the persona a prompt should be answered by, and the answer it
     * gave. Body: prompt (required), optional model. The response names the persona id, why it
     * was chosen, the two runners-up and the answer itself; persona and answer are null when
     * nothing in the registry fits the prompt.
     */
    @PostMapping("/route")
    public RouteResult route(@RequestBody RouteRequest request) {
        return router.route(request);
    }
}
