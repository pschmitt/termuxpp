package dev.pschmitt.termux.api.apis;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;
import com.termux.R;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

/**
 * The {@code tpp dialog} widgets take their look from the {@code tpp ui} pickers ({@link DialogUi}),
 * and a new dialog replaces the open ones.
 */
@RunWith(RobolectricTestRunner.class)
public class DialogUiTest {

    @NonNull
    private static Activity themed() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        activity.setTheme(R.style.Theme_TermuxPP_ApiDialog);
        return activity;
    }

    @Test
    public void iconNamesResolveToTheAppIcons() {
        Activity activity = themed();
        Assert.assertNotEquals(0, DialogUi.uiIconId(activity, "lock"));
        Assert.assertNotEquals(0, DialogUi.uiIconId(activity, "program-rust"));
        Assert.assertEquals(0, DialogUi.uiIconId(activity, "no-such-icon"));
        Assert.assertEquals(0, DialogUi.uiIconId(activity, "../lock"));
    }

    @Test
    public void iconExtrasPickTheKind() {
        Activity activity = themed();
        DialogUi.Icon named = DialogUi.icon(activity, new Intent().putExtra("input_icon", "lock"));
        Assert.assertNotNull(named);
        Assert.assertTrue(named.tint);
        DialogUi.Icon glyph = DialogUi.icon(activity, new Intent().putExtra("input_icon_glyph", "★"));
        Assert.assertNotNull(glyph);
        Assert.assertTrue(glyph.drawable instanceof DialogUi.Glyph);
        Assert.assertNull(DialogUi.icon(activity, new Intent()));
        Assert.assertThrows(IllegalArgumentException.class,
            () -> DialogUi.icon(activity, new Intent().putExtra("input_icon", "lok")));
        Assert.assertThrows(IllegalArgumentException.class,
            () -> DialogUi.icon(activity, new Intent().putExtra("input_icon_path", "/nonexistent.png")));
    }

    @Test
    public void headerPutsTheIconInARoundContainerBeforeTheTitle() {
        Activity activity = themed();
        DialogUi.Icon icon = DialogUi.icon(activity, new Intent().putExtra("input_icon", "lock"));
        ViewGroup header = (ViewGroup) DialogUi.header(activity, "Sign in", "Build host", icon);
        Assert.assertEquals(2, header.getChildCount());
        View container = header.getChildAt(0);
        Assert.assertTrue(container.getBackground() instanceof GradientDrawable);
        Assert.assertEquals(DialogUi.dp(activity, 40), container.getLayoutParams().width);
        // The title, and the subtitle under it in the secondary colour.
        ViewGroup texts = (ViewGroup) header.getChildAt(1);
        Assert.assertEquals(2, texts.getChildCount());
        TextView title = (TextView) texts.getChildAt(0);
        TextView subtitle = (TextView) texts.getChildAt(1);
        Assert.assertEquals("Sign in", title.getText().toString());
        Assert.assertEquals("Build host", subtitle.getText().toString());
        Assert.assertTrue(subtitle.getTextSize() < title.getTextSize());
        Assert.assertEquals(MaterialColors.getColor(activity, android.R.attr.textColorSecondary, 0),
            subtitle.getCurrentTextColor());
        // An icon alone, a title alone.
        Assert.assertEquals(1, ((ViewGroup) DialogUi.header(activity, null, icon)).getChildCount());
        Assert.assertEquals(1, ((ViewGroup) DialogUi.header(activity, "Title", null)).getChildCount());
    }

    @Test
    public void textFieldsAreThePaletteSearchPill() {
        Activity activity = themed();
        DialogUi.Pill pill = new DialogUi.Pill(activity, "person", "Username");
        GradientDrawable fill = (GradientDrawable) pill.view.getBackground();
        Assert.assertEquals(DialogUi.dp(activity, 30), fill.getCornerRadius(), 0.5f);
        int search = MaterialColors.getColor(activity, dev.pschmitt.termux.shared.R.attr.termuxUiSearch, 0);
        Assert.assertEquals(search, fill.getColor().getDefaultColor());
        Assert.assertEquals("Username", pill.input.getHint().toString());
        Assert.assertEquals(View.GONE, pill.action.getVisibility());
    }

    @Test
    public void aChosenRowCarriesThePaletteSelection() {
        Activity activity = themed();
        View row = DialogUi.row(activity, "one", null);
        DialogUi.highlight(row, true);
        GradientDrawable fill = (GradientDrawable) row.getBackground();
        int primary = MaterialColors.getColor(activity, dev.pschmitt.termux.shared.R.attr.termuxUiPrimary, 0);
        Assert.assertEquals(ColorUtils.setAlphaComponent(primary, 40), fill.getColor().getDefaultColor());
        Assert.assertEquals(DialogUi.dp(activity, 16), fill.getCornerRadius(), 0.5f);
        DialogUi.highlight(row, false);
        Assert.assertNull(row.getBackground());
    }

    @NonNull
    private static ActivityController<DialogAPI.DialogActivity> open(@NonNull String id, boolean keep) {
        return open("radio", id, keep);
    }

    @NonNull
    private static ActivityController<DialogAPI.DialogActivity> open(@NonNull String method, @NonNull String id,
                                                                     boolean keep) {
        Intent intent = new Intent()
            .putExtra("input_method", method)
            .putExtra("input_subtitle", "Subtitle " + id)
            .putExtra("input_values", "a,b")
            .putExtra("input_title", "Pick " + id)
            .putExtra("input_icon", "lock")
            .putExtra(DialogAPI.EXTRA_DIALOG_ID, id)
            .putExtra(DialogAPI.EXTRA_KEEP_OTHERS, keep);
        ActivityController<DialogAPI.DialogActivity> controller =
            Robolectric.buildActivity(DialogAPI.DialogActivity.class, intent);
        controller.get().setTheme(R.style.Theme_TermuxPP_ApiDialog);
        controller.create().start().resume();
        ShadowLooper.idleMainLooper();
        return controller;
    }

    @Test
    public void aDialogShowsItsHeaderAndReplacesTheOpenOne() {
        ActivityController<DialogAPI.DialogActivity> first = open("first", false);
        Dialog shown = ShadowDialog.getLatestDialog();
        Assert.assertTrue(shown instanceof AlertDialog);
        Assert.assertTrue(shown.isShowing());
        TextView title = findText((ViewGroup) shown.getWindow().getDecorView(), "Pick first");
        Assert.assertNotNull("the custom header shows the title", title);

        open("second", false);
        Assert.assertTrue("the second dialog closed the first", first.get().isFinishing());
    }

    @Test
    public void dateAndTimeShowTheSharedHeader() {
        for (String method : new String[]{"date", "time"}) {
            open(method, method, false);
            Dialog shown = ShadowDialog.getLatestDialog();
            Assert.assertTrue(method, shown instanceof AlertDialog);
            ViewGroup root = (ViewGroup) shown.getWindow().getDecorView();
            Assert.assertNotNull(method + " title", findText(root, "Pick " + method));
            Assert.assertNotNull(method + " subtitle", findText(root, "Subtitle " + method));
            Class<?> widget = method.equals("date") ? android.widget.CalendarView.class : android.widget.TimePicker.class;
            Assert.assertNotNull(method + " widget", find(root, widget));
        }
    }

    private static View find(@NonNull ViewGroup root, @NonNull Class<?> type) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (type.isInstance(child)) return child;
            if (child instanceof ViewGroup) {
                View found = find((ViewGroup) child, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    public void keepLeavesTheOpenDialogAlone() {
        ActivityController<DialogAPI.DialogActivity> first = open("kept", false);
        open("next", true);
        Assert.assertFalse(first.get().isFinishing());
    }

    private static TextView findText(@NonNull ViewGroup root, @NonNull String text) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof TextView && text.contentEquals(((TextView) child).getText())) return (TextView) child;
            if (child instanceof ViewGroup) {
                TextView found = findText((ViewGroup) child, text);
                if (found != null) return found;
            }
        }
        return null;
    }
}
