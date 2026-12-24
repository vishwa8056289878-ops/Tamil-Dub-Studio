package com.vishwa.tamildub.nativebridge;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PipelineExecutor {
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public void runAsync(Runnable task) {
        executor.execute(task);
    }

    public void postUi(Runnable uiAction) {
        mainHandler.post(uiAction);
    }

    public void shutdown() {
        executor.shutdownNow();
    }
}
