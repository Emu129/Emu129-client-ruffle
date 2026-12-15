import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * Contournement Ruffle : dans Flash Player, importer UN symbole d'une bibliothèque partagée
 * (ImportAssets) rend tous ses symboles exportés utilisables par attachMovie. Ruffle n'enregistre
 * que les noms listés. Cet outil réécrit chaque SWF qui importe (ground.swf, objects.swf...) pour
 * lister explicitement tous les symboles exportés par la bibliothèque visée.
 *
 * java WidenImports <dossier client>   (modifie les SWF en place, garde une copie .before-ruffle)
 */
public class WidenImports {
    static Path client;

    public static void main(String[] a) throws Exception {
        client = Paths.get(a[0]).toAbsolutePath();
        List<Path> swfs;
        try (Stream<Path> s = Files.walk(client)) {
            swfs = s.filter(p -> p.toString().endsWith(".swf")).collect(Collectors.toList());
        }
        for (Path p : swfs) process(p);
    }

    static byte[] body(byte[] f) throws Exception {
        if (f[0] == 'F') return Arrays.copyOfRange(f, 8, f.length);
        if (f[0] != 'C') return null;
        Inflater inf = new Inflater();
        inf.setInput(f, 8, f.length - 8);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        while (!inf.finished()) { int n = inf.inflate(b); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; o.write(b, 0, n); }
        return o.toByteArray();
    }

    static int tagsStart(byte[] d) { int nbits = (d[0] & 0xff) >> 3; return (5 + nbits * 4 + 7) / 8 + 4; }

    record Tag(int code, int start, int len, int headerPos) {}

    static List<Tag> tags(byte[] d) {
        List<Tag> l = new ArrayList<>();
        int p = tagsStart(d);
        while (p + 2 <= d.length) {
            int t0 = p;
            int h = (d[p] & 0xff) | (d[p + 1] & 0xff) << 8; p += 2;
            int code = h >> 6, len = h & 0x3f;
            if (len == 0x3f) { len = u32(d, p); p += 4; }
            l.add(new Tag(code, p, len, t0));
            p += len;
            if (code == 0) break;
        }
        return l;
    }

    static int u16(byte[] d, int p) { return (d[p] & 0xff) | (d[p + 1] & 0xff) << 8; }
    static int u32(byte[] d, int p) { return u16(d, p) | u16(d, p + 2) << 16; }

    static String string(byte[] d, int[] p) {
        int s = p[0];
        while (d[p[0]] != 0) p[0]++;
        String r = new String(d, s, p[0] - s, java.nio.charset.StandardCharsets.UTF_8);
        p[0]++;
        return r;
    }

    static List<String> exports(Path lib) throws Exception {
        byte[] d = body(Files.readAllBytes(lib));
        List<String> names = new ArrayList<>();
        for (Tag t : tags(d)) if (t.code == 56) {
            int[] p = {t.start};
            int n = u16(d, p[0]); p[0] += 2;
            for (int i = 0; i < n; i++) { p[0] += 2; names.add(string(d, p)); }
        }
        return names;
    }

    static List<String> importsOf(Path lib) throws Exception {
        Path o = lib.resolveSibling(lib.getFileName() + ".before-ruffle");
        byte[] d = body(Files.readAllBytes(Files.exists(o) ? o : lib));
        List<String> r = new ArrayList<>();
        if (d == null) return r;
        for (Tag t : tags(d)) if (t.code == 57 || t.code == 71) { int[] p = {t.start}; r.add(string(d, p)); }
        return r;
    }

    static void writeImport(ByteArrayOutputStream output, int code, String url, byte[] reserved, Map<String, Integer> names) throws IOException {
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        c.write(url.getBytes("UTF-8")); c.write(0);
        c.write(reserved);
        c.write(names.size() & 0xff); c.write(names.size() >> 8);
        for (var e : names.entrySet()) {
            c.write(e.getValue() & 0xff); c.write(e.getValue() >> 8);
            c.write(e.getKey().getBytes("UTF-8")); c.write(0);
        }
        byte[] cb = c.toByteArray();
        int h = code << 6 | 0x3f;
        output.write(h & 0xff); output.write(h >> 8);
        output.write(cb.length & 0xff); output.write(cb.length >> 8 & 0xff); output.write(cb.length >> 16 & 0xff); output.write(cb.length >> 24 & 0xff);
        output.write(cb);
    }

    static void process(Path f) throws Exception {
        Path original = f.resolveSibling(f.getFileName() + ".before-ruffle");
        byte[] raw = Files.readAllBytes(Files.exists(original) ? original : f);
        byte[] d = body(raw);
        if (d == null) return;
        List<Tag> ts = tags(d);
        if (ts.stream().noneMatch(t -> t.code == 57 || t.code == 71)) return;

        // plus grand identifiant de caractère utilisé (approximation : on part haut)
        int nextId = 40000;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int hdr = tagsStart(d);
        output.write(d, 0, hdr);
        int added = 0;
        // noms déjà définis dans ce SWF ou déjà importés : on ne les importe pas une 2e fois
        Set<String> known = new HashSet<>();
        for (Tag t : ts) if (t.code == 56) {
            int[] p = {t.start}; int n = u16(d, p[0]); p[0] += 2;
            for (int i = 0; i < n; i++) { p[0] += 2; known.add(string(d, p)); }
        }
        Set<String> seenUrls = new HashSet<>();
        for (Tag t : ts) if (t.code == 57 || t.code == 71) { int[] p = {t.start}; seenUrls.add(string(d, p)); }
        for (Tag t : ts) {
            if (t.code != 57 && t.code != 71) { output.write(d, t.headerPos, t.start + t.len - t.headerPos); continue; }
            int[] p = {t.start};
            String url = string(d, p);
            int extra = t.code == 71 ? 2 : 0;
            byte[] reserved = Arrays.copyOfRange(d, p[0], p[0] + extra);
            p[0] += extra;
            int n = u16(d, p[0]); p[0] += 2;
            LinkedHashMap<String, Integer> names = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) { int id = u16(d, p[0]); p[0] += 2; String nm = string(d, p); names.put(nm, id); known.add(nm); }
            Path lib = client.resolve(url.replace('\\', '/'));
            List<String> nestedUrls = new ArrayList<>();
            if (Files.isRegularFile(lib)) {
                for (String name : exports(lib)) if (known.add(name)) { names.put(name, nextId++); added++; }
                nestedUrls.addAll(importsOf(lib));
            } else System.out.println("  missing library: " + url);
            writeImport(output, t.code, url, reserved, names);
            // Flash rend aussi visibles les symboles que la bibliothèque importe elle-même
            // (sprite -> accessories.swf -> a1..a4.swf) : on les importe directement.
            Deque<String> queue = new ArrayDeque<>(nestedUrls);
            while (!queue.isEmpty()) {
                String u = queue.poll();
                if (!seenUrls.add(u)) continue;
                Path l2 = client.resolve(u.replace('\\', '/'));
                if (!Files.isRegularFile(l2)) continue;
                LinkedHashMap<String, Integer> n2 = new LinkedHashMap<>();
                for (String name : exports(l2)) if (known.add(name)) { n2.put(name, nextId++); added++; }
                if (!n2.isEmpty()) writeImport(output, 57, u, new byte[0], n2);
                queue.addAll(importsOf(l2));
            }
        }
        if (added == 0) {
            if (Files.exists(original)) { Files.copy(original, f, StandardCopyOption.REPLACE_EXISTING); Files.delete(original); }
            return;
        }
        if (nextId > 65535) throw new IllegalStateException("too many symbols in " + f);
        byte[] nc = output.toByteArray();
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write(new byte[]{'C', 'W', 'S', raw[3]});
        int total = nc.length + 8;
        file.write(total & 0xff); file.write(total >> 8 & 0xff); file.write(total >> 16 & 0xff); file.write(total >> 24 & 0xff);
        try (DeflaterOutputStream z = new DeflaterOutputStream(file, new Deflater(9))) { z.write(nc); }
        Path backup = f.resolveSibling(f.getFileName() + ".before-ruffle");
        if (!Files.exists(backup)) Files.copy(f, backup);
        Files.write(f, file.toByteArray());
        System.out.println(client.relativize(f) + ": " + added + " symbols added to the imports");
    }
}
