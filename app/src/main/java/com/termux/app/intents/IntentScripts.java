package com.termux.app.intents;

import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import dev.pschmitt.termux.shared.termux.TermuxConstants;
import dev.pschmitt.termux.shared.termux.nix.TermuxNix;

/**
 * Scripts that other apps run with a broadcast: {@link IntentScriptReceiver} looks a script up by name in
 * {@code ~/.config/termuxpp/intents} (the Nix guest's home first, then the native one) and runs it in the
 * background with the broadcast's extras. This class holds the decisions that do not need Android: names,
 * authorization, the token file and the environment handed to the script.
 */
public final class IntentScripts {

    /** The action of a broadcast that names its script in {@link #EXTRA_SCRIPT}. */
    public static final String ACTION_RUN = TermuxConstants.TERMUX_PACKAGE_NAME + ".INTENT";
    /** The script's name, for broadcasts with {@link #ACTION_RUN}. */
    public static final String EXTRA_SCRIPT = "tpp_script";
    /** The shared secret, compared with the token file. Never passed on to the script. */
    public static final String EXTRA_TOKEN = "tpp_token";

    /** The scripts' directory, relative to the home. */
    public static final String SCRIPTS_HOME_PATH = ".config/termuxpp/intents";
    /** The token file, relative to the home. */
    public static final String TOKEN_HOME_PATH = ".config/termuxpp/intents.token";

    /** How long a script may run before it is terminated (seconds). */
    public static final int TIMEOUT_SECONDS = 600;

    /** Prefix of the environment variables that carry the extras. */
    public static final String ENV_EXTRA_PREFIX = "TPP_INTENT_EXTRA_";

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern NOT_ENV = Pattern.compile("[^A-Z0-9_]");

    /** Why a broadcast may run a script, or why not. */
    public enum Decision {
        /** Neither a token file nor allowed packages are configured: the feature is off. */
        DISABLED(false),
        /** The sender shared its identity and is on the allow-list. */
        ALLOWED_PACKAGE(true),
        /** The broadcast carried the right token. */
        ALLOWED_TOKEN(true),
        /** Neither of the above. */
        DENIED(false);

        public final boolean allowed;

        Decision(boolean allowed) {
            this.allowed = allowed;
        }
    }

    private IntentScripts() {}

    /** A script name: letters, digits, {@code . _ -}, not starting with a dot, at most 128 characters. */
    public static boolean isValidName(@Nullable String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /**
     * The script a broadcast asks for: the {@link #EXTRA_SCRIPT} extra for {@link #ACTION_RUN}, otherwise the
     * action itself (broadcasts sent to the receiver's class may carry any action). {@code null} if invalid.
     */
    @Nullable
    public static String scriptName(@Nullable String action, @Nullable String scriptExtra) {
        String name = ACTION_RUN.equals(action) ? scriptExtra : action;
        return isValidName(name) ? name : null;
    }

    /** The comma- or whitespace-separated package allow-list. */
    @NonNull
    public static Set<String> parsePackages(@Nullable String value) {
        Set<String> packages = new LinkedHashSet<>();
        if (value == null) return packages;
        for (String item : value.split("[,\\s]+")) {
            if (!item.isEmpty()) packages.add(item);
        }
        return packages;
    }

    /**
     * Whether a broadcast may run a script.
     *
     * @param senderPackage the sender's package if it shared its identity (Android 14+), else {@code null}
     * @param allowedPackages senders that need no token
     * @param providedToken the {@link #EXTRA_TOKEN} extra
     * @param expectedToken the token file's content, {@code null} if there is none
     */
    @NonNull
    public static Decision authorize(@Nullable String senderPackage, @NonNull Set<String> allowedPackages,
                                     @Nullable String providedToken, @Nullable String expectedToken) {
        boolean tokenConfigured = expectedToken != null && !expectedToken.isEmpty();
        if (!tokenConfigured && allowedPackages.isEmpty()) return Decision.DISABLED;
        if (senderPackage != null && allowedPackages.contains(senderPackage)) return Decision.ALLOWED_PACKAGE;
        if (tokenConfigured && providedToken != null && tokensEqual(providedToken, expectedToken))
            return Decision.ALLOWED_TOKEN;
        return Decision.DENIED;
    }

    /** Constant-time comparison of the tokens' bytes. */
    @VisibleForTesting
    static boolean tokensEqual(@NonNull String provided, @NonNull String expected) {
        return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8),
            expected.getBytes(StandardCharsets.UTF_8));
    }

    /** The token file's first line, trimmed; {@code null} if missing, unreadable or empty. */
    @Nullable
    public static String readToken(@NonNull List<File> candidates) {
        for (File file : candidates) {
            if (!file.isFile()) continue;
            try {
                List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
                String token = lines.isEmpty() ? "" : lines.get(0).trim();
                return token.isEmpty() ? null : token;
            } catch (IOException | SecurityException e) {
                return null;
            }
        }
        return null;
    }

    /** The directories to look in, in order: the guest's (if the Nix guest is ready), then the native one. */
    @NonNull
    public static List<File> homeFiles(@NonNull String homePath) {
        List<File> files = new ArrayList<>();
        for (String path : TermuxNix.configPaths(Collections.singletonList(
            TermuxConstants.TERMUX_HOME_DIR_PATH + "/" + homePath))) {
            files.add(TermuxNix.resolveGuestPath(new File(path)));
        }
        return files;
    }

    /** An extra's key as an environment variable name: {@code TPP_INTENT_EXTRA_} plus the key in upper case. */
    @NonNull
    public static String envName(@NonNull String key) {
        return ENV_EXTRA_PREFIX + NOT_ENV.matcher(key.toUpperCase(Locale.ROOT)).replaceAll("_");
    }

    /** Whether an extra's value is passed on: strings, numbers, booleans and characters. */
    public static boolean isSimpleValue(@Nullable Object value) {
        return value instanceof CharSequence || value instanceof Number || value instanceof Boolean
            || value instanceof Character;
    }

    /** The extras passed on to the script, sorted by key, without the token and the script name. */
    @NonNull
    public static List<String> passedKeys(@Nullable Bundle extras) {
        List<String> keys = new ArrayList<>();
        if (extras == null) return keys;
        for (String key : new TreeSet<>(extras.keySet())) {
            if (key == null || EXTRA_TOKEN.equals(key) || EXTRA_SCRIPT.equals(key)) continue;
            if (isSimpleValue(extras.get(key))) keys.add(key);
        }
        return keys;
    }

    /** The passed extras as a JSON object (numbers and booleans keep their type), for the script's stdin. */
    @NonNull
    public static String extrasJson(@Nullable Bundle extras) {
        JSONObject json = new JSONObject();
        for (String key : passedKeys(extras)) {
            Object value = extras.get(key);
            try {
                json.put(key, value instanceof Number || value instanceof Boolean ? value : String.valueOf(value));
            } catch (JSONException e) {
                // A non-finite double: pass it as text.
                try {
                    json.put(key, String.valueOf(value));
                } catch (JSONException ignored) {
                    // Cannot happen for a string value.
                }
            }
        }
        return json.toString();
    }

    /**
     * The environment for the script as name/value pairs: {@code TPP_INTENT_NAME}, {@code TPP_INTENT_ACTION},
     * {@code TPP_INTENT_SENDER} (empty when the sender did not share its identity) and one
     * {@code TPP_INTENT_EXTRA_<KEY>} per passed extra.
     */
    @NonNull
    public static List<String> environment(@NonNull String name, @Nullable String action,
                                           @Nullable String senderPackage, @Nullable Bundle extras) {
        List<String> pairs = new ArrayList<>(Arrays.asList(
            "TPP_INTENT_NAME", name,
            "TPP_INTENT_ACTION", action == null ? "" : action,
            "TPP_INTENT_SENDER", senderPackage == null ? "" : senderPackage));
        for (String key : passedKeys(extras)) {
            pairs.add(envName(key));
            pairs.add(String.valueOf(extras.get(key)));
        }
        return pairs;
    }

    /**
     * The shell code that exports the name/value pairs following the script path and runs the script with a
     * timeout. {@code $1} is the script path; for the guest it is relative to {@code $HOME}. The native prefix
     * may have no {@code timeout} (with the Nix guest it is nearly empty), so Android's toybox one is the
     * fallback.
     */
    @NonNull
    public static String wrapper(boolean guest) {
        return (guest ? "s=\"$HOME/$1\"" : "s=$1") + "; shift\n"
            + "while [ \"$#\" -ge 2 ]; do export \"$1=$2\"; shift 2; done\n"
            + "t=$(command -v timeout 2>/dev/null) || t=\n"
            + "if [ -z \"$t\" ] && [ -x /system/bin/timeout ]; then t=/system/bin/timeout; fi\n"
            + "if [ -n \"$t\" ]; then exec \"$t\" -k 10 " + TIMEOUT_SECONDS + " \"$s\"; fi\n"
            + "exec \"$s\"";
    }
}
