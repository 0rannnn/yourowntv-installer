package com.gathin.kit;

import android.app.Activity;
import android.animation.ObjectAnimator;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.inputmethod.EditorInfo;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/**
 * The TV's screen while the kit runs. One big button, "Install now": the kit connects to this TV's own ADB and puts
 * everything on by itself, with a bar from 1 to 100. The first time, the TV has to allow the connection once: if it
 * is not allowed yet, the screen shows the QR code for the phone (served by WebServer on this TV), which pairs it with
 * the code from Wireless debugging, and the install then starts by itself.
 */
public class MainActivity extends Activity {
    private static WebServer server;
    private static Kit kit;
    /** "Install now" was pressed but the TV is not connected yet: start as soon as it is (after the phone pairs). */
    private static volatile boolean waiting;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, percent, title;
    private ProgressBar bar;
    /** The light sweeping along the bar while it works, and its animation (null while still). */
    private View shine;
    private ObjectAnimator sweep;
    private View barRow;
    private Button go, remove, update;
    private LinearLayout pairing;
    /** The line under the title; it makes room while the one-time steps show. */
    private TextView sub;
    /** A trial run: "Install now" only says what it would do (onCreate, the "trial" extra). */
    private boolean trial;
    /** The setup steps' number badges (markSteps). */
    private TextView stepDev, stepAdb;
    private volatile boolean checking;
    private long lastCheck;
    /** The value the bar is sliding to, 0 to 100; the bar itself counts in tenths so it glides. */
    private int shown = -1;
    private ObjectAnimator slide;
    /** The setup after the install (name, place, photos) has been opened. */
    private static boolean setupStarted;
    /** Seconds before the update starts by itself on a TV that already has the launcher; 0 when none is pending. */
    private int autoLeft;
    private final Runnable countdown = new Runnable() {
        @Override
        public void run() {
            if (autoLeft <= 0 || kit.running || kit.done || isFinishing()) return;
            String on = "projector".equals(deviceKind()) ? "מקרן" : "טלוויזיה";
            status.setText(launcherInstalled()
                    ? "התקנה מלאה על " + on + " בעוד " + autoLeft + "…  (למטה: עדכון ששומר הכול, או הסרה)"
                    : "מתקינים על " + on + " · ההתקנה מתחילה בעוד " + autoLeft + "…  (אפשר לבחור למעלה)");
            if (--autoLeft == 0) {
                if (lastOnline == -2) {
                    // The version online isn't known yet: wait for it, a TV that is up to date installs nothing.
                    autoLeft = 1;
                    handler.postDelayed(this, 1000);
                    return;
                }
                pressed();
                return;
            }
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * During the countdown any press but OK stops the update that was about to start (the first press on a TV may only
     * wake the focus, so focus alone is not enough); Down goes straight to the red button.
     */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        int key = event.getKeyCode();
        if (autoLeft > 0 && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && key != android.view.KeyEvent.KEYCODE_DPAD_CENTER && key != android.view.KeyEvent.KEYCODE_ENTER) {
            autoLeft = 0;
            handler.removeCallbacks(countdown);
            status.setText("ההתקנה המלאה בוטלה. הכחול מעדכן ושומר הכול, \"התקן עכשיו\" מתקין מחדש, האדום מסיר.");
            if (key == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                (update.getVisibility() == View.VISIBLE ? update : remove).requestFocus();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Whether our launcher is on this TV already (then opening this app updates it, after a short countdown). */
    // ---- what we install on (Oran, 2026-12-04) ------------------------------------------------------------

    private View kindTv, kindProjector;

    /** "projector" or "tv": the last choice here, else what the TV looks like (a projector has a keystone screen). */
    private String deviceKind() {
        String chosen = getSharedPreferences("kit_ui", MODE_PRIVATE).getString("device_kind", null);
        if (chosen != null) return chosen;
        String set = android.provider.Settings.Global.getString(getContentResolver(), "tvhome_device_type");
        if ("projector".equals(set) || "tv".equals(set)) return set;
        boolean keystone = getPackageManager().resolveActivity(
                new Intent("com.fengmi.projector.imaging.action.START_KEYSTONE"), 0) != null;
        String model = (android.os.Build.MODEL + " " + android.os.Build.PRODUCT).toLowerCase(java.util.Locale.ROOT);
        return keystone || model.contains("proj") ? "projector" : "tv";
    }

    /**
     * "What are we installing on?" with a TV and a projector to pick, before the install starts: a projector gets the
     * keystone tools in the quick panel (the keystone screen and its presets), a TV does not. Kept in kit_ui
     * device_kind and written to Settings.Global tvhome_device_type, which the launcher reads (Kit.applyDeviceKind).
     */
    private void addKindChoice(LinearLayout root) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        // The app has no RTL support switched on, so the Hebrew reading order is laid out by hand, left to right:
        // projector, TV, then the question at the right where the eye starts.
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setClipChildren(false);
        kindProjector = kindChip(row, "מקרן", R.drawable.ic_kind_projector, "projector");
        kindTv = kindChip(row, "טלוויזיה", R.drawable.ic_kind_tv, "tv");
        TextView question = line("על מה מתקינים?", 19, Color.WHITE, true);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        qlp.leftMargin = px(10);
        row.addView(question, qlp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(14);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(row, lp);
        showKind(deviceKind());
    }

    private View kindChip(LinearLayout row, String label, int icon, String kind) {
        LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(px(18), px(8), px(18), px(8));
        chip.setFocusable(true);
        chip.setClickable(true);
        // Hebrew: the icon reads first, on the right of the word.
        TextView text = line(label, 18, Color.WHITE, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.rightMargin = px(10);
        chip.addView(text, tlp);
        android.widget.ImageView image = new android.widget.ImageView(this);
        image.setImageResource(icon);
        chip.addView(image, new LinearLayout.LayoutParams(px(30), px(30)));
        chip.setTag(kind);
        chip.setOnFocusChangeListener((v, focused) -> {
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
            paintKind(v);
        });
        chip.setOnClickListener(v -> {
            getSharedPreferences("kit_ui", MODE_PRIVATE).edit().putString("device_kind", kind).apply();
            showKind(kind);
            // A choice made by hand: the install waits for the button, it doesn't start by itself.
            autoLeft = 0;
            handler.removeCallbacks(countdown);
            status.setTextColor(0xFFC9CDD6);
            status.setText(("projector".equals(kind) ? "מקרן" : "טלוויזיה") + " נבחר. ללחוץ \"התקן עכשיו\" להתחלה.");
            go.requestFocus();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = px(14);
        row.addView(chip, lp);
        return chip;
    }

    private void showKind(String kind) {
        if (kindTv == null) return;
        kindTv.setSelected("tv".equals(kind));
        kindProjector.setSelected("projector".equals(kind));
        paintKind(kindTv);
        paintKind(kindProjector);
        try {
            android.provider.Settings.Global.putString(getContentResolver(), "tvhome_device_type", kind);
        } catch (Exception notYet) {
            // No WRITE_SECURE_SETTINGS before the TV allowed this app: the install writes it (Kit.applyDeviceKind).
        }
    }

    /** Chosen: white with dark text and icon. Not chosen: a faint outline. Focused: a white ring. */
    private void paintKind(View chip) {
        boolean chosen = chip.isSelected(), focused = chip.hasFocus() || chip.isFocused();
        GradientDrawable bg = pill(chosen ? 0xFFFFFFFF : 0x1AFFFFFF);
        if (!chosen) bg.setStroke(px(2), focused ? Color.WHITE : 0x40FFFFFF);
        else if (focused) bg.setStroke(px(3), 0xFF0A84FF);
        chip.setBackground(bg);
        int color = chosen ? 0xFF101218 : Color.WHITE;
        LinearLayout c = (LinearLayout) chip;
        for (int i = 0; i < c.getChildCount(); i++) {
            View v = c.getChildAt(i);
            if (v instanceof android.widget.ImageView) ((android.widget.ImageView) v).setColorFilter(color);
            else if (v instanceof TextView) ((TextView) v).setTextColor(color);
        }
    }

    private boolean launcherInstalled() {
        try {
            getPackageManager().getPackageInfo("com.gathin.tvhome", 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
    private String nameEn, nameHe, placeEn, placeHe;
    private double lat, lon;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (kit == null) kit = new Kit(getApplicationContext());
        if (server == null) {
            server = new WebServer(kit);
            try {
                server.start();
            } catch (Exception e) {
                server = null;
            }
        }
        String url = "http://" + Adb.ownAddress(this) + ":" + WebServer.PORT;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF101218);
        // Everything on one screen, no scrolling (Oran, 2026-11-27: "שהכל יכנס על המסך"): 540 dp of height on a TV.
        root.setPadding(px(60), px(20), px(60), px(20));

        title = line("התקנת מסך הבית", 30, Color.WHITE, true);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        sub = line("הכול מותקן לבד, תוך כמה שניות. לא לכבות את הטלוויזיה עד הסוף.", 16, 0xFFC9CDD6, false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);

        // The versions, three cards in a row (Oran, 2026-11-27: on the TV, online, and what it can be updated to).
        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setGravity(Gravity.CENTER);
        cards.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        onTvCard = versionCard(cards, "בטלוויזיה");
        onlineCard = versionCard(cards, "באוויר");
        targetCard = versionCard(cards, "עדכון");
        LinearLayout.LayoutParams cardsLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cardsLp.topMargin = px(16);
        cardsLp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(cards, cardsLp);
        versionCards = cards;
        addKindChoice(root);

        // The three buttons side by side (Install, Update, Remove): one row, so the bar and the words fit under them.
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        // Install on the right (read first in Hebrew), Remove on the left; room for the focused one to grow.
        buttons.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        buttons.setClipChildren(false);
        buttons.setClipToPadding(false);
        buttons.setPadding(px(6), px(4), px(6), px(4));
        root.setClipChildren(false);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = px(20);
        buttonsLp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(buttons, buttonsLp);

        go = new Button(this);
        go.setText("התקן עכשיו");
        go.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        go.setTypeface(Typeface.DEFAULT_BOLD);
        go.setAllCaps(false);
        go.setTextColor(0xFF101218);
        go.setBackground(pill(0xFFFFFFFF));
        go.setPadding(px(30), px(10), px(30), px(10));
        go.setOnFocusChangeListener((v, focused) -> v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start());
        go.setOnClickListener(v -> pressed());
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        goLp.leftMargin = px(8);
        goLp.rightMargin = px(8);
        buttons.addView(go, 0, goLp);

        // "Update the current pack": only on a TV that already has our launcher. The newest launcher over the one
        // there, every setting of the owner's kept (Kit.updateOnly).
        update = new Button(this);
        update.setText("עדכון הערכה הנוכחית");
        update.setAllCaps(false);
        update.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        update.setTypeface(Typeface.DEFAULT_BOLD);
        update.setTextColor(Color.WHITE);
        GradientDrawable blue = pill(0xFF0A60D6);
        update.setBackground(blue);
        update.setPadding(px(30), px(10), px(30), px(10));
        update.setOnFocusChangeListener((v, focused) -> {
            if (focused && autoLeft > 0) {
                autoLeft = 0;
                handler.removeCallbacks(countdown);
                status.setText("ההתקנה המלאה בוטלה. \"עדכון הערכה הנוכחית\" מעדכן ושומר את כל ההגדרות.");
            }
            blue.setColor(focused ? 0xFF2F80FF : 0xFF0A60D6);
            blue.setStroke(px(3), focused ? Color.WHITE : 0x00FFFFFF);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
        });
        update.setOnClickListener(v -> updatePressed());
        LinearLayout.LayoutParams updateLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        updateLp.leftMargin = px(8);
        updateLp.rightMargin = px(8);
        buttons.addView(update, 0, updateLp);
        update.setVisibility(launcherInstalled() ? View.VISIBLE : View.GONE);

        // The bar: 1 to 100, green on a dim track, with the number beside it.
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressDrawable(barDrawable());
        // A light sweeping along the bar the whole time it works (the download, the install): it is never still.
        FrameLayout barBox = new FrameLayout(this);
        barBox.setClipToOutline(true);
        barBox.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), px(7));
            }
        });
        barBox.addView(bar, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        shine = new View(this);
        shine.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x00FFFFFF, 0x80FFFFFF, 0x00FFFFFF}));
        barBox.addView(shine, new FrameLayout.LayoutParams(px(160), FrameLayout.LayoutParams.MATCH_PARENT));
        shine.setVisibility(View.GONE);
        row.addView(barBox, new LinearLayout.LayoutParams(0, px(14), 1f));
        percent = line("", 22, Color.WHITE, true);
        percent.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams percentLp = new LinearLayout.LayoutParams(px(110), LinearLayout.LayoutParams.WRAP_CONTENT);
        percentLp.leftMargin = px(16);
        row.addView(percent, percentLp);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(px(820), LinearLayout.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = px(20);
        barLp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(row, barLp);
        row.setVisibility(View.INVISIBLE);
        barRow = row;

        status = line("", 16, 0xFF30D158, false);
        status.setGravity(Gravity.CENTER);
        root.addView(status);

        // The red button: our home screen off this TV and the TV as it was (asks first).
        remove = new Button(this);
        remove.setText("הסרת הערכה לחלוטין");
        remove.setAllCaps(false);
        remove.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        remove.setTypeface(Typeface.DEFAULT_BOLD);
        remove.setTextColor(Color.WHITE);
        GradientDrawable red = pill(0xFFD70015);
        remove.setBackground(red);
        remove.setPadding(px(30), px(10), px(30), px(10));
        remove.setOnFocusChangeListener((v, focused) -> {
            // Choosing the red button stops the update that was about to start by itself.
            if (focused && autoLeft > 0) {
                autoLeft = 0;
                handler.removeCallbacks(countdown);
                status.setText("העדכון בוטל. לחיצה על הכפתור האדום מסירה את הערכה.");
            }
            red.setColor(focused ? 0xFFFF3B30 : 0xFFD70015);
            red.setStroke(px(3), focused ? Color.WHITE : 0x00FFFFFF);
            v.animate().scaleX(focused ? 1.06f : 1f).scaleY(focused ? 1.06f : 1f).setDuration(150).start();
        });
        remove.setOnClickListener(v -> confirmRemove());
        LinearLayout.LayoutParams removeLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        removeLp.leftMargin = px(8);
        removeLp.rightMargin = px(8);
        buttons.addView(remove, 0, removeLp);
        if (server == null) status.setText("לא הצלחתי לפתוח את השרת. לסגור את האפליקציה ולפתוח שוב.");

        // Only when the TV has not allowed this kit yet: the phone pairs it once.
        pairing = new LinearLayout(this);
        pairing.setOrientation(LinearLayout.HORIZONTAL);
        pairing.setGravity(Gravity.CENTER);
        // One time only, in three steps the TV checks by itself: each has a button to the exact settings screen, and
        // a step done turns green with a check. Then the install goes on alone (tick looks every 3 s).
        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.VERTICAL);
        steps.addView(line("פעם אחת בלבד: לאשר לאפליקציה לעבוד על הטלוויזיה", 19, Color.WHITE, true));
        stepDev = stepRow(steps, "1", "להדליק אפשרויות מפתחים: במסך שנפתח, 7 לחיצות ברצף על \"גרסת מערכת ההפעלה\"",
                "פתח את המסך", () -> openSettings(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS));
        stepAdb = stepRow(steps, "2", "במסך שנפתח, להדליק \"ניפוי באגים ב-USB\"",
                "פתח את המסך", () -> openSettings(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        stepRow(steps, "3", "בחלון שקופץ: לסמן \"אפשר תמיד\" וללחוץ אישור. ההתקנה ממשיכה לבד.", null, null);
        steps.addView(line("לא קופץ חלון? סורקים את הקוד בטלפון, ובטלוויזיה: ניפוי באגים אלחוטי > צימוד עם קוד.", 15, 0xFF9AA0AD, false));
        pairing.addView(steps, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView qr = new ImageView(this);
        qr.setImageBitmap(qrCode(url, 512));
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(px(150), px(150));
        qrLp.rightMargin = px(30);
        pairing.addView(qr, 0, qrLp);
        LinearLayout.LayoutParams pairLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pairLp.topMargin = px(14);
        root.addView(pairing, pairLp);
        pairing.setVisibility(waiting ? View.VISIBLE : View.GONE);
        // While the pairing steps are up, the version cards step aside so the steps fit on the screen.
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            int want = pairing.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
            if (versionCards.getVisibility() != want) versionCards.setVisibility(want);
        });

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0xFF101218);
        frame.addView(root, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        showVersions(-2);
        new Thread(() -> {
            int online = kit.onlineVersion();
            handler.post(() -> {
                showVersions(online);
                // The TV already has the newest pack: nothing to install. The full install that was about to start
                // by itself stops (the buttons stay, for anyone who wants it anyway).
                int onTv = Kit.installedVersion(this, "com.gathin.tvhome");
                if (online > 0 && onTv >= online && !kit.running && !kit.done) {
                    autoLeft = 0;
                    handler.removeCallbacks(countdown);
                    status.setTextColor(0xFF30D158);
                    status.setText("אין צורך להתקין את הגרסה החדשה, מעודכן לגרסה הכי חדשה");
                    if (!getIntent().getBooleanExtra("show_steps", false) && !trial) showUpToDate();
                }
            });
        }, "kit-version").start();
        setContentView(frame);
        // The TV must not go to sleep (and drop Wi-Fi, and with it the connection) in the middle of an install.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // The screen eases in rather than appearing at once.
        root.setAlpha(0f);
        root.setTranslationY(px(16));
        root.animate().alpha(1f).translationY(0f).setDuration(380).setInterpolator(new DecelerateInterpolator(2f)).start();
        go.requestFocus();
        handler.post(tick);
        // Opening the app is the press: the install starts by itself a moment after the screen is up (the button stays
        // for trying again).
        // A look at the one-time steps without touching the TV (adb shell am start ... --ez show_steps true): for
        // screenshots of a TV that is already connected. Nothing starts by itself then.
        // A look at the 3, 2, 1 that follows an install (adb shell am start ... --ez show_countdown true).
        if (getIntent().getBooleanExtra("show_countdown", false)) {
            closeCountdown("✓ הערכה הותקנה");
            return;
        }
        // A look at the screen as it opens, nothing starting by itself (adb shell am start ... --ez show_choice true).
        if (getIntent().getBooleanExtra("show_choice", false)) return;
        if (getIntent().getBooleanExtra("show_steps", false)) {
            show(pairing);
            markSteps();
            return;
        }
        // A trial run (adb shell am start ... --ez trial true): "Install now" does everything a real press does,
        // bringing this app up to the newest version included, but the install itself only says what it would do.
        // It carries over the self-update (pending_trial), so a test on a TV that has the pack changes nothing there.
        SharedPreferences uiPrefs = getSharedPreferences("kit_ui", MODE_PRIVATE);
        trial = getIntent().getBooleanExtra("trial", false) || uiPrefs.getBoolean("pending_trial", false);
        uiPrefs.edit().putBoolean("pending_trial", false).commit();
        if (getIntent().getBooleanExtra("trial", false)) {
            status.setTextColor(0xFFFFD60A);
            status.setText("מצב ניסיון: שום דבר לא ישתנה בטלוויזיה");
            go.requestFocus();
            handler.postDelayed(this::pressed, 1500);
            return;
        }
        boolean carryOnUpdate = getSharedPreferences("kit_ui", MODE_PRIVATE).getBoolean("pending_update", false);
        if (carryOnUpdate) getSharedPreferences("kit_ui", MODE_PRIVATE).edit().putBoolean("pending_update", false).commit();
        boolean carryOnInstall = getSharedPreferences("kit_ui", MODE_PRIVATE).getBoolean("pending_install", false);
        if (carryOnInstall) getSharedPreferences("kit_ui", MODE_PRIVATE).edit().putBoolean("pending_install", false).commit();
        if (carryOnInstall && !kit.running && !kit.done) {
            // This app was just replaced by the newest version in the middle of "Install now": go on, no countdown.
            status.setTextColor(0xFFC9CDD6);
            status.setText("הגרסה החדשה ביותר הותקנה, ממשיכה בהתקנה…");
            go.requestFocus();
            handler.postDelayed(this::pressed, 500);
        } else if (carryOnUpdate && !kit.running && !kit.done && launcherInstalled()) {
            // This app was just replaced by its newer version in the middle of "Update the current pack": go on.
            update.requestFocus();
            handler.postDelayed(this::updatePressed, 500);
        } else if (!kit.running && !kit.done && !waiting) {
            status.setTextColor(0xFFC9CDD6);
            if (launcherInstalled()) {
                // Already on this TV: a few seconds to choose the red button instead of the update.
                autoLeft = 6;
                handler.post(countdown);
            } else {
                // A few seconds to change what we install on (the choice above); then it starts by itself.
                autoLeft = 5;
                handler.post(countdown);
            }
        }
    }

    /**
     * The three version cards; online is -2 while it is being checked and -1 when no host answered. What the TV can
     * be updated to is the newer of the version online and this app's own pack: "Install" and "Update" bring this
     * app up to the one online first (Kit.updateIfNewer), so the one online is what lands on the TV.
     */
    private int lastOnline = -2;

    private void showVersions(int online) {
        lastOnline = online;
        int mine = Kit.installedVersion(this, getPackageName());
        int onTv = Kit.installedVersion(this, "com.gathin.tvhome");
        boolean installed = launcherInstalled();
        setCard(onTvCard, onTv >= 0 ? String.valueOf(onTv) : installed ? "ישנה" : "—",
                onTv >= 0 ? "גרסה" : installed ? "לפני מספור הגרסאות" : "לא מותקן", 0xFF1B1E27, Color.WHITE);
        setCard(onlineCard, online > 0 ? String.valueOf(online) : online == -2 ? "…" : "?",
                online > 0 ? "גרסה" : online == -2 ? "בודק" : "אין חיבור לאינטרנט", 0xFF1B1E27, Color.WHITE);
        int target = Math.max(online, mine);
        if (online == -2) {
            setCard(targetCard, "…", "בודק", 0xFF1B1E27, 0xFF9AA0AD);
        } else if (target <= 0) {
            setCard(targetCard, "?", "לא ידוע", 0xFF1B1E27, 0xFF9AA0AD);
        } else if (!installed) {
            setCard(targetCard, String.valueOf(target), "תותקן גרסה", 0xFF0A60D6, Color.WHITE);
        } else if (onTv >= target) {
            setCard(targetCard, "✓", "מעודכן לגרסה האחרונה", 0xFF1E7F3C, Color.WHITE);
        } else {
            setCard(targetCard, String.valueOf(target), "אפשר לעדכן לגרסה", 0xFF0A60D6, Color.WHITE);
        }
    }

    private TextView[] onTvCard, onlineCard, targetCard;
    /** The row of version cards: out of the way while the one-time pairing steps are on screen. */
    private View versionCards;

    /** One card: a small title, a big value and a line under it. Returns {box holder, value, note}. */
    private TextView[] versionCard(LinearLayout row, String title) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(px(14), px(4), px(14), px(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(18));
        bg.setColor(0xFF1B1E27);
        box.setBackground(bg);
        TextView head = line(title, 14, 0xFF9AA0AD, false);
        head.setGravity(Gravity.CENTER);
        TextView value = line("", 28, Color.WHITE, true);
        value.setGravity(Gravity.CENTER);
        value.setPadding(0, 0, 0, 0);
        TextView note = line("", 13, 0xFFC9CDD6, false);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, 0, 0, 0);
        box.addView(head);
        box.addView(value);
        box.addView(note);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(170), LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = px(8);
        lp.rightMargin = px(8);
        row.addView(box, 0, lp);   // right to left: the first card on the right
        return new TextView[]{head, value, note};
    }

    private void setCard(TextView[] card, String value, String note, int background, int valueColor) {
        card[1].setText(value);
        card[1].setTextColor(valueColor);
        card[2].setText(note);
        card[0].setTextColor(background == 0xFF1B1E27 ? 0xFF9AA0AD : 0xDDFFFFFF);
        card[2].setTextColor(background == 0xFF1B1E27 ? 0xFFC9CDD6 : Color.WHITE);
        ((GradientDrawable) ((View) card[0].getParent()).getBackground()).setColor(background);
    }

    /** "Install now": connect, and go; not connected yet, show the one-time pairing and start once it is done. */
    private void pressed() {
        autoLeft = 0;
        handler.removeCallbacks(countdown);
        if (kit.running) return;
        if (kit.done && kit.removed) {
            kit.removed = false;
            kit.done = false;
            setupStarted = false;
        }
        if (kit.done) {
            // Done: the button opens the new home.
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        if (!trial && upToDate()) {
            showUpToDate();
            return;
        }
        status.setText("מתחבר לטלוויזיה… אם קופץ חלון \"לאפשר ניפוי באגים?\": לסמן \"אפשר תמיד\" וללחוץ אישור");
        status.setTextColor(0xFFC9CDD6);
        new Thread(() -> {
            boolean ok = kit.connectNow();
            // A newer installer online (every commit publishes one): it replaces this app first, whatever version was
            // downloaded, and the new one goes on with the install by itself (pending_install, read in onCreate).
            SharedPreferences ui = getSharedPreferences("kit_ui", MODE_PRIVATE);
            ui.edit().putBoolean("pending_install", true).putBoolean("pending_trial", trial).commit();
            if (ok && kit.updateIfNewer(text -> handler.post(() -> status.setText(text)))) return;
            ui.edit().putBoolean("pending_install", false).putBoolean("pending_trial", false).commit();
            handler.post(() -> {
                if (ok) {
                    waiting = false;
                    pairing.setVisibility(View.GONE);
                    if (trial) kit.startTrial();
                    else kit.startAuto();
                } else {
                    waiting = true;
                    show(pairing);
                    status.setText("מחכה לאישור הטלוויזיה (פעם אחת בלבד)…");
                    status.setTextColor(0xFFFFD60A);
                }
            });
        }, "kit-go").start();
    }

    /**
     * "Update the current pack": this app's own newer version first (from the link; it reopens and carries on by
     * itself), then the newest launcher over the one on the TV, every setting kept.
     */
    private void updatePressed() {
        autoLeft = 0;
        handler.removeCallbacks(countdown);
        if (kit.running) return;
        if (kit.done) {
            kit.done = false;
            kit.updated = false;
            kit.removed = false;
        }
        if (upToDate()) {
            showUpToDate();
            return;
        }
        title.setText("מעדכן את הערכה…");
        status.setText("מתחבר לטלוויזיה…");
        status.setTextColor(0xFFC9CDD6);
        new Thread(() -> {
            boolean ok = kit.connectNow();
            getSharedPreferences("kit_ui", MODE_PRIVATE).edit().putBoolean("pending_update", true).commit();
            if (ok && kit.updateIfNewer(text -> handler.post(() -> status.setText(text)))) return;
            getSharedPreferences("kit_ui", MODE_PRIVATE).edit().putBoolean("pending_update", false).commit();
            handler.post(() -> {
                if (ok) {
                    waiting = false;
                    pairing.setVisibility(View.GONE);
                    kit.startUpdate();
                } else {
                    show(pairing);
                    status.setText("צריך קודם לאשר את החיבור בטלוויזיה, ואז ללחוץ שוב");
                    status.setTextColor(0xFFFFD60A);
                }
            });
        }, "kit-update").start();
    }

    /**
     * The TV already has the newest pack (Oran, 2026-11-28: no reinstalling it then). Known only once the version
     * online has been checked; with no internet, the newest this app can bring is its own.
     */
    private boolean upToDate() {
        if (lastOnline == -2 || !launcherInstalled()) return false;
        int target = Math.max(lastOnline, Kit.installedVersion(this, getPackageName()));
        int onTv = Kit.installedVersion(this, Kit.PKG);
        return target > 0 && onTv >= target;
    }

    private android.app.Dialog upToDateDialog;

    /** A card over the screen: nothing to update, this TV is on the newest version. */
    private void showUpToDate() {
        if (closing || isFinishing() || (upToDateDialog != null && upToDateDialog.isShowing())) return;
        int version = Kit.installedVersion(this, Kit.PKG);
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(px(44), px(26), px(44), px(24));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(26));
        bg.setColor(0xFF1B1E27);
        bg.setStroke(px(2), 0xFF1E7F3C);
        card.setBackground(bg);
        TextView check = new TextView(this);
        check.setText("✓");
        check.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        check.setTypeface(Typeface.DEFAULT_BOLD);
        check.setTextColor(Color.WHITE);
        check.setGravity(Gravity.CENTER);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xFF1E7F3C);
        check.setBackground(circle);
        card.addView(check, new LinearLayout.LayoutParams(px(70), px(70)));
        TextView heading = line("לא צריך לעדכן", 26, Color.WHITE, true);
        heading.setGravity(Gravity.CENTER);
        card.addView(heading);
        TextView note = line("הטלוויזיה כבר על הגרסה הכי חדשה" + (version > 0 ? " (" + version + ")" : "") + ".\nאין מה להתקין מחדש.",
                17, 0xFFC9CDD6, false);
        note.setGravity(Gravity.CENTER);
        card.addView(note);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        Button ok = button("הבנתי", true);
        Button home = button("למסך הבית", false);
        for (Button b : new Button[]{ok, home}) b.setSingleLine(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(px(200), LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = px(8);
        blp.rightMargin = px(8);
        row.addView(ok, 0, blp);
        row.addView(home, 0, new LinearLayout.LayoutParams(blp));   // right to left: "OK" on the right
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = px(16);
        card.addView(row, rlp);
        ok.setOnClickListener(v -> dialog.dismiss());
        home.setOnClickListener(v -> {
            dialog.dismiss();
            openHome();
            finish();
        });
        dialog.setContentView(card);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setDimAmount(0.6f);
        }
        dialog.setOnShowListener(d -> {
            ok.requestFocus();
            card.setScaleX(0.9f);
            card.setScaleY(0.9f);
            card.setAlpha(0f);
            card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        });
        upToDateDialog = dialog;
        dialog.show();
    }

    /** Our home screen in front. */
    private void openHome() {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN)
                    .setComponent(new ComponentName(Kit.PKG, Kit.PKG + ".MainActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    private boolean closing;

    /**
     * After an install or an update (Oran, 2026-11-28): a ring that empties over 3 seconds around 3, 2, 1, then this
     * app closes and the home screen is in front. OK goes at once.
     */
    private void closeCountdown(String heading) {
        if (closing || isFinishing()) return;
        closing = true;
        LinearLayout page = screen(heading, "חוזרים למסך הבית…");
        FrameLayout dial = new FrameLayout(this);
        float[] left = {1f};
        android.graphics.Paint track = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        track.setStyle(android.graphics.Paint.Style.STROKE);
        track.setStrokeWidth(px(8));
        track.setColor(0xFF2A2E3A);
        android.graphics.Paint arc = new android.graphics.Paint(track);
        arc.setColor(0xFF30D158);
        arc.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        View ring = new View(this) {
            @Override
            protected void onDraw(android.graphics.Canvas c) {
                float in = px(8);
                android.graphics.RectF r = new android.graphics.RectF(in, in, getWidth() - in, getHeight() - in);
                c.drawOval(r, track);
                c.drawArc(r, -90, 360f * left[0], false, arc);
            }
        };
        dial.addView(ring, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        TextView number = line("3", 54, Color.WHITE, true);
        number.setGravity(Gravity.CENTER);
        number.setPadding(0, 0, 0, 0);
        dial.addView(number, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(px(150), px(150));
        dlp.topMargin = px(22);
        dlp.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(dial, dlp);
        Button now = button("למסך הבית עכשיו", true);
        add(page, now, 22, 0);
        present(page);
        now.requestFocus();
        android.animation.ValueAnimator run = android.animation.ValueAnimator.ofFloat(1f, 0f);
        run.setDuration(3000);
        run.setInterpolator(new android.view.animation.LinearInterpolator());
        int[] shownSecond = {3};
        Runnable leave = () -> {
            if (isFinishing()) return;
            openHome();
            finish();
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        };
        run.addUpdateListener(a -> {
            left[0] = (float) a.getAnimatedValue();
            ring.invalidate();
            int second = Math.max(1, (int) Math.ceil(left[0] * 3 - 0.0001));
            if (second != shownSecond[0]) {
                shownSecond[0] = second;
                number.setText(String.valueOf(second));
                number.setScaleX(1.35f);
                number.setScaleY(1.35f);
                number.setAlpha(0.4f);
                number.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320).setInterpolator(new DecelerateInterpolator(2f)).start();
            }
        });
        run.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                leave.run();
            }
        });
        now.setOnClickListener(v -> {
            run.removeAllListeners();
            run.cancel();
            leave.run();
        });
        run.start();
    }

    /** The red button asks once more: it takes our home screen off the TV and puts the TV's own back. */
    private void confirmRemove() {
        if (kit.running) return;
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("להסיר את הערכה לחלוטין?")
                .setMessage("מסך הבית שלנו יוסר מהטלוויזיה, וחוזרים מסך הבית המקורי, האפליקציות ששבתו ושומר המסך. "
                        + "השם, המקום והתמונות שנשמרו יימחקו.")
                .setPositiveButton("הסר", (d, w) -> {
                    title.setText("מסיר את הערכה…");
                    status.setText("מתחבר לטלוויזיה…");
                    new Thread(() -> {
                        boolean ok = kit.connectNow();
                        handler.post(() -> {
                            if (ok) kit.startRemove();
                            else {
                                waiting = false;
                                pairing.setVisibility(View.VISIBLE);
                                status.setText("צריך קודם לאשר את החיבור בטלוויזיה, ואז ללחוץ שוב");
                            }
                        });
                    }, "kit-remove").start();
                })
                .setNegativeButton("ביטול", null)
                .create();
        // Cancel is where the focus starts: removing takes a second, deliberate press.
        dialog.setOnShowListener(d -> dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).requestFocus());
        dialog.show();
    }

    /** The bar and the line under it, twice a second; while waiting for the pairing, a look every 3 s. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            String last = "";
            synchronized (kit) {
                if (!kit.log.isEmpty()) last = kit.log.get(kit.log.size() - 1)[2];
            }
            int downloading = kit.downloadPct;
            if (downloading >= 0 || kit.running || kit.done || kit.error != null) {
                if (barRow.getVisibility() != View.VISIBLE) show(barRow);
                boolean working = downloading >= 0 || kit.running;
                if (working && sweep == null) {
                    shine.setVisibility(View.VISIBLE);
                    sweep = ObjectAnimator.ofFloat(shine, "translationX", -px(160), px(820));
                    sweep.setDuration(1300);
                    sweep.setRepeatCount(ObjectAnimator.INFINITE);
                    sweep.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
                    sweep.start();
                } else if (!working && sweep != null) {
                    sweep.cancel();
                    sweep = null;
                    shine.setVisibility(View.GONE);
                }
                int p = Math.max(1, Math.min(100, downloading >= 0 ? downloading : kit.progress));
                if (p != shown) {
                    // Glide to the new value instead of jumping.
                    shown = p;
                    if (slide != null) slide.cancel();
                    slide = ObjectAnimator.ofInt(bar, "progress", bar.getProgress(), p * 10);
                    slide.setDuration(450);
                    slide.setInterpolator(new DecelerateInterpolator(1.6f));
                    slide.start();
                    percent.setText(p + "/100");
                }
            }
            if (kit.running) {
                if (pairing.getVisibility() == View.VISIBLE) pairing.animate().alpha(0f).setDuration(200)
                        .withEndAction(() -> pairing.setVisibility(View.GONE)).start();
                go.setText("מתקין…");
                status.setTextColor(0xFFC9CDD6);
                status.setText(kit.step + "\n" + last);
            } else if (kit.done && kit.updated) {
                if (!title.getText().toString().startsWith("✓")) {
                    showVersions(lastOnline);
                    // A moment on 100/100, then 3, 2, 1 and the home screen.
                    handler.postDelayed(() -> closeCountdown("✓ הערכה עודכנה"), 900);
                }
                title.setText("✓ הערכה עודכנה");
                go.setText("למסך הבית");
                status.setTextColor(0xFF30D158);
                status.setText("השם, המקום, התמונות, סדר האפליקציות וההגדרות נשמרו.");
            } else if (kit.done && kit.removed) {
                if (!title.getText().toString().startsWith("✓")) showVersions(lastOnline);
                title.setText("✓ הערכה הוסרה");
                go.setText("התקן מחדש");
                status.setTextColor(0xFF30D158);
                status.setText("הטלוויזיה חזרה למסך הבית המקורי. אפשר להסיר גם את האפליקציה הזאת.");
            } else if (kit.done && trial) {
                // A trial ends here: no setup screens (whatever is typed there goes onto the TV for real).
                title.setText("✓ הניסיון הסתיים");
                go.setText("התקן עכשיו");
                status.setTextColor(0xFF30D158);
                status.setText("שום דבר לא השתנה בטלוויזיה. כל השלבים עברו בהצלחה.");
            } else if (kit.done) {
                if (!setupStarted) {
                    // A moment on 100/100, then the setup: name, place, photos.
                    setupStarted = true;
                    handler.postDelayed(MainActivity.this::showName, 700);
                }
                title.setText("✓ ההתקנה הסתיימה");
                go.setText("למסך הבית החדש");
                status.setTextColor(0xFF30D158);
                status.setText("אפשר להוציא את ה-USB.");
            } else if (kit.error != null) {
                go.setText("לנסות שוב");
                status.setTextColor(0xFFFF453A);
                status.setText("נעצר: " + kit.error);
            }
            // The steps need the room: while they show, the buttons they don't need step aside.
            boolean steps = pairing.getVisibility() == View.VISIBLE && pairing.getAlpha() > 0f;
            if (steps) markSteps();
            int others = steps ? View.GONE : View.VISIBLE;
            if (remove.getVisibility() != others) remove.setVisibility(others);
            if (sub.getVisibility() != others) sub.setVisibility(others);
            if (steps && update.getVisibility() == View.VISIBLE) update.setVisibility(View.GONE);
            if (!steps && update.getVisibility() == View.GONE && launcherInstalled()) update.setVisibility(View.VISIBLE);
            if (steps && barRow.getVisibility() == View.INVISIBLE) barRow.setVisibility(View.GONE);
            long now = System.currentTimeMillis();
            if (waiting && !kit.running && !checking && now - lastCheck > 3000) {
                lastCheck = now;
                checking = true;
                new Thread(() -> {
                    boolean ok = kit.connectNow();
                    handler.post(() -> {
                        checking = false;
                        if (ok && waiting) {
                            waiting = false;
                            // Through "Install now", not straight to the install: the newest installer comes first
                            // here too (the TV was only just allowed, so this app may be an old download).
                            pressed();
                        }
                    });
                }, "kit-wait").start();
            }
            handler.postDelayed(this, 250);
        }
    };

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tick);
        super.onDestroy();
    }

    // ---- the setup after the install ------------------------------------------------------------------------

    /** One setup screen: a title and a line under it, centred, easing in where the last one was. */
    private LinearLayout screen(String heading, String note) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        page.setBackgroundColor(0xFF101218);
        page.setPadding(px(120), px(28), px(120), px(28));
        page.setClipChildren(false);
        page.setClipToPadding(false);
        TextView h = line(heading, 30, Color.WHITE, true);
        h.setGravity(Gravity.CENTER);
        page.addView(h);
        TextView n = line(note, 17, 0xFFC9CDD6, false);
        n.setGravity(Gravity.CENTER);
        page.addView(n);
        return page;
    }

    /** A page on screen, in a scroller so nothing is ever cut off: the focused control is always scrolled into view. */
    private void present(View page) {
        android.widget.ScrollView scroller = new android.widget.ScrollView(this);
        scroller.setFillViewport(true);
        scroller.setBackgroundColor(0xFF101218);
        scroller.setClipChildren(false);
        scroller.addView(page, new android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(scroller);
        page.setAlpha(0f);
        page.setTranslationX(-px(24));
        page.animate().alpha(1f).translationX(0f).setDuration(320).setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    private EditText field(String hint, String value, boolean hebrew) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0x66FFFFFF);
        e.setGravity(hebrew ? Gravity.RIGHT : Gravity.LEFT);
        e.setTextDirection(hebrew ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
        e.setPadding(px(22), px(14), px(22), px(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1F2330);
        bg.setCornerRadius(px(16));
        e.setBackground(bg);
        e.setOnFocusChangeListener((v, focused) -> bg.setStroke(px(2), focused ? 0xFFFFFFFF : 0x00FFFFFF));
        e.setId(View.generateViewId());
        return e;
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? 0xFF101218 : Color.WHITE);
        GradientDrawable bg = pill(primary ? 0xFFFFFFFF : 0xFF2A2F3D);
        b.setBackground(bg);
        b.setPadding(px(40), px(12), px(40), px(12));
        b.setOnFocusChangeListener((v, focused) -> {
            if (!primary) {
                bg.setColor(focused ? 0xFFFFFFFF : 0xFF2A2F3D);
                ((Button) v).setTextColor(focused ? 0xFF101218 : Color.WHITE);
            }
            v.animate().scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f).setDuration(150).start();
        });
        b.setId(View.generateViewId());
        return b;
    }

    private void add(LinearLayout page, View v, int topDp, int widthDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(widthDp > 0 ? px(widthDp) : LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(topDp);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(v, lp);
    }

    /** Screen 1: the name, in English and in Hebrew (the home greets in the TV's language). */
    private void showName() {
        if (isFinishing()) return;
        SharedPreferences saved = kit.setup();
        LinearLayout page = screen("איך קוראים לך?", "השם שמופיע בברכה במסך הבית, באנגלית ובעברית.");
        EditText en = field("Name in English", saved.getString("name_en", ""), false);
        EditText he = field("השם בעברית", saved.getString("name_he", ""), true);
        Button next = button("המשך", true);
        en.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        en.setNextFocusDownId(he.getId());
        en.setNextFocusForwardId(he.getId());
        he.setImeOptions(EditorInfo.IME_ACTION_DONE);
        he.setNextFocusDownId(next.getId());
        he.setOnEditorActionListener((v, action, ev) -> {
            next.requestFocus();
            return false;   // the keyboard closes as usual
        });
        next.setNextFocusUpId(he.getId());
        add(page, en, 28, 560);
        add(page, he, 14, 560);
        add(page, next, 28, 0);
        next.setOnClickListener(v -> {
            nameEn = en.getText().toString().trim();
            nameHe = he.getText().toString().trim();
            showPlace();
        });
        present(page);
        en.requestFocus();
    }

    /** Screen 2: the place, for the weather and the line under the clock; looked up by name. */
    private void showPlace() {
        SharedPreferences saved = kit.setup();
        placeEn = saved.getString("place_en", "");
        placeHe = saved.getString("place_he", "");
        lat = Double.parseDouble(saved.getString("lat", "0"));
        lon = Double.parseDouble(saved.getString("lon", "0"));
        LinearLayout page = screen("איפה הבית?", "בשביל מזג האוויר. כותבים עיר או יישוב ולוחצים חיפוש.");
        EditText city = field("עיר או יישוב", placeHe.split(",")[0], true);
        TextView chosen = line(placeHe.isEmpty() ? "עוד לא נבחר מקום (אפשר גם בלי)" : "נבחר: " + placeHe, 20,
                placeHe.isEmpty() ? 0xFF9AA0AD : 0xFF30D158, true);
        chosen.setGravity(Gravity.CENTER);
        LinearLayout results = new LinearLayout(this);
        results.setOrientation(LinearLayout.VERTICAL);
        results.setClipChildren(false);
        results.setPadding(px(16), 0, px(16), px(8));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setClipChildren(false);
        buttons.setClipToPadding(false);
        buttons.setPadding(px(10), px(6), px(10), px(6));
        Button search = button("חיפוש", false);
        Button next = button("המשך", true);
        city.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        city.setNextFocusDownId(search.getId());
        search.setNextFocusUpId(city.getId());
        next.setNextFocusUpId(city.getId());
        city.setOnEditorActionListener((v, action, ev) -> {
            android.view.inputmethod.InputMethodManager keyboard = getSystemService(android.view.inputmethod.InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(v.getWindowToken(), 0);
            search.performClick();
            return true;
        });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = px(16);
        buttons.addView(next);
        buttons.addView(search, gap);
        add(page, city, 28, 560);
        add(page, buttons, 18, 0);
        add(page, chosen, 18, 0);
        add(page, results, 10, 640);
        search.setOnClickListener(v -> {
            String q = city.getText().toString().trim();
            if (q.isEmpty()) return;
            chosen.setText("מחפש…");
            chosen.setTextColor(0xFFC9CDD6);
            new Thread(() -> {
                JSONArray found = geocode(q);
                handler.post(() -> {
                    results.removeAllViews();
                    if (found == null || found.length() == 0) {
                        chosen.setText(found == null ? "אין חיבור לאינטרנט כרגע" : "לא נמצא. לנסות שם אחר");
                        chosen.setTextColor(0xFFFF453A);
                        return;
                    }
                    chosen.setText("בוחרים את המקום הנכון:");
                    for (int i = 0; i < found.length() && i < 4; i++) {
                        JSONObject r = found.optJSONObject(i);
                        Button pick = button(r.optString("he_full"), false);
                        pick.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                        pick.setPadding(px(24), px(6), px(24), px(6));
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT);
                        lp.topMargin = px(8);
                        results.addView(pick, lp);
                        pick.setOnClickListener(x -> {
                            placeEn = r.optString("en");
                            placeHe = r.optString("he");
                            lat = r.optDouble("lat");
                            lon = r.optDouble("lon");
                            results.removeAllViews();
                            chosen.setText("נבחר: " + placeHe);
                            chosen.setTextColor(0xFF30D158);
                            next.requestFocus();
                        });
                        if (i == 0) pick.requestFocus();
                    }
                });
            }, "kit-geocode").start();
        });
        next.setOnClickListener(v -> showPhotos());
        present(page);
        // Nothing chosen yet: the city box first, so typing a name and Search is the way on.
        if (placeHe.isEmpty()) city.requestFocus(); else next.requestFocus();
    }

    /**
     * Open-Meteo's free place search (as the PC wizard's), in Hebrew and in English: up to five places, each
     * {he, en, he_full, lat, lon}. Null when there is no internet.
     */
    private static JSONArray geocode(String name) {
        try {
            // Typed in Hebrew, only the Hebrew search finds it (and the other way round): the places come from
            // whichever search found some, and each one's name in the other language is looked up by its id.
            JSONArray he = search(name, "he"), en = search(name, "en");
            JSONArray first = he.length() > 0 ? he : en;
            JSONArray out = new JSONArray();
            for (int i = 0; i < first.length() && i < 4; i++) {
                long id = first.getJSONObject(i).optLong("id");
                JSONObject h = byId(he, id), e = byId(en, id);
                if (h == null) h = get(id, "he");
                if (e == null) e = get(id, "en");
                if (h == null) h = first.getJSONObject(i);
                if (e == null) e = h;
                String heName = h.optString("name") + (h.has("country") ? ", " + h.optString("country") : "");
                String enName = e.optString("name") + (e.has("country") ? ", " + e.optString("country") : "");
                String area = h.optString("admin1", "");
                out.put(new JSONObject().put("he", heName).put("en", enName)
                        .put("he_full", heName + (area.isEmpty() ? "" : " (" + area + ")"))
                        .put("lat", Math.round(h.optDouble("latitude") * 1000) / 1000.0)
                        .put("lon", Math.round(h.optDouble("longitude") * 1000) / 1000.0));
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject byId(JSONArray list, long id) {
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o != null && o.optLong("id") == id) return o;
        }
        return null;
    }

    /** One place by its id, named in this language; null if it cannot be had. */
    private static JSONObject get(long id, String language) {
        try {
            return new JSONObject(fetch("https://geocoding-api.open-meteo.com/v1/get?id=" + id + "&language=" + language));
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONArray search(String name, String language) throws Exception {
        JSONArray results = new JSONObject(fetch("https://geocoding-api.open-meteo.com/v1/search?count=5&language="
                + language + "&name=" + URLEncoder.encode(name, "UTF-8"))).optJSONArray("results");
        return results != null ? results : new JSONArray();
    }

    private static String fetch(String address) throws Exception {
        URL url = new URL(address);
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(10_000);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } finally {
            c.disconnect();
        }
    }

    /** Screen 3: photos from the phone, by a QR code to this app's photo page; then everything goes on the TV. */
    private void showPhotos() {
        String url = "http://" + Adb.ownAddress(this) + ":" + WebServer.PORT + "/photos";
        LinearLayout page = screen("תמונות מהטלפון", "סורקים את הקוד בטלפון (על אותה רשת Wi-Fi) ובוחרים תמונות. הן נשמרות בטלוויזיה כערכה משלהן, \"תמונות\", שבוחרים מחלונית ההגדרות.");
        ImageView qr = new ImageView(this);
        qr.setImageBitmap(qrCode(url, 512));
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(px(170), px(170));
        qrLp.topMargin = px(16);
        qrLp.gravity = Gravity.CENTER_HORIZONTAL;
        page.addView(qr, qrLp);
        TextView count = line("", 20, 0xFF30D158, true);
        count.setGravity(Gravity.CENTER);
        page.addView(count);
        Button finish = button("סיום", true);
        add(page, finish, 14, 0);
        TextView state = line("אפשר גם בלי תמונות: לוחצים סיום.", 16, 0xFF9AA0AD, false);
        state.setGravity(Gravity.CENTER);
        page.addView(state);
        Runnable counter = new Runnable() {
            @Override
            public void run() {
                int n = kit.photoCount();
                count.setText(n == 0 ? "" : "נוספו " + n + " תמונות");
                if (!isFinishing() && page.isAttachedToWindow()) handler.postDelayed(this, 700);
            }
        };
        handler.post(counter);
        finish.setOnClickListener(v -> {
            finish.setEnabled(false);
            state.setText("שומר את השם, המקום והתמונות…");
            state.setTextColor(0xFFC9CDD6);
            new Thread(() -> {
                String error = null;
                try {
                    kit.finishSetup(nameEn, nameHe, placeEn, placeHe, lat, lon);
                } catch (Throwable e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                String failed = error;
                handler.post(() -> {
                    if (failed != null) {
                        finish.setEnabled(true);
                        state.setText("לא נשמר: " + failed);
                        state.setTextColor(0xFFFF453A);
                        return;
                    }
                    closeCountdown("✓ הערכה הותקנה");
                });
            }, "kit-finish").start();
        });
        present(page);
        finish.requestFocus();
    }

    /** A part of the screen fades and rises in. */
    /** A step of the one-time setup: its number (a check once done), the words, and a button to its screen. */
    private TextView stepRow(LinearLayout parent, String number, String text, String button, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        TextView badge = new TextView(this);
        badge.setText(number);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setTextColor(Color.WHITE);
        badge.setGravity(Gravity.CENTER);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xFF3A3F4B);
        badge.setBackground(dot);
        row.addView(badge, new LinearLayout.LayoutParams(px(34), px(34)));
        TextView words = line(text, 15, 0xFFE5E7EB, false);
        words.setTextDirection(View.TEXT_DIRECTION_RTL);
        LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        wordsLp.setMarginStart(px(14));
        wordsLp.setMarginEnd(px(14));
        row.addView(words, wordsLp);
        if (button != null) {
            Button open = new Button(this);
            open.setText(button);
            open.setAllCaps(false);
            open.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            open.setTypeface(Typeface.DEFAULT_BOLD);
            open.setTextColor(Color.WHITE);
            GradientDrawable fill = pill(0xFF0A60D6);
            open.setBackground(fill);
            open.setPadding(px(20), px(4), px(20), px(4));
            open.setMinHeight(0);
            open.setMinimumHeight(px(38));
            open.setOnFocusChangeListener((v, focused) -> {
                fill.setColor(focused ? 0xFF2F80FF : 0xFF0A60D6);
                fill.setStroke(px(3), focused ? Color.WHITE : 0x00FFFFFF);
            });
            open.setOnClickListener(v -> action.run());
            row.addView(open);
        }
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = px(8);
        parent.addView(row, rowLp);
        return badge;
    }

    /** A settings screen for the setup steps; some TVs do not have it, then Settings itself. */
    private void openSettings(String action) {
        try {
            startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception none) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        }
    }

    /** The two steps the TV can tell are done: developer options on, USB debugging on. Green with a check then. */
    private void markSteps() {
        if (stepDev == null) return;
        boolean dev = android.provider.Settings.Global.getInt(getContentResolver(),
                android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
        boolean adb = android.provider.Settings.Global.getInt(getContentResolver(), android.provider.Settings.Global.ADB_ENABLED, 0) == 1;
        markStep(stepDev, "1", dev || adb);
        markStep(stepAdb, "2", adb);
    }

    private void markStep(TextView badge, String number, boolean done) {
        String want = done ? "✓" : number;
        if (want.contentEquals(badge.getText())) return;
        badge.setText(want);
        ((GradientDrawable) badge.getBackground()).setColor(done ? 0xFF30D158 : 0xFF3A3F4B);
        badge.animate().scaleX(1.25f).scaleY(1.25f).setDuration(120)
                .withEndAction(() -> badge.animate().scaleX(1f).scaleY(1f).setDuration(160).start()).start();
    }

    private void show(View v) {
        if (v.getVisibility() == View.VISIBLE && v.getAlpha() == 1f) return;
        v.setAlpha(0f);
        v.setTranslationY(px(10));
        v.setVisibility(View.VISIBLE);
        v.animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    private int px(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable pill(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(40));
        return g;
    }

    private LayerDrawable barDrawable() {
        GradientDrawable track = new GradientDrawable();
        track.setColor(0x33FFFFFF);
        track.setCornerRadius(px(7));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(0xFF30D158);
        fill.setCornerRadius(px(7));
        LayerDrawable layers = new LayerDrawable(new android.graphics.drawable.Drawable[]{track,
                new ClipDrawable(fill, Gravity.LEFT, ClipDrawable.HORIZONTAL)});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        return layers;
    }

    private TextView line(String value, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.RIGHT);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, px(6), 0, 0);
        return t;
    }

    private static Bitmap qrCode(String text, int size) {
        try {
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) bmp.setPixel(x, y, m.get(x, y) ? Color.BLACK : Color.WHITE);
            }
            return bmp;
        } catch (Exception e) {
            return Bitmap.createBitmap(1, 1, Bitmap.Config.RGB_565);
        }
    }
}
