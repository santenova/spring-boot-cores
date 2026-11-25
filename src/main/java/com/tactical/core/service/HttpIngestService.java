package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;

/**
 * Imports a file that already lives at a url: the body is streamed from the host into a spool
 * file one chunk at a time, then read and handed to the same importer an upload uses. Nothing is
 * held in memory while the file arrives, so a large remote export costs no more heap than its
 * parse, and every phase is reported the moment it happens.
 */
@Service
public class HttpIngestService {

    /** The body is copied in chunks of this size, so a large file never lands in one buffer. */
    private static final int CHUNK = 8192;
    /** One progress frame every this many bytes, which keeps a long download observable. */
    private static final long PROGRESS_EVERY = 512 * 1024;

    private final FileIngestService files;
    private final HttpClient client;

    /** Wires the file importer and the streaming HTTP client, which follows redirects. */
    public HttpIngestService(FileIngestService files) {
        this.files = files;
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * Streams the url and imports what it answers. Each phase is handed to the listener as it
     * happens - fetch, then one download frame per half megabyte, then read - and the result
     * carries the import answer plus the url, the remote name, its content type and its size.
     */
    public Map<String, Object> ingest(String url, FileIngestOptions options,
                                      Consumer<Map<String, Object>> progress) {
        URI uri = target(url);
        Path spool = null;
        try {
            HttpResponse<InputStream> response = client.send(request(uri),
                    HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status < 200 || status > 299) {
                throw new ApiException(502, "The url answered HTTP " + status);
            }
            String filename = filename(uri, response);
            String contentType = response.headers().firstValue("content-type").orElse("");
            Map<String, Object> opened = new LinkedHashMap<>();
            opened.put("phase", "fetch");
            opened.put("url", uri.toString());
            opened.put("filename", filename);
            opened.put("contentType", contentType);
            opened.put("status", status);
            progress.accept(opened);

            spool = Files.createTempFile("tactical-http-", ".tmp");
            long bytes = download(response.body(), spool, progress);

            Map<String, Object> read = new LinkedHashMap<>();
            read.put("phase", "read");
            read.put("filename", filename);
            read.put("bytes", bytes);
            progress.accept(read);

            String text = Files.readString(spool, StandardCharsets.UTF_8);
            Map<String, Object> result = new LinkedHashMap<>(files.ingestAll(filename, text, options));
            result.put("source", "http");
            result.put("url", uri.toString());
            result.put("filename", filename);
            result.put("contentType", contentType);
            result.put("bytes", bytes);
            return result;
        } catch (IOException error) {
            throw new ApiException(502, "The url could not be read: " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "The import was interrupted");
        } finally {
            discard(spool);
        }
    }

    /** Copies the body into the spool file in chunks, reporting the running size as it goes. */
    private long download(InputStream body, Path spool, Consumer<Map<String, Object>> progress)
            throws IOException {
        long bytes = 0;
        long next = PROGRESS_EVERY;
        try (InputStream in = body; OutputStream out = Files.newOutputStream(spool)) {
            byte[] buffer = new byte[CHUNK];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                bytes += read;
                if (bytes >= next) {
                    Map<String, Object> event = new LinkedHashMap<>();
                    event.put("phase", "download");
                    event.put("bytes", bytes);
                    progress.accept(event);
                    next = bytes + PROGRESS_EVERY;
                }
            }
        }
        return bytes;
    }

    /** The GET a remote file is fetched with: no total timeout, so a large body is never cut off. */
    private HttpRequest request(URI uri) {
        return HttpRequest.newBuilder(uri)
                .header("Accept", "*/*")
                .header("User-Agent", "tactical-core")
                .GET()
                .build();
    }

    /** Only an absolute http or https address is fetched, so no local path can be read this way. */
    private URI target(String url) {
        if (url == null || url.isBlank()) {
            throw new ApiException(400, "A url is required: POST /api/ingest/http?url=https://host/file.json");
        }
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException error) {
            throw new ApiException(400, "The url is not a valid address: " + error.getMessage());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new ApiException(400, "Only http and https urls can be imported, not "
                    + (scheme.isEmpty() ? "a relative address" : scheme));
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new ApiException(400, "The url names no host");
        }
        return uri;
    }

    /** The remote name: the content-disposition name, the last path segment, or the host. */
    private String filename(URI uri, HttpResponse<?> response) {
        String disposition = response.headers().firstValue("content-disposition").orElse("");
        String named = between(disposition, "filename=");
        if (named != null && !named.isBlank()) {
            return named.trim().replace("\"", "");
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        int slash = path.lastIndexOf('/');
        String last = slash < 0 ? path : path.substring(slash + 1);
        return last.isBlank() ? uri.getHost() : last;
    }

    /** The text after a key in a header, up to the next semicolon. */
    private static String between(String value, String key) {
        int at = value.indexOf(key);
        if (at < 0) {
            return null;
        }
        String rest = value.substring(at + key.length());
        int end = rest.indexOf(';');
        return end < 0 ? rest : rest.substring(0, end);
    }

    /** The spool file goes away whatever happened, so no temp file is left behind. */
    private static void discard(Path spool) {
        if (spool == null) {
            return;
        }
        try {
            Files.deleteIfExists(spool);
        } catch (IOException ignored) {
            // a temp file the OS reclaims is not worth failing an import over
        }
    }
}
