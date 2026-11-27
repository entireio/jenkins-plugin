package io.jenkins.plugins.entire.scm;

import com.cloudbees.plugins.credentials.Credentials;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Item;
import hudson.model.ItemGroup;
import hudson.security.ACL;
import java.util.ArrayList;
import java.util.List;
import jenkins.scm.api.SCMSource;
import jenkins.scm.api.SCMSourceOwner;
import org.springframework.security.core.Authentication;

/** Offers {@link EntireRepositoryCredentials} to the jobs and projects built from an {@link EntireSCMSource}. */
@Extension
public class EntireRepositoryCredentialsProvider extends CredentialsProvider {
    @NonNull
    @Override
    public <C extends Credentials> List<C> getCredentialsInItem(
            @NonNull Class<C> type,
            @NonNull Item item,
            @CheckForNull Authentication authentication,
            @NonNull List<DomainRequirement> domainRequirements) {
        if (!wanted(type, authentication)) {
            return List.of();
        }
        SCMSource source = SCMSource.SourceByItem.findSource(item);
        if (source instanceof EntireSCMSource entire) {
            return credentials(type, List.of(entire));
        }
        if (item instanceof SCMSourceOwner owner) {
            return credentials(type, owner.getSCMSources());
        }
        return List.of();
    }

    @NonNull
    @Override
    public <C extends Credentials> List<C> getCredentialsInItemGroup(
            @NonNull Class<C> type,
            @CheckForNull ItemGroup itemGroup,
            @CheckForNull Authentication authentication,
            @NonNull List<DomainRequirement> domainRequirements) {
        if (wanted(type, authentication) && itemGroup instanceof SCMSourceOwner owner) {
            return credentials(type, owner.getSCMSources());
        }
        return List.of();
    }

    private static boolean wanted(Class<?> type, Authentication authentication) {
        return type.isAssignableFrom(EntireRepositoryCredentials.class)
                && (authentication == null || ACL.SYSTEM2.equals(authentication));
    }

    private static <C extends Credentials> List<C> credentials(Class<C> type, List<SCMSource> sources) {
        List<C> result = new ArrayList<>();
        for (SCMSource source : sources) {
            if (source instanceof EntireSCMSource entire) {
                EntireRepositoryCredentials credentials = entire.repositoryCredentials();
                if (credentials != null) {
                    result.add(type.cast(credentials));
                }
            }
        }
        return result;
    }
}
