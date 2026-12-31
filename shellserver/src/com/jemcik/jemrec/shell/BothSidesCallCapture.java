package com.jemcik.jemrec.shell;

import com.genymobile.scrcpy.audio.AudioCapture;
import com.genymobile.scrcpy.audio.AudioCaptureException;
import com.genymobile.scrcpy.audio.AudioConfig;
import com.genymobile.scrcpy.util.Ln;

import android.media.MediaCodec;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * A phone call recorded with BOTH sides in it, whatever its route and
 * whatever the modem's VOICE_CALL capture hands over.
 *
 * VOICE_CALL is a property of the device's audio HAL, and the reports say it
 * comes back one-sided on ordinary calls: with the call on the earpiece or the
 * speaker the far end was missing (the user's voice alone), and sometimes the
 * user's own side was missing instead, the far end alone. On a Bluetooth
 * headset the far end is routed to the headset outside the part of the voice
 * path VOICE_CALL taps, so the right channel - where a phone that splits the
 * sides puts the other person (Checks.stereo) - is silent while the left has
 * the user.
 *
 * So the modem capture still runs, as the clock and for whichever side it
 * does carry, and the missing side is taken from Android's copy of the call
 * instead (Voip.newPhoneCapture: the microphone on the left, the call's
 * playback on the right, the same audio policy the messenger and Wi-Fi-calling
 * paths already use). A channel is only replaced while it is silent, block by
 * block: a phone whose VOICE_CALL does carry both sides is left exactly as it
 * was. If Android refuses the copy, or gives nothing, the call is recorded as
 * it was before.
 *
 * The copy is kept in a ring, not consumed block for block: VOICE_CALL reads
 * 1024 frames at a time and the copy 960, so matching blocks one-to-one would
 * either drop or repeat frames and the overlaid side would drift out of step
 * within seconds of a long call.
 */
final class BothSidesCallCapture implements AudioCapture {

    private static final int FRAME_BYTES = AudioConfig.CHANNELS * AudioConfig.BYTES_PER_SAMPLE;
    /** Below this RMS a channel has nothing in it: about -78 dBFS, quieter
     *  than any speech or room noise a call carries. */
    private static final double SILENCE = 4.0;
    /** A channel this much quieter than the other one is the missing one. */
    private static final double SHARE = 0.05;
    /** Two seconds of the copy, more than enough to ride out the block size
     *  difference and a slow read. */
    private static final int RING_FRAMES = 48_000 * 2;

    private final AudioCapture call;
    private volatile @Nullable AudioCapture copy;

    private final ByteBuffer copyBuffer =
            ByteBuffer.allocateDirect(AudioConfig.MAX_READ_SIZE).order(ByteOrder.nativeOrder());
    private final MediaCodec.BufferInfo copyInfo = new MediaCodec.BufferInfo();

    /** Interleaved stereo frames of the copy, oldest at [ringStart]. */
    private final short[] ring = new short[RING_FRAMES * 2];
    private int ringStart;
    private int ringSize;

    private boolean notedCopyRead;
    private boolean notedOverlay;

    BothSidesCallCapture(AudioCapture call, @Nullable AudioCapture copy) {
        this.call = call;
        this.copy = copy;
    }

    @Override
    public void checkCompatibility() throws AudioCaptureException {
        call.checkCompatibility();
    }

    @Override
    public void start() throws AudioCaptureException {
        call.start();
        AudioCapture c = copy;
        if (c == null) {
            return;
        }
        try {
            c.start();
        } catch (Throwable t) {
            // One side is still what the call capture has; never lose that.
            // Stopped rather than dropped: a copy that claimed the audio
            // policy must give it back, or the daemon holds it for the rest
            // of its life.
            copy = null;
            try {
                c.stop();
            } catch (Throwable ignored) {
                // Never started, or already gone.
            }
            Ln.w("recording: could not copy the other side of the call; the call capture stays: " + t);
            return;
        }
        Ln.i("recording: the call's missing side will be taken from Android's copy of it");
    }

    @Override
    public int read(ByteBuffer out, MediaCodec.BufferInfo info) {
        int bytes = call.read(out, info);
        if (bytes <= 0 || copy == null) {
            return bytes;
        }
        int frames = bytes / FRAME_BYTES;
        if (frames <= 0) {
            return bytes;
        }
        // Always drain copy on every read() so ring stays time-aligned with call.
        fill(frames);
        out.order(ByteOrder.nativeOrder());
        double near = channel(out, frames, 0);
        double far = channel(out, frames, AudioConfig.BYTES_PER_SAMPLE);
        if (near < SILENCE && far < SILENCE) {
            // A capture that is silent on both sides is no capture at all -
            // the call is on a path VOICE_CALL does not tap. The copy has the
            // whole call then.
            return overlay(out, frames, true, true);
        }
        boolean nearMissing = near < Math.max(SILENCE, far * SHARE);
        boolean farMissing = far < Math.max(SILENCE, near * SHARE);
        if (!nearMissing && !farMissing) {
            // The call capture has both sides itself; discard the matching copy
            // frames so the ring stays time-aligned with call.
            int discard = Math.min(frames, ringSize);
            if (discard > 0) {
                ringStart = (ringStart + discard) % RING_FRAMES;
                ringSize -= discard;
            }
            return bytes;
        }
        return overlay(out, frames, nearMissing, farMissing);
    }

    /** Write the copy's [nearMissing] and/or [farMissing] channels over
     *  [pcm]'s [frames], from the ring. */
    private int overlay(ByteBuffer pcm, int frames, boolean nearMissing, boolean farMissing) {
        int usable = Math.min(frames, ringSize);
        if (usable <= 0) {
            return frames * FRAME_BYTES;
        }
        for (int i = 0; i < usable; i++) {
            int at = ((ringStart + i) % RING_FRAMES) * 2;
            if (nearMissing) {
                pcm.putShort(i * FRAME_BYTES, ring[at]);
            }
            if (farMissing) {
                pcm.putShort(i * FRAME_BYTES + AudioConfig.BYTES_PER_SAMPLE, ring[at + 1]);
            }
        }
        ringStart = (ringStart + usable) % RING_FRAMES;
        ringSize -= usable;
        if (!notedOverlay) {
            notedOverlay = true;
            Ln.i("recording: the call capture is missing " + (nearMissing && farMissing
                    ? "both sides" : nearMissing ? "this side" : "the other side")
                    + "; taking it from the copy");
        }
        return frames * FRAME_BYTES;
    }

    /** Whether the block has [frames] frames of the copy, reading more if
     *  needed. False if the copy had nothing to give. */
    private void fill(int frames) {
        while (ringSize < frames) {
            if (!readCopy()) {
                return;
            }
        }
    }

    /** The RMS of one channel of [pcm]'s [frames]. */
    private static double channel(ByteBuffer pcm, int frames, int offset) {
        double sum = 0;
        for (int i = 0; i < frames; i++) {
            double v = pcm.getShort(i * FRAME_BYTES + offset);
            sum += v * v;
        }
        return Math.sqrt(sum / frames);
    }

    /** One block from the copy, appended to the ring. False if there is none
     *  (the copy is gone, or it had nothing yet). */
    private boolean readCopy() {
        AudioCapture c = copy;
        if (c == null) {
            return false;
        }
        try {
            copyBuffer.clear();
            copyBuffer.order(ByteOrder.nativeOrder());
            int bytes = c.read(copyBuffer, copyInfo);
            if (bytes <= 0) {
                return false;
            }
            int frames = bytes / FRAME_BYTES;
            if (frames <= 0) {
                return false;
            }
            append(frames);
            return true;
        } catch (Throwable t) {
            if (!notedCopyRead) {
                notedCopyRead = true;
                Ln.w("recording: could not read the other side of the call; the call capture stays: " + t);
            }
            return false;
        }
    }

    /** Append [frames] of the copy, which [readCopy] left in [copyBuffer]. */
    private void append(int frames) {
        int keep = Math.min(frames, RING_FRAMES);
        int skip = frames - keep;
        if (ringSize + keep > RING_FRAMES) {
            // Older frames go: a copy that ran ahead must not push the
            // current ones out of the ring.
            int drop = ringSize + keep - RING_FRAMES;
            ringStart = (ringStart + drop) % RING_FRAMES;
            ringSize -= drop;
        }
        int at = (ringStart + ringSize) % RING_FRAMES;
        int first = Math.min(keep, RING_FRAMES - at);
        for (int i = 0; i < first; i++) {
            ring[(at + i) * 2] = copyBuffer.getShort((skip + i) * FRAME_BYTES);
            ring[(at + i) * 2 + 1] =
                    copyBuffer.getShort((skip + i) * FRAME_BYTES + AudioConfig.BYTES_PER_SAMPLE);
        }
        for (int i = first; i < keep; i++) {
            ring[(i - first) * 2] = copyBuffer.getShort((skip + i) * FRAME_BYTES);
            ring[(i - first) * 2 + 1] =
                    copyBuffer.getShort((skip + i) * FRAME_BYTES + AudioConfig.BYTES_PER_SAMPLE);
        }
        ringSize += keep;
    }

    @Override
    public void stop() {
        AudioCapture c = copy;
        copy = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable t) {
                Ln.w("recording: could not stop the copy of the call: " + t);
            }
        }
        call.stop();
    }
}
