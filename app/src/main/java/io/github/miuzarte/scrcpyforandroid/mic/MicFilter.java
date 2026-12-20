package io.github.miuzarte.scrcpyforandroid.mic;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure UID filtering rules for "inject the tablet microphone into the app that is
 * currently recording". Kept free of Android types so the device helper and JVM
 * unit tests run the exact same logic.
 */
public final class MicFilter {
    private MicFilter() {
    }

    public static final class Recording {
        public final int uid;
        public final int source;
        public final boolean silenced;

        public Recording(int uid, int source, boolean silenced) {
            this.uid = uid;
            this.source = source;
            this.silenced = silenced;
        }
    }

    /** Normal app UIDs are 10000..19999 per user; multiuser UIDs carry a user offset. */
    public static boolean isAppUid(int uid) {
        int appId = uid % 100000;
        return appId >= 10000 && appId <= 19999;
    }

    /** Recording sources we are willing to override (mirrors InkPilot's ordinary sources). */
    public static boolean isOrdinarySource(int source) {
        switch (source) {
            case 0: // DEFAULT
            case 1: // MIC
            case 5: // CAMCORDER
            case 6: // VOICE_RECOGNITION
            case 7: // VOICE_COMMUNICATION
            case 9: // UNPROCESSED
                return true;
            default:
                return false;
        }
    }

    /**
     * UIDs that are actively recording and eligible for injection: normal app uid,
     * holds RECORD_AUDIO (caller pre-filters [permittedUids]), not silenced by the
     * system, ordinary source.
     */
    public static Set<Integer> allowedUids(List<Recording> recordings, Set<Integer> permittedUids) {
        LinkedHashSet<Integer> result = new LinkedHashSet<>();
        if (recordings == null) {
            return result;
        }
        for (Recording recording : recordings) {
            if (recording == null || recording.silenced) {
                continue;
            }
            if (!isAppUid(recording.uid) || !isOrdinarySource(recording.source)) {
                continue;
            }
            if (permittedUids == null || !permittedUids.contains(recording.uid)) {
                continue;
            }
            result.add(recording.uid);
        }
        return result;
    }
}
