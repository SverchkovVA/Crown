package ru.crown.finance.ocrprobe;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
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
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;

/** Закрытая проба остановки отдельного процесса в случае зависшего чтения или JNI. */
public final class OcrWorkerService extends Service {
    public static final int RUN = 1, CANCEL = 2, ACCEPTED = 3, RESULT = 4, REJECTED = 5;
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
        int year = message.arg2 >= 1900 && message.arg2 <= 9999 ? message.arg2 : LocalDate.now().getYear();
        new Thread(() -> run(request, mode, year), "crown-ocr-worker").start();
        return true;
    }

    private void run(Request request, int mode, int year) {
        try (InputStream source = new ParcelFileDescriptor.AutoCloseInputStream(request.source);
             BoundedImageLoader.Image image = BoundedImageLoader.load(source, () -> false)) {
            BoundedOcrJob job = new BoundedOcrJob(localModels(), null);
            OperationCandidates.Result result = OperationCandidates.analyze(
                OperationCandidates.fromWords(job.recognize(image.bitmap)),
                image.bitmap.getWidth(), image.bitmap.getHeight(), year, "RUB",
                mode == 1 ? OperationCandidates.Mode.HISTORY : OperationCandidates.Mode.CARD
            );
            Bundle data = packet(image, result);
            main.post(() -> finish(request, RESULT, result.proposals.size(), result.nonCashRows, data));
        } catch (IOException | RuntimeException | LinkageError failure) {
            main.post(() -> finish(request, REJECTED, 0, 0, null));
        }
    }

    private void finish(Request request, int outcome, int rows, int nonCash, Bundle data) {
        if (active != request) return;
        active = null;
        main.removeCallbacks(request.timeout);
        request.client.getBinder().unlinkToDeath(request.ownerDeath, 0);
        Message result = Message.obtain(null, outcome, rows, nonCash);
        if (data != null) result.setData(data);
        try { request.client.send(result); } catch (RemoteException gone) { }
    }

    private static Bundle packet(BoundedImageLoader.Image image, OperationCandidates.Result result) throws IOException {
        if (result.proposals.size() > 200) throw new IOException("Слишком много строк");
        Bundle data = new Bundle();
        data.putString("sha", image.sourceSha256);
        data.putInt("width", image.bitmap.getWidth());
        data.putInt("height", image.bitmap.getHeight());
        data.putInt("nonCash", result.nonCashRows);
        data.putByteArray("preview", previewJpeg(image.bitmap));
        ArrayList<Bundle> rows = new ArrayList<>();
        for (OperationCandidates.Proposal proposal : result.proposals) {
            Bundle row = new Bundle();
            row.putLong("minor", proposal.minor == null ? 0 : proposal.minor);
            row.putInt("sign", proposal.sign);
            row.putString("currency", proposal.currency);
            if (proposal.date != null) row.putString("date", proposal.date.toString());
            row.putBoolean("defaultCurrency", proposal.defaultCurrency);
            row.putBoolean("defaultYear", proposal.defaultYear);
            row.putBoolean("cropped", proposal.cropped);
            row.putBoolean("ambiguous", proposal.ambiguous);
            row.putIntArray("bounds", new int[]{proposal.left, proposal.top, proposal.right, proposal.bottom});
            rows.add(row);
        }
        data.putParcelableArrayList("rows", rows);
        return data;
    }

    private static byte[] previewJpeg(Bitmap source) throws IOException {
        int longSide = Math.max(source.getWidth(), source.getHeight());
        Bitmap view = source;
        if (longSide > 1600) {
            int width = Math.max(1, source.getWidth() * 1600 / longSide);
            int height = Math.max(1, source.getHeight() * 1600 / longSide);
            view = Bitmap.createScaledBitmap(source, width, height, true);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int quality : new int[]{87, 71, 54}) {
                out.reset();
                if (view.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= 300_000) {
                    return out.toByteArray();
                }
            }
            throw new IOException("Предпросмотр слишком большой");
        } finally { if (view != source) view.recycle(); }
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
