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
 * java ElargirImports <dossier client>   (modifie les SWF en place, garde une copie .avant-ruffle)
 */
public class ElargirImports {
    static Path client;

    public static void main(String[] a) throws Exception {
        client = Paths.get(a[0]).toAbsolutePath();
        List<Path> swfs;
        try (Stream<Path> s = Files.walk(client)) {
            swfs = s.filter(p -> p.toString().endsWith(".swf")).collect(Collectors.toList());
        }
        for (Path p : swfs) traiter(p);
    }

    static byte[] corps(byte[] f) throws Exception {
        if (f[0] == 'F') return Arrays.copyOfRange(f, 8, f.length);
        if (f[0] != 'C') return null;
        Inflater inf = new Inflater();
        inf.setInput(f, 8, f.length - 8);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        while (!inf.finished()) { int n = inf.inflate(b); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; o.write(b, 0, n); }
        return o.toByteArray();
    }

    static int debutTags(byte[] d) { int nbits = (d[0] & 0xff) >> 3; return (5 + nbits * 4 + 7) / 8 + 4; }

    record Tag(int code, int debut, int len, int entete) {}

    static List<Tag> tags(byte[] d) {
        List<Tag> l = new ArrayList<>();
        int p = debutTags(d);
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

    static String chaine(byte[] d, int[] p) {
        int s = p[0];
        while (d[p[0]] != 0) p[0]++;
        String r = new String(d, s, p[0] - s, java.nio.charset.StandardCharsets.UTF_8);
        p[0]++;
        return r;
    }

    static List<String> exports(Path lib) throws Exception {
        byte[] d = corps(Files.readAllBytes(lib));
        List<String> noms = new ArrayList<>();
        for (Tag t : tags(d)) if (t.code == 56) {
            int[] p = {t.debut};
            int n = u16(d, p[0]); p[0] += 2;
            for (int i = 0; i < n; i++) { p[0] += 2; noms.add(chaine(d, p)); }
        }
        return noms;
    }

    static List<String> importsDe(Path lib) throws Exception {
        Path o = lib.resolveSibling(lib.getFileName() + ".avant-ruffle");
        byte[] d = corps(Files.readAllBytes(Files.exists(o) ? o : lib));
        List<String> r = new ArrayList<>();
        if (d == null) return r;
        for (Tag t : tags(d)) if (t.code == 57 || t.code == 71) { int[] p = {t.debut}; r.add(chaine(d, p)); }
        return r;
    }

    static void ecrireImport(ByteArrayOutputStream sortie, int code, String url, byte[] reserve, Map<String, Integer> noms) throws IOException {
        ByteArrayOutputStream c = new ByteArrayOutputStream();
        c.write(url.getBytes("UTF-8")); c.write(0);
        c.write(reserve);
        c.write(noms.size() & 0xff); c.write(noms.size() >> 8);
        for (var e : noms.entrySet()) {
            c.write(e.getValue() & 0xff); c.write(e.getValue() >> 8);
            c.write(e.getKey().getBytes("UTF-8")); c.write(0);
        }
        byte[] cb = c.toByteArray();
        int h = code << 6 | 0x3f;
        sortie.write(h & 0xff); sortie.write(h >> 8);
        sortie.write(cb.length & 0xff); sortie.write(cb.length >> 8 & 0xff); sortie.write(cb.length >> 16 & 0xff); sortie.write(cb.length >> 24 & 0xff);
        sortie.write(cb);
    }

    static void traiter(Path f) throws Exception {
        Path origine = f.resolveSibling(f.getFileName() + ".avant-ruffle");
        byte[] brut = Files.readAllBytes(Files.exists(origine) ? origine : f);
        byte[] d = corps(brut);
        if (d == null) return;
        List<Tag> ts = tags(d);
        if (ts.stream().noneMatch(t -> t.code == 57 || t.code == 71)) return;

        // plus grand identifiant de caractère utilisé (approximation : on part haut)
        int prochainId = 40000;
        ByteArrayOutputStream sortie = new ByteArrayOutputStream();
        int hdr = debutTags(d);
        sortie.write(d, 0, hdr);
        int ajoutes = 0;
        // noms déjà définis dans ce SWF ou déjà importés : on ne les importe pas une 2e fois
        Set<String> deja = new HashSet<>();
        for (Tag t : ts) if (t.code == 56) {
            int[] p = {t.debut}; int n = u16(d, p[0]); p[0] += 2;
            for (int i = 0; i < n; i++) { p[0] += 2; deja.add(chaine(d, p)); }
        }
        Set<String> urlsVues = new HashSet<>();
        for (Tag t : ts) if (t.code == 57 || t.code == 71) { int[] p = {t.debut}; urlsVues.add(chaine(d, p)); }
        for (Tag t : ts) {
            if (t.code != 57 && t.code != 71) { sortie.write(d, t.entete, t.debut + t.len - t.entete); continue; }
            int[] p = {t.debut};
            String url = chaine(d, p);
            int extra = t.code == 71 ? 2 : 0;
            byte[] reserve = Arrays.copyOfRange(d, p[0], p[0] + extra);
            p[0] += extra;
            int n = u16(d, p[0]); p[0] += 2;
            LinkedHashMap<String, Integer> noms = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) { int id = u16(d, p[0]); p[0] += 2; String nm = chaine(d, p); noms.put(nm, id); deja.add(nm); }
            Path lib = client.resolve(url.replace('\\', '/'));
            List<String> sousUrls = new ArrayList<>();
            if (Files.isRegularFile(lib)) {
                for (String nom : exports(lib)) if (deja.add(nom)) { noms.put(nom, prochainId++); ajoutes++; }
                sousUrls.addAll(importsDe(lib));
            } else System.out.println("  bibliothèque absente : " + url);
            ecrireImport(sortie, t.code, url, reserve, noms);
            // Flash rend aussi visibles les symboles que la bibliothèque importe elle-même
            // (sprite -> accessories.swf -> a1..a4.swf) : on les importe directement.
            Deque<String> file = new ArrayDeque<>(sousUrls);
            while (!file.isEmpty()) {
                String u = file.poll();
                if (!urlsVues.add(u)) continue;
                Path l2 = client.resolve(u.replace('\\', '/'));
                if (!Files.isRegularFile(l2)) continue;
                LinkedHashMap<String, Integer> n2 = new LinkedHashMap<>();
                for (String nom : exports(l2)) if (deja.add(nom)) { n2.put(nom, prochainId++); ajoutes++; }
                if (!n2.isEmpty()) ecrireImport(sortie, 57, u, new byte[0], n2);
                file.addAll(importsDe(l2));
            }
        }
        if (ajoutes == 0) {
            if (Files.exists(origine)) { Files.copy(origine, f, StandardCopyOption.REPLACE_EXISTING); Files.delete(origine); }
            return;
        }
        if (prochainId > 65535) throw new IllegalStateException("trop de symboles dans " + f);
        byte[] nc = sortie.toByteArray();
        ByteArrayOutputStream fichier = new ByteArrayOutputStream();
        fichier.write(new byte[]{'C', 'W', 'S', brut[3]});
        int total = nc.length + 8;
        fichier.write(total & 0xff); fichier.write(total >> 8 & 0xff); fichier.write(total >> 16 & 0xff); fichier.write(total >> 24 & 0xff);
        try (DeflaterOutputStream z = new DeflaterOutputStream(fichier, new Deflater(9))) { z.write(nc); }
        Path copie = f.resolveSibling(f.getFileName() + ".avant-ruffle");
        if (!Files.exists(copie)) Files.copy(f, copie);
        Files.write(f, fichier.toByteArray());
        System.out.println(client.relativize(f) + " : " + ajoutes + " symboles ajoutés aux imports");
    }
}
