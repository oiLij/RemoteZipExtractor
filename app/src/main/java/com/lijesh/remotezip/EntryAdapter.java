package com.lijesh.remotezip;

import android.graphics.Color;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class EntryAdapter extends RecyclerView.Adapter<EntryAdapter.ViewHolder> {
    private final List<ZipEntryInfo> displayed = new ArrayList<>();
    private final Runnable onSelectionChanged;

    public EntryAdapter(Runnable onSelectionChanged) {
        this.onSelectionChanged = onSelectionChanged;
    }

    public void setItems(List<ZipEntryInfo> items) {
        displayed.clear();
        displayed.addAll(items);
        notifyDataSetChanged();
    }

    public List<ZipEntryInfo> getDisplayed() {
        return displayed;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_zip_entry, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder h, int position) {
        ZipEntryInfo item = displayed.get(position);
        h.checkBox.setOnCheckedChangeListener(null);
        h.checkBox.setChecked(item.selected);
        h.tvName.setText(item.baseName);

        String method = item.compressType == 8 ? "DEFLATE" : (item.compressType == 0 ? "STORE" : "M" + item.compressType);
        h.tvMeta.setText(String.format(Locale.US, "%s • %s • %s",
                formatBytes(item.fileSize), item.getCategory().toUpperCase(Locale.ROOT), method));

        h.tvStatus.setText(item.localStatus);
        if (item.localStatus.startsWith("COMPLETED")) {
            h.tvStatus.setTextColor(Color.parseColor("#2E7D32"));
        } else if (item.localStatus.startsWith("PARTIAL")) {
            h.tvStatus.setTextColor(Color.parseColor("#EF6C00"));
        } else {
            h.tvStatus.setTextColor(Color.GRAY);
        }

        h.checkBox.setOnCheckedChangeListener((btn, isChecked) -> {
            item.selected = isChecked;
            onSelectionChanged.run();
        });
        h.itemView.setOnClickListener(v -> h.checkBox.toggle());
    }

    @Override
    public int getItemCount() {
        return displayed.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        CheckBox checkBox;
        TextView tvName, tvMeta, tvStatus;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            checkBox = itemView.findViewById(R.id.cbEntry);
            tvName = itemView.findViewById(R.id.tvEntryName);
            tvMeta = itemView.findViewById(R.id.tvEntryMeta);
            tvStatus = itemView.findViewById(R.id.tvEntryStatus);
        }
    }

    public static String formatBytes(long n) {
        if (n >= 1_000_000_000L) {
            return String.format(Locale.US, "%.2f GB", n / 1_000_000_000.0);
        }
        return String.format(Locale.US, "%.1f MB", n / 1_000_000.0);
    }
}
