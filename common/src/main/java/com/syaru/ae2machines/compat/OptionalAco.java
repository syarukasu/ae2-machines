package com.syaru.ae2machines.compat;

/** No static reference to ACO on the mandatory mod-loading path. */
public final class OptionalAco {
    private OptionalAco() {}
    public static boolean available() {
        return legacyProcessing() || transactional();
    }
    public static boolean legacyProcessing() {
        try {
            Class<?> api = Class.forName("com.syaru.ae2craftingoptimizer.api.processing.ProcessingPatternBatchTarget", false,
                    OptionalAco.class.getClassLoader());
            return api.getField("API_VERSION").getInt(null) == 1;
        } catch (ClassNotFoundException | NoSuchFieldException | IllegalAccessException | LinkageError e) {
            return false;
        }
    }
    public static boolean transactional() {
        try {
            var api=Class.forName("com.syaru.ae2craftingoptimizer.api.batch.v2.PatternBatchV2Api",false,OptionalAco.class.getClassLoader());
            return api.getField("API_VERSION").getInt(null)==4;
        }catch(ClassNotFoundException|NoSuchFieldException|IllegalAccessException|LinkageError error){return false;}
    }
    public static boolean exactProcessing() {
        try {Class.forName("com.syaru.ae2craftingoptimizer.api.craftingtable.CraftingTableBatchTarget",false,OptionalAco.class.getClassLoader())
                .getMethod("aco$supportsExactPattern",appeng.api.crafting.IPatternDetails.class);return true;}
        catch(ReflectiveOperationException|LinkageError absent){return false;}
    }
    /**
     * ACO 3: API v5. Asked while mixins are still being chosen, so of a class that needs nothing else:
     * its entry point would load AE2's classes before their mixins are applied.
     */
    public static boolean v5() {
        try {
            return Class.forName("com.syaru.ae2craftingoptimizer.v3.api.v5.AcoApiVersion",false,OptionalAco.class.getClassLoader())
                    .getField("API_VERSION").getInt(null)>=5;
        }catch(ReflectiveOperationException|LinkageError absent){return false;}
    }
    public static void initialize() {
        if(v5()) {
            try{Class.forName("com.syaru.ae2machines.compat.aco.v5.FactoryBatchTarget").getMethod("register").invoke(null);}
            catch(ReflectiveOperationException error){throw new IllegalStateException("ACO API v5 integration could not register",error);}
            return;
        }
        if(!transactional() || legacyProcessing())return;
        try {
            Class.forName("com.syaru.ae2machines.compat.aco.MachinesBatchAdapter").getMethod("register").invoke(null);
            if(exactProcessing())Class.forName("com.syaru.ae2machines.compat.aco.AcoWorldBatchAdapter").getMethod("register").invoke(null);
        }
        catch(ReflectiveOperationException error){throw new IllegalStateException("ACO Batch V2 integration could not register",error);}
    }
}
