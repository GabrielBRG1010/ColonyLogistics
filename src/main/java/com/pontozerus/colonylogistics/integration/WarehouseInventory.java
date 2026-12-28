package com.pontozerus.colonylogistics.integration;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.api.tileentities.AbstractTileEntityRack;
import com.minecolonies.api.tileentities.AbstractTileEntityWareHouse;
import com.minecolonies.api.util.Tuple;
import com.minecolonies.core.tileentities.TileEntityWareHouse;
import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.storage.ManifestSerializer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;

/**
 * Acesso transacional aos racks da Warehouse do MineColonies (Fase 1 MVP).
 * Nunca carrega chunks à força: se o chunk não estiver carregado, reporta indisponível.
 * Toda extração valida disponibilidade antes de tocar nos handlers e reverte em caso de falha.
 */
public final class WarehouseInventory
{
    private final ServerLevel level;
    private final IColony colony;

    public WarehouseInventory(final ServerLevel level, final IColony colony)
    {
        this.level = level;
        this.colony = colony;
    }

    public boolean isLoaded()
    {
        final BlockPos pos = ColonyAccess.warehousePos(colony);
        return pos != null && level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4) && warehouseTE() != null;
    }

    public BlockPos position()
    {
        return ColonyAccess.warehousePos(colony);
    }

    private AbstractTileEntityWareHouse warehouseTE()
    {
        final IWareHouse wh = ColonyAccess.firstWarehouse(colony);
        return wh == null ? null : wh.getTileEntity();
    }

    /** Fotografia da carga contida nos racks da Warehouse (não força carregamento). */
    public List<CargoEntry> snapshot()
    {
        if (!isLoaded())
        {
            return List.of();
        }
        final List<ItemStack> stacks = new ArrayList<>();
        for (final Tuple<ItemStack, BlockPos> t : warehouseTE().getMatchingItemStacksInWarehouse(s -> true))
        {
            stacks.add(t.getA());
        }
        return ManifestSerializer.toCargoEntries(stacks);
    }

    public boolean contains(final List<CargoEntry> cargo)
    {
        if (!isLoaded())
        {
            return false;
        }
        final List<AvailableStack> available = availableStacks();
        for (final ItemStack wanted : ManifestSerializer.toItemStacks(cargo))
        {
            int remaining = wanted.getCount();
            for (final AvailableStack a : available)
            {
                if (a.remaining <= 0 || !ItemStack.isSameItemSameTags(a.stack, wanted))
                {
                    continue;
                }
                final int take = Math.min(remaining, a.remaining);
                a.remaining -= take;
                remaining -= take;
                if (remaining == 0)
                {
                    break;
                }
            }
            if (remaining > 0)
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Remove exatamente a carga solicitada dos racks da Warehouse. Em caso de falha
     * parcial, devolve as pilhas já extraídas antes de lançar.
     */
    public List<ItemStack> extract(final List<CargoEntry> cargo)
    {
        if (!contains(cargo))
        {
            throw new IllegalStateException("Warehouse não possui a carga completa solicitada");
        }
        return extractAllocated(ManifestSerializer.toItemStacks(cargo), availableStacks());
    }

    /** Insere pilhas nos racks da Warehouse; retorna false e reverte se não couber tudo. */
    public boolean insert(final List<ItemStack> stacks)
    {
        if (!isLoaded() || !(warehouseTE() instanceof TileEntityWareHouse te))
        {
            return false;
        }
        final List<RollbackEntry> inserted = new ArrayList<>();
        try
        {
            for (final ItemStack original : stacks)
            {
                if (original.isEmpty())
                {
                    continue;
                }
                ItemStack remaining = original.copy();
                final IItemHandler handler = handlerForInsert(te, remaining);
                if (handler == null)
                {
                    restore(inserted);
                    return false;
                }
                for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++)
                {
                    final ItemStack before = handler.getStackInSlot(slot).copy();
                    final ItemStack leftover = handler.insertItem(slot, remaining, false);
                    final int moved = remaining.getCount() - leftover.getCount();
                    if (moved > 0)
                    {
                        inserted.add(new RollbackEntry(handler, slot, before));
                        remaining.setCount(leftover.getCount());
                    }
                }
                if (!remaining.isEmpty())
                {
                    restore(inserted);
                    return false;
                }
            }
            return true;
        }
        finally
        {
            te.setChanged();
        }
    }

    /** Alias semântico para uso em transações: retorna false e reverte se não couber tudo. */
    public static boolean insertOrFail(final WarehouseInventory inv, final List<ItemStack> stacks)
    {
        return inv != null && inv.insert(stacks);
    }

    private IItemHandler handlerForInsert(final TileEntityWareHouse te, final ItemStack stack)
    {
        final var rackBlockEntity = te.getRackForStack(stack);
        if (rackBlockEntity instanceof AbstractTileEntityRack rack)
        {
            return rack.getInventory();
        }
        final var cap = te.getCapability(ForgeCapabilities.ITEM_HANDLER, null);
        return cap.isPresent() ? cap.orElseThrow(() -> new IllegalStateException("Sem handler de item na Warehouse")) : null;
    }

    private List<ItemStack> extractAllocated(final List<ItemStack> wanted, final List<AvailableStack> available)
    {
        final List<ItemStack> result = new ArrayList<>();
        final List<RollbackEntry> taken = new ArrayList<>();
        try
        {
            for (final ItemStack w : wanted)
            {
                int remaining = w.getCount();
                for (final AvailableStack a : available)
                {
                    if (a.remaining <= 0 || !ItemStack.isSameItemSameTags(a.stack, w))
                    {
                        continue;
                    }
                    for (final SlotRef ref : a.slots)
                    {
                        if (remaining == 0 || ref.remaining <= 0)
                        {
                            continue;
                        }
                        final int take = Math.min(remaining, ref.remaining);
                        final IItemHandler handler = a.handler;
                        final ItemStack before = handler.getStackInSlot(ref.slot).copy();
                        final ItemStack got = handler.extractItem(ref.slot, take, false);
                        if (got.isEmpty() || got.getCount() != take)
                        {
                            throw new IllegalStateException("Extração parcial inesperada do rack");
                        }
                        taken.add(new RollbackEntry(handler, ref.slot, before));
                        result.add(got);
                        ref.remaining -= take;
                        a.remaining -= take;
                        remaining -= take;
                    }
                    if (remaining == 0)
                    {
                        break;
                    }
                }
                if (remaining > 0)
                {
                    throw new IllegalStateException("Falha ao extrair carga completa da Warehouse");
                }
            }
            return result;
        }
        catch (final RuntimeException e)
        {
            restore(taken);
            throw e;
        }
    }

    private static void restore(final List<RollbackEntry> entries)
    {
        for (int i = entries.size() - 1; i >= 0; i--)
        {
            final RollbackEntry e = entries.get(i);
            if (e.handler() instanceof net.minecraftforge.items.IItemHandlerModifiable modifiable)
            {
                modifiable.setStackInSlot(e.slot(), e.before());
            }
            else
            {
                final int current = e.handler().getStackInSlot(e.slot()).getCount();
                final int delta = current - e.before().getCount();
                if (delta > 0)
                {
                    e.handler().extractItem(e.slot(), delta, false);
                }
                if (!e.before().isEmpty())
                {
                    final ItemStack leftover = e.handler().insertItem(e.slot(), e.before(), false);
                    if (!leftover.isEmpty())
                    {
                        com.mojang.logging.LogUtils.getLogger().error("Falha ao reverter slot do rack: {} restante(s)", leftover.getCount());
                    }
                }
            }
        }
    }

    private List<AvailableStack> availableStacks()
    {
        final List<AvailableStack> result = new ArrayList<>();
        if (!isLoaded())
        {
            return result;
        }
        for (final Tuple<ItemStack, BlockPos> t : warehouseTE().getMatchingItemStacksInWarehouse(s -> true))
        {
            final BlockPos rackPos = t.getB();
            final var be = level.getBlockEntity(rackPos);
            if (!(be instanceof AbstractTileEntityRack rack))
            {
                continue;
            }
            final IItemHandler handler = rack.getInventory();
            final List<SlotRef> slots = new ArrayList<>();
            int total = 0;
            for (int i = 0; i < handler.getSlots(); i++)
            {
                final ItemStack s = handler.getStackInSlot(i);
                if (!s.isEmpty() && ItemStack.isSameItemSameTags(s, t.getA()))
                {
                    slots.add(new SlotRef(i, s.getCount()));
                    total += s.getCount();
                }
            }
            result.add(new AvailableStack(t.getA().copy(), rackPos, handler, slots, total));
        }
        return result;
    }

    private static final class SlotRef
    {
        final int slot;
        int remaining;

        SlotRef(final int slot, final int remaining)
        {
            this.slot = slot;
            this.remaining = remaining;
        }
    }

    private static final class AvailableStack
    {
        final ItemStack stack;
        final BlockPos rackPos;
        final IItemHandler handler;
        final List<SlotRef> slots;
        int remaining;

        AvailableStack(final ItemStack stack, final BlockPos rackPos, final IItemHandler handler,
                       final List<SlotRef> slots, final int remaining)
        {
            this.stack = stack;
            this.rackPos = rackPos;
            this.handler = handler;
            this.slots = slots;
            this.remaining = remaining;
        }
    }

    private record RollbackEntry(IItemHandler handler, int slot, ItemStack before)
    {
    }

}
