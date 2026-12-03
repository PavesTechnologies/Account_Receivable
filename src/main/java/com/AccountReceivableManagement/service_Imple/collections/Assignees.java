package com.AccountReceivableManagement.service_Imple.collections;

import com.AccountReceivableManagement.global_exception_handler.GlobalExceptionHandler;
import com.AccountReceivableManagement.security.Actor;

/**
 * Assignment rules shared by payment commitments and follow-ups.
 * <p>
 * <b>Limitation:</b> AR has no UMS user-directory client (its UMS integration only obtains service tokens, see
 * {@code UmsServiceTokenProvider}), so another user's id cannot be checked for existence, activity or a Finance role.
 * What can be checked is checked: the id is a positive UMS id, a readable name accompanies it, and assigning to
 * oneself uses the authenticated identity from the JWT. Customer Issues assign the same way.
 */
final class Assignees {

    private Assignees() {
    }

    /** The assignee id: the requested one (validated) or, by default, the current user. */
    static Long id(Long requested, Actor actor) {
        if (requested == null) {
            return actor.userId();
        }
        if (requested <= 0) {
            throw new GlobalExceptionHandler.ValidationException("assigneeUserId must be a positive UMS user id.");
        }
        return requested;
    }

    /** The assignee's display name: the actor's own label when self-assigned, otherwise the (required) given name. */
    static String name(Long requestedId, String requestedName, Actor actor) {
        String name = requestedName == null || requestedName.isBlank() ? null : requestedName.trim();
        if (requestedId == null || requestedId.equals(actor.userId())) {
            return actor.label();
        }
        if (name == null) {
            throw new GlobalExceptionHandler.ValidationException("assigneeName is required with assigneeUserId.");
        }
        return name;
    }
}
