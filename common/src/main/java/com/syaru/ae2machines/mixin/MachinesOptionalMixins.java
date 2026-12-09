package com.syaru.ae2machines.mixin;

import com.syaru.ae2machines.compat.OptionalAco;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Skips intrusive {@code executeCrafting} {@code @Redirect} handoff mixins whenever ACO API v5 is
 * present, eliminating the {@code machines$inputs} per-pass {@code getProviders} hang completely.
 * Standalone environments without ACO keep the original handoff mixins untouched.
 */
public final class MachinesOptionalMixins implements IMixinConfigPlugin {

    private boolean acoV5;

    @Override
    public void onLoad(final String mixinPackage) {
        this.acoV5 = OptionalAco.v5Available();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
        if (mixinClassName.endsWith("AcoNativeProviderMixin")) {
            return false;
        }
        if (this.acoV5 && (mixinClassName.endsWith("AdvancedCpuHandoffMixin")
                || mixinClassName.endsWith("CraftingCpuHandoffMixin"))) {
            return false;
        }
        return true;
    }

    @Override
    public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(
            final String targetClassName,
            final ClassNode targetClass,
            final String mixinClassName,
            final IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(
            final String targetClassName,
            final ClassNode targetClass,
            final String mixinClassName,
            final IMixinInfo mixinInfo) {
    }
}
