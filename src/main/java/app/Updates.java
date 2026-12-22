package app;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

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
    /** After a failed check — retry sooner. */
    private static final Duration RETRY_AFTER = Duration.ofHours(1);

    /** Latest stable release: version (without "v") and its GitHub page. */
    public record Release(String version, String url) {}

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
    private CompletableFuture<String> pending;
    private volatile Release latest;
    private volatile boolean failed;
    private volatile long nextCheck;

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
            refreshIfDue();
        }
    }

    /** New version if there is one (otherwise null); also starts a background check if it is time. */
    public synchronized Release available() {
        if (!repo.checkUpdates()) return null;
        refreshIfDue();
        return availableRelease();
    }

    Release availableRelease() {
        Release r = latest;
        return r != null && newer(r.version(), current) ? r : null;
    }

    /** State for "About": check turned off, no answer yet or the last attempt failed. */
    public synchronized String state() {
        if (!repo.checkUpdates()) return "off";
        refreshIfDue();
        if (latest == null) return failed ? "failed" : "unknown";
        return newer(latest.version(), current) ? "available" : "latest";
    }

    public Release latest() {
        return latest;
    }

    String checkNow() {
        CompletableFuture<String> result;
        synchronized (this) {
            result = startCheck();
        }
        return result.join();
    }

    private void refreshIfDue() {
        if (System.currentTimeMillis() >= nextCheck) startCheck();
    }

    private CompletableFuture<String> startCheck() {
        if (pending == null || pending.isDone())
            pending = CompletableFuture.supplyAsync(this::check, task -> Thread.ofVirtual().name("update-check").start(task));
        return pending;
    }

    private String check() {
        try {
            HttpResponse<String> r = http.text(url, "Accept", "application/vnd.github+json");
            if (r.statusCode() != 200) throw new java.io.IOException("HTTP " + r.statusCode());
            JsonNode n = json.readTree(r.body());
            String tag = n.path("tag_name").asText("").replaceFirst("^[vV]", "");
            if (!tag.matches("\\d+(\\.\\d+)*")) throw new java.io.IOException("tag " + tag);
            if (n.path("draft").asBoolean() || n.path("prerelease").asBoolean())
                throw new java.io.IOException("Latest release is not stable");
            latest = new Release(tag, n.path("html_url").asText(""));
            failed = false;
            nextCheck = System.currentTimeMillis() + CHECK_EVERY.toMillis();
            return newer(tag, current) ? "available" : "latest";
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            failed = true;
            nextCheck = System.currentTimeMillis() + RETRY_AFTER.toMillis();
            log.debug("Проверка обновлений не удалась: {}", e.toString());
            return "failed";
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
