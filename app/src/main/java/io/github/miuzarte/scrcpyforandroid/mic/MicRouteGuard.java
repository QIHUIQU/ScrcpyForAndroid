package io.github.miuzarte.scrcpyforandroid.mic;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Remembers whether the previous helper died with an audio route still registered.
 * A helper that crashed while injecting leaves the AudioPolicy registered; starting
 * another one immediately on every reconnect can spiral (boot loop / stuck route).
 * When the state file belongs to the current boot with an "in progress/active" mark,
 * the next helper backs off before registering.
 *
 * State file: /data/local/tmp/scrcpy-mic-route.state, content "&lt;boot_id&gt; &lt;mark&gt;".
 */
public final class MicRouteGuard {
    public static final int MARK_REGISTERING = 8;
    public static final int MARK_STARTING = 9;
    public static final int MARK_ACTIVE = 10;
    public static final String DEFAULT_STATE_PATH = "/data/local/tmp/scrcpy-mic-route.state";

    private final File state;
    private final String bootId;

    public MicRouteGuard(File state, String bootId) {
        this.state = state;
        this.bootId = bootId == null ? "" : bootId;
    }

    public static MicRouteGuard open() {
        return new MicRouteGuard(new File(DEFAULT_STATE_PATH), readBootId());
    }

    public static String readBootId() {
        try (BufferedReader reader = new BufferedReader(
                new FileReader("/proc/sys/kernel/random/boot_id"))) {
            String line = reader.readLine();
            if (line != null) {
                return line.trim();
            }
        } catch (IOException | RuntimeException ignored) {
        }
        return "";
    }

    /** 0 when the file is absent, belongs to another boot, or is malformed. */
    public static int parsePreviousMark(String content, String currentBoot) {
        if (content == null || currentBoot == null || currentBoot.isEmpty()) {
            return 0;
        }
        String[] parts = content.trim().split("\\s+");
        if (parts.length != 2 || !currentBoot.equals(parts[0])) {
            return 0;
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static boolean shouldDefer(int previousMark) {
        return previousMark == MARK_REGISTERING
                || previousMark == MARK_STARTING
                || previousMark == MARK_ACTIVE;
    }

    public int previousFailure() {
        try (RandomAccessFile raf = new RandomAccessFile(state, "rw")) {
            byte[] buffer = new byte[(int) Math.min(raf.length(), 256)];
            raf.readFully(buffer);
            return parsePreviousMark(new String(buffer, StandardCharsets.UTF_8), bootId);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    public void mark(int value) {
        try (RandomAccessFile raf = new RandomAccessFile(state, "rw")) {
            raf.setLength(0);
            raf.write((bootId + " " + value + "\n").getBytes(StandardCharsets.UTF_8));
            raf.getFD().sync();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    public void clear() {
        try (RandomAccessFile raf = new RandomAccessFile(state, "rw")) {
            raf.setLength(0);
        } catch (IOException | RuntimeException ignored) {
        }
    }
}
