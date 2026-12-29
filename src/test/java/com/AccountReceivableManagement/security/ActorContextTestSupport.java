package com.AccountReceivableManagement.security;

/**
 * Lets tests outside this package act as a given UMS user for code that reads
 * {@link ActorContext#currentUserId()} (the resolver is otherwise registered only by
 * {@link FinancialActionAuthorizer} at startup). Close the returned handle to go back to "no user".
 */
public final class ActorContextTestSupport {

    private ActorContextTestSupport() {
    }

    public static AutoCloseable actingAs(Long userId) {
        ActorContext.registerCurrentUserIdResolver(() -> userId);
        return () -> ActorContext.registerCurrentUserIdResolver(() -> null);
    }
}
