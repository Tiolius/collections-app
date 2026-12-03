package app;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** Staging and the standalone helper. The helper runs outside the live runtime after its parent exits. */
public final class PortableUpdate {
    static final List<String> PARTS = List.of("CollectionsApp.exe", "app", "runtime");
    static final long MAX_ZIP = 256L << 20;
    static final long MAX_IMAGE = 1L << 30;

    static Path home() {
        String launcher = System.getProperty("jpackage.app-path");
        if (launcher == null || !System.getProperty("os.name").startsWith("Windows")) return null;
        Path exe = Path.of(launcher).toAbsolutePath();
        return exe.getFileName().toString().equalsIgnoreCase(PARTS.getFirst()) ? exe.getParent() : null;
    }

    static void prepare(InputStream download, long size, String digest, String version, Path work) throws IOException {
        if (size <= 0 || size > MAX_ZIP) throw new IOException("Invalid archive size");
        Path zip = work.resolve("release.zip");
        MessageDigest sha;
        try { sha = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
        try (OutputStream out = new DigestOutputStream(Files.newOutputStream(zip, StandardOpenOption.CREATE_NEW), sha)) {
            if (copy(download, out, size) != size) throw new IOException("Incomplete archive");
        }
        if (!("sha256:" + HexFormat.of().formatHex(sha.digest())).equals(digest)) throw new IOException("Archive digest mismatch");
        Path image = Files.createDirectory(work.resolve("new"));
        long remaining = MAX_IMAGE;
        Set<String> names = new HashSet<>();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            if (file.size() > 20000) throw new IOException("Too many entries");
            for (var entries = file.entries(); entries.hasMoreElements();) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
                if (name.equals("CollectionsApp") && entry.isDirectory()) continue;
                String[] path = name.split("/", -1);
                if (path.length < 2 || !path[0].equals("CollectionsApp") || !PARTS.contains(path[1])
                        || !names.add(name.toLowerCase(Locale.ROOT))) throw new IOException("Unexpected archive entry");
                Path target = image;
                for (int i = 1; i < path.length; i++) {
                    String p = path[i];
                    if (!p.matches("[A-Za-z0-9._+ -]+") || p.endsWith(".") || p.endsWith(" ")
                            || p.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?"))
                        throw new IOException("Invalid Windows filename");
                    target = target.resolve(p);
                }
                if (entry.isDirectory()) Files.createDirectories(target);
                else {
                    Files.createDirectories(target.getParent());
                    try (var input = file.getInputStream(entry);
                         var output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                        remaining -= copy(input, output, remaining);
                    }
                }
            }
        }
        for (String required : List.of("CollectionsApp.exe", "app/app.jar", "app/CollectionsApp.cfg",
                "runtime/bin/javaw.exe", "runtime/bin/server/jvm.dll", "runtime/lib/modules"))
            if (!Files.isRegularFile(image.resolve(required)) || Files.size(image.resolve(required)) == 0)
                throw new IOException("Missing " + required);
        if (!Files.readAllLines(image.resolve("app/CollectionsApp.cfg")).contains("java-options=-Djpackage.app-version=" + version))
            throw new IOException("Launcher version mismatch");
        Files.delete(zip);
    }

    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        for (int n; (n = in.read(buffer)) != -1;) {
            total += n;
            if (total > limit) throw new IOException("Size limit exceeded");
            out.write(buffer, 0, n);
        }
        return total;
    }

    static void startHelper(Path work) throws IOException, InterruptedException {
        // A private runtime keeps the live and staged DLLs free for renaming on Windows.
        Path runtime = work.resolve("new/runtime"), helper = work.resolve("helper");
        Files.createDirectory(helper);
        try (var paths = Files.walk(runtime)) {
            for (Path source : paths.toList()) {
                Path target = helper.resolve(runtime.relativize(source));
                if (source.equals(runtime)) continue;
                if (Files.isDirectory(source)) Files.createDirectory(target);
                else Files.copy(source, target);
            }
        }
        Path classes = Files.createDirectories(work.resolve("classes/app"));
        try (var bytes = PortableUpdate.class.getResourceAsStream("PortableUpdate.class")) {
            Files.copy(Objects.requireNonNull(bytes), classes.resolve("PortableUpdate.class"));
        }
        ProcessBuilder builder = new ProcessBuilder(helper.resolve("bin/javaw.exe").toString(), "-cp", work.resolve("classes").toString(),
                PortableUpdate.class.getName(), Long.toString(ProcessHandle.current().pid()))
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(work.resolve("update.log").toFile());
        builder.environment().put("COLLECTIONS_RESTART_PORT", System.getProperty("server.port", ""));
        Process process = builder.start();
        for (int i = 0; i < 200 && process.isAlive(); i++) {
            if (Files.exists(work.resolve("ready"))) return;
            Thread.sleep(100);
        }
        process.destroyForcibly();
        throw new IOException("Update helper did not start");
    }

    public static void main(String[] args) throws Exception {
        Path work = Path.of("").toRealPath();
        ProcessHandle parent = ProcessHandle.of(Long.parseLong(args[0])).orElseThrow();
        Files.createFile(work.resolve("ready"));
        parent.onExit().get(120, java.util.concurrent.TimeUnit.SECONDS);
        install(work, () -> {
            Path home = work.getParent();
            ProcessBuilder next = new ProcessBuilder(home.resolve(PARTS.getFirst()).toString()).directory(home.toFile());
            next.environment().put("COLLECTIONS_UPDATE_FOLDER", work.getFileName().toString());
            next.start();
            return null;
        });
    }

    static void install(Path work, java.util.concurrent.Callable<Void> restart) throws Exception {
        Path home = work.getParent(), backup = Files.createDirectory(work.resolve("previous"));
        List<String> saved = new ArrayList<>(), installed = new ArrayList<>();
        try {
            for (String name : PARTS) {
                Files.move(home.resolve(name), backup.resolve(name), StandardCopyOption.ATOMIC_MOVE);
                saved.add(name);
            }
            // Expose the launcher last, once its runtime and application are in place.
            for (String name : PARTS.reversed()) {
                Files.move(work.resolve("new").resolve(name), home.resolve(name), StandardCopyOption.ATOMIC_MOVE);
                installed.add(name);
            }
            restart.call();
        } catch (Exception failure) {
            for (String name : installed.reversed()) {
                try { Files.move(home.resolve(name), work.resolve("new").resolve(name)); }
                catch (IOException e) { failure.addSuppressed(e); }
            }
            for (String name : saved.reversed()) {
                try { Files.move(backup.resolve(name), home.resolve(name)); }
                catch (IOException e) { failure.addSuppressed(e); }
            }
            throw failure;
        }
    }

    /** Only the replacement launcher gets this exact directory name. Failed updates keep their backups. */
    static void cleanupAfterRestart(Path home, String name) {
        if (name == null || !name.matches("[.]collections-update-[0-9]+")) return;
        Path work = home.resolve(name);
        if (!Files.isDirectory(work, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(work.resolve("ready"), LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(work.resolve("previous/CollectionsApp.exe"), LinkOption.NOFOLLOW_LINKS)) return;
        Thread.ofVirtual().name("update-cleanup").start(() -> {
            // The helper JVM and virus scanners may briefly retain Windows file handles.
            for (int attempt = 0; attempt < 30; attempt++) {
                try {
                    discard(work);
                    return;
                } catch (IOException e) {
                    if (attempt == 29) System.getLogger("update-cleanup").log(System.Logger.Level.WARNING, work.toString(), e);
                    try { Thread.sleep(1000); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return; }
                }
            }
        });
    }

    static void discard(Path work) throws IOException {
        try (var paths = Files.walk(work)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
