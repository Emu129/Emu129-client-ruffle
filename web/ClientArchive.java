package web;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Archive .tar du client, pour une première installation : 27 000 fichiers en un seul téléchargement. Les fichiers
 * sont déjà compressés (5 % à gagner), l'assembler ici évite de les stocker deux fois dans l'image.
 *
 * L'ordre et la taille de chaque fichier viennent de files.txt : l'Uplauncher sait où commence chacun, et reprend un
 * téléchargement interrompu avec « Range: bytes=<début>- ».
 */
final class ClientArchive {
    static final int TAR_BLOCK = 512;

    private final Path root;

    ClientArchive(Path root) {
        this.root = root;
    }

    void serve(OutputStream socket, boolean withBody, String range) throws IOException {
        Path list = root.resolve("game/files.txt");
        if (!Files.isRegularFile(list)) {
            Http.text(socket, 404, "not found", withBody);
            return;
        }
        record Entry(String name, long size) {
        }
        long wanted = rangeStart(range);
        long start = 0;    // reste à 0, donc archive entière, si la reprise demandée ne tombe pas au début d'un fichier
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        for (String line : Files.readAllLines(list)) {
            String[] p = line.split(" ", 3);
            Entry e = new Entry(p[2], Long.parseLong(p[1]));
            if (total == wanted) {
                start = wanted;
                entries.clear();
            }
            entries.add(e);
            total += TAR_BLOCK + e.size() + tarPadding(e.size());
        }
        total += 2 * TAR_BLOCK;    // deux blocs vides terminent l'archive
        // X-Accel-Buffering : nginx transmet au fur et à mesure, sans copier l'archive sur son disque.
        String extra = "X-Accel-Buffering: no\r\nAccept-Ranges: bytes\r\n";
        if (start > 0) extra += "Content-Range: bytes " + start + "-" + (total - 1) + "/" + total + "\r\n";
        Http.header(socket, start > 0 ? 206 : 200, "application/x-tar", total - start, "no-cache", new String[] {extra});
        if (withBody) {
            OutputStream out = new BufferedOutputStream(socket, 65_536);
            for (Entry e : entries) {
                out.write(tarHeader(e.name(), e.size()));
                Files.copy(root.resolve("client").resolve(e.name()), out);
                out.write(new byte[tarPadding(e.size())]);
            }
            out.write(new byte[2 * TAR_BLOCK]);
            out.flush();
        }
        socket.flush();
    }

    /** Début demandé par « Range: bytes=<début>- », 0 sans cet en-tête ou s'il a une autre forme. */
    static long rangeStart(String range) {
        return range != null && range.matches("bytes=[0-9]{1,15}-") ? Long.parseLong(range.substring(6, range.length() - 1)) : 0;
    }

    static int tarPadding(long size) {
        return (int) ((TAR_BLOCK - size % TAR_BLOCK) % TAR_BLOCK);
    }

    /** En-tête ustar d'un fichier ordinaire. */
    static byte[] tarHeader(String name, long size) throws IOException {
        byte[] path = name.getBytes(StandardCharsets.UTF_8);
        if (path.length > 100) throw new IOException("path too long for the archive: " + name);
        byte[] h = new byte[TAR_BLOCK];
        System.arraycopy(path, 0, h, 0, path.length);
        // droits, propriétaire, groupe, taille, date, somme de contrôle (des espaces pendant son calcul), type fichier
        byte[] fields = String.format("0000644\0%07o\0%07o\0%011o\0%011o\0        0", 0, 0, size, 0)
                .getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(fields, 0, h, 100, fields.length);
        byte[] magic = "ustar\00000".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(magic, 0, h, 257, magic.length);
        int sum = 0;
        for (byte b : h) sum += b & 0xff;
        System.arraycopy(String.format("%06o\0 ", sum).getBytes(StandardCharsets.ISO_8859_1), 0, h, 148, 8);
        return h;
    }
}
