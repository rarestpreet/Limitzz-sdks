package dev.limitzz.spring;

import jakarta.servlet.http.HttpServletRequest;

/** Register a bean to tell Limitzz who the user is (e.g. from your security context). */
@FunctionalInterface
public interface LimitzzUserIdResolver {

    /** The user id, or null for anonymous requests. */
    String resolve(HttpServletRequest request);
}
