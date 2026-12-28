package com.pontozerus.colonylogistics.config;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.ModLoadingContext;

/** Configuração COMMON com os valores aprovados pelo usuário. */
public final class ColonyLogisticsConfig
{
    public enum OnCourierDeath
    {
        STASH_IN_ORIGIN_WAREHOUSE
    }

    public enum UnloadedBehavior
    {
        SIMULATED_ADVANCE
    }

    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.EnumValue<OnCourierDeath> onCourierDeath;
    public static final ForgeConfigSpec.EnumValue<UnloadedBehavior> unloadedBehavior;
    public static final ForgeConfigSpec.DoubleValue onPathCost;
    public static final ForgeConfigSpec.IntValue pathSearchRange;
    public static final ForgeConfigSpec.IntValue maxWaypoints;
    public static final ForgeConfigSpec.IntValue maxCargoChecksPerSecond;

    static
    {
        final ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.comment("Colony Logistics — política de segurança e navegação (Fase 1)").push("logistics");
        onCourierDeath = b.comment("Destino da carga quando o colono morre: sempre devolvida à Warehouse de origem.")
                .defineEnum("onCourierDeath", OnCourierDeath.STASH_IN_ORIGIN_WAREHOUSE);
        unloadedBehavior = b.comment("Comportamento com chunks descarregados: avanço simulado, sem ticket permanente.")
                .defineEnum("unloadedBehavior", UnloadedBehavior.SIMULATED_ADVANCE);
        onPathCost = b.comment("Custo multiplicativo sobre minecolonies:pathblocks (menor = mais preferido).")
                .defineInRange("onPathCost", 0.15D, 0.01D, 1.0D);
        pathSearchRange = b.comment("Raio de busca do PathJobMoveToLocation por trecho.")
                .defineInRange("pathSearchRange", 200, 32, 1000);
        maxWaypoints = b.comment("Máximo de waypoints intermediários por rota.")
                .defineInRange("maxWaypoints", 8, 0, 32);
        maxCargoChecksPerSecond = b.comment("Limite de verificações de reconciliação pendente por segundo.")
                .defineInRange("maxCargoChecksPerSecond", 4, 1, 20);
        b.pop();
        SPEC = b.build();
    }

    private ColonyLogisticsConfig()
    {
    }

    public static void register()
    {
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC, "colonylogistics-common.toml");
    }
}
