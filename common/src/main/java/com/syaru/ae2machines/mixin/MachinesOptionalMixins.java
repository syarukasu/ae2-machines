package com.syaru.ae2machines.mixin;
import java.util.*;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.*;
public final class MachinesOptionalMixins implements IMixinConfigPlugin {
    public void onLoad(String p){}
    public String getRefMapperConfig(){return null;}
    /** ACO 3 runs every order itself and asks FactoryBatchTarget: AE2's push loop is left as it is. */
    private static final boolean ACO_V5=com.syaru.ae2machines.compat.OptionalAco.v5();
    public boolean shouldApplyMixin(String target,String mixin){
        if(ACO_V5 && (mixin.endsWith(".CraftingCpuHandoffMixin") || mixin.endsWith(".AdvancedCpuHandoffMixin")))return false;
        return !mixin.endsWith("AcoNativeProviderMixin") || com.syaru.ae2machines.compat.OptionalAco.exactProcessing();
    }
    public void acceptTargets(Set<String> own,Set<String> other){}
    public List<String> getMixins(){return null;}
    public void preApply(String t,ClassNode n,String m,IMixinInfo i){}
    public void postApply(String t,ClassNode n,String m,IMixinInfo i){}
}
