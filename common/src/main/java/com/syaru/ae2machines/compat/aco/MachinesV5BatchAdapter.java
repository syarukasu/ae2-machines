package com.syaru.ae2machines.compat.aco;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEKey;
import com.syaru.ae2craftingoptimizer.unified.AcoV5;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchAccountingMode;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchPreparation;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchReceipt;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchRequest;
import com.syaru.ae2craftingoptimizer.v3.api.v5.AcoBatchTargetSpi;
import com.syaru.ae2machines.runtime.FactoryRecipes;
import com.syaru.ae2machines.runtime.FactorySession;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;

/**
 * Contract 3 ({@link AcoBatchTargetSpi}) adapter for captured spatial-cell {@link FactorySession}s.
 * Connects directly to ACO's {@code Bindings} cache with zero {@code executeCrafting} redirects.
 */
public final class MachinesV5BatchAdapter implements AcoBatchTargetSpi {

    public static final MachinesV5BatchAdapter INSTANCE = new MachinesV5BatchAdapter();
    public static final String ID = "ae2machines:native_factory";

    private MachinesV5BatchAdapter() {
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
        return 100;
    }

    @Override
    public AcoBatchAccountingMode accountingMode() {
        return AcoBatchAccountingMode.SINGLE_PHYSICAL_OPERATION;
    }

    @Override
    public Optional<Object> resolveProviderOwnedTarget(final Object provider) {
        if (provider instanceof FactorySession session) {
            return Optional.ofNullable(session.batchTarget());
        }
        return Optional.empty();
    }

    @Override
    public boolean supports(final Object provider, final Object pattern, final Object target) {
        if (!(provider instanceof FactorySession session) || !(pattern instanceof IPatternDetails details)) {
            return false;
        }
        return target == session.batchTarget()
                && session.transactionalLimit(details, Long.MAX_VALUE) >= 1L;
    }

    @Override
    public BigInteger limitExecutions(final AcoBatchRequest request) {
        final FactorySession session = factory(request);
        if (session == null || !(request.pattern() instanceof IPatternDetails details)) {
            return BigInteger.ZERO;
        }
        final long offered = request.offeredExecutions().min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact();
        final long limit = session.transactionalLimit(details, offered);
        return limit > 0L ? BigInteger.valueOf(limit) : BigInteger.ZERO;
    }

    @Override
    public Optional<AcoBatchPreparation> prepare(final AcoBatchRequest request) {
        final FactorySession session = factory(request);
        if (session == null || !(request.pattern() instanceof IPatternDetails details)) {
            return Optional.empty();
        }
        final long offered = request.offeredExecutions().min(BigInteger.valueOf(Long.MAX_VALUE)).longValueExact();
        final long count = session.transactionalLimit(details, offered);
        if (count <= 0L) {
            return Optional.empty();
        }
        final var recipeOpt = session.runtime().resolve(details);
        if (recipeOpt.isEmpty()) {
            return Optional.empty();
        }
        final var recipe = recipeOpt.get();
        final BigInteger factor = BigInteger.valueOf(count);
        final String fingerprint = details.getDefinition().toString();
        final String digest = session.id() + ":" + session.laneIndex() + ":" + recipe.id() + ":" + count;

        final CompoundTag data = new CompoundTag();
        data.putInt("schema", 5);
        data.putUUID("factory", session.id());
        data.putInt("lane", session.laneIndex());
        data.putLong("recipes", FactoryRecipes.revision());
        data.putString("recipe", recipe.id());
        data.putString("pattern", fingerprint);

        return Optional.of(new AcoBatchPreparation(
                request.transactionId(),
                factor,
                digest,
                scale(recipe.inputs(), factor),
                scale(recipe.outputs(), factor),
                data));
    }

    @Override
    public AcoBatchReceipt commit(final AcoBatchRequest request, final AcoBatchPreparation preparation) {
        final FactorySession session = Objects.requireNonNull(factory(request), "Factory boundary changed");
        final IPatternDetails details = (IPatternDetails) request.pattern();
        final CompoundTag data = (CompoundTag) preparation.adapterData();
        if (data == null || data.getInt("schema") != 5 || !data.getUUID("factory").equals(session.id())
                || data.getInt("lane") != session.laneIndex()) {
            return new AcoBatchReceipt(
                    preparation.transactionId(),
                    preparation.payloadDigest(),
                    AcoBatchReceipt.State.QUARANTINED,
                    Map.of(),
                    "Factory identity changed");
        }
        if (session.batchReceipt(preparation.transactionId()).isEmpty()
                && data.getLong("recipes") != FactoryRecipes.revision()) {
            return new AcoBatchReceipt(
                    preparation.transactionId(),
                    preparation.payloadDigest(),
                    AcoBatchReceipt.State.CANCELLED,
                    Map.of(),
                    "Recipe revision moved");
        }
        final long count = preparation.acceptedExecutions().longValueExact();
        final boolean accepted = session.acceptTransactional(
                preparation.transactionId(),
                preparation.payloadDigest(),
                data.getString("pattern"),
                details,
                count,
                castKeys(preparation.aggregateInputs()),
                castKeys(preparation.aggregateExpectedOutputs()));
        if (!accepted) {
            return new AcoBatchReceipt(
                    preparation.transactionId(),
                    preparation.payloadDigest(),
                    AcoBatchReceipt.State.CANCELLED,
                    Map.of(),
                    "Factory declined transactional batch");
        }
        return new AcoBatchReceipt(
                preparation.transactionId(),
                preparation.payloadDigest(),
                AcoBatchReceipt.State.RUNNING,
                Map.of(),
                "ae2machines:factory/" + session.id() + "/" + session.laneIndex());
    }

    @Override
    public boolean acknowledgeReceipt(
            final Object target,
            final UUID transactionId,
            final String payloadDigest) {
        if (target instanceof FactorySession session) {
            session.forgetBatch(transactionId);
            return true;
        }
        return false;
    }

    private static FactorySession factory(final AcoBatchRequest request) {
        if (!(request.provider() instanceof FactorySession session)) {
            return null;
        }
        if (request.target() != session.batchTarget() || request.level() != session.handoffLevel()) {
            return null;
        }
        return session;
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
