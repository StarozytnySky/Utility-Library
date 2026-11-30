package org.broken.arrow.library.menu.core;

import java.util.Objects;
import java.util.function.Predicate;

/** Selects between renderer adapters without importing any platform or inventory types. */
public final class MenuService<C> {
    /** Outcome of an authorized routing attempt. */
    public enum Result { PREFERRED, FALLBACK, DENIED, UNAVAILABLE }

    /** Creates a stateless router; the owner supplies renderer callbacks and access rules. */
    public MenuService() { }

    /**
     * Opens a preferred renderer or its fallback, rechecking access before either attempt.
     * Adapters must return false only when falling back is safe; exceptions propagate to the owner.
     * @param context trusted request context
     * @param access live business authorization
     * @param preferred preferred renderer adapter
     * @param fallback alternate renderer adapter
     * @return routing outcome
     */
    public Result open(C context, Predicate<C> access, Predicate<C> preferred, Predicate<C> fallback) {
        Objects.requireNonNull(context);
        Objects.requireNonNull(access);
        Objects.requireNonNull(preferred);
        Objects.requireNonNull(fallback);
        if (!access.test(context)) return Result.DENIED;
        if (preferred.test(context)) return Result.PREFERRED;
        if (!access.test(context)) return Result.DENIED;
        return fallback.test(context) ? Result.FALLBACK : Result.UNAVAILABLE;
    }
}
