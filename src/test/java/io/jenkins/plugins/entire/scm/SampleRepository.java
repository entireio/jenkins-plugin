package io.jenkins.plugins.entire.scm;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;

/** A local repository that stands in for an Entire repository's {@code clone_url}. */
final class SampleRepository {
    private static final PersonIdent IDENT = new PersonIdent("Test", "test@example.com");

    final File dir;

    SampleRepository(File dir) throws Exception {
        this.dir = dir;
        Git.init().setDirectory(dir).setInitialBranch("main").call().close();
    }

    /** Commits on {@code branch}, creating it from the current branch if needed. */
    String write(String branch, String path, String content) throws Exception {
        try (Git git = Git.open(dir)) {
            checkout(git, branch);
            File file = new File(dir, path);
            Files.createDirectories(file.getParentFile().toPath());
            Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
            git.add().addFilepattern(path).call();
            return commit(git, "Write " + path);
        }
    }

    String delete(String branch, String path) throws Exception {
        try (Git git = Git.open(dir)) {
            checkout(git, branch);
            git.rm().addFilepattern(path).call();
            return commit(git, "Delete " + path);
        }
    }

    String sha(String branch) throws Exception {
        try (Git git = Git.open(dir)) {
            return git.getRepository().resolve("refs/heads/" + branch).name();
        }
    }

    Repository open() throws Exception {
        return Git.open(dir).getRepository();
    }

    private static void checkout(Git git, String branch) throws Exception {
        boolean exists = git.getRepository().findRef("refs/heads/" + branch) != null;
        boolean unborn = git.getRepository().resolve("HEAD") == null;
        if (!unborn && !branch.equals(git.getRepository().getBranch())) {
            git.checkout().setName(branch).setCreateBranch(!exists).call();
        }
    }

    private static String commit(Git git, String message) throws Exception {
        return git.commit()
                .setMessage(message)
                .setAuthor(IDENT)
                .setCommitter(IDENT)
                .setSign(false)
                .call()
                .name();
    }
}
