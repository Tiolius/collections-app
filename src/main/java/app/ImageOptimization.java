package app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class ImageOptimization {
    private static final String JPEG = "image/jpeg";
    private static final int MAX_SIDE = 1600;
    private static final String JPEG_METADATA = "javax_imageio_jpeg_image_1.0";

    public static final class Job {
        public final String id = UUID.randomUUID().toString();
        public volatile String state = "estimating";
        public volatile int processed, total, count, skipped;
        public volatile long saved;
        private final List<String> candidates = new ArrayList<>();

        public boolean active() {
            return state.equals("estimating") || state.equals("applying");
        }
    }

    private final ImageFiles files;
    private final Map<Long, Job> jobs = new ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService worker =
            Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("image-optimization").factory());

    ImageOptimization(ImageFiles files) {
        this.files = files;
    }

    Job job(long uid) {
        return jobs.get(uid);
    }

    synchronized void estimate(long uid) {
        Job old = job(uid);
        if (old != null && old.active()) return;
        Job job = new Job();
        jobs.put(uid, job);
        worker.submit(() -> process(uid, job, false));
    }

    synchronized void apply(long uid, String id) {
        Job job = job(uid);
        if (job == null || !job.id.equals(id) || !job.state.equals("ready") || job.candidates.isEmpty())
            throw Fail.conflict("cache.optimizeStale");
        job.state = "applying";
        job.processed = job.count = job.skipped = 0;
        job.saved = 0;
        worker.submit(() -> process(uid, job, true));
    }

    private void process(long uid, Job job, boolean apply) {
        try {
            List<String> hashes = apply ? job.candidates : files.optimizableJpegs(uid);
            job.total = hashes.size();
            for (String hash : hashes) {
                try {
                    byte[] original = files.read(new ImageFiles.Pic(hash, JPEG));
                    if (original == null) throw new IOException("Image file is missing");
                    byte[] smaller = shrink(original);
                    if (smaller != null) {
                        long saved;
                        if (apply) {
                            saved = files.replaceJpeg(uid, hash, smaller);
                        } else {
                            job.candidates.add(hash);
                            saved = original.length - smaller.length;
                        }
                        if (saved > 0) {
                            job.saved += saved;
                            job.count++;
                        }
                    }
                } catch (IOException | UncheckedIOException e) {
                    job.skipped++;
                }
                job.processed++;
            }
            if (apply) job.candidates.clear();
            job.state = apply ? "done" : "ready";
        } catch (RuntimeException e) {
            LoggerFactory.getLogger(ImageOptimization.class).warn("Image optimization stopped", e);
            job.candidates.clear();
            job.state = "failed";
        }
    }

    static byte[] shrink(byte[] original) throws IOException {
        if (!JPEG.equals(Repo.imageType(original))) return null;
        var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
        var writer = ImageIO.getImageWritersByFormatName("JPEG").next();
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(original))) {
            reader.setInput(input);
            int side = Math.max(reader.getWidth(0), reader.getHeight(0));
            if (side <= MAX_SIDE) return null;
            var read = reader.getDefaultReadParam();
            int sample = Math.max(1, side / (2 * MAX_SIDE));
            read.setSourceSubsampling(sample, sample, 0, 0);
            var scaled = ImageFiles.scale(reader.read(0, read), MAX_SIDE, false);
            var params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(0.85f);
            var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(scaled), params);
            // Retain the EXIF block carrying the original display orientation.
            var source = (IIOMetadataNode) reader.getImageMetadata(0).getAsTree(JPEG_METADATA);
            var target = (IIOMetadataNode) metadata.getAsTree(JPEG_METADATA);
            var markers = source.getElementsByTagName("unknown");
            for (int i = 0; i < markers.getLength(); i++) {
                var app = (IIOMetadataNode) markers.item(i);
                if ("225".equals(app.getAttribute("MarkerTag")) && app.getUserObject() instanceof byte[] data
                        && data.length >= 6 && data[0] == 'E' && data[1] == 'x' && data[2] == 'i'
                        && data[3] == 'f' && data[4] == 0 && data[5] == 0) {
                    var copy = new IIOMetadataNode("unknown");
                    copy.setAttribute("MarkerTag", app.getAttribute("MarkerTag"));
                    copy.setUserObject(data.clone());
                    target.getElementsByTagName("markerSequence").item(0).appendChild(copy);
                    break;
                }
            }
            metadata.setFromTree(JPEG_METADATA, target);
            var bytes = new ByteArrayOutputStream();
            try (var output = new MemoryCacheImageOutputStream(bytes)) {
                writer.setOutput(output);
                writer.write(null, new IIOImage(scaled, null, metadata), params);
            }
            return bytes.size() < original.length ? bytes.toByteArray() : null;
        } catch (RuntimeException e) {
            throw new IOException("Could not decode or encode the JPEG", e);
        } finally {
            reader.dispose();
            writer.dispose();
        }
    }
}
