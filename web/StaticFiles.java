package web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPOutputStream;

/** Fichiers du site, avec ce que le navigateur a le droit d'en garder. */
final class StaticFiles {
    private final Path root;
    private final String version;
    private final Map<Path, byte[]> compressed = new ConcurrentHashMap<>();

    StaticFiles(Path root) throws IOException {
        this.root = root;
        this.version = version(root);
    }

    /** Change quand les fichiers changent : date la plus récente des fichiers que chaque construction réécrit. */
    String version() {
        return version;
    }

    static String version(Path root) throws IOException {
        long date = 0;
        for (String name : new String[] {"index.html", "client/loader.swf", "client/modules/core.swf"}) {
            Path f = root.resolve(name);
            if (Files.exists(f)) date = Math.max(date, Files.getLastModifiedTime(f).toMillis());
        }
        return Long.toString(date, 36);
    }

    void serve(OutputStream out, String path, boolean withBody, String since, boolean gzip) throws IOException {
        String prefix = "/v/" + version + "/";
        boolean immutable = path.startsWith(prefix) || path.endsWith(".wasm");    // Ruffle met une empreinte dans ce nom
        if (path.startsWith(prefix)) path = path.substring(prefix.length() - 1);
        String cache = immutable ? "public, max-age=31536000, immutable" : "no-cache";
        if (path.endsWith("/")) path += "index.html";
        Path f;
        try {
            f = root.resolve(path.substring(1)).normalize();
        } catch (InvalidPathException e) {
            f = root;    // le client demande parfois une URL réduite à des guillemets
        }
        if (!f.startsWith(root) || !Files.isRegularFile(f)) {
            Http.text(out, 404, "not found", withBody);
            return;
        }
        // Le navigateur garde les fichiers et demande seulement s'ils ont changé.
        String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(
                Files.getLastModifiedTime(f).toInstant().atOffset(ZoneOffset.UTC));
        if (date.equals(since)) {
            out.write(("HTTP/1.1 304 Not Modified\r\nCache-Control: " + cache + "\r\nLast-Modified: " + date + "\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        } else {
            String lastModified = "Last-Modified: " + date + "\r\n";
            // Les SWF et les sons sont déjà compressés.
            if (gzip && f.toString().matches(".*\\.(js|wasm|html|xml|css)")) {
                byte[] b = compressed.computeIfAbsent(f, StaticFiles::compress);
                Http.header(out, 200, Http.contentType(f.toString()), b.length, cache,
                        new String[] {lastModified, "Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"});
                if (withBody) out.write(b);
            } else {
                Http.header(out, 200, Http.contentType(f.toString()), Files.size(f), cache, new String[] {lastModified});
                if (withBody) Files.copy(f, out);
            }
        }
        out.flush();
    }

    static byte[] compress(Path f) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(b)) {
            Files.copy(f, gz);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }
}
