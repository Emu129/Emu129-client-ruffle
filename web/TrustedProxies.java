package web;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * Réseaux des proxys placés devant cette page (Traefik, le site). Eux seuls disent la vérité dans X-Forwarded-For :
 * un joueur qui l'écrit lui-même n'est pas cru.
 */
record TrustedProxies(List<Network> networks) {

    /** @param setting adresses ou réseaux séparés par des virgules (« 10.0.1.0/24 ») ; vide pour aucun */
    static TrustedProxies parse(String setting) {
        return new TrustedProxies(setting.isBlank() ? List.of()
                : Stream.of(setting.split(",", -1)).map(network -> Network.parse(network.trim())).toList());
    }

    /**
     * L'adresse du joueur : en remontant depuis la connexion, la première qui n'est pas un de nos proxys. Chacun ajoute
     * à la fin l'adresse de celui qui lui parle ; ce qui précède peut avoir été inventé.
     */
    InetAddress playerAddress(InetAddress peer, String forwardedFor) {
        InetAddress player = peer;
        String[] chain = forwardedFor == null ? new String[0] : forwardedFor.split(",");
        for (int i = chain.length - 1; i >= 0 && contains(player); i--) {
            try {
                player = InetAddress.ofLiteral(chain[i].trim());
            } catch (IllegalArgumentException e) {
                break;
            }
        }
        return player;
    }

    private boolean contains(InetAddress address) {
        return networks.stream().anyMatch(network -> network.contains(address));
    }

    record Network(InetAddress address, int prefixLength) {
        static Network parse(String v) {
            int slash = v.indexOf('/');
            InetAddress address = InetAddress.ofLiteral(slash < 0 ? v : v.substring(0, slash));
            int bits = address.getAddress().length * 8;
            int prefixLength = slash < 0 ? bits : Integer.parseInt(v.substring(slash + 1));
            if (prefixLength < 0 || prefixLength > bits) throw new IllegalArgumentException("bad prefix length");
            return new Network(address, prefixLength);
        }

        boolean contains(InetAddress other) {
            byte[] own = address.getAddress();
            byte[] tested = other.getAddress();
            if (own.length != tested.length) return false;
            int bytes = prefixLength / 8;
            int bits = prefixLength % 8;
            return Arrays.equals(own, 0, bytes, tested, 0, bytes)
                    && (bits == 0 || (own[bytes] ^ tested[bytes]) >> (8 - bits) == 0);
        }
    }
}
