package ru.crown.finance.ocrprobe;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Закрытая проба остановки отдельного процесса в случае зависшего чтения или JNI. */
public final class OcrWorkerService extends Service {
    static final int RUN = 1, CANCEL = 2, ACCEPTED = 3, RESULT = 4, REJECTED = 5;
    static final long TIME_LIMIT_MS = 15_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), this::handle));
    private Request active;

    @Override public IBinder onBind(Intent intent) {
        return endpoint.getBinder();
    }

    @Override public boolean onUnbind(Intent intent) {
        if (active != null) terminate(active);
        return false;
    }

    private boolean handle(Message message) {
        Messenger client = message.replyTo;
        if (client == null || message.sendingUid != Process.myUid()) return true;
        if (message.what == CANCEL) {
            if (active != null && active.client.getBinder().equals(client.getBinder())) terminate(active);
            return true;
        }
        if (message.what != RUN) return true;
        Bundle data = message.getData();
        @SuppressWarnings("deprecation")
        ParcelFileDescriptor source = data.getParcelable("image");
        if (source == null || active != null) {
            close(source);
            send(client, REJECTED, 0, 0);
            return true;
        }
        Request request = new Request(client, source);
        try {
            client.getBinder().linkToDeath(request.ownerDeath, 0);
        } catch (RemoteException gone) {
            close(source);
            return true;
        }
        active = request;
        main.postDelayed(request.timeout, TIME_LIMIT_MS);
        if (!send(client, ACCEPTED, Process.myPid(), 0)) {
            terminate(request);
            return true;
        }
        int mode = message.arg1;
        new Thread(() -> run(request, mode), "crown-ocr-worker").start();
        return true;
    }

    private void run(Request request, int mode) {
        try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(request.source);
             BoundedImageLoader.Image image = BoundedImageLoader.load(source, () -> false)) {
            BoundedOcrJob job = new BoundedOcrJob(localModels(), null);
            OperationCandidates.Result result = OperationCandidates.analyze(
                OperationCandidates.fromWords(job.recognize(image.bitmap)),
                image.bitmap.getWidth(), image.bitmap.getHeight(), 2026, "RUB",
                mode == 1 ? OperationCandidates.Mode.HISTORY : OperationCandidates.Mode.CARD
            );
            main.post(() -> finish(request, RESULT, result.proposals.size(), result.nonCashRows));
        } catch (IOException | RuntimeException | LinkageError failure) {
            main.post(() -> finish(request, REJECTED, 0, 0));
        }
    }

    private void finish(Request request, int outcome, int rows, int nonCash) {
        if (active != request) return;
        active = null;
        main.removeCallbacks(request.timeout);
        request.client.getBinder().unlinkToDeath(request.ownerDeath, 0);
        send(request.client, outcome, rows, nonCash);
    }

    private void terminate(Request request) {
        if (active == request) Process.killProcess(Process.myPid());
    }

    private static boolean send(Messenger target, int what, int first, int second) {
        try {
            target.send(Message.obtain(null, what, first, second));
            return true;
        } catch (RemoteException gone) {
            return false;
        }
    }

    private File localModels() throws IOException {
        File owner = new File(getCacheDir(), "probe-ocr-models-4.9.0");
        File data = new File(owner, "tessdata");
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("Модели недоступны");
        for (String language : new String[]{"rus", "eng"}) {
            String name = language + ".traineddata";
            AtomicFile model = new AtomicFile(new File(data, name));
            if (model.getBaseFile().isFile()) continue;
            try (InputStream asset = getAssets().open("tessdata/" + name)) {
                FileOutputStream output = model.startWrite();
                try {
                    byte[] buffer = new byte[65536];
                    int read;
                    while ((read = asset.read(buffer)) >= 0) output.write(buffer, 0, read);
                    model.finishWrite(output);
                } catch (IOException failure) {
                    model.failWrite(output);
                    throw failure;
                }
            }
        }
        return owner;
    }

    private static void close(ParcelFileDescriptor descriptor) {
        if (descriptor != null) try { descriptor.close(); } catch (IOException ignored) { }
    }

    private final class Request {
        final Messenger client;
        final ParcelFileDescriptor source;
        final Runnable timeout = () -> terminate(this);
        final IBinder.DeathRecipient ownerDeath = () -> main.post(timeout);

        Request(Messenger client, ParcelFileDescriptor source) {
            this.client = client;
            this.source = source;
        }
    }
}
