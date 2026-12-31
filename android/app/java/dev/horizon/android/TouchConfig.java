package dev.horizon.android;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Loads, edits, and persists {@code horizon-touch.json} in lockstep with
 * {@code crates/horizon-client-render/src/touch/layout.rs} and {@code custom.rs}.
 * Saves atomically to both the shared app file and the running instance's {@code game/} folder
 * so live edits take effect immediately and carry over to future launches and the launcher UI.
 */
final class TouchConfig {
    private static final String TAG = "horizon";
    static final String FILE_NAME = "horizon-touch.json";
    static final int CONTROLS = 14;
    static final int MAX_CUSTOM = 32;

    static final int VIS_SCHEME = 0;
    static final int VIS_SHOWN = 1;
    static final int VIS_HIDDEN = 2;

    static final String[] MODES = {"crosshair", "tap", "dpad"};

    static final String[] CONTROL_NAMES = {
        "Move (Joystick / D-Pad)",
        "Sprint",
        "Jump / Fly Up",
        "Sneak / Fly Down",
        "Attack / Mine",
        "Use / Place",
        "Chat",
        "Pause",
        "Touch Settings",
        "Inventory",
        "Debug (F3)",
        "Camera (F5)",
        "Swap Hands",
        "Raise Shield"
    };

    static final String[] CONTROL_SHORT = {
        "MOVE", "SPRINT", "JUMP", "SNEAK", "ATK", "USE",
        "CHAT", "II", "SET", "...", "F3", "F5", "SWAP", "SHLD"
    };

    static final String[] STYLE_IDS = {
        "minecraft", "rusty-pixel", "minimal", "circle", "glass"
    };
    static final String[] STYLE_LABELS = {
        "Minecraft Stone", "Rusty 16-bit", "Minimal Outline", "Circle Pads", "Dark Glass"
    };

    static final int[] TINT_VALUES = {
        0xFFFFFF, 0xE67E45, 0x6BD95B, 0x4CE4F2, 0xF5C84C, 0xC678FF
    };
    static final String[] TINT_NAMES = {
        "White", "Rusty Copper", "Grass", "Diamond", "Gold", "Amethyst"
    };

    static final String[][] PRESET_KEYS = {
        {"Restful: Menu (J)", "key.keyboard.j", "Menu"},
        {"Restful: Waypoints (H)", "key.keyboard.h", "Wpt"},
        {"Restful: Share Coords (G)", "key.keyboard.g", "Coords"},
        {"Restful: Spawn Lights (F7)", "key.keyboard.f7", "Lights"},
        {"Restful: Minimap (M)", "key.keyboard.m", "Map"},
        {"Restful: Zoom (C)", "key.keyboard.c", "Zoom"},
        {"Restful: Noclip (N)", "key.keyboard.n", "Noclip"},
        {"Drop Item (Q)", "action:key.drop", "Drop"},
        {"Swap Hands (F)", "action:key.swapOffhand", "Swap"},
        {"Player List (Tab)", "action:key.playerlist", "Tab"},
        {"Advancements (L)", "action:key.advancements", "Adv"},
        {"Pick Block", "action:key.pickItem", "Pick"},
        {"Chat (T)", "action:key.chat", "Chat"},
        {"Command (/)", "action:key.command", "/"},
        {"Inventory (E)", "action:key.inventory", "Inv"},
        {"Sprint", "action:key.sprint", "Sprint"},
        {"Sneak / Shift", "action:key.sneak", "Sneak"},
        {"Hide HUD (F1)", "key.keyboard.f1", "F1"},
        {"Screenshot (F2)", "key.keyboard.f2", "F2"},
        {"Debug Screen (F3)", "key.keyboard.f3", "F3"},
        {"Perspective (F5)", "key.keyboard.f5", "F5"},
        {"Left Shift", "key.keyboard.left.shift", "Shift"},
        {"Left Ctrl", "key.keyboard.left.control", "Ctrl"},
        {"Escape", "key.keyboard.escape", "Esc"},
        {"Space", "key.keyboard.space", "Space"},
        {"Key R (Auto Run)", "key.keyboard.r", "Run"},
        {"Key V (Build Area)", "key.keyboard.v", "Area"},
        {"Key X", "key.keyboard.x", "X"},
        {"Key Z", "key.keyboard.z", "Z"},
        {"Key B", "key.keyboard.b", "B"},
        {"Key K", "key.keyboard.k", "K"},
        {"Key O", "key.keyboard.o", "O"},
        {"Key P", "key.keyboard.p", "P"},
        {"Key U", "key.keyboard.u", "U"},
        {"Key Y", "key.keyboard.y", "Y"},
        {"F4", "key.keyboard.f4", "F4"},
        {"F6", "key.keyboard.f6", "F6"},
        {"F8", "key.keyboard.f8", "F8"},
        {"F9", "key.keyboard.f9", "F9"},
        {"F10", "key.keyboard.f10", "F10"},
        {"F11", "key.keyboard.f11", "F11"},
        {"F12", "key.keyboard.f12", "F12"}
    };

    static final class Placement {
        float x;
        float y;
        float size;
        float opacity;

        Placement(float x, float y, float size, float opacity) {
            this.x = x;
            this.y = y;
            this.size = size;
            this.opacity = opacity;
        }

        Placement copy() {
            return new Placement(x, y, size, opacity);
        }

        void sanitize() {
            if (!Float.isFinite(size)) size = 0.15f;
            if (!Float.isFinite(opacity)) opacity = 0.65f;
            if (!Float.isFinite(x)) x = 0.5f;
            if (!Float.isFinite(y)) y = 0.5f;
            size = Math.max(0.045f, Math.min(0.45f, size));
            opacity = Math.max(0.0f, Math.min(1.0f, opacity));
            x = Math.max(0.025f, Math.min(0.975f, x));
            y = Math.max(0.025f, Math.min(0.975f, y));
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            JSONArray c = new JSONArray();
            c.put(x);
            c.put(y);
            o.put("center", c);
            o.put("size", size);
            o.put("opacity", opacity);
            return o;
        }

        static Placement fromJson(JSONObject o, Placement fallback) {
            if (o == null) return fallback.copy();
            JSONArray c = o.optJSONArray("center");
            float cx = c != null && c.length() >= 1 ? (float) c.optDouble(0, fallback.x) : fallback.x;
            float cy = c != null && c.length() >= 2 ? (float) c.optDouble(1, fallback.y) : fallback.y;
            float sz = (float) o.optDouble("size", fallback.size);
            float op = (float) o.optDouble("opacity", fallback.opacity);
            Placement p = new Placement(cx, cy, sz, op);
            p.sanitize();
            return p;
        }
    }

    static final class CustomButton {
        String key;
        String label;
        final Placement[] layouts = new Placement[3];

        CustomButton(String key, String label, int index) {
            this.key = key;
            this.label = label;
            float cx = 0.68f + (index % 3) * 0.10f;
            float cy = 0.35f + ((index / 3) % 3) * 0.12f;
            Placement p = new Placement(cx, cy, 0.105f, 0.70f);
            p.sanitize();
            for (int m = 0; m < 3; m++) {
                layouts[m] = p.copy();
            }
        }

        String displayLabel() {
            if (label != null && !label.trim().isEmpty()) {
                return label.trim();
            }
            for (String[] preset : PRESET_KEYS) {
                if (preset[1].equals(key)) {
                    return preset[2];
                }
            }
            if (key != null && key.startsWith("key.keyboard.")) {
                return key.substring("key.keyboard.".length()).toUpperCase();
            }
            if (key != null && key.startsWith("action:key.")) {
                return key.substring("action:key.".length()).toUpperCase();
            }
            return "BTN";
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("key", key);
            if (label != null && !label.trim().isEmpty()) {
                o.put("label", label.trim());
            }
            JSONArray arr = new JSONArray();
            for (int m = 0; m < 3; m++) {
                arr.put(layouts[m].toJson());
            }
            o.put("layouts", arr);
            return o;
        }

        static CustomButton fromJson(JSONObject o, int index) {
            String k = o.optString("key", "key.keyboard.unknown");
            String lbl = o.has("label") && !o.isNull("label") ? o.optString("label", null) : null;
            CustomButton b = new CustomButton(k, lbl, index);
            JSONArray arr = o.optJSONArray("layouts");
            if (arr != null) {
                for (int m = 0; m < 3 && m < arr.length(); m++) {
                    b.layouts[m] = Placement.fromJson(arr.optJSONObject(m), b.layouts[m]);
                }
            }
            return b;
        }
    }

    String mode = "crosshair";
    boolean splitControls = false;
    boolean leftHanded = false;
    boolean swapJumpSneak = false;
    boolean sprintButton = true;
    boolean sprintWithJoystick = false;
    boolean offhandButton = false;
    boolean shieldButton = true;
    final int[] buttonVisibility = new int[CONTROLS];
    final Placement[][] layouts = new Placement[3][CONTROLS];
    float sensitivity = 1.0f;
    float sensitivityHorizontal = 1.0f;
    float sensitivityVertical = 1.0f;
    boolean sprintToggle = false;
    boolean crosshairGestures = false;
    boolean attackButtonLook = true;
    boolean contextualInteract = false;
    boolean dynamicJoystick = false;
    float dynamicAreaX = 0.25f;
    float dynamicAreaY = 1.0f;
    float buttonScale = 1.0f;
    float circleSize = 32.0f;
    String buttonStyle = "minecraft";
    int buttonTint = 0xFFFFFF;
    boolean controlsHidden = false;
    boolean gyro = false;
    float gyroSpeed = 1.0f;
    final List<CustomButton> customButtons = new ArrayList<>();

    // Extra overlay UI preferences persisted neatly in the same JSON (ignored by Rust serde).
    boolean fBarVisible = false;
    boolean restfulBarVisible = false;
    boolean pillAutoDim = true;
    float pillX = 0.015f;
    float pillY = 0.03f;
    float restfulBarX = 0.5f;
    float restfulBarY = 0.14f;

    TouchConfig() {
        resetDefaults();
    }

    void resetDefaults() {
        mode = "crosshair";
        splitControls = false;
        leftHanded = false;
        swapJumpSneak = false;
        sprintButton = true;
        sprintWithJoystick = false;
        offhandButton = false;
        shieldButton = true;
        sensitivity = 1.0f;
        sensitivityHorizontal = 1.0f;
        sensitivityVertical = 1.0f;
        sprintToggle = false;
        crosshairGestures = false;
        attackButtonLook = true;
        contextualInteract = false;
        dynamicJoystick = false;
        dynamicAreaX = 0.25f;
        dynamicAreaY = 1.0f;
        buttonScale = 1.0f;
        circleSize = 32.0f;
        buttonStyle = "minecraft";
        buttonTint = 0xFFFFFF;
        controlsHidden = false;
        for (int i = 0; i < CONTROLS; i++) {
            buttonVisibility[i] = VIS_SCHEME;
        }
        resetLayoutsOnly();
    }

    void resetLayoutsOnly() {
        Placement[] base = defaultRow();
        for (int m = 0; m < 3; m++) {
            for (int c = 0; c < CONTROLS; c++) {
                layouts[m][c] = base[c].copy();
            }
        }
        // D-pad places sneak at the center of the D-pad and adjusts jump slightly.
        layouts[2][3] = new Placement(0.13f, 0.76f, 0.10f, 0.65f);
        layouts[2][2] = new Placement(0.90f, 0.78f, 0.14f, 0.65f);
    }

    static Placement[] defaultRow() {
        return new Placement[] {
            new Placement(0.13f, 0.76f, 0.32f, 0.65f),   // 0 Move
            new Placement(0.72f, 0.78f, 0.105f, 0.65f),  // 1 Sprint
            new Placement(0.92f, 0.78f, 0.16f, 0.65f),   // 2 Jump
            new Placement(0.81f, 0.86f, 0.115f, 0.65f),  // 3 Sneak
            new Placement(0.80f, 0.64f, 0.16f, 0.65f),   // 4 Attack
            new Placement(0.92f, 0.52f, 0.16f, 0.65f),   // 5 Use
            new Placement(0.46f, 0.055f, 0.075f, 0.65f), // 6 Chat
            new Placement(0.50f, 0.055f, 0.075f, 0.65f), // 7 Pause
            new Placement(0.54f, 0.055f, 0.075f, 0.65f), // 8 Settings
            new Placement(0.73f, 0.95f, 0.075f, 0.65f),  // 9 Inventory
            new Placement(0.42f, 0.055f, 0.075f, 0.65f), // 10 Debug (F3)
            new Placement(0.58f, 0.055f, 0.075f, 0.65f), // 11 Perspective (F5)
            new Placement(0.80f, 0.96f, 0.075f, 0.65f),  // 12 Offhand
            new Placement(0.92f, 0.36f, 0.12f, 0.65f)    // 13 Shield
        };
    }

    int modeIndex() {
        if ("tap".equals(mode)) return 1;
        if ("dpad".equals(mode)) return 2;
        return 0;
    }

    boolean isCrosshair() {
        return "crosshair".equals(mode) || ("dpad".equals(mode) && splitControls);
    }

    int slotFor(int control) {
        boolean swap = "dpad".equals(mode) && swapJumpSneak;
        if (swap && control == 2) return 3;
        if (swap && control == 3) return 2;
        return control;
    }

    boolean isControlVisible(int c) {
        int vis = buttonVisibility[c];
        if (vis == VIS_SHOWN) return true;
        if (vis == VIS_HIDDEN) return false;
        switch (c) {
            case 12: return offhandButton;
            case 13: return shieldButton && !isControlVisible(5);
            case 4:
            case 5: return isCrosshair();
            case 1: return sprintButton && !"dpad".equals(mode) && !sprintWithJoystick;
            default: return true;
        }
    }

    int schemeIndex() {
        if ("crosshair".equals(mode)) return 0;
        if ("tap".equals(mode)) return 1;
        return splitControls ? 3 : 2;
    }

    void setSchemeIndex(int idx) {
        switch (idx) {
            case 1:
                mode = "tap";
                splitControls = false;
                break;
            case 2:
                mode = "dpad";
                splitControls = false;
                break;
            case 3:
                mode = "dpad";
                splitControls = true;
                break;
            default:
                mode = "crosshair";
                splitControls = false;
                break;
        }
    }

    int styleIndex() {
        for (int i = 0; i < STYLE_IDS.length; i++) {
            if (STYLE_IDS[i].equals(buttonStyle)) return i;
        }
        return 0;
    }

    static TouchConfig load(Context context, String instanceFolder) {
        TouchConfig cfg = new TouchConfig();
        File shared = new File(context.getFilesDir(), FILE_NAME);
        File instanceFile = instanceFolder != null
                ? new File(instanceFolder, "game/" + FILE_NAME)
                : null;
        File source = (instanceFile != null && instanceFile.isFile()) ? instanceFile : shared;
        if (!source.isFile()) {
            return cfg;
        }
        try {
            String raw = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
            JSONObject o = new JSONObject(raw);
            cfg.mode = o.optString("mode", cfg.mode);
            cfg.splitControls = o.optBoolean("split_controls", cfg.splitControls);
            cfg.leftHanded = o.optBoolean("left_handed", cfg.leftHanded);
            cfg.swapJumpSneak = o.optBoolean("swap_jump_sneak", cfg.swapJumpSneak);
            cfg.sprintButton = o.optBoolean("sprint_button", cfg.sprintButton);
            cfg.sprintWithJoystick = o.optBoolean("sprint_with_joystick", cfg.sprintWithJoystick);
            cfg.offhandButton = o.optBoolean("offhand_button", cfg.offhandButton);
            cfg.shieldButton = o.optBoolean("shield_button", cfg.shieldButton);
            cfg.sensitivity = (float) o.optDouble("sensitivity", cfg.sensitivity);
            cfg.sensitivityHorizontal = (float) o.optDouble("sensitivity_horizontal", cfg.sensitivityHorizontal);
            cfg.sensitivityVertical = (float) o.optDouble("sensitivity_vertical", cfg.sensitivityVertical);
            cfg.sprintToggle = o.optBoolean("sprint_toggle", cfg.sprintToggle);
            cfg.crosshairGestures = o.optBoolean("crosshair_gestures", cfg.crosshairGestures);
            cfg.attackButtonLook = o.optBoolean("attack_button_look", cfg.attackButtonLook);
            cfg.contextualInteract = o.optBoolean("contextual_interact", cfg.contextualInteract);
            cfg.dynamicJoystick = o.optBoolean("dynamic_joystick", cfg.dynamicJoystick);
            cfg.dynamicAreaX = (float) o.optDouble("dynamic_area_x", cfg.dynamicAreaX);
            cfg.dynamicAreaY = (float) o.optDouble("dynamic_area_y", cfg.dynamicAreaY);
            cfg.buttonScale = (float) o.optDouble("button_scale", cfg.buttonScale);
            cfg.circleSize = (float) o.optDouble("circle_size", cfg.circleSize);
            cfg.buttonStyle = o.optString("button_style", cfg.buttonStyle);
            cfg.buttonTint = o.optInt("button_tint", cfg.buttonTint) & 0x00FFFFFF;
            if (cfg.buttonTint == 0) cfg.buttonTint = 0xFFFFFF;
            cfg.controlsHidden = o.optBoolean("controls_hidden", cfg.controlsHidden);
            cfg.gyro = o.optBoolean("gyro", cfg.gyro);
            cfg.gyroSpeed = (float) o.optDouble("gyro_speed", cfg.gyroSpeed);
            cfg.fBarVisible = o.optBoolean("rdc_fbar_visible", cfg.fBarVisible);
            cfg.restfulBarVisible = o.optBoolean("rdc_restful_bar_visible", cfg.restfulBarVisible);
            cfg.pillAutoDim = o.optBoolean("rdc_pill_auto_dim", cfg.pillAutoDim);
            cfg.pillX = (float) o.optDouble("rdc_pill_x", cfg.pillX);
            cfg.pillY = (float) o.optDouble("rdc_pill_y", cfg.pillY);
            cfg.restfulBarX = (float) o.optDouble("rdc_restful_x", cfg.restfulBarX);
            cfg.restfulBarY = (float) o.optDouble("rdc_restful_y", cfg.restfulBarY);

            JSONArray vis = o.optJSONArray("button_visibility");
            if (vis != null) {
                for (int i = 0; i < CONTROLS && i < vis.length(); i++) {
                    int v = vis.optInt(i, VIS_SCHEME);
                    cfg.buttonVisibility[i] = (v >= 0 && v <= VIS_HIDDEN) ? v : VIS_SCHEME;
                }
            }
            JSONArray allLayouts = o.optJSONArray("layouts");
            if (allLayouts != null) {
                for (int m = 0; m < 3 && m < allLayouts.length(); m++) {
                    JSONArray row = allLayouts.optJSONArray(m);
                    if (row != null) {
                        for (int c = 0; c < CONTROLS && c < row.length(); c++) {
                            cfg.layouts[m][c] = Placement.fromJson(row.optJSONObject(c), cfg.layouts[m][c]);
                        }
                    }
                }
            }
            cfg.customButtons.clear();
            JSONArray custom = o.optJSONArray("custom_buttons");
            if (custom != null) {
                for (int i = 0; i < custom.length() && i < MAX_CUSTOM; i++) {
                    JSONObject item = custom.optJSONObject(i);
                    if (item != null) {
                        cfg.customButtons.add(CustomButton.fromJson(item, i));
                    }
                }
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Could not parse horizon-touch.json; using defaults", e);
        }
        return cfg;
    }

    boolean save(Context context, String instanceFolder) {
        try {
            JSONObject o = new JSONObject();
            o.put("mode", mode);
            o.put("split_controls", splitControls);
            o.put("left_handed", leftHanded);
            o.put("swap_jump_sneak", swapJumpSneak);
            o.put("sprint_button", sprintButton);
            o.put("sprint_with_joystick", sprintWithJoystick);
            o.put("offhand_button", offhandButton);
            o.put("shield_button", shieldButton);
            JSONArray vis = new JSONArray();
            for (int i = 0; i < CONTROLS; i++) {
                vis.put(buttonVisibility[i]);
            }
            o.put("button_visibility", vis);
            JSONArray allLayouts = new JSONArray();
            for (int m = 0; m < 3; m++) {
                JSONArray row = new JSONArray();
                for (int c = 0; c < CONTROLS; c++) {
                    layouts[m][c].sanitize();
                    row.put(layouts[m][c].toJson());
                }
                allLayouts.put(row);
            }
            o.put("layouts", allLayouts);
            o.put("sensitivity", sensitivity);
            o.put("sensitivity_horizontal", sensitivityHorizontal);
            o.put("sensitivity_vertical", sensitivityVertical);
            o.put("sprint_toggle", sprintToggle);
            o.put("crosshair_gestures", crosshairGestures);
            o.put("attack_button_look", attackButtonLook);
            o.put("contextual_interact", contextualInteract);
            o.put("dynamic_joystick", dynamicJoystick);
            o.put("dynamic_area_x", dynamicAreaX);
            o.put("dynamic_area_y", dynamicAreaY);
            o.put("button_scale", buttonScale);
            o.put("circle_size", circleSize);
            o.put("button_style", buttonStyle);
            o.put("button_tint", buttonTint & 0x00FFFFFF);
            o.put("controls_hidden", controlsHidden);
            o.put("gyro", gyro);
            o.put("gyro_speed", gyroSpeed);
            o.put("rdc_fbar_visible", fBarVisible);
            o.put("rdc_restful_bar_visible", restfulBarVisible);
            o.put("rdc_pill_auto_dim", pillAutoDim);
            o.put("rdc_pill_x", pillX);
            o.put("rdc_pill_y", pillY);
            o.put("rdc_restful_x", restfulBarX);
            o.put("rdc_restful_y", restfulBarY);
            JSONArray custom = new JSONArray();
            for (int i = 0; i < customButtons.size() && i < MAX_CUSTOM; i++) {
                custom.put(customButtons.get(i).toJson());
            }
            o.put("custom_buttons", custom);

            byte[] bytes = o.toString(2).getBytes(StandardCharsets.UTF_8);
            File shared = new File(context.getFilesDir(), FILE_NAME);
            writeAtomic(shared, bytes);
            if (instanceFolder != null) {
                File gameDir = new File(instanceFolder, "game");
                gameDir.mkdirs();
                writeAtomic(new File(gameDir, FILE_NAME), bytes);
            }
            return true;
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Failed to save horizon-touch.json", e);
            return false;
        }
    }

    private static void writeAtomic(File target, byte[] bytes) throws IOException {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        Files.write(tmp.toPath(), bytes);
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
}
