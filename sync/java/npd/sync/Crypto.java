package npd.sync;

import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.grack.nanojson.JsonParserException;
import com.grack.nanojson.JsonWriter;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Sync messages travel over the home network as plain HTTP, so their contents are sealed with
 * AES-256-GCM under a 32-byte key that only the paired phone and Mac know (it is handed over in
 * the pairing QR code). A message that was changed, or sealed with another key, does not open.
 *
 * <p>An envelope is {@code {"v":1,"k":keyId,"n":nonce,"c":ciphertext}} (base64url). Requests
 * and replies are bound to their direction, and replies to the request they answer, through
 * the additional authenticated data.</p>
 */
public final class Crypto {
    public static final int VERSION = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Crypto() {
    }

    public static byte[] random(final int n) {
        final byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    public static byte[] seal(final byte[] key, final byte[] nonce, final byte[] plain,
                              final byte[] aad) throws GeneralSecurityException {
        final Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad);
        return c.doFinal(plain);
    }

    public static byte[] open(final byte[] key, final byte[] nonce, final byte[] sealed,
                              final byte[] aad) throws GeneralSecurityException {
        final Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad);
        return c.doFinal(sealed);
    }

    static byte[] requestAad(final String keyId) {
        return ("npd-sync/1/request/" + keyId).getBytes(StandardCharsets.UTF_8);
    }

    static byte[] replyAad(final String keyId, final String requestNonce) {
        return ("npd-sync/1/reply/" + keyId + "/" + requestNonce).getBytes(StandardCharsets.UTF_8);
    }

    /** A sealed request: returns the envelope and remembers its nonce in {@code nonceOut[0]}. */
    public static String sealRequest(final String keyId, final byte[] key, final JsonObject body,
                                     final String[] nonceOut) throws GeneralSecurityException {
        final byte[] nonce = random(12);
        final String n = b64(nonce);
        nonceOut[0] = n;
        final byte[] c = seal(key, nonce, JsonWriter.string(body).getBytes(StandardCharsets.UTF_8),
                requestAad(keyId));
        final JsonObject env = new JsonObject();
        env.put("v", VERSION);
        env.put("k", keyId);
        env.put("n", n);
        env.put("c", b64(c));
        return JsonWriter.string(env);
    }

    public static JsonObject openRequest(final JsonObject env, final byte[] key)
            throws GeneralSecurityException, JsonParserException {
        final byte[] plain = open(key, unb64(env.getString("n")), unb64(env.getString("c")),
                requestAad(env.getString("k")));
        return JsonParser.object().from(new String(plain, StandardCharsets.UTF_8));
    }

    public static String sealReply(final String keyId, final String requestNonce, final byte[] key,
                                   final JsonObject body) throws GeneralSecurityException {
        final byte[] nonce = random(12);
        final byte[] c = seal(key, nonce, JsonWriter.string(body).getBytes(StandardCharsets.UTF_8),
                replyAad(keyId, requestNonce));
        final JsonObject env = new JsonObject();
        env.put("v", VERSION);
        env.put("n", b64(nonce));
        env.put("c", b64(c));
        return JsonWriter.string(env);
    }

    public static JsonObject openReply(final String keyId, final String requestNonce, final byte[] key,
                                       final JsonObject env)
            throws GeneralSecurityException, JsonParserException {
        final byte[] plain = open(key, unb64(env.getString("n")), unb64(env.getString("c")),
                replyAad(keyId, requestNonce));
        return JsonParser.object().from(new String(plain, StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- base64url, no padding
    // (java.util.Base64 is missing on Android before 8.0, which NewPipe still supports)

    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    public static String b64(final byte[] b) {
        final StringBuilder sb = new StringBuilder((b.length * 4 + 2) / 3);
        int i = 0;
        for (; i + 2 < b.length; i += 3) {
            final int v = (b[i] & 0xff) << 16 | (b[i + 1] & 0xff) << 8 | (b[i + 2] & 0xff);
            sb.append(ALPHABET[v >>> 18]).append(ALPHABET[(v >>> 12) & 63])
                    .append(ALPHABET[(v >>> 6) & 63]).append(ALPHABET[v & 63]);
        }
        if (b.length - i == 1) {
            final int v = (b[i] & 0xff) << 16;
            sb.append(ALPHABET[v >>> 18]).append(ALPHABET[(v >>> 12) & 63]);
        } else if (b.length - i == 2) {
            final int v = (b[i] & 0xff) << 16 | (b[i + 1] & 0xff) << 8;
            sb.append(ALPHABET[v >>> 18]).append(ALPHABET[(v >>> 12) & 63])
                    .append(ALPHABET[(v >>> 6) & 63]);
        }
        return sb.toString();
    }

    public static byte[] unb64(final String s) {
        if (s == null) {
            throw new IllegalArgumentException("missing value");
        }
        final int n = s.length();
        if (n % 4 == 1) {
            throw new IllegalArgumentException("bad base64");
        }
        final byte[] out = new byte[n * 3 / 4];
        int acc = 0;
        int bits = 0;
        int o = 0;
        for (int i = 0; i < n; i++) {
            final char ch = s.charAt(i);
            final int v;
            if (ch >= 'A' && ch <= 'Z') {
                v = ch - 'A';
            } else if (ch >= 'a' && ch <= 'z') {
                v = ch - 'a' + 26;
            } else if (ch >= '0' && ch <= '9') {
                v = ch - '0' + 52;
            } else if (ch == '-' || ch == '+') {
                v = 62;
            } else if (ch == '_' || ch == '/') {
                v = 63;
            } else {
                throw new IllegalArgumentException("bad base64");
            }
            acc = acc << 6 | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out[o++] = (byte) (acc >>> bits);
            }
        }
        return out;
    }
}
