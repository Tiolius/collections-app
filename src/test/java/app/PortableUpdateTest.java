package app;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PortableUpdateTest {
    @TempDir Path home;
    private static final String VERSION = "1.26.0";

    private byte[] archive(String extra) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (String name : List.of("CollectionsApp.exe", "app/app.jar", "runtime/bin/javaw.exe",
                    "runtime/bin/server/jvm.dll", "runtime/lib/modules", "app/CollectionsApp.cfg", extra)) {
                if (name.isEmpty()) continue;
                zip.putNextEntry(new ZipEntry("CollectionsApp/" + name));
                zip.write((name.endsWith(".cfg") ? "java-options=-Djpackage.app-version=" + VERSION : "new").getBytes());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private Path stage(String extra) throws Exception {
        var work = Files.createTempDirectory(home, ".update-");
        var bytes = archive(extra);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        PortableUpdate.prepare(new ByteArrayInputStream(bytes), bytes.length, "sha256:" + hash, VERSION, work);
        return work;
    }

    private void existing() throws IOException {
        Files.writeString(home.resolve("CollectionsApp.exe"), "old");
        for (String name : List.of("app", "runtime", "data", "logs")) {
            Files.createDirectory(home.resolve(name));
            Files.writeString(home.resolve(name).resolve("original"), name);
        }
        Files.writeString(home.resolve("settings.ini"), "personal");
    }

    private void personalFiles() throws IOException {
        for (String name : List.of("data", "logs")) assertThat(home.resolve(name + "/original")).hasContent(name);
        assertThat(home.resolve("settings.ini")).hasContent("personal");
    }

    @Test void installsOnlyApplicationPartsAndKeepsBackup() throws Exception {
        existing();
        Path work = stage("");
        PortableUpdate.install(work, () -> {
            assertThat(home.resolve("CollectionsApp.exe")).hasContent("new");
            assertThat(home.resolve("app/app.jar")).hasContent("new");
            personalFiles();
            return null;
        });
        assertThat(work.resolve("previous/CollectionsApp.exe")).hasContent("old");
        personalFiles();
    }

    @Test void restoresAfterFailedRestartOrPartialReplacement() throws Exception {
        existing();
        for (boolean partial : List.of(false, true)) {
            Path work = stage("");
            if (partial) Files.delete(work.resolve("new/CollectionsApp.exe"));
            assertThatThrownBy(() -> PortableUpdate.install(work, () -> { throw new IOException("restart"); }))
                    .isInstanceOf(IOException.class);
            assertThat(home.resolve("CollectionsApp.exe")).hasContent("old");
            for (String dir : List.of("app", "runtime")) assertThat(home.resolve(dir + "/original")).hasContent(dir);
            personalFiles();
        }
    }

    @Test void rejectsUnexpectedFilesAndCorruptDownloadBeforeInstallation() throws Exception {
        existing();
        for (String name : List.of("data/app.db", "app/../data/file", "app/NUL.txt", "app/evil:stream"))
            assertThatThrownBy(() -> stage(name)).isInstanceOf(IOException.class);
        byte[] bytes = archive("");
        assertThatThrownBy(() -> PortableUpdate.prepare(new ByteArrayInputStream(bytes), bytes.length,
                "sha256:" + "0".repeat(64), VERSION, Files.createTempDirectory(home, ".update-")))
                .isInstanceOf(IOException.class).hasMessageContaining("digest");
        assertThat(home.resolve("CollectionsApp.exe")).hasContent("old");
        personalFiles();
    }

    @Test void selectsOnlyTheOfficialStableWindowsAsset() {
        var release = new ObjectMapper().createObjectNode();
        release.put("draft", false).put("prerelease", false).put("tag_name", "v" + VERSION);
        String name = "CollectionsApp-" + VERSION + "-windows.zip";
        var asset = release.putArray("assets").addObject();
        asset.put("name", name).put("browser_download_url", Updates.REPO + "/releases/download/v" + VERSION + "/" + name)
                .put("digest", "sha256:" + "1".repeat(64)).put("size", 100);
        assertThat(Updates.windowsAsset(release, VERSION)).isNotNull();
        release.put("prerelease", true);
        assertThat(Updates.windowsAsset(release, VERSION)).isNull();
        release.put("prerelease", false);
        asset.put("browser_download_url", "https://example.org/" + name);
        assertThat(Updates.windowsAsset(release, VERSION)).isNull();
    }
}
