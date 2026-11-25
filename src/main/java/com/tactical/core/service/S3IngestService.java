package com.tactical.core.service;

import com.tactical.core.api.ApiException;
import com.tactical.core.config.TacticalProperties;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;

/**
 * Multi-tenant S3 imports. A profile is one tenant's bucket, and the tenant's micro id is part of
 * every index this service writes, so two tenants can share a cluster, a bucket or a key prefix
 * without ever landing in the same index. One profile is the default; any request may name
 * another, and profiles can be listed, defined and removed while the service runs.
 */
@Service
public class S3IngestService {

    /** Every index this endpoint writes starts here, then the tenant, then the object's name. */
    public static final String INDEX_PREFIX = "knowledge_s3_";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final Map<String, TacticalProperties.S3.Profile> profiles = new LinkedHashMap<>();
    private final String configuredDefault;
    private final int maxObjects;
    private final FileIngestService files;
    private final IngestLog ingestLog;

    /** Seeds the registry from tactical.s3.profiles; an incomplete entry is skipped, not fatal. */
    public S3IngestService(TacticalProperties properties, FileIngestService files, IngestLog ingestLog) {
        this.files = files;
        this.ingestLog = ingestLog;
        TacticalProperties.S3 s3 = properties.s3();
        this.configuredDefault = s3 == null || s3.defaultProfile() == null ? "" : s3.defaultProfile();
        this.maxObjects = s3 == null ? 100 : Math.max(1, s3.maxObjects());
        if (s3 != null && s3.profiles() != null) {
            for (TacticalProperties.S3.Profile profile : s3.profiles()) {
                if (profile == null || blank(profile.id()) || blank(profile.bucket()) || blank(profile.endpoint())) {
                    continue;
                }
                profiles.put(key(profile.id()), profile);
            }
        }
    }

    /** The profiles, secrets left out: enough to pick one, not enough to leak a credential. */
    public List<Map<String, Object>> profiles() {
        List<Map<String, Object>> out = new ArrayList<>();
        String effective = defaultId();
        for (TacticalProperties.S3.Profile profile : profiles.values()) {
            Map<String, Object> view = view(profile);
            view.put("default", profile.id().equalsIgnoreCase(effective));
            out.add(view);
        }
        return out;
    }

    /** The profile a request lands on when it names none: the configured one, else the first. */
    public String defaultId() {
        if (!blank(configuredDefault) && profiles.containsKey(key(configuredDefault))) {
            return profiles.get(key(configuredDefault)).id();
        }
        return profiles.isEmpty() ? "" : profiles.values().iterator().next().id();
    }

    /** Defines or replaces one profile. The tenant is required, because it names the indices. */
    public Map<String, Object> define(Map<String, Object> body) {
        String id = text(body, "id");
        if (blank(id)) {
            throw new ApiException(400, "A profile needs an id");
        }
        String tenant = text(body, "tenant");
        if (blank(tenant)) {
            throw new ApiException(400, "A profile needs a tenant: the micro id its indices are named with");
        }
        String endpoint = text(body, "endpoint");
        if (blank(endpoint)) {
            throw new ApiException(400, "A profile needs an endpoint, for example http://localhost:9000");
        }
        String bucket = text(body, "bucket");
        if (blank(bucket)) {
            throw new ApiException(400, "A profile needs a bucket");
        }
        String region = text(body, "region");
        TacticalProperties.S3.Profile profile = new TacticalProperties.S3.Profile(id.trim(), tenant.trim(),
                endpoint.trim(), blank(region) ? "us-east-1" : region.trim(), text(body, "accessKey"),
                text(body, "secretKey"), bucket.trim(), blank(text(body, "prefix")) ? "" : text(body, "prefix"),
                flag(body, "pathStyle", true));
        profiles.put(key(profile.id()), profile);
        Map<String, Object> view = view(profile);
        view.put("default", profile.id().equalsIgnoreCase(defaultId()));
        return view;
    }

    /** Removes one profile. The last one stays, so a request that names none always has a home. */
    public String remove(String id) {
        String key = key(id);
        if (!profiles.containsKey(key)) {
            throw new ApiException(404, "Unknown S3 profile '" + id + "', known: " + profiles.keySet());
        }
        if (profiles.size() == 1) {
            throw new ApiException(409, "The last S3 profile cannot be removed");
        }
        profiles.remove(key);
        return id;
    }

    /**
     * Imports the objects a profile holds: the named keys, or everything under the prefix, up to
     * the limit. Every object becomes one tenant-prefixed index, its records shaped by the same
     * options an upload takes, and each phase is handed to the progress consumer as it happens.
     */
    public Map<String, Object> ingest(String profileId, String prefix, List<String> keys, int limit,
                                      FileIngestOptions options, Consumer<Map<String, Object>> progress) {
        TacticalProperties.S3.Profile profile = resolve(profileId);
        S3Client client = new S3Client(profile);
        List<S3Client.S3Object> objects = objects(client, profile, prefix, keys, limit);
        String effectivePrefix = blank(prefix) ? profile.prefix() : prefix;
        if (objects.isEmpty()) {
            throw new ApiException(404, "No objects in s3://" + profile.bucket() + "/"
                    + (effectivePrefix == null ? "" : effectivePrefix)
                    + " - name keys, or a prefix that matches something");
        }
        Map<String, Object> started = new LinkedHashMap<>();
        started.put("phase", "profile");
        started.put("profile", profile.id());
        started.put("tenant", profile.tenant());
        started.put("bucket", profile.bucket());
        started.put("prefix", effectivePrefix);
        started.put("objects", objects.size());
        started.put("indexPrefix", INDEX_PREFIX + slug(profile.tenant()) + "_");
        progress.accept(started);

        List<Map<String, Object>> results = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        List<String> indices = new ArrayList<>();
        List<String> log = new ArrayList<>();
        int documents = 0;
        int indexed = 0;
        int failed = 0;
        boolean first = true;
        for (S3Client.S3Object object : objects) {
            Map<String, Object> fetch = new LinkedHashMap<>();
            fetch.put("phase", "fetch");
            fetch.put("key", object.key());
            fetch.put("bytes", object.size());
            progress.accept(fetch);
            FileIngestOptions one = perObject(options, profile, object.key(), first);
            first = false;
            try {
                Map<String, Object> result = files.ingest(name(object.key()), client.text(object.key()), one).asMap();
                ingestLog.imported("/api/ingest/s3", "key", "s3://" + profile.bucket() + "/" + object.key(), one, result);
                int objectDocuments = number(result, "documents");
                int objectIndexed = number(result, "indexed");
                int objectFailed = number(result, "failed");
                documents += objectDocuments;
                indexed += objectIndexed;
                failed += objectFailed;
                String index = String.valueOf(result.get("index"));
                if (!indices.contains(index)) {
                    indices.add(index);
                }
                Map<String, Object> done = new LinkedHashMap<>(result);
                done.put("key", object.key());
                done.put("profile", profile.id());
                done.put("tenant", profile.tenant());
                results.add(done);
                log.add(profile.tenant() + " " + object.key() + ": " + objectIndexed + " of " + objectDocuments
                        + " records into " + index);
                Map<String, Object> frame = new LinkedHashMap<>();
                frame.put("phase", "indexed");
                frame.put("key", object.key());
                frame.put("index", index);
                frame.put("documents", objectDocuments);
                frame.put("indexed", objectIndexed);
                frame.put("failed", objectFailed);
                progress.accept(frame);
            } catch (RuntimeException error) {
                Map<String, Object> broken = new LinkedHashMap<>();
                broken.put("key", object.key());
                broken.put("error", String.valueOf(error.getMessage()));
                errors.add(broken);
                log.add(profile.tenant() + " " + object.key() + ": failed - " + error.getMessage());
                Map<String, Object> frame = new LinkedHashMap<>();
                frame.put("phase", "error");
                frame.put("key", object.key());
                frame.put("error", String.valueOf(error.getMessage()));
                progress.accept(frame);
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("profile", profile.id());
        body.put("tenant", profile.tenant());
        body.put("bucket", profile.bucket());
        body.put("prefix", effectivePrefix);
        body.put("indexPrefix", INDEX_PREFIX + slug(profile.tenant()) + "_");
        body.put("objects", objects.size());
        body.put("documents", documents);
        body.put("indexed", indexed);
        body.put("failed", failed);
        body.put("objectErrors", errors.size());
        body.put("indices", indices);
        body.put("results", results);
        body.put("errors", errors);
        body.put("warnings", errors.size() + " of " + objects.size() + " objects could not be imported");
        body.put("log", log);
        return body;
    }

    /** The one profile this request uses: the named one, or the default when it names none. */
    private TacticalProperties.S3.Profile resolve(String id) {
        if (profiles.isEmpty()) {
            throw new ApiException(409, "No S3 profile is configured: set tactical.s3.profiles, or POST one to "
                    + "/api/ingest/s3/profiles");
        }
        String wanted = blank(id) ? key(defaultId()) : key(id);
        TacticalProperties.S3.Profile profile = profiles.get(wanted);
        if (profile == null) {
            throw new ApiException(404, "Unknown S3 profile '" + id + "', known: " + profiles.keySet());
        }
        return profile;
    }

    /** The named keys when the request lists them, otherwise the listing under the prefix. */
    private List<S3Client.S3Object> objects(S3Client client, TacticalProperties.S3.Profile profile, String prefix,
                                            List<String> keys, int limit) {
        int ceiling = Math.min(limit <= 0 ? maxObjects : limit, maxObjects);
        List<S3Client.S3Object> out = new ArrayList<>();
        if (keys != null && !keys.isEmpty()) {
            for (String key : keys) {
                if (blank(key)) {
                    continue;
                }
                out.add(new S3Client.S3Object(key.trim(), -1));
                if (out.size() >= ceiling) {
                    break;
                }
            }
            return out;
        }
        String effective = blank(prefix) ? profile.prefix() : prefix;
        return client.list(effective, ceiling);
    }

    /**
     * The options for one object, with the tenant always in the index name: a named index becomes
     * knowledge_s3_&lt;tenant&gt;_&lt;name&gt;, and an unnamed one knowledge_s3_&lt;tenant&gt;_&lt;stem&gt;_&lt;stamp&gt;.
     * Several objects sharing one index append after the first, so a batch never wipes itself.
     */
    private FileIngestOptions perObject(FileIngestOptions options, TacticalProperties.S3.Profile profile,
                                        String key, boolean first) {
        String tenant = slug(profile.tenant());
        String requested = options.index();
        boolean shared = !blank(requested);
        String index = shared
                ? INDEX_PREFIX + tenant + "_" + slug(requested)
                : INDEX_PREFIX + tenant + "_" + stem(key) + "_" + STAMP.format(LocalDateTime.now());
        boolean append = shared ? !first || options.append() : options.append();
        boolean recreate = shared ? first && options.recreate() : options.recreate();
        return new FileIngestOptions(index, options.mode(), options.array(), options.include(), options.exclude(),
                options.flatten(), options.idField(), options.idMode(), options.mapping(), recreate, append,
                options.dryRun(), options.vector(), options.source(), options.embed(), options.densevector());
    }

    /** One profile without its credentials, which is what a listing may show. */
    private Map<String, Object> view(TacticalProperties.S3.Profile profile) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", profile.id());
        view.put("tenant", profile.tenant());
        view.put("endpoint", profile.endpoint());
        view.put("region", profile.region());
        view.put("bucket", profile.bucket());
        view.put("prefix", profile.prefix());
        view.put("pathStyle", profile.pathStyle());
        return view;
    }

    /** The key the registry stores a profile under: its id, case-insensitive. */
    private static String key(String id) {
        return id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
    }

    /** The file name of a key, which is the name the record reader sees. */
    private static String name(String key) {
        return key.substring(key.lastIndexOf('/') + 1);
    }

    /** A key's file name without its extension, slugged for an index name. */
    private static String stem(String key) {
        String name = name(key);
        int dot = name.lastIndexOf('.');
        return slug(dot > 0 ? name.substring(0, dot) : name);
    }

    /** A tenant or index fragment as a safe index-name part: lowercase, dashes, no empty ends. */
    private static String slug(String value) {
        String source = value == null ? "" : value.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        for (char c : source.toCharArray()) {
            boolean safe = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (safe) {
                out.append(c);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '-') {
                out.append('-');
            }
        }
        while (out.length() > 0 && out.charAt(out.length() - 1) == '-') {
            out.setLength(out.length() - 1);
        }
        return out.length() == 0 ? "tenant" : out.toString();
    }

    private static String text(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static boolean flag(Map<String, Object> body, String key, boolean fallback) {
        String raw = text(body, key);
        return blank(raw) ? fallback : Boolean.parseBoolean(raw);
    }

    private static int number(Map<String, Object> body, String key) {
        Object value = body.get(key);
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
