package io.jenkins.plugins.entire.webhook;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import hudson.Extension;
import hudson.ExtensionList;
import hudson.XmlFile;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.model.Saveable;
import hudson.model.listeners.ItemListener;
import hudson.model.listeners.SaveableListener;
import hudson.security.ACL;
import hudson.security.ACLContext;
import io.jenkins.plugins.entire.EntirePluginCredentials;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import jenkins.model.Jenkins;

/**
 * The plugin installations that some {@link EntirePluginCredentials} configures. The system and folder credential
 * stores save their owner on every change, so a save of either, or a folder appearing or disappearing, marks the
 * installations for a new scan. Other credential providers may change silently: a delivery for an installation this
 * does not know, or installations older than {@link #MAX_AGE}, also scan again.
 */
@Extension
public final class ConfiguredInstallations {
    static final Duration MAX_AGE = Duration.ofMinutes(5);
    /**
     * Misses happen without any credential changing: Entire still delivers to installations whose credential was
     * deleted, and a delivery meant for another plugin's webhook can be replayed here.
     */
    static final Duration MISS_RESCAN_INTERVAL = Duration.ofSeconds(10);

    record Installation(String pluginSlug, String installationId) {}

    private record Snapshot(Set<Installation> installations, long generation, Instant scannedAt) {}

    private final AtomicLong generation = new AtomicLong();
    private volatile Snapshot snapshot;
    volatile Clock clock = Clock.systemUTC();

    static ConfiguredInstallations get() {
        return ExtensionList.lookupSingleton(ConfiguredInstallations.class);
    }

    void invalidate() {
        generation.incrementAndGet();
    }

    /**
     * @param wanted whether the installations include what the caller looks for; if not, they are scanned again
     *     unless the last scan was within {@link #MISS_RESCAN_INTERVAL}
     */
    Set<Installation> find(Predicate<Set<Installation>> wanted) {
        Set<Installation> installations = scannedWithin(MAX_AGE);
        return wanted.test(installations) ? installations : scannedWithin(MISS_RESCAN_INTERVAL);
    }

    private Set<Installation> scannedWithin(Duration age) {
        Snapshot current = snapshot;
        if (!isFresh(current, age)) {
            synchronized (this) {
                current = snapshot;
                if (!isFresh(current, age)) {
                    long scannedGeneration = generation.get();
                    Instant scannedAt = clock.instant();
                    current = new Snapshot(scan(), scannedGeneration, scannedAt);
                    snapshot = current;
                }
            }
        }
        return current.installations();
    }

    private boolean isFresh(Snapshot s, Duration age) {
        return s != null
                && s.generation() == generation.get()
                && clock.instant().isBefore(s.scannedAt().plus(age));
    }

    private static Set<Installation> scan() {
        Set<Installation> installations = new HashSet<>();
        try (ACLContext ignored = ACL.as2(ACL.SYSTEM2)) {
            Jenkins jenkins = Jenkins.get();
            addInstallations(jenkins, installations);
            for (Item item : jenkins.allItems(Item.class)) {
                if (item instanceof ItemGroup<?> group) {
                    addInstallations(group, installations);
                }
            }
        }
        return Set.copyOf(installations);
    }

    private static void addInstallations(ItemGroup<?> group, Set<Installation> installations) {
        for (EntirePluginCredentials credentials :
                CredentialsProvider.lookupCredentialsInItemGroup(EntirePluginCredentials.class, group, ACL.SYSTEM2)) {
            if (credentials.getPluginSlug() != null && credentials.getInstallationId() != null) {
                installations.add(new Installation(credentials.getPluginSlug(), credentials.getInstallationId()));
            }
        }
    }

    @Extension
    public static final class StoreSaves extends SaveableListener {
        @Override
        public void onChange(Saveable o, XmlFile file) {
            if (o instanceof SystemCredentialsProvider || o instanceof ItemGroup) {
                get().invalidate();
            }
        }
    }

    /** Copying, moving or renaming a folder adds no credential that was not already found, and removes none. */
    @Extension
    public static final class FolderChanges extends ItemListener {
        @Override
        public void onCreated(Item item) {
            invalidateFor(item);
        }

        @Override
        public void onDeleted(Item item) {
            invalidateFor(item);
        }

        @Override
        public void onLoaded() {
            get().invalidate();
        }

        private static void invalidateFor(Item item) {
            if (item instanceof ItemGroup) {
                get().invalidate();
            }
        }
    }
}
