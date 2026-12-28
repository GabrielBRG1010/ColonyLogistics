package com.pontozerus.colonylogistics.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.logistics.DeliveryManager;
import com.pontozerus.colonylogistics.storage.ManifestSerializer;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.UUID;

/**
 * Comandos administrativos / de teste. Por decisão do patch, nenhuma informação de
 * entregas, carga ou histórico é exibida no chat: os detalhes ficam somente na aba
 * Colony Logistics da Warehouse.
 */
public final class CommandEntrega
{
    private static final String HINT = "Informações disponíveis somente na aba Colony Logistics da Warehouse.";

    private CommandEntrega()
    {
    }

    public static void register(final CommandDispatcher<CommandSourceStack> dispatcher)
    {
        dispatcher.register(Commands.literal("entrega")
                .then(Commands.literal("enviar")
                        .then(Commands.argument("origem", IntegerArgumentType.integer(0))
                                .then(Commands.argument("destino", IntegerArgumentType.integer(0))
                                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                                .then(Commands.argument("quantidade", IntegerArgumentType.integer(1, 6400))
                                                        .executes(ctx -> create(ctx, false)))))))
                .then(Commands.literal("pedir")
                        .then(Commands.argument("origem", IntegerArgumentType.integer(0))
                                .then(Commands.argument("destino", IntegerArgumentType.integer(0))
                                        .then(Commands.argument("item", ResourceLocationArgument.id())
                                                .then(Commands.argument("quantidade", IntegerArgumentType.integer(1, 6400))
                                                        .executes(ctx -> create(ctx, true)))))))
                .then(Commands.literal("cancelar")
                        .then(Commands.argument("id", UuidArgument.uuid())
                                .executes(CommandEntrega::cancel)))
                .then(Commands.literal("status")
                        .then(Commands.argument("id", UuidArgument.uuid())
                                .executes(CommandEntrega::hintOnly)))
                .then(Commands.literal("lista")
                        .executes(CommandEntrega::hintOnly))
                .then(Commands.literal("auditoria")
                        .executes(CommandEntrega::hintOnly)));
    }

    private static int create(final CommandContext<CommandSourceStack> ctx, final boolean pickup)
    {
        final int origin = IntegerArgumentType.getInteger(ctx, "origem");
        final int dest = IntegerArgumentType.getInteger(ctx, "destino");
        final ResourceLocation itemId = ResourceLocationArgument.getId(ctx, "item");
        final int count = IntegerArgumentType.getInteger(ctx, "quantidade");
        final Item item = BuiltInRegistries.ITEM.get(itemId);
        if (item == null)
        {
            ctx.getSource().sendFailure(Component.literal("Item desconhecido"));
            return 0;
        }
        final List<CargoEntry> cargo = ManifestSerializer.toCargoEntries(List.of(new ItemStack(item, count)));
        final DeliveryManager manager = DeliveryManager.get(ctx.getSource().getLevel());
        try
        {
            if (pickup)
            {
                manager.createPickup(origin, dest, cargo);
            }
            else
            {
                manager.createSend(origin, dest, cargo);
            }
            ctx.getSource().sendSuccess(() -> Component.literal(HINT), false);
            return 1;
        }
        catch (final RuntimeException e)
        {
            ctx.getSource().sendFailure(Component.literal(HINT));
            LogUtils.getLogger().error("ColonyLogistics: falha no comando /entrega", e);
            return 0;
        }
    }

    private static int cancel(final CommandContext<CommandSourceStack> ctx)
    {
        final UUID id = UuidArgument.getUuid(ctx, "id");
        final DeliveryManager manager = DeliveryManager.get(ctx.getSource().getLevel());
        try
        {
            manager.cancel(id);
            ctx.getSource().sendSuccess(() -> Component.literal(HINT), false);
            return 1;
        }
        catch (final RuntimeException e)
        {
            ctx.getSource().sendFailure(Component.literal(HINT));
            return 0;
        }
    }

    private static int hintOnly(final CommandContext<CommandSourceStack> ctx)
    {
        ctx.getSource().sendSuccess(() -> Component.literal(HINT), false);
        return 1;
    }
}
