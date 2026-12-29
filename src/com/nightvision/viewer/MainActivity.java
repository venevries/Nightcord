package com.nightvision.viewer;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity
        implements NightRenderer.Listener, CameraController.Listener {

    private static final int REQ_CAMERA = 1;
    private static final int GREEN = Color.rgb(120, 255, 140);

    private GLSurfaceView glView;
    private NightRenderer renderer;
    private CameraController camera;
    private SurfaceTexture surfaceTexture;
    private SharedPreferences prefs;
    private boolean resumed;

    private View permissionScreen;
    private TextView permissionNote;
    private Button permissionButton;
    private View controls;
    private Button showButton;
    private View exposureRow, isoRow, shutterRow;
    private Button manualButton;
    private final List<Slider> sliders = new ArrayList<Slider>();
    private Slider exposureSlider, isoSlider, shutterSlider;
    private final Button[] modeButtons = new Button[4];
    private Button gogglesButton;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        camera = new CameraController(this, this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        glView = new GLSurfaceView(this);
        glView.setEGLContextClientVersion(2);
        renderer = new NightRenderer(glView, this);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);
        glView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showControls(controls.getVisibility() != View.VISIBLE);
            }
        });
        root.addView(glView);

        controls = buildControls();
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        root.addView(controls, bottom);

        showButton = button("Controls", new View.OnClickListener() {
            @Override public void onClick(View v) { showControls(true); }
        });
        showButton.setAlpha(0.5f);
        showButton.setVisibility(View.GONE);
        FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        corner.setMargins(dp(12), dp(12), dp(12), dp(12));
        root.addView(showButton, corner);

        permissionScreen = buildPermissionScreen();
        root.addView(permissionScreen);

        setContentView(root);
        applySettings();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        glView.onResume();
        refreshPermissionState();
        startCamera();
    }

    @Override
    protected void onPause() {
        resumed = false;
        camera.close();
        surfaceTexture = null;
        saveSettings();
        glView.onPause();
        super.onPause();
    }

    // ---------------------------------------------------------------- permission

    private boolean hasCamera() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void refreshPermissionState() {
        boolean granted = hasCamera();
        permissionScreen.setVisibility(granted ? View.GONE : View.VISIBLE);
        if (granted) return;
        // Asked before and Android will no longer show the dialog: send the user to Settings.
        boolean blocked = prefs.getBoolean("asked", false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                && prefs.getBoolean("denied", false);
        permissionButton.setText(blocked ? "Open app settings" : "Allow camera");
        permissionNote.setText(blocked
                ? "Camera access is off. Turn it on under Permissions > Camera, then come back."
                : "Android will ask you to confirm on the next screen.");
    }

    private void requestCamera() {
        if (permissionButton.getText().toString().startsWith("Open")) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        prefs.edit().putBoolean("asked", true).apply();
        requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != REQ_CAMERA || results.length == 0) return;
        prefs.edit().putBoolean("denied", results[0] != PackageManager.PERMISSION_GRANTED).apply();
        refreshPermissionState();
        startCamera();
    }

    private View buildPermissionScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(32), dp(32), dp(32), dp(32));
        box.setBackgroundColor(Color.rgb(6, 14, 8));
        box.setClickable(true);

        box.addView(text("Night Vision", 30, GREEN, true));
        box.addView(spaced(text("This app needs your camera to show a brightened live view on screen.",
                17, Color.WHITE, false), 16));
        box.addView(spaced(text("• Video is processed on your phone only\n"
                + "• No internet access, so nothing can be uploaded\n"
                + "• Nothing is saved unless you tap Snapshot\n"
                + "• No microphone, location or contacts",
                15, Color.rgb(180, 200, 184), false), 16));
        box.addView(spaced(text("It amplifies the light that is there. In total darkness, with no light at all, "
                + "the screen will stay dark.", 13, Color.rgb(140, 160, 144), false), 16));

        permissionButton = button("Allow camera", new View.OnClickListener() {
            @Override public void onClick(View v) { requestCamera(); }
        });
        box.addView(spaced(permissionButton, 24));
        permissionNote = text("", 13, Color.rgb(140, 160, 144), false);
        box.addView(spaced(permissionNote, 12));
        return box;
    }

    // ---------------------------------------------------------------- camera

    private void startCamera() {
        if (resumed && surfaceTexture != null && hasCamera()) camera.open(surfaceTexture);
    }

    @Override
    public void onSurfaceReady(final SurfaceTexture texture) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                camera.close();
                surfaceTexture = texture;
                startCamera();
            }
        });
    }

    @Override
    public void onReady(int width, int height, boolean swapAxes) {
        renderer.setCameraSize(width, height, swapAxes);

        boolean hasEv = camera.evRange != null && camera.evRange.getUpper() > camera.evRange.getLower();
        if (hasEv) {
            exposureSlider.range(camera.evRange.getLower(), camera.evRange.getUpper(),
                    camera.evRange.clamp(camera.evIndex));
        }
        if (camera.supportsManual()) {
            isoSlider.range(0, 1000, isoSlider.bar.getProgress());
            shutterSlider.range(0, 1000, shutterSlider.bar.getProgress());
            isoSlider.refresh();
            shutterSlider.refresh();
        } else {
            camera.manual = false;
        }
        manualButton.setVisibility(camera.supportsManual() ? View.VISIBLE : View.GONE);
        updateExposureRows();
    }

    @Override
    public void onError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void updateExposureRows() {
        boolean hasEv = camera.evRange != null && camera.evRange.getUpper() > camera.evRange.getLower();
        exposureRow.setVisibility(!camera.manual && hasEv ? View.VISIBLE : View.GONE);
        isoRow.setVisibility(camera.manual ? View.VISIBLE : View.GONE);
        shutterRow.setVisibility(camera.manual ? View.VISIBLE : View.GONE);
        manualButton.setText(camera.manual ? "Exposure: manual" : "Exposure: auto");
    }

    // ---------------------------------------------------------------- controls

    private View buildControls() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(8), dp(16), dp(8));

        LinearLayout modes = row();
        String[] names = {"Green", "White", "Amber", "Colour"};
        for (int i = 0; i < names.length; i++) {
            final int mode = i;
            modeButtons[i] = button(names[i], new View.OnClickListener() {
                @Override public void onClick(View v) {
                    renderer.mode = mode;
                    highlightModes();
                    glView.requestRender();
                }
            });
            modes.addView(modeButtons[i], weighted());
        }
        panel.addView(modes);

        slider(panel, "gain", "Amplification", 100, 1600, 300, new Apply() {
            @Override public String apply(int v) {
                renderer.gain = v / 100f;
                return String.format(Locale.US, "%.1fx", v / 100f);
            }
        });
        slider(panel, "brightness", "Brightness", -50, 50, 0, new Apply() {
            @Override public String apply(int v) {
                renderer.brightness = v / 100f;
                return String.valueOf(v);
            }
        });
        slider(panel, "contrast", "Contrast", 50, 300, 115, new Apply() {
            @Override public String apply(int v) {
                renderer.contrast = v / 100f;
                return v + "%";
            }
        });
        exposureSlider = slider(panel, "exposure", "Exposure", -100, 100, 0, new Apply() {
            @Override public String apply(int v) {
                camera.evIndex = v;
                camera.apply();
                return camera.evStep > 0
                        ? String.format(Locale.US, "%+.1f EV", v * camera.evStep) : String.valueOf(v);
            }
        });
        exposureRow = exposureSlider.row;
        isoSlider = slider(panel, "iso", "ISO", 0, 1000, 600, new Apply() {
            @Override public String apply(int v) {
                if (camera.isoRange == null) return "-";
                camera.iso = (int) logScale(camera.isoRange.getLower(), camera.isoRange.getUpper(), v);
                camera.apply();
                return String.valueOf(camera.iso);
            }
        });
        isoRow = isoSlider.row;
        shutterSlider = slider(panel, "shutter", "Shutter", 0, 1000, 800, new Apply() {
            @Override public String apply(int v) {
                if (camera.shutterRange == null) return "-";
                // Capped at 1/4 s so the live view stays usable.
                long max = Math.min(camera.shutterRange.getUpper(), 250_000_000L);
                long min = Math.max(camera.shutterRange.getLower(), 100_000L);
                camera.shutterNs = (long) logScale(min, max, v);
                camera.apply();
                return "1/" + Math.round(1e9 / camera.shutterNs) + " s";
            }
        });
        shutterRow = shutterSlider.row;
        slider(panel, "shadows", "Shadow boost", 0, 100, 40, new Apply() {
            @Override public String apply(int v) {
                renderer.shadows = v / 100f;
                return v + "%";
            }
        });
        slider(panel, "smoothing", "Noise reduction", 0, 100, 55, new Apply() {
            @Override public String apply(int v) {
                renderer.smoothing = v / 100f;
                return v + "%";
            }
        });
        slider(panel, "grain", "Tube grain", 0, 100, 30, new Apply() {
            @Override public String apply(int v) {
                renderer.grain = v / 100f;
                return v + "%";
            }
        });
        slider(panel, "zoom", "Zoom", 100, 600, 100, new Apply() {
            @Override public String apply(int v) {
                renderer.zoom = v / 100f;
                return String.format(Locale.US, "%.1fx", v / 100f);
            }
        });

        LinearLayout toggles = row();
        manualButton = button("Exposure: auto", new View.OnClickListener() {
            @Override public void onClick(View v) {
                camera.manual = !camera.manual;
                updateExposureRows();
                isoSlider.refresh();
                shutterSlider.refresh();
                camera.apply();
            }
        });
        manualButton.setVisibility(View.GONE);
        toggles.addView(manualButton, weighted());
        gogglesButton = button("Goggles: on", new View.OnClickListener() {
            @Override public void onClick(View v) {
                renderer.goggles = !renderer.goggles;
                gogglesButton.setText(renderer.goggles ? "Goggles: on" : "Goggles: off");
                glView.requestRender();
            }
        });
        toggles.addView(gogglesButton, weighted());
        panel.addView(toggles);

        LinearLayout actions = row();
        actions.addView(button("Snapshot", new View.OnClickListener() {
            @Override public void onClick(View v) {
                renderer.snapshotRequested = true;
                glView.requestRender();
            }
        }), weighted());
        actions.addView(button("Reset", new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (Slider s : sliders) s.reset();
            }
        }), weighted());
        actions.addView(button("Hide", new View.OnClickListener() {
            @Override public void onClick(View v) { showControls(false); }
        }), weighted());
        panel.addView(actions);

        exposureRow.setVisibility(View.GONE);
        isoRow.setVisibility(View.GONE);
        shutterRow.setVisibility(View.GONE);

        // Scrolls, and never covers more than 45% of the screen.
        ScrollView scroll = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) {
                int max = (int) (getResources().getDisplayMetrics().heightPixels * 0.45f);
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            }
        };
        scroll.setBackgroundColor(Color.argb(170, 0, 0, 0));
        scroll.addView(panel);
        return scroll;
    }

    private void showControls(boolean show) {
        controls.setVisibility(show ? View.VISIBLE : View.GONE);
        showButton.setVisibility(show ? View.GONE : View.VISIBLE);
    }

    private void highlightModes() {
        for (int i = 0; i < modeButtons.length; i++) {
            boolean on = renderer.mode == i;
            modeButtons[i].setTextColor(on ? Color.BLACK : GREEN);
            ((GradientDrawable) modeButtons[i].getBackground()).setColor(on ? GREEN : Color.argb(150, 20, 45, 26));
        }
    }

    private void applySettings() {
        renderer.mode = prefs.getInt("mode", 0);
        renderer.goggles = prefs.getBoolean("goggles", true);
        gogglesButton.setText(renderer.goggles ? "Goggles: on" : "Goggles: off");
        highlightModes();
        for (Slider s : sliders) s.restore();
    }

    private void saveSettings() {
        SharedPreferences.Editor e = prefs.edit();
        e.putInt("mode", renderer.mode).putBoolean("goggles", renderer.goggles);
        for (Slider s : sliders) e.putInt(s.key, s.value());
        e.apply();
    }

    private static double logScale(double min, double max, int permille) {
        return min * Math.pow(max / min, permille / 1000.0);
    }

    // ---------------------------------------------------------------- snapshot

    @Override
    public void onSnapshot(final Bitmap bitmap) {
        new Thread(new Runnable() {
            @Override public void run() {
                final String result = save(bitmap);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(MainActivity.this, result, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private String save(Bitmap bitmap) {
        String name = "nightvision_" + System.currentTimeMillis() + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                values.put("relative_path", "Pictures/NightVision");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return "Could not save the snapshot.";
                OutputStream out = getContentResolver().openOutputStream(uri);
                try {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out);
                } finally {
                    out.close();
                }
                return "Saved to Pictures/NightVision";
            }
            File file = new File(getExternalFilesDir(Environment.DIRECTORY_PICTURES), name);
            OutputStream out = new FileOutputStream(file);
            try {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out);
            } finally {
                out.close();
            }
            return "Saved to " + file.getAbsolutePath();
        } catch (IOException | RuntimeException e) {
            return "Could not save the snapshot: " + e.getMessage();
        }
    }

    // ---------------------------------------------------------------- widgets

    private interface Apply {
        /** Applies the slider value and returns its label text. */
        String apply(int value);
    }

    private final class Slider {
        final String key;
        final SeekBar bar;
        final View row;
        private final TextView readout;
        private final Apply apply;
        private final int initial;
        private int min;

        Slider(LinearLayout parent, String key, String label, int min, int max, int initial, final Apply apply) {
            this.key = key;
            this.min = min;
            this.initial = initial;
            this.apply = apply;

            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.addView(text(label, 13, Color.WHITE, false), new LinearLayout.LayoutParams(dp(108), -2));
            bar = new SeekBar(MainActivity.this);
            bar.setMax(max - min);
            bar.setProgress(initial - min);
            box.addView(bar, new LinearLayout.LayoutParams(0, dp(36), 1));
            readout = text("", 12, GREEN, false);
            readout.setGravity(Gravity.END);
            box.addView(readout, new LinearLayout.LayoutParams(dp(68), -2));
            parent.addView(box);
            row = box;

            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) { refresh(); }
                @Override public void onStartTrackingTouch(SeekBar s) { }
                @Override public void onStopTrackingTouch(SeekBar s) { }
            });
        }

        int value() { return bar.getProgress() + min; }

        void set(int value) {
            bar.setProgress(value - min);
            refresh();
        }

        void range(int newMin, int newMax, int value) {
            if (key.equals("exposure")) {
                min = newMin;
                bar.setMax(newMax - newMin);
            }
            set(value);
        }

        void refresh() {
            readout.setText(apply.apply(value()));
            glView.requestRender();
        }

        void reset() { set(initial); }

        void restore() {
            int v = prefs.getInt(key, initial);
            if (key.equals("exposure")) camera.evIndex = v;
            set(v);
        }
    }

    private Slider slider(LinearLayout parent, String key, String label, int min, int max, int initial, Apply a) {
        Slider s = new Slider(parent, key, label, min, max, initial, a);
        sliders.add(s);
        return s;
    }

    private TextView text(String value, int sp, int colour, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(colour);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button button(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(GREEN);
        b.setPadding(dp(8), 0, dp(8), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(150, 20, 45, 26));
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), Color.argb(120, 120, 255, 140));
        b.setBackground(bg);
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setPadding(0, dp(3), 0, dp(3));
        return r;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private View spaced(View v, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top);
        v.setLayoutParams(p);
        return v;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
