package com.lijesh.remotezip;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity implements DownloadService.UiCallback {
    private static final Pattern URL_EXTRACT_PATTERN = Pattern.compile("https?://\\S+");

    private EditText etUrl, etSubfolder, etSearch;
    private Button btnPaste, btnClearUrl, btnHistory, btnPickFolder, btnInspect, btnSettings, btnBattery;
    private Button btnResumePrev, btnSelectUnfinished, btnSelectAll, btnSortOrder, btnStartDownload;
    private Button btnPauseResume, btnUpdateLink, btnStop, btnClearTemp;
    private TextView tvBasePath, tvFullDestPreview, tvArchiveInfo, tvSelectedSummary;
    private TextView tvDashSpeed, tvDashWorkers, tvDashFile, tvDashFileStats, tvDashSeasonStats, tvDashDest;
    private TextView tvPartialName, tvPartialStats, tvRecentEmpty;
    private ProgressBar pbInspect, pbFile, pbSeason, pbPartialFile;
    private MaterialCardView cardPartialFile, cardRecentFiles;
    private LinearLayout layoutRecentList;
    private View viewBrowseTab, viewDashboardTab, layoutBottomBar;
    private MaterialButtonToggleGroup toggleTabs;
    private ChipGroup chipGroupFilter;
    private RecyclerView rvEntries;

    private SettingsStore settingsStore;
    private MultiSessionStore multiSessionStore;
    private EntryAdapter adapter;
    private RemoteZipReader.ArchiveIndex currentIndex;
    private Set<String> previousSelectionIds;
    private String currentFilter = "all";
    private String searchQuery = "";
    private int currentSortMode = ZipEntryInfo.SORT_EPISODE;
    private boolean expiredPromptShown = false;

    // Multi-Mode & Split Recent State
    private boolean isMultiMode = false;
    private String activeMultiSessionId = null;
    private String activeMultiSessionName = "";
    private final List<MultiSessionStore.LinkEntry> activeMultiLinks = new ArrayList<>();
    private final Map<ZipEntryInfo, String> entrySourceUrlMap = new IdentityHashMap<>();
    private final ArrayDeque<MultiDownloadBatch> multiDownloadQueue = new ArrayDeque<>();
    private MultiSessionStore.WelcomeDialogController welcomeDialogController;

    // Programmatically injected Mode Toggle, Link Health Card, & Inline Multi Recent Card
    private MaterialButtonToggleGroup toggleExtractMode;
    private int btnModeSingleId;
    private int btnModeMultiId;
    private MaterialCardView cardMultiLinks;
    private LinearLayout layoutMultiLinksList;
    private MaterialCardView cardInlineMultiRecent;
    private LinearLayout layoutInlineMultiRecentList;

    private static class MultiDownloadBatch {
        final String url;
        final List<ZipEntryInfo> entries;

        MultiDownloadBatch(String url, List<ZipEntryInfo> entries) {
            this.url = url;
            this.entries = entries;
        }
    }

    private ActivityResultLauncher<Intent> folderPickerLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        settingsStore = new SettingsStore(this);
        multiSessionStore = new MultiSessionStore(this);
        registerFolderPicker();
        bindViews();
        injectModeAndMultiUi();
        applyEdgeToEdgeInsets();
        setupListeners();

        if (!multiSessionStore.hasSeenWelcome()) {
            showWelcomeOnboarding();
        } else {
            checkPermissions();
        }

        String savedUrl = settingsStore.getLastUrl();
        if (!savedUrl.isEmpty()) etUrl.setText(savedUrl);

        String lastSub = settingsStore.getLastFolder();
        if (!lastSub.isEmpty()) etSubfolder.setText(lastSub);

        refreshDestinationPreview();
        tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
        refreshHistoryCards();
        refreshInlineMultiRecentCard();

        boolean handledShare = handleIncomingIntent(getIntent());

        if (DownloadService.isRunning && DownloadService.lastState != null) {
            toggleTabs.check(R.id.btnTabDashboard);
            switchTab(false);
            onProgress(DownloadService.lastState);
        } else if (!handledShare) {
            toggleTabs.check(R.id.btnTabBrowse);
            switchTab(true);
            boolean hasStoragePerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                    || Environment.isExternalStorageManager();
            if (!savedUrl.isEmpty() && hasStoragePerm) {
                etUrl.post(this::inspectRemoteZip);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        DownloadService.setUiCallback(this);
        updateBatteryButtonVisibility();
        btnClearTemp.setEnabled(!DownloadService.isRunning);
        syncDashboardFromServiceState();
        refreshHistoryCards();
        refreshInlineMultiRecentCard();
        if (welcomeDialogController != null) {
            welcomeDialogController.refreshPermissions();
        }
    }

    private void syncDashboardFromServiceState() {
        ZipDownloadEngine.ProgressState s = DownloadService.lastState;
        if (s == null) return;

        if (DownloadService.isRunning) {
            onProgress(s);
            return;
        }

        String statusUpper = s.status != null ? s.status.toUpperCase(Locale.ROOT) : "";
        boolean looksCompleted = s.totalFiles > 0
                && (s.verifiedCount >= s.totalFiles
                || statusUpper.contains("COMPLET")
                || statusUpper.contains("VERIFIED")
                || statusUpper.contains("DONE"));

        if (looksCompleted) {
            applyCompletedDashboardUi(s.totalFiles);
            updateSelectedSummary();
            return;
        }
        if (statusUpper.contains("CANCEL") || statusUpper.contains("STOP")) {
            tvDashSpeed.setText("Stopped (chunks saved for resume)");
            tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
            btnPauseResume.setText("Pause");
            btnClearTemp.setEnabled(true);
            return;
        }
        if (statusUpper.contains("ERROR") || statusUpper.contains("FAIL")) {
            String cleanErr = s.status != null
               ? s.status.replaceFirst("(?i)^(error\\s*:\\s*)+", "")
               : "Unknown error";
            tvDashSpeed.setText("Error: " + cleanErr);
            tvDashWorkers.setText("Tap Update Expired Link if URL expired");
            btnClearTemp.setEnabled(true);
            return;
        }

        // Fallback if service ended while paused and lastState stayed on a mid-transfer snapshot
        if (DownloadService.pendingDestDir != null
                && DownloadService.pendingEntries != null
                && !DownloadService.pendingEntries.isEmpty()) {
            final File destDir = DownloadService.pendingDestDir;
            final List<ZipEntryInfo> entries = new ArrayList<>(DownloadService.pendingEntries);
            new Thread(() -> {
                int validCount = 0;
                for (ZipEntryInfo e : entries) {
                    File target = new File(destDir, e.baseName);
                    if (SettingsStore.isValidFile(target, e)) {
                        validCount++;
                    }
                }
                final int finalValid = validCount;
                final int finalTotal = entries.size();
                runOnUiThread(() -> {
                    if (DownloadService.isRunning) return;
                    if (finalValid >= finalTotal && finalTotal > 0) {
                        applyCompletedDashboardUi(finalTotal);
                    } else {
                        tvDashSpeed.setText("Idle (transfer ended)");
                        tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
                        btnPauseResume.setText("Pause");
                        btnClearTemp.setEnabled(true);
                    }
                    refreshHistoryCards();
                    updateSelectedSummary();
                });
            }).start();
        } else {
            tvDashSpeed.setText("Idle");
            tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
            btnPauseResume.setText("Pause");
            btnClearTemp.setEnabled(true);
        }
    }

    private void applyCompletedDashboardUi(int totalVerified) {
        tvDashSpeed.setText("COMPLETED ✓ (" + totalVerified + " file(s) verified)");
        tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
        pbFile.setProgress(100);
        pbSeason.setProgress(100);
        tvDashFile.setText("All " + totalVerified + " file(s) verified");
        tvDashFileStats.setText("CRC32 verified ✓");
        ZipDownloadEngine.ProgressState s = DownloadService.lastState;
        if (s != null && s.seasonTotalBytes > 0) {
            String totalStr = EntryAdapter.formatBytes(s.seasonTotalBytes);
            tvDashSeasonStats.setText(String.format(Locale.US,
                    "Verified: %d/%d • Total: %s / %s (100%%)",
                    totalVerified, totalVerified, totalStr, totalStr));
        } else {
            tvDashSeasonStats.setText(String.format(Locale.US,
                    "Verified: %d/%d (100%%)", totalVerified, totalVerified));
        }
        btnPauseResume.setText("Pause");
        btnClearTemp.setEnabled(true);
    }

    @Override
    protected void onPause() {
        super.onPause();
        DownloadService.setUiCallback(null);
    }

    private void showWelcomeOnboarding() {
        welcomeDialogController = MultiSessionStore.showFirstLaunchWelcomeDialog(
                this,
                new MultiSessionStore.WelcomeActionCallback() {
                    @Override
                    public void onOpenGuide() {
                        multiSessionStore.setHasSeenWelcome(true);
                        welcomeDialogController = null;
                        MultiSessionStore.showAppGuideDialog(MainActivity.this, MainActivity.this::showWelcomeOnboarding);
                    }

                    @Override
                    public void onFinished() {
                        multiSessionStore.setHasSeenWelcome(true);
                        welcomeDialogController = null;
                    }
                }
        );
    }

    private void injectModeAndMultiUi() {
        // 1. Add '?' App Guide button next to Settings in Top Bar
        if (btnSettings != null && btnSettings.getParent() instanceof ViewGroup) {
            ViewGroup topActions = (ViewGroup) btnSettings.getParent();
            int settingsIdx = topActions.indexOfChild(btnSettings);
            MaterialButton btnGuide = new MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            btnGuide.setText("?");
            btnGuide.setTextSize(14f);
            btnGuide.setTypeface(null, Typeface.BOLD);
            btnGuide.setMinWidth(dpToPx(40));
            btnGuide.setMinimumWidth(dpToPx(40));
            btnGuide.setPadding(dpToPx(8), 0, dpToPx(8), 0);
            btnGuide.setContentDescription("App Guide");
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            gLp.rightMargin = dpToPx(6);
            btnGuide.setLayoutParams(gLp);
            btnGuide.setOnClickListener(v ->
                    MultiSessionStore.showAppGuideDialog(this, this::showWelcomeOnboarding));
            topActions.addView(btnGuide, Math.max(0, settingsIdx));
        }

        // 2. Inject Single / Multi-Link Mode Switcher & Link Health Card around etUrl
        ViewGroup urlContainer = findContainerContaining(etUrl);
        if (urlContainer != null) {
            int urlBlockIndex = findDirectChildIndexContaining(urlContainer, etUrl);

            toggleExtractMode = new MaterialButtonToggleGroup(this);
            toggleExtractMode.setSingleSelection(true);
            toggleExtractMode.setSelectionRequired(true);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.bottomMargin = dpToPx(8);
            toggleExtractMode.setLayoutParams(tLp);

            MaterialButton btnSingle = new MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            btnModeSingleId = View.generateViewId();
            btnSingle.setId(btnModeSingleId);
            btnSingle.setText("Single ZIP");
            btnSingle.setAllCaps(false);
            btnSingle.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            MaterialButton btnMulti = new MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            btnModeMultiId = View.generateViewId();
            btnMulti.setId(btnModeMultiId);
            btnMulti.setText("Multi-Link");
            btnMulti.setAllCaps(false);
            btnMulti.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            toggleExtractMode.addView(btnSingle);
            toggleExtractMode.addView(btnMulti);
            toggleExtractMode.check(btnModeSingleId);

            urlContainer.addView(toggleExtractMode, Math.max(0, urlBlockIndex));

            // Multi-Link Per-URL Health Card (shown in Multi Mode when links are loaded)
            cardMultiLinks = new MaterialCardView(this);
            cardMultiLinks.setRadius(dpToPx(12));
            cardMultiLinks.setCardElevation(0f);
            cardMultiLinks.setStrokeWidth(dpToPx(1));
            cardMultiLinks.setVisibility(View.GONE);
            LinearLayout.LayoutParams mCardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mCardLp.topMargin = dpToPx(8);
            cardMultiLinks.setLayoutParams(mCardLp);

            LinearLayout mInner = new LinearLayout(this);
            mInner.setOrientation(LinearLayout.VERTICAL);
            mInner.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10));

            TextView tvLinksHeader = new TextView(this);
            tvLinksHeader.setText("Multi-Link Status (Tap any link to replace if expired)");
            tvLinksHeader.setTextSize(12f);
            tvLinksHeader.setTypeface(null, Typeface.BOLD);
            tvLinksHeader.setPadding(0, 0, 0, dpToPx(6));
            mInner.addView(tvLinksHeader);

            layoutMultiLinksList = new LinearLayout(this);
            layoutMultiLinksList.setOrientation(LinearLayout.VERTICAL);
            mInner.addView(layoutMultiLinksList);

            cardMultiLinks.addView(mInner);
            int insertAfterUrlIdx = findDirectChildIndexContaining(urlContainer, btnInspect);
            if (insertAfterUrlIdx < 0) insertAfterUrlIdx = urlContainer.getChildCount() - 1;
            urlContainer.addView(cardMultiLinks, insertAfterUrlIdx + 1);

            // Inline Multi Recent Card (shown in Multi Mode so saved seasons are immediately accessible)
            cardInlineMultiRecent = new MaterialCardView(this);
            cardInlineMultiRecent.setRadius(dpToPx(12));
            cardInlineMultiRecent.setCardElevation(0f);
            cardInlineMultiRecent.setStrokeWidth(dpToPx(1));
            cardInlineMultiRecent.setVisibility(View.GONE);
            LinearLayout.LayoutParams rCardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rCardLp.topMargin = dpToPx(8);
            cardInlineMultiRecent.setLayoutParams(rCardLp);

            LinearLayout rInner = new LinearLayout(this);
            rInner.setOrientation(LinearLayout.VERTICAL);
            rInner.setPadding(dpToPx(12), dpToPx(10), dpToPx(12), dpToPx(10));

            TextView tvInlineHeader = new TextView(this);
            tvInlineHeader.setText("Recent Multi Seasons (Separate History)");
            tvInlineHeader.setTextSize(12.5f);
            tvInlineHeader.setTypeface(null, Typeface.BOLD);
            tvInlineHeader.setPadding(0, 0, 0, dpToPx(6));
            rInner.addView(tvInlineHeader);

            layoutInlineMultiRecentList = new LinearLayout(this);
            layoutInlineMultiRecentList.setOrientation(LinearLayout.VERTICAL);
            rInner.addView(layoutInlineMultiRecentList);

            cardInlineMultiRecent.addView(rInner);
            urlContainer.addView(cardInlineMultiRecent, insertAfterUrlIdx + 2);

            toggleExtractMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
                if (!isChecked) return;
                boolean targetMulti = (checkedId == btnModeMultiId);
                if (targetMulti != isMultiMode) {
                    switchExtractionMode(targetMulti);
                }
            });
        }
    }

    private ViewGroup findContainerContaining(View target) {
        if (target == null) return null;
        View current = target;
        while (current.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) current.getParent();
            if (parent instanceof LinearLayout && ((LinearLayout) parent).getOrientation() == LinearLayout.VERTICAL && parent.getId() != R.id.rootLayout) {
                if (parent.getChildCount() >= 3) {
                    return parent;
                }
            }
            current = parent;
        }
        return (target.getParent() instanceof ViewGroup) ? (ViewGroup) target.getParent() : null;
    }

    private int findDirectChildIndexContaining(ViewGroup parent, View target) {
        if (parent == null || target == null) return -1;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child == target || isDescendant(child, target)) {
                return i;
            }
        }
        return -1;
    }

    private boolean isDescendant(View root, View target) {
        if (root == target) return true;
        if (!(root instanceof ViewGroup)) return false;
        ViewGroup vg = (ViewGroup) root;
        for (int i = 0; i < vg.getChildCount(); i++) {
            if (isDescendant(vg.getChildAt(i), target)) return true;
        }
        return false;
    }

    private void switchExtractionMode(boolean enableMulti) {
        // Save active session to its respective Recent store before switching
        saveActiveSessionToRecent();

        isMultiMode = enableMulti;
        clearWorkspaceState(false);

        if (isMultiMode) {
            etUrl.setSingleLine(false);
            etUrl.setMinLines(3);
            etUrl.setMaxLines(6);
            etUrl.setGravity(Gravity.TOP | Gravity.START);
            etUrl.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    | InputType.TYPE_TEXT_VARIATION_URI);
            etUrl.setHint("Paste 2 or more split ZIP URLs (one per line)");
            btnInspect.setText("Inspect All");
            refreshMultiLinksCard();
            refreshInlineMultiRecentCard();
        } else {
            etUrl.setSingleLine(true);
            etUrl.setMinLines(1);
            etUrl.setMaxLines(1);
            etUrl.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            etUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            etUrl.setHint("Paste direct ZIP URL");
            btnInspect.setText("Inspect");
            if (cardMultiLinks != null) cardMultiLinks.setVisibility(View.GONE);
            if (cardInlineMultiRecent != null) cardInlineMultiRecent.setVisibility(View.GONE);
        }
    }

    private void saveActiveSessionToRecent() {
        if (!isMultiMode) {
            String url = etUrl.getText().toString().trim();
            if (currentIndex != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                String subFolder = etSubfolder.getText().toString().trim();
                File destDir = settingsStore.resolveOutputDir(subFolder);
                String sessionLabel = !subFolder.isEmpty() ? subFolder : destDir.getName();
                settingsStore.addSavedSession(
                        sessionLabel,
                        url,
                        settingsStore.getBaseDir().getAbsolutePath(),
                        subFolder,
                        currentIndex.archiveSize,
                        currentIndex.entries.size(),
                        currentIndex.fingerprint
                );
            }
        } else {
            if (!activeMultiLinks.isEmpty()) {
                String id = (activeMultiSessionId != null)
                        ? activeMultiSessionId
                        : UUID.randomUUID().toString();
                activeMultiSessionId = id;
                String name = !activeMultiSessionName.isEmpty()
                        ? activeMultiSessionName
                        : (!etSubfolder.getText().toString().trim().isEmpty()
                            ? etSubfolder.getText().toString().trim()
                            : MultiSessionStore.detectSeasonName(extractUrlsFromList(activeMultiLinks)));
                int done = 0;
                int total = 0;
                if (currentIndex != null) {
                    total = currentIndex.entries.size();
                    for (ZipEntryInfo e : currentIndex.entries) {
                        if (isAlreadyDone(e)) done++;
                    }
                }
                multiSessionStore.saveMultiSession(new MultiSessionStore.MultiSession(
                        id,
                        name,
                        settingsStore.getBaseDir().getAbsolutePath(),
                        new ArrayList<>(activeMultiLinks),
                        done,
                        total,
                        System.currentTimeMillis()
                ));
                refreshInlineMultiRecentCard();
            }
        }
    }

    private void clearWorkspaceState(boolean clearUrlText) {
        if (clearUrlText) {
            etUrl.setText("");
        }
        etSubfolder.setText("");
        currentIndex = null;
        previousSelectionIds = null;
        activeMultiSessionId = null;
        activeMultiSessionName = "";
        activeMultiLinks.clear();
        entrySourceUrlMap.clear();
        adapter.setItems(new ArrayList<>());
        tvArchiveInfo.setText("");
        tvSelectedSummary.setText("0 selected\n0 B");
        View cardSel = findViewById(R.id.cardSelection);
        if (cardSel != null) cardSel.setVisibility(View.GONE);
        layoutBottomBar.setVisibility(View.GONE);
        refreshDestinationPreview();
        refreshMultiLinksCard();
        refreshInlineMultiRecentCard();
    }

    private List<String> extractUrlsFromText(String rawText) {
        List<String> urls = new ArrayList<>();
        if (rawText == null || rawText.trim().isEmpty()) return urls;
        Matcher m = URL_EXTRACT_PATTERN.matcher(rawText);
        while (m.find()) {
            String u = m.group(0).trim();
            if (!urls.contains(u)) {
                urls.add(u);
            }
        }
        return urls;
    }

    private List<String> extractUrlsFromList(List<MultiSessionStore.LinkEntry> entries) {
        List<String> urls = new ArrayList<>();
        for (MultiSessionStore.LinkEntry e : entries) {
            urls.add(e.url);
        }
        return urls;
    }

    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null) {
                List<String> sharedUrls = extractUrlsFromText(shared);
                if (!sharedUrls.isEmpty()) {
                    toggleTabs.check(R.id.btnTabBrowse);
                    switchTab(true);
                    if (sharedUrls.size() > 1) {
                        if (!isMultiMode && toggleExtractMode != null) {
                            toggleExtractMode.check(btnModeMultiId);
                        }
                        etUrl.setText(TextUtils.join("\n", sharedUrls));
                        inspectRemoteZip();
                    } else {
                        if (isMultiMode && toggleExtractMode != null) {
                            toggleExtractMode.check(btnModeSingleId);
                        }
                        String extractedUrl = sharedUrls.get(0);
                        etUrl.setText(extractedUrl);
                        etSubfolder.setText("");
                        autoSuggestSubfolderFromUrl(extractedUrl);
                        inspectRemoteZip();
                    }
                    return true;
                }
            }
        }
        return false;
    }

    private void registerFolderPicker() {
        folderPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                        Uri treeUri = result.getData().getData();
                        if (treeUri != null) {
                            File picked = treeUriToFile(treeUri);
                            if (picked != null) {
                                settingsStore.saveBaseDir(picked);
                                refreshDestinationPreview();
                                Toast.makeText(this, "Base folder updated", Toast.LENGTH_SHORT).show();
                            } else {
                                Toast.makeText(this, "Could not resolve folder path", Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                }
        );
    }

    private File treeUriToFile(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId.startsWith("primary:")) {
                String rel = docId.substring("primary:".length());
                File root = Environment.getExternalStorageDirectory();
                return rel.isEmpty() ? root : new File(root, rel);
            }
            int colon = docId.indexOf(':');
            if (colon > 0) {
                String volume = docId.substring(0, colon);
                String rel = docId.substring(colon + 1);
                File volRoot = new File("/storage/" + volume);
                if (volRoot.exists()) {
                    return rel.isEmpty() ? volRoot : new File(volRoot, rel);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void applyEdgeToEdgeInsets() {
        View root = findViewById(R.id.rootLayout);
        View topBar = findViewById(R.id.layoutTopBar);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            topBar.setPadding(
                    topBar.getPaddingLeft(),
                    bars.top + dpToPx(8),
                    topBar.getPaddingRight(),
                    topBar.getPaddingBottom()
            );
            layoutBottomBar.setPadding(
                    layoutBottomBar.getPaddingLeft(),
                    layoutBottomBar.getPaddingTop(),
                    layoutBottomBar.getPaddingRight(),
                    bars.bottom + dpToPx(10)
            );
            viewDashboardTab.setPadding(
                    viewDashboardTab.getPaddingLeft(),
                    viewDashboardTab.getPaddingTop(),
                    viewDashboardTab.getPaddingRight(),
                    bars.bottom + dpToPx(16)
            );
            return WindowInsetsCompat.CONSUMED;
        });
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void bindViews() {
        etUrl = findViewById(R.id.etUrl);
        etSubfolder = findViewById(R.id.etSubfolder);
        etSearch = findViewById(R.id.etSearch);
        btnPaste = findViewById(R.id.btnPaste);
        btnClearUrl = findViewById(R.id.btnClearUrl);
        btnHistory = findViewById(R.id.btnHistory);
        btnPickFolder = findViewById(R.id.btnPickFolder);
        btnInspect = findViewById(R.id.btnInspect);
        btnSettings = findViewById(R.id.btnSettings);
        btnBattery = findViewById(R.id.btnBattery);

        btnResumePrev = findViewById(R.id.btnResumePrev);
        btnSelectUnfinished = findViewById(R.id.btnSelectUnfinished);
        btnSelectAll = findViewById(R.id.btnSelectAll);
        btnSortOrder = findViewById(R.id.btnSortOrder);
        btnStartDownload = findViewById(R.id.btnStartDownload);

        btnPauseResume = findViewById(R.id.btnPauseResume);
        btnUpdateLink = findViewById(R.id.btnUpdateLink);
        btnStop = findViewById(R.id.btnStop);
        btnClearTemp = findViewById(R.id.btnClearTemp);

        tvBasePath = findViewById(R.id.tvBasePath);
        tvFullDestPreview = findViewById(R.id.tvFullDestPreview);
        tvArchiveInfo = findViewById(R.id.tvArchiveInfo);
        tvSelectedSummary = findViewById(R.id.tvSelectedSummary);

        tvDashSpeed = findViewById(R.id.tvDashSpeed);
        tvDashWorkers = findViewById(R.id.tvDashWorkers);
        tvDashFile = findViewById(R.id.tvDashFile);
        tvDashFileStats = findViewById(R.id.tvDashFileStats);
        tvDashSeasonStats = findViewById(R.id.tvDashSeasonStats);
        tvDashDest = findViewById(R.id.tvDashDest);

        cardPartialFile = findViewById(R.id.cardPartialFile);
        tvPartialName = findViewById(R.id.tvPartialName);
        pbPartialFile = findViewById(R.id.pbPartialFile);
        tvPartialStats = findViewById(R.id.tvPartialStats);

        cardRecentFiles = findViewById(R.id.cardRecentFiles);
        layoutRecentList = findViewById(R.id.layoutRecentList);
        tvRecentEmpty = findViewById(R.id.tvRecentEmpty);

        pbInspect = findViewById(R.id.pbInspect);
        pbFile = findViewById(R.id.pbFile);
        pbSeason = findViewById(R.id.pbSeason);

        viewBrowseTab = findViewById(R.id.viewBrowseTab);
        viewDashboardTab = findViewById(R.id.viewDashboardTab);
        layoutBottomBar = findViewById(R.id.layoutBottomBar);
        toggleTabs = findViewById(R.id.toggleTabs);
        chipGroupFilter = findViewById(R.id.chipGroupFilter);
        rvEntries = findViewById(R.id.rvEntries);

        adapter = new EntryAdapter(this::updateSelectedSummary);
        rvEntries.setLayoutManager(new LinearLayoutManager(this));
        rvEntries.setAdapter(adapter);
    }

    private void setupListeners() {
        toggleTabs.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            switchTab(checkedId == R.id.btnTabBrowse);
        });

        btnSettings.setOnClickListener(v -> showSettingsDialog());
        btnHistory.setOnClickListener(v -> showSavedSessionsDialog(isMultiMode));

        btnPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData data = cm.getPrimaryClip();
                if (data != null && data.getItemCount() > 0) {
                    CharSequence text = data.getItemAt(0).coerceToText(this);
                    if (text != null) {
                        String pasted = text.toString().trim();
                        if (isMultiMode) {
                            String existing = etUrl.getText().toString().trim();
                            if (existing.isEmpty()) {
                                etUrl.setText(pasted);
                            } else if (!existing.contains(pasted)) {
                                etUrl.setText(existing + "\n" + pasted);
                            }
                            etUrl.setSelection(etUrl.getText().length());
                        } else {
                            etUrl.setText(pasted);
                            autoSuggestSubfolderFromUrl(pasted);
                        }
                    }
                }
            }
        });

        // Clear current screen AND save active session into its respective Recent list
        btnClearUrl.setOnClickListener(v -> {
            boolean hadSession = currentIndex != null || !activeMultiLinks.isEmpty();
            saveActiveSessionToRecent();
            clearWorkspaceState(true);
            etUrl.requestFocus();
            if (hadSession) {
                Toast.makeText(this,
                        isMultiMode ? "Saved to Multi Recent & cleared" : "Saved to Single Recent & cleared",
                        Toast.LENGTH_SHORT).show();
            }
        });

        btnPickFolder.setOnClickListener(v -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            folderPickerLauncher.launch(intent);
        });

        etSubfolder.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                refreshDestinationPreview();
            }
        });

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                searchQuery = s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }
        });

        btnBattery.setOnClickListener(v -> {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        });

        btnInspect.setOnClickListener(v -> {
            if (isMultiMode) {
                startMultiLinkInspectionFlow();
            } else {
                inspectRemoteZip();
            }
        });

        chipGroupFilter.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) return;
            int id = checkedIds.get(0);
            if (id == R.id.chipVideo) currentFilter = "video";
            else if (id == R.id.chipAudio) currentFilter = "audio";
            else if (id == R.id.chipImages) currentFilter = "images";
            else if (id == R.id.chipDocs) currentFilter = "docs_subtitles";
            else if (id == R.id.chipSupported) currentFilter = "supported";
            else currentFilter = "all";
            applyFilter();
        });

        btnSortOrder.setOnClickListener(v -> {
            currentSortMode = (currentSortMode + 1) % ZipEntryInfo.SORT_MODE_COUNT;
            btnSortOrder.setText(ZipEntryInfo.getSortLabel(currentSortMode));
            applyFilter();
        });

        btnResumePrev.setOnClickListener(v -> {
            if (currentIndex == null || previousSelectionIds == null) return;
            for (ZipEntryInfo e : currentIndex.entries) {
                e.selected = previousSelectionIds.contains(e.entryKey) && !isAlreadyDone(e);
            }
            adapter.notifyDataSetChanged();
            updateSelectedSummary();
        });

        btnSelectUnfinished.setOnClickListener(v -> {
            List<ZipEntryInfo> visible = adapter.getDisplayed();
            for (ZipEntryInfo e : visible) {
                e.selected = !isAlreadyDone(e);
            }
            adapter.notifyDataSetChanged();
            updateSelectedSummary();
        });

        btnSelectAll.setOnClickListener(v -> {
            List<ZipEntryInfo> visible = adapter.getDisplayed();
            boolean anyUnchecked = false;
            for (ZipEntryInfo e : visible) {
                if (!e.selected) {
                    anyUnchecked = true;
                    break;
                }
            }
            for (ZipEntryInfo e : visible) e.selected = anyUnchecked;
            adapter.notifyDataSetChanged();
            updateSelectedSummary();
        });

        btnStartDownload.setOnClickListener(v -> checkStorageAndStartDownload());

        btnPauseResume.setOnClickListener(v -> {
            Intent i = new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_TOGGLE_PAUSE);
            startService(i);
        });

        btnUpdateLink.setOnClickListener(v -> showUpdateLinkDialog(false));

        btnStop.setOnClickListener(v -> {
            multiDownloadQueue.clear();
            Intent i = new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_STOP);
            startService(i);
        });

        btnClearTemp.setOnClickListener(v -> promptClearTempChunks());
    }

    private static boolean isAlreadyDone(ZipEntryInfo e) {
        return e.localStatus.startsWith("COMPLETED") || e.localStatus.startsWith("WATCHED");
    }

    // =========================================================================
    // MULTI-LINK INSPECTION, AUTO-NAMING, & LINK HEALTH
    // =========================================================================
    private void startMultiLinkInspectionFlow() {
        List<String> parsedUrls = extractUrlsFromText(etUrl.getText().toString());
        if (parsedUrls.isEmpty()) {
            Toast.makeText(this, "Paste at least one http/https ZIP URL", Toast.LENGTH_SHORT).show();
            return;
        }

        // If already named (e.g. reopened from Multi Recent), inspect directly
        if (activeMultiSessionId != null && !activeMultiSessionName.isEmpty()) {
            syncActiveLinksWithUrls(parsedUrls);
            etSubfolder.setText(activeMultiSessionName);
            inspectMultiLinks(activeMultiSessionName);
            return;
        }

        String suggested = !etSubfolder.getText().toString().trim().isEmpty()
                ? SettingsStore.sanitizeFolderName(etSubfolder.getText().toString().trim())
                : MultiSessionStore.detectSeasonName(parsedUrls);

        multiSessionStore.showConfirmSessionNameDialog(
                this,
                "Confirm Season / Session Name",
                "Save & Inspect",
                suggested,
                null,
                confirmedName -> {
                    activeMultiSessionId = UUID.randomUUID().toString();
                    activeMultiSessionName = confirmedName;
                    etSubfolder.setText(confirmedName);
                    syncActiveLinksWithUrls(parsedUrls);
                    inspectMultiLinks(confirmedName);
                }
        );
    }

    private void syncActiveLinksWithUrls(List<String> urls) {
        Map<String, MultiSessionStore.LinkEntry> oldByUrl = new LinkedHashMap<>();
        for (MultiSessionStore.LinkEntry entry : activeMultiLinks) {
            oldByUrl.put(entry.url, entry);
        }
        activeMultiLinks.clear();
        for (String u : urls) {
            MultiSessionStore.LinkEntry existing = oldByUrl.get(u);
            if (existing != null) {
                activeMultiLinks.add(existing);
            } else {
                activeMultiLinks.add(new MultiSessionStore.LinkEntry(u, MultiSessionStore.HEALTH_UNCHECKED, 0));
            }
        }
        refreshMultiLinksCard();
    }

    private void inspectMultiLinks(String sessionName) {
        if (activeMultiLinks.isEmpty()) return;
        settingsStore.saveLastFolder(sessionName);
        File destDir = settingsStore.resolveOutputDir(sessionName);
        long defaultChunkSize = settingsStore.getChunkSizeBytes();

        pbInspect.setVisibility(View.VISIBLE);
        btnInspect.setEnabled(false);
        tvArchiveInfo.setText("Inspecting " + activeMultiLinks.size() + " ZIP link(s) and merging episodes...");

        final List<MultiSessionStore.LinkEntry> snapshot = new ArrayList<>(activeMultiLinks);

        new Thread(() -> {
            RemoteZipReader reader = new RemoteZipReader();
            RemoteZipReader.ArchiveIndex baseIndex = null;
            List<ZipEntryInfo> mergedEntries = new ArrayList<>();
            Map<ZipEntryInfo, String> localSourceMap = new IdentityHashMap<>();
            long totalSize = 0L;
            int okLinks = 0;
            int failedLinks = 0;

            for (MultiSessionStore.LinkEntry linkEntry : snapshot) {
                try {
                    RemoteZipReader.ArchiveIndex idx = reader.readIndex(linkEntry.url);
                    if (baseIndex == null) {
                        baseIndex = idx;
                    }
                    totalSize += idx.archiveSize;
                    linkEntry.health = MultiSessionStore.HEALTH_OK;
                    linkEntry.episodeCount = idx.entries.size();
                    okLinks++;

                    for (ZipEntryInfo item : idx.entries) {
                        mergedEntries.add(item);
                        localSourceMap.put(item, linkEntry.url);
                    }
                } catch (Exception ex) {
                    failedLinks++;
                    String msg = ex.getMessage() != null ? ex.getMessage() : "";
                    if (msg.contains("HTTP 401") || msg.contains("HTTP 403") || msg.contains("HTTP 410")) {
                        linkEntry.health = MultiSessionStore.HEALTH_EXPIRED;
                    } else {
                        linkEntry.health = MultiSessionStore.HEALTH_FAILED;
                    }
                    linkEntry.episodeCount = 0;
                }
            }

            if (baseIndex == null || mergedEntries.isEmpty()) {
                final int finalFailed = failedLinks;
                runOnUiThread(() -> {
                    pbInspect.setVisibility(View.GONE);
                    btnInspect.setEnabled(true);
                    activeMultiLinks.clear();
                    activeMultiLinks.addAll(snapshot);
                    refreshMultiLinksCard();
                    saveActiveSessionToRecent();
                    tvArchiveInfo.setText("Could not inspect links (" + finalFailed + " failed/expired). Tap any red link above to replace.");
                });
                return;
            }

            // Deduplicate identical filenames across split ZIP mirrors if any
            List<ZipEntryInfo> uniqueMerged = new ArrayList<>();
            Set<String> seenNames = new HashSet<>();
            for (ZipEntryInfo e : mergedEntries) {
                String key = e.baseName.toLowerCase(Locale.ROOT);
                if (!seenNames.contains(key)) {
                    seenNames.add(key);
                    uniqueMerged.add(e);
                }
            }

            baseIndex.entries.clear();
            baseIndex.entries.addAll(uniqueMerged);

            Set<String> completedHistoryNames = new HashSet<>();
            for (ZipEntryInfo item : baseIndex.entries) {
                File target = new File(destDir, item.baseName);
                if (SettingsStore.isValidFile(target, item)) {
                    completedHistoryNames.add(item.baseName.toLowerCase(Locale.ROOT));
                }
            }
            SettingsStore.scanLocalStatus(destDir, baseIndex.entries, defaultChunkSize, completedHistoryNames);

            currentSortMode = ZipEntryInfo.SORT_EPISODE;
            List<ZipEntryInfo> sorted = new ArrayList<>(baseIndex.entries);
            Collections.sort(sorted, ZipEntryInfo.getComparator(ZipEntryInfo.SORT_EPISODE));

            int doneCount = 0;
            int lastDoneIdx = -1;
            String lastDoneName = "";
            boolean anyCompletedOrPartial = false;

            for (int i = 0; i < sorted.size(); i++) {
                ZipEntryInfo item = sorted.get(i);
                item.selected = false;
                if (isAlreadyDone(item)) {
                    doneCount++;
                    anyCompletedOrPartial = true;
                    lastDoneIdx = i;
                    lastDoneName = item.baseName;
                } else if (item.localStatus.startsWith("PARTIAL")) {
                    anyCompletedOrPartial = true;
                    item.selected = true;
                }
            }

            ZipEntryInfo nextUpEntry = null;
            int searchStart = (lastDoneIdx >= 0) ? (lastDoneIdx + 1) : 0;
            for (int i = searchStart; i < sorted.size(); i++) {
                if ("NOT STARTED".equals(sorted.get(i).localStatus)) {
                    nextUpEntry = sorted.get(i);
                    break;
                }
            }
            if (nextUpEntry != null && anyCompletedOrPartial) {
                nextUpEntry.selected = true;
            }

            final RemoteZipReader.ArchiveIndex finalIndex = baseIndex;
            final long finalTotalSize = totalSize;
            final int finalOk = okLinks;
            final int finalFailed = failedLinks;
            final int finalDone = doneCount;
            final boolean showUnfinished = anyCompletedOrPartial;
            final String finalLastDone = lastDoneName;
            final String finalNextUp = nextUpEntry != null ? nextUpEntry.baseName : "";

            runOnUiThread(() -> {
                pbInspect.setVisibility(View.GONE);
                btnInspect.setEnabled(true);
                currentIndex = finalIndex;
                previousSelectionIds = Collections.emptySet();
                entrySourceUrlMap.clear();
                entrySourceUrlMap.putAll(localSourceMap);

                activeMultiLinks.clear();
                activeMultiLinks.addAll(snapshot);
                refreshMultiLinksCard();

                if (activeMultiSessionId == null) {
                    activeMultiSessionId = UUID.randomUUID().toString();
                }
                multiSessionStore.saveMultiSession(new MultiSessionStore.MultiSession(
                        activeMultiSessionId,
                        sessionName,
                        settingsStore.getBaseDir().getAbsolutePath(),
                        new ArrayList<>(activeMultiLinks),
                        finalDone,
                        finalIndex.entries.size(),
                        System.currentTimeMillis()
                ));
                refreshInlineMultiRecentCard();

                btnSortOrder.setText(ZipEntryInfo.getSortLabel(currentSortMode));
                StringBuilder info = new StringBuilder();
                info.append(String.format(Locale.US,
                        "%s • %s • %d merged file(s) (%d/%d links OK)",
                        sessionName,
                        EntryAdapter.formatBytes(finalTotalSize),
                        finalIndex.entries.size(),
                        finalOk,
                        finalOk + finalFailed));
                if (!finalLastDone.isEmpty() || !finalNextUp.isEmpty()) {
                    info.append("\n");
                    if (!finalLastDone.isEmpty()) info.append("Last done: ").append(finalLastDone);
                    if (!finalNextUp.isEmpty()) {
                        if (!finalLastDone.isEmpty()) info.append("  •  ");
                        info.append("Next up: ").append(finalNextUp);
                    }
                }
                tvArchiveInfo.setText(info.toString());

                btnResumePrev.setVisibility(View.GONE);
                btnSelectUnfinished.setVisibility(showUnfinished ? View.VISIBLE : View.GONE);
                findViewById(R.id.cardSelection).setVisibility(View.VISIBLE);
                if (toggleTabs.getCheckedButtonId() == R.id.btnTabBrowse) {
                    layoutBottomBar.setVisibility(View.VISIBLE);
                }
                applyFilter();
                updateSelectedSummary();
            });
        }).start();
    }

    private void refreshMultiLinksCard() {
        if (cardMultiLinks == null || layoutMultiLinksList == null) return;
        if (!isMultiMode || activeMultiLinks.isEmpty()) {
            cardMultiLinks.setVisibility(View.GONE);
            return;
        }
        cardMultiLinks.setVisibility(View.VISIBLE);
        layoutMultiLinksList.removeAllViews();

        for (int i = 0; i < activeMultiLinks.size(); i++) {
            final int index = i;
            final MultiSessionStore.LinkEntry entry = activeMultiLinks.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dpToPx(6), dpToPx(6), dpToPx(6), dpToPx(6));
            row.setClickable(true);
            row.setFocusable(true);

            TextView tvUrlPart = new TextView(this);
            tvUrlPart.setText("#" + (i + 1) + "  " + entry.url);
            tvUrlPart.setTextSize(12f);
            tvUrlPart.setSingleLine(true);
            tvUrlPart.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tvUrlPart.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(tvUrlPart);

            TextView tvBadge = new TextView(this);
            tvBadge.setTextSize(11f);
            tvBadge.setTypeface(null, Typeface.BOLD);
            tvBadge.setPadding(dpToPx(8), dpToPx(2), dpToPx(4), dpToPx(2));

            if (MultiSessionStore.HEALTH_OK.equals(entry.health)) {
                tvBadge.setText("OK (" + entry.episodeCount + " eps)");
                tvBadge.setTextColor(Color.parseColor("#2E7D32"));
            } else if (MultiSessionStore.HEALTH_EXPIRED.equals(entry.health)) {
                tvBadge.setText("EXPIRED • Tap to fix");
                tvBadge.setTextColor(Color.parseColor("#C62828"));
            } else if (MultiSessionStore.HEALTH_FAILED.equals(entry.health)) {
                tvBadge.setText("FAILED • Tap to fix");
                tvBadge.setTextColor(Color.parseColor("#C62828"));
            } else {
                tvBadge.setText("Ready");
                tvBadge.setTextColor(Color.parseColor("#546E7A"));
            }
            row.addView(tvBadge);

            row.setOnClickListener(v ->
                    MultiSessionStore.showReplaceSingleLinkDialog(this, index + 1, entry.url, freshUrl -> {
                        activeMultiLinks.set(index,
                                new MultiSessionStore.LinkEntry(freshUrl, MultiSessionStore.HEALTH_UNCHECKED, 0));
                        etUrl.setText(TextUtils.join("\n", extractUrlsFromList(activeMultiLinks)));
                        refreshMultiLinksCard();
                        String folderName = !activeMultiSessionName.isEmpty()
                                ? activeMultiSessionName
                                : etSubfolder.getText().toString().trim();
                        inspectMultiLinks(folderName);
                    })
            );

            layoutMultiLinksList.addView(row);
        }
    }

    private void refreshInlineMultiRecentCard() {
        if (cardInlineMultiRecent == null || layoutInlineMultiRecentList == null) return;
        if (!isMultiMode || currentIndex != null) {
            cardInlineMultiRecent.setVisibility(View.GONE);
            return;
        }
        List<MultiSessionStore.MultiSession> sessions = multiSessionStore.getMultiSessions();
        cardInlineMultiRecent.setVisibility(View.VISIBLE);
        layoutInlineMultiRecentList.removeAllViews();

        if (sessions.isEmpty()) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("No saved Multi seasons yet. Paste 2+ split ZIP links above and tap Inspect All.");
            tvEmpty.setTextSize(12f);
            tvEmpty.setAlpha(0.75f);
            layoutInlineMultiRecentList.addView(tvEmpty);
            return;
        }

        int limit = Math.min(4, sessions.size());
        for (int i = 0; i < limit; i++) {
            final MultiSessionStore.MultiSession s = sessions.get(i);
            layoutInlineMultiRecentList.addView(buildMultiSessionItemView(s, i > 0, null));
        }
    }

    private View buildMultiSessionItemView(
            MultiSessionStore.MultiSession s,
            boolean addTopMargin,
            AlertDialog parentDialogToDismiss
    ) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dpToPx(12));
        card.setCardElevation(0f);
        card.setStrokeWidth(dpToPx(1));
        card.setClickable(true);
        card.setFocusable(true);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (addTopMargin) cardLp.topMargin = dpToPx(8);
        card.setLayoutParams(cardLp);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.HORIZONTAL);
        inner.setGravity(Gravity.CENTER_VERTICAL);
        inner.setPadding(dpToPx(12), dpToPx(10), dpToPx(6), dpToPx(10));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(this);
        tvTitle.setText(s.sessionName);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(tvTitle);

        int expiredCount = 0;
        for (MultiSessionStore.LinkEntry l : s.links) {
            if (MultiSessionStore.HEALTH_EXPIRED.equals(l.health)
                    || MultiSessionStore.HEALTH_FAILED.equals(l.health)) {
                expiredCount++;
            }
        }
        String meta = String.format(Locale.US, "%d link(s) • %d/%d episodes done",
                s.links.size(), s.completedEpisodes, s.totalEpisodes);
        if (expiredCount > 0) {
            meta += "  •  " + expiredCount + " link expired";
        }

        TextView tvMeta = new TextView(this);
        tvMeta.setText(meta);
        tvMeta.setTextSize(12f);
        tvMeta.setTextColor(expiredCount > 0 ? Color.parseColor("#C62828") : Color.parseColor("#546E7A"));
        tvMeta.setPadding(0, dpToPx(2), 0, 0);
        textCol.addView(tvMeta);

        inner.addView(textCol);

        MaterialButton btnMenu = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnMenu.setText("⋮");
        btnMenu.setTextSize(15f);
        btnMenu.setMinWidth(dpToPx(36));
        btnMenu.setMinimumWidth(dpToPx(36));
        btnMenu.setPadding(dpToPx(6), 0, dpToPx(6), 0);
        btnMenu.setOnClickListener(v -> {
            PopupMenu popup = new PopupMenu(this, v);
            popup.getMenu().add(0, 1, 0, "Rename Season");
            popup.getMenu().add(0, 2, 1, "Remove from Recent");
            popup.setOnMenuItemClickListener(menuItem -> {
                if (menuItem.getItemId() == 1) {
                    multiSessionStore.showConfirmSessionNameDialog(
                            this,
                            "Rename Saved Season",
                            "Rename",
                            s.sessionName,
                            s.id,
                            newName -> {
                                multiSessionStore.renameMultiSession(s.id, newName);
                                if (s.id.equals(activeMultiSessionId)) {
                                    activeMultiSessionName = newName;
                                    etSubfolder.setText(newName);
                                }
                                refreshInlineMultiRecentCard();
                                if (parentDialogToDismiss != null && parentDialogToDismiss.isShowing()) {
                                    parentDialogToDismiss.dismiss();
                                    showSavedSessionsDialog(true);
                                }
                            }
                    );
                    return true;
                } else if (menuItem.getItemId() == 2) {
                    multiSessionStore.deleteMultiSession(s.id);
                    refreshInlineMultiRecentCard();
                    if (parentDialogToDismiss != null && parentDialogToDismiss.isShowing()) {
                        parentDialogToDismiss.dismiss();
                        showSavedSessionsDialog(true);
                    }
                    return true;
                }
                return false;
            });
            popup.show();
        });
        inner.addView(btnMenu);

        card.addView(inner);
        card.setOnClickListener(v -> {
            if (parentDialogToDismiss != null && parentDialogToDismiss.isShowing()) {
                parentDialogToDismiss.dismiss();
            }
            openMultiSession(s);
        });
        return card;
    }

    private void openMultiSession(MultiSessionStore.MultiSession session) {
        if (!isMultiMode && toggleExtractMode != null) {
            toggleExtractMode.check(btnModeMultiId);
        }
        if (!session.baseDir.isEmpty()) {
            settingsStore.saveBaseDir(new File(session.baseDir));
        }
        activeMultiSessionId = session.id;
        activeMultiSessionName = session.sessionName;
        activeMultiLinks.clear();
        activeMultiLinks.addAll(session.links);

        etSubfolder.setText(session.sessionName);
        etUrl.setText(TextUtils.join("\n", extractUrlsFromList(session.links)));
        toggleTabs.check(R.id.btnTabBrowse);
        switchTab(true);
        refreshDestinationPreview();
        refreshMultiLinksCard();
        inspectMultiLinks(session.sessionName);
    }

    // =========================================================================
    // SPLIT RECENT SESSIONS DIALOG (Single Tab | Multi Tab)
    // =========================================================================
    private void showSavedSessionsDialog(boolean startOnMultiTab) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(16);
        root.setPadding(pad, dpToPx(10), pad, dpToPx(4));

        MaterialButtonToggleGroup tabToggle = new MaterialButtonToggleGroup(this);
        tabToggle.setSingleSelection(true);
        tabToggle.setSelectionRequired(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = dpToPx(10);
        tabToggle.setLayoutParams(tLp);

        List<SettingsStore.SavedSession> singleSessions = settingsStore.getSavedSessions();
        List<MultiSessionStore.MultiSession> multiSessions = multiSessionStore.getMultiSessions();

        MaterialButton btnTabSingle = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        int tabSingleId = View.generateViewId();
        btnTabSingle.setId(tabSingleId);
        btnTabSingle.setText("Single (" + singleSessions.size() + ")");
        btnTabSingle.setAllCaps(false);
        btnTabSingle.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        MaterialButton btnTabMulti = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        int tabMultiId = View.generateViewId();
        btnTabMulti.setId(tabMultiId);
        btnTabMulti.setText("Multi (" + multiSessions.size() + ")");
        btnTabMulti.setAllCaps(false);
        btnTabMulti.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tabToggle.addView(btnTabSingle);
        tabToggle.addView(btnTabMulti);
        root.addView(tabToggle);

        ScrollView scroll = new ScrollView(this);
        LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        root.addView(scroll);

        final AlertDialog[] dialogHolder = new AlertDialog[1];

        Runnable renderSingle = () -> {
            listContainer.removeAllViews();
            List<SettingsStore.SavedSession> list = settingsStore.getSavedSessions();
            if (list.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("No Single ZIP archives saved yet.");
                empty.setAlpha(0.75f);
                empty.setPadding(0, dpToPx(12), 0, dpToPx(12));
                listContainer.addView(empty);
                return;
            }
            for (int i = 0; i < list.size(); i++) {
                final int idx = i;
                final SettingsStore.SavedSession s = list.get(i);

                MaterialCardView card = new MaterialCardView(this);
                card.setRadius(dpToPx(14));
                card.setCardElevation(0f);
                card.setStrokeWidth(dpToPx(1));
                card.setClickable(true);
                card.setFocusable(true);
                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) cardLp.topMargin = dpToPx(10);
                card.setLayoutParams(cardLp);

                LinearLayout inner = new LinearLayout(this);
                inner.setOrientation(LinearLayout.VERTICAL);
                inner.setPadding(dpToPx(14), dpToPx(12), dpToPx(10), dpToPx(12));

                LinearLayout topRow = new LinearLayout(this);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setGravity(Gravity.CENTER_VERTICAL);

                TextView tvTitle = new TextView(this);
                String folderTitle = s.subFolder.isEmpty() ? s.title : s.subFolder;
                tvTitle.setText(folderTitle);
                tvTitle.setTextSize(15f);
                tvTitle.setTypeface(null, Typeface.BOLD);
                tvTitle.setSingleLine(true);
                tvTitle.setEllipsize(TextUtils.TruncateAt.END);
                tvTitle.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                topRow.addView(tvTitle);

                MaterialButton btnRemove = new MaterialButton(
                        this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                btnRemove.setText("✕");
                btnRemove.setTextSize(12f);
                btnRemove.setMinWidth(dpToPx(36));
                btnRemove.setMinimumWidth(dpToPx(36));
                btnRemove.setPadding(dpToPx(6), 0, dpToPx(6), 0);
                btnRemove.setOnClickListener(v -> {
                    settingsStore.removeSavedSession(idx);
                    if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                    showSavedSessionsDialog(false);
                });
                topRow.addView(btnRemove);
                inner.addView(topRow);

                TextView tvMeta = new TextView(this);
                tvMeta.setText(String.format(Locale.US, "%s • %d file(s)",
                        EntryAdapter.formatBytes(s.archiveSize), s.fileCount));
                tvMeta.setTextSize(12.5f);
                tvMeta.setAlpha(0.8f);
                tvMeta.setPadding(0, dpToPx(2), 0, 0);
                inner.addView(tvMeta);

                if (!s.partialName.isEmpty()) {
                    TextView tvPartial = new TextView(this);
                    tvPartial.setText(String.format(Locale.US, "● Partial (%d%%): %s",
                            s.partialPct, s.partialName));
                    tvPartial.setTextColor(Color.parseColor("#EF6C00"));
                    tvPartial.setTextSize(12f);
                    tvPartial.setTypeface(null, Typeface.BOLD);
                    tvPartial.setSingleLine(true);
                    tvPartial.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    tvPartial.setPadding(0, dpToPx(5), 0, 0);
                    inner.addView(tvPartial);
                }

                if (!s.lastCompletedName.isEmpty()) {
                    TextView tvLast = new TextView(this);
                    tvLast.setText("✓ Last done: " + s.lastCompletedName);
                    tvLast.setTextColor(Color.parseColor("#2E7D32"));
                    tvLast.setTextSize(12f);
                    tvLast.setSingleLine(true);
                    tvLast.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    tvLast.setPadding(0, dpToPx(3), 0, 0);
                    inner.addView(tvLast);
                } else if (s.partialName.isEmpty()) {
                    TextView tvNone = new TextView(this);
                    tvNone.setText("Tap to inspect & select next episodes");
                    tvNone.setTextSize(11.5f);
                    tvNone.setAlpha(0.65f);
                    tvNone.setPadding(0, dpToPx(4), 0, 0);
                    inner.addView(tvNone);
                }

                card.addView(inner);
                card.setOnClickListener(v -> {
                    if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                    if (isMultiMode && toggleExtractMode != null) {
                        toggleExtractMode.check(btnModeSingleId);
                    }
                    if (!s.baseDir.isEmpty()) {
                        settingsStore.saveBaseDir(new File(s.baseDir));
                    }
                    etSubfolder.setText(s.subFolder);
                    etUrl.setText(s.url);
                    if (!s.fingerprint.isEmpty()) {
                        settingsStore.saveCurrentFingerprint(s.fingerprint);
                    }
                    toggleTabs.check(R.id.btnTabBrowse);
                    switchTab(true);
                    refreshDestinationPreview();
                    inspectRemoteZip();
                });
                listContainer.addView(card);
            }
        };

        Runnable renderMulti = () -> {
            listContainer.removeAllViews();
            List<MultiSessionStore.MultiSession> list = multiSessionStore.getMultiSessions();
            if (list.isEmpty()) {
                TextView empty = new TextView(this);
                empty.setText("No Multi-Link seasons saved yet. Switch to Multi-Link mode and paste 2+ ZIP URLs.");
                empty.setAlpha(0.75f);
                empty.setPadding(0, dpToPx(12), 0, dpToPx(12));
                listContainer.addView(empty);
                return;
            }
            for (int i = 0; i < list.size(); i++) {
                listContainer.addView(buildMultiSessionItemView(list.get(i), i > 0, dialogHolder[0]));
            }
        };

        tabToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) return;
            if (checkedId == tabMultiId) {
                renderMulti.run();
            } else {
                renderSingle.run();
            }
        });

        dialogHolder[0] = new MaterialAlertDialogBuilder(this)
                .setTitle("Recent Sessions")
                .setView(root)
                .setNeutralButton("Clear Single", (d, w) -> {
                    settingsStore.clearSavedSessions();
                    Toast.makeText(this, "Single ZIP history cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .create();

        if (startOnMultiTab) {
            tabToggle.check(tabMultiId);
            renderMulti.run();
        } else {
            tabToggle.check(tabSingleId);
            renderSingle.run();
        }
        dialogHolder[0].show();
    }

    private void showSettingsDialog() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(22);
        root.setPadding(pad, dpToPx(14), pad, dpToPx(6));
        scroll.addView(root);

        TextView tvW = new TextView(this);
        tvW.setText("Parallel Workers (1–12):");
        tvW.setTextSize(14f);
        tvW.setTypeface(null, Typeface.BOLD);
        root.addView(tvW);

        final int[] workers = { settingsStore.getWorkers() };

        LinearLayout stepperRow = new LinearLayout(this);
        stepperRow.setOrientation(LinearLayout.HORIZONTAL);
        stepperRow.setGravity(Gravity.CENTER);
        stepperRow.setPadding(0, dpToPx(10), 0, dpToPx(14));

        MaterialButton btnMinus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnMinus.setText("−");
        btnMinus.setTextSize(18f);
        btnMinus.setMinWidth(dpToPx(54));
        btnMinus.setEnabled(workers[0] > 1);

        TextView tvCount = new TextView(this);
        tvCount.setText(String.valueOf(workers[0]));
        tvCount.setTextSize(22f);
        tvCount.setTypeface(null, Typeface.BOLD);
        tvCount.setGravity(Gravity.CENTER);
        tvCount.setMinWidth(dpToPx(72));

        MaterialButton btnPlus = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnPlus.setText("+");
        btnPlus.setTextSize(18f);
        btnPlus.setMinWidth(dpToPx(54));
        btnPlus.setEnabled(workers[0] < 12);

        btnMinus.setOnClickListener(v -> {
            if (workers[0] > 1) {
                workers[0]--;
                tvCount.setText(String.valueOf(workers[0]));
                btnMinus.setEnabled(workers[0] > 1);
                btnPlus.setEnabled(workers[0] < 12);
            }
        });

        btnPlus.setOnClickListener(v -> {
            if (workers[0] < 12) {
                workers[0]++;
                tvCount.setText(String.valueOf(workers[0]));
                btnMinus.setEnabled(workers[0] > 1);
                btnPlus.setEnabled(workers[0] < 12);
            }
        });

        stepperRow.addView(btnMinus);
        stepperRow.addView(tvCount);
        stepperRow.addView(btnPlus);
        root.addView(stepperRow);

        TextView tvC = new TextView(this);
        tvC.setText("Chunk Size (new downloads):");
        tvC.setTextSize(14f);
        tvC.setTypeface(null, Typeface.BOLD);
        tvC.setPadding(0, dpToPx(4), 0, dpToPx(4));
        root.addView(tvC);

        RadioGroup rg = new RadioGroup(this);
        int[] sizes = {16, 32, 64, 128};
        int currentMb = settingsStore.getChunkSizeMb();
        for (int mb : sizes) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(mb);
            rb.setText(mb == 64 ? "64 MB (Default)" : mb + " MB");
            rg.addView(rb);
            if (mb == currentMb) {
                rg.check(rb.getId());
            }
        }
        root.addView(rg);

        // App Guide & Permissions Setup buttons inside Settings
        MaterialButton btnOpenGuide = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnOpenGuide.setText("App Guide (How to Use Single & Multi Mode)");
        btnOpenGuide.setAllCaps(false);
        LinearLayout.LayoutParams guideLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        guideLp.topMargin = dpToPx(14);
        btnOpenGuide.setLayoutParams(guideLp);
        btnOpenGuide.setOnClickListener(v ->
                MultiSessionStore.showAppGuideDialog(this, this::showWelcomeOnboarding));
        root.addView(btnOpenGuide);

        MaterialButton btnOpenPermissions = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        btnOpenPermissions.setText("Permissions & Welcome Setup");
        btnOpenPermissions.setAllCaps(false);
        LinearLayout.LayoutParams permLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        permLp.topMargin = dpToPx(6);
        btnOpenPermissions.setLayoutParams(permLp);
        btnOpenPermissions.setOnClickListener(v -> showWelcomeOnboarding());
        root.addView(btnOpenPermissions);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Engine Settings & Guide")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    int chosenWorkers = workers[0];
                    int chosenMb = 64;
                    int checkedId = rg.getCheckedRadioButtonId();
                    View checkedView = rg.findViewById(checkedId);
                    if (checkedView != null && checkedView.getTag() instanceof Integer) {
                        chosenMb = (Integer) checkedView.getTag();
                    }
                    settingsStore.saveWorkers(chosenWorkers);
                    settingsStore.saveChunkSizeMb(chosenMb);
                    if (!DownloadService.isRunning) {
                        tvDashWorkers.setText("Workers: 0/" + chosenWorkers);
                    }
                    Toast.makeText(this,
                            "Saved: " + chosenWorkers + " workers • " + chosenMb + " MB chunks",
                            Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void refreshHistoryCards() {
        SettingsStore.PartialItem partial = null;
        if (DownloadService.isRunning && DownloadService.lastState != null) {
            ZipDownloadEngine.ProgressState s = DownloadService.lastState;
            if (s.currentFilename != null && s.currentBytes > 0 && s.currentBytes < s.currentTotalBytes) {
                String folder = DownloadService.pendingDestDir != null ? DownloadService.pendingDestDir.getName() : "";
                partial = new SettingsStore.PartialItem(s.currentFilename, s.currentBytes, s.currentTotalBytes, folder);
            }
        } else {
            partial = settingsStore.getPartialFile();
        }

        ViewGroup.MarginLayoutParams recentLp = (ViewGroup.MarginLayoutParams) cardRecentFiles.getLayoutParams();
        if (partial != null) {
            cardPartialFile.setVisibility(View.VISIBLE);
            int pct = partial.totalBytes > 0
                    ? (int) Math.min(100, (partial.savedBytes * 100L) / partial.totalBytes) : 0;
            tvPartialName.setText(partial.name);
            pbPartialFile.setProgress(pct);
            String folderTag = !partial.folder.isEmpty() ? " • " + partial.folder : "";
            tvPartialStats.setText(String.format(Locale.US,
                    "%s / %s (%d%% saved)%s",
                    EntryAdapter.formatBytes(partial.savedBytes),
                    EntryAdapter.formatBytes(partial.totalBytes),
                    pct, folderTag));
            recentLp.topMargin = dpToPx(18);
        } else {
            cardPartialFile.setVisibility(View.GONE);
            recentLp.topMargin = dpToPx(12);
        }
        cardRecentFiles.setLayoutParams(recentLp);

        List<SettingsStore.RecentItem> recents = settingsStore.getRecentCompleted();
        layoutRecentList.removeAllViews();
        if (recents.isEmpty()) {
            tvRecentEmpty.setVisibility(View.VISIBLE);
        } else {
            tvRecentEmpty.setVisibility(View.GONE);
            for (int i = 0; i < recents.size(); i++) {
                SettingsStore.RecentItem item = recents.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, i == 0 ? 0 : dpToPx(8), 0, 0);

                TextView tvName = new TextView(this);
                tvName.setText("✓ " + item.name);
                tvName.setTextSize(13f);
                tvName.setTypeface(null, Typeface.BOLD);
                tvName.setSingleLine(true);
                tvName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(tvName);

                TextView tvMeta = new TextView(this);
                String folderPart = !item.folder.isEmpty() ? " • " + item.folder : "";
                tvMeta.setText(EntryAdapter.formatBytes(item.size) + folderPart);
                tvMeta.setTextSize(11.5f);
                tvMeta.setAlpha(0.75f);
                row.addView(tvMeta);

                layoutRecentList.addView(row);
            }
        }
    }

    private void promptClearTempChunks() {
        if (DownloadService.isRunning) {
            Toast.makeText(this, "Stop active download before clearing temp chunks", Toast.LENGTH_SHORT).show();
            return;
        }
        String subFolder = etSubfolder.getText().toString().trim();
        File destDir = settingsStore.resolveOutputDir(subFolder);
        File tempRoot = new File(destDir, "Temporary Downloads");
        if (!tempRoot.exists() || !tempRoot.isDirectory()) {
            settingsStore.clearPartialFile();
            refreshHistoryCards();
            Toast.makeText(this, "No temporary chunks found in output folder", Toast.LENGTH_SHORT).show();
            return;
        }
        long tempBytes = calculateDirSize(tempRoot);
        if (tempBytes <= 0) {
            deleteRecursive(tempRoot);
            settingsStore.clearPartialFile();
            refreshHistoryCards();
            Toast.makeText(this, "Empty temp folder cleaned", Toast.LENGTH_SHORT).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Clear Temporary Chunks?")
                .setMessage(String.format(Locale.US,
                        "Delete %s of incomplete .part/.tmp chunks in:\n%s\n\nCompleted files will NOT be touched.",
                        EntryAdapter.formatBytes(tempBytes), tempRoot.getAbsolutePath()))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete Chunks", (d, w) -> {
                    deleteRecursive(tempRoot);
                    settingsStore.clearPartialFile();
                    refreshHistoryCards();
                    if (currentIndex != null) {
                        Set<String> hist = settingsStore.getArchiveHistory(currentIndex.fingerprint).completedBaseNames;
                        SettingsStore.scanLocalStatus(destDir, currentIndex.entries, settingsStore.getChunkSizeBytes(), hist);
                        adapter.notifyDataSetChanged();
                    }
                    Toast.makeText(this, "Reclaimed " + EntryAdapter.formatBytes(tempBytes), Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private static long calculateDirSize(File dir) {
        if (dir == null || !dir.exists()) return 0;
        if (dir.isFile()) return dir.length();
        long sum = 0;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) sum += calculateDirSize(c);
        }
        return sum;
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        file.delete();
    }

    private void switchTab(boolean showBrowse) {
        viewBrowseTab.setVisibility(showBrowse ? View.VISIBLE : View.GONE);
        layoutBottomBar.setVisibility(showBrowse && currentIndex != null ? View.VISIBLE : View.GONE);
        viewDashboardTab.setVisibility(showBrowse ? View.GONE : View.VISIBLE);
        if (!showBrowse) {
            refreshHistoryCards();
        }
    }

    private void refreshDestinationPreview() {
        File base = settingsStore.getBaseDir();
        String sub = etSubfolder.getText().toString().trim();
        File resolved = settingsStore.resolveOutputDir(sub);
        tvBasePath.setText(base.getAbsolutePath());
        tvFullDestPreview.setText("Save to: " + resolved.getAbsolutePath());
    }

    private void autoSuggestSubfolderFromUrl(String url) {
        if (!etSubfolder.getText().toString().trim().isEmpty()) return;
        try {
            Uri uri = Uri.parse(url);
            String lastSeg = uri.getLastPathSegment();
            if (lastSeg != null) {
                String decoded = URLDecoder.decode(lastSeg, StandardCharsets.UTF_8.name());
                if (decoded.toLowerCase(Locale.ROOT).endsWith(".zip")) {
                    decoded = decoded.substring(0, decoded.length() - 4);
                }
                String clean = SettingsStore.sanitizeFolderName(decoded);
                if (!clean.isEmpty() && clean.length() <= 60) {
                    etSubfolder.setText(clean);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void showUpdateLinkDialog(boolean autoInspectAfter) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(20);
        box.setPadding(pad, dpToPx(12), pad, dpToPx(4));

        TextInputLayout til = new TextInputLayout(this);
        til.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        til.setBoxCornerRadii(dpToPx(12), dpToPx(12), dpToPx(12), dpToPx(12));
        til.setHint("New ZIP URL");
        til.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);

        TextInputEditText input = new TextInputEditText(til.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        til.addView(input);
        box.addView(til);

        MaterialButton pasteBtn = new MaterialButton(
                this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        pasteBtn.setText("Paste from Clipboard");
        pasteBtn.setAllCaps(false);
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dpToPx(10);
        pasteBtn.setLayoutParams(btnLp);
        pasteBtn.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence t = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (t != null) input.setText(t.toString().trim());
            }
        });
        box.addView(pasteBtn);

        new MaterialAlertDialogBuilder(this)
                .setTitle("Update Expired Link")
                .setMessage("Paste a fresh link for this same ZIP. Saved chunks will resume automatically.")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Verify & Resume", (d, w) -> {
                    String newUrl = input.getText() != null ? input.getText().toString().trim() : "";
                    if (!newUrl.startsWith("http://") && !newUrl.startsWith("https://")) {
                        Toast.makeText(this, "Invalid URL", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    verifyAndApplyNewUrl(newUrl, autoInspectAfter);
                })
                .show();
    }

    private void verifyAndApplyNewUrl(String newUrl, boolean autoInspectAfter) {
        if (autoInspectAfter) {
            tvArchiveInfo.setText("Verifying new link...");
        } else {
            tvDashSpeed.setText("Verifying new link...");
        }
        new Thread(() -> {
            try {
                RemoteZipReader reader = new RemoteZipReader();
                RemoteZipReader.ArchiveIndex idx = reader.readIndex(newUrl);
                String expectedFp = settingsStore.getPreviousFingerprint();
                if (!expectedFp.isEmpty() && !expectedFp.equals(idx.fingerprint)) {
                    throw new Exception("New URL points to a different ZIP archive!");
                }
                runOnUiThread(() -> {
                    expiredPromptShown = false;
                    etUrl.setText(newUrl);
                    settingsStore.saveLastUrl(newUrl);
                    DownloadService.updateActiveUrl(newUrl);
                    if (autoInspectAfter) {
                        inspectRemoteZip();
                    } else if (!DownloadService.isRunning && DownloadService.pendingDestDir != null
                            && !DownloadService.pendingEntries.isEmpty()) {
                        Intent intent = new Intent(this, DownloadService.class)
                                .setAction(DownloadService.ACTION_START);
                        ContextCompat.startForegroundService(this, intent);
                    }
                    Toast.makeText(this, "Link updated!", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (autoInspectAfter) {
                        tvArchiveInfo.setText("Link update failed: " + e.getMessage());
                    } else {
                        tvDashSpeed.setText("Link update failed: " + e.getMessage());
                    }
                    Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private void checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                Toast.makeText(this, "Grant All Files Access to save & resume chunks", Toast.LENGTH_LONG).show();
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, 101);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS}, 102);
            }
        }
    }

    private void updateBatteryButtonVisibility() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean ignoring = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        btnBattery.setVisibility(ignoring ? View.GONE : View.VISIBLE);
    }

    private void inspectRemoteZip() {
        String url = etUrl.getText().toString().trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, "Enter a valid http/https ZIP URL", Toast.LENGTH_SHORT).show();
            return;
        }
        autoSuggestSubfolderFromUrl(url);
        String subFolder = etSubfolder.getText().toString().trim();
        settingsStore.saveLastUrl(url);
        settingsStore.saveLastFolder(subFolder);
        File destDir = settingsStore.resolveOutputDir(subFolder);
        long defaultChunkSize = settingsStore.getChunkSizeBytes();

        pbInspect.setVisibility(View.VISIBLE);
        btnInspect.setEnabled(false);
        tvArchiveInfo.setText("Loading archive index and scanning folder...");

        new Thread(() -> {
            try {
                RemoteZipReader reader = new RemoteZipReader();
                RemoteZipReader.ArchiveIndex index = reader.readIndex(url);

                SettingsStore.ArchiveHistory history = settingsStore.getArchiveHistory(index.fingerprint);
                Set<String> completedHistoryNames = new HashSet<>(history.completedBaseNames);
                for (ZipEntryInfo item : index.entries) {
                    File target = new File(destDir, item.baseName);
                    if (SettingsStore.isValidFile(target, item)) {
                        settingsStore.recordArchiveCompleted(index.fingerprint, item.baseName);
                        completedHistoryNames.add(item.baseName.toLowerCase(Locale.ROOT));
                    }
                }
                history = settingsStore.getArchiveHistory(index.fingerprint);
                SettingsStore.scanLocalStatus(destDir, index.entries, defaultChunkSize, completedHistoryNames);
                Set<String> prevIds = settingsStore.getPreviousSelection(index.fingerprint);

                currentSortMode = ZipEntryInfo.SORT_EPISODE;
                List<ZipEntryInfo> sortedByEpisode = new ArrayList<>(index.entries);
                Collections.sort(sortedByEpisode, ZipEntryInfo.getComparator(ZipEntryInfo.SORT_EPISODE));

                ZipEntryInfo latestPartialOnDisk = null;
                long latestPartialSaved = 0;
                int lastDoneIdx = -1;
                String lastDoneName = history.lastCompletedName;
                boolean anyCompletedOrPartial = false;

                for (int i = 0; i < sortedByEpisode.size(); i++) {
                    ZipEntryInfo item = sortedByEpisode.get(i);
                    item.selected = false;
                    if (item.localStatus.startsWith("COMPLETED") || item.localStatus.startsWith("WATCHED")) {
                        anyCompletedOrPartial = true;
                        lastDoneIdx = i;
                        lastDoneName = item.baseName;
                    } else if (item.localStatus.startsWith("PARTIAL")) {
                        anyCompletedOrPartial = true;
                        latestPartialOnDisk = item;
                        latestPartialSaved = SettingsStore.getSavedChunkBytes(item, destDir, defaultChunkSize);
                        item.selected = true;
                    }
                }

                ZipEntryInfo nextUpEntry = null;
                int searchStart = (lastDoneIdx >= 0) ? (lastDoneIdx + 1) : 0;
                for (int i = searchStart; i < sortedByEpisode.size(); i++) {
                    ZipEntryInfo candidate = sortedByEpisode.get(i);
                    if ("NOT STARTED".equals(candidate.localStatus)) {
                        nextUpEntry = candidate;
                        break;
                    }
                }
                if (nextUpEntry == null && lastDoneIdx >= 0) {
                    for (int i = 0; i < sortedByEpisode.size(); i++) {
                        ZipEntryInfo candidate = sortedByEpisode.get(i);
                        if ("NOT STARTED".equals(candidate.localStatus)) {
                            nextUpEntry = candidate;
                            break;
                        }
                    }
                }
                if (nextUpEntry != null && anyCompletedOrPartial) {
                    nextUpEntry.selected = true;
                }

                final ZipEntryInfo diskPartial = latestPartialOnDisk;
                final long diskSaved = latestPartialSaved;
                final boolean showUnfinishedBtn = anyCompletedOrPartial;
                final String finalLastDone = lastDoneName;
                final String finalNextUp = (nextUpEntry != null) ? nextUpEntry.baseName : "";

                String sessionLabel = !subFolder.isEmpty() ? subFolder : destDir.getName();
                settingsStore.addSavedSession(
                        sessionLabel,
                        url,
                        settingsStore.getBaseDir().getAbsolutePath(),
                        subFolder,
                        index.archiveSize,
                        index.entries.size(),
                        index.fingerprint
                );

                runOnUiThread(() -> {
                    pbInspect.setVisibility(View.GONE);
                    btnInspect.setEnabled(true);
                    currentIndex = index;
                    previousSelectionIds = prevIds;
                    entrySourceUrlMap.clear();
                    for (ZipEntryInfo e : index.entries) {
                        entrySourceUrlMap.put(e, url);
                    }
                    btnSortOrder.setText(ZipEntryInfo.getSortLabel(currentSortMode));

                    if (diskPartial != null && !DownloadService.isRunning) {
                        long totalPayload = (diskPartial.compressType == 8)
                                ? diskPartial.compressSize : diskPartial.fileSize;
                        settingsStore.savePartialFile(diskPartial.baseName, diskSaved, totalPayload, destDir.getName());
                        refreshHistoryCards();
                    }

                    boolean singleNestedZip = index.entries.size() == 1
                            && index.entries.get(0).baseName.toLowerCase(Locale.ROOT).endsWith(".zip");
                    StringBuilder infoText = new StringBuilder();
                    if (singleNestedZip) {
                        infoText.append(String.format(Locale.US,
                                "ZIP Size: %s • 1 nested .zip inside (packed inside another ZIP)",
                                EntryAdapter.formatBytes(index.archiveSize)));
                    } else {
                        infoText.append(String.format(Locale.US,
                                "ZIP Size: %s • %d file(s) found",
                                EntryAdapter.formatBytes(index.archiveSize), index.entries.size()));
                    }
                    if (!finalLastDone.isEmpty() || !finalNextUp.isEmpty()) {
                        infoText.append("\n");
                        if (!finalLastDone.isEmpty()) {
                            infoText.append("Last done: ").append(finalLastDone);
                        }
                        if (!finalNextUp.isEmpty()) {
                            if (!finalLastDone.isEmpty()) infoText.append("  •  ");
                            infoText.append("Next up: ").append(finalNextUp);
                        }
                    }
                    tvArchiveInfo.setText(infoText.toString());

                    btnResumePrev.setVisibility(prevIds.isEmpty() ? View.GONE : View.VISIBLE);
                    btnSelectUnfinished.setVisibility(showUnfinishedBtn ? View.VISIBLE : View.GONE);
                    findViewById(R.id.cardSelection).setVisibility(View.VISIBLE);
                    if (toggleTabs.getCheckedButtonId() == R.id.btnTabBrowse) {
                        layoutBottomBar.setVisibility(View.VISIBLE);
                    }
                    applyFilter();
                    updateSelectedSummary();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    pbInspect.setVisibility(View.GONE);
                    btnInspect.setEnabled(true);
                    String errMsg = e.getMessage() != null ? e.getMessage() : "Failed to read ZIP";
                    tvArchiveInfo.setText("Error: " + errMsg);
                    if ((errMsg.contains("HTTP 401") || errMsg.contains("HTTP 403") || errMsg.contains("HTTP 410"))
                            && !expiredPromptShown) {
                        expiredPromptShown = true;
                        showUpdateLinkDialog(true);
                    }
                });
            }
        }).start();
    }

    private void applyFilter() {
        if (currentIndex == null) return;
        List<ZipEntryInfo> filtered = new ArrayList<>();
        for (ZipEntryInfo e : currentIndex.entries) {
            boolean matchesCat = "all".equals(currentFilter)
                    || ("supported".equals(currentFilter) && e.isSupported())
                    || currentFilter.equals(e.getCategory());
            if (!matchesCat) continue;

            if (!searchQuery.isEmpty() && !e.filename.toLowerCase(Locale.ROOT).contains(searchQuery)) {
                continue;
            }
            filtered.add(e);
        }
        Collections.sort(filtered, ZipEntryInfo.getComparator(currentSortMode));
        adapter.setItems(filtered);
    }

    private void updateSelectedSummary() {
        if (currentIndex == null) return;
        int count = 0;
        long bytes = 0;
        for (ZipEntryInfo e : currentIndex.entries) {
            if (e.selected) {
                count++;
                bytes += e.fileSize;
            }
        }
        String lockNote = DownloadService.isRunning ? " (Busy)" : "";
        tvSelectedSummary.setText(String.format(Locale.US,
                "%d selected\n%s%s", count, EntryAdapter.formatBytes(bytes), lockNote));
        btnStartDownload.setEnabled(count > 0 && !DownloadService.isRunning);
    }

    private void checkStorageAndStartDownload() {
        if (currentIndex == null) return;
        String url = etUrl.getText().toString().trim();
        String subFolder = etSubfolder.getText().toString().trim();
        File destDir = settingsStore.resolveOutputDir(subFolder);
        long defaultChunkSize = settingsStore.getChunkSizeBytes();

        List<ZipEntryInfo> selected = new ArrayList<>();
        long remainingOutputBytes = 0;
        long peakTempBytes = 0;

        for (ZipEntryInfo e : currentIndex.entries) {
            if (e.selected) {
                selected.add(e);
                File target = new File(destDir, e.baseName);
                if (!SettingsStore.isValidFile(target, e)) {
                    remainingOutputBytes += e.fileSize;
                    long payloadSize = (e.compressType == 8) ? e.compressSize : e.fileSize;
                    long effectiveChunk = SettingsStore.detectEffectiveChunkSize(
                            e.getTempDir(destDir), payloadSize, defaultChunkSize);
                    long alreadySaved = SettingsStore.getSavedChunkBytes(e, destDir, defaultChunkSize);
                    long remTemp = Math.max(0L, payloadSize - alreadySaved);
                    long singleChunkOverhead = Math.min(remTemp, effectiveChunk);
                    if (singleChunkOverhead > peakTempBytes) {
                        peakTempBytes = singleChunkOverhead;
                    }
                }
            }
        }
        if (selected.isEmpty()) return;

        long requiredBytes = remainingOutputBytes + peakTempBytes + (64L * 1024 * 1024);
        long availableBytes = getAvailableStorageBytes(destDir);

        if (availableBytes > 0 && availableBytes < requiredBytes) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle("Low Storage Space")
                    .setMessage(String.format(Locale.US,
                            "Estimated space needed: %s\nAvailable space: %s\n\nStorage may run out during file assembly.",
                            EntryAdapter.formatBytes(requiredBytes),
                            EntryAdapter.formatBytes(availableBytes)))
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Download Anyway", (d, w) -> launchDownload(url, subFolder, destDir, selected))
                    .show();
        } else {
            launchDownload(url, subFolder, destDir, selected);
        }
    }

    private long getAvailableStorageBytes(File targetDir) {
        try {
            File probe = targetDir;
            while (probe != null && !probe.exists()) {
                probe = probe.getParentFile();
            }
            if (probe == null) {
                probe = Environment.getExternalStorageDirectory();
            }
            StatFs stat = new StatFs(probe.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception e) {
            return -1L;
        }
    }

    private void launchDownload(String url, String subFolder, File destDir, List<ZipEntryInfo> selected) {
        expiredPromptShown = false;
        multiDownloadQueue.clear();

        if (!isMultiMode) {
            settingsStore.saveSelection(url, subFolder, currentIndex.fingerprint, selected);
            startServiceBatch(url, destDir, selected);
            return;
        }

        // Multi-Link mode: group selected episodes by their source ZIP URL
        Map<String, List<ZipEntryInfo>> groupedByUrl = new LinkedHashMap<>();
        String fallbackUrl = !activeMultiLinks.isEmpty() ? activeMultiLinks.get(0).url : url;
        for (ZipEntryInfo e : selected) {
            String src = entrySourceUrlMap.get(e);
            if (src == null || src.isEmpty()) src = fallbackUrl;
            groupedByUrl.computeIfAbsent(src, k -> new ArrayList<>()).add(e);
        }

        for (Map.Entry<String, List<ZipEntryInfo>> batch : groupedByUrl.entrySet()) {
            multiDownloadQueue.addLast(new MultiDownloadBatch(batch.getKey(), batch.getValue()));
        }

        MultiDownloadBatch first = multiDownloadQueue.pollFirst();
        if (first != null) {
            saveActiveSessionToRecent();
            startServiceBatch(first.url, destDir, first.entries);
        }
    }

    private void startServiceBatch(String batchUrl, File destDir, List<ZipEntryInfo> batchEntries) {
        DownloadService.pendingUrl = batchUrl;
        DownloadService.pendingDestDir = destDir;
        DownloadService.pendingEntries = batchEntries;
        DownloadService.pendingWorkers = settingsStore.getWorkers();
        DownloadService.pendingChunkSizeBytes = settingsStore.getChunkSizeBytes();

        tvDashDest.setText("Saving to: " + destDir.getAbsolutePath());
        toggleTabs.check(R.id.btnTabDashboard);
        switchTab(false);
        btnStartDownload.setEnabled(false);
        btnClearTemp.setEnabled(false);

        Intent intent = new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_START);
        ContextCompat.startForegroundService(this, intent);
    }

    @Override
    public void onProgress(ZipDownloadEngine.ProgressState s) {
        runOnUiThread(() -> {
            int filePct = s.currentTotalBytes > 0
                    ? (int) Math.min(100, (s.currentBytes * 100L) / s.currentTotalBytes) : 0;
            long overallBytes = Math.min(s.seasonTotalBytes, s.verifiedBytes + s.currentBytes);
            int seasonPct = s.seasonTotalBytes > 0
                    ? (int) Math.min(100, (overallBytes * 100L) / s.seasonTotalBytes) : 0;

            tvDashSpeed.setText(String.format(Locale.US,
                    "%.2f MB/s • %s", s.speedBytesPerSec / 1_000_000.0, s.status));
            int maxW = s.configuredWorkers > 0 ? s.configuredWorkers : settingsStore.getWorkers();
            tvDashWorkers.setText(String.format(Locale.US, "Workers: %d/%d", s.activeWorkers, maxW));
            tvDashFile.setText(String.format(Locale.US, "[%d/%d] %s",
                    s.currentIndex, s.totalFiles, s.currentFilename));
            pbFile.setProgress(filePct);
            tvDashFileStats.setText(String.format(Locale.US,
                    "%s / %s (%d%%) • Chunks: %d/%d • ETA: %s",
                    EntryAdapter.formatBytes(s.currentBytes),
                    EntryAdapter.formatBytes(s.currentTotalBytes),
                    filePct, s.chunksDone, s.chunksTotal, formatTime(s.etaSec)));

            pbSeason.setProgress(seasonPct);
            tvDashSeasonStats.setText(String.format(Locale.US,
                    "Verified: %d/%d • Total: %s / %s (%d%%)",
                    s.verifiedCount, s.totalFiles,
                    EntryAdapter.formatBytes(overallBytes),
                    EntryAdapter.formatBytes(s.seasonTotalBytes), seasonPct));
            if (DownloadService.pendingDestDir != null) {
                tvDashDest.setText("Saving to: " + DownloadService.pendingDestDir.getAbsolutePath());
            }
            btnPauseResume.setText(s.paused ? "Resume" : "Pause");
            btnClearTemp.setEnabled(false);

            refreshHistoryCards();

            if (s.expiredLink && !expiredPromptShown) {
                expiredPromptShown = true;
                showUpdateLinkDialog(false);
            }
        });
    }

    @Override
    public void onFileVerified(ZipEntryInfo info) {
        if (currentIndex != null && info != null) {
            if (!isMultiMode) {
                settingsStore.recordArchiveCompleted(currentIndex.fingerprint, info.baseName);
            } else {
                info.localStatus = "COMPLETED";
                saveActiveSessionToRecent();
            }
        }
        runOnUiThread(this::refreshHistoryCards);
    }

    @Override
    public void onComplete(int totalVerified) {
        runOnUiThread(() -> {
            MultiDownloadBatch nextBatch = multiDownloadQueue.pollFirst();
            if (nextBatch != null && DownloadService.pendingDestDir != null) {
                Toast.makeText(this, "Part finished — starting next archive...", Toast.LENGTH_SHORT).show();
                startServiceBatch(nextBatch.url, DownloadService.pendingDestDir, nextBatch.entries);
                return;
            }
            if (isMultiMode) {
                saveActiveSessionToRecent();
            }
            Toast.makeText(this, "All " + totalVerified + " file(s) CRC32 verified!", Toast.LENGTH_LONG).show();
            applyCompletedDashboardUi(totalVerified);
            refreshHistoryCards();
            updateSelectedSummary();
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
            multiDownloadQueue.clear();
            Toast.makeText(this, "Error: " + message, Toast.LENGTH_LONG).show();
            tvDashSpeed.setText("Error: " + message);
            tvDashWorkers.setText("Tap Update Expired Link if URL expired");
            btnClearTemp.setEnabled(true);
            refreshHistoryCards();
            updateSelectedSummary();
        });
    }

    @Override
    public void onCancelled() {
        runOnUiThread(() -> {
            multiDownloadQueue.clear();
            Toast.makeText(this, "Stopped. Completed chunks kept for resume.", Toast.LENGTH_SHORT).show();
            tvDashSpeed.setText("Stopped (chunks saved for resume)");
            tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
            btnClearTemp.setEnabled(true);
            refreshHistoryCards();
            updateSelectedSummary();
        });
    }

    private static String formatTime(long sec) {
        if (sec < 0) return "--";
        if (sec >= 3600) return String.format(Locale.US, "%dh %dm", sec / 3600, (sec % 3600) / 60);
        if (sec >= 60) return String.format(Locale.US, "%dm %ds", sec / 60, sec % 60);
        return sec + "s";
    }
}
