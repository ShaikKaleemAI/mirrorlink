package app.mirrorlink;

import android.media.MediaCodecInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Making the phone's video chip do the compressing, which is what keeps the stream smooth. */
public final class Video {
    /**
     * tools/Desugar.java makes WebRTC ask this. On its own it only accepts a few old chip names
     * (OMX.qcom, OMX.Exynos), so most current phones would compress in software and lag.
     */
    public static boolean hardware(MediaCodecInfo codec) {
        String name = codec.getName().toLowerCase(Locale.ROOT);
        return !(name.startsWith("omx.google.") || name.startsWith("c2.android.") || name.startsWith("c2.google.") && !name.contains("exynos")
                || name.startsWith("omx.ffmpeg.") || name.startsWith("omx.sec.") || name.contains(".sw."));
    }

    /** list H.264 first in the offer: it is the format every video chip can compress */
    static String preferH264(String sdp) {
        String[] lines = sdp.split("\r\n");
        List<String> h264 = new ArrayList<>();
        for (String l : lines)
            if (l.startsWith("a=rtpmap:") && l.toUpperCase(Locale.ROOT).contains(" H264/")) h264.add(l.substring(9, l.indexOf(' ')));
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].startsWith("m=video ")) continue;
            List<String> parts = new ArrayList<>(Arrays.asList(lines[i].split(" ")));
            List<String> types = parts.subList(3, parts.size()), first = new ArrayList<>(), rest = new ArrayList<>();
            for (String t : types) (h264.contains(t) ? first : rest).add(t);
            StringBuilder m = new StringBuilder(parts.get(0) + " " + parts.get(1) + " " + parts.get(2));
            for (String t : first) m.append(' ').append(t);
            for (String t : rest) m.append(' ').append(t);
            lines[i] = m.toString();
        }
        StringBuilder out = new StringBuilder();
        for (String l : lines) out.append(l).append("\r\n");
        return out.toString();
    }
}
