package com.syaru.ae2craftingoptimizer.unified;

import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchTargetSpi;

/** Compile-only signature of ACO's API v5 entry point. Never bundled: ACO provides the class. */
public final class AcoV5 {
    private AcoV5() {
    }

    public static void registerBatchTarget(AcoBatchTargetSpi adapter) {
        throw new AssertionError("compile-only");
    }
}
