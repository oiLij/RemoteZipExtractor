package com.lijesh.remotezip;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MultiSessionStore {
    private static final String PREFS_NAME = "remotezip_multi_sessions_v1";
    private static final String KEY_MULTI_SESSIONS = "multi_sessions_json";
    private static final String KEY_HAS_SEEN_WELCOME = "has_seen_welcome_v1";
    private static final int MAX_MULTI_SESSIONS = 25;

    private static final Pattern SHOW_SEASON_PATTERN = Pattern.compile(
            "(?i)([a-z0-9][a-z0-9 ._-]{1,42}?)[ ._-]*(?:s|season)[ ._-]*0?(\\d{1,2})\\b"
    );

    public static final String HEALTH_UNCHECKED = "UNCHECKED";
    public static final String HEALTH_OK = "OK";
    public static final String HEALTH_EXPIRED = "EXPIRED";
    public static final String HEALTH_FAILED = "FAILED";

    public static class LinkEntry {
        public String url;
        public String health;
        public int episodeCount;

        public LinkEntry(String url, String health, int episodeCount) {
            this.url = url;
            this.health = health != null ? health : HEALTH_UNCHECKED;
            this.episodeCount = episodeCount;
        }
    }

    public static class MultiSession {
        public String id;
        public String sessionName;
        public String baseDir;
        public List<LinkEntry> links;
        public int completedEpisodes;
        public int totalEpisodes;
        public long updatedAt;

        public MultiSession(String id, String sessionName, String baseDir,
                            List<LinkEntry> links, int completedEpisodes,
                            int totalEpisodes, long updatedAt) {
            this.id = id;
            this.sessionName = sessionName;
            this.baseDir = baseDir != null ? baseDir : "";
            this.links = links != null ? links : new ArrayList<>();
            this.completedEpisodes = completedEpisodes;
            this.totalEpisodes = totalEpisodes;
            this.updatedAt = updatedAt;
        }
    }

    public interface NameConfirmCallback {
        void onConfirmed(String confirmedName);
    }

    public interface LinkReplaceCallback {
        void onReplaced(String freshUrl);
    }

    public interface WelcomeActionCallback {
        void onOpenGuide();
        void onFinished();
    }

    private final SharedPreferences prefs;

    public MultiSessionStore(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean hasSeenWelcome() {
        return prefs.getBoolean(KEY_HAS_SEEN_WELCOME, false);
    }

    public void setHasSeenWelcome(boolean seen) {
        prefs.edit().putBoolean(KEY_HAS_SEEN_WELCOME, seen).apply();
    }

    public List<MultiSession> getMultiSessions() {
        String raw = prefs.getString(KEY_MULTI_SESSIONS, "[]");
        List<MultiSession> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                JSONArray linksArr = obj.optJSONArray("links");
                List<LinkEntry> links = new ArrayList<>();
                if (linksArr != null) {
                    for (int j = 0; j < linksArr.length(); j++) {
                        JSONObject lObj = linksArr.getJSONObject(j);
                        links.add(new LinkEntry(
                                lObj.optString("url", ""),
                                lObj.optString("health", HEALTH_UNCHECKED),
                                lObj.optInt("episodeCount", 0)
                        ));
                    }
                }
                list.add(new MultiSession(
                        obj.optString("id", UUID.randomUUID().toString()),
                        obj.optString("sessionName", "Merged Season"),
                        obj.optString("baseDir", ""),
                        links,
                        obj.optInt("completedEpisodes", 0),
                        obj.optInt("totalEpisodes", 0),
                        obj.optLong("updatedAt", 0L)
                ));
            }
        } catch (Exception ignored) {
        }
        Collections.sort(list, (a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return list;
    }

    public boolean isSessionNameTaken(String candidate, String excludeSessionId) {
        String clean = SettingsStore.sanitizeFolderName(candidate).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return false;
        for (MultiSession s : getMultiSessions()) {
            if (excludeSessionId != null && excludeSessionId.equals(s.id)) continue;
            String existing = SettingsStore.sanitizeFolderName(s.sessionName).toLowerCase(Locale.ROOT);
            if (existing.equals(clean)) return true;
        }
        return false;
    }

    public void saveMultiSession(MultiSession session) {
        String cleanName = SettingsStore.sanitizeFolderName(session.sessionName);
        if (cleanName.isEmpty()) cleanName = "Merged Season";
        session.sessionName = cleanName;
        session.updatedAt = System.currentTimeMillis();

        List<MultiSession> current = getMultiSessions();
        List<MultiSession> updated = new ArrayList<>();
        updated.add(session);
        for (MultiSession item : current) {
            if (!item.id.equals(session.id)) {
                updated.add(item);
            }
        }
        if (updated.size() > MAX_MULTI_SESSIONS) {
            updated = updated.subList(0, MAX_MULTI_SESSIONS);
        }
        persist(updated);
    }

    public void renameMultiSession(String sessionId, String newName) {
        String clean = SettingsStore.sanitizeFolderName(newName);
        if (clean.isEmpty()) return;
        List<MultiSession> current = getMultiSessions();
        for (MultiSession item : current) {
            if (item.id.equals(sessionId)) {
                item.sessionName = clean;
                item.updatedAt = System.currentTimeMillis();
                break;
            }
        }
        persist(current);
    }

    public void deleteMultiSession(String sessionId) {
        List<MultiSession> current = getMultiSessions();
        List<MultiSession> filtered = new ArrayList<>();
        for (MultiSession item : current) {
            if (!item.id.equals(sessionId)) {
                filtered.add(item);
            }
        }
        persist(filtered);
    }

    private void persist(List<MultiSession> sessions) {
        JSONArray arr = new JSONArray();
        try {
            for (MultiSession s : sessions) {
                JSONObject obj = new JSONObject();
                obj.put("id", s.id);
                obj.put("sessionName", s.sessionName);
                obj.put("baseDir", s.baseDir);
                obj.put("completedEpisodes", s.completedEpisodes);
                obj.put("totalEpisodes", s.totalEpisodes);
                obj.put("updatedAt", s.updatedAt);

                JSONArray linksArr = new JSONArray();
                for (LinkEntry l : s.links) {
                    JSONObject lObj = new JSONObject();
                    lObj.put("url", l.url);
                    lObj.put("health", l.health);
                    lObj.put("episodeCount", l.episodeCount);
                    linksArr.put(lObj);
                }
                obj.put("links", linksArr);
                arr.put(obj);
            }
        } catch (Exception ignored) {
        }
        prefs.edit().putString(KEY_MULTI_SESSIONS, arr.toString()).apply();
    }

    public static String detectSeasonName(List<String> urls) {
        if (urls == null || urls.isEmpty()) return "Season 01";
        String first = urls.get(0);
        try {
            Uri uri = Uri.parse(first);
            String lastSeg = uri.getLastPathSegment();
            if (lastSeg != null) {
                String decoded = URLDecoder.decode(lastSeg, StandardCharsets.UTF_8.name());
                if (decoded.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    decoded = decoded.substring(0, decoded.length() - 4);
                }
                String cleaned = decoded
                        .replaceAll("\\[[^\\]]*]", " ")
                        .replaceAll("\\([^)]*\\)", " ")
                        .replace('_', ' ')
                        .replace('.', ' ')
                        .replaceAll("\\s+", " ")
                        .trim();

                Matcher m = SHOW_SEASON_PATTERN.matcher(cleaned);
                if (m.find()) {
                    String rawShow = m.group(1) != null ? m.group(1).trim() : "";
                    String rawSeason = m.group(2) != null ? m.group(2) : "1";
                    if (rawSeason.length() == 1) rawSeason = "0" + rawSeason;
                    String titleShow = toTitleCase(rawShow);
                    if (!titleShow.isEmpty()) {
                        return SettingsStore.sanitizeFolderName(titleShow + " S" + rawSeason);
                    }
                }
                String fallback = SettingsStore.sanitizeFolderName(cleaned);
                if (!fallback.isEmpty()) {
                    return fallback.length() > 50 ? fallback.substring(0, 50).trim() : fallback;
                }
            }
        } catch (Exception ignored) {
        }
        return "Merged Season";
    }

    private static String toTitleCase(String input) {
        String[] parts = input.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0)));
            if (p.length() > 1) {
                sb.append(p.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.toString();
    }

    // =========================================================================
    // DIALOG 1: Confirm / Rename Season Name with Duplicate Guard
    // =========================================================================
    public void showConfirmSessionNameDialog(
            Context context,
            String title,
            String confirmButtonText,
            String initialDetectedName,
            String excludeSessionId,
            NameConfirmCallback callback
    ) {
        int pad = dp(context, 20);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(context, 12), pad, dp(context, 4));

        TextInputLayout til = new TextInputLayout(context);
        til.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        til.setBoxCornerRadii(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
        til.setHint("Detected name — rename as you wish");
        til.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);

        TextInputEditText input = new TextInputEditText(til.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setSingleLine(true);
        input.setText(initialDetectedName);
        til.addView(input);
        root.addView(til);

        TextView tvDuplicateErr = new TextView(context);
        tvDuplicateErr.setTextColor(Color.parseColor("#C62828"));
        tvDuplicateErr.setTextSize(12.5f);
        tvDuplicateErr.setTypeface(null, Typeface.BOLD);
        tvDuplicateErr.setPadding(0, dp(context, 6), 0, 0);
        tvDuplicateErr.setVisibility(View.GONE);
        root.addView(tvDuplicateErr);

        TextView tvHintBox = new TextView(context);
        tvHintBox.setText("Important: Do not give the exact same name to two different shows, or the same season number to two different seasons. Folders and episode progress are tracked by this name.");
        tvHintBox.setTextSize(12f);
        tvHintBox.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(context, 10));
        bg.setColor(Color.parseColor("#1A1976D2"));
        tvHintBox.setBackground(bg);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(context, 10);
        tvHintBox.setLayoutParams(hintLp);
        root.addView(tvHintBox);

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(root)
                .setNegativeButton("Cancel", null)
                .setPositiveButton(confirmButtonText, null)
                .create();

        dialog.setOnShowListener(d -> {
            android.widget.Button positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Runnable validate = () -> {
                String raw = input.getText() != null ? input.getText().toString() : "";
                String sanitized = SettingsStore.sanitizeFolderName(raw);
                if (sanitized.isEmpty()) {
                    til.setError("Name cannot be empty");
                    tvDuplicateErr.setVisibility(View.GONE);
                    positiveBtn.setEnabled(false);
                } else if (isSessionNameTaken(sanitized, excludeSessionId)) {
                    til.setError("Name already used");
                    tvDuplicateErr.setText("This name already exists in Multi Recent. Use a unique show or season name.");
                    tvDuplicateErr.setVisibility(View.VISIBLE);
                    positiveBtn.setEnabled(false);
                } else {
                    til.setError(null);
                    tvDuplicateErr.setVisibility(View.GONE);
                    positiveBtn.setEnabled(true);
                }
            };

            validate.run();
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) { validate.run(); }
            });

            positiveBtn.setOnClickListener(v -> {
                String raw = input.getText() != null ? input.getText().toString() : "";
                String sanitized = SettingsStore.sanitizeFolderName(raw);
                if (!sanitized.isEmpty() && !isSessionNameTaken(sanitized, excludeSessionId)) {
                    dialog.dismiss();
                    callback.onConfirmed(sanitized);
                }
            });
        });

        dialog.show();
    }

    // =========================================================================
    // DIALOG 2: Replace Expired / Broken Link inside Multi Session
    // =========================================================================
    public static void showReplaceSingleLinkDialog(
            Context context,
            int linkNumber,
            String oldUrl,
            LinkReplaceCallback callback
    ) {
        int pad = dp(context, 20);
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, dp(context, 12), pad, dp(context, 4));

        TextView tvOld = new TextView(context);
        tvOld.setText("Link #" + linkNumber + ": " + oldUrl);
        tvOld.setTextSize(12f);
        tvOld.setMaxLines(2);
        tvOld.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        tvOld.setAlpha(0.75f);
        tvOld.setPadding(0, 0, 0, dp(context, 10));
        root.addView(tvOld);

        TextInputLayout til = new TextInputLayout(context);
        til.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        til.setBoxCornerRadii(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12));
        til.setHint("Paste fresh mirror ZIP URL");
        til.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);

        TextInputEditText input = new TextInputEditText(til.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        til.addView(input);
        root.addView(til);

        MaterialButton btnPaste = new MaterialButton(
                context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnPaste.setText("Paste from Clipboard");
        btnPaste.setAllCaps(false);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(context, 8);
        btnPaste.setLayoutParams(btnLp);
        btnPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(context);
                if (t != null) input.setText(t.toString().trim());
            }
        });
        root.addView(btnPaste);

        new MaterialAlertDialogBuilder(context)
                .setTitle("Replace Link #" + linkNumber)
                .setMessage("Completed files stay safe. Unfinished episodes from this archive will resume with the new link.")
                .setView(root)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Update & Re-Inspect", (d, w) -> {
                    String fresh = input.getText() != null ? input.getText().toString().trim() : "";
                    if (fresh.startsWith("http://") || fresh.startsWith("https://")) {
                        callback.onReplaced(fresh);
                    }
                })
                .show();
    }

    // =========================================================================
    // DIALOG 3: First-Launch Welcome & Permissions Setup (with Skip)
    // =========================================================================
    public static class WelcomeDialogController {
        public final AlertDialog dialog;
        private final Runnable refreshStatusAction;

        WelcomeDialogController(AlertDialog dialog, Runnable refreshStatusAction) {
            this.dialog = dialog;
            this.refreshStatusAction = refreshStatusAction;
        }

        public void refreshPermissions() {
            if (dialog != null && dialog.isShowing() && refreshStatusAction != null) {
                refreshStatusAction.run();
            }
        }
    }

    @SuppressLint("BatteryLife")
    public static WelcomeDialogController showFirstLaunchWelcomeDialog(
            Activity activity,
            WelcomeActionCallback callback
    ) {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 16);
        container.setPadding(pad, dp(activity, 8), pad, dp(activity, 8));
        scroll.addView(container);

        // 1. Combined Single & Multi Mode Card (ONE card)
        MaterialCardView modeCard = createCard(activity, 0);
        LinearLayout modeBox = createCardInner(activity);
        TextView tvModeTitle = new TextView(activity);
        tvModeTitle.setText("Single Mode & Multi-Link Mode");
        tvModeTitle.setTextSize(15f);
        tvModeTitle.setTypeface(null, Typeface.BOLD);
        tvModeTitle.setTextColor(Color.parseColor("#1565C0"));
        modeBox.addView(tvModeTitle);

        TextView tvModeDesc = new TextView(activity);
        tvModeDesc.setText(
                "• Single Mode: Paste one ZIP URL to inspect and extract only the files you want without downloading the full archive.\n\n" +
                "• Multi-Link Mode: Paste 2 or more split ZIP URLs to merge an entire season into one sorted folder, keep separate Recent history, and swap expired mirror links anytime."
        );
        tvModeDesc.setTextSize(12.5f);
        tvModeDesc.setPadding(0, dp(activity, 6), 0, 0);
        modeBox.addView(tvModeDesc);
        modeCard.addView(modeBox);
        container.addView(modeCard);

        // 2. Unrestricted Battery Card
        MaterialCardView batteryCard = createCard(activity, dp(activity, 10));
        LinearLayout batteryBox = createCardInner(activity);
        TextView tvBatteryHeader = new TextView(activity);
        tvBatteryHeader.setTextSize(14f);
        tvBatteryHeader.setTypeface(null, Typeface.BOLD);
        batteryBox.addView(tvBatteryHeader);

        TextView tvBatteryDesc = new TextView(activity);
        tvBatteryDesc.setText("Prevents Android from pausing or killing background downloads when the screen turns off.");
        tvBatteryDesc.setTextSize(12f);
        tvBatteryDesc.setAlpha(0.8f);
        tvBatteryDesc.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        batteryBox.addView(tvBatteryDesc);

        MaterialButton btnBatteryFix = new MaterialButton(
                activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnBatteryFix.setText("Allow Unrestricted Battery");
        btnBatteryFix.setAllCaps(false);
        btnBatteryFix.setOnClickListener(v -> {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            } catch (Exception e) {
                activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            }
        });
        batteryBox.addView(btnBatteryFix);
        batteryCard.addView(batteryBox);
        container.addView(batteryCard);

        // 3. Manage All Files Card
        MaterialCardView filesCard = createCard(activity, dp(activity, 10));
        LinearLayout filesBox = createCardInner(activity);
        TextView tvFilesHeader = new TextView(activity);
        tvFilesHeader.setTextSize(14f);
        tvFilesHeader.setTypeface(null, Typeface.BOLD);
        filesBox.addView(tvFilesHeader);

        TextView tvFilesDesc = new TextView(activity);
        tvFilesDesc.setText("Needed to save, merge, and resume partial ZIP chunks directly in your chosen folders.");
        tvFilesDesc.setTextSize(12f);
        tvFilesDesc.setAlpha(0.8f);
        tvFilesDesc.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        filesBox.addView(tvFilesDesc);

        MaterialButton btnFilesFix = new MaterialButton(
                activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnFilesFix.setText("Allow Manage All Files");
        btnFilesFix.setAllCaps(false);
        btnFilesFix.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName()));
                    activity.startActivity(i);
                } catch (Exception e) {
                    activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                }
            }
        });
        filesBox.addView(btnFilesFix);
        filesCard.addView(filesBox);
        container.addView(filesCard);

        // 4. Notifications Card (Android 13+)
        MaterialCardView notifCard = createCard(activity, dp(activity, 10));
        LinearLayout notifBox = createCardInner(activity);
        TextView tvNotifHeader = new TextView(activity);
        tvNotifHeader.setTextSize(14f);
        tvNotifHeader.setTypeface(null, Typeface.BOLD);
        notifBox.addView(tvNotifHeader);

        TextView tvNotifDesc = new TextView(activity);
        tvNotifDesc.setText("Keeps foreground transfer service visible with live speed and MB/GB progress.");
        tvNotifDesc.setTextSize(12f);
        tvNotifDesc.setAlpha(0.8f);
        tvNotifDesc.setPadding(0, dp(activity, 4), 0, dp(activity, 6));
        notifBox.addView(tvNotifDesc);

        MaterialButton btnNotifFix = new MaterialButton(
                activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnNotifFix.setText("Allow Notifications");
        btnNotifFix.setAllCaps(false);
        btnNotifFix.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ActivityCompat.requestPermissions(activity,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, 102);
            }
        });
        notifBox.addView(btnNotifFix);
        notifCard.addView(notifBox);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            container.addView(notifCard);
        }

        // 5. Guide Location Note
        TextView tvGuideNote = new TextView(activity);
        tvGuideNote.setText("Full visual instructions and tips are available anytime in Settings → App Guide (or tap '?' in the top bar).");
        tvGuideNote.setTextSize(12f);
        tvGuideNote.setTypeface(null, Typeface.ITALIC);
        tvGuideNote.setPadding(dp(activity, 4), dp(activity, 12), dp(activity, 4), dp(activity, 4));
        container.addView(tvGuideNote);

        Runnable refreshStatuses = () -> {
            PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            boolean batteryOk = pm != null && pm.isIgnoringBatteryOptimizations(activity.getPackageName());
            tvBatteryHeader.setText(batteryOk
                    ? "Unrestricted Battery  ✓ Allowed"
                    : "Unrestricted Battery  • Recommended");
            tvBatteryHeader.setTextColor(batteryOk ? Color.parseColor("#2E7D32") : Color.parseColor("#EF6C00"));
            btnBatteryFix.setVisibility(batteryOk ? View.GONE : View.VISIBLE);

            boolean filesOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
            tvFilesHeader.setText(filesOk
                    ? "Manage All Files  ✓ Allowed"
                    : "Manage All Files  • Required");
            tvFilesHeader.setTextColor(filesOk ? Color.parseColor("#2E7D32") : Color.parseColor("#C62828"));
            btnFilesFix.setVisibility(filesOk ? View.GONE : View.VISIBLE);

            boolean notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    || ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            tvNotifHeader.setText(notifOk
                    ? "Download Notifications  ✓ Allowed"
                    : "Download Notifications  • Recommended");
            tvNotifHeader.setTextColor(notifOk ? Color.parseColor("#2E7D32") : Color.parseColor("#EF6C00"));
            btnNotifFix.setVisibility(notifOk ? View.GONE : View.VISIBLE);
        };
        refreshStatuses.run();

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle("Welcome to RemoteZipExtractor")
                .setView(scroll)
                .setNeutralButton("Skip", (d, w) -> callback.onFinished())
                .setNegativeButton("Open App Guide", (d, w) -> callback.onOpenGuide())
                .setPositiveButton("Get Started", (d, w) -> callback.onFinished())
                .create();
        dialog.show();
        return new WelcomeDialogController(dialog, refreshStatuses);
    }

    // =========================================================================
    // DIALOG 4: Visual App Guide (Settings -> App Guide & Top-Bar '?')
    // =========================================================================
    public static void showAppGuideDialog(Context context, Runnable onOpenSetupWizard) {
        ScrollView scroll = new ScrollView(context);
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(context, 16);
        container.setPadding(pad, dp(context, 8), pad, dp(context, 8));
        scroll.addView(container);

        addGuideSection(context, container,
                "1. SINGLE MODE (One ZIP Link)",
                "Extract Specific Episodes Without Full Download",
                new String[]{"[Single]", "→", "Paste URL", "→", "[Inspect]"},
                "1. Select [Single] at the top of the Browse tab.\n" +
                "2. Paste one HTTP/HTTPS ZIP link and tap [Inspect].\n" +
                "3. Tick only the episodes you need and tap [Download].",
                0
        );

        addGuideSection(context, container,
                "2. MULTI-LINK MODE (Merged Season)",
                "Combine Split Season ZIPs Into One Sorted List",
                new String[]{"[Multi]", "→", "2+ URLs", "→", "Name: Naruto S04"},
                "1. Switch to [Multi] mode.\n" +
                "2. Paste 2 or more split ZIP links (one per line; Paste appends new lines).\n" +
                "3. Tap [Inspect] and confirm or rename the detected season (e.g., Naruto S04).\n" +
                "4. All episodes merge and auto-sort into one clean list.",
                dp(context, 10)
        );

        addGuideSection(context, container,
                "3. SEASON NAMING RULE",
                "Keep Show & Season Folders Separate",
                new String[]{"Naruto S04", "≠", "Naruto S05"},
                "• Never give the exact same name to two different shows or two different seasons.\n" +
                "• Output folders and episode progress are tracked by this name.",
                dp(context, 10)
        );

        addGuideSection(context, container,
                "4. SPLIT RECENT & EXPIRED LINKS",
                "Resume Fast & Swap Broken Mirrors",
                new String[]{"[Recent]", "→", "Single | Multi", "→", "Tap Expired Link"},
                "• Tapping [Clear] or switching modes auto-saves your session to Recent.\n" +
                "• Open [Recent] and switch between [Single] and [Multi] tabs.\n" +
                "• Inside Multi Mode, tap any red [Expired] link row to paste a fresh mirror URL without losing completed episodes.",
                dp(context, 10)
        );

        addGuideSection(context, container,
                "5. BATTERY, FILES & WORKERS",
                "Prevent Background Stops",
                new String[]{"Unrestricted Battery", "+", "All Files", "+", "Workers"},
                "• Keep Battery set to Unrestricted and Allow Manage All Files enabled.\n" +
                "• Adjust Parallel Workers in Settings (3–4 workers works best on mobile hotspot).",
                dp(context, 10)
        );

        new MaterialAlertDialogBuilder(context)
                .setTitle("App Guide — Full Potential")
                .setView(scroll)
                .setNeutralButton("Permissions Setup", (d, w) -> {
                    if (onOpenSetupWizard != null) onOpenSetupWizard.run();
                })
                .setPositiveButton("Got It", null)
                .show();
    }

    private static void addGuideSection(
            Context context,
            LinearLayout parent,
            String badge,
            String title,
            String[] visualPills,
            String stepsText,
            int topMarginPx
    ) {
        MaterialCardView card = createCard(context, topMarginPx);
        LinearLayout inner = createCardInner(context);

        TextView tvBadge = new TextView(context);
        tvBadge.setText(badge);
        tvBadge.setTextSize(11f);
        tvBadge.setTypeface(null, Typeface.BOLD);
        tvBadge.setTextColor(Color.parseColor("#1565C0"));
        inner.addView(tvBadge);

        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setPadding(0, dp(context, 2), 0, dp(context, 6));
        inner.addView(tvTitle);

        // Mini visual UI diagram strip
        LinearLayout strip = new LinearLayout(context);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(dp(context, 8), dp(context, 7), dp(context, 8), dp(context, 7));
        GradientDrawable stripBg = new GradientDrawable();
        stripBg.setCornerRadius(dp(context, 8));
        stripBg.setColor(Color.parseColor("#14000000"));
        strip.setBackground(stripBg);

        for (int i = 0; i < visualPills.length; i++) {
            String token = visualPills[i];
            TextView pill = new TextView(context);
            pill.setText(token);
            pill.setTextSize(11f);
            if ("→".equals(token) || "+".equals(token) || "≠".equals(token)) {
                pill.setTypeface(null, Typeface.BOLD);
                pill.setPadding(dp(context, 5), 0, dp(context, 5), 0);
            } else {
                pill.setTypeface(null, Typeface.BOLD);
                pill.setTextColor(Color.WHITE);
                pill.setPadding(dp(context, 7), dp(context, 3), dp(context, 7), dp(context, 3));
                GradientDrawable pillBg = new GradientDrawable();
                pillBg.setCornerRadius(dp(context, 6));
                pillBg.setColor(token.contains("Expired")
                        ? Color.parseColor("#C62828")
                        : Color.parseColor("#1976D2"));
                pill.setBackground(pillBg);
            }
            strip.addView(pill);
        }
        inner.addView(strip);

        TextView tvSteps = new TextView(context);
        tvSteps.setText(stepsText);
        tvSteps.setTextSize(12.5f);
        tvSteps.setPadding(0, dp(context, 8), 0, 0);
        inner.addView(tvSteps);

        card.addView(inner);
        parent.addView(card);
    }

    private static MaterialCardView createCard(Context context, int topMarginPx) {
        MaterialCardView card = new MaterialCardView(context);
        card.setRadius(dp(context, 14));
        card.setCardElevation(0f);
        card.setStrokeWidth(dp(context, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMarginPx;
        card.setLayoutParams(lp);
        return card;
    }

    private static LinearLayout createCardInner(Context context) {
        LinearLayout inner = new LinearLayout(context);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        return inner;
    }

    private static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}
