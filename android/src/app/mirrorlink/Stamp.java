package app.mirrorlink;

import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The website an app file was downloaded from. The server writes it into the APK's signing block
 * (see stampApk in server.js), a place the signature does not cover, so the app stays validly signed.
 */
final class Stamp {
    static final int ID = 0x4d4c6e6b; // "MLnk"

    static String read(String apkPath) {
        try (RandomAccessFile f = new RandomAccessFile(apkPath, "r")) {
            // find the end of the zip, then the list of files; the signing block sits just before it
            byte[] tail = new byte[(int) Math.min(f.length(), 65557)];
            f.seek(f.length() - tail.length);
            f.readFully(tail);
            ByteBuffer t = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
            int end = tail.length - 22;
            while (end >= 0 && t.getInt(end) != 0x06054b50) end--;
            if (end < 0) return null;
            long list = t.getInt(end + 16) & 0xffffffffL;
            byte[] foot = new byte[24];
            f.seek(list - 24);
            f.readFully(foot);
            if (!new String(foot, 8, 16, "US-ASCII").equals("APK Sig Block 42")) return null;
            long size = ByteBuffer.wrap(foot).order(ByteOrder.LITTLE_ENDIAN).getLong(0);
            if (size < 24 || size > 1 << 20) return null;
            byte[] pairs = new byte[(int) size - 24];
            f.seek(list - size);
            f.readFully(pairs);
            ByteBuffer p = ByteBuffer.wrap(pairs).order(ByteOrder.LITTLE_ENDIAN);
            while (p.remaining() >= 12) {
                long length = p.getLong();
                if (length < 4 || length > p.remaining()) return null;
                int id = p.getInt();
                byte[] value = new byte[(int) length - 4];
                p.get(value);
                if (id == ID) return new String(value, "UTF-8");
            }
        } catch (Exception ignored) { }
        return null;
    }
}
