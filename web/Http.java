package web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Lecture des requêtes et écriture des réponses HTTP, sans rien savoir de ce qui est servi. */
final class Http {
    static final int MAX_LINE = 16_384;

    private Http() {
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1 && c != '\n') {
            if (c != '\r') b.write(c);
            if (b.size() > MAX_LINE) throw new IOException("line too long");
        }
        return c == -1 && b.size() == 0 ? null : b.toString(StandardCharsets.ISO_8859_1);
    }

    static String contentType(String name) {
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase()) {
            case "html" -> "text/html; charset=utf-8";
            case "js" -> "text/javascript; charset=utf-8";
            case "wasm" -> "application/wasm";
            case "swf" -> "application/x-shockwave-flash";
            case "xml" -> "text/xml";
            case "css" -> "text/css";
            case "ico" -> "image/x-icon";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "txt" -> "text/plain";
            case "json", "map" -> "application/json";
            default -> "application/octet-stream";
        };
    }

    static void header(OutputStream out, int code, String contentType, long length, String... extra) throws IOException {
        header(out, code, contentType, length, "no-cache", extra);
    }

    static void header(OutputStream out, int code, String contentType, long length, String cache, String[] extra)
            throws IOException {
        out.write(("HTTP/1.1 " + code + (code < 400 ? " OK" : " Error") + "\r\nContent-Type: " + contentType
                + "\r\nContent-Length: " + length + "\r\nCache-Control: " + cache + "\r\nX-Content-Type-Options: nosniff\r\n"
                + String.join("", extra) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    static void text(OutputStream out, int code, String message) throws IOException {
        text(out, code, message, true);
    }

    /** Sans corps pour une requête HEAD : sinon, il serait lu comme le début de la réponse suivante. */
    static void text(OutputStream out, int code, String message, boolean withBody) throws IOException {
        byte[] b = message.getBytes(StandardCharsets.UTF_8);
        header(out, code, "text/plain; charset=utf-8", b.length);
        if (withBody) out.write(b);
        out.flush();
    }
}
