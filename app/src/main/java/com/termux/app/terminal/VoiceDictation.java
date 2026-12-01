package com.termux.app.terminal;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.R;
import com.termux.app.TermuxActivity;
import com.termux.terminal.TerminalSession;

import java.util.List;

import dev.pschmitt.termux.shared.android.PermissionUtils;
import dev.pschmitt.termux.shared.logger.Logger;

/**
 * Dictation without the keyboard: listens once with Android's {@link SpeechRecognizer} and pastes
 * the transcript into the session that was current when it started, like a paste from the
 * clipboard (bracketed paste when the program asked for it). Nothing is submitted: no Enter is
 * sent. The {@code voice-input} action and {@code tpp voice} start it; starting it again while it
 * listens stops it, and the words heard so far are still pasted.
 *
 * The recognizer stops on its own after a pause. It uses the device language unless a language
 * tag is given. The microphone permission is asked for on first use.
 */
public final class VoiceDictation {

    private static final String LOG_TAG = "VoiceDictation";

    /** The request code of the microphone permission prompt. */
    public static final int REQUEST_RECORD_AUDIO = 1311;

    private final TermuxActivity mActivity;
    @Nullable private SpeechRecognizer mRecognizer;
    @Nullable private TerminalSession mTarget;
    /** Whether to start once the microphone permission is granted. */
    private boolean mStartAfterPermission;
    @Nullable private String mPendingLanguage;

    public VoiceDictation(@NonNull TermuxActivity activity) {
        mActivity = activity;
    }

    public boolean isListening() {
        return mRecognizer != null;
    }

    /** Stops if listening, otherwise starts. */
    public void toggle(@Nullable String language) {
        if (isListening()) stop();
        else start(language);
    }

    /**
     * Starts listening for the current session.
     *
     * @param language A BCP 47 language tag like {@code en-US}, or {@code null} for the device language.
     * @return Whether it listens now or asked for the microphone permission.
     */
    public boolean start(@Nullable String language) {
        if (isListening()) return true;
        if (!SpeechRecognizer.isRecognitionAvailable(mActivity)) {
            mActivity.showToast(mActivity.getString(R.string.msg_voice_input_unavailable), true);
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            && !PermissionUtils.checkPermission(mActivity, Manifest.permission.RECORD_AUDIO)) {
            mStartAfterPermission = true;
            mPendingLanguage = language;
            return PermissionUtils.requestPermission(mActivity, Manifest.permission.RECORD_AUDIO, REQUEST_RECORD_AUDIO);
        }
        TerminalSession session = mActivity.getCurrentSession();
        if (session == null || !session.isRunning()) return false;

        mTarget = session;
        mRecognizer = SpeechRecognizer.createSpeechRecognizer(mActivity);
        mRecognizer.setRecognitionListener(new Listener());
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, mActivity.getPackageName())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        if (language != null && !language.isEmpty())
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
        Logger.logDebug(LOG_TAG, "Listening" + (language == null ? "" : " in " + language));
        mRecognizer.startListening(intent);
        mActivity.showToast(mActivity.getString(R.string.msg_voice_input_listening), false);
        return true;
    }

    /** Stops listening; what was heard so far is still recognized and pasted. */
    public void stop() {
        if (mRecognizer != null) mRecognizer.stopListening();
    }

    /** Drops the recognition without pasting anything, for example when the app goes away. */
    public void cancel() {
        mStartAfterPermission = false;
        release();
    }

    /** Forwarded from the activity: starts the dictation that waited for the permission. */
    public void onRequestPermissionsResult(int requestCode, @NonNull int[] grantResults) {
        if (requestCode != REQUEST_RECORD_AUDIO || !mStartAfterPermission) return;
        mStartAfterPermission = false;
        if (grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
            start(mPendingLanguage);
        else
            mActivity.showToast(mActivity.getString(R.string.msg_voice_input_permission_denied), true);
    }

    private void release() {
        if (mRecognizer != null) {
            mRecognizer.destroy();
            mRecognizer = null;
        }
        mTarget = null;
    }

    private void deliver(@Nullable String text) {
        TerminalSession target = mTarget;
        release();
        if (text == null || text.trim().isEmpty() || target == null || !target.isRunning()) return;
        target.getEmulator().paste(text);
    }

    @Nullable
    private static String first(@Nullable Bundle results) {
        if (results == null) return null;
        List<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private final class Listener implements RecognitionListener {
        /** The latest partial result, pasted if the recognizer ends without a final one. */
        @Nullable private String mPartial;

        @Override public void onReadyForSpeech(Bundle params) { }
        @Override public void onBeginningOfSpeech() { }
        @Override public void onRmsChanged(float rmsdB) { }
        @Override public void onBufferReceived(byte[] buffer) { }
        @Override public void onEndOfSpeech() { }
        @Override public void onEvent(int eventType, Bundle params) { }

        @Override
        public void onPartialResults(Bundle partialResults) {
            String partial = first(partialResults);
            if (partial != null && !partial.isEmpty()) mPartial = partial;
        }

        @Override
        public void onResults(Bundle results) {
            String text = first(results);
            deliver(text != null && !text.isEmpty() ? text : mPartial);
        }

        @Override
        public void onError(int error) {
            Logger.logDebug(LOG_TAG, "Recognition error " + error);
            if (mPartial != null) {
                deliver(mPartial);
                return;
            }
            release();
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    mActivity.showToast(mActivity.getString(R.string.msg_voice_input_nothing_heard), false);
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    mActivity.showToast(mActivity.getString(R.string.msg_voice_input_permission_denied), true);
                    break;
                case SpeechRecognizer.ERROR_CLIENT:
                    // Stopped before anything was heard.
                    break;
                default:
                    mActivity.showToast(mActivity.getString(R.string.msg_voice_input_failed, error), true);
                    break;
            }
        }
    }

}
