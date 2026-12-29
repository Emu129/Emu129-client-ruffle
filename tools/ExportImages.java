import com.jpexs.decompiler.flash.SWF;
import com.jpexs.decompiler.flash.exporters.commonshape.ExportRectangle;
import com.jpexs.decompiler.flash.exporters.commonshape.Matrix;
import com.jpexs.decompiler.flash.tags.DefineSpriteTag;
import com.jpexs.decompiler.flash.tags.base.BoundedTag;
import com.jpexs.decompiler.flash.timeline.DepthState;
import com.jpexs.decompiler.flash.timeline.Timeline;
import com.jpexs.decompiler.flash.types.RECT;
import dev.matrixlab.webp4j.WebPCodec;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Images du site (encyclopédie, ladder, profils, guildes), en WebP, tirées des SWF du client avec FFDec (EMU129-322).
 * Le serveur de la page les donne sur /images/… : elles ne sont dans aucun dépôt.
 *
 *   java -cp 'ffdec/lib/*' tools/ExportImages.java <dossier client> <dossier de sortie>
 *
 * Chaque image est rognée à son dessin puis réduite au carré indiqué, sans être déformée. Une image que FFDec ne sait
 * pas dessiner est sautée : le site montre alors une icône neutre.
 */
public class ExportImages {
    static final String SOURCE = "tools/ExportImages.java", ANSWER = "@image ";

    /** @param size côté du carré où tient l'image, en pixels */
    record Folder(String source, String target, int size) {}

    static final List<Folder> FOLDERS = List.of(
            new Folder("clips/items", "items", 96),
            new Folder("clips/artworks/big", "artworks", 240),
            new Folder("clips/artworks/faces", "faces", 80),
            new Folder("clips/jobs", "jobs", 64),
            new Folder("clips/emblems/back", "emblems/back", 128),
            new Folder("clips/emblems/up", "emblems/up", 128));
    /** Monstres sans illustration : leur dessin immobile en jeu, vu de face puis de côté. */
    static final List<String> STILLS = List.of("staticF", "staticR", "staticS", "staticL");
    /** Agrandissements essayés du premier dessin, plus grand que l'image finale pour que ses bords restent nets. */
    static final int[] OVERSAMPLINGS = {3, 4, 6, 8};
    static final float QUALITY = 85;
    /** Secondes laissées à un dessin ; il en faut d'ordinaire bien moins d'une. */
    static final int TIMEOUT = 10;

    /** @param still le dessin immobile d'un personnage, au lieu du premier plan du fichier */
    record Job(Path source, Path target, int size, boolean still) {

        String line(int oversampling) {
            return String.join("\t", source.toString(), target.toString(), size + "", still + "", oversampling + "");
        }
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 0) {
            work();
            return;
        }
        Path client = Path.of(a[0]), output = Path.of(a[1]);
        int skipped = 0, total = 0;
        for (Folder folder : FOLDERS) {
            Path source = client.resolve(folder.source);
            List<Job> jobs = swfs(source).stream().map(file -> new Job(file, output.resolve(folder.target)
                    .resolve(webp(source.relativize(file).toString())), folder.size, false)).toList();
            int done = run(jobs);
            System.out.println(folder.target + ": " + done + " images of " + jobs.size());
            if (done == 0) throw new IllegalStateException("no image in " + folder.source);
            total += jobs.size();
            skipped += jobs.size() - done;
        }
        List<Job> sprites = swfs(client.resolve("clips/sprites")).stream()
                .filter(file -> file.getParent().endsWith("sprites") && file.getFileName().toString().matches("\\d+\\.swf"))
                .map(file -> new Job(file, output.resolve("artworks").resolve(webp(file.getFileName().toString())), 240, true))
                .filter(job -> !Files.exists(job.target)).toList();
        System.out.println("artworks from sprites: " + run(sprites) + " images of " + sprites.size());
        // Une nouvelle version de FFDec qui ne dessinerait plus rien doit se voir ici, pas sur le site.
        if (skipped * 50 > total) throw new IllegalStateException(skipped + " images of " + total + " skipped");
    }

    /**
     * Le dessin se fait dans d'autres processus : devant certains tracés, Java2D (sun.awt.geom.AreaOp) appelle
     * System.exit. L'image en cours est alors reprise à une autre échelle, où ces tracés ne se touchent plus.
     */
    static int run(List<Job> jobs) throws Exception {
        AtomicInteger next = new AtomicInteger(), done = new AtomicInteger();
        int count = Math.max(1, Runtime.getRuntime().availableProcessors());
        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            List<Future<?>> workers = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                workers.add(pool.submit(() -> {
                    Worker worker = null;
                    for (int n; (n = next.getAndIncrement()) < jobs.size(); ) {
                        String result = null;
                        for (int k = 0; k < OVERSAMPLINGS.length && !"ok".equals(result); k++) {
                            if (worker == null) worker = new Worker();
                            result = worker.ask(jobs.get(n).line(OVERSAMPLINGS[k]));
                            if (result == null) {
                                worker.close();
                                worker = null;
                            }
                        }
                        if ("ok".equals(result)) done.incrementAndGet();
                        else System.out.println("skipped " + jobs.get(n).source + ": " + (result == null ? "crash or timeout" : result));
                    }
                    if (worker != null) worker.close();
                    return null;
                }));
            }
            for (Future<?> worker : workers) worker.get();
        }
        return done.get();
    }

    static final class Worker {
        final Process process;
        final BufferedReader answers;
        final Writer orders;

        Worker() throws IOException {
            String java = ProcessHandle.current().info().command().orElse("java");
            process = new ProcessBuilder(java, "-Djava.awt.headless=true", "--enable-native-access=ALL-UNNAMED", "-Xmx1g",
                    "-cp", System.getProperty("java.class.path"), System.getProperty("jdk.launcher.sourcefile", SOURCE))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            answers = process.inputReader();
            orders = process.outputWriter();
        }

        /** @return « ok », la raison d'un échec, ou null si le processus s'est arrêté */
        String ask(String order) {
            // Quelques dessins occuperaient FFDec pendant des heures : ils comptent comme un arrêt.
            CompletableFuture<Void> limit = CompletableFuture.runAsync(process::destroyForcibly,
                    CompletableFuture.delayedExecutor(TIMEOUT, TimeUnit.SECONDS));
            try {
                orders.write(order + "\n");
                orders.flush();
                for (String line; (line = answers.readLine()) != null; ) if (line.startsWith(ANSWER)) return line.substring(ANSWER.length());
            } catch (IOException e) {
                // processus arrêté
            } finally {
                limit.cancel(false);
            }
            return null;
        }

        void close() {
            process.destroy();
        }
    }

    /** Un processus de dessin : une image par ligne lue, une réponse par image. */
    static void work() throws IOException {
        BufferedReader orders = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = orders.readLine()) != null; ) {
            String[] f = line.split("\t");
            String result = export(Path.of(f[0]), Path.of(f[1]), Integer.parseInt(f[2]), Boolean.parseBoolean(f[3]), Integer.parseInt(f[4]));
            System.out.println(ANSWER + result);
        }
    }

    static String webp(String name) {
        return name.replaceFirst("\\.swf$", ".webp");
    }

    static List<Path> swfs(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            return files.filter(file -> file.toString().endsWith(".swf")).sorted().toList();
        }
    }

    static String export(Path file, Path target, int size, boolean still, int oversampling) {
        try (InputStream in = Files.newInputStream(file)) {
            SWF swf = new SWF(in, false);
            Timeline timeline = still ? still(swf) : swf.getTimeline();
            BufferedImage image = timeline == null ? null : draw(timeline, size, oversampling);
            if (image == null) return "nothing to draw";
            Files.createDirectories(target.getParent());
            Files.write(target, WebPCodec.encodeImage(image, QUALITY));
            return "ok";
        } catch (Exception | Error e) {
            return e.toString().lines().findFirst().orElse("");
        }
    }

    static Timeline still(SWF swf) {
        for (String name : STILLS) {
            if (swf.getCharacterByExportName(name) instanceof DefineSpriteTag sprite) return sprite.getTimeline();
        }
        return null;
    }

    /**
     * @return l'image, ou rien si le dessin est vide. Les illustrations débordent de la scène de leur fichier : le cadre
     *     est celui des dessins, puis celui des pixels visibles, car un masque peut en cacher la plus grande partie.
     */
    static BufferedImage draw(Timeline timeline, int size, int oversampling) {
        RECT all = bounds(timeline);
        if (all == null) return null;
        double zoom = zoom(all, size) * oversampling;
        Rectangle visible = visible(render(timeline, all, zoom));
        if (visible == null) return null;
        double unit = SWF.unitDivisor / zoom;
        RECT frame = new RECT((int) (all.Xmin + (visible.x - 1) * unit), (int) (all.Xmin + (visible.getMaxX() + 1) * unit),
                (int) (all.Ymin + (visible.y - 1) * unit), (int) (all.Ymin + (visible.getMaxY() + 1) * unit));
        BufferedImage image = render(timeline, frame, zoom(frame, size) * oversampling);
        Rectangle exact = visible(image);
        return exact == null ? null : fit(image.getSubimage(exact.x, exact.y, exact.width, exact.height), size);
    }

    static double zoom(RECT rect, int size) {
        return size * SWF.unitDivisor / Math.max(rect.getWidth(), rect.getHeight());
    }

    static BufferedImage render(Timeline timeline, RECT rect, double zoom) {
        return SWF.frameToImageGet(timeline, 0, 0, null, 0, rect, new Matrix(), null, null, zoom, true, 0).getBufferedImage();
    }

    /** Cadre de tout ce que place le premier plan. */
    static RECT bounds(Timeline timeline) {
        RECT all = null;
        for (DepthState layer : timeline.getFrame(0).layers.values()) {
            if (!(timeline.swf.getCharacter(layer.characterId) instanceof BoundedTag drawn)) continue;
            RECT own = drawn.getRect(new HashSet<>());
            if (own.getWidth() <= 0 || own.getHeight() <= 0) continue;
            RECT placed = layer.matrix == null ? own : placed(new Matrix(layer.matrix).transform(new ExportRectangle(own)));
            all = all == null ? placed : new RECT(Math.min(all.Xmin, placed.Xmin), Math.max(all.Xmax, placed.Xmax),
                    Math.min(all.Ymin, placed.Ymin), Math.max(all.Ymax, placed.Ymax));
        }
        return all;
    }

    static RECT placed(ExportRectangle rect) {
        return new RECT((int) Math.floor(rect.xMin), (int) Math.ceil(rect.xMax), (int) Math.floor(rect.yMin), (int) Math.ceil(rect.yMax));
    }

    static Rectangle visible(BufferedImage image) {
        int left = image.getWidth(), top = image.getHeight(), right = -1, bottom = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) >>> 24 < 8) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = y;
            }
        }
        return right < 0 ? null : new Rectangle(left, top, right - left + 1, bottom - top + 1);
    }

    /** Réduit de moitié en moitié : d'un coup, Java2D sauterait des pixels. */
    static BufferedImage fit(BufferedImage image, int size) {
        double scale = (double) size / Math.max(image.getWidth(), image.getHeight());
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        BufferedImage current = image;
        while (current.getWidth() > width || current.getHeight() > height || current == image) {
            int nextWidth = Math.max(width, current.getWidth() / 2), nextHeight = Math.max(height, current.getHeight() / 2);
            BufferedImage next = new BufferedImage(nextWidth, nextHeight, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = next.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(current, 0, 0, nextWidth, nextHeight, null);
            graphics.dispose();
            current = next;
        }
        return current;
    }
}
