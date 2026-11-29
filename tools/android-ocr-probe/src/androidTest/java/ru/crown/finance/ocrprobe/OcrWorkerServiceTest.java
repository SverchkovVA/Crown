package ru.crown.finance.ocrprobe;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class OcrWorkerServiceTest {
    private final Context app = ApplicationProvider.getApplicationContext();

    @Test public void watchdogTerminatesBlockedReadAndAnotherProcessRecognizes() throws Exception {
        int endedPid = stopBlockedWorker(false);
        try (Connection connection = new Connection()) {
            File synthetic = card();
            try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(synthetic, ParcelFileDescriptor.MODE_READ_ONLY)) {
                Messages client = new Messages();
                client.run(connection.await(), descriptor);
                assertNotEquals(endedPid, client.acceptedPid());
                Message outcome = client.receive();
                assertEquals(OcrWorkerService.RESULT, outcome.what);
                assertEquals(1, outcome.arg1);
                assertEquals(0, outcome.arg2);
            } finally {
                assertTrue(synthetic.delete());
            }
        }
    }

    @Test public void explicitCancellationStopsBlockedWorker() throws Exception {
        stopBlockedWorker(true);
    }

    private int stopBlockedWorker(boolean cancel) throws Exception {
        try (Connection connection = new Connection()) {
            IBinder binder = connection.await();
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor reader = pipe[0]; ParcelFileDescriptor writer = pipe[1]) {
                CountDownLatch gone = new CountDownLatch(1);
                binder.linkToDeath(gone::countDown, 0);
                Messages client = new Messages();
                long started = SystemClock.elapsedRealtime();
                // Writer stays open without bytes, so the read cannot finish cooperatively.
                client.run(binder, reader);
                int pid = client.acceptedPid();
                if (cancel) {
                    Message stop = Message.obtain(null, OcrWorkerService.CANCEL);
                    stop.replyTo = client.endpoint;
                    new Messenger(binder).send(stop);
                }
                assertTrue(gone.await(cancel ? 5 : 25, TimeUnit.SECONDS));
                if (!cancel) {
                    assertTrue(SystemClock.elapsedRealtime() - started >= OcrWorkerService.TIME_LIMIT_MS - 500);
                }
                assertNotEquals(Process.myPid(), pid);
                assertNull(client.queue.poll());
                return pid;
            }
        }
    }

    private File card() throws Exception {
        File path = File.createTempFile("worker-synthetic-card-", ".png", app.getCacheDir());
        Bitmap bitmap = Bitmap.createBitmap(900, 1000, Bitmap.Config.ARGB_8888);
        try (FileOutputStream out = new FileOutputStream(path)) {
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(Color.BLACK);
            paint.setTextSize(36);
            canvas.drawText("Учебная карточка", 60, 130, paint);
            canvas.drawText("27.10.2026", 60, 210, paint);
            paint.setTextSize(66);
            canvas.drawText("-123,45 RUB", 260, 410, paint);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        } finally {
            bitmap.recycle();
        }
        return path;
    }

    private final class Connection implements ServiceConnection, AutoCloseable {
        private final LinkedBlockingQueue<IBinder> connections = new LinkedBlockingQueue<>();

        Connection() {
            assertTrue(app.bindService(new Intent(app, OcrWorkerService.class), this, Context.BIND_AUTO_CREATE));
        }

        IBinder await() throws InterruptedException {
            IBinder binder = connections.poll(15, TimeUnit.SECONDS);
            assertNotNull("Рабочий процесс должен подключиться", binder);
            return binder;
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) { connections.add(binder); }
        @Override public void onServiceDisconnected(ComponentName name) { }
        @Override public void close() { app.unbindService(this); }
    }

    private static final class Messages {
        final LinkedBlockingQueue<Message> queue = new LinkedBlockingQueue<>();
        final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), value -> {
            queue.add(Message.obtain(value));
            return true;
        }));

        void run(IBinder binder, ParcelFileDescriptor source) throws Exception {
            Message request = Message.obtain(null, OcrWorkerService.RUN);
            request.replyTo = endpoint;
            Bundle data = new Bundle();
            data.putParcelable("image", source);
            request.setData(data);
            new Messenger(binder).send(request);
        }

        Message receive() throws InterruptedException {
            Message message = queue.poll(20, TimeUnit.SECONDS);
            assertNotNull("Рабочий процесс должен ответить", message);
            return message;
        }

        int acceptedPid() throws InterruptedException {
            Message message = receive();
            assertEquals(OcrWorkerService.ACCEPTED, message.what);
            return message.arg1;
        }
    }
}
