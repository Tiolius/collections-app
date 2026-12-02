package app;

import java.nio.file.*;

/** Runs from the installed JVM (which locks its DLLs) in the Windows packaging smoke test. */
public final class PortableUpdateSmoke {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory(Path.of(args[0]), ".collections-update-");
        Path zip = Path.of(args[1]);
        try (var in = Files.newInputStream(zip)) {
            PortableUpdate.prepare(in, Files.size(zip), "sha256:" + args[2], args[3], work);
        }
        PortableUpdate.startHelper(work);
        // Exiting releases the runtime and allows the helper to replace it and launch CollectionsApp.exe.
    }
}
