package dev.pschmitt.termux.api.apis;

import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import dev.pschmitt.termux.api.TermuxApiReceiver;
import dev.pschmitt.termux.api.util.ResultReturner;
import dev.pschmitt.termux.shared.logger.Logger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.PrintWriter;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * {@code tpp intent start|broadcast|service}: starts an activity, sends a broadcast or starts a service from the
 * app itself, instead of through the am socket. The request is a JSON object on standard input (see
 * {@link #buildIntent}); the answer is a JSON object, or {@code {"API_ERROR": "..."}} when the request failed.
 *
 * Runs inside the app's own API: it is not exported and only reachable through the API socket, like every other
 * API command.
 */
public class IntentAPI {

    private static final String LOG_TAG = "IntentAPI";

    /** How long an ordered broadcast may take until its final receiver has run. */
    static final long ORDERED_TIMEOUT_SECONDS = 20;

    /** Thrown for a request that is wrong or cannot be carried out; the message goes to the user. */
    static class IntentRequestException extends Exception {
        IntentRequestException(String message) {
            super(message);
        }
    }

    public static void onReceive(TermuxApiReceiver apiReceiver, final Context context, final Intent intent) {
        Logger.logDebug(LOG_TAG, "onReceive");

        ResultReturner.returnData(apiReceiver, intent, new ResultReturner.WithStringInput() {
            @Override
            public void writeResult(PrintWriter out) {
                JSONObject answer = new JSONObject();
                try {
                    answer = execute(context, new JSONObject(inputString));
                } catch (IntentRequestException e) {
                    answer = error(e.getMessage());
                } catch (JSONException e) {
                    answer = error("Invalid intent request: " + e.getMessage());
                } catch (Throwable t) {
                    Logger.logStackTraceWithMessage(LOG_TAG, "Intent request failed", t);
                    answer = error(t.getClass().getSimpleName() + ": " + t.getMessage());
                }
                out.println(answer.toString());
            }
        });
    }

    static JSONObject error(String message) {
        try {
            return new JSONObject().put("API_ERROR", message);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Carry out a request; the returned object is what is printed. */
    static JSONObject execute(Context context, JSONObject request) throws IntentRequestException, JSONException {
        String kind = request.optString("kind", "");
        Intent intent = buildIntent(request);
        JSONObject answer = new JSONObject();
        answer.put("intent", intent.toString());
        switch (kind) {
            case "start":
                startActivity(context, intent);
                answer.put("status", "started");
                return answer;
            case "broadcast":
                if (request.optBoolean("ordered", false)) {
                    sendOrdered(context, intent, answer);
                } else {
                    context.sendBroadcast(intent);
                    answer.put("status", "sent");
                }
                return answer;
            case "service":
                startService(context, intent, request.optBoolean("foreground", false), answer);
                return answer;
            default:
                throw new IntentRequestException("Unknown intent request kind '" + kind + "'");
        }
    }

    /**
     * The intent of a request: {@code kind} (start, broadcast, service), {@code action}, {@code data},
     * {@code type}, {@code categories} (array), {@code component} ({@code pkg/.Cls} or {@code pkg/pkg.Cls}),
     * {@code package}, {@code flags} (array of numbers and names) and {@code extras} (array of objects with
     * {@code t} (s, z, i, l, f, u or sa), {@code k} and {@code v}).
     */
    static Intent buildIntent(JSONObject request) throws IntentRequestException, JSONException {
        String kind = request.optString("kind", "");
        Intent intent = new Intent();
        String action = optString(request, "action");
        String data = optString(request, "data");
        String type = optString(request, "type");
        String component = optString(request, "component");
        String pkg = optString(request, "package");

        if (action != null) intent.setAction(action);
        if (data != null && type != null) {
            intent.setDataAndType(Uri.parse(data), type);
        } else if (data != null) {
            intent.setData(Uri.parse(data));
        } else if (type != null) {
            intent.setType(type);
        }
        JSONArray categories = request.optJSONArray("categories");
        for (int i = 0; categories != null && i < categories.length(); i++) {
            intent.addCategory(categories.getString(i));
        }
        if (component != null) {
            ComponentName name = ComponentName.unflattenFromString(component);
            if (name == null) {
                throw new IntentRequestException("Invalid component '" + component + "', expected PACKAGE/CLASS");
            }
            intent.setComponent(name);
        }
        if (pkg != null) intent.setPackage(pkg);

        int flags = 0;
        JSONArray flagList = request.optJSONArray("flags");
        for (int i = 0; flagList != null && i < flagList.length(); i++) {
            flags |= flagValue(flagList.get(i));
        }
        if ("start".equals(kind)) {
            // The app is not an activity: a start needs a task of its own.
            flags |= Intent.FLAG_ACTIVITY_NEW_TASK;
        }
        intent.addFlags(flags);

        JSONArray extras = request.optJSONArray("extras");
        for (int i = 0; extras != null && i < extras.length(); i++) {
            putExtra(intent, extras.getJSONObject(i));
        }

        if ("start".equals(kind) && action == null && data == null && type == null && component == null
            && pkg == null) {
            throw new IntentRequestException("Nothing to start: give an action, data, a type, a component or a package");
        }
        if ("service".equals(kind) && component == null && pkg == null && action == null) {
            throw new IntentRequestException("Nothing to start: give a component, a package or an action");
        }
        return intent;
    }

    private static String optString(JSONObject request, String key) {
        if (!request.has(key) || request.isNull(key)) return null;
        String value = request.optString(key, "");
        return value.isEmpty() ? null : value;
    }

    private static void putExtra(Intent intent, JSONObject extra) throws IntentRequestException, JSONException {
        String type = extra.getString("t");
        String key = extra.getString("k");
        String value = extra.isNull("v") ? "" : extra.getString("v");
        try {
            switch (type) {
                case "s":
                    intent.putExtra(key, value);
                    break;
                case "z":
                    if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
                        throw new NumberFormatException("not true or false");
                    }
                    intent.putExtra(key, Boolean.parseBoolean(value));
                    break;
                case "i":
                    intent.putExtra(key, Integer.decode(value));
                    break;
                case "l":
                    intent.putExtra(key, Long.decode(value));
                    break;
                case "f":
                    intent.putExtra(key, Float.parseFloat(value));
                    break;
                case "u":
                    intent.putExtra(key, Uri.parse(value));
                    break;
                case "sa":
                    intent.putExtra(key, value.split(",", -1));
                    break;
                default:
                    throw new IntentRequestException("Unknown extra type '" + type + "' for '" + key + "'");
            }
        } catch (NumberFormatException e) {
            throw new IntentRequestException("Invalid value '" + value + "' for extra '" + key + "' (" + e.getMessage() + ")");
        }
    }

    /** A flag given as a number (also hexadecimal) or as a name such as NEW_TASK or FLAG_ACTIVITY_NEW_TASK. */
    static int flagValue(Object flag) throws IntentRequestException {
        if (flag instanceof Number) return ((Number) flag).intValue();
        String text = String.valueOf(flag).trim();
        try {
            return (int) Long.decode(text).longValue();
        } catch (NumberFormatException ignored) {
            // a name
        }
        String name = text.toUpperCase(Locale.ROOT);
        if (name.startsWith("FLAG_")) name = name.substring("FLAG_".length());
        if (name.startsWith("ACTIVITY_")) name = name.substring("ACTIVITY_".length());
        switch (name) {
            case "NEW_TASK": return Intent.FLAG_ACTIVITY_NEW_TASK;
            case "CLEAR_TOP": return Intent.FLAG_ACTIVITY_CLEAR_TOP;
            case "CLEAR_TASK": return Intent.FLAG_ACTIVITY_CLEAR_TASK;
            case "SINGLE_TOP": return Intent.FLAG_ACTIVITY_SINGLE_TOP;
            case "MULTIPLE_TASK": return Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
            case "NEW_DOCUMENT": return Intent.FLAG_ACTIVITY_NEW_DOCUMENT;
            case "NO_HISTORY": return Intent.FLAG_ACTIVITY_NO_HISTORY;
            case "NO_ANIMATION": return Intent.FLAG_ACTIVITY_NO_ANIMATION;
            case "NO_USER_ACTION": return Intent.FLAG_ACTIVITY_NO_USER_ACTION;
            case "EXCLUDE_FROM_RECENTS": return Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS;
            case "REORDER_TO_FRONT": return Intent.FLAG_ACTIVITY_REORDER_TO_FRONT;
            case "RESET_TASK_IF_NEEDED": return Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED;
            case "PREVIOUS_IS_TOP": return Intent.FLAG_ACTIVITY_PREVIOUS_IS_TOP;
            case "GRANT_READ_URI_PERMISSION": return Intent.FLAG_GRANT_READ_URI_PERMISSION;
            case "GRANT_WRITE_URI_PERMISSION": return Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            case "GRANT_PERSISTABLE_URI_PERMISSION": return Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
            case "GRANT_PREFIX_URI_PERMISSION": return Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
            case "INCLUDE_STOPPED_PACKAGES": return Intent.FLAG_INCLUDE_STOPPED_PACKAGES;
            case "EXCLUDE_STOPPED_PACKAGES": return Intent.FLAG_EXCLUDE_STOPPED_PACKAGES;
            case "RECEIVER_FOREGROUND": return Intent.FLAG_RECEIVER_FOREGROUND;
            case "RECEIVER_REGISTERED_ONLY": return Intent.FLAG_RECEIVER_REGISTERED_ONLY;
            case "RECEIVER_REPLACE_PENDING": return Intent.FLAG_RECEIVER_REPLACE_PENDING;
            case "DEBUG_LOG_RESOLUTION": return Intent.FLAG_DEBUG_LOG_RESOLUTION;
            default:
                throw new IntentRequestException("Unknown flag '" + text + "'");
        }
    }

    /** Whether the app shows an activity right now (the case in which Android lets it start others). */
    private static boolean hasVisibleUi() {
        ActivityManager.RunningAppProcessInfo info = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(info);
        return info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            || info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE;
    }

    private static void startActivity(Context context, Intent intent) throws IntentRequestException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !hasVisibleUi()
            && !Settings.canDrawOverlays(context)) {
            throw new IntentRequestException("Android blocks starting activities from the background, and "
                + "TermuxPP has no \"Display over other apps\" permission. Grant it in Android Settings > Apps > "
                + "TermuxPP > Display over other apps, or open TermuxPP first.");
        }
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            throw new IntentRequestException("No activity found to handle " + intent.toString());
        } catch (SecurityException e) {
            throw new IntentRequestException("Not allowed to start the activity: " + e.getMessage());
        }
    }

    private static void sendOrdered(Context context, Intent intent, JSONObject answer)
        throws IntentRequestException, JSONException {
        final CountDownLatch done = new CountDownLatch(1);
        final int[] code = new int[1];
        final String[] data = new String[1];
        BroadcastReceiver result = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                code[0] = getResultCode();
                data[0] = getResultData();
                done.countDown();
            }
        };
        try {
            context.sendOrderedBroadcast(intent, null, result, new Handler(Looper.getMainLooper()),
                RESULT_OK, null, null);
            if (!done.await(ORDERED_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IntentRequestException("The ordered broadcast did not finish within "
                    + ORDERED_TIMEOUT_SECONDS + " seconds");
            }
        } catch (SecurityException e) {
            throw new IntentRequestException("Not allowed to send the broadcast: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IntentRequestException("Interrupted while waiting for the broadcast");
        }
        answer.put("status", "delivered");
        answer.put("result_code", code[0]);
        answer.put("result_data", data[0] == null ? JSONObject.NULL : data[0]);
    }

    /** The initial result code of an ordered broadcast. */
    private static final int RESULT_OK = android.app.Activity.RESULT_OK;

    private static void startService(Context context, Intent intent, boolean foreground, JSONObject answer)
        throws IntentRequestException, JSONException {
        ComponentName started;
        try {
            if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                started = context.startForegroundService(intent);
            } else {
                started = context.startService(intent);
            }
        } catch (SecurityException e) {
            throw new IntentRequestException("Not allowed to start the service: " + e.getMessage());
        } catch (IllegalStateException e) {
            // BackgroundServiceStartNotAllowedException and ForegroundServiceStartNotAllowedException
            throw new IntentRequestException("Android does not allow starting the service from the background: "
                + e.getMessage());
        }
        if (started == null) {
            throw new IntentRequestException("No service found to handle " + intent.toString());
        }
        answer.put("status", "started");
        answer.put("component", started.flattenToShortString());
        answer.put("foreground", foreground);
    }
}
