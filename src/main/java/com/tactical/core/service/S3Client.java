package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * One tenant's bucket, read with a hand-signed request. Signature Version 4 is a handful of
 * HMACs, so no vendor SDK is needed and any S3-compatible host answers: MinIO, Ceph, Wasabi or
 * AWS itself. Two operations are enough for an ingest - list the objects under a prefix, and
 * fetch one object's bytes.
 */
public class S3Client {

    private static final String EMPTY_SHA =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final DateTimeFormatter AMZ_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** One object in the bucket: its key and the size the listing reported, -1 when unnamed. */
    public record S3Object(String key, long size) {
    }

    private final String endpoint;
    private final String host;
    private final String scheme;
    private final boolean pathStyle;
    private final String bucket;
    private final String region;
    private final String accessKey;
    private final String secretKey;
    private final HttpClient http;

    /** Binds one profile: where the host is, which bucket, and the credentials that read it. */
    public S3Client(TacticalProperties.S3.Profile profile) {
        this.endpoint = profile.endpoint().replaceAll("/+$", "");
        this.pathStyle = profile.pathStyle();
        this.bucket = profile.bucket();
        URI base = URI.create(this.endpoint);
        this.scheme = base.getScheme();
        // Path style keeps the bucket in the path, which is what MinIO and Ceph want; virtual-host
        // style puts it in the host, which is what AWS wants. Either way the Host header and the
        // URL carry the same name, because both are part of the signature.
        this.host = pathStyle ? base.getAuthority() : bucket + "." + base.getAuthority();
        this.region = profile.region() == null || profile.region().isBlank() ? "us-east-1" : profile.region();
        this.accessKey = profile.accessKey() == null ? "" : profile.accessKey();
        this.secretKey = profile.secretKey() == null ? "" : profile.secretKey();
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    /** The bucket this client reads, so a caller can report where an object came from. */
    public String bucket() {
        return bucket;
    }

    /**
     * The objects under a prefix, newest listing first as the host returns them, paged with
     * continuation tokens until the limit is reached or the listing ends. Folder markers - a key
     * ending in a slash - are not objects and are skipped.
     */
    public List<S3Object> list(String prefix, int limit) {
        List<S3Object> out = new ArrayList<>();
        String token = null;
        while (out.size() < limit) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("list-type", "2");
            query.put("max-keys", String.valueOf(Math.min(1000, limit - out.size())));
            if (prefix != null && !prefix.isBlank()) {
                query.put("prefix", prefix);
            }
            if (token != null && !token.isBlank()) {
                query.put("continuation-token", token);
            }
            HttpResponse<String> response = send("GET", listPath(), query);
            Map<String, String> state = readListing(response.body(), out);
            token = state.get("token");
            if (!Boolean.parseBoolean(state.get("truncated")) || token == null || token.isBlank()) {
                break;
            }
        }
        return out;
    }

    /** One object's bytes as UTF-8 text, which is what every record reader expects. */
    public String text(String key) {
        return send("GET", objectPath(key), Map.of()).body();
    }

    /** The path a listing is signed under: the bucket in path style, the root without it. */
    private String listPath() {
        return pathStyle ? "/" + bucket : "/";
    }

    /** The path one object is signed under, the mirror of listPath. */
    private String objectPath(String key) {
        return pathStyle ? "/" + bucket + "/" + key : "/" + key;
    }

    /** Signs and sends one request, and turns anything but a 2xx into a 502 with the host's reason. */
    private HttpResponse<String> send(String method, String path, Map<String, String> query) {
        String canonicalUri = encodePath(path);
        String canonicalQuery = canonicalQuery(query);
        String payloadHash = EMPTY_SHA;
        ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
        String amzDate = AMZ_DATE.format(now);
        String date = amzDate.substring(0, 8);
        String scope = date + "/" + region + "/s3/aws4_request";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String canonicalRequest = method + "\n" + canonicalUri + "\n" + canonicalQuery + "\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + sha256(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        String signature = HexFormat.of().formatHex(hmac(signingKey(date), stringToSign));
        String authorization = "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
        String url = scheme + "://" + host + canonicalUri
                + (canonicalQuery.isEmpty() ? "" : "?" + canonicalQuery);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(120))
                .header("x-amz-content-sha256", payloadHash)
                .header("x-amz-date", amzDate)
                .header("Authorization", authorization)
                .GET()
                .build();
        try {
            HttpResponse<String> response =
                    http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ApiException(502, "S3 " + method + " " + canonicalUri + " answered "
                        + response.statusCode() + ": " + shorten(response.body()));
            }
            return response;
        } catch (IOException error) {
            throw new ApiException(502, "S3 host " + endpoint + " could not be reached: " + error.getMessage());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "The S3 request was interrupted");
        }
    }

    /** The four chained HMACs of a signing key: date, region, service, then the terminator. */
    private byte[] signingKey(String date) {
        byte[] kDate = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] kRegion = hmac(kDate, region);
        byte[] kService = hmac(kRegion, "s3");
        return hmac(kService, "aws4_request");
    }

    /** Reads a ListObjectsV2 answer into objects plus the continuation state of the listing. */
    private Map<String, String> readListing(String xml, List<S3Object> out) {
        Map<String, String> state = new LinkedHashMap<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document document = builder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            Element root = document.getDocumentElement();
            NodeList contents = root.getElementsByTagName("Contents");
            for (int i = 0; i < contents.getLength(); i++) {
                Element entry = (Element) contents.item(i);
                String key = text(entry, "Key");
                if (key == null || key.isBlank() || key.endsWith("/")) {
                    continue;
                }
                out.add(new S3Object(key, size(text(entry, "Size"))));
            }
            state.put("truncated", text(root, "IsTruncated"));
            state.put("token", text(root, "NextContinuationToken"));
        } catch (Exception error) {
            throw new ApiException(502, "The S3 listing could not be read: " + error.getMessage());
        }
        return state;
    }

    /** The text of the first child element with that tag, or null when the listing omits it. */
    private static String text(Element parent, String tag) {
        NodeList nodes = parent.getElementsByTagName(tag);
        if (nodes.getLength() == 0) {
            return null;
        }
        String value = nodes.item(0).getTextContent();
        return value == null ? null : value.trim();
    }

    /** A listing size as a number, 0 when the host left it out. */
    private static long size(String raw) {
        try {
            return raw == null || raw.isBlank() ? 0 : Long.parseLong(raw);
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    /** Percent-encodes every path segment but leaves the separators alone, as SigV4 expects. */
    private static String encodePath(String path) {
        String trimmed = path.startsWith("/") ? path.substring(1) : path;
        StringBuilder out = new StringBuilder();
        for (String segment : trimmed.split("/", -1)) {
            out.append('/').append(encode(segment));
        }
        return out.toString();
    }

    /** The canonical query: keys sorted, both sides encoded, joined with ampersands. */
    private static String canonicalQuery(Map<String, String> query) {
        return query.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue() == null ? "" : entry.getValue()))
                .collect(Collectors.joining("&"));
    }

    /** RFC 3986 encoding: the unreserved characters stay as they are, everything else is escaped. */
    private static String encode(String value) {
        StringBuilder out = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            boolean unreserved = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~';
            if (unreserved) {
                out.append(c);
            } else {
                out.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return out.toString();
    }

    /** Lowercase hex of the SHA-256 of these bytes. */
    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception error) {
            throw new IllegalStateException("SHA-256 is not available", error);
        }
    }

    /** One HMAC-SHA256, the only primitive the signature needs. */
    private static byte[] hmac(byte[] key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception error) {
            throw new IllegalStateException("HmacSHA256 is not available", error);
        }
    }

    /** The host's error document, flattened and cut to something readable in a log line. */
    private static String shorten(String body) {
        if (body == null) {
            return "";
        }
        String flat = body.replace('\n', ' ').replace('\r', ' ').trim();
        return flat.length() > 240 ? flat.substring(0, 240) + "..." : flat;
    }
}
