package io.jenkins.plugins.entire.webhook;

import hudson.ExtensionList;
import hudson.ExtensionPoint;
import hudson.security.ACL;
import hudson.util.DaemonThreadFactory;
import hudson.util.NamingThreadFactory;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.security.ImpersonatingExecutorService;

/**
 * Receives verified Entire webhook events. Each listener is called as {@link ACL#SYSTEM2} on a background thread
 * after Entire has been answered, so a slow or failing listener delays or affects no other.
 *
 * <p>Events are not ordered, and one push can arrive both as a {@link RefEvent} and as a
 * {@link TrailChangeEvent} that changes {@code head_sha}.
 */
public abstract class EntireEventListener implements ExtensionPoint {
    private static final Logger LOGGER = Logger.getLogger(EntireEventListener.class.getName());
    private static final ExecutorService EXECUTOR;

    static {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4,
                4,
                60,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                new NamingThreadFactory(new DaemonThreadFactory(), "EntireEventListener"));
        pool.allowCoreThreadTimeOut(true);
        EXECUTOR = new ImpersonatingExecutorService(pool, ACL.SYSTEM2);
    }

    public abstract void onEvent(EntireEvent event);

    public static ExtensionList<EntireEventListener> all() {
        return ExtensionList.lookup(EntireEventListener.class);
    }

    static void fireAsync(EntireEvent event) {
        for (EntireEventListener listener : all()) {
            EXECUTOR.execute(() -> {
                try {
                    listener.onEvent(event);
                } catch (RuntimeException e) {
                    LOGGER.log(
                            Level.WARNING,
                            listener.getClass().getName() + " failed on Entire delivery "
                                    + event.delivery().deliveryId(),
                            e);
                }
            });
        }
    }
}
