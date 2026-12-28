package relay;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

/**
 * Met le client de bureau au niveau de la version navigateur, avant de le lancer.
 *
 * Le site publie la liste de ses fichiers (/client-manifest.txt). Les fichiers différents sont téléchargés dans
 * .update/, vérifiés, puis mis en place tous ensemble : le client n'est jamais à moitié à jour. Sans réseau, ou si
 * quelque chose échoue, le client se lance tel qu'il est.
 */
final class ClientUpdater {
    /** Propres à la version de bureau (serveurs proposés), jamais remplacés par ceux du site. */
    static final Set<String> LOCAL_FILES = Set.of("config.xml", "server.txt");
    static final String STAGING = ".update";
    /** Empreintes déjà calculées, pour ne relire que les fichiers modifiés depuis la dernière fois. */
    static final String INDEX = ".update-index";
    static final int PARALLEL_DOWNLOADS = 6;

    record Entry(String hash, long size, String path) {
    }

    record Known(String hash, long size, long modified) {
    }

    private final String server;
    private final Path client;
    private final HttpClient http;
    private final RelayLog log;

    ClientUpdater(String server, Path client, HttpClient http, RelayLog log) {
        this.server = server;
        this.client = client.toAbsolutePath().normalize();
        this.http = http;
        this.log = log;
    }

    void update() {
        try {
            deleteTree(client.resolve(STAGING));
            List<Entry> remote = fetchManifest();
            Map<String, Known> index = readIndex();
            List<Entry> missing = new ArrayList<>();
            for (Entry e : remote) {
                if (!e.hash().equals(localHash(e.path(), index))) missing.add(e);
            }
            if (missing.isEmpty()) {
                writeIndex(remote, index);
                log.log("Client up to date (" + remote.size() + " files)");
                return;
            }
            long total = missing.stream().mapToLong(Entry::size).sum();
            log.log("Client update: " + missing.size() + " files, " + total / 1024 + " KiB");
            try (Progress progress = Progress.open(total, log)) {
                download(missing, progress);
            }
            for (Entry e : missing) {
                Path target = resolve(e.path());
                Files.createDirectories(target.getParent());
                Files.move(client.resolve(STAGING).resolve(e.path()), target, StandardCopyOption.REPLACE_EXISTING);
            }
            writeIndex(remote, index);
            log.log("Client updated");
        } catch (Exception e) {
            log.log("Client not updated, it starts as it is", e);
        } finally {
            try {
                deleteTree(client.resolve(STAGING));
            } catch (IOException e) {
                log.log("Cannot delete " + STAGING, e);
            }
        }
    }

    List<Entry> fetchManifest() throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(server + "/client-manifest.txt"))
                .header("Accept-Encoding", "gzip").timeout(Duration.ofSeconds(15)).build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) throw new IOException(response.statusCode() + " for " + request.uri());
            boolean gzip = response.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
            String text = new String((gzip ? new GZIPInputStream(body) : body).readAllBytes(), StandardCharsets.UTF_8);
            List<Entry> entries = new ArrayList<>();
            for (String line : text.split("\n")) {
                if (line.isBlank()) continue;
                String[] p = line.split(" ", 3);
                if (p.length != 3 || !p[0].matches("[0-9a-f]{64}") || !p[1].matches("[0-9]{1,12}")) {
                    throw new IOException("Invalid manifest line: " + line);
                }
                resolve(p[2]);    // refuse un chemin qui sortirait du dossier
                if (!LOCAL_FILES.contains(p[2])) entries.add(new Entry(p[0], Long.parseLong(p[1]), p[2]));
            }
            if (entries.isEmpty()) throw new IOException("Empty manifest");
            return entries;
        }
    }

    /** Empreinte du fichier local, null s'il n'existe pas. Relue seulement si sa taille ou sa date a changé. */
    String localHash(String path, Map<String, Known> index) throws IOException {
        Path f = resolve(path);
        if (!Files.isRegularFile(f)) return null;
        long size = Files.size(f);
        long modified = Files.getLastModifiedTime(f).toMillis();
        Known known = index.get(path);
        if (known != null && known.size() == size && known.modified() == modified) return known.hash();
        String hash = sha256(f);
        index.put(path, new Known(hash, size, modified));
        return hash;
    }

    void download(List<Entry> entries, Progress progress) throws Exception {
        Path staging = client.resolve(STAGING);
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_DOWNLOADS);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (Entry e : entries) {
                tasks.add(pool.submit(() -> {
                    Path target = staging.resolve(e.path());
                    Files.createDirectories(target.getParent());
                    HttpRequest request = HttpRequest.newBuilder(fileUri(e.path()))
                            .timeout(Duration.ofMinutes(2)).build();
                    HttpResponse<Path> response = http.send(request, HttpResponse.BodyHandlers.ofFile(target));
                    if (response.statusCode() != 200) throw new IOException(response.statusCode() + " for " + request.uri());
                    if (!sha256(target).equals(e.hash())) throw new IOException("Wrong content for " + e.path());
                    progress.advance(e.size());
                    return null;
                }));
            }
            for (Future<?> task : tasks) task.get();
        } finally {
            pool.shutdownNow();
        }
    }

    URI fileUri(String path) throws URISyntaxException {
        URI base = URI.create(server);
        return new URI(base.getScheme(), null, base.getHost(), base.getPort(), "/client/" + path, null, null);
    }

    Path resolve(String path) throws IOException {
        Path f = client.resolve(path).normalize();
        if (!f.startsWith(client) || f.equals(client) || f.startsWith(client.resolve(STAGING))) {
            throw new IOException("Path refused: " + path);
        }
        return f;
    }

    Map<String, Known> readIndex() {
        Map<String, Known> index = new HashMap<>();
        try {
            for (String line : Files.readAllLines(client.resolve(INDEX), StandardCharsets.UTF_8)) {
                String[] p = line.split(" ", 4);
                if (p.length == 4) index.put(p[3], new Known(p[0], Long.parseLong(p[1]), Long.parseLong(p[2])));
            }
        } catch (IOException | RuntimeException e) {
            // pas encore d'index, ou illisible : les empreintes seront recalculées
        }
        return index;
    }

    void writeIndex(List<Entry> remote, Map<String, Known> index) throws IOException {
        List<String> lines = new ArrayList<>();
        for (Entry e : remote) {
            localHash(e.path(), index);    // dates des fichiers qui viennent d'être mis en place
            Known k = index.get(e.path());
            if (k != null) lines.add(k.hash() + " " + k.size() + " " + k.modified() + " " + e.path());
        }
        Files.write(client.resolve(INDEX), lines, StandardCharsets.UTF_8);
    }

    static String sha256(Path f) throws IOException {
        try (InputStream in = Files.newInputStream(f)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65_536];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
        }
    }

    /** Petite fenêtre de progression, pour que le joueur ne relance pas le jeu en croyant qu'il ne s'ouvre pas. */
    static final class Progress implements AutoCloseable {
        private final long total;
        private final AtomicLong done = new AtomicLong();
        private JFrame frame;
        private JProgressBar bar;
        private JLabel label;

        private Progress(long total) {
            this.total = Math.max(total, 1);
        }

        static Progress open(long total, RelayLog log) {
            Progress p = new Progress(total);
            if (GraphicsEnvironment.isHeadless()) return p;
            try {
                SwingUtilities.invokeAndWait(p::show);
            } catch (Exception | Error e) {
                log.log("No update window: " + e);
            }
            return p;
        }

        private void show() {
            frame = new JFrame("Dofus");
            label = new JLabel(text());
            bar = new JProgressBar(0, 1000);
            JPanel panel = new JPanel(new java.awt.BorderLayout(0, 10));
            panel.setBorder(new EmptyBorder(16, 20, 16, 20));
            panel.add(label, java.awt.BorderLayout.NORTH);
            panel.add(bar, java.awt.BorderLayout.CENTER);
            frame.setContentPane(panel);
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.setSize(380, 110);
            frame.setResizable(false);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        }

        private String text() {
            return String.format(java.util.Locale.FRANCE, "Mise à jour du jeu… %.1f / %.1f Mo", done.get() / 1e6, total / 1e6);
        }

        void advance(long bytes) {
            done.addAndGet(bytes);
            if (frame == null) return;
            SwingUtilities.invokeLater(() -> {
                bar.setValue((int) (done.get() * 1000 / total));
                label.setText(text());
            });
        }

        @Override
        public void close() {
            if (frame != null) SwingUtilities.invokeLater(frame::dispose);
        }
    }
}
