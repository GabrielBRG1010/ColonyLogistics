package com.pontozerus.colonylogistics.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Manifesto de Carga imutável: fonte de verdade persistida em SavedData.
 * Nenhuma mutação ocorre sem passar por {@link DeliveryStateMachine} e {@link CargoLedger}.
 */
public final class DeliveryManifest
{
    private final UUID id;
    private final DeliveryKind kind;
    private final int originColonyId;
    private final int destColonyId;
    private final String dimension;
    private final List<CargoEntry> cargo;
    private final DeliveryState state;
    private final String transportModeId;
    private final Integer courierCitizenId;
    private final Integer courierEntityId;
    private final List<RoutePoint> waypoints;
    private final int activeLegIndex;
    private final long createdAt;
    private final long updatedAt;
    private final long lastProgressTick;
    private final RoutePoint deathPos;
    private final String lastError;

    private DeliveryManifest(final Builder b)
    {
        this.id = Objects.requireNonNull(b.id, "id");
        this.kind = Objects.requireNonNull(b.kind, "kind");
        this.originColonyId = b.originColonyId;
        this.destColonyId = b.destColonyId;
        if (originColonyId == destColonyId)
        {
            throw new IllegalArgumentException("Origem e destino não podem ser a mesma colônia");
        }
        this.dimension = Objects.requireNonNull(b.dimension, "dimension");
        if (dimension.isBlank())
        {
            throw new IllegalArgumentException("dimension não pode ser vazia");
        }
        this.cargo = CargoEntry.merge(b.cargo);
        if (this.cargo.isEmpty())
        {
            throw new IllegalArgumentException("Manifesto exige ao menos uma linha de carga");
        }
        this.state = Objects.requireNonNull(b.state, "state");
        this.transportModeId = Objects.requireNonNull(b.transportModeId, "transportModeId");
        this.courierCitizenId = b.courierCitizenId;
        this.courierEntityId = b.courierEntityId;
        this.waypoints = List.copyOf(b.waypoints);
        if (b.activeLegIndex < 0)
        {
            throw new IllegalArgumentException("activeLegIndex não pode ser negativo");
        }
        this.activeLegIndex = b.activeLegIndex;
        this.createdAt = b.createdAt;
        this.updatedAt = b.updatedAt;
        this.lastProgressTick = b.lastProgressTick;
        this.deathPos = b.deathPos;
        this.lastError = b.lastError == null ? "" : b.lastError;
    }

    public static Builder builder(final UUID id, final DeliveryKind kind, final int originColonyId,
                                  final int destColonyId, final String dimension, final List<CargoEntry> cargo)
    {
        return new Builder(id, kind, originColonyId, destColonyId, dimension, cargo);
    }

    public Builder toBuilder()
    {
        return new Builder(this);
    }

    public UUID getId()
    {
        return id;
    }

    public DeliveryKind getKind()
    {
        return kind;
    }

    public int getOriginColonyId()
    {
        return originColonyId;
    }

    public int getDestColonyId()
    {
        return destColonyId;
    }

    public String getDimension()
    {
        return dimension;
    }

    public List<CargoEntry> getCargo()
    {
        return cargo;
    }

    public int getTotalItems()
    {
        return CargoEntry.totalCount(cargo);
    }

    public DeliveryState getState()
    {
        return state;
    }

    public String getTransportModeId()
    {
        return transportModeId;
    }

    public Integer getCourierCitizenId()
    {
        return courierCitizenId;
    }

    public Integer getCourierEntityId()
    {
        return courierEntityId;
    }

    public List<RoutePoint> getWaypoints()
    {
        return waypoints;
    }

    public int getActiveLegIndex()
    {
        return activeLegIndex;
    }

    public long getCreatedAt()
    {
        return createdAt;
    }

    public long getUpdatedAt()
    {
        return updatedAt;
    }

    public long getLastProgressTick()
    {
        return lastProgressTick;
    }

    public RoutePoint getDeathPos()
    {
        return deathPos;
    }

    public String getLastError()
    {
        return lastError;
    }

    public boolean isTerminal()
    {
        return state.isTerminal();
    }

    @Override
    public boolean equals(final Object obj)
    {
        if (this == obj)
        {
            return true;
        }
        if (!(obj instanceof DeliveryManifest other))
        {
            return false;
        }
        return id.equals(other.id)
                && kind == other.kind
                && originColonyId == other.originColonyId
                && destColonyId == other.destColonyId
                && dimension.equals(other.dimension)
                && cargo.equals(other.cargo)
                && state == other.state
                && transportModeId.equals(other.transportModeId)
                && Objects.equals(courierCitizenId, other.courierCitizenId)
                && Objects.equals(courierEntityId, other.courierEntityId)
                && waypoints.equals(other.waypoints)
                && activeLegIndex == other.activeLegIndex
                && createdAt == other.createdAt
                && updatedAt == other.updatedAt
                && lastProgressTick == other.lastProgressTick
                && Objects.equals(deathPos, other.deathPos)
                && lastError.equals(other.lastError);
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(id, kind, originColonyId, destColonyId, dimension, cargo, state,
                transportModeId, courierCitizenId, courierEntityId, waypoints, activeLegIndex,
                createdAt, updatedAt, lastProgressTick, deathPos, lastError);
    }

    public static final class Builder
    {
        private UUID id;
        private DeliveryKind kind;
        private int originColonyId;
        private int destColonyId;
        private String dimension;
        private List<CargoEntry> cargo = new ArrayList<>();
        private DeliveryState state = DeliveryState.PREPARING;
        private String transportModeId = "foot";
        private Integer courierCitizenId;
        private Integer courierEntityId;
        private List<RoutePoint> waypoints = new ArrayList<>();
        private int activeLegIndex = 0;
        private long createdAt;
        private long updatedAt;
        private long lastProgressTick;
        private RoutePoint deathPos;
        private String lastError = "";

        private Builder(final UUID id, final DeliveryKind kind, final int originColonyId,
                        final int destColonyId, final String dimension, final List<CargoEntry> cargo)
        {
            this.id = id;
            this.kind = kind;
            this.originColonyId = originColonyId;
            this.destColonyId = destColonyId;
            this.dimension = dimension;
            this.cargo = new ArrayList<>(cargo);
        }

        private Builder(final DeliveryManifest m)
        {
            this.id = m.id;
            this.kind = m.kind;
            this.originColonyId = m.originColonyId;
            this.destColonyId = m.destColonyId;
            this.dimension = m.dimension;
            this.cargo = new ArrayList<>(m.cargo);
            this.state = m.state;
            this.transportModeId = m.transportModeId;
            this.courierCitizenId = m.courierCitizenId;
            this.courierEntityId = m.courierEntityId;
            this.waypoints = new ArrayList<>(m.waypoints);
            this.activeLegIndex = m.activeLegIndex;
            this.createdAt = m.createdAt;
            this.updatedAt = m.updatedAt;
            this.lastProgressTick = m.lastProgressTick;
            this.deathPos = m.deathPos;
            this.lastError = m.lastError;
        }

        public Builder state(final DeliveryState state)
        {
            this.state = state;
            return this;
        }

        public Builder transportModeId(final String transportModeId)
        {
            this.transportModeId = transportModeId;
            return this;
        }

        public Builder courier(final Integer citizenId, final Integer entityId)
        {
            this.courierCitizenId = citizenId;
            this.courierEntityId = entityId;
            return this;
        }

        public Builder waypoints(final List<RoutePoint> waypoints)
        {
            this.waypoints = new ArrayList<>(waypoints);
            return this;
        }

        public Builder activeLegIndex(final int activeLegIndex)
        {
            this.activeLegIndex = activeLegIndex;
            return this;
        }

        public Builder timestamps(final long createdAt, final long updatedAt, final long lastProgressTick)
        {
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
            this.lastProgressTick = lastProgressTick;
            return this;
        }

        public Builder deathPos(final RoutePoint deathPos)
        {
            this.deathPos = deathPos;
            return this;
        }

        public Builder lastError(final String lastError)
        {
            this.lastError = lastError;
            return this;
        }

        public DeliveryManifest build()
        {
            return new DeliveryManifest(this);
        }
    }
}
