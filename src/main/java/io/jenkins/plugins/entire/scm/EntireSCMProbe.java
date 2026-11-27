package io.jenkins.plugins.entire.scm;

import edu.umd.cs.findbugs.annotations.NonNull;
import io.jenkins.plugins.entire.api.EntireClient;
import io.jenkins.plugins.entire.api.Repository;
import io.jenkins.plugins.entire.api.TreeEntry;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import jenkins.scm.api.SCMFile;
import jenkins.scm.api.SCMProbe;
import jenkins.scm.api.SCMProbeStat;

class EntireSCMProbe extends SCMProbe {
    private static final long serialVersionUID = 1L;

    private final transient EntireClient client;
    private final transient Repository repository;
    private final String name;
    private final String sha;
    private transient Map<String, Optional<List<TreeEntry>>> directories;

    EntireSCMProbe(EntireClient client, Repository repository, String name, String sha) {
        this.client = client;
        this.repository = repository;
        this.name = name;
        this.sha = sha;
    }

    @NonNull
    @Override
    public String name() {
        return name;
    }

    @Override
    public long lastModified() {
        return 0L;
    }

    @NonNull
    @Override
    public SCMProbeStat stat(@NonNull String path) throws IOException {
        String file = path.replaceAll("^/+|/+$", "");
        int slash = file.lastIndexOf('/');
        String directory = slash < 0 ? "" : file.substring(0, slash);
        String leaf = file.substring(slash + 1);
        Optional<List<TreeEntry>> entries = list(directory);
        if (entries.isPresent()) {
            for (TreeEntry entry : entries.get()) {
                if (file.equals(entry.path()) || leaf.equals(entry.path())) {
                    return SCMProbeStat.fromType(type(entry));
                }
            }
        }
        return SCMProbeStat.fromType(SCMFile.Type.NONEXISTENT);
    }

    private Optional<List<TreeEntry>> list(String directory) throws IOException {
        if (directories == null) {
            directories = new HashMap<>();
        }
        Optional<List<TreeEntry>> entries = directories.get(directory);
        if (entries == null) {
            try {
                entries = client.tree(repository, sha, directory);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw (IOException) new InterruptedIOException().initCause(e);
            }
            directories.put(directory, entries);
        }
        return entries;
    }

    private static SCMFile.Type type(TreeEntry entry) {
        if ("tree".equals(entry.type())) {
            return SCMFile.Type.DIRECTORY;
        }
        if ("blob".equals(entry.type())) {
            return "120000".equals(entry.mode()) ? SCMFile.Type.LINK : SCMFile.Type.REGULAR_FILE;
        }
        return SCMFile.Type.OTHER;
    }

    @Override
    public void close() {}
}
