package web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.GZIPOutputStream;

/** Liste des fichiers de client/ avec leur empreinte, pour la mise à jour des versions de bureau. */
final class ClientManifest {
    private final Path client;
    /** Calculée à la première demande : les fichiers ne changent pas tant que le serveur tourne. */
    private volatile byte[][] content;    // texte, puis le même compressé

    ClientManifest(Path root) {
        client = root.resolve("client");
    }

    /**
     * Une ligne par fichier de client/ : empreinte SHA-256, taille, puis chemin relatif avec des « / ».
     * Le chemin vient en dernier, car il peut contenir des espaces.
     */
    void serve(OutputStream out, boolean withBody, boolean gzip) throws IOException {
        byte[][] m = content;
        if (m == null) {
            synchronized (this) {
                if (content == null) {
                    byte[] plain = build();
                    content = new byte[][] {plain, gzip(plain)};
                }
                m = content;
            }
        }
        byte[] body = gzip ? m[1] : m[0];
        Http.header(out, 200, "text/plain; charset=utf-8", body.length, "no-cache",
                gzip ? new String[] {"Content-Encoding: gzip\r\nVary: Accept-Encoding\r\n"} : new String[0]);
        if (withBody) out.write(body);
        out.flush();
    }

    private byte[] build() throws IOException {
        StringBuilder b = new StringBuilder();
        try (var files = Files.walk(client)) {
            for (Path f : files.filter(Files::isRegularFile).sorted().toList()) {
                String name = client.relativize(f).toString().replace('\\', '/');
                b.append(sha256(f)).append(' ').append(Files.size(f)).append(' ').append(name).append('\n');
            }
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(Path f) throws IOException {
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

    private static byte[] gzip(byte[] data) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(b)) {
            gz.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return b.toByteArray();
    }
}
