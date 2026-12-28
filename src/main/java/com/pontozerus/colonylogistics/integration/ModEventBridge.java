package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.ICitizen;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.entity.citizen.AbstractEntityCitizen;
import com.minecolonies.api.eventbus.events.colony.citizens.CitizenDiedModEvent;
import com.minecolonies.api.util.DamageSourceKeys;
import com.mojang.logging.LogUtils;
import com.pontozerus.colonylogistics.domain.RoutePoint;
import com.pontozerus.colonylogistics.logistics.DeliveryManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.Difficulty;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import org.slf4j.Logger;

/**
 * Inscrição nos eventos da EventBus do MineColonies e na Forge EventBus.
 * O listener de dano protege apenas estafetas em transporte do mod (ou suspensos por ele)
 * contra dano de pathfinding preso ({@code STUCK_DAMAGE}) e, no Pacífico, contra dano
 * não causado por jogador (queda, afogamento, lava/fogo, cacto etc.).
 */
public final class ModEventBridge
{
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean registered;
    private static boolean forgeBusRegistered;

    private ModEventBridge()
    {
    }

    public static void register()
    {
        if (!forgeBusRegistered)
        {
            // MinecraftForge.EVENT_BUS sobrevive a reload de mundo: registrar uma única vez.
            MinecraftForge.EVENT_BUS.addListener(ModEventBridge::onLivingDamage);
            forgeBusRegistered = true;
        }
        if (!registered)
        {
            IMinecoloniesAPI.getInstance().getEventBus().subscribe(CitizenDiedModEvent.class, ModEventBridge::onCitizenDied);
            registered = true;
        }
    }

    private static void onLivingDamage(final LivingDamageEvent event)
    {
        if (event.getEntity() == null || event.getEntity().level().isClientSide())
        {
            return;
        }
        if (!(event.getEntity() instanceof AbstractEntityCitizen citizenEntity)
                || !(citizenEntity.level() instanceof ServerLevel level))
        {
            return;
        }
        final ICitizenData data = citizenEntity.getCitizenData();
        if (!CourierSelection.isDeliveryman(data))
        {
            return;
        }
        final DamageSource source = event.getSource();
        if (source == null)
        {
            return;
        }
        final boolean isStuck = source.is(DamageSourceKeys.STUCK_DAMAGE);
        final IColony dataColony = data.getColony();
        final int colonyId = dataColony != null ? dataColony.getID()
                : citizenEntity.getCitizenColonyHandler().getColonyId();
        final boolean protectedCourier = DeliveryManager.get(level).isActiveCourier(colonyId, data.getId())
                || CourierAiSuspension.isSuspended(data);
        if (!protectedCourier)
        {
            if (isStuck)
            {
                LOGGER.info("ColonyLogistics: STUCK_DAMAGE em Deliveryman não alocado ao mod id={} amount={} pos={}",
                        data.getId(), event.getAmount(), citizenEntity.blockPosition());
            }
            return;
        }

        final Entity attacker = source.getEntity();
        final Difficulty difficulty = level.getDifficulty();
        LOGGER.warn("ColonyLogistics: dano em estafeta protegido id={} causa={} amount={} hp={}/{} pos={} dificuldade={} isStuck={}",
                data.getId(), source.getMsgId(), event.getAmount(), citizenEntity.getHealth(),
                citizenEntity.getMaxHealth(), citizenEntity.blockPosition(), difficulty, isStuck);

        final boolean peacefulNonPlayer = difficulty == Difficulty.PEACEFUL && !(attacker instanceof Player);
        if (isStuck || peacefulNonPlayer)
        {
            event.setCanceled(true);
            LOGGER.warn("ColonyLogistics: dano {} cancelado em estafeta protegido id={} (isStuck={}, peacefulNonPlayer={})",
                    source.getMsgId(), data.getId(), isStuck, peacefulNonPlayer);
        }
    }

    private static void onCitizenDied(final CitizenDiedModEvent event)
    {
        final ICitizen citizen = event.getCitizen();
        if (citizen == null)
        {
            return;
        }
        final IColony colony = citizen.getColony();
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level))
        {
            return;
        }
        RoutePoint deathPos = null;
        AbstractEntityCitizen entity = null;
        if (citizen instanceof ICitizenData data && data.getEntity().isPresent())
        {
            entity = data.getEntity().orElseThrow();
            final BlockPos pos = entity.blockPosition();
            deathPos = new RoutePoint(pos.getX(), pos.getY(), pos.getZ());
        }
        final DamageSource source = event.getDamageSource();
        final String cause = source == null ? "DESCONHECIDA" : source.getMsgId();
        final String message = source == null || entity == null
                ? "-" : source.getLocalizedDeathMessage(entity).getString();
        final Entity direct = source == null ? null : source.getDirectEntity();
        final String directInfo = direct == null ? "-" : direct.getClass().getName();
        final String job = !(citizen instanceof ICitizenData data) || data.getJob() == null
                || data.getJob().getJobRegistryEntry() == null
                ? "sem-cargo" : data.getJob().getJobRegistryEntry().getKey().toString();
        LOGGER.warn("ColonyLogistics: colono {} (cargo={}) morreu em {} colônia={} causa={} direct={} dificuldade={} pos={} mensagem='{}'",
                citizen.getId(), job, level.dimension().location(), colony.getID(), cause, directInfo,
                level.getDifficulty(), deathPos, message);
        DeliveryManager.get(level).onCourierDeath(colony.getID(), citizen.getId(), deathPos);
    }
}
