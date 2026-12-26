package com.syaru.ae2machines.compat.aco.v5;

import appeng.api.config.LockCraftingMode;
import appeng.api.config.Settings;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.crafting.ICraftingProvider;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.crafting.pattern.AEProcessingPattern;
import appeng.helpers.patternprovider.PatternProviderLogic;
import com.syaru.ae2craftingoptimizer.unified.AcoV5;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchAccountingMode;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchPreparation;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchReceipt;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchRequest;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchTargetSpi;
import com.syaru.ae2machines.api.VariableProcessingTarget;
import com.syaru.ae2machines.block.BaseAccelerator;
import com.syaru.ae2machines.runtime.CountedCraftingProvider;
import com.syaru.ae2machines.runtime.FactorySession;
import com.syaru.ae2machines.runtime.MekNativeRequests;
import com.syaru.ae2machines.runtime.NativeWorldBatches;
import com.syaru.ae2machines.runtime.NativeWorldProvider;
import com.syaru.ae2machines.runtime.NativeWorldSession;
import com.syaru.ae2machines.runtime.PatternProgram;
import com.syaru.ae2machines.world.ExternalHandoffs;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * ACO API v5, contract 3: whole batches of ACO's jobs into the machines of a factory cell. ACO 3 runs every order itself,
 * so the counted handoff inside AE2's executeCrafting never sees one; this is the same admission, asked by ACO.
 *
 * <p>A fixed recipe goes through the provider's own {@link CountedCraftingProvider}: that provider's machine, one more
 * request appended to work not started yet, down to a single execution. A recipe whose output varies goes to the
 * machines' request ledger ({@link MekNativeRequests}). A provider that is blocking, locked or routed otherwise is not
 * claimed, so its copies go by AE2's own push. Outputs are the machine's, delivered to the network the job waits on.</p>
 */
public final class FactoryBatchTarget implements AcoBatchTargetSpi {
    public static final String ID = "ae2machines:factory";
    private static final BigInteger LONG = BigInteger.valueOf(Long.MAX_VALUE);

    private enum Route { COUNTED, VARIABLE }

    public static void register() {
        AcoV5.registerBatchTarget(new FactoryBatchTarget());
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int priority() {
        return 110;
    }

    @Override
    public AcoBatchAccountingMode accountingMode() {
        return AcoBatchAccountingMode.SINGLE_PHYSICAL_OPERATION;
    }

    @Override
    public Optional<Object> resolveProviderOwnedTarget(Object provider) {
        if (provider instanceof FactorySession session) return Optional.ofNullable(session.batchTarget());
        var batches = provider instanceof NativeWorldProvider world
                ? NativeWorldBatches.get(world.machines$providerEntity()) : null;
        return batches == null ? Optional.empty() : Optional.ofNullable(batches.host());
    }

    @Override
    public boolean supports(Object provider, Object pattern, Object target) {
        return pattern instanceof IPatternDetails details
                && (counted(provider, details) != null || variable(provider, details) != null);
    }

    @Override
    public BigInteger limitExecutions(AcoBatchRequest request) {
        if (!(request.pattern() instanceof IPatternDetails details)) return BigInteger.ZERO;
        var counted = counted(request.provider(), details);
        if (counted != null) {
            return BigInteger.valueOf(counted.batchLimit(details, request.offeredExecutions().min(LONG).longValueExact()));
        }
        var variable = variable(request.provider(), details);
        if (variable == null || !variable.available(details)) return BigInteger.ZERO;
        // Every total of the batch stays within a long, as the network and the ledger count it.
        var limit = request.offeredExecutions();
        for (var totals : List.of(PatternProgram.inputTotals(details), PatternProgram.outputTotals(details)))
            for (var amount : totals.values()) limit = limit.min(LONG.divide(amount));
        return limit;
    }

    @Override
    public Optional<AcoBatchPreparation> prepare(AcoBatchRequest request) {
        var count = limitExecutions(request);
        if (count.signum() <= 0) return Optional.empty();
        var details = (IPatternDetails) request.pattern();
        var route = counted(request.provider(), details) != null ? Route.COUNTED : Route.VARIABLE;
        return Optional.of(new AcoBatchPreparation(request.transactionId(), count, "aco5:" + route + ':' + count,
                scaled(PatternProgram.inputTotals(details), count), scaled(PatternProgram.outputTotals(details), count),
                route));
    }

    @Override
    public AcoBatchReceipt commit(AcoBatchRequest request, AcoBatchPreparation prepared) {
        var details = (IPatternDetails) request.pattern();
        boolean accepted = prepared.adapterData() == Route.COUNTED ? admit(request.provider(), details, prepared)
                : request(request.provider(), details, prepared);
        return receipt(prepared.transactionId(), prepared.payloadDigest(),
                accepted ? AcoBatchReceipt.State.RUNNING : AcoBatchReceipt.State.CANCELLED);
    }

    /** All or nothing: a refusal, or an exception, leaves the ledger as it was. */
    private static boolean admit(Object provider, IPatternDetails details, AcoBatchPreparation prepared) {
        var counted = counted(provider, details);
        if (counted == null) return false;
        var inputs = new KeyCounter();
        prepared.aggregateInputs().forEach((key, amount) -> inputs.add((AEKey) key, amount.longValueExact()));
        return counted.pushBatch(details, new KeyCounter[] {inputs}, prepared.acceptedExecutions().longValueExact());
    }

    private static boolean request(Object provider, IPatternDetails details, AcoBatchPreparation prepared) {
        var variable = variable(provider, details);
        return variable != null && variable.acceptV2(new VariableProcessingTarget.Request(prepared.transactionId(),
                prepared.payloadDigest(), details, prepared.acceptedExecutions(), keys(prepared.aggregateInputs())),
                keys(prepared.aggregateExpectedOutputs()), details.getDefinition().toString());
    }

    /** Only the request ledger keeps receipts; counted work is the cell's own from its admission on. */
    @Override
    public Optional<AcoBatchReceipt> queryReceipt(Object target, UUID transaction, String digest) {
        var variable = ledger(target);
        return variable == null || variable.v2Receipt(transaction).isEmpty() ? Optional.empty()
                : Optional.of(receipt(transaction, digest, AcoBatchReceipt.State.RUNNING));
    }

    /** ACO has booked the inputs: a request held until then may run. */
    @Override
    public boolean acknowledgeReceipt(Object target, UUID transaction, String digest) {
        var variable = ledger(target);
        if (variable != null) variable.sourceAcknowledged(transaction);
        return true;
    }

    private static CountedCraftingProvider counted(Object provider, IPatternDetails details) {
        var counted = provider instanceof ICraftingProvider crafting
                ? CountedCraftingProvider.resolve(crafting, details) : null;
        return counted != null && counted.counts(details) ? counted : null;
    }

    private static MekNativeRequests variable(Object provider, IPatternDetails details) {
        if (!(provider instanceof PatternProviderLogic logic) || !(provider instanceof NativeWorldProvider world)
                || details.getClass() != AEProcessingPattern.class || !open(logic)) return null;
        var batches = NativeWorldBatches.get(world.machines$providerEntity());
        if (batches == null || !(batches.host().factoryHandle() instanceof NativeWorldSession session)
                || session.variable() == null || !ExternalHandoffs.supportsNativeOutput(session)) return null;
        try {
            return session.variable().supportsExact(details) ? session.variable() : null;
        } catch (IllegalArgumentException dynamicInputs) {
            return null;
        }
    }

    private static boolean open(PatternProviderLogic logic) {
        return !logic.isBlocking() && logic.getCraftingLockedReason() == LockCraftingMode.NONE
                && logic.getConfigManager().getSetting(Settings.LOCK_CRAFTING_MODE) == LockCraftingMode.NONE;
    }

    private static MekNativeRequests ledger(Object target) {
        return target instanceof BaseAccelerator host && host.factoryHandle() instanceof NativeWorldSession session
                ? session.variable() : null;
    }

    private static AcoBatchReceipt receipt(UUID transaction, String digest, AcoBatchReceipt.State state) {
        return new AcoBatchReceipt(transaction, digest, state, Map.of(), "");
    }

    private static Map<Object, BigInteger> scaled(Map<AEKey, BigInteger> unit, BigInteger count) {
        var scaled = new LinkedHashMap<Object, BigInteger>();
        unit.forEach((key, amount) -> scaled.put(key, amount.multiply(count)));
        return scaled;
    }

    private static Map<AEKey, BigInteger> keys(Map<Object, BigInteger> amounts) {
        var keys = new LinkedHashMap<AEKey, BigInteger>();
        amounts.forEach((key, amount) -> keys.put((AEKey) key, amount));
        return keys;
    }
}
