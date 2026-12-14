package com.lijesh.remotezip;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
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
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends AppCompatActivity implements DownloadService.UiCallback {
    private static final Pattern URL_EXTRACT_PATTERN = Pattern.compile("https?://\\S+");

    private EditText etUrl, etSubfolder, etSearch;
    private Button btnPaste, btnClearUrl, btnHistory, btnPickFolder, btnInspect, btnSettings, btnBattery;
    private Button btnResumePrev, btnSelectUnfinished, btnSelectAll, btnStartDownload;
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
    private EntryAdapter adapter;
    private RemoteZipReader.ArchiveIndex currentIndex;
    private Set<String> previousSelectionIds;
    private String currentFilter = "all";
    private String searchQuery = "";
    private boolean expiredPromptShown = false;

    private ActivityResultLauncher<Intent> folderPickerLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        settingsStore = new SettingsStore(this);
        registerFolderPicker();
        bindViews();
        applyEdgeToEdgeInsets();
        setupListeners();
        checkPermissions();

        String savedUrl = settingsStore.getLastUrl();
        if (!savedUrl.isEmpty()) etUrl.setText(savedUrl);

        String lastSub = settingsStore.getLastFolder();
        if (!lastSub.isEmpty()) etSubfolder.setText(lastSub);

        refreshDestinationPreview();
        tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
        refreshHistoryCards();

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
        refreshHistoryCards();
    }

    @Override
    protected void onPause() {
        super.onPause();
        DownloadService.setUiCallback(null);
    }

    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_SEND.equals(intent.getAction()) && "text/plain".equals(intent.getType())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null) {
                Matcher m = URL_EXTRACT_PATTERN.matcher(shared);
                if (m.find()) {
                    String extractedUrl = m.group(0);
                    toggleTabs.check(R.id.btnTabBrowse);
                    switchTab(true);
                    etUrl.setText(extractedUrl);
                    etSubfolder.setText("");
                    autoSuggestSubfolderFromUrl(extractedUrl);
                    inspectRemoteZip();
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
        btnHistory.setOnClickListener(v -> showSavedSessionsDialog());

        btnPaste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData data = cm.getPrimaryClip();
                if (data != null && data.getItemCount() > 0) {
                    CharSequence text = data.getItemAt(0).coerceToText(this);
                    if (text != null) {
                        String pasted = text.toString().trim();
                        etUrl.setText(pasted);
                        autoSuggestSubfolderFromUrl(pasted);
                    }
                }
            }
        });

        btnClearUrl.setOnClickListener(v -> {
            etUrl.setText("");
            etUrl.requestFocus();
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

        btnInspect.setOnClickListener(v -> inspectRemoteZip());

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

        btnResumePrev.setOnClickListener(v -> {
            if (currentIndex == null || previousSelectionIds == null) return;
            for (ZipEntryInfo e : currentIndex.entries) {
                e.selected = previousSelectionIds.contains(e.entryKey)
                        && !e.localStatus.startsWith("COMPLETED");
            }
            adapter.notifyDataSetChanged();
            updateSelectedSummary();
        });

        btnSelectUnfinished.setOnClickListener(v -> {
            List<ZipEntryInfo> visible = adapter.getDisplayed();
            for (ZipEntryInfo e : visible) {
                e.selected = !e.localStatus.startsWith("COMPLETED");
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
            Intent i = new Intent(this, DownloadService.class).setAction(DownloadService.ACTION_STOP);
            startService(i);
        });

        btnClearTemp.setOnClickListener(v -> promptClearTempChunks());
    }

    private void showSavedSessionsDialog() {
        List<SettingsStore.SavedSession> sessions = settingsStore.getSavedSessions();
        if (sessions.isEmpty()) {
            Toast.makeText(this, "No recent ZIP archives saved yet", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[sessions.size()];
        for (int i = 0; i < sessions.size(); i++) {
            SettingsStore.SavedSession s = sessions.get(i);
            String folderTag = s.subFolder.isEmpty() ? "Root Folder" : s.subFolder;
            labels[i] = String.format(Locale.US, "%s (%s • %d files)",
                    folderTag, EntryAdapter.formatBytes(s.archiveSize), s.fileCount);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle("Recent ZIP Archives")
                .setItems(labels, (d, which) -> {
                    SettingsStore.SavedSession chosen = sessions.get(which);
                    if (!chosen.baseDir.isEmpty()) {
                        settingsStore.saveBaseDir(new File(chosen.baseDir));
                    }
                    etSubfolder.setText(chosen.subFolder);
                    etUrl.setText(chosen.url);
                    if (!chosen.fingerprint.isEmpty()) {
                        settingsStore.saveCurrentFingerprint(chosen.fingerprint);
                    }
                    refreshDestinationPreview();
                    inspectRemoteZip();
                })
                .setNeutralButton("Clear History", (d, w) -> {
                    settingsStore.clearSavedSessions();
                    Toast.makeText(this, "Recent ZIP history cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void showSettingsDialog() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dpToPx(22);
        root.setPadding(pad, dpToPx(14), pad, dpToPx(6));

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

        new MaterialAlertDialogBuilder(this)
                .setTitle("Engine Settings")
                .setView(root)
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
                tvName.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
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
                        SettingsStore.scanLocalStatus(destDir, currentIndex.entries, settingsStore.getChunkSizeBytes());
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
                SettingsStore.scanLocalStatus(destDir, index.entries, defaultChunkSize);
                Set<String> prevIds = settingsStore.getPreviousSelection(index.fingerprint);

                ZipEntryInfo latestPartialOnDisk = null;
                long latestPartialSaved = 0;
                boolean anyCompletedOrPartial = false;
                for (ZipEntryInfo item : index.entries) {
                    if (item.localStatus.startsWith("COMPLETED")) {
                        anyCompletedOrPartial = true;
                    } else if (item.localStatus.startsWith("PARTIAL")) {
                        anyCompletedOrPartial = true;
                        latestPartialOnDisk = item;
                        latestPartialSaved = SettingsStore.getSavedChunkBytes(item, destDir, defaultChunkSize);
                    }
                    if (!prevIds.isEmpty()) {
                        item.selected = prevIds.contains(item.entryKey)
                                && !item.localStatus.startsWith("COMPLETED");
                    }
                }
                final ZipEntryInfo diskPartial = latestPartialOnDisk;
                final long diskSaved = latestPartialSaved;
                final boolean showUnfinishedBtn = anyCompletedOrPartial;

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

                    if (diskPartial != null && !DownloadService.isRunning) {
                        long totalPayload = (diskPartial.compressType == 8)
                                ? diskPartial.compressSize : diskPartial.fileSize;
                        settingsStore.savePartialFile(diskPartial.baseName, diskSaved, totalPayload, destDir.getName());
                        refreshHistoryCards();
                    }

                    boolean singleNestedZip = index.entries.size() == 1
                            && index.entries.get(0).baseName.toLowerCase(Locale.ROOT).endsWith(".zip");
                    if (singleNestedZip) {
                        tvArchiveInfo.setText(String.format(Locale.US,
                                "ZIP Size: %s • 1 nested .zip inside (packed inside another ZIP)",
                                EntryAdapter.formatBytes(index.archiveSize)));
                    } else {
                        tvArchiveInfo.setText(String.format(Locale.US,
                                "ZIP Size: %s • %d file(s) found",
                                EntryAdapter.formatBytes(index.archiveSize), index.entries.size()));
                    }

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
        tvSelectedSummary.setText(String.format(Locale.US,
                "%d selected\n%s", count, EntryAdapter.formatBytes(bytes)));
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
        settingsStore.saveSelection(url, subFolder, currentIndex.fingerprint, selected);

        DownloadService.pendingUrl = url;
        DownloadService.pendingDestDir = destDir;
        DownloadService.pendingEntries = selected;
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
        runOnUiThread(this::refreshHistoryCards);
    }

    @Override
    public void onComplete(int totalVerified) {
        runOnUiThread(() -> {
            Toast.makeText(this, "All " + totalVerified + " file(s) CRC32 verified!", Toast.LENGTH_LONG).show();
            tvDashSpeed.setText("COMPLETED ✓ (" + totalVerified + " file(s) verified)");
            tvDashWorkers.setText("Workers: 0/" + settingsStore.getWorkers());
            btnClearTemp.setEnabled(true);
            refreshHistoryCards();
            updateSelectedSummary();
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> {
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
