import android.media.*;
import android.os.Looper;

/** Plays 6 s of silence on the speaker like a call does, and counts what the speaker does not take. Runs with app_process. Not a part of the app. */
public class SpeakerTest {
    static final int RATE = 48000, STEP = 768;

    static void run(String name, int usage, int mode, int room) throws Exception {
        AudioTrack t = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setPerformanceMode(mode).setBufferSizeInBytes(15 * STEP * 2).setTransferMode(AudioTrack.MODE_STREAM).build();
        t.setBufferSizeInFrames(room);
        t.play();
        short[] block = new short[STEP];
        long start = System.nanoTime();
        int lost = 0, late = 0;
        StringBuilder taken = new StringBuilder();
        for (int i = 0; i < 375; i++) {
            long wait = start + i * 16_000_000L - System.nanoTime();
            if (wait > 0) Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000)); else if (wait < -16_000_000L) late++;
            int n = Math.max(0, t.write(block, 0, STEP, AudioTrack.WRITE_NON_BLOCKING));
            lost += STEP - n;
            if (i >= 200 && i < 264) taken.append(n == STEP ? '#' : n == 0 ? '.' : '+');
        }
        int head = t.getPlaybackHeadPosition();
        System.out.println(name + ": lost " + lost / 48 + " ms of 6000, played " + head / 48 + " ms, breaks " + t.getUnderrunCount()
            + ", room " + t.getBufferSizeInFrames() + "/" + t.getBufferCapacityInFrames() + ", mode " + t.getPerformanceMode() + ", late " + late + ", " + taken);
        t.pause(); t.flush(); t.release();
    }

    /** SpeakerTest [steps of 16 ms that may wait]... */
    public static void main(String[] a) throws Exception {
        Looper.prepareMainLooper();
        for (String room : a) run("room " + room, AudioAttributes.USAGE_VOICE_COMMUNICATION, AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, Integer.parseInt(room) * STEP);
        System.exit(0);
    }
}
