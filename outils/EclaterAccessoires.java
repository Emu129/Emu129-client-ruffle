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
 * (patches/loader-accessoires.pl), et retire la bibliothèque des personnages.
 *
 * java EclaterAccessoires <dossier client>   (à lancer avant ElargirImports)
 */
public class EclaterAccessoires {
    static final String BIBLIOTHEQUE = "clips/sprites/accessories/accessories.swf";

    record Tag(int code, byte[] corps) {}
    record Swf(byte version, byte[] entete, List<Tag> tags) {}

    public static void main(String[] a) throws IOException {
        Path sprites = Path.of(a[0], "clips", "sprites");
        int accessoires = 0;
        for (int i = 1; i <= 4; i++) accessoires += eclater(sprites.resolve("accessories"), "a" + i + ".swf");
        int personnages = 0;
        List<Path> swfs;
        try (Stream<Path> s = Files.walk(sprites)) {
            swfs = s.filter(p -> p.toString().endsWith(".swf")).toList();
        }
        for (Path p : swfs) if (retirer(p)) personnages++;
        System.out.println(accessoires + " accessoires séparés, bibliothèque retirée de " + personnages + " personnages");
        if (accessoires == 0 || personnages == 0) throw new IllegalStateException("rien à séparer");
    }

    static int eclater(Path dossier, String nom) throws IOException {
        Swf swf = lire(dossier.resolve(nom));
        Map<Integer, Tag> definitions = new LinkedHashMap<>();
        Map<String, Integer> exports = new LinkedHashMap<>();
        for (Tag t : swf.tags) {
            switch (t.code) {
                case 2, 20, 22, 32, 34, 36, 39, 46, 83, 84 -> definitions.put(u16(t.corps, 0), t);
                case 56 -> lireNoms(t.corps, 0, exports);
                case 0, 1, 9, 69 -> { }
                default -> throw new IllegalStateException(nom + " : tag " + t.code + " non prévu");
            }
        }
        int n = 0;
        for (var e : exports.entrySet()) {
            if (!e.getKey().matches("\\d+_\\d+")) continue;
            Tag symbole = definitions.get(e.getValue());
            if (symbole.code != 39) throw new IllegalStateException(e.getKey() + " n'est pas un clip");
            // Les images du clip deviennent celles du fichier : même hiérarchie qu'avec attachMovie.
            byte[] contenu = Arrays.copyOfRange(symbole.corps, 4, symbole.corps.length);
            Set<Integer> utiles = new HashSet<>();
            dependances(contenu, definitions, utiles);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] entete = swf.entete.clone();
            entete[entete.length - 2] = symbole.corps[2];
            entete[entete.length - 1] = symbole.corps[3];
            o.write(entete);
            for (Tag t : swf.tags) if (t.code == 69) ecrire(o, t);
            for (var d : definitions.entrySet()) if (utiles.contains(d.getKey())) ecrire(o, d.getValue());
            o.write(contenu);
            String[] p = e.getKey().split("_");
            Path sortie = dossier.resolve(p[0]).resolve(p[1] + ".swf");
            Files.createDirectories(sortie.getParent());
            enregistrer(sortie, swf.version, o.toByteArray());
            n++;
        }
        return n;
    }

    static void dependances(byte[] clip, Map<Integer, Tag> definitions, Set<Integer> utiles) {
        for (int id : places(tags(clip, 0))) {
            if (!definitions.containsKey(id)) throw new IllegalStateException("caractère " + id + " absent");
            ajouter(id, definitions, utiles);
        }
    }

    static void ajouter(int id, Map<Integer, Tag> definitions, Set<Integer> utiles) {
        if (!utiles.add(id)) return;
        Tag d = definitions.get(id);
        // Le contenu d'un bouton et les images d'une forme sont cherchés sans décoder toute la structure : une suite
        // d'octets qui ressemble par hasard à un identifiant ne fait qu'ajouter un caractère inutile.
        switch (d.code) {
            case 39 -> dependances(Arrays.copyOfRange(d.corps, 4, d.corps.length), definitions, utiles);
            case 34 -> {
                for (int i = 6; i + 1 < d.corps.length; i++) {
                    if (definitions.containsKey(u16(d.corps, i))) ajouter(u16(d.corps, i), definitions, utiles);
                }
            }
            case 20, 36 -> { }
            default -> {
                for (int i = 2; i + 2 < d.corps.length; i++) {
                    if ((d.corps[i] & 0xfc) != 0x40) continue;    // remplissage par une image : 0x40 à 0x43
                    Tag image = definitions.get(u16(d.corps, i + 1));
                    if (image != null && (image.code == 20 || image.code == 36)) utiles.add(u16(d.corps, i + 1));
                }
            }
        }
    }

    /** Caractères posés par une suite de tags. */
    static Set<Integer> places(List<Tag> tags) {
        Set<Integer> ids = new HashSet<>();
        for (Tag t : tags) {
            int id = pose(t);
            if (id >= 0) ids.add(id);
        }
        return ids;
    }

    /** Caractère posé par un tag PlaceObject, PlaceObject2 ou PlaceObject3, sinon -1. */
    static int pose(Tag t) {
        if (t.code == 4) return u16(t.corps, 0);
        if (t.code != 26 && t.code != 70 || (t.corps[0] & 2) == 0) return -1;
        if (t.code == 26) return u16(t.corps, 3);
        if ((t.corps[1] & 0x18) != 0) throw new IllegalStateException("PlaceObject3 avec un nom de classe, non prévu");
        return u16(t.corps, 4);
    }

    /**
     * Remplace l'import de la bibliothèque par un clip vide. Les personnages n'en importent qu'un symbole, « 4_1 », posé
     * dans un clip technique jamais affiché : il ne servait qu'à charger la bibliothèque.
     */
    static boolean retirer(Path f) throws IOException {
        Swf swf = lire(f);
        if (swf == null) return false;
        boolean trouve = false;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(swf.entete);
        for (Tag t : swf.tags) {
            if (t.code != 57 && t.code != 71 || !chaine(t.corps, 0).equals(BIBLIOTHEQUE)) {
                ecrire(o, t);
                continue;
            }
            Map<String, Integer> importes = new HashMap<>();
            lireNoms(t.corps, BIBLIOTHEQUE.length() + 1 + (t.code == 71 ? 2 : 0), importes);
            if (!importes.keySet().equals(Set.of("4_1"))) throw new IllegalStateException(f + " importe " + importes);
            int id = importes.get("4_1");
            ecrire(o, new Tag(39, new byte[] {(byte) id, (byte) (id >> 8), 1, 0, 0x40, 0, 0, 0}));    // une image, vide
            trouve = true;
        }
        if (trouve) enregistrer(f, swf.version, o.toByteArray());
        return trouve;
    }

    // ---------- Format SWF ----------

    static Swf lire(Path f) throws IOException {
        byte[] brut = Files.readAllBytes(f);
        if (brut.length < 8) return null;
        byte[] d;
        if (brut[0] == 'F') d = Arrays.copyOfRange(brut, 8, brut.length);
        else if (brut[0] == 'C') {
            try (InputStream z = new InflaterInputStream(new ByteArrayInputStream(brut, 8, brut.length - 8))) {
                d = z.readAllBytes();
            }
        } else return null;
        int debut = (5 + ((d[0] & 0xff) >> 3) * 4 + 7) / 8 + 4;
        return new Swf(brut[3], Arrays.copyOf(d, debut), tags(d, debut));
    }

    static List<Tag> tags(byte[] d, int p) {
        List<Tag> l = new ArrayList<>();
        while (p + 2 <= d.length) {
            int h = u16(d, p);
            int code = h >> 6, taille = h & 0x3f;
            p += 2;
            if (taille == 0x3f) {
                taille = u16(d, p) | u16(d, p + 2) << 16;
                p += 4;
            }
            l.add(new Tag(code, Arrays.copyOfRange(d, p, p + taille)));
            p += taille;
            if (code == 0) break;
        }
        return l;
    }

    static void ecrire(ByteArrayOutputStream o, Tag t) {
        int n = t.corps.length;
        boolean court = n < 0x3f && t.code != 2 && t.code != 22 && t.code != 32 && t.code != 83;
        int h = t.code << 6 | (court ? n : 0x3f);
        o.write(h);
        o.write(h >> 8);
        if (!court) for (int i = 0; i < 4; i++) o.write(n >> 8 * i);
        o.writeBytes(t.corps);
    }

    static void enregistrer(Path f, byte version, byte[] d) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[] {'C', 'W', 'S', version});
        for (int i = 0; i < 4; i++) o.write(d.length + 8 >> 8 * i);
        try (DeflaterOutputStream z = new DeflaterOutputStream(o, new Deflater(9))) {
            z.write(d);
        }
        Files.write(f, o.toByteArray());
    }

    static void lireNoms(byte[] d, int p, Map<String, Integer> noms) {
        int n = u16(d, p);
        p += 2;
        for (int i = 0; i < n; i++) {
            String nom = chaine(d, p + 2);
            noms.put(nom, u16(d, p));
            p += 3 + nom.getBytes(StandardCharsets.ISO_8859_1).length;
        }
    }

    static String chaine(byte[] d, int p) {
        int fin = p;
        while (d[fin] != 0) fin++;
        return new String(d, p, fin - p, StandardCharsets.ISO_8859_1);
    }

    static int u16(byte[] d, int p) {
        return (d[p] & 0xff) | (d[p + 1] & 0xff) << 8;
    }
}
