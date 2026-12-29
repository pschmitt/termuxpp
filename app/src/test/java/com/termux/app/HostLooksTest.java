package com.termux.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.view.ContextThemeWrapper;
import androidx.core.content.ContextCompat;

import com.termux.R;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

/** The icons before the names of computers; {@code TPP_SCREENSHOTS} is where the pictures go. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-night-xhdpi")
public class HostLooksTest {
    private static final String LOOKS = "{'desk':{'color':'#ff00af','icon':'laptop'},'home':{'color':'#5c5cff','icon':'home'},"
        + "'build':{'color':'#cd00cd','icon':'cloud'},'purple':{'color':'#af00ff','icon':'laptop'},'grey':{'color':'#5f5f5f','icon':'nas'},"
        + "'green':{'color':'#00cd00','icon':'router'},'yellow':{'color':'#cdcd00','icon':'desktop'},'pi':{'icon':'board'},"
        + "'tab':{'color':'#0b87ca','icon':'tablet'},'odd':{'color':'nonsense','icon':'spaceship'}}";

    private static Context themed() {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_TermuxApp_DayNight_NoActionBar);
    }

    private static void tell() throws Exception {
        HostLooks.tell(new JSONObject(LOOKS.replace('\'', '"')));
    }

    @After
    public void tearDown() {
        HostLooks.setFont(null);
        HostLooks.tell(new JSONObject());
    }

    /** The colour of the icon: the strongest one it draws. */
    private static int inkOf(Drawable icon) {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, 48, 48);
        icon.draw(new Canvas(b));
        for (int y = 0; y < 48; y++) for (int x = 0; x < 48; x++) if (Color.alpha(b.getPixel(x, y)) == 255) return b.getPixel(x, y);
        return 0;
    }

    @Test
    public void everyHostHasItsIconInItsColour() throws Exception {
        tell();
        Context c = themed();
        assertEquals(HostLooks.visible(0xFFFF00AF, true), inkOf(HostLooks.icon(c, "desk", Color.WHITE)));
        assertEquals("by its long name, too", HostLooks.visible(0xFFFF00AF, true), inkOf(HostLooks.icon(c, "Desk.example.org", Color.WHITE)));
        assertEquals("no colour", Color.WHITE, inkOf(HostLooks.icon(c, "pi", Color.WHITE)));
        assertEquals("one that cannot be read", Color.WHITE, inkOf(HostLooks.icon(c, "odd", Color.WHITE)));
        assertEquals("nothing known", Color.WHITE, inkOf(HostLooks.icon(c, "other", Color.WHITE)));
        assertEquals(R.drawable.ui_ic_host_laptop, HostLooks.drawable("laptop"));
        assertEquals(R.drawable.ui_ic_host_nas, HostLooks.drawable("mini"));
        assertEquals(R.drawable.ui_ic_computer, HostLooks.drawable("spaceship"));
    }

    @Test
    public void aColourIsSeenOnDarkAndLight() {
        assertEquals("light enough", 0xFFFFAA00, HostLooks.visible(0xFFFFAA00, true));
        assertEquals("dark enough", 0xFF5F5F5F, HostLooks.visible(0xFF5F5F5F, false));
        // The greys of these two lightnesses
        assertEquals(0xFF9E9E9E, HostLooks.visible(0xFF000000, true));
        assertEquals(0xFF7A7A7A, HostLooks.visible(0xFFFFFFFF, false));
        int purple = HostLooks.visible(0xFFAF00FF, true);
        assertTrue(Integer.toHexString(purple), Color.blue(purple) > Color.red(purple) && Color.red(purple) > Color.green(purple) + 60);
    }

    @Test
    public void staysForTheNextStart() throws Exception {
        tell();
        int known = inkOf(HostLooks.icon(themed(), "desk", Color.WHITE));
        assertFalse("the same again", HostLooks.tell(new JSONObject(LOOKS.replace('\'', '"'))));
        HostLooks.init(RuntimeEnvironment.getApplication());
        assertEquals(known, inkOf(HostLooks.icon(themed(), "desk", Color.WHITE)));
        HostLooks.tell(new JSONObject());
        HostLooks.init(RuntimeEnvironment.getApplication());
        assertEquals(Color.WHITE, inkOf(HostLooks.icon(themed(), "desk", Color.WHITE)));
    }

    @Test
    public void aRowThatIsBoundAgainKeepsItsIcon() throws Exception {
        TextView view = new TextView(themed());
        HostLooks.before(view, "desk", Color.WHITE, 14);
        Drawable plain = view.getCompoundDrawablesRelative()[0];
        assertNotNull(plain);
        HostLooks.before(view, "desk", Color.WHITE, 14);
        assertSame(plain, view.getCompoundDrawablesRelative()[0]);
        tell();
        HostLooks.before(view, "desk", Color.WHITE, 14);
        assertNotSame(plain, view.getCompoundDrawablesRelative()[0]);
        HostLooks.before(view, null, Color.WHITE, 14);
        assertNull(view.getCompoundDrawablesRelative()[0]);
    }

    @Test
    public void aCharacterIsDrawnWhenTheFontHasIt() throws Exception {
        HostLooks.tell(new JSONObject().put("desk", new JSONObject().put("color", "#ffaa00").put("icon", "\u00C5")));
        Context c = themed();
        int version = HostLooks.version();
        Bitmap server = drawn(HostLooks.icon(c, "desk", Color.WHITE));
        HostLooks.setFont(Typeface.MONOSPACE);
        assertTrue(HostLooks.version() > version);
        Bitmap character = drawn(HostLooks.icon(c, "desk", Color.WHITE));
        assertFalse(server.sameAs(character));
        // A private one that this font does not have
        HostLooks.tell(new JSONObject().put("desk", new JSONObject().put("color", "#ffaa00").put("icon", "\uF0A0")));
        assertTrue(server.sameAs(drawn(HostLooks.icon(c, "desk", Color.WHITE))));
    }

    private static Bitmap drawn(Drawable icon) {
        Bitmap b = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, 48, 48);
        icon.draw(new Canvas(b));
        return b;
    }

    private void picture(String mode) throws Exception {
        RuntimeEnvironment.setQualifiers("w390dp-h844dp-" + (mode.equals("dark") ? "night" : "notnight") + "-xhdpi");
        tell();
        Context c = themed();
        PanelLook look = new PanelLook(c, null);
        LinearLayout all = look.column();
        all.setBackgroundColor(ContextCompat.getColor(c, R.color.ui_surface));
        for (String host : new String[] {"desk", "home", "build", "purple", "grey", "green", "yellow", "pi", "tab", "other"}) {
            ConversationRow row = new ConversationRow(c, look, Color.TRANSPARENT);
            row.bind("Fix the login", "claude", null, "working", "Reading the tests", System.currentTimeMillis() - 240_000, host, false);
            all.addView(row);
        }
        int w = look.dp(390);
        all.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        all.layout(0, 0, w, all.getMeasuredHeight());
        String dir = System.getenv("TPP_SCREENSHOTS");
        if (dir == null) return;
        Bitmap b = Bitmap.createBitmap(w, all.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        all.draw(new Canvas(b));
        try (FileOutputStream out = new FileOutputStream(new File(dir, "host-icons-" + mode + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Test public void rowsDark() throws Exception { picture("dark"); }
    @Test public void rowsLight() throws Exception { picture("light"); }
}
