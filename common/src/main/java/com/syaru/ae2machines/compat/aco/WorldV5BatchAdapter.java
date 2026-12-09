package com.syaru.ae2machines.compat.aco;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import com.syaru.ae2craftingoptimizer.unified.AcoV5;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchAccountingMode;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchPreparation;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchReceipt;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchRequest;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchTargetSpi;
import com.syaru.ae2machines.api.VariableProcessingTarget;
import com.syaru.ae2machines.block.BaseAccelerator;
import com.syaru.ae2machines.runtime.FactoryRecipes;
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
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;

/**
 * Contract 3 ({@link AcoBatchTargetSpi}) adapter for in-world native machines
 * ({@link NativeWorldBatches} &amp; {@link MekNativeRequests}) with native {@link BigInteger} counts.
 */
public final class WorldV5BatchAdapter implements AcoBatchTargetSpi {

    public static final WorldV5BatchAdapter INSTANCE = new WorldV5BatchAdapter();
    public static final String ID = "ae2machines:native_world";

    private WorldV5BatchAdapter() {
    }

    public static void register() {
        AcoV5.registerBatchTarget(INSTANCE);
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
    public Optional<Object> resolveProviderOwnedTarget(final Object provider) {
        if (provider instanceof NativeWorldProvider nwp) {
            final NativeWorldBatches batches = NativeWorldBatches.get(nwp.machines$providerEntity());
            return batches == null ? Optional.empty() : Optional.ofNullable(batches.host());
        }
        return Optional.empty();
    }

    @Override
    public boolean supports(final Object provider, final Object pattern, final Object target) {
        final NativeWorldSession session = sessionOf(provider, target);
        if (session == null || !(pattern instanceof IPatternDetails details)
                || !ExternalHandoffs.supportsNativeOutput(session)) {
            return false;
        }
        final NativeWorldBatches b = session.batches();
        final MekNativeRequests v = session.variable();
        return (b != null && b.supportsExact(details)) || (v != null && v.supportsExact(details));
    }

    @Override
    public BigInteger limitExecutions(final AcoBatchRequest request) {
        final NativeWorldSession session = sessionOf(request.provider(), request.target());
        if (session == null || !(request.pattern() instanceof IPatternDetails details)
                || !ExternalHandoffs.supportsNativeOutput(session)) {
            return BigInteger.ZERO;
        }
        final NativeWorldBatches b = session.batches();
        final long offeredLong = request.offeredExecutions().min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact();
        if (b != null && b.supportsExact(details)) {
            final long fixed = b.limit(details, offeredLong);
            if (fixed > 0L) {
                return BigInteger.valueOf(fixed);
            }
        }
        final MekNativeRequests v = session.variable();
        if (v != null && v.supportsExact(details)) {
            // Every per-key total of the batch stays within a long, as the native ledgers require.
            BigInteger limit = request.offeredExecutions();
            for (final Map<AEKey, BigInteger> unit
                    : List.of(PatternProgram.inputTotals(details), PatternProgram.outputTotals(details))) {
                for (final BigInteger amount : unit.values()) {
                    limit = limit.min(BigInteger.valueOf(Long.MAX_VALUE).divide(amount));
                }
            }
            return limit;
        }
        return BigInteger.ZERO;
    }

    @Override
    public Optional<AcoBatchPreparation> prepare(final AcoBatchRequest request) {
        final NativeWorldSession session = sessionOf(request.provider(), request.target());
        if (session == null || !(request.pattern() instanceof IPatternDetails details)) {
            return Optional.empty();
        }
        final BigInteger count = limitExecutions(request);
        if (count.signum() <= 0) {
            return Optional.empty();
        }
        final NativeWorldBatches b = session.batches();
        final boolean variable = b == null || b.limit(details, 1L) <= 0L;
        final Map<AEKey, BigInteger> unitIn = PatternProgram.inputTotals(details);
        final Map<AEKey, BigInteger> unitOut = PatternProgram.outputTotals(details);
        final String fingerprint = details.getDefinition().toString();
        final String digest = b.factoryId() + ":" + (variable ? "var" : "fix") + ":" + count;

        final CompoundTag data = new CompoundTag();
        data.putInt("schema", 5);
        data.putUUID("factory", b.factoryId());
        data.putLong("recipes", FactoryRecipes.revision());
        data.putBoolean("variable", variable);
        data.putString("pattern", fingerprint);

        return Optional.of(new AcoBatchPreparation(
                request.transactionId(),
                count,
                digest,
                scale(unitIn, count),
                scale(unitOut, count),
                data));
    }

    @Override
    public AcoBatchReceipt commit(final AcoBatchRequest request, final AcoBatchPreparation preparation) {
        final NativeWorldSession session = Objects.requireNonNull(
                sessionOf(request.provider(), request.target()), "Native world boundary changed");
        final IPatternDetails details = (IPatternDetails) request.pattern();
        final NativeWorldBatches b = session.batches();
        final MekNativeRequests v = session.variable();
        final CompoundTag data = (CompoundTag) preparation.adapterData();
        final boolean variable = data != null && data.getBoolean("variable");
        final String patternFp = data == null ? "" : data.getString("pattern");

        final boolean accepted = variable
                // Source-acknowledged route: ACO books the inputs at commit and the machine delivers
                // the outputs to the network, so the receipt is released by acknowledgeReceipt.
                ? v != null && v.acceptV2(
                        new VariableProcessingTarget.Request(
                                preparation.transactionId(),
                                preparation.payloadDigest(),
                                details,
                                preparation.acceptedExecutions(),
                                castKeys(preparation.aggregateInputs())),
                        castKeys(preparation.aggregateExpectedOutputs()),
                        patternFp)
                : b.accept(
                        preparation.transactionId(),
                        preparation.payloadDigest(),
                        details,
                        preparation.acceptedExecutions(),
                        castKeys(preparation.aggregateInputs()),
                        castKeys(preparation.aggregateExpectedOutputs()),
                        true,
                        patternFp);

        if (!accepted) {
            return new AcoBatchReceipt(
                    preparation.transactionId(),
                    preparation.payloadDigest(),
                    AcoBatchReceipt.State.CANCELLED,
                    Map.of(),
                    "Native world machine declined batch");
        }
        return new AcoBatchReceipt(
                preparation.transactionId(),
                preparation.payloadDigest(),
                AcoBatchReceipt.State.RUNNING,
                Map.of(),
                "ae2machines:world/" + b.factoryId());
    }

    @Override
    public boolean acknowledgeReceipt(
            final Object target,
            final UUID transactionId,
            final String payloadDigest) {
        if (target instanceof BaseAccelerator host && host.factoryHandle() instanceof NativeWorldSession session) {
            if (session.batches() != null) {
                session.batches().sourceAcknowledged(transactionId);
            }
            if (session.variable() != null) {
                session.variable().sourceAcknowledged(transactionId);
            }
            return true;
        }
        return false;
    }

    private static NativeWorldSession sessionOf(final Object provider, final Object target) {
        if (!(provider instanceof NativeWorldProvider nwp)
                || !(target instanceof BaseAccelerator host)
                || !(host.factoryHandle() instanceof NativeWorldSession session)) {
            return null;
        }
        final NativeWorldBatches b = NativeWorldBatches.get(nwp.machines$providerEntity());
        // The fixed-recipe ledger names the factory; a provider without one is not a native-world target.
        return b != null && b == session.batches() ? session : null;
    }

    private static Map<Object, BigInteger> scale(final Map<AEKey, BigInteger> base, final BigInteger factor) {
        final Map<Object, BigInteger> scaled = new LinkedHashMap<>(base.size());
        for (final Map.Entry<AEKey, BigInteger> e : base.entrySet()) {
            scaled.put(e.getKey(), e.getValue().multiply(factor));
        }
        return scaled;
    }

    private static Map<AEKey, BigInteger> castKeys(final Map<Object, BigInteger> map) {
        final Map<AEKey, BigInteger> out = new LinkedHashMap<>(map.size());
        for (final Map.Entry<Object, BigInteger> e : map.entrySet()) {
            out.put((AEKey) e.getKey(), e.getValue());
        }
        return out;
    }
}
