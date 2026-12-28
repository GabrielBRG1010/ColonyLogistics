package com.pontozerus.colonylogistics.gui;

import com.ldtteam.blockui.controls.Button;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.controls.TextField;
import com.ldtteam.blockui.views.ScrollingList;
import com.minecolonies.core.client.gui.AbstractModuleWindow;
import com.pontozerus.colonylogistics.domain.DeliveryHistoryEntry;
import com.pontozerus.colonylogistics.network.ColonyLogisticsNetwork;
import com.pontozerus.colonylogistics.network.WarehouseActionMessage;
import com.pontozerus.colonylogistics.network.WarehouseActiveEntry;
import com.pontozerus.colonylogistics.network.WarehouseSnapshotMessage;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.UUID;

/**
 * Aba nativa da Warehouse no estilo MineColonies (papel de builder, botões medium e
 * listas roláveis). Toda informação de logística fica aqui; nenhum detalhe é enviado ao chat.
 */
public final class WindowWarehouseLogistics extends AbstractModuleWindow<WarehouseLogisticsModuleView>
{
    public static final ResourceLocation LAYOUT = ResourceLocation.tryBuild(
            "colonylogistics", "gui/layouthuts/layoutwarehouselogistics.xml");

    private static volatile WindowWarehouseLogistics activeWindow;

    private final int colonyId;
    private List<DeliveryHistoryEntry> history = List.of();
    private List<WarehouseActiveEntry> active = List.of();

    public WindowWarehouseLogistics(final WarehouseLogisticsModuleView moduleView)
    {
        super(moduleView, LAYOUT);
        this.colonyId = moduleView.getColony().getID();
        registerButton("send", this::send);
        registerButton("pickup", this::pickup);
        registerButton("refresh", this::requestRefresh);
        registerButton("close", this::close);
    }

    @Override
    public void onOpened()
    {
        super.onOpened();
        activeWindow = this;
        requestRefresh();
    }

    @Override
    public void onClosed()
    {
        if (activeWindow == this)
        {
            activeWindow = null;
        }
        super.onClosed();
    }

    /** Chamado pelo handler do pacote {@link WarehouseSnapshotMessage} no cliente. */
    public static void applySnapshot(final WarehouseSnapshotMessage msg)
    {
        final WindowWarehouseLogistics window = activeWindow;
        if (window != null && window.colonyId == msg.colonyId())
        {
            window.update(msg);
        }
    }

    private void update(final WarehouseSnapshotMessage msg)
    {
        this.history = msg.history();
        this.active = msg.active();
        final Text status = findPaneOfTypeByID("status", Text.class);
        if (status != null)
        {
            status.setText(Component.literal(msg.status()));
        }
        final ScrollingList activeList = findPaneOfTypeByID("active", ScrollingList.class);
        if (activeList != null)
        {
            activeList.setDataProvider(this::activeCount, this::updateActiveRow);
            activeList.refreshElementPanes();
        }
        final ScrollingList historyList = findPaneOfTypeByID("history", ScrollingList.class);
        if (historyList != null)
        {
            historyList.setDataProvider(this::historyCount, this::updateHistoryRow);
            historyList.refreshElementPanes();
        }
    }

    private int activeCount()
    {
        return active.size();
    }

    private int historyCount()
    {
        return history.size();
    }

    private void updateActiveRow(final int index, final com.ldtteam.blockui.Pane pane)
    {
        if (index < 0 || index >= active.size())
        {
            return;
        }
        final WarehouseActiveEntry entry = active.get(index);
        final Text label = pane.findPaneOfTypeByID("activeText", Text.class);
        if (label != null)
        {
            label.setText(Component.literal(entry.state() + " " + entry.itemSummary()
                    + " [" + entry.originColonyId() + "->" + entry.destColonyId() + "]"));
        }
        final Button cancelButton = pane.findPaneOfTypeByID("cancelDelivery", Button.class);
        if (cancelButton != null)
        {
            cancelButton.setHandler(b -> sendAction("CANCEL", "", 0, 0, entry.manifestId()));
        }
    }

    private void updateHistoryRow(final int index, final com.ldtteam.blockui.Pane pane)
    {
        if (index < 0 || index >= history.size())
        {
            return;
        }
        final DeliveryHistoryEntry entry = history.get(index);
        final Text line1 = pane.findPaneOfTypeByID("line1", Text.class);
        final Text line2 = pane.findPaneOfTypeByID("line2", Text.class);
        if (line1 != null)
        {
            line1.setText(Component.literal(entry.directionFor(colonyId)
                    + " " + entry.count() + "x " + entry.itemId()));
        }
        if (line2 != null)
        {
            line2.setText(Component.literal("Colônia " + entry.peerColonyFor(colonyId)
                    + "  •  " + formatTime(entry.timestamp())));
        }
    }

    private static String formatTime(final long timestamp)
    {
        final long seconds = Math.max(0L, timestamp / 20L);
        final long hours = (seconds / 3600L) % 24L;
        final long minutes = (seconds / 60L) % 60L;
        return String.format("%02d:%02d", hours, minutes);
    }

    private void send()
    {
        submit("SEND");
    }

    private void pickup()
    {
        submit("PICKUP");
    }

    private void submit(final String action)
    {
        final TextField peerField = findPaneOfTypeByID("peer", TextField.class);
        final TextField itemField = findPaneOfTypeByID("item", TextField.class);
        final TextField qtyField = findPaneOfTypeByID("qty", TextField.class);
        if (peerField == null || itemField == null || qtyField == null)
        {
            return;
        }
        int peer;
        int qty;
        try
        {
            peer = Integer.parseInt(peerField.getText().trim());
            qty = Integer.parseInt(qtyField.getText().trim());
        }
        catch (final NumberFormatException e)
        {
            final Text status = findPaneOfTypeByID("status", Text.class);
            if (status != null)
            {
                status.setText(Component.literal("Colônia e quantidade devem ser números"));
            }
            return;
        }
        sendAction(action, itemField.getText().trim(), qty, peer, null);
    }

    private void requestRefresh()
    {
        sendAction("REFRESH", "", 0, 0, null);
    }

    private void sendAction(final String action, final String itemId, final int count,
                            final int peerColonyId, final UUID manifestId)
    {
        ColonyLogisticsNetwork.sendToServer(new WarehouseActionMessage(
                colonyId, buildingView.getID(), action, itemId, count, peerColonyId, manifestId));
    }
}
