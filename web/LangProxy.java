package web;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;

/** Relaie les fichiers lang depuis le port HTTP du serveur Emu129. */
final class LangProxy {
    static final int TIMEOUT_MS = 10_000;

    private final Settings settings;

    LangProxy(Settings settings) {
        this.settings = settings;
    }

    void serve(OutputStream out, String target, boolean withBody) throws IOException {
        byte[] b;
        int code;
        String contentType;
        try {
            HttpURLConnection c = (HttpURLConnection) URI.create(
                    "http://" + settings.emuHost() + ":" + settings.httpPort() + target).toURL().openConnection();
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            code = c.getResponseCode();
            try (InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream()) {
                b = is == null ? new byte[0] : is.readAllBytes();
            }
            contentType = c.getContentType() == null ? Http.contentType(target) : c.getContentType();
        } catch (IOException e) {
            Log.log("Emu129 server unreachable at " + settings.emuHost() + ":" + settings.httpPort() + ": " + e.getMessage());
            Http.text(out, 502, "Emu129 server unreachable", withBody);
            return;
        }
        Http.header(out, code, contentType, b.length);
        if (withBody) out.write(b);
        out.flush();
    }
}
