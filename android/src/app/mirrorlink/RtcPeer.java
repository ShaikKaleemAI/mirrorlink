package app.mirrorlink;

import android.content.Context;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.webrtc.*;
import org.webrtc.audio.JavaAudioDeviceModule;

/** WebRTC: one shared screen capture, one connection per viewer. */
final class RtcPeer implements Host.Peer {

    /** The screen capture, shared by every connection. */
    static final class Screen {
        private final Context context;
        final PeerConnectionFactory factory;
        private final EglBase egl;
        private final ScreenCapturerAndroid capturer;
        private final SurfaceTextureHelper helper;
        private final VideoSource source;
        final VideoTrack track;
        private AudioSource soundSource;
        AudioTrack sound; // null when the phone's sound is not shared
        private final Handler main = new Handler(Looper.getMainLooper());
        private Surface surface;
        private int width, height;
        volatile List<PeerConnection.IceServer> ice = new ArrayList<>();
        private boolean closed;

        Screen(Context c, Intent permission, boolean withSound, final Runnable ended) {
            context = c.getApplicationContext();
            Video.software = !context.getSharedPreferences("mirrorlink", Context.MODE_PRIVATE).getBoolean("fast", true);
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions());
            egl = EglBase.create();
            // tuned for music and video, not for a voice call
            JavaAudioDeviceModule audio = JavaAudioDeviceModule.builder(context)
                    .setSampleRate(48000).setUseStereoInput(true)
                    .setUseHardwareAcousticEchoCanceler(false).setUseHardwareNoiseSuppressor(false)
                    .createAudioDeviceModule();
            // a phone's own hotspot is not a "network" Android reports, and the network monitor then refuses to use it:
            // without the monitor every address the phone has is offered, the hotspot's included
            PeerConnectionFactory.Options options = new PeerConnectionFactory.Options();
            options.disableNetworkMonitor = true;
            factory = PeerConnectionFactory.builder()
                    .setOptions(options)
                    .setAudioDeviceModule(audio)
                    .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                    .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                    .createPeerConnectionFactory();
            audio.release(); // the factory keeps its own hold on it
            capturer = new ScreenCapturerAndroid(permission, new MediaProjection.Callback() {
                @Override public void onStop() { main.post(ended); }
            });
            helper = SurfaceTextureHelper.create("capture", egl.getEglBaseContext());
            source = factory.createVideoSource(true);
            capturer.initialize(helper, context, source.getCapturerObserver());
            int[] size = size();
            width = size[0]; height = size[1];
            capturer.startCapture(width, height, 60);
            // some video chips hold the last pictures back until more arrive, so a still screen showed an old one:
            // send the current picture again ten times a second (unchanged pictures cost almost nothing)
            helper.getHandler().postDelayed(new Runnable() { public void run() {
                if (closed) return;
                helper.forceFrame();
                helper.getHandler().postDelayed(this, 100);
            } }, 1000);
            track = factory.createVideoTrack("screen", source);
            if (withSound) {
                PhoneAudio.projection = capturer.getMediaProjection();
                MediaConstraints raw = new MediaConstraints();
                for (String k : new String[] { "googEchoCancellation", "googNoiseSuppression", "googAutoGainControl", "googHighpassFilter" })
                    raw.mandatory.add(new MediaConstraints.KeyValuePair(k, "false"));
                soundSource = factory.createAudioSource(raw);
                sound = factory.createAudioTrack("sound", soundSource);
            }
        }

        /** the real screen, scaled so its long side is at most 1600, in steps of 16 for the video encoder */
        private int[] size() {
            DisplayMetrics m = new DisplayMetrics();
            ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(m);
            float k = Math.min(1f, 1600f / Math.max(m.widthPixels, m.heightPixels));
            return new int[] { Math.max(16, Math.round(m.widthPixels * k / 16) * 16), Math.max(16, Math.round(m.heightPixels * k / 16) * 16) };
        }

        private VirtualDisplay display() throws Exception {
            Field f = ScreenCapturerAndroid.class.getDeclaredField("virtualDisplay");
            f.setAccessible(true);
            return (VirtualDisplay) f.get(capturer);
        }

        /** Android 14 allows one screen capture per permission, so on rotation the same one is resized. */
        void rotated() {
            helper.getHandler().post(new Runnable() { public void run() {
                if (closed) return;
                try {
                    int[] size = size();
                    if (size[0] == width && size[1] == height) return;
                    width = size[0]; height = size[1];
                    VirtualDisplay d = display();
                    // let go of the picture buffer first: Android takes a buffer's size when it is attached, and
                    // resizing under an attached one leaves some phones sending a black picture
                    d.setSurface(null);
                    helper.setTextureSize(width, height);
                    SurfaceTexture t = helper.getSurfaceTexture();
                    t.setDefaultBufferSize(width, height);
                    d.resize(width, height, 400);
                    if (surface != null) surface.release();
                    surface = new Surface(t);
                    d.setSurface(surface);
                    // and once more after the turning animation, in case the first picture came too early
                    refresh();
                    helper.getHandler().postDelayed(new Runnable() { public void run() { if (!closed) refresh(); } }, 900);
                } catch (Exception e) { android.util.Log.e("MirrorLink", "resize", e); }
            } });
        }

        /** a still screen produces no pictures, so ask for one when a new viewer joins */
        void refresh() {
            helper.getHandler().postDelayed(new Runnable() { public void run() {
                if (closed) return;
                try {
                    VirtualDisplay d = display();
                    Surface current = d.getSurface();
                    d.setSurface(null);
                    d.setSurface(current);
                } catch (Exception e) { android.util.Log.e("MirrorLink", "refresh", e); }
            } }, 200);
        }

        void close() {
            if (closed) return;
            closed = true;
            try { capturer.stopCapture(); } catch (Exception ignored) { }
            capturer.dispose();
            track.dispose();
            source.dispose();
            PhoneAudio.projection = null;
            if (sound != null) { sound.dispose(); soundSource.dispose(); }
            helper.dispose();
            factory.dispose();
            egl.release();
        }

        void setIce(JSONArray list) throws JSONException {
            List<PeerConnection.IceServer> out = new ArrayList<>();
            for (int i = 0; i < list.length(); i++) {
                JSONObject s = list.getJSONObject(i);
                JSONArray urls = s.optJSONArray("urls");
                List<String> u = new ArrayList<>();
                if (urls == null) u.add(s.getString("urls"));
                else for (int j = 0; j < urls.length(); j++) u.add(urls.getString(j));
                if (u.isEmpty()) continue;
                out.add(PeerConnection.IceServer.builder(u).setUsername(s.optString("username", ""))
                        .setPassword(s.optString("credential", "")).createIceServer());
            }
            ice = out;
        }
    }

    // WebRTC calls back on its own thread, which must never wait for our lock (close() waits for that thread)
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable retune = new Runnable() { public void run() { tune(); } };
    private final Screen screen;
    private final Host.PeerEvents events;
    private PeerConnection pc;
    private RtpSender sender;
    private DataChannel channel, moves;
    private final List<IceCandidate> early = new ArrayList<>();
    private boolean answered, closed;
    private String quality = "auto";

    RtcPeer(Screen s, Host.PeerEvents e) {
        screen = s;
        events = e;
    }

    private static class Sdp implements SdpObserver {
        public void onCreateSuccess(SessionDescription d) { }
        public void onSetSuccess() { }
        public void onCreateFailure(String s) { android.util.Log.e("MirrorLink", "offer " + s); }
        public void onSetFailure(String s) { android.util.Log.e("MirrorLink", "sdp " + s); }
    }

    public synchronized void offer() {
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(screen.ice);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        pc = screen.factory.createPeerConnection(config, new PeerConnection.Observer() {
            public void onSignalingChange(PeerConnection.SignalingState s) { }
            public void onIceConnectionChange(PeerConnection.IceConnectionState s) { }
            public void onIceConnectionReceivingChange(boolean b) { }
            public void onIceGatheringChange(PeerConnection.IceGatheringState s) { }
            public void onIceCandidatesRemoved(IceCandidate[] c) { }
            public void onAddStream(MediaStream s) { }
            public void onRemoveStream(MediaStream s) { }
            public void onDataChannel(DataChannel d) { }
            public void onRenegotiationNeeded() { }
            public void onAddTrack(RtpReceiver r, MediaStream[] s) { }
            public void onIceCandidate(IceCandidate c) {
                try {
                    events.ice(new JSONObject().put("candidate", c.sdp).put("sdpMid", c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex));
                } catch (JSONException ignored) { }
            }
            @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
                events.state(s.name().toLowerCase(java.util.Locale.ROOT));
                if (s == PeerConnection.PeerConnectionState.CONNECTED) { main.post(retune); screen.refresh(); }
            }
        });
        sender = pc.addTransceiver(screen.track, new RtpTransceiver.RtpTransceiverInit(
                RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, Collections.singletonList("ml"))).getSender();
        if (screen.sound != null)
            pc.addTransceiver(screen.sound, new RtpTransceiver.RtpTransceiverInit(
                    RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, Collections.singletonList("ml-sound"))); // on its own, so the picture never waits for it
        channel = pc.createDataChannel("ctl", new DataChannel.Init());
        channel.registerObserver(new DataChannel.Observer() {
            public void onBufferedAmountChange(long n) { }
            public void onStateChange() { if (channel != null && channel.state() == DataChannel.State.OPEN) events.open(); }
            public void onMessage(DataChannel.Buffer b) {
                byte[] data = new byte[b.data.remaining()];
                b.data.get(data);
                events.message(new String(data, Charset.forName("UTF-8")));
            }
        });
        // pointer movement: only the newest position matters, so lost ones are not sent again
        DataChannel.Init fast = new DataChannel.Init();
        fast.ordered = false;
        fast.maxRetransmits = 0;
        moves = pc.createDataChannel("mv", fast);
        moves.registerObserver(new DataChannel.Observer() {
            public void onBufferedAmountChange(long n) { }
            public void onStateChange() { }
            public void onMessage(DataChannel.Buffer b) {
                byte[] data = new byte[b.data.remaining()];
                b.data.get(data);
                events.message(new String(data, Charset.forName("UTF-8")));
            }
        });
        final PeerConnection current = pc;
        pc.createOffer(new Sdp() {
            @Override public void onCreateSuccess(SessionDescription d) {
                String stereo = Video.prefer(d.description, Video.software ? "VP8" : "H264").replace("useinbandfec=1", "useinbandfec=1;stereo=1;sprop-stereo=1;maxaveragebitrate=128000");
                current.setLocalDescription(new Sdp(), new SessionDescription(d.type, stereo));
                events.sdp(stereo);
            }
        }, new MediaConstraints());
    }

    public synchronized void answer(String sdp) {
        if (closed) return;
        pc.setRemoteDescription(new Sdp() {
            @Override public void onSetSuccess() {
                main.post(new Runnable() { public void run() { ready(); } });
            }
        }, new SessionDescription(SessionDescription.Type.ANSWER, sdp));
    }

    private synchronized void ready() {
        if (closed) return;
        answered = true;
        for (IceCandidate c : early) pc.addIceCandidate(c);
        early.clear();
        tune();
    }

    public synchronized void ice(JSONObject c) {
        if (closed) return;
        IceCandidate i = new IceCandidate(c.optString("sdpMid"), c.optInt("sdpMLineIndex"), c.optString("candidate"));
        if (answered) pc.addIceCandidate(i); else early.add(i);
    }

    public synchronized void send(String s) {
        if (!closed && channel.state() == DataChannel.State.OPEN)
            channel.send(new DataChannel.Buffer(ByteBuffer.wrap(s.getBytes(Charset.forName("UTF-8"))), false));
    }

    public synchronized void quality(String q) {
        if (q.equals("compat")) { Video.software = true; return; } // used by the next connection
        quality = q;
        tune();
    }

    private synchronized void tune() {
        if (closed || sender == null) return;
        RtpParameters p = sender.getParameters();
        if (p.encodings.isEmpty()) return;
        RtpParameters.Encoding e = p.encodings.get(0);
        int bitrate = 3000000, fps = 30; // steady is better than sharp: less to compress and send
        double scale = 1.25; // about 720p: quick to encode, so touches show sooner
        p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE;
        if (quality.equals("ultra")) { bitrate = 8000000; scale = 1; }
        else if (quality.equals("hd")) { bitrate = 5000000; scale = 1; }
        else if (quality.equals("smooth")) { bitrate = 2500000; scale = 2; fps = 60; }
        else if (quality.equals("saver")) { bitrate = 900000; scale = 2; fps = 20; }
        if (Video.software) { // the main processor only keeps up with a small picture
            bitrate = Math.min(bitrate, 1500000); scale = Math.max(scale, 2); fps = Math.min(fps, 24);
        }
        e.maxBitrateBps = bitrate;
        e.maxFramerate = fps;
        e.scaleResolutionDownBy = scale;
        sender.setParameters(p);
    }

    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        // on the main thread and without the lock: closing waits for WebRTC's thread.
        // The video track is shared by all connections, so it is not disposed here.
        main.post(new Runnable() { public void run() {
            channel.unregisterObserver();
            channel.close();
            channel.dispose();
            moves.unregisterObserver();
            moves.close();
            moves.dispose();
            pc.dispose();
        } });
    }
}
