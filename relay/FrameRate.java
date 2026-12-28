package relay;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Cadence à laquelle Ruffle est lancé, selon le pack d'animations choisi par le joueur. */
final class FrameRate {
    private FrameRate() {
    }

    /**
     * Pack Remastered (EMU129-86) : ses animations sont faites pour 60 images/s. La cadence d'un film Flash est fixée
     * au démarrage, donc Ruffle est lancé à 60 images/s, sauf si le joueur a choisi le pack « Classique » dans les
     * options du jeu (réglage enregistré, lu dans le dossier de sauvegarde de Ruffle). framerate60 prévient le loader.
     */
    static List<String> withFrameRate(List<String> command) {
        int directory = command.indexOf("--save-directory");
        if (directory < 0 || directory + 1 >= command.size() - 1) return command;
        Path options = Path.of(command.get(directory + 1), "127.0.0.1", "client", "loader.swf", "ANKOPTIONSSO.sol");
        if (isClassicPack(options)) return command;
        List<String> result = new ArrayList<>(command);
        result.addAll(result.size() - 1, List.of("--frame-rate", "60", "-Pframerate60=true"));
        return result;
    }

    /** Cherche la valeur « classic » juste après la clé AssetsPack (format AMF du fichier .sol). */
    static boolean isClassicPack(Path options) {
        try {
            String data = new String(Files.readAllBytes(options), StandardCharsets.ISO_8859_1);
            int key = data.indexOf("AssetsPack");
            return key >= 0 && data.substring(key, Math.min(data.length(), key + 24)).contains("classic");
        } catch (IOException e) {
            return false; // pas encore de réglages : pack Remastered par défaut
        }
    }
}
