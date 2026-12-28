package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.List;

/** Adaptador somente-leitura para o IColonyManager do MineColonies. */
public final class ColonyAccess
{
    private ColonyAccess()
    {
    }

    public static IColonyManager manager()
    {
        return IMinecoloniesAPI.getInstance().getColonyManager();
    }

    public static IColony find(final ServerLevel level, final int colonyId)
    {
        return manager().getColonyByWorld(colonyId, level);
    }

    public static List<IColony> colonies(final ServerLevel level)
    {
        return manager().getColonies(level);
    }

    public static ResourceKey<Level> dimension(final ServerLevel level)
    {
        return level.dimension();
    }

    /** Posição do primeiro Warehouse registrado na colônia (ou null se inexistente). */
    public static BlockPos warehousePos(final IColony colony)
    {
        if (colony == null)
        {
            return null;
        }
        final List<IWareHouse> houses = colony.getServerBuildingManager().getWareHouses();
        return houses.isEmpty() ? null : houses.get(0).getPosition();
    }

    public static IWareHouse firstWarehouse(final IColony colony)
    {
        if (colony == null)
        {
            return null;
        }
        final List<IWareHouse> houses = colony.getServerBuildingManager().getWareHouses();
        return houses.isEmpty() ? null : houses.get(0);
    }
}
