package io.github.miuzarte.scrcpyforandroid.mic;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.AudioTrack;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserManager;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Device-side helper, launched with app_process (shell uid) by the tablet app:
 *
 *   CLASSPATH=/data/local/tmp/scrcpy-mic-&lt;token&gt;.jar app_process / \
 *       io.github.miuzarte.scrcpyforandroid.mic.MicHelper &lt;socket&gt; &lt;token&gt; &lt;jarPath&gt;
 *
 * It listens on a localabstract socket, verifies the token, then reads raw
 * 16 kHz mono PCM16 chunks (exactly {@link #CHUNK_BYTES} bytes each). While audio
 * streams in, it watches AudioManager.getActiveRecordingConfigurations() and keeps
 * an AudioPolicy(MIX_ROLE_INJECTOR) + AudioMix(RULE_MATCH_UID) registered for the
 * normal apps that are recording (UID 10000..19999 per user + RECORD_AUDIO, not
 * silenced). PCM is written into the policy's AudioTrack, so those apps hear the
 * tablet microphone instead of the phone microphone.
 *
 * All audiopolicy APIs are hidden; they are reached through reflection so this
 * class only needs the public SDK to compile. This mirrors InkPilot's behavior
 * but is an independent implementation. Exits when the client closes the socket.
 */
public final class MicHelper {
    private static final int SAMPLE_RATE = 16000;
    /** 100 ms of 16 kHz mono PCM16; client and helper keep the same chunk size. */
    private static final int CHUNK_BYTES = 3200;
    private static final int HANDSHAKE_BYTES = 32;
    private static final long DEFER_MS = 3000L;
    private static final long RETRY_MS = 1000L;
    private static final String TAG = "[mic-helper] ";

    private MicHelper() {
    }

    public static void main(String[] args) {
        if (args.length < 3) {
            log("usage: <socketName> <token> <jarPath>");
            System.exit(2);
            return;
        }
        String socketName = args[0];
        String token = args[1];
        String jarPath = args[2];
        if (token.length() != HANDSHAKE_BYTES) {
            log("bad token length");
            System.exit(2);
            return;
        }
        if (Build.VERSION.SDK_INT < 33) {
            log("unsupported SDK " + Build.VERSION.SDK_INT + " (need 33+)");
            return;
        }

        MicRouteGuard guard = MicRouteGuard.open();
        int previous = guard.previousFailure();
        if (MicRouteGuard.shouldDefer(previous)) {
            log("previous helper died with a route open (mark=" + previous + "), deferring");
        }

        LocalServerSocket server = null;
        LocalSocket socket = null;
        Injector injector = null;
        try {
            server = new LocalServerSocket(socketName);
            final LocalServerSocket listen = server;
            Thread watchdog = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(15000L);
                        listen.close();
                    } catch (Exception ignored) {
                    }
                }
            }, "mic-helper-accept-timeout");
            watchdog.setDaemon(true);
            watchdog.start();

            socket = server.accept();
            socket.setSoTimeout(8000);
            DataInputStream input = new DataInputStream(socket.getInputStream());
            byte[] handshake = new byte[HANDSHAKE_BYTES];
            input.readFully(handshake);
            if (!MessageDigest.isEqual(handshake, token.getBytes(StandardCharsets.UTF_8))) {
                log("handshake rejected");
                return;
            }
            closeQuietly(server);
            server = null;

            Context context = systemContext();
            injector = new Injector(context, guard, previous);
            // Class loading + hidden API resolution are done; the jar can be unlinked now.
            unlinkSelf(jarPath);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            output.writeByte(1);
            output.flush();
            log("serving socket=" + socketName);

            byte[] chunk = new byte[CHUNK_BYTES];
            boolean firstChunk = true;
            while (true) {
                input.readFully(chunk);
                if (firstChunk) {
                    socket.setSoTimeout(1500);
                    firstChunk = false;
                }
                long now = SystemClock.elapsedRealtime();
                try {
                    injector.update(now);
                    injector.feed(chunk);
                } catch (Throwable t) {
                    log("injection error: " + t);
                    injector.recover(now);
                }
            }
        } catch (SocketTimeoutException timeout) {
            log("client idle timeout; closing route");
        } catch (Throwable t) {
            log("exiting: " + t);
        } finally {
            if (injector != null) {
                injector.close();
            }
            closeQuietly(socket);
            closeQuietly(server);
        }
    }

    private static Context systemContext() throws Exception {
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getMethod("systemMain").invoke(null);
        return (Context) activityThread.getMethod("getSystemContext").invoke(thread);
    }

    /** The helper jar is pushed per session; remove it once loaded to avoid residue. */
    private static void unlinkSelf(String jarPath) {
        try {
            if (jarPath.startsWith("/data/local/tmp/") && jarPath.endsWith(".jar")) {
                //noinspection ResultOfMethodCallIgnored
                new File(jarPath).delete();
            }
        } catch (RuntimeException ignored) {
        }
    }

    private static void closeQuietly(LocalSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(LocalServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void log(String message) {
        System.out.println(TAG + message);
    }

    /** Hidden audio-policy API surface, resolved once. */
    private static final class Api {
        static final Class<?> MIX_CLASS;
        static final Constructor<?> RULE_BUILDER_CTOR;
        static final Constructor<?> MIX_BUILDER_CTOR;
        static final Constructor<?> POLICY_BUILDER_CTOR;
        static final Method SET_TARGET_MIX_ROLE;
        static final Method ADD_MIX_RULE;
        static final Method RULE_BUILD;
        static final Method MIX_SET_FORMAT;
        static final Method MIX_SET_ROUTE_FLAGS;
        static final Method MIX_BUILD;
        static final Method POLICY_ADD_MIX;
        static final Method POLICY_BUILD;
        static final Method REGISTER_POLICY;
        static final Method UNREGISTER_POLICY;
        static final Method GET_REGISTRATION;
        static final Method CREATE_TRACK;
        static final int MIX_ROLE_INJECTOR;
        static final int RULE_MATCH_UID;
        static final int ROUTE_FLAG_LOOP_BACK;

        static {
            try {
                Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
                Class<?> ruleBuilder = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
                RULE_BUILDER_CTOR = ruleBuilder.getConstructor();
                SET_TARGET_MIX_ROLE = ruleBuilder.getMethod("setTargetMixRole", int.class);
                ADD_MIX_RULE = ruleBuilder.getMethod("addMixRule", int.class, Object.class);
                RULE_BUILD = ruleBuilder.getMethod("build");

                MIX_CLASS = Class.forName("android.media.audiopolicy.AudioMix");
                Class<?> mixBuilder = Class.forName("android.media.audiopolicy.AudioMix$Builder");
                MIX_BUILDER_CTOR = mixBuilder.getConstructor(ruleClass);
                MIX_SET_FORMAT = mixBuilder.getMethod("setFormat", AudioFormat.class);
                MIX_SET_ROUTE_FLAGS = mixBuilder.getMethod("setRouteFlags", int.class);
                MIX_BUILD = mixBuilder.getMethod("build");

                Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
                Class<?> policyBuilder = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
                POLICY_BUILDER_CTOR = policyBuilder.getConstructor(Context.class);
                POLICY_ADD_MIX = policyBuilder.getMethod("addMix", MIX_CLASS);
                POLICY_BUILD = policyBuilder.getMethod("build");
                REGISTER_POLICY = AudioManager.class.getMethod("registerAudioPolicy", policyClass);
                UNREGISTER_POLICY = AudioManager.class.getMethod("unregisterAudioPolicy", policyClass);
                GET_REGISTRATION = policyClass.getMethod("getRegistration");
                CREATE_TRACK = policyClass.getMethod("createAudioTrackSource", MIX_CLASS);

                MIX_ROLE_INJECTOR = ruleClass.getField("MIX_ROLE_INJECTOR").getInt(null);
                RULE_MATCH_UID = ruleClass.getField("RULE_MATCH_UID").getInt(null);
                ROUTE_FLAG_LOOP_BACK = MIX_CLASS.getField("ROUTE_FLAG_LOOP_BACK").getInt(null);
            } catch (Exception e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        static void ensure() {
            // Triggers class initialization; throws ExceptionInInitializerError if hidden APIs are absent.
        }
    }

    /** Owns the current AudioPolicy/AudioTrack route for the set of recording UIDs. */
    private static final class Injector {
        private final Context context;
        private final AudioManager audio;
        private final KeyguardManager keyguard;
        private final UserManager users;
        private final MicRouteGuard guard;
        private final Method clientUid;

        private Object policy;
        private AudioTrack track;
        private Set<Integer> uids = new LinkedHashSet<>();
        private long retryAfter;

        Injector(Context context, MicRouteGuard guard, int previousMark) throws Exception {
            if (Build.VERSION.SDK_INT < 33) {
                throw new UnsupportedOperationException("AudioPolicy injector requires API 33+");
            }
            this.context = context;
            this.guard = guard;
            this.audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            this.keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
            this.users = (UserManager) context.getSystemService(Context.USER_SERVICE);
            if (audio == null) {
                throw new IOException("Audio service unavailable");
            }
            if (context.checkPermission(
                    "android.permission.MODIFY_AUDIO_ROUTING", Process.myPid(), Process.myUid()
            ) != PackageManager.PERMISSION_GRANTED) {
                throw new SecurityException("Missing MODIFY_AUDIO_ROUTING permission");
            }
            Method uidMethod;
            try {
                uidMethod = AudioRecordingConfiguration.class.getMethod("getClientUid");
            } catch (NoSuchMethodException e) {
                uidMethod = null;
            }
            this.clientUid = uidMethod;
            Api.ensure();
            if (MicRouteGuard.shouldDefer(previousMark)) {
                this.retryAfter = SystemClock.elapsedRealtime() + DEFER_MS;
            }
        }

        void update(long now) throws Exception {
            if (now < retryAfter) {
                return;
            }
            if (restricted()) {
                closeRoute();
                return;
            }
            List<AudioRecordingConfiguration> configs = audio.getActiveRecordingConfigurations();
            List<MicFilter.Recording> recordings = new ArrayList<>();
            Set<Integer> permitted = new HashSet<>();
            if (configs != null) {
                for (AudioRecordingConfiguration config : configs) {
                    int uid = clientUid(config);
                    if (uid < 0) {
                        continue;
                    }
                    boolean silenced = config.isClientSilenced();
                    recordings.add(new MicFilter.Recording(uid, config.getClientAudioSource(), silenced));
                    if (!silenced && MicFilter.isAppUid(uid) && context.checkPermission(
                            "android.permission.RECORD_AUDIO", -1, uid
                    ) == PackageManager.PERMISSION_GRANTED) {
                        permitted.add(uid);
                    }
                }
            }
            Set<Integer> active = MicFilter.allowedUids(recordings, permitted);
            if (active.equals(uids)) {
                return;
            }
            closeRoute();
            if (!active.isEmpty()) {
                register(active);
            }
        }

        void feed(byte[] chunk) {
            AudioTrack current = track;
            if (current == null) {
                return;
            }
            if (restricted()) {
                closeRoute();
                return;
            }
            int offset = 0;
            while (offset < chunk.length) {
                int written = current.write(chunk, offset, chunk.length - offset, AudioTrack.WRITE_NON_BLOCKING);
                if (written == AudioTrack.ERROR_DEAD_OBJECT) {
                    log("input track stopped");
                    retryAfter = SystemClock.elapsedRealtime() + RETRY_MS;
                    closeRoute();
                    return;
                }
                if (written < 0) {
                    log("audio write failed: " + written);
                    retryAfter = SystemClock.elapsedRealtime() + RETRY_MS;
                    closeRoute();
                    return;
                }
                if (written == 0) {
                    return;
                }
                offset += written;
            }
        }

        void recover(long now) {
            retryAfter = now + RETRY_MS;
            closeRoute();
        }

        void close() {
            closeRoute();
            guard.clear();
        }

        private boolean restricted() {
            if (keyguard != null && keyguard.isKeyguardLocked()) {
                return true;
            }
            if (audio.isMicrophoneMute()) {
                return true;
            }
            if (users != null && users.hasUserRestriction("no_unmute_microphone")) {
                return true;
            }
            int mode = audio.getMode();
            return mode != AudioManager.MODE_NORMAL && mode != AudioManager.MODE_IN_COMMUNICATION;
        }

        private int clientUid(AudioRecordingConfiguration config) {
            if (clientUid == null) {
                return -1;
            }
            try {
                Object value = clientUid.invoke(config);
                return value instanceof Integer ? (Integer) value : -1;
            } catch (Exception e) {
                return -1;
            }
        }

        private void register(Set<Integer> targetUids) throws IOException {
            Object newPolicy = null;
            AudioTrack newTrack = null;
            try {
                Object ruleBuilder = Api.RULE_BUILDER_CTOR.newInstance();
                Api.SET_TARGET_MIX_ROLE.invoke(ruleBuilder, Api.MIX_ROLE_INJECTOR);
                for (Integer uid : targetUids) {
                    Api.ADD_MIX_RULE.invoke(ruleBuilder, Api.RULE_MATCH_UID, uid);
                }
                Object rule = Api.RULE_BUILD.invoke(ruleBuilder);

                guard.mark(MicRouteGuard.MARK_REGISTERING);
                Object mixBuilder = Api.MIX_BUILDER_CTOR.newInstance(rule);
                AudioFormat format = new AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build();
                Api.MIX_SET_FORMAT.invoke(mixBuilder, format);
                Api.MIX_SET_ROUTE_FLAGS.invoke(mixBuilder, Api.ROUTE_FLAG_LOOP_BACK);
                Object mix = Api.MIX_BUILD.invoke(mixBuilder);

                Object policyBuilder = Api.POLICY_BUILDER_CTOR.newInstance(context);
                Api.POLICY_ADD_MIX.invoke(policyBuilder, mix);
                newPolicy = Api.POLICY_BUILD.invoke(policyBuilder);

                Object result = Api.REGISTER_POLICY.invoke(audio, newPolicy);
                if (!(result instanceof Integer) || (Integer) result != 0) {
                    throw new IOException("Audio policy was rejected (" + result + ")");
                }
                String address = (String) Api.GET_REGISTRATION.invoke(newPolicy);
                if (address == null || address.isEmpty() || "0".equals(address)) {
                    throw new IOException("Missing route address");
                }

                guard.mark(MicRouteGuard.MARK_STARTING);
                newTrack = (AudioTrack) Api.CREATE_TRACK.invoke(newPolicy, mix);
                if (newTrack == null || newTrack.getState() != AudioTrack.STATE_INITIALIZED) {
                    throw new IOException("Input track unavailable");
                }
                newTrack.play();

                this.policy = newPolicy;
                this.track = newTrack;
                this.uids = new LinkedHashSet<>(targetUids);
                guard.mark(MicRouteGuard.MARK_ACTIVE);
                log("route active for uids=" + targetUids);
            } catch (Throwable e) {
                if (newTrack != null) {
                    try {
                        newTrack.release();
                    } catch (RuntimeException ignored) {
                    }
                }
                if (newPolicy != null) {
                    try {
                        Api.UNREGISTER_POLICY.invoke(audio, newPolicy);
                    } catch (Exception ignored) {
                    }
                }
                guard.clear();
                throw new IOException("Unable to inject microphone: " + e, e);
            }
        }

        private void closeRoute() {
            if (track == null && policy == null && uids.isEmpty()) {
                return;
            }
            AudioTrack oldTrack = track;
            Object oldPolicy = policy;
            track = null;
            policy = null;
            uids = new LinkedHashSet<>();
            if (oldTrack != null) {
                try {
                    oldTrack.release();
                } catch (RuntimeException ignored) {
                }
            }
            if (oldPolicy != null) {
                try {
                    Api.UNREGISTER_POLICY.invoke(audio, oldPolicy);
                } catch (Exception ignored) {
                }
            }
            guard.clear();
        }
    }
}
