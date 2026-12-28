package com.pontozerus.colonylogistics.logistics;

/** Nível 1 — colono a pé, sem montaria nem baú adicional. */
public final class FootTransportMode implements TransportMode
{
    public static final String ID = "foot";
    public static final FootTransportMode INSTANCE = new FootTransportMode();

    private FootTransportMode()
    {
    }

    @Override
    public String id()
    {
        return ID;
    }

    @Override
    public int capacity()
    {
        return 512;
    }

    @Override
    public double simulatedBlocksPerTick()
    {
        return 0.07D; // ~4.2 blocos/segundo, equivalente a caminhada de colono
    }

    @Override
    public double arrivalRadius()
    {
        return 2.5D;
    }
}
