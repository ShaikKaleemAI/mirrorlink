package app.mirrorlink;

import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

/** The same pairing encryption as public/secure.js. */
final class Crypto {
    private static final SecureRandom RANDOM = new SecureRandom();
    static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    static String hex(byte[] a) {
        StringBuilder b = new StringBuilder();
        for (byte x : a) b.append(String.format("%02x", x & 255));
        return b.toString();
    }

    static byte[] bytes(String h) {
        byte[] a = new byte[h.length() / 2];
        for (int i = 0; i < a.length; i++) a[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return a;
    }

    static String randomHex(int n) {
        byte[] a = new byte[n];
        RANDOM.nextBytes(a);
        return hex(a);
    }

    static String shortCode() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) b.append(CODE_CHARS.charAt(RANDOM.nextInt(32)));
        return b.toString();
    }

    private static byte[] gcm(int mode, String key, byte[] iv, String aad, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(bytes(key), "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(aad.getBytes("UTF-8"));
        return c.doFinal(data);
    }

    static JSONObject seal(String key, String kid, String from, JSONObject o) throws Exception {
        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);
        byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, iv, from + kid, o.toString().getBytes("UTF-8"));
        return new JSONObject().put("kid", kid).put("iv", hex(iv)).put("ct", hex(ct));
    }

    static JSONObject unseal(String key, String from, JSONObject box) throws Exception {
        byte[] pt = gcm(Cipher.DECRYPT_MODE, key, bytes(box.getString("iv")), from + box.getString("kid"), bytes(box.getString("ct")));
        return new JSONObject(new String(pt, "UTF-8"));
    }

    /** PBKDF2-SHA256, written out because Android 7 has no built-in one. Returns {lookup id, key}. */
    static String[] fromCode(String code) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(code.getBytes("UTF-8"), "HmacSHA256"));
        byte[] salt = "mirrorlink-code-v1".getBytes("UTF-8"), out = new byte[48];
        for (int block = 1; block <= 2; block++) {
            mac.update(salt);
            byte[] u = mac.doFinal(new byte[] { 0, 0, 0, (byte) block }), t = u.clone();
            for (int i = 1; i < 300000; i++) {
                u = mac.doFinal(u);
                for (int j = 0; j < 32; j++) t[j] ^= u[j];
            }
            System.arraycopy(t, 0, out, (block - 1) * 32, block == 1 ? 32 : 16);
        }
        String all = hex(out);
        return new String[] { all.substring(0, 32), all.substring(32) };
    }

    static String base64(byte[] a) {
        String t = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i += 3) {
            int n = (a[i] & 255) << 16 | (i + 1 < a.length ? (a[i + 1] & 255) << 8 : 0) | (i + 2 < a.length ? a[i + 2] & 255 : 0);
            b.append(t.charAt(n >> 18)).append(t.charAt(n >> 12 & 63))
             .append(i + 1 < a.length ? t.charAt(n >> 6 & 63) : '=').append(i + 2 < a.length ? t.charAt(n & 63) : '=');
        }
        return b.toString();
    }
}
