package com.pontozerus.colonylogistics.gui;

import com.minecolonies.api.colony.buildings.ModBuildings;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.core.colony.buildings.modules.BuildingModules;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/** Registra o módulo da aba nativa na Warehouse do MineColonies (FMLCommonSetupEvent). */
public final class WarehouseLogisticsRegistry
{
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String KEY = "colonylogistics_warehouse";
    private static boolean registered;

    private WarehouseLogisticsRegistry()
    {
    }

    public static void register()
    {
        if (registered)
        {
            return;
        }
        // Garante <clinit> de BuildingModules ANTES de alocar nosso ModuleProducer:
        // o id de runtime e sequencial (++runtimeIdGenerator), entao todos os producers
        // nativos precisam existir antes para runtimeID bater entre cliente e servidor.
        final BuildingEntry.ModuleProducer<?, ?> nativeAnchor = BuildingModules.WAREHOUSE_OPTIONS;
        if (nativeAnchor == null)
        {
            throw new IllegalStateException("BuildingModules.WAREHOUSE_OPTIONS nao inicializado");
        }
        final BuildingEntry warehouse = ModBuildings.wareHouse.get();
        for (final BuildingEntry.ModuleProducer<?, ?> producer : warehouse.getModuleProducers())
        {
            if (KEY.equals(producer.key))
            {
                registered = true;
                return;
            }
        }
        final BuildingEntry.ModuleProducer<WarehouseLogisticsModule, WarehouseLogisticsModuleView> producer =
                new BuildingEntry.ModuleProducer<>(KEY,
                        WarehouseLogisticsModule::new,
                        () -> WarehouseLogisticsModuleView::new);
        warehouse.getModuleProducers().add(producer);
        registered = true;
        LOGGER.info("ColonyLogistics: aba nativa registrada na Warehouse (runtimeID={})", producer.getRuntimeID());
    }
}
