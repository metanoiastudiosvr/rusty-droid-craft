package dev.horizon.android;

import android.app.NativeActivity;
import android.os.Bundle;
import android.os.Process;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.system.ErrnoException;
import android.system.Os;
import android.view.InputDevice;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import org.json.JSONException;
import org.json.JSONObject;

/** The game: loads libhorizon_android.so, whose android_main plays it (horizon-android). */
public final class GameActivity extends NativeActivity {
    /** The folder with the instance's resources, game and home (launcher/src/android.rs). */
    static final String FILES = "dev.horizon.android.FILES";

    /** The folder of a game built with native mods; without it, the APK's plays. */
    static final String BUILT = "dev.horizon.android.BUILT";
    private static final String BUILT_LIBRARY = "horizon-client";
    private static final String GAME_VERSION_ENV = "RDC_GAME_VERSION";

    /** The touch controls' settings, which the launcher keeps beside the game's folders. */
    private static final String TOUCH = "horizon-touch.json";

    private ClassLoader builtLoader;
    private Typing typing;
    private Gyro gyro;
    private RustyOverlay overlay;
    private boolean keyboardShown;
    private boolean front;

    /**
     * The game's thread is a Rust thread, 2 MiB by default. Mods run on it, and need what
     * horizon-guest-stack asks for: 136 MiB, of which only what is used takes memory.
     */
    private static final int STACK_BYTES = 144 << 20;

    @Override
    protected void onCreate(Bundle state) {
        File files = getFilesDir();
        String instance = getIntent().getStringExtra(FILES);
        try {
            // Before super.onCreate, which starts the game's thread.
            Os.setenv("RUST_MIN_STACK", Integer.toString(STACK_BYTES), true);
            Os.setenv("HORIZON_ANDROID_FILES",
                    instance != null ? instance : files.getPath(), true);
            String selectedVersion = EngineModules.selectedVersion(this);
            if (selectedVersion != null) {
                Os.setenv(GAME_VERSION_ENV, selectedVersion, true);
            }
            // The app's touch controls are every instance's.
            File touch = new File(files, TOUCH);
            File gameDir = new File(instance != null ? instance : files.getPath(), "game");
            gameDir.mkdirs();
            if (touch.isFile()) {
                Files.copy(touch.toPath(), new File(gameDir, TOUCH).toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            installBundledMods(gameDir);
            String built = getIntent().getStringExtra(BUILT);
            File program = program(files);
            if (built != null) {
                File own = new File(built, program.getName());
                for (File file : program.getParentFile().listFiles()) {
                    Files.copy(file.toPath(), new File(built, file.getName()).toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                }
                program = own;
                builtLoader = new BuiltLoader(built, BUILT_LIBRARY);
            } else {
                File versionEngine = EngineModules.chosen(this);
                if (versionEngine != null && versionEngine.getParentFile() != null) {
                    builtLoader = new BuiltLoader(
                            versionEngine.getParentFile().getPath(), versionEngine.getName());
                }
            }
            Os.setenv("HORIZON_ANDROID_PROGRAM", program.getPath(), true);
            Os.setenv("HORIZON_ANDROID_COMPILER",
                    getApplicationInfo().nativeLibraryDir + "/libhorizon_setup.so", true);
            File set = new File(instance != null ? instance : files.getPath(), "environment");
            if (set.isFile()) {
                for (String line : Files.readAllLines(set.toPath())) {
                    int at = line.indexOf('=');
                    if (at > 0) {
                        Os.setenv(line.substring(0, at), line.substring(at + 1), true);
                    }
                }
            }
            Os.setenv("HOME", files.getPath(), true);
            Os.setenv("TMPDIR", getCacheDir().getPath(), true);
        } catch (ErrnoException | IOException e) {
            throw new IllegalStateException(e);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyCutoutMode();
        getWindow().getAttributes().preferredRefreshRate =
                LauncherActivity.fastest(getWindowManager().getDefaultDisplay());
        super.onCreate(state);
        typing = new Typing(this, new Typing.Into() {
            @Override
            public void typed(int back, String text) {
                GameActivity.typed(back, text);
            }

            @Override
            public void enter() {
                GameActivity.enter();
            }
        });
        addContentView(typing, new ViewGroup.LayoutParams(1, 1));
        overlay = new RustyOverlay(this, instance, new RustyOverlay.Host() {
            @Override
            public void onTouchConfigSaved(TouchConfig cfg) {
                applyLiveGyro(cfg);
                safeReloadTouch();
            }

            @Override
            public void onSendKey(String token, boolean down) {
                safeSendKey(token, down);
            }

            @Override
            public void onSendF3Combo(char ch) {
                safeSendF3Combo(ch);
            }

            @Override
            public void onToggleKeyboard() {
                keyboardShown = !keyboardShown;
                typing.show(keyboardShown);
            }

            @Override
            public void onReturnToLauncher() {
                finish();
            }
        });
        addContentView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void applyCutoutMode() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            // ALWAYS keeps foldable inner screens (e.g. Z Fold 8) edge-to-edge in every orientation.
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyCutoutMode();
        getWindow().getAttributes().preferredRefreshRate =
                LauncherActivity.fastest(getWindowManager().getDefaultDisplay());
        if (overlay != null) {
            overlay.onViewportChanged();
        }
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode) {
        super.onMultiWindowModeChanged(isInMultiWindowMode);
        applyCutoutMode();
        if (overlay != null) {
            overlay.onViewportChanged();
        }
    }

    // horizon-android's keyboard.rs: it registers these two before the game asks for a keyboard,
    // and calls the third from the game's thread.
    private static native void typed(int back, String text);

    private static native void enter();

    // horizon-android's overlay.rs: registers these for live touch reloads, F1–F12 keys, and F3 combos.
    private static native void reloadTouch();

    private static native void sendKey(String token, boolean down);

    private static native void sendF3Combo(char ch);

    private static void safeReloadTouch() {
        try {
            reloadTouch();
        } catch (UnsatisfiedLinkError ignored) {
            // Engine still initializing; it will read horizon-touch.json when ready.
        }
    }

    private static void safeSendKey(String token, boolean down) {
        try {
            sendKey(token, down);
        } catch (UnsatisfiedLinkError ignored) {
            // Engine still initializing.
        }
    }

    private static void safeSendF3Combo(char ch) {
        try {
            sendF3Combo(ch);
        } catch (UnsatisfiedLinkError ignored) {
            // Engine still initializing.
        }
    }

    @SuppressWarnings("unused")
    void openRustyMenu() {
        runOnUiThread(() -> {
            if (overlay != null) {
                overlay.openMenu();
            }
        });
    }

    @SuppressWarnings("unused")
    void keyboard(boolean shown) {
        runOnUiThread(() -> {
            keyboardShown = shown;
            typing.show(shown);
        });
    }

    // horizon-android's gyro.rs registers the first, then calls the second.
    private static native void turned(float yaw, float pitch);

    @SuppressWarnings("unused")
    void gyro() {
        runOnUiThread(() -> {
            JSONObject touch = new JSONObject();
            try {
                touch = new JSONObject(new String(Files.readAllBytes(
                        new File(getFilesDir(), TOUCH).toPath()), StandardCharsets.UTF_8));
            } catch (IOException | JSONException e) {
                // None yet.
            }
            if (touch.optBoolean("gyro")) {
                gyro = new Gyro(this, (float) touch.optDouble("gyro_speed", 1),
                        GameActivity::turned);
                if (front) {
                    gyro.start();
                }
            }
        });
    }

    private void applyLiveGyro(TouchConfig cfg) {
        if (gyro != null) {
            gyro.stop();
            gyro = null;
        }
        if (cfg.gyro) {
            gyro = new Gyro(this, cfg.gyroSpeed, GameActivity::turned);
            if (front) {
                gyro.start();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        front = true;
        if (gyro != null) {
            gyro.start();
        }
    }

    @Override
    protected void onPause() {
        front = false;
        if (gyro != null) {
            gyro.stop();
        }
        super.onPause();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        EngineModules.started(this);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            holder.getSurface().setFrameRate(
                    LauncherActivity.fastest(getWindowManager().getDefaultDisplay()),
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
        super.surfaceCreated(holder);
    }

    /**
     * What the player feels: on the controller {@code device}, or without one on the phone. The
     * game's thread calls it (horizon-android, controllers.rs); {@code level} is 1 to 255.
     */
    @SuppressWarnings("unused")
    void vibrate(int millis, int level, int device) {
        InputDevice pad = device >= 0 ? InputDevice.getDevice(device) : null;
        Vibrator motor = pad != null ? pad.getVibrator() : getSystemService(Vibrator.class);
        if (motor != null && motor.hasVibrator()) {
            motor.vibrate(VibrationEffect.createOneShot(millis, level));
        }
    }

    /** NativeActivity asks its class loader where its library is, and lets it load from there. */
    @Override
    public ClassLoader getClassLoader() {
        return builtLoader != null ? builtLoader : super.getClassLoader();
    }

    private final class BuiltLoader extends dalvik.system.PathClassLoader {
        private final String folder;
        private final String libraryName;

        BuiltLoader(String folder, String libraryName) {
            super("", folder + ":" + getApplicationInfo().nativeLibraryDir,
                    GameActivity.super.getClassLoader());
            this.folder = folder;
            this.libraryName = libraryName;
        }

        @Override
        public String findLibrary(String name) {
            return name.equals("horizon_android") ? folder + "/" + libraryName
                    : super.findLibrary(name);
        }
    }

    /**
     * What stands for the game's executable, whose folder has the files that come with the game:
     * written anew after each update of the app.
     */
    private File program(File files) throws IOException {
        File program = new File(files, "program/horizon");
        String build = getApplicationInfo().sourceDir + " "
                + new File(getApplicationInfo().sourceDir).lastModified();
        if (program.isFile() && build.equals(new String(
                Files.readAllBytes(program.toPath()), StandardCharsets.UTF_8))) {
            return program;
        }
        program.getParentFile().mkdirs();
        try (InputStream in = getAssets().open("horizon-wasm-std.wasm")) {
            Files.copy(in, new File(files, "program/horizon-wasm-std.wasm").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
        }
        Files.write(program.toPath(), build.getBytes(StandardCharsets.UTF_8));
        return program;
    }

    /**
     * Unpacks bundled WebAssembly mods (currently Restful Mod, {@code mods/restful.hmod}) into
     * the instance's {@code horizon-mods/} folder on first launch or after an APK update, and
     * adds {@code mod.restful:true} to {@code horizon-mods.txt} unless the player has already
     * set an explicit preference (for example, turning it off).
     */
    private void installBundledMods(File gameDir) {
        String build = getApplicationInfo().sourceDir + " "
                + new File(getApplicationInfo().sourceDir).lastModified();
        File modsDir = new File(gameDir, "horizon-mods");
        modsDir.mkdirs();
        File target = new File(modsDir, "restful.hmod");
        File stamp = new File(modsDir, ".restful-bundled-stamp");
        boolean upToDate = false;
        if (target.isFile() && stamp.isFile()) {
            try {
                upToDate = build.equals(new String(
                        Files.readAllBytes(stamp.toPath()), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                upToDate = false;
            }
        }
        if (!upToDate) {
            try (InputStream in = getAssets().open("mods/restful.hmod")) {
                File tmp = new File(modsDir, "restful.hmod.tmp");
                Files.copy(in, tmp.toPath(), StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                Files.write(stamp.toPath(), build.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // Bundled mod absent or read-only storage; continue without blocking launch.
                return;
            }
        }
        File listFile = new File(gameDir, "horizon-mods.txt");
        try {
            String existing = listFile.isFile()
                    ? new String(Files.readAllBytes(listFile.toPath()), StandardCharsets.UTF_8)
                    : "";
            boolean configured = false;
            for (String line : existing.split("\\r?\\n")) {
                if (line.trim().startsWith("mod.restful:")) {
                    configured = true;
                    break;
                }
            }
            if (!configured) {
                StringBuilder next = new StringBuilder(existing);
                if (next.length() > 0 && next.charAt(next.length() - 1) != '\n') {
                    next.append('\n');
                }
                next.append("mod.restful:true\n");
                Files.write(listFile.toPath(), next.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
            // Best-effort auto-enable.
        }
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    /** Closes any open Rusty Droid overlay first; otherwise the game receives Back as Escape. */
    @Override
    public void onBackPressed() {
        if (overlay != null && overlay.handleBackPressed()) {
            return;
        }
    }

    /**
     * Ends the process: the game returned, or the player swiped the app away, when the world was
     * saved as the game left the screen. super.onDestroy would wait for a game that isn't ending.
     */
    @Override
    protected void onDestroy() {
        String instance = getIntent().getStringExtra(FILES);
        try {
            // The launcher takes any other end for a crash (launcher/src/android.rs).
            Files.write(new File(instance != null ? instance : getFilesDir().getPath(), "ended")
                    .toPath(), new byte[0]);
        } catch (IOException e) {
            // Then it says that the game crashed.
        }
        Process.killProcess(Process.myPid());
        super.onDestroy();
    }
}
