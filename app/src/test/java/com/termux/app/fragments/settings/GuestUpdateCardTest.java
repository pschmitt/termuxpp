package com.termux.app.fragments.settings;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceViewHolder;

import com.google.android.material.button.MaterialButton;
import com.termux.R;
import com.termux.app.activities.SettingsActivity;
import com.termux.app.update.GuestUpdate;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.List;

import dev.pschmitt.termux.shared.termux.TermuxConstants.TERMUX_APP.TERMUX_SERVICE;

/** The Nix guest's card on the Updates screen: its buttons, the confirmation and a picture of each state. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
public class GuestUpdateCardTest {

    private SettingsActivity activity;
    private UpdatesPreferencesFragment fragment;

    @Before
    public void setUp() {
        activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        fragment = new UpdatesPreferencesFragment();
        activity.getSupportFragmentManager().beginTransaction().replace(R.id.settings, fragment).commitNow();
        // The first read finds no guest; let it finish before a state is rendered.
        Shadows.shadowOf(Looper.getMainLooper()).idle();
    }

    private static GuestUpdate.State state(boolean published, boolean build, GuestUpdate.Phase phase, String detail) {
        return new GuestUpdate.State(true, "abcdefg", published, build, phase, detail,
            System.currentTimeMillis() - 3 * 3600_000);
    }

    private View card(GuestUpdate.State state) {
        fragment.renderGuest(state);
        UpdateAppPreference card = fragment.findPreference("update_guest");
        Assert.assertTrue(card.isVisible());
        View view = LayoutInflater.from(fragment.requireContext()).inflate(R.layout.ui_preference_update_status, null);
        card.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(view));
        return view;
    }

    private static void assertButtons(View card, boolean update, boolean log) {
        Assert.assertEquals(update ? View.VISIBLE : View.GONE, card.findViewById(R.id.update_action).getVisibility());
        Assert.assertEquals(log ? View.VISIBLE : View.GONE,
            card.findViewById(R.id.update_secondary_action).getVisibility());
    }

    private void screenshot(String name) throws Exception {
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        View decor = activity.getWindow().getDecorView();
        int width = activity.getResources().getDisplayMetrics().widthPixels;
        int height = activity.getResources().getDisplayMetrics().heightPixels;
        decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        decor.draw(new Canvas(bitmap));
        File out = new File(System.getProperty("java.io.tmpdir"), "guest-update-" + name + ".png");
        try (FileOutputStream stream = new FileOutputStream(out)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
        }
    }

    @Test
    public void buttonsFollowTheState() throws Exception {
        assertButtons(card(state(true, true, GuestUpdate.Phase.DONE, "")), true, false);
        screenshot("done");
        View running = card(state(true, true, GuestUpdate.Phase.RUNNING, "copying the system to the phone"));
        assertButtons(running, false, true);
        Assert.assertEquals(View.VISIBLE, running.findViewById(R.id.update_progress).getVisibility());
        screenshot("running");
        assertButtons(card(state(true, true, GuestUpdate.Phase.FAILED, "no build worker available")), true, true);
        screenshot("failed");
        assertButtons(card(state(false, false, GuestUpdate.Phase.IDLE, "")), false, false);
    }

    @Test
    public void updatingAsksFirstAndThenRunsNixpp() {
        View card = card(state(true, true, GuestUpdate.Phase.DONE, ""));
        ((MaterialButton) card.findViewById(R.id.update_action)).performClick();
        Assert.assertNull(guestCommand());
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        Assert.assertEquals(activity.getString(R.string.termux_update_guest_build),
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        List<String> command = guestCommand();
        Assert.assertNotNull(command);
        Assert.assertEquals(Arrays.asList("--", "nixpp", "upgrade"),
            command.subList(command.size() - 3, command.size()));
    }

    private List<String> guestCommand() {
        Intent service;
        while ((service = Shadows.shadowOf(activity.getApplication()).getNextStartedService()) != null) {
            String[] arguments = service.getStringArrayExtra(TERMUX_SERVICE.EXTRA_ARGUMENTS);
            if (arguments != null) return Arrays.asList(arguments);
        }
        return null;
    }
}
