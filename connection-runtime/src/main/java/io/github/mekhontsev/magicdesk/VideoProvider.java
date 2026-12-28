package io.github.mekhontsev.magicdesk;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Optional;

/** Admission belongs to the executor. Codec and surface ownership stay in the app. */
public final class VideoProvider implements Closeable {
    private static final String TAG = "MagicDeskVideo";
    private final HashSet<ParcelFileDescriptor> clients = new HashSet<>();
    private final ExecutorSocketEndpoint endpoint;
    private boolean closed;

    public static VideoProvider local() {
        return open(Process.myUid(), UnixSocketEndpoint::packets);
    }

    public static VideoProvider open(int uid, ExecutorSocketEndpoint.Factory factory) {
        try { return new VideoProvider(uid, factory); }
        catch (IOException | RuntimeException error) {
            Log.w(TAG, "Render provider unavailable", error);
            return null;
        }
    }

    private VideoProvider(int uid, ExecutorSocketEndpoint.Factory factory) throws IOException {
        endpoint = new ExecutorSocketEndpoint(uid, 0, factory, this::accept, error -> {
            stopClients();
            Log.w(TAG, "Render admission closed", error);
        });
    }

    public String name() { return endpoint.name; }

    private synchronized void accept(ParcelFileDescriptor borrowed) {
        if (closed || clients.size() >= 2) return;
        try {
            var client = ParcelFileDescriptor.dup(borrowed.getFileDescriptor());
            clients.add(client);
            try { new Thread(() -> run(client), TAG).start(); }
            catch (RuntimeException | Error failed) { release(client); throw failed; }
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Cannot accept render queue", error);
        }
    }

    private void run(ParcelFileDescriptor client) {
        try {
            serve(client.getFd(), Catalog.names, Catalog.orderKeys, Catalog.limits);
        } catch (LinkageError | RuntimeException error) {
            Log.w(TAG, "Cannot serve render queue", error);
        } finally { release(client); }
    }

    // Wire order matches the private video profile table in protocol.h.
    private record Profile(String mime, int id) { }

    private static final class Catalog {
        static final Profile[] profiles = {
                new Profile(MediaFormat.MIMETYPE_VIDEO_VP9, MediaCodecInfo.CodecProfileLevel.VP9Profile0),
                new Profile(MediaFormat.MIMETYPE_VIDEO_AVC, MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline),
                new Profile(MediaFormat.MIMETYPE_VIDEO_AVC, MediaCodecInfo.CodecProfileLevel.AVCProfileMain),
                new Profile(MediaFormat.MIMETYPE_VIDEO_AVC, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh),
                new Profile(MediaFormat.MIMETYPE_VIDEO_HEVC, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain),
                new Profile(MediaFormat.MIMETYPE_VIDEO_AV1, MediaCodecInfo.CodecProfileLevel.AV1ProfileMain8)
        };
        static final String[] names = new String[profiles.length];
        static final String[] orderKeys = new String[profiles.length];
        static final MediaCodecInfo.VideoCapabilities[] capabilities =
                new MediaCodecInfo.VideoCapabilities[profiles.length];
        static final int[] limits = new int[profiles.length * 4];

        static {
            System.loadLibrary("magicdesk_video");
            var codecs = new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos();
            var order = new HashMap<String, Optional<String>>();
            for (int i = 0; i < profiles.length; i++) {
                select(i, codecs, order);
            }
        }

        private static void select(int i, MediaCodecInfo[] codecs, HashMap<String, Optional<String>> order) {
            var profile = profiles[i];
            for (boolean preferLowLatency : new boolean[] {true, false}) {
                for (var codec : codecs) {
                    if (codec.isEncoder() || !codec.isHardwareAccelerated() || codec.isAlias()) continue;
                    MediaCodecInfo.CodecCapabilities caps;
                    try { caps = codec.getCapabilitiesForType(profile.mime()); }
                    catch (IllegalArgumentException unsupported) { continue; }
                    if (!supports(caps, profile.id())) continue;
                    var video = caps.getVideoCapabilities();
                    if (video == null) continue;
                    boolean lowLatency = caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
                    if (lowLatency != preferLowLatency) continue;
                    String name = codec.getName();
                    boolean reorder = profile.mime().equals(MediaFormat.MIMETYPE_VIDEO_AVC)
                            || profile.mime().equals(MediaFormat.MIMETYPE_VIDEO_HEVC);
                    String key = reorder
                            ? order.computeIfAbsent(name, Catalog::pictureOrderKey).orElse(null) : null;
                    if (!probe(i, name, key)) continue;
                    names[i] = name;
                    orderKeys[i] = key;
                    capabilities[i] = video;
                    var widths = video.getSupportedWidths();
                    var heights = video.getSupportedHeights();
                    limits[i * 4] = widths.getLower();
                    limits[i * 4 + 1] = heights.getLower();
                    limits[i * 4 + 2] = widths.getUpper();
                    limits[i * 4 + 3] = heights.getUpper();
                    return;
                }
            }
        }

        // VA owns presentation order. Request coded order only through an
        // advertised integer extension, then verify the actual output.
        private static Optional<String> pictureOrderKey(String name) {
            if (Build.VERSION.SDK_INT < 31) return Optional.empty();
            String key = "vendor.qti-ext-dec-picture-order.enable";
            MediaCodec codec = null;
            try {
                codec = MediaCodec.createByCodecName(name);
                if (codec.getSupportedVendorParameters().contains(key)) {
                    var descriptor = codec.getParameterDescriptor(key);
                    if (descriptor != null && descriptor.getType() == MediaFormat.TYPE_INTEGER)
                        return Optional.of(key);
                }
            } catch (IOException | RuntimeException ignored) {
                // A standard decoder may already deliver in coded order.
            } finally {
                if (codec != null) codec.release();
            }
            return Optional.empty();
        }

        private static boolean supports(MediaCodecInfo.CodecCapabilities caps, int id) {
            for (int color : caps.colorFormats) {
                if (color != MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) continue;
                for (var level : caps.profileLevels) {
                    if (level.profile == id || (id == MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline
                            && level.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)) return true;
                }
            }
            return false;
        }
    }

    // Called once by serve after starting an untimed VA decode queue. A client
    // may synchronize each picture before sending another; the resulting idle
    // time is not a playback rate. Ask for the codec's measured burst rate.
    private static float operatingRate(int profile, int width, int height) {
        try {
            var range = Catalog.capabilities[profile].getAchievableFrameRatesFor(width, height);
            if (range == null) return 0;
            float rate = range.getUpper().floatValue();
            return Float.isFinite(rate) && rate > 0 ? rate : 0;
        } catch (IllegalArgumentException unsupportedSize) {
            return 0;
        }
    }

    private static native boolean probe(int profile, String name, String orderKey);
    private static native void serve(int socket, String[] names, String[] orderKeys, int[] limits);

    private synchronized void release(ParcelFileDescriptor client) {
        clients.remove(client);
        try { client.close(); } catch (IOException ignored) { }
    }

    private synchronized void stopClients() {
        closed = true;
        // Wake recvmsg without closing or reusing a descriptor still borrowed by JNI.
        for (var client : clients) {
            try { Os.shutdown(client.getFileDescriptor(), OsConstants.SHUT_RDWR); }
            catch (ErrnoException error) { Log.w(TAG, "Stopping render queue", error); }
        }
    }

    @Override public void close() {
        try { endpoint.close(); }
        finally { stopClients(); }
    }
}
