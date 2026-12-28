package com.pontozerus.colonylogistics.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.common.MinecraftForge;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Destaque client-side do estafeta responsável por 4,3 segundos exatos (4300 ms).
 * <p>
 * {@code HighlightManager} do MineColonies converte duração com
 * {@code getDuration().getSeconds() * 20} ticks (4,3 s viraria 4 s), por isso o
 * controle é feito aqui por {@link System#nanoTime()} sobre {@code Entity.setGlowing}.
 */
public final class CourierHighlightClient
{
    private static final long HIGHLIGHT_NANOS = 4_300_000_000L;
    private static final Map<Integer, Long> ACTIVE = new HashMap<>();

    private CourierHighlightClient()
    {
    }

    public static void register()
    {
        MinecraftForge.EVENT_BUS.addListener(CourierHighlightClient::onClientTick);
    }

    public static void highlight(final int entityId)
    {
        ACTIVE.put(entityId, System.nanoTime() + HIGHLIGHT_NANOS);
    }

    public static void clear(final int entityId)
    {
        ACTIVE.remove(entityId);
        final Entity entity = find(entityId);
        if (entity != null)
        {
            entity.setGlowingTag(false);
        }
    }

    private static void onClientTick(final TickEvent.ClientTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END || ACTIVE.isEmpty())
        {
            return;
        }
        final long now = System.nanoTime();
        final Iterator<Map.Entry<Integer, Long>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext())
        {
            final Map.Entry<Integer, Long> entry = it.next();
            final Entity entity = find(entry.getKey());
            if (now >= entry.getValue())
            {
                if (entity != null)
                {
                    entity.setGlowingTag(false);
                }
                it.remove();
            }
            else if (entity != null)
            {
                entity.setGlowingTag(true);
            }
        }
    }

    private static Entity find(final int entityId)
    {
        final Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.getEntity(entityId);
    }
}
