package com.tactical.core.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The sampling settings of a model call: temperature, top-p and the token ceiling.
 *
 * Every completion carries them, and all three come from the environment, so a run can be made more
 * focused or more creative without editing a single request:
 *
 *   LLM_TEMPERATURE=0.7   lower is more focused, higher is more creative
 *   LLM_TOP_P=0.9         narrows the nucleus the host samples from
 *   LLM_MAX_TOKENS=512    the ceiling on one answer
 *
 * One call can differ from that: the three headers below override the configured values for that
 * request alone, which is how scripts/verify.sh runs its answering calls at settings of its own
 * without restarting the service. A call made outside a request - a scheduled pipeline, a background
 * ingest job - carries no headers, so it always uses the configured values.
 */
@Component
public class ModelSettings {

    /** The three values one completion carries. */
    public record Sampling(double temperature, double topP, int maxTokens) {
    }

    /** The headers one call may set, overriding the configured values for that call alone. */
    public static final String TEMPERATURE_HEADER = "X-Model-Temperature";
    public static final String TOP_P_HEADER = "X-Model-Top-P";
    public static final String MAX_TOKENS_HEADER = "X-Model-Max-Tokens";

    private final Sampling defaults;

    /** Reads the three configured values, with a default each so the service starts without any. */
    public ModelSettings(@Value("${tactical.model.temperature:0.7}") double temperature,
                         @Value("${tactical.model.top-p:0.9}") double topP,
                         @Value("${tactical.model.max-tokens:512}") int maxTokens) {
        this.defaults = new Sampling(temperature, topP, maxTokens);
    }

    /** What the environment configured, whatever the call is. */
    public Sampling defaults() {
        return defaults;
    }

    /**
     * What this call carries: the request's own header where it set one, the configured value
     * everywhere it did not, and the configured values alone when there is no request at all.
     */
    public Sampling current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servlet)) {
            return defaults;
        }
        HttpServletRequest request = servlet.getRequest();
        return new Sampling(
                number(request.getHeader(TEMPERATURE_HEADER), defaults.temperature()),
                number(request.getHeader(TOP_P_HEADER), defaults.topP()),
                integer(request.getHeader(MAX_TOKENS_HEADER), defaults.maxTokens()));
    }

    /** A header value, or the fallback when it is missing or is not a number. */
    private static double number(String header, double fallback) {
        if (header == null || header.isBlank()) {
            return fallback;
        }
        try {
            return Double.parseDouble(header.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    /** The same for a whole number, so a malformed header never fails the call. */
    private static int integer(String header, int fallback) {
        if (header == null || header.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(header.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }
}
