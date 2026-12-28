package com.pontozerus.colonylogistics;

import com.pontozerus.colonylogistics.client.CourierHighlightClient;
import com.pontozerus.colonylogistics.command.CommandEntrega;
import com.pontozerus.colonylogistics.config.ColonyLogisticsConfig;
import com.pontozerus.colonylogistics.gui.WarehouseLogisticsRegistry;
import com.pontozerus.colonylogistics.integration.ModEventBridge;
import com.pontozerus.colonylogistics.logistics.DeliveryManager;
import com.pontozerus.colonylogistics.network.ColonyLogisticsNetwork;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** Ponto de entrada do add-on Colony Logistics (Fase 1 MVP). */
@Mod(ColonyLogisticsMod.MODID)
public final class ColonyLogisticsMod
{
    public static final String MODID = "colonylogistics";

    public ColonyLogisticsMod()
    {
        ColonyLogisticsConfig.register();
        final IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(this::onCommonSetup);
        modBus.addListener(this::onClientSetup);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStarted);
        MinecraftForge.EVENT_BUS.addListener(this::onRegisterCommands);
        MinecraftForge.EVENT_BUS.addListener(this::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);
    }

    private void onCommonSetup(final FMLCommonSetupEvent event)
    {
        ColonyLogisticsNetwork.register();
        // Mutacao de ModuleProducer.ALL_MODULES (HashMap) e da lista da Warehouse precisa
        // rodar na thread principal de forma serializada (deterministica cliente/servidor).
        event.enqueueWork(WarehouseLogisticsRegistry::register);
    }

    private void onClientSetup(final FMLClientSetupEvent event)
    {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientSetup.run());
    }

    /** Isola a referência client-only em classe própria (seguro em servidor dedicado). */
    private static final class ClientSetup
    {
        static void run()
        {
            CourierHighlightClient.register();
        }
    }

    private void onServerStarted(final ServerStartedEvent event)
    {
        ModEventBridge.register();
        forEachLevel(event.getServer(), level -> DeliveryManager.get((ServerLevel) level));
    }

    private void onRegisterCommands(final RegisterCommandsEvent event)
    {
        CommandEntrega.register(event.getDispatcher());
    }

    private void onServerTick(final TickEvent.ServerTickEvent event)
    {
        if (event.phase != TickEvent.Phase.END)
        {
            return;
        }
        forEachLevel(event.getServer(), level -> DeliveryManager.get((ServerLevel) level).tick());
    }

    private void onServerStopping(final ServerStoppingEvent event)
    {
        DeliveryManager.clear();
    }

    private static void forEachLevel(final MinecraftServer server, final java.util.function.Consumer<ServerLevel> action)
    {
        for (final ServerLevel level : server.getAllLevels())
        {
            action.accept(level);
        }
    }
}
