package org.egov.mdms.ledger.git;

/**
 * Who is using the tool. githubLogin comes from GitHub itself (via SSH), so it cannot be
 * typed in; name and email come from the developer's ~/.gitconfig and are used as the
 * commit author.
 */
public record GitIdentity(String githubLogin, String name, String email) {
}
