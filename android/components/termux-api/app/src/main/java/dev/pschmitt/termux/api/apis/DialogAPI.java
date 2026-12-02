package dev.pschmitt.termux.api.apis;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.InputType;
import android.util.JsonWriter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.DialogFragment;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.timepicker.MaterialTimePicker;
import com.google.android.material.timepicker.TimeFormat;

import dev.pschmitt.termux.api.R;
import dev.pschmitt.termux.api.activities.TermuxApiPermissionActivity;
import dev.pschmitt.termux.api.util.ResultReturner;
import dev.pschmitt.termux.shared.activity.media.AppCompatActivityUtils;
import dev.pschmitt.termux.shared.interact.DialogUtils;
import dev.pschmitt.termux.shared.logger.Logger;
import dev.pschmitt.termux.shared.termux.theme.TermuxThemeUtils;
import dev.pschmitt.termux.shared.theme.NightMode;
import dev.pschmitt.termux.shared.view.KeyboardUtils;

import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * API that allows receiving user input interactively in a variety of different ways.
 * <p>
 * Every widget is a Material dialog built by {@link DialogUtils}, so it takes the look of the app
 * from the theme of {@link DialogActivity} (the app replaces that theme with its own in its
 * manifest). A {@code dialog_id} extra names the dialog, and a later call with a {@code dismiss}
 * extra of that id closes it without an answer: {@code tpp dialog} sends that on Ctrl-C.
 */
public class DialogAPI {

    private static final String LOG_TAG = "DialogAPI";

    /** The id of the dialog of a call, chosen by the client. */
    static final String EXTRA_DIALOG_ID = "dialog_id";
    /** The id of a dialog to close: the call only does that and answers nothing. */
    static final String EXTRA_DISMISS = "dismiss";
    /** Show the widget as a bottom sheet instead of a dialog. */
    static final String EXTRA_BOTTOM_SHEET = "bottom_sheet";

    public static void onReceive(final BroadcastReceiver receiver, final Context context, final Intent intent) {
        Logger.logDebug(LOG_TAG, "onReceive");

        String dismiss = intent.getStringExtra(EXTRA_DISMISS);
        if (dismiss != null) {
            DialogActivity.dismiss(dismiss);
            ResultReturner.noteDone(receiver, intent);
            return;
        }

        context.startActivity(new Intent(context, DialogActivity.class).putExtras(intent.getExtras()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }



    public static class DialogActivity extends AppCompatActivity {

        private static final String LOG_TAG = "DialogActivity";

        /** The dialogs that are open, by their id. */
        private static final Map<String, WeakReference<DialogActivity>> OPEN = new HashMap<>();
        /** Ids that were dismissed before their dialog opened. */
        private static final Set<String> DISMISSED = new HashSet<>();

        private volatile boolean resultReturned = false;
        private InputMethod mInputMethod;
        private String mDialogId;

        /**
         * If activity was restarted.
         */
        private boolean mIsActivityRecreated = false;

        private static final String ARG_ACTIVITY_RECREATED = "activity_recreated";

        /** Close the dialog with the id without an answer: its client is gone. */
        static void dismiss(@NonNull String id) {
            DialogActivity activity;
            synchronized (OPEN) {
                WeakReference<DialogActivity> ref = OPEN.remove(id);
                activity = ref == null ? null : ref.get();
                if (activity == null) {
                    // The dismissal may come before the activity is created, or after it is gone.
                    if (DISMISSED.size() > 32) DISMISSED.clear();
                    DISMISSED.add(id);
                    return;
                }
            }
            Logger.logDebug(LOG_TAG, "Dismissing dialog " + id);
            activity.runOnUiThread(activity::closeWithoutAnswer);
        }

        private void closeWithoutAnswer() {
            // No one waits for the answer any more: writing it would only fail.
            synchronized (this) {
                resultReturned = true;
            }
            if (mInputMethod != null) mInputMethod.dismiss();
            finish();
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            Logger.logDebug(LOG_TAG, "onCreate");

            // The night mode of the app, before the theme is applied.
            TermuxThemeUtils.setAppNightMode(this);
            AppCompatActivityUtils.setNightMode(this, NightMode.getAppNightMode().getName(), true);

            super.onCreate(savedInstanceState);

            if (savedInstanceState != null)
                mIsActivityRecreated = savedInstanceState.getBoolean(ARG_ACTIVITY_RECREATED, false);
            if (mIsActivityRecreated)
                return;

            final Intent intent = getIntent();
            final Context context = this;

            mDialogId = intent.getStringExtra(EXTRA_DIALOG_ID);
            if (mDialogId != null) {
                synchronized (OPEN) {
                    if (DISMISSED.remove(mDialogId)) {
                        resultReturned = true;
                        finish();
                        return;
                    }
                    OPEN.put(mDialogId, new WeakReference<>(this));
                }
            }

            String methodType = intent.hasExtra("input_method") ? intent.getStringExtra("input_method") : "";

            mInputMethod = InputMethodFactory.get(methodType, intent.getBooleanExtra(EXTRA_BOTTOM_SHEET, false));
            if (mInputMethod != null) {
                mInputMethod.create(this, result -> {
                    postResult(context, result);
                    finish();
                });
            } else {
                InputResult result = new InputResult();
                result.error = "Unknown Input Method: " + methodType;
                postResult(context, result);
                finish();
            }
        }

        @Override
        protected void onNewIntent(Intent intent) {
            Logger.logDebug(LOG_TAG, "onNewIntent");

            super.onNewIntent(intent);
            setIntent(intent);
        }

        @Override
        protected void onDestroy() {
            Logger.logDebug(LOG_TAG, "onDestroy");

            super.onDestroy();

            if (mDialogId != null) {
                synchronized (OPEN) {
                    WeakReference<DialogActivity> ref = OPEN.get(mDialogId);
                    if (ref != null && ref.get() == this) OPEN.remove(mDialogId);
                }
            }

            if (!mIsActivityRecreated) {
                postResult(this, null);

                if (mInputMethod != null) {
                    mInputMethod.dismiss();
                }
            }

            if (!isFinishing()) {
                finish();
            }
        }

        @Override
        public void onSaveInstanceState(@NonNull Bundle savedInstanceState) {
            Logger.logVerbose(LOG_TAG, "onSaveInstanceState");

            super.onSaveInstanceState(savedInstanceState);
            savedInstanceState.putBoolean(ARG_ACTIVITY_RECREATED, true);
        }

        private static void dismissDialog(Dialog dialog) {
            try {
                if (dialog != null)
                    dialog.dismiss();
            } catch (Exception e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to dismiss dialog", e);
            }
        }

        private static void dismissFragment(DialogFragment fragment) {
            try {
                if (fragment != null && fragment.isAdded())
                    fragment.dismissAllowingStateLoss();
            } catch (Exception e) {
                Logger.logStackTraceWithMessage(LOG_TAG, "Failed to dismiss dialog", e);
            }
        }

        /**
         * Extract value extras from intent into String array
         */
        static String[] getInputValues(Intent intent) {
            String[] items = new String[] { };

            if (intent != null && intent.hasExtra("input_values")) {
                String[] temp = intent.getStringExtra("input_values").split("(?<!\\\\),");
                items = new String[temp.length];

                // remove possible whitespace from strings in temp array
                for (int j = 0; j < temp.length; ++j) {
                    String s = temp[j];
                    items[j] = s.trim().replace("\\,", ",");
                }
            }
            return items;
        }

        /** Long lists scroll inside the dialog. */
        static View scroll(@NonNull Context context, @NonNull View content) {
            androidx.core.widget.NestedScrollView scroll = new androidx.core.widget.NestedScrollView(context);
            scroll.addView(content);
            return scroll;
        }

        @Nullable
        static String getTitle(Intent intent) {
            String title = intent.getStringExtra("input_title");
            return title == null || title.isEmpty() ? null : title;
        }

        /**
         * Writes the InputResult to the console
         */
        protected synchronized void postResult(final Context context, final InputResult resultParam) {
            if (resultReturned) {
                Logger.logDebug(LOG_TAG, "Ignoring call to postResult");
                return;
            } else {
                Logger.logDebug(LOG_TAG, "postResult");
                resultReturned = true;
            }

            ResultReturner.returnData(context, getIntent(), new ResultReturner.ResultJsonWriter() {

                @Override
                public void writeJson(JsonWriter out) throws Exception {
                    out.beginObject();

                    InputResult result = resultParam;
                    if (result == null) {
                        result = new InputResult();
                        result.code = Dialog.BUTTON_NEGATIVE;
                    }

                    out.name("code").value(result.code);
                    out.name("text").value(result.text);
                    if (result.index > -1) {
                        out.name("index").value(result.index);
                    }
                    if (result.multipleValues && result.code == Dialog.BUTTON_POSITIVE || result.values.size() > 0) {
                        out.name("values");
                        out.beginArray();
                        for (Value value : result.values) {
                            out.beginObject();
                            out.name("index").value(value.index);
                            out.name("text").value(value.text);
                            out.endObject();
                        }
                        out.endArray();
                    }
                    if (result.username != null && result.code == Dialog.BUTTON_POSITIVE) {
                        out.name("username").value(result.username);
                        out.name("password").value(result.password);
                    }
                    if (!result.error.equals("")) {
                        out.name("error").value(result.error);
                    }

                    out.endObject();
                    out.flush();
                }
            });
        }


        /**
         * Factory for returning proper input method type that we received in our incoming intent
         */
        static class InputMethodFactory {

            /** @param sheet Whether the widget is shown as a bottom sheet. */
            public static InputMethod get(final String type, final boolean sheet) {

                switch (type == null ? "" : type) {
                    case "confirm":
                        return new ConfirmInputMethod();
                    case "checkbox":
                        return new CheckBoxInputMethod();
                    case "counter":
                        return new CounterInputMethod();
                    case "date":
                        // The Material picker is a dialog of its own: in a sheet, the calendar view.
                        return sheet ? new SheetDateInputMethod() : new DateInputMethod();
                    case "login":
                        return new LoginInputMethod();
                    case "radio":
                        return new RadioInputMethod();
                    case "sheet":
                        return new BottomSheetInputMethod();
                    case "speech":
                        return new SpeechInputMethod();
                    case "spinner":
                        return new SpinnerInputMethod();
                    case "text":
                        return new TextInputMethod();
                    case "time":
                        return sheet ? new SheetTimeInputMethod() : new TimeInputMethod();
                    default:
                        return null;
                }
            }
        }


        /**
         * Interface for creating an input method type
         */
        interface InputMethod {
            /** Close the dialog, if it is shown. */
            void dismiss();

            void create(AppCompatActivity activity, InputResultListener resultListener);
        }


        /**
         * Callback interface for receiving an InputResult
         */
        interface InputResultListener {
            void onResult(InputResult result);
        }


        /**
         * Simple POJO to store the result of input methods
         */
        static class InputResult {
            public String text = "";
            public String error = "";
            public int code = 0;
            public int index = -1;
            public List<Value> values = new ArrayList<>();
            /** Whether the widget picks several values: an empty list is still written. */
            public boolean multipleValues = false;
            public String username = null;
            public String password = null;

            static InputResult canceled() {
                InputResult result = new InputResult();
                result.code = Dialog.BUTTON_NEGATIVE;
                return result;
            }
        }


        public static class Value {
            public int index = -1;
            public String text = "";
        }

        /*
         * --------------------------------------
         * InputMethod Implementations
         * --------------------------------------
         */


        /**
         * Base class of the widgets that are a title, an optional message, an optional view and the
         * buttons: a Material alert dialog, or with the {@code bottom_sheet} extra a Material bottom
         * sheet with the same content. Cancel, Back and a tap outside answer
         * {@link Dialog#BUTTON_NEGATIVE}.
         */
        abstract static class InputDialog implements InputMethod {
            // result that belongs to us
            final InputResult inputResult = new InputResult();

            InputResultListener resultListener;

            Dialog dialog;

            AppCompatActivity activity;

            /** The message over the view, if any. */
            @Nullable
            CharSequence getMessage() {
                return null;
            }

            /** The view of the widget, inflated with the themed context of the dialog, if any. */
            @Nullable
            View createView(@NonNull Context dialogContext) {
                return null;
            }

            /** The answer of the positive button. */
            String getResult() {
                return "";
            }

            String getNegativeButtonText() {
                return activity.getString(android.R.string.cancel);
            }

            @Nullable
            String getPositiveButtonText() {
                return activity.getString(android.R.string.ok);
            }

            /** Called once the dialog is shown, to focus a field for example. */
            void onShown() {}

            @Override
            public void dismiss() {
                dismissDialog(dialog);
            }

            @Override
            public void create(AppCompatActivity activity, final InputResultListener resultListener) {
                this.activity = activity;
                this.resultListener = resultListener;

                if (activity.getIntent().getBooleanExtra(EXTRA_BOTTOM_SHEET, false)) {
                    dialog = createSheet();
                } else {
                    dialog = createAlert();
                }
                // Back, a tap outside, or a dismissal from the client: no answer.
                dialog.setOnDismissListener(d -> postCanceledResult());
                dialog.setCanceledOnTouchOutside(true);
                dialog.setOnShowListener(d -> onShown());
                dialog.show();
            }

            private Dialog createAlert() {
                MaterialAlertDialogBuilder builder = DialogUtils.builder(activity);
                String title = getTitle(activity.getIntent());
                if (title != null) builder.setTitle(title);
                CharSequence message = getMessage();
                if (message != null) builder.setMessage(message);
                View view = createView(builder.getContext());
                if (view != null) builder.setView(view);
                builder.setNegativeButton(getNegativeButtonText(), (d, which) -> answer(Dialog.BUTTON_NEGATIVE));
                String positive = getPositiveButtonText();
                if (positive != null)
                    builder.setPositiveButton(positive, (d, which) -> answer(Dialog.BUTTON_POSITIVE));
                return builder.create();
            }

            private Dialog createSheet() {
                BottomSheetDialog sheet = new BottomSheetDialog(activity);
                Context context = sheet.getContext();
                View root = LayoutInflater.from(context).inflate(R.layout.dialog_api_bottom_sheet, null);

                TextView titleView = root.findViewById(R.id.api_sheet_title);
                String title = getTitle(activity.getIntent());
                if (title != null) {
                    titleView.setText(title);
                    titleView.setVisibility(View.VISIBLE);
                }
                TextView messageView = root.findViewById(R.id.api_sheet_message);
                CharSequence message = getMessage();
                if (message != null) {
                    messageView.setText(message);
                    messageView.setVisibility(View.VISIBLE);
                }
                View view = createView(context);
                if (view != null) ((FrameLayout) root.findViewById(R.id.api_sheet_content)).addView(view);

                Button negative = root.findViewById(R.id.api_sheet_negative);
                negative.setText(getNegativeButtonText());
                negative.setOnClickListener(v -> {
                    answer(Dialog.BUTTON_NEGATIVE);
                    dismissDialog(sheet);
                });
                Button positive = root.findViewById(R.id.api_sheet_positive);
                String positiveText = getPositiveButtonText();
                if (positiveText == null) {
                    positive.setVisibility(View.GONE);
                } else {
                    positive.setText(positiveText);
                    positive.setOnClickListener(v -> submit());
                }

                sheet.setContentView(root);
                sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
                sheet.getBehavior().setSkipCollapsed(true);
                return sheet;
            }

            void answer(int button) {
                resultListener.onResult(onDialogClick(button));
            }

            /** Answer with the positive button and close the dialog. */
            void submit() {
                answer(Dialog.BUTTON_POSITIVE);
                dismissDialog(dialog);
            }

            void postCanceledResult() {
                // A new object: the dismissal that follows an answer must not change the answer
                // while it is still being written in the background.
                InputResult result = InputResult.canceled();
                result.error = inputResult.error;
                resultListener.onResult(result);
            }

            /**
             * Returns an InputResult containing code of our button and the text if we hit OK
             */
            InputResult onDialogClick(int button) {
                inputResult.code = button;
                if (button == Dialog.BUTTON_POSITIVE) {
                    inputResult.text = getResult();
                }
                return inputResult;
            }

            /** Show the keyboard for the field once the dialog is up. */
            void focus(@NonNull View field) {
                if (dialog.getWindow() != null)
                    dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                field.requestFocus();
            }

            /** The Done key of the keyboard answers like the positive button. */
            void submitOnDone(@NonNull TextView field) {
                field.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId != EditorInfo.IME_ACTION_DONE) return false;
                    submit();
                    return true;
                });
            }

            /** A list of check boxes or radio buttons: padded like the dialog lists. */
            static void padChoice(@NonNull TextView choice) {
                float density = choice.getResources().getDisplayMetrics().density;
                choice.setMinHeight((int) (48 * density));
                choice.setPaddingRelative((int) (12 * density), 0, 0, 0);
                androidx.core.widget.TextViewCompat.setTextAppearance(choice, com.google.android.material.R.style.TextAppearance_MaterialComponents_Body1);
                choice.setTextColor(resolveColor(choice.getContext(), android.R.attr.textColorPrimary));
            }

            static int resolveColor(@NonNull Context context, int attr) {
                android.util.TypedValue value = new android.util.TypedValue();
                context.getTheme().resolveAttribute(attr, value, true);
                if (value.resourceId != 0)
                    return androidx.core.content.ContextCompat.getColor(context, value.resourceId);
                return value.data;
            }

            /** A vertical container for choices, padded like the dialog content. */
            static LinearLayout choiceList(@NonNull Context context) {
                LinearLayout layout = new LinearLayout(context);
                layout.setOrientation(LinearLayout.VERTICAL);
                float density = context.getResources().getDisplayMetrics().density;
                layout.setPaddingRelative((int) (16 * density), (int) (8 * density), (int) (24 * density), 0);
                return layout;
            }
        }


        /**
         * CheckBox InputMethod
         * Allow users to select multiple options from a range of values
         */
        static class CheckBoxInputMethod extends InputDialog {
            String[] values;
            boolean[] checked;

            @Override
            View createView(@NonNull Context dialogContext) {
                values = getInputValues(activity.getIntent());
                checked = new boolean[values.length];
                LinearLayout layout = choiceList(dialogContext);
                for (int j = 0; j < values.length; ++j) {
                    final int index = j;
                    MaterialCheckBox box = new MaterialCheckBox(dialogContext);
                    box.setText(values[j]);
                    padChoice(box);
                    box.setOnCheckedChangeListener((v, isChecked) -> checked[index] = isChecked);
                    layout.addView(box);
                }
                return scroll(dialogContext, layout);
            }

            @Override
            String getResult() {
                List<Value> picked = new ArrayList<>();
                StringBuilder sb = new StringBuilder("[");
                for (int j = 0; j < values.length; ++j) {
                    if (!checked[j]) continue;
                    Value value = new Value();
                    value.index = j;
                    value.text = values[j];
                    picked.add(value);
                    if (sb.length() > 1) sb.append(", ");
                    sb.append(values[j]);
                }
                inputResult.values = picked;
                inputResult.multipleValues = true;
                return sb.append("]").toString();
            }
        }


        /**
         * Confirm InputMethod
         * Allow users to confirm YES or NO.
         */
        static class ConfirmInputMethod extends InputDialog {

            @Override
            CharSequence getMessage() {
                String text = activity.getIntent().getStringExtra("input_hint");
                return text != null ? text : activity.getString(R.string.dialog_api_confirm);
            }

            @Override
            InputResult onDialogClick(int button) {
                inputResult.code = button;
                inputResult.text = button == Dialog.BUTTON_POSITIVE ? "yes" : "no";
                return inputResult;
            }

            @Override
            String getNegativeButtonText() {
                return "No";
            }

            @Override
            String getPositiveButtonText() {
                return "Yes";
            }
        }


        /**
         * Counter InputMethod
         * Allow users to increment or decrement a number in a given range
         */
        static class CounterInputMethod extends InputDialog {
            static final int DEFAULT_MIN = 0;
            static final int DEFAULT_MAX = 100;
            static final int RANGE_LENGTH = 3;

            int min;
            int max;
            int counter;

            TextView counterLabel;
            Button incrementButton;
            Button decrementButton;

            @Override
            View createView(@NonNull Context dialogContext) {
                View layout = LayoutInflater.from(dialogContext).inflate(R.layout.dialog_counter, null);
                counterLabel = layout.findViewById(R.id.counterTextView);
                incrementButton = layout.findViewById(R.id.incrementButton);
                decrementButton = layout.findViewById(R.id.decrementButton);
                incrementButton.setOnClickListener(view -> step(1));
                decrementButton.setOnClickListener(view -> step(-1));
                return layout;
            }

            @Override
            public void create(AppCompatActivity activity, InputResultListener resultListener) {
                final Intent intent = activity.getIntent();
                if (intent.hasExtra("input_range")) {
                    int[] values = intent.getIntArrayExtra("input_range");
                    if (values == null || values.length != RANGE_LENGTH) {
                        inputResult.error = "Invalid range! Must be 3 int values!";
                        inputResult.code = Dialog.BUTTON_NEGATIVE;
                        resultListener.onResult(inputResult);
                        return;
                    }
                    min = Math.min(values[0], values[1]);
                    max = Math.max(values[0], values[1]);
                    counter = Math.max(min, Math.min(max, values[2]));
                } else {
                    min = DEFAULT_MIN;
                    max = DEFAULT_MAX;
                    counter = (DEFAULT_MAX - DEFAULT_MIN) / 2;
                }
                super.create(activity, resultListener);
                updateLabel();
            }

            @Override
            String getResult() {
                return String.valueOf(counter);
            }

            void step(int delta) {
                int next = counter + delta;
                if (next < min || next > max) return;
                counter = next;
                updateLabel();
            }

            void updateLabel() {
                counterLabel.setText(String.valueOf(counter));
                incrementButton.setEnabled(counter < max);
                decrementButton.setEnabled(counter > min);
            }
        }


        /**
         * Text InputMethod
         * Allow users to enter plaintext or a password
         */
        static class TextInputMethod extends InputDialog {
            TextInputEditText input;

            @Override
            View createView(@NonNull Context dialogContext) {
                final Intent intent = activity.getIntent();
                View layout = LayoutInflater.from(dialogContext).inflate(R.layout.dialog_api_text, null);
                TextInputLayout field = layout.findViewById(R.id.api_input_layout);
                input = layout.findViewById(R.id.api_input);

                if (intent.hasExtra("input_hint")) {
                    field.setHint(intent.getStringExtra("input_hint"));
                }

                boolean multiLine = intent.getBooleanExtra("multiple_lines", false);
                boolean numeric = intent.getBooleanExtra("numeric", false);
                boolean password = intent.getBooleanExtra("password", false);

                int flags = InputType.TYPE_CLASS_TEXT;
                if (numeric) {
                    flags = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL;
                    if (password) flags |= InputType.TYPE_NUMBER_VARIATION_PASSWORD;
                } else if (password) {
                    flags |= InputType.TYPE_TEXT_VARIATION_PASSWORD;
                }
                if (multiLine) {
                    flags |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
                    input.setMinLines(4);
                    input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
                }
                input.setInputType(flags);
                if (password) {
                    field.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
                }
                return layout;
            }

            @Override
            void onShown() {
                if (!activity.getIntent().getBooleanExtra("multiple_lines", false)) submitOnDone(input);
                focus(input);
            }

            @Override
            String getResult() {
                return input.getText() == null ? "" : input.getText().toString();
            }
        }


        /**
         * Login InputMethod
         * Ask for a username and a password in one dialog.
         */
        static class LoginInputMethod extends InputDialog {
            TextInputEditText username;
            TextInputEditText password;

            @Override
            CharSequence getMessage() {
                String hint = activity.getIntent().getStringExtra("input_hint");
                return hint == null || hint.isEmpty() ? null : hint;
            }

            @Override
            View createView(@NonNull Context dialogContext) {
                final Intent intent = activity.getIntent();
                View layout = LayoutInflater.from(dialogContext).inflate(R.layout.dialog_api_login, null);
                username = layout.findViewById(R.id.api_username);
                password = layout.findViewById(R.id.api_password);
                String user = intent.getStringExtra("input_username");
                if (user != null) username.setText(user);
                return layout;
            }

            @Override
            String getPositiveButtonText() {
                return activity.getString(R.string.dialog_api_sign_in);
            }

            @Override
            void onShown() {
                submitOnDone(password);
                boolean prefilled = username.getText() != null && username.getText().length() > 0;
                focus(prefilled ? password : username);
            }

            @Override
            String getResult() {
                inputResult.username = username.getText() == null ? "" : username.getText().toString();
                inputResult.password = password.getText() == null ? "" : password.getText().toString();
                return inputResult.username;
            }
        }


        /**
         * Radio InputMethod
         * Allow users to confirm from radio button options
         */
        static class RadioInputMethod extends InputDialog {
            String[] values;
            int selected = -1;

            @Override
            View createView(@NonNull Context dialogContext) {
                values = getInputValues(activity.getIntent());
                RadioGroup group = new RadioGroup(dialogContext);
                float density = dialogContext.getResources().getDisplayMetrics().density;
                group.setPaddingRelative((int) (16 * density), (int) (8 * density), (int) (24 * density), 0);
                for (int j = 0; j < values.length; ++j) {
                    MaterialRadioButton button = new MaterialRadioButton(dialogContext);
                    button.setId(View.generateViewId());
                    button.setTag(j);
                    button.setText(values[j]);
                    padChoice(button);
                    group.addView(button);
                }
                group.setOnCheckedChangeListener((g, id) -> {
                    View checked = g.findViewById(id);
                    selected = checked == null ? -1 : (int) checked.getTag();
                });
                return scroll(dialogContext, group);
            }

            @Override
            String getResult() {
                inputResult.index = selected;
                return selected >= 0 ? values[selected] : "";
            }
        }


        /**
         * Spinner InputMethod
         * Allow users to make a selection based on a list of specified values
         */
        static class SpinnerInputMethod extends InputDialog {
            String[] values;
            int selected = 0;

            @Override
            View createView(@NonNull Context dialogContext) {
                values = getInputValues(activity.getIntent());
                View layout = LayoutInflater.from(dialogContext).inflate(R.layout.dialog_api_spinner, null);
                MaterialAutoCompleteTextView dropdown = layout.findViewById(R.id.api_dropdown);
                dropdown.setAdapter(new ArrayAdapter<>(dialogContext,
                    com.google.android.material.R.layout.mtrl_auto_complete_simple_item, values));
                if (values.length > 0) dropdown.setText(values[0], false);
                dropdown.setOnItemClickListener((parent, view, position, id) -> selected = position);
                return layout;
            }

            @Override
            String getResult() {
                if (values.length == 0) return "";
                inputResult.index = selected;
                return values[selected];
            }
        }


        /**
         * Speech InputMethod
         * Allow users to use the built in microphone to get text from speech
         */
        static class SpeechInputMethod extends InputDialog {
            SpeechRecognizer recognizer;

            @Override
            View createView(@NonNull Context dialogContext) {
                View layout = LayoutInflater.from(dialogContext).inflate(R.layout.dialog_api_progress, null);
                TextView message = layout.findViewById(R.id.api_progress_message);
                String text = activity.getIntent().getStringExtra("input_hint");
                message.setText(text != null ? text : activity.getString(R.string.dialog_api_listening));
                return layout;
            }

            @Nullable
            @Override
            String getPositiveButtonText() {
                return null;
            }

            @Override
            public void create(final AppCompatActivity activity, final InputResultListener resultListener) {
                // Since we're using the microphone, we need to make sure we have proper permission
                if (!TermuxApiPermissionActivity.checkAndRequestPermissions(activity, activity.getIntent(), Manifest.permission.RECORD_AUDIO)) {
                    activity.finish();
                    return;
                }

                if (!hasSpeechRecognizer(activity)) {
                    Toast.makeText(activity, R.string.dialog_api_no_speech_recognizer, Toast.LENGTH_SHORT).show();
                    activity.finish();
                    return;
                }

                recognizer = createSpeechRecognizer(activity, resultListener);
                super.create(activity, result -> {
                    recognizer.stopListening();
                    resultListener.onResult(result);
                });
                dialog.setCanceledOnTouchOutside(false);
                recognizer.startListening(createSpeechIntent());
            }

            @Override
            public void dismiss() {
                if (recognizer != null) recognizer.destroy();
                super.dismiss();
            }

            private boolean hasSpeechRecognizer(Context context) {
                List<ResolveInfo> installList = context.getPackageManager().queryIntentActivities(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0);
                return !installList.isEmpty();
            }

            private Intent createSpeechIntent() {
                Intent speechIntent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                speechIntent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
                speechIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                return speechIntent;
            }

            private SpeechRecognizer createSpeechRecognizer(AppCompatActivity activity, final InputResultListener listener) {
                SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
                recognizer.setRecognitionListener(new RecognitionListener() {

                    @Override
                    public void onResults(Bundle results) {
                        List<String> voiceResults = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);

                        if (voiceResults != null && voiceResults.size() > 0) {
                            inputResult.text = voiceResults.get(0);
                        }
                        inputResult.code = Dialog.BUTTON_POSITIVE;
                        listener.onResult(inputResult);
                    }

                    /**
                     * Get string description for error code
                     */
                    @Override
                    public void onError(int error) {
                        String errorDescription;

                        switch (error) {
                            case SpeechRecognizer.ERROR_AUDIO:
                                errorDescription = "ERROR_AUDIO";
                                break;
                            case SpeechRecognizer.ERROR_CLIENT:
                                errorDescription = "ERROR_CLIENT";
                                break;
                            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                                errorDescription = "ERROR_INSUFFICIENT_PERMISSIONS";
                                break;
                            case SpeechRecognizer.ERROR_NETWORK:
                                errorDescription = "ERROR_NETWORK";
                                break;
                            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                                errorDescription = "ERROR_NETWORK_TIMEOUT";
                                break;
                            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                                errorDescription = "ERROR_SPEECH_TIMEOUT";
                                break;
                            default:
                                errorDescription = "ERROR_UNKNOWN";
                                break;
                        }
                        inputResult.error = errorDescription;
                        listener.onResult(inputResult);
                    }


                    // unused
                    @Override
                    public void onEndOfSpeech() { }

                    @Override
                    public void onReadyForSpeech(Bundle bundle) { }

                    @Override
                    public void onBeginningOfSpeech() { }

                    @Override
                    public void onRmsChanged(float v) { }

                    @Override
                    public void onBufferReceived(byte[] bytes) { }

                    @Override
                    public void onPartialResults(Bundle bundle) { }

                    @Override
                    public void onEvent(int i, Bundle bundle) { }
                });
                return recognizer;
            }
        }


        /**
         * Date InputMethod
         * Allow users to pick a specific date with the Material date picker.
         */
        /**
         * The day as the answer: in the {@code date_format} of the call, or as
         * {@link java.util.Date#toString()}. A bad format sets the error of the result.
         */
        static String formatDate(@NonNull Intent intent, int year, int month, int day, @NonNull InputResult result) {
            Calendar calendar = Calendar.getInstance();
            calendar.clear();
            calendar.set(year, month, day, 0, 0, 0);
            String dateFormat = intent.getStringExtra("date_format");
            if (dateFormat == null) return calendar.getTime().toString();
            try {
                SimpleDateFormat format = new SimpleDateFormat(dateFormat, Locale.getDefault());
                format.setTimeZone(calendar.getTimeZone());
                return format.format(calendar.getTime());
            } catch (Exception e) {
                result.code = Dialog.BUTTON_NEGATIVE;
                result.error = e.toString();
                return "";
            }
        }


        /** Date InputMethod in a bottom sheet: the calendar view, which a sheet can hold. */
        static class SheetDateInputMethod extends InputDialog {
            android.widget.DatePicker picker;

            @Override
            View createView(@NonNull Context dialogContext) {
                picker = new android.widget.DatePicker(dialogContext);
                return picker;
            }

            @Override
            String getResult() {
                return formatDate(activity.getIntent(), picker.getYear(), picker.getMonth(), picker.getDayOfMonth(), inputResult);
            }
        }


        /** Time InputMethod in a bottom sheet: the clock view, which a sheet can hold. */
        static class SheetTimeInputMethod extends InputDialog {
            android.widget.TimePicker picker;

            @Override
            View createView(@NonNull Context dialogContext) {
                picker = new android.widget.TimePicker(dialogContext);
                picker.setIs24HourView(android.text.format.DateFormat.is24HourFormat(dialogContext));
                return picker;
            }

            @Override
            String getResult() {
                int hour = android.os.Build.VERSION.SDK_INT >= 23 ? picker.getHour() : picker.getCurrentHour();
                int minute = android.os.Build.VERSION.SDK_INT >= 23 ? picker.getMinute() : picker.getCurrentMinute();
                return String.format(Locale.getDefault(), "%02d:%02d", hour, minute);
            }
        }


        static class DateInputMethod implements InputMethod {
            MaterialDatePicker<Long> picker;

            @Override
            public void create(AppCompatActivity activity, InputResultListener resultListener) {
                final Intent intent = activity.getIntent();
                MaterialDatePicker.Builder<Long> builder = MaterialDatePicker.Builder.datePicker()
                    .setSelection(MaterialDatePicker.todayInUtcMilliseconds());
                String title = getTitle(intent);
                if (title != null) builder.setTitleText(title);
                picker = builder.build();

                picker.addOnPositiveButtonClickListener(selection -> {
                    InputResult result = new InputResult();
                    result.code = Dialog.BUTTON_POSITIVE;

                    // The selection is midnight UTC of the day: the same day at local midnight.
                    Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                    utc.setTimeInMillis(selection);
                    result.text = formatDate(intent, utc.get(Calendar.YEAR), utc.get(Calendar.MONTH),
                        utc.get(Calendar.DAY_OF_MONTH), result);
                    resultListener.onResult(result);
                });
                picker.addOnNegativeButtonClickListener(v -> resultListener.onResult(InputResult.canceled()));
                picker.addOnDismissListener(d -> resultListener.onResult(InputResult.canceled()));
                picker.show(activity.getSupportFragmentManager(), "DATE_PICKER");
            }

            @Override
            public void dismiss() {
                dismissFragment(picker);
            }
        }


        /**
         * Time InputMethod
         * Allow users to pick a specific time with the Material time picker.
         */
        static class TimeInputMethod implements InputMethod {
            MaterialTimePicker picker;

            @Override
            public void create(AppCompatActivity activity, InputResultListener resultListener) {
                Calendar now = Calendar.getInstance();
                MaterialTimePicker.Builder builder = new MaterialTimePicker.Builder()
                    .setTimeFormat(android.text.format.DateFormat.is24HourFormat(activity) ? TimeFormat.CLOCK_24H : TimeFormat.CLOCK_12H)
                    .setHour(now.get(Calendar.HOUR_OF_DAY))
                    .setMinute(now.get(Calendar.MINUTE));
                String title = getTitle(activity.getIntent());
                if (title != null) builder.setTitleText(title);
                picker = builder.build();

                picker.addOnPositiveButtonClickListener(v -> {
                    InputResult result = new InputResult();
                    result.code = Dialog.BUTTON_POSITIVE;
                    result.text = String.format(Locale.getDefault(), "%02d:%02d", picker.getHour(), picker.getMinute());
                    resultListener.onResult(result);
                });
                picker.addOnNegativeButtonClickListener(v -> resultListener.onResult(InputResult.canceled()));
                picker.addOnDismissListener(d -> resultListener.onResult(InputResult.canceled()));
                picker.show(activity.getSupportFragmentManager(), "TIME_PICKER");
            }

            @Override
            public void dismiss() {
                dismissFragment(picker);
            }
        }


        /**
         * BottomSheet InputMethod
         * Allow users to select from a variety of options in a bottom sheet dialog
         */
        public static class BottomSheetInputMethod extends BottomSheetDialogFragment implements InputMethod {
            private InputResultListener resultListener;


            @Override
            public void create(AppCompatActivity activity, InputResultListener resultListener) {
                this.resultListener = resultListener;
                show(activity.getSupportFragmentManager(), "BOTTOM_SHEET");
            }

            @Override
            public void dismiss() {
                dismissFragment(this);
            }

            @Override
            public void onCancel(@NonNull DialogInterface dialog) {
                super.onCancel(dialog);
                postCanceledResult();
            }

            @Override
            public void onDismiss(@NonNull DialogInterface dialog) {
                super.onDismiss(dialog);
                // A choice answered already; otherwise this is a cancellation.
                postCanceledResult();
            }

            @SuppressLint("RestrictedApi")
            @Override
            public void setupDialog(@NonNull final Dialog dialog, int style) {
                View root = LayoutInflater.from(dialog.getContext()).inflate(R.layout.dialog_api_sheet, null);
                LinearLayout items = root.findViewById(R.id.api_sheet_items);
                TextView titleView = root.findViewById(R.id.api_sheet_title);

                String title = getTitle(requireActivity().getIntent());
                if (title != null) {
                    titleView.setText(title);
                    titleView.setVisibility(View.VISIBLE);
                }

                final String[] values = getInputValues(requireActivity().getIntent());
                LayoutInflater inflater = LayoutInflater.from(dialog.getContext());
                for (int i = 0; i < values.length; ++i) {
                    final int j = i;
                    TextView item = (TextView) inflater.inflate(R.layout.dialog_api_sheet_item, items, false);
                    item.setText(values[j]);
                    item.setOnClickListener(view -> {
                        InputResult result = new InputResult();
                        result.code = Dialog.BUTTON_POSITIVE;
                        result.text = values[j];
                        result.index = j;
                        resultListener.onResult(result);
                        dismissDialog(dialog);
                    });
                    items.addView(item);
                }
                dialog.setContentView(root);
                KeyboardUtils.setSoftKeyboardAlwaysHiddenFlags(getActivity());
            }

            protected void postCanceledResult() {
                if (resultListener != null) resultListener.onResult(InputResult.canceled());
            }
        }
    }

}
