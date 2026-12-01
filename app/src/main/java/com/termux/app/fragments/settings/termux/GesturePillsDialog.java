package com.termux.app.fragments.settings.termux;

import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.termux.R;
import com.termux.app.terminal.GesturePill;

import dev.pschmitt.termux.shared.interact.DialogUtils;
import dev.pschmitt.termux.shared.termux.settings.properties.GesturePillStyles;
import dev.pschmitt.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import java.util.List;
import java.util.Map;

/** Edits the names and icons of the gesture feedback pills: pick a pill, then change it. */
final class GesturePillsDialog {

    private GesturePillsDialog() {}

    static void show(@NonNull PropertiesPreferencesFragment fragment, @NonNull String value) {
        Context context = fragment.requireContext();
        Map<String, GesturePillStyles.Style> styles = GesturePillStyles.parse(value);
        List<String> ids = GesturePillStyles.ids();
        CharSequence[] rows = new CharSequence[ids.size()];
        for (int i = 0; i < rows.length; i++) {
            GesturePillStyles.Style style = styles.get(ids.get(i));
            String name = GesturePill.defaultLabel(ids.get(i));
            rows[i] = style == null ? name : name + "  →  "
                + (style.icon == null ? "" : "[" + style.icon + "] ")
                + (style.label == null ? "" : style.label);
        }
        DialogUtils.builder(context).setTitle(R.string.gesture_pills_title)
            .setItems(rows, (dialog, which) -> edit(fragment, styles, ids.get(which)))
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private static void edit(PropertiesPreferencesFragment fragment, Map<String, GesturePillStyles.Style> styles,
                             String id) {
        Context context = fragment.requireContext();
        GesturePillStyles.Style style = styles.get(id);
        LinearLayout fields = new LinearLayout(context);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * context.getResources().getDisplayMetrics().density);
        fields.setPadding(padding, 0, padding, 0);
        EditText label = field(context, R.string.gesture_pills_label, style == null ? null : style.label);
        EditText icon = field(context, R.string.gesture_pills_icon, style == null ? null : style.icon);
        fields.addView(label);
        fields.addView(icon);
        DialogUtils.builder(context).setTitle(GesturePill.defaultLabel(id))
            .setMessage(R.string.gesture_pills_help)
            .setView(fields)
            .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                // An empty field keeps the default.
                String name = label.getText().toString().trim();
                String icons = icon.getText().toString().trim();
                styles.put(id, new GesturePillStyles.Style(name.isEmpty() ? null : name,
                    icons.isEmpty() ? null : icons));
                save(fragment, styles);
            })
            .setNeutralButton(R.string.gesture_pills_reset, (dialog, which) -> {
                styles.remove(id);
                save(fragment, styles);
            })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private static EditText field(Context context, int hint, String value) {
        EditText field = new EditText(context);
        field.setHint(hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setText(value == null ? "" : value);
        return field;
    }

    private static void save(PropertiesPreferencesFragment fragment, Map<String, GesturePillStyles.Style> styles) {
        String value = GesturePillStyles.toValue(styles);
        if (fragment.saveSetting(TermuxPropertyConstants.KEY_GESTURE_PILLS, value == null ? "" : value))
            show(fragment, value == null ? "" : value);
    }
}
