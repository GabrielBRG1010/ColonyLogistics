package com.pontozerus.colonylogistics.logistics;

import com.pontozerus.colonylogistics.domain.CargoEntry;
import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.domain.DeliveryManifest;
import com.pontozerus.colonylogistics.network.WarehouseActiveEntry;
import com.pontozerus.colonylogistics.network.WarehouseSnapshotMessage;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.List;

/** Monta o snapshot exibido exclusivamente na aba da Warehouse, filtrado pela colônia. */
public final class WarehouseSnapshotService
{
    private WarehouseSnapshotService()
    {
    }

    public static WarehouseSnapshotMessage build(final ServerLevel level, final int colonyId, final String status)
    {
        final DeliveryManager manager = DeliveryManager.get(level);
        final List<DeliveryHistoryEntry> history = new ArrayList<>();
        for (final DeliveryHistoryEntry e : manager.getHistory())
        {
            if (e.involves(colonyId))
            {
                history.add(e);
            }
        }
        final List<WarehouseActiveEntry> active = new ArrayList<>();
        for (final DeliveryManifest m : manager.getManifests())
        {
            if (m.isTerminal()
                    || (m.getOriginColonyId() != colonyId && m.getDestColonyId() != colonyId))
            {
                continue;
            }
            active.add(new WarehouseActiveEntry(m.getId(), m.getKind(), m.getState(),
                    m.getOriginColonyId(), m.getDestColonyId(), summarize(m.getCargo()),
                    m.getTotalItems(), m.getCourierCitizenId() == null ? "-" : String.valueOf(m.getCourierCitizenId())));
        }
        return new WarehouseSnapshotMessage(colonyId, status == null ? "" : status, history, active);
    }

    private static String summarize(final List<CargoEntry> cargo)
    {
        if (cargo.isEmpty())
        {
            return "-";
        }
        final CargoEntry first = cargo.get(0);
        return cargo.size() == 1
                ? first.count() + "x " + first.itemId()
                : first.count() + "x " + first.itemId() + " (+" + (cargo.size() - 1) + ")";
    }
}
