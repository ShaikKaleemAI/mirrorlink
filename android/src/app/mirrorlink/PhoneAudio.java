package app.mirrorlink;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.os.Build;

/**
 * The sound the phone is playing (Android 10+), never the microphone.
 * tools/Desugar.java makes WebRTC call this wherever it would otherwise open the microphone.
 */
public final class PhoneAudio {
    static volatile MediaProjection projection;

    public static AudioRecord create(int sampleRate, int channels, int encoding, int bufferBytes) {
        MediaProjection p = projection;
        if (p == null || Build.VERSION.SDK_INT < 29) throw new IllegalArgumentException("no phone sound to capture");
        try { // newer than the build tools, so these are created by name
            Class<?> config = Class.forName("android.media.AudioPlaybackCaptureConfiguration");
            Class<?> builder = Class.forName("android.media.AudioPlaybackCaptureConfiguration$Builder");
            Object b = builder.getConstructor(MediaProjection.class).newInstance(p);
            for (int usage : new int[] { 1, 14, 0 }) // media, games, unspecified
                builder.getMethod("addMatchingUsage", int.class).invoke(b, usage);
            AudioRecord.Builder record = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(channels).setEncoding(encoding).build())
                    .setBufferSizeInBytes(bufferBytes);
            AudioRecord.Builder.class.getMethod("setAudioPlaybackCaptureConfig", config).invoke(record, builder.getMethod("build").invoke(b));
            return record.build();
        } catch (Exception e) {
            android.util.Log.e("MirrorLink", "sound", e);
            throw new IllegalArgumentException(e);
        }
    }
}
