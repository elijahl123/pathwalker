package pathwalker.chatgpt;

import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/** Work that waits for the internet, on a thread of its own so that the game goes on. */
public final class Task<T> {
    private final CompletableFuture<T> result = new CompletableFuture<>();
    private final Thread thread;
    private volatile boolean cancelled;

    private Task(Callable<T> work) {
        thread = Thread.ofPlatform().name("Pathwalker ChatGPT").daemon().unstarted(() -> {
            try {
                result.complete(work.call());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
    }

    public static <T> Task<T> start(Callable<T> work) {
        Task<T> task = new Task<>(work);
        task.thread.start();
        return task;
    }

    public boolean isDone() {
        return result.isDone();
    }

    /** What came out of it, once it is done. */
    public T get() throws Trouble {
        try {
            return result.resultNow();
        } catch (IllegalStateException e) {
            throw result.exceptionNow() instanceof Trouble trouble ? trouble
                    : new Trouble("Something went wrong with ChatGPT: " + result.exceptionNow(), result.exceptionNow());
        }
    }

    /** Runs something when it is done and has not been cancelled, on the thread that did the work. */
    public void then(Runnable next) {
        result.whenComplete((value, error) -> {
            if (!cancelled) {
                next.run();
            }
        });
    }

    public void cancel() {
        cancelled = true;
        thread.interrupt();
    }
}
