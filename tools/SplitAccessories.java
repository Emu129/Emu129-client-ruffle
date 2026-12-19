import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * Un fichier par accessoire (coiffe, cape, arme, bouclier, familier).
 *
 * Chaque personnage importe une bibliothèque de tous les accessoires du jeu. Ruffle la recharge en entier pour chaque
 * personnage affiché, la garde en mémoire pour toujours, et plante au bout d'une quarantaine de personnages.
 * Cet outil sort chaque accessoire « type_numéro » dans accessories/type/numéro.swf, que le client charge à la demande
 * (patches/loader-accessories.pl), et retire la bibliothèque des personnages.
 *
 * java SplitAccessories <dossier client>   (à lancer avant WidenImports)
 */
public class SplitAccessories {
    static final String LIBRARY = "clips/sprites/accessories/accessories.swf";

    record Tag(int code, byte[] body) {}
    record Swf(byte version, byte[] header, List<Tag> tags) {}

    public static void main(String[] a) throws IOException {
        Path sprites = Path.of(a[0], "clips", "sprites");
        int accessoryCount = 0;
        // a1.swf à a4.swf d'origine, puis celles ajoutées par Emu129-client (apparats Retro) : toutes celles présentes.
        Path accessories = sprites.resolve("accessories");
        for (int i = 1; Files.exists(accessories.resolve("a" + i + ".swf")); i++) accessoryCount += split(accessories, "a" + i + ".swf");
        int characterCount = 0;
        List<Path> swfs;
        try (Stream<Path> s = Files.walk(sprites)) {
            swfs = s.filter(p -> p.toString().endsWith(".swf")).toList();
        }
        for (Path p : swfs) if (removeLibrary(p)) characterCount++;
        System.out.println(accessoryCount + " accessories split, library removed from " + characterCount + " characters");
        if (accessoryCount == 0 || characterCount == 0) throw new IllegalStateException("nothing to split");
    }

    static int split(Path dir, String name) throws IOException {
        Swf swf = read(dir.resolve(name));
        Map<Integer, Tag> definitions = new LinkedHashMap<>();
        Map<String, Integer> exports = new LinkedHashMap<>();
        for (Tag t : swf.tags) {
            switch (t.code) {
                case 2, 20, 22, 32, 34, 36, 39, 46, 83, 84 -> definitions.put(u16(t.body, 0), t);
                case 56 -> readNames(t.body, 0, exports);
                case 0, 1, 9, 69, 77 -> { }    // 77 : métadonnées, ajoutées par les outils qui réécrivent le SWF
                default -> throw new IllegalStateException(name + ": unexpected tag " + t.code);
            }
        }
        int n = 0;
        for (var e : exports.entrySet()) {
            if (!e.getKey().matches("\\d+_\\d+")) continue;
            Tag symbol = definitions.get(e.getValue());
            // Export sans définition (19_38 de a4.swf de Retro) : rien à afficher, Flash non plus ne le trouve pas.
            if (symbol == null) {
                System.out.println(name + ": " + e.getKey() + " exported without definition, skipped");
                continue;
            }
            if (symbol.code != 39) throw new IllegalStateException(e.getKey() + " is not a clip");
            // Les images du clip deviennent celles du fichier : même hiérarchie qu'avec attachMovie.
            byte[] content = Arrays.copyOfRange(symbol.body, 4, symbol.body.length);
            Set<Integer> needed = new HashSet<>();
            addDependencies(content, definitions, needed);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] header = swf.header.clone();
            header[header.length - 2] = symbol.body[2];
            header[header.length - 1] = symbol.body[3];
            o.write(header);
            for (Tag t : swf.tags) if (t.code == 69) writeTag(o, t);
            for (var d : definitions.entrySet()) if (needed.contains(d.getKey())) writeTag(o, d.getValue());
            o.write(content);
            String[] p = e.getKey().split("_");
            Path output = dir.resolve(p[0]).resolve(p[1] + ".swf");
            Files.createDirectories(output.getParent());
            save(output, swf.version, o.toByteArray());
            n++;
        }
        return n;
    }

    static void addDependencies(byte[] clip, Map<Integer, Tag> definitions, Set<Integer> needed) {
        for (int id : placedIds(tags(clip, 0))) {
            if (!definitions.containsKey(id)) throw new IllegalStateException("missing character " + id);
            addCharacter(id, definitions, needed);
        }
    }

    static void addCharacter(int id, Map<Integer, Tag> definitions, Set<Integer> needed) {
        if (!needed.add(id)) return;
        Tag d = definitions.get(id);
        // Le contenu d'un bouton et les images d'une forme sont cherchés sans décoder toute la structure : une suite
        // d'octets qui ressemble par hasard à un identifiant ne fait qu'ajouter un caractère inutile.
        switch (d.code) {
            case 39 -> addDependencies(Arrays.copyOfRange(d.body, 4, d.body.length), definitions, needed);
            case 34 -> {
                for (int i = 6; i + 1 < d.body.length; i++) {
                    if (definitions.containsKey(u16(d.body, i))) addCharacter(u16(d.body, i), definitions, needed);
                }
            }
            case 20, 36 -> { }
            default -> {
                for (int i = 2; i + 2 < d.body.length; i++) {
                    if ((d.body[i] & 0xfc) != 0x40) continue;    // remplissage par une image : 0x40 à 0x43
                    Tag image = definitions.get(u16(d.body, i + 1));
                    if (image != null && (image.code == 20 || image.code == 36)) needed.add(u16(d.body, i + 1));
                }
            }
        }
    }

    /** Caractères posés par une suite de tags. */
    static Set<Integer> placedIds(List<Tag> tags) {
        Set<Integer> ids = new HashSet<>();
        for (Tag t : tags) {
            int id = placedId(t);
            if (id >= 0) ids.add(id);
        }
        return ids;
    }

    /** Caractère posé par un tag PlaceObject, PlaceObject2 ou PlaceObject3, sinon -1. */
    static int placedId(Tag t) {
        if (t.code == 4) return u16(t.body, 0);
        if (t.code != 26 && t.code != 70 || (t.body[0] & 2) == 0) return -1;
        if (t.code == 26) return u16(t.body, 3);
        if ((t.body[1] & 0x18) != 0) throw new IllegalStateException("unexpected PlaceObject3 with a class name");
        return u16(t.body, 4);
    }

    /**
     * Remplace l'import de la bibliothèque par un clip vide. Les personnages n'en importent qu'un symbole, « 4_1 », posé
     * dans un clip technique jamais affiché : il ne servait qu'à charger la bibliothèque.
     */
    static boolean removeLibrary(Path f) throws IOException {
        Swf swf = read(f);
        if (swf == null) return false;
        boolean found = false;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(swf.header);
        for (Tag t : swf.tags) {
            if (t.code != 57 && t.code != 71 || !string(t.body, 0).equals(LIBRARY)) {
                writeTag(o, t);
                continue;
            }
            Map<String, Integer> imported = new HashMap<>();
            readNames(t.body, LIBRARY.length() + 1 + (t.code == 71 ? 2 : 0), imported);
            if (!imported.keySet().equals(Set.of("4_1"))) throw new IllegalStateException(f + " imports " + imported);
            int id = imported.get("4_1");
            writeTag(o, new Tag(39, new byte[] {(byte) id, (byte) (id >> 8), 1, 0, 0x40, 0, 0, 0}));    // une image, vide
            found = true;
        }
        if (found) save(f, swf.version, o.toByteArray());
        return found;
    }

    // ---------- Format SWF ----------

    static Swf read(Path f) throws IOException {
        byte[] raw = Files.readAllBytes(f);
        if (raw.length < 8) return null;
        byte[] d;
        if (raw[0] == 'F') d = Arrays.copyOfRange(raw, 8, raw.length);
        else if (raw[0] == 'C') {
            try (InputStream z = new InflaterInputStream(new ByteArrayInputStream(raw, 8, raw.length - 8))) {
                d = z.readAllBytes();
            }
        } else return null;
        int start = (5 + ((d[0] & 0xff) >> 3) * 4 + 7) / 8 + 4;
        return new Swf(raw[3], Arrays.copyOf(d, start), tags(d, start));
    }

    static List<Tag> tags(byte[] d, int p) {
        List<Tag> l = new ArrayList<>();
        while (p + 2 <= d.length) {
            int h = u16(d, p);
            int code = h >> 6, length = h & 0x3f;
            p += 2;
            if (length == 0x3f) {
                length = u16(d, p) | u16(d, p + 2) << 16;
                p += 4;
            }
            l.add(new Tag(code, Arrays.copyOfRange(d, p, p + length)));
            p += length;
            if (code == 0) break;
        }
        return l;
    }

    static void writeTag(ByteArrayOutputStream o, Tag t) {
        int n = t.body.length;
        boolean isShort = n < 0x3f && t.code != 2 && t.code != 22 && t.code != 32 && t.code != 83;
        int h = t.code << 6 | (isShort ? n : 0x3f);
        o.write(h);
        o.write(h >> 8);
        if (!isShort) for (int i = 0; i < 4; i++) o.write(n >> 8 * i);
        o.writeBytes(t.body);
    }

    static void save(Path f, byte version, byte[] d) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] {'C', 'W', 'S', version});
        for (int i = 0; i < 4; i++) o.write(d.length + 8 >> 8 * i);
        try (DeflaterOutputStream z = new DeflaterOutputStream(o, new Deflater(9))) {
            z.write(d);
        }
        Files.write(f, o.toByteArray());
    }

    static void readNames(byte[] d, int p, Map<String, Integer> names) {
        int n = u16(d, p);
        p += 2;
        for (int i = 0; i < n; i++) {
            String name = string(d, p + 2);
            names.put(name, u16(d, p));
            p += 3 + name.getBytes(StandardCharsets.ISO_8859_1).length;
        }
    }

    static String string(byte[] d, int p) {
        int end = p;
        while (d[end] != 0) end++;
        return new String(d, p, end - p, StandardCharsets.ISO_8859_1);
    }

    static int u16(byte[] d, int p) {
        return (d[p] & 0xff) | (d[p + 1] & 0xff) << 8;
    }
}
