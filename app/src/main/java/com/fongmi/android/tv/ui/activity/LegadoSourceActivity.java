package com.fongmi.android.tv.ui.activity;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.ActivityReaderSourceBinding;
import com.fongmi.android.tv.reader.source.LegadoSource;
import com.fongmi.android.tv.reader.source.LegadoSourceStore;
import com.fongmi.android.tv.ui.adapter.ReaderSourceAdapter;
import com.fongmi.android.tv.ui.base.BaseActivity;
import com.fongmi.android.tv.theme.WebHtvAlertDialogBuilder;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 书源管理：导入 Legado JSON、启停、删除、进入源浏览。 */
public class LegadoSourceActivity extends BaseActivity implements ReaderSourceAdapter.OnClickListener {

    private static final int REQUEST_PICK_SOURCE = 2001;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();

    private ActivityReaderSourceBinding mBinding;
    private ReaderSourceAdapter mAdapter;

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivityReaderSourceBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        mAdapter = new ReaderSourceAdapter(this);
        mBinding.recycler.setLayoutManager(new LinearLayoutManager(this));
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.setAdapter(mAdapter);
        mBinding.back.setOnClickListener(v -> finish());
        mBinding.importSource.setOnClickListener(v -> startActivityForResult(new Intent(this, FileActivity.class), REQUEST_PICK_SOURCE));
        refresh();
    }

    private void refresh() {
        mBinding.loading.setVisibility(View.VISIBLE);
        mBinding.loadingText.setText(R.string.reader_source_loading);
        IO.execute(() -> {
            List<LegadoSource> sources = LegadoSourceStore.get().all();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                mBinding.loading.setVisibility(View.GONE);
                mAdapter.setItems(sources);
                mBinding.empty.setVisibility(sources.isEmpty() ? View.VISIBLE : View.GONE);
                if (sources.isEmpty()) mBinding.importSource.requestFocus();
            });
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_SOURCE || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null || uri.getPath() == null) return;
        importSource(uri.getPath());
    }

    private void importSource(String path) {
        mBinding.loading.setVisibility(View.VISIBLE);
        mBinding.loadingProgress.setIndeterminate(true);
        mBinding.loadingText.setText(R.string.reader_source_importing);
        IO.execute(() -> {
            try {
                LegadoSourceStore.ImportResult result = LegadoSourceStore.get().importFile(path);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    mBinding.loading.setVisibility(View.GONE);
                    Toast.makeText(this, getString(R.string.reader_source_import_result,
                            result.added, result.updated, result.skipped), Toast.LENGTH_LONG).show();
                    refresh();
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    mBinding.loading.setVisibility(View.GONE);
                    Toast.makeText(this, getString(R.string.reader_source_import_failed,
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override
    public void onItemClick(LegadoSource source) {
        if (source == null) return;
        if (!source.enabled) {
            Toast.makeText(this, "书源已停用", Toast.LENGTH_SHORT).show();
            return;
        }
        startActivity(LegadoSearchActivity.browseIntent(this, source.id()));
    }

    @Override
    public void onToggleClick(LegadoSource source) {
        LegadoSourceStore.get().setEnabled(source.id(), !source.enabled);
        refresh();
    }

    @Override
    public void onDeleteClick(LegadoSource source) {
        new WebHtvAlertDialogBuilder(this)
                .setTitle(R.string.reader_source_delete)
                .setMessage(getString(R.string.reader_source_delete_message, source.displayName()))
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.reader_source_delete, (dialog, which) -> {
                    LegadoSourceStore.get().remove(source.id());
                    refresh();
                })
                .show();
    }
}
