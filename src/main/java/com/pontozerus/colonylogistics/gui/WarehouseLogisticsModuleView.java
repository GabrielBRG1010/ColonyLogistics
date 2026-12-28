package com.pontozerus.colonylogistics.gui;

import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModuleView;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** View cliente da aba Colony Logistics, exibida como aba nativa da Warehouse. */
public final class WarehouseLogisticsModuleView extends AbstractBuildingModuleView
{
    public static final ResourceLocation ICON = ResourceLocation.tryBuild(
            "colonylogistics", "textures/gui/modules/warehouse_logistics.png");

    @Override
    public void deserialize(final FriendlyByteBuf buf)
    {
        // Sem estado: os dados vêm pelo canal dedicado ao abrir a aba.
    }

    @Override
    public boolean isPageVisible()
    {
        return true;
    }

    @Override
    public ResourceLocation getIconResourceLocation()
    {
        return ICON;
    }

    @Override
    public Component getDesc()
    {
        return Component.translatable("com.pontozerus.colonylogistics.gui.tab");
    }

    @Override
    public BOWindow getWindow()
    {
        return new WindowWarehouseLogistics(this);
    }
}
