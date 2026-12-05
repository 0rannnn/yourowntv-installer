package com.gathin.kit;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * "Add a TV" (from Home's quick panel): this TV puts the kit on another TV in the house over the network and opens it
 * there; the new TV then installs everything by itself, as usual. The new TV only needs developer options and USB
 * debugging switched on, which the kit asks for anyway; no Downloader, no address, no "unknown apps" permission.
 *
 * The list refreshes every few seconds: TVs whose debugging port answers (one press of "Allow" on the new TV), and
 * TVs showing Wireless debugging's pairing window (the 6-digit code is typed here).
 *
 * Test: adb shell am start -n com.gathin.kit/.ShareActivity --ez self_test true   (copies the kit to this same TV
 * through the peer connection and checks it arrived, without installing anything; logcat tag kit-share).
 */
public class ShareActivity extends Activity {
    private static final String TAG = "kit-share";
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout list;
    private TextView status, empty;
    private ProgressBar bar;
    private volatile boolean busy, closed;
    private final List<String> shown = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFF101218);
        root.setPadding(px(80), px(36), px(80), px(24));

        root.addView(text("הוספת טלוויזיה", 30, Color.WHITE, true));
        root.addView(text("הטלוויזיה הזאת מתקינה את מסך הבית על טלוויזיה נוספת בבית, דרך הרשת. בלי Downloader ובלי להקליד כתובת.",
                16, 0xFFB9BECA, false));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(24), px(16), px(24), px(16));
        card.setBackground(round(0xFF1B1E27, 18));
        card.addView(text("בטלוויזיה החדשה, פעם אחת:", 18, Color.WHITE, true));
        card.addView(step("1", "הגדרות ← מערכת ← מידע: 7 לחיצות ברצף על \"גרסת מערכת ההפעלה\" (Android TV OS build)."));
        card.addView(step("2", "הגדרות ← מערכת ← אפשרויות מפתחים: להדליק \"ניפוי באגים ב-USB\"."));
        card.addView(step("3", "היא תופיע כאן למטה. לבחור אותה, ובטלוויזיה החדשה לסמן \"אפשר תמיד\" וללחוץ אישור."));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = px(16);
        root.addView(card, cardLp);

        TextView found = text("טלוויזיות ברשת", 18, Color.WHITE, true);
        LinearLayout.LayoutParams foundLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        foundLp.topMargin = px(18);
        root.addView(found, foundLp);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        empty = text("מחפש… (כשהטלוויזיה החדשה מוכנה, היא מופיעה כאן לבד)", 16, 0xFF9AA0AD, false);
        list.addView(empty);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(10));
        barLp.topMargin = px(16);
        root.addView(bar, barLp);
        status = text("", 17, 0xFFC9CDD6, false);
        root.addView(status);
        setContentView(root);

        if (getIntent().getBooleanExtra("self_test", false)) {
            selfTest();
            return;
        }
        lookAgain();
    }

    @Override
    protected void onDestroy() {
        closed = true;
        super.onDestroy();
    }

    /** Scans every few seconds while nothing is being installed. */
    private void lookAgain() {
        if (closed) return;
        new Thread(() -> {
            List<PeerAdb.Found> all = new ArrayList<>();
            if (!busy) {
                all.addAll(PeerAdb.scan(this));
                for (PeerAdb.Found f : PeerAdb.pairingWindows(this, 3000)) {
                    boolean seen = false;
                    for (PeerAdb.Found g : all) seen |= g.host.equals(f.host);
                    if (!seen) all.add(f);
                }
            }
            main.post(() -> {
                if (!busy) show(all);
                main.postDelayed(this::lookAgain, 4000);
            });
        }, "share-scan").start();
    }

    private void show(List<PeerAdb.Found> all) {
        List<String> keys = new ArrayList<>();
        for (PeerAdb.Found f : all) keys.add(f.host + ":" + f.needsCode);
        if (keys.equals(shown)) return;
        boolean hadFocus = list.findFocus() != null;
        shown.clear();
        shown.addAll(keys);
        list.removeAllViews();
        if (all.isEmpty()) {
            list.addView(empty);
            return;
        }
        for (PeerAdb.Found f : all) list.addView(row(f));
        if (hadFocus || list.getChildCount() > 0) list.getChildAt(0).requestFocus();
    }

    private View row(PeerAdb.Found f) {
        TextView row = text((f.needsCode ? "טלוויזיה עם חלון צימוד · " : "טלוויזיה · ") + f.host
                + (f.needsCode ? "   ← להקליד את הקוד שלה" : "   ← התקן"), 20, Color.WHITE, true);
        row.setPadding(px(22), px(12), px(22), px(12));
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(round(0x22FFFFFF, 14));
        row.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(round(focus ? 0xFFFFFFFF : 0x22FFFFFF, 14));
            ((TextView) v).setTextColor(focus ? 0xFF101218 : Color.WHITE);
        });
        row.setOnClickListener(v -> {
            if (busy) return;
            if (f.needsCode) askCode(f);
            else installOn(f, null);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(8);
        row.setLayoutParams(lp);
        return row;
    }

    private void askCode(PeerAdb.Found f) {
        EditText code = new EditText(this);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setHint("6 ספרות");
        code.setGravity(Gravity.CENTER);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("הקוד שמופיע בטלוויזיה החדשה")
                .setView(code)
                .setPositiveButton("התקן", (d, w) -> installOn(f, code.getText().toString().trim()))
                .setNegativeButton("ביטול", null)
                .show();
    }

    private void say(String s) {
        main.post(() -> status.setText(s));
    }

    private void progress(int p) {
        main.post(() -> {
            bar.setVisibility(View.VISIBLE);
            bar.setProgress(p);
        });
    }

    private void installOn(PeerAdb.Found f, String code) {
        busy = true;
        new Thread(() -> {
            try (PeerAdb peer = new PeerAdb(this)) {
                String host = f.host;
                int port = f.port;
                if (code != null) {
                    say("מצמד עם הטלוויזיה החדשה…");
                    if (!peer.pair(host, f.port, code)) throw new IllegalStateException("הצימוד לא הצליח: לבדוק את הקוד");
                    say("מחפש את הטלוויזיה אחרי הצימוד…");
                    port = PeerAdb.tlsPort(this, host, 15_000);
                    if (port <= 0) throw new IllegalStateException("לא מצאתי את החיבור של הטלוויזיה החדשה");
                } else {
                    say("בטלוויזיה החדשה: לסמן \"אפשר תמיד\" וללחוץ אישור (יש עד 2 דקות)");
                }
                if (!peer.connect(host, port)) throw new IllegalStateException("הטלוויזיה החדשה לא אישרה את החיבור");
                say("מעתיק את אפליקציית ההתקנה לטלוויזיה החדשה…");
                byte[] apk = Files.readAllBytes(new File(getPackageCodePath()).toPath());
                peer.push(apk, "/data/local/tmp/kit-share.apk", p -> progress(p * 9 / 10));
                say("מתקין…");
                String result = peer.sh("pm install -r -g /data/local/tmp/kit-share.apk; rm -f /data/local/tmp/kit-share.apk", 180_000);
                if (!result.contains("Success")) throw new IllegalStateException("ההתקנה לא הצליחה: " + result);
                progress(96);
                peer.sh("am start -n com.gathin.kit/.MainActivity", 20_000);
                progress(100);
                say("✓ מוכן. ההמשך בטלוויזיה החדשה: היא מתקינה הכול לבד (אם קופץ שם חלון, לאשר שוב).");
                Log.i(TAG, "kit installed on " + host);
            } catch (Exception e) {
                Log.w(TAG, "install on " + f.host + " failed", e);
                say("לא הצליח: " + e.getMessage());
            } finally {
                busy = false;
            }
        }, "share-install").start();
    }

    /** The whole copy through a peer connection, to this TV itself (its key is allowed here), without installing. */
    private void selfTest() {
        busy = true;
        new Thread(() -> {
            try (PeerAdb peer = new PeerAdb(this)) {
                String host = Adb.ownAddress(this);
                say("בדיקה עצמית מול " + host);
                long t0 = System.currentTimeMillis();
                if (!peer.connect(host, 5555)) throw new IllegalStateException("no connection");
                byte[] apk = Files.readAllBytes(new File(getPackageCodePath()).toPath());
                peer.push(apk, "/data/local/tmp/kit-share-test.apk", this::progress);
                String path = peer.sh("pm path com.gathin.kit; rm -f /data/local/tmp/kit-share-test.apk", 20_000);
                StringBuilder seen = new StringBuilder();
                for (PeerAdb.Found f : PeerAdb.scan(this)) seen.append(f.host).append(":5555 ");
                for (PeerAdb.Found f : PeerAdb.pairingWindows(this, 3000)) seen.append(f.host).append(" pairing ");
                Log.i(TAG, "scan: [" + seen.toString().trim() + "]");
                String msg = "self test ok: " + apk.length + " bytes in " + (System.currentTimeMillis() - t0) + " ms; " + path;
                Log.i(TAG, msg);
                say("✓ " + msg);
            } catch (Exception e) {
                Log.w(TAG, "self test failed", e);
                say("self test failed: " + e);
            }
            main.postDelayed(this::finish, 3000);   // a test screen never stays up (it keeps the screen on)
        }, "share-test").start();
    }

    // ---- views ----

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.RIGHT);
        t.setTextDirection(View.TEXT_DIRECTION_RTL);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private View step(String n, String s) {
        TextView t = text(n + ".  " + s, 16, 0xFFD5D9E2, false);
        t.setPadding(0, px(6), 0, 0);
        return t;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(radiusDp));
        return g;
    }

    private int px(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }
}
