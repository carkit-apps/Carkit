package dev.ex5.carkit.look;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

/** The per-row loops of the painter, shared out over a few threads (Carstick's Parallel.For). */
final class Rows {
    private Rows() { }

    interface Row { void run(int y); }

    /** A pool for one piece of work: as many threads as cores, at most 4, of low priority. Shut it down after. */
    static ExecutorService pool() {
        int n = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
        ThreadFactory f = r -> {
            Thread t = new Thread(r, "carkit-look-paint");
            t.setPriority(Thread.MIN_PRIORITY + 1);
            t.setDaemon(true);
            return t;
        };
        return Executors.newFixedThreadPool(n, f);
    }

    /** Runs rows 0..n-1, in bands of rows over the pool (in this thread when there is none). */
    static void run(ExecutorService pool, int n, Row row) {
        if (pool == null || n < 64) { for (int y = 0; y < n; y++) row.run(y); return; }
        int bands = 16;
        List<Future<?>> fs = new ArrayList<>();
        for (int b = 0; b < bands; b++) {
            final int from = (int) ((long) n * b / bands), to = (int) ((long) n * (b + 1) / bands);
            fs.add(pool.submit(() -> { for (int y = from; y < to; y++) row.run(y); }));
        }
        try {
            for (Future<?> f : fs) f.get();
        } catch (InterruptedException e) {
            for (Future<?> f : fs) f.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("stopped");
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException) throw (RuntimeException) c;
            if (c instanceof Error) throw (Error) c;
            throw new IllegalStateException(c);
        }
    }
}
