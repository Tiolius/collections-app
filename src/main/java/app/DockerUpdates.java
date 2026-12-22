package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Exchanges update requests and status with the opt-in updater on the Docker host. */
@Component
public class DockerUpdates {
    private final Path directory;

    public DockerUpdates(@Value("${docker.updater.directory:}") String directory) {
        this.directory = directory.isBlank() ? null : Path.of(directory);
    }

    boolean enabled() {
        return directory != null && Files.isWritable(directory.resolve("inbox"))
                && Files.isReadable(directory.resolve("status"));
    }

    String request(String version) throws IOException {
        if (!enabled() || !version.matches("[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}"))
            throw new IOException("Docker update unavailable");
        String id = UUID.randomUUID().toString();
        Path inbox = directory.resolve("inbox");
        Path temporary = Files.createTempFile(inbox, "request-", ".tmp");
        try {
            Files.writeString(temporary, id + " " + version + "\n", StandardOpenOption.WRITE);
            // Publish a complete request; fail if another request is still present.
            Files.createLink(inbox.resolve("request"), temporary);
            return id;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public String status() {
        if (directory == null) return "";
        try {
            String status = Files.readString(directory.resolve("status/current")).strip();
            return status.matches("[0-9a-f-]{36} (building|restarting|failed|done)") ? status : "";
        } catch (IOException ignored) {
            return "";
        }
    }
}
