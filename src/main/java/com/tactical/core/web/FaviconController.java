package com.tactical.core.web;

import java.time.Duration;
import java.util.Base64;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /favicon.ico - a browser asks for it on every page, and with no static resource behind the
 * path Spring answered "No static resource favicon.ico." with a 404 and a warning in the log on
 * each visit. The icon is embedded here as one 32x32 PNG-in-ICO, so it ships inside the jar, needs
 * no static folder, and the log stays quiet.
 */
@RestController
public class FaviconController {

    /** The icon: a 32x32 PNG wrapped in the 22 byte ICO header and its one entry. */
    private static final byte[] ICON = Base64.getDecoder().decode(
            "AAABAAEAICAAAAEAIADLAAAAFgAAAIlQTkcNChoKAAAADUlIRFIAAAAgAAAAIAgGAAAAc3p69AAAAJJJREFUeNrtl8sRgCAMRCmBehz7P9kTdmD2KSGr4yFH2JdMvq31PkrtXQD7ptl0AFX4DkiKMAFB4uPQjEBMF6cQoTgVjkAQgOoZeXMJEH2mJh2Jguw9zXw1CiniBCIEeNoD0gDUKKUAkNr/Ab4JUJ6ES8twWSMqb8UWw6h8HFssJOUrmcVSarGWWxwmNqfZl6/jE8EDgGug1XxuAAAAAElFTkSuQmCC");

    /** The icon itself, typed as an icon and cached by the browser for a week. */
    @GetMapping("/favicon.ico")
    public ResponseEntity<byte[]> favicon() {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("image/x-icon"))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)))
                .body(ICON);
    }
}
