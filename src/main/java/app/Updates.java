package app;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Update check: the latest release on GitHub (updates.url) at most once per CHECK_EVERY, in the background — pages do not wait.
 * Newer than the installed version (app.version) — shown to the administrator in the header and in "About".
 * The administrator can turn checks off in "About". A network error is silent; the next attempt comes later.
 */
@Component
public class Updates {

    private static final Logger log = LoggerFactory.getLogger(Updates.class);
    private static final Duration CHECK_EVERY = Duration.ofHours(12);
    private static final Duration SETTINGS_CHECK_EVERY = Duration.ofHours(2);
    /** After a failed check — retry sooner. */
    private static final Duration RETRY_AFTER = Duration.ofHours(1);

    /** Latest release: version (without "v") and release page. */
    static final String API = "https://api.github.com/repos/Tiolius/collections-app/releases/latest";
    static final String REPO = "https://github.com/Tiolius/collections-app";
    public record Asset(String url, String digest, long size) {}
    public record Release(String version, String url, Asset asset) {
        public boolean installable() { return asset != null && PortableUpdate.home() != null; }
    }

    static Asset windowsAsset(JsonNode release, String version) {
        if (!release.path("draft").isBoolean() || release.path("draft").asBoolean()
                || !release.path("prerelease").isBoolean() || release.path("prerelease").asBoolean()
                || !release.path("tag_name").asText().equals("v" + version)) return null;
        String name = "CollectionsApp-" + version + "-windows.zip";
        String url = REPO + "/releases/download/v" + version + "/" + name;
        for (JsonNode a : release.path("assets")) {
            long size = a.path("size").asLong();
            String digest = a.path("digest").asText();
            if (name.equals(a.path("name").asText()) && url.equals(a.path("browser_download_url").asText())
                    && digest.matches("sha256:[a-f0-9]{64}") && size > 0 && size <= PortableUpdate.MAX_ZIP)
                return new Asset(url, digest, size);
        }
        return null;
    }

    private final AtomicBoolean installing = new AtomicBoolean();

    void prepareInstall(String version) throws java.io.IOException, InterruptedException {
        Release r = available();
        if (r == null || !r.installable() || !r.version().equals(version) || !installing.compareAndSet(false, true))
            throw new java.io.IOException("Update unavailable or already installing");
        java.nio.file.Path work = null;
        try {
            var home = PortableUpdate.home();
            var data = java.nio.file.Path.of(System.getProperty("DATA_DIR", System.getenv().getOrDefault("DATA_DIR", "data"))).toRealPath();
            for (String part : PortableUpdate.PARTS)
                if (data.startsWith(home.resolve(part).toRealPath())) throw new java.io.IOException("Data inside application files");
            work = java.nio.file.Files.createTempDirectory(home, ".collections-update-");
            var response = http.download(r.asset().url());
            try (var body = response.body()) {
                if (response.statusCode() != 200) throw new java.io.IOException("HTTP " + response.statusCode());
                PortableUpdate.prepare(body, r.asset().size(), r.asset().digest(), version, work);
            }
            PortableUpdate.startHelper(work);
        } catch (Exception e) {
            installing.set(false);
            if (work != null) try { PortableUpdate.discard(work); } catch (java.io.IOException cleanup) { e.addSuppressed(cleanup); }
            log.warn("Could not prepare portable update", e);
            throw e;
        }
    }

    @Value("${updates.url:https://api.github.com/repos/Tiolius/collections-app/releases/latest}")
    private String url;
    @Value("${app.version}")
    private String current;

    private final Http http;
    private final Repo repo;

    public Updates(Http http, Repo repo) {
        this.http = http;
        this.repo = repo;
    }
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicBoolean checking = new AtomicBoolean();
    private volatile Release latest;
    private volatile boolean failed;
    private volatile long nextCheck;
    private long nextSettingsCheck;

    /** The first check runs right after start, so the answer is ready by the first page. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void onStart() {
        available();
    }

    synchronized void setEnabled(boolean enabled) {
        boolean wasEnabled = repo.checkUpdates();
        repo.setCheckUpdates(enabled);
        if (enabled && !wasEnabled) {
            nextCheck = 0;
            refreshIfDue(false);
        }
    }

    /** New version if there is one (otherwise null); also starts a background check if it is time. */
    public synchronized Release available() {
        if (!repo.checkUpdates()) return null;
        refreshIfDue(false);
        Release r = latest;
        return r != null && newer(r.version(), current) ? r : null;
    }

    /** State for "About": check turned off, no answer yet or the last attempt failed. */
    public synchronized String state() {
        if (!repo.checkUpdates()) return "off";
        refreshIfDue(false);
        if (latest == null) return failed ? "failed" : "unknown";
        return newer(latest.version(), current) ? "available" : "latest";
    }

    public Release latest() {
        return latest;
    }

    synchronized void checkFromSettings() {
        if (repo.checkUpdates()) refreshIfDue(true);
    }

    private void refreshIfDue(boolean fromSettings) {
        long now = System.currentTimeMillis();
        boolean backgroundDue = now >= nextCheck;
        if (!backgroundDue && (!fromSettings || now < nextSettingsCheck)) return;
        if (!checking.compareAndSet(false, true)) return;
        nextSettingsCheck = now + SETTINGS_CHECK_EVERY.toMillis();
        Thread.ofVirtual().name("update-check").start(() -> {
            try {
                check(backgroundDue);
            } finally {
                checking.set(false);
            }
        });
    }

    private void check(boolean backgroundDue) {
        try {
            HttpResponse<String> r = http.text(url, "Accept", "application/vnd.github+json");
            if (r.statusCode() != 200) throw new java.io.IOException("HTTP " + r.statusCode());
            JsonNode n = json.readTree(r.body());
            String tag = n.path("tag_name").asText("").replaceFirst("^[vV]", "");
            if (!tag.matches("\\d+(\\.\\d+)*")) throw new java.io.IOException("tag " + tag);
            latest = new Release(tag, n.path("html_url").asText(""), API.equals(url) ? windowsAsset(n, tag) : null);
            failed = false;
            if (backgroundDue) nextCheck = System.currentTimeMillis() + CHECK_EVERY.toMillis();
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            failed = true;
            if (backgroundDue) nextCheck = System.currentTimeMillis() + RETRY_AFTER.toMillis();
            log.debug("Проверка обновлений не удалась: {}", e.toString());
        }
    }

    /** a is newer than b: compared by numbers ("1.10.0" is newer than "1.9.3"); not a version number — not newer. */
    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.replaceFirst("-.*", "").split("\\.");
        try {
            for (int i = 0; i < Math.max(x.length, y.length); i++) {
                long p = i < x.length ? Long.parseLong(x[i]) : 0, q = i < y.length ? Long.parseLong(y[i]) : 0;
                if (p != q) return p > q;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        return false;
    }
}
