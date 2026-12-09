package com.syaru.ae2machines.compat;

/**
 * Optional ACO v5 integration with zero static reference to ACO on the mandatory mod-loading path.
 * Replaces deleted v1/v4 batch probes with a single check for {@code AcoV5.API_VERSION >= 5}.
 */
public final class OptionalAco {

    private static final String ACO_V5_CLASS = "com.syaru.ae2craftingoptimizer.unified.AcoV5";
    private static final int MIN_API_VERSION = 5;

    private OptionalAco() {
    }

    /** Returns {@code true} when ACO 3.x (API v5) is loaded on the classpath. */
    public static boolean v5Available() {
        try {
            final Class<?> api = Class.forName(ACO_V5_CLASS, false, OptionalAco.class.getClassLoader());
            return api.getField("API_VERSION").getInt(null) >= MIN_API_VERSION;
        } catch (final ClassNotFoundException | NoSuchFieldException | IllegalAccessException | LinkageError absent) {
            return false;
        }
    }

    public static boolean available() {
        return v5Available();
    }

    /** Registers AE2 Machines' Contract 3 batch adapters into ACO v5. */
    public static void initialize() {
        if (!v5Available()) {
            return;
        }
        try {
            Class.forName("com.syaru.ae2machines.compat.aco.MachinesV5BatchAdapter")
                    .getMethod("register")
                    .invoke(null);
            Class.forName("com.syaru.ae2machines.compat.aco.WorldV5BatchAdapter")
                    .getMethod("register")
                    .invoke(null);
        } catch (final ReflectiveOperationException error) {
            throw new IllegalStateException("ACO API v5 batch adapter registration failed", error);
        }
    }
}
