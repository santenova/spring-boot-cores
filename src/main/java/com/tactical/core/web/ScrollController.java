package com.tactical.core.web;

import com.tactical.core.service.ScrollService;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Indice scrolling over HTTP: open a cursor on an index, ask it for the next page, release it when
 * the reader is done. The scroll id travels in the body rather than in the path, because a cluster
 * cursor carries characters a path segment cannot hold.
 */
@RestController
@RequestMapping("/api/scroll")
public class ScrollController {

    private final ScrollService scrolls;

    /** Wires the cursor service. */
    public ScrollController(ScrollService scrolls) {
        this.scrolls = scrolls;
    }

    /** Opens a cursor on one index and answers its first page. */
    @PostMapping
    public Map<String, Object> open(@RequestBody(required = false) Map<String, Object> body) {
        return scrolls.open(body == null ? Map.of() : body);
    }

    /** The next page of an open cursor, asked with the id the page before it carried. */
    @PostMapping("/next")
    public Map<String, Object> next(@RequestBody(required = false) Map<String, Object> body) {
        return scrolls.next(body == null ? Map.of() : body);
    }

    /** Releases a cursor before its keep-alive runs out. */
    @PostMapping("/clear")
    public Map<String, Object> clear(@RequestBody(required = false) Map<String, Object> body) {
        return scrolls.clear(body == null ? Map.of() : body);
    }
}
