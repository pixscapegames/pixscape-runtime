package games.pixscape.runtime.service;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.IntMap;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.RenderAPI.Placement;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.DrawList;
import games.pixscape.runtime.render.DynamicEntityRenderState;
import games.pixscape.runtime.render.RenderSourceDomain;
import games.pixscape.runtime.system.RenderBuildDrawListSystem;

/** INTERNAL. Sparse scene registrations and frame-local references, never quad payloads. */
public final class EntityDrawings {
    static final class Group {
        final EntityRef target;
        ActorData actor;
        final IntArray slots = new IntArray(2);
        DrawingBatch.World replacement;
        int registrations;
        int before;
        boolean recording;
        boolean nativeImage;

        Group(EntityRef target) {
            this.target = target;
        }

        int size() {
            return slots.size + (nativeImage ? 1 : 0);
        }
    }

    private final IntMap<Group> byEntity = new IntMap<>();
    private final Array<DrawingBatch.World> ranges = new Array<>();
    private final Array<Group> active = new Array<>();
    // Recycled IDs may leave an older registration pending retirement outside the map.
    private int registrations;
    private int first, cursor;
    private IntMap<Group> byVfx;
    int actorCount;

    void registerActor(JavaActor batch) {
        if (byVfx == null) {
            byVfx = new IntMap<>();
        }
        batch.group = new Group(null);
        batch.group.actor = batch.data;
        registrations++;
        actorCount++;
    }

    void activate(JavaActor batch) {
        batch.group.recording = true;
        active.add(batch.group);
    }

    /** INTERNAL. Only the first admitted member carries the group through composition. */
    public ActorData actor(int slot) {
        Group group = byVfx == null ? null : byVfx.get(slot);
        return group == null ? null : group.actor;
    }

    private Group resolve(byte domain, int slot, DynamicEntityRenderState state) {
        if (domain == RenderSourceDomain.SOURCE_ECS) {
            return byEntity.get(state.entityIdForSlot(slot));
        }
        return domain == RenderSourceDomain.SOURCE_VFX && byVfx != null ? byVfx.get(slot) : null;
    }

    void register(DrawingBatch.World batch, EntityRef target, Placement placement) {
        int id = target.entityId();
        Group group = byEntity.get(id);
        if (group == null || !group.target.exists()) {
            group = new Group(target);
            byEntity.put(id, group);
        }
        if (placement == Placement.REPLACE) {
            if (group.replacement != null && !group.replacement.disposed) {
                throw new IllegalStateException("Active replacement for entity " + id);
            }
            group.replacement = batch;
        }
        batch.group = group;
        batch.placement = placement;
        group.registrations++;
        registrations++;
    }

    void release(DrawingBatch.World batch) {
        Group group = batch.group;
        registrations--;
        if (group.actor != null) {
            if (--actorCount == 0) {
                byVfx = null;
            }
            return;
        }
        if (group.replacement == batch) {
            group.replacement = null;
        }
        int id = group.target.entityId();
        if (--group.registrations == 0 && byEntity.get(id) == group) {
            byEntity.remove(id);
        }
    }

    boolean empty() {
        return registrations == 0;
    }

    void begin(int freeCount) {
        first = freeCount;
        cursor = 0;
    }

    boolean prepare(DrawingBatch.World batch, RenderBuildDrawListSystem boundary) {
        Group group = batch.group;
        if (!group.target.exists()) {
            batch.dispose();
            return false;
        }
        DynamicEntityRenderState state = boundary.getDynamicEntityRenderState();
        int slot = state.renderSlotForEntity(group.target.entityId());
        if (!boundary.canRepresent(slot)) {
            return false;
        }
        if (!group.recording) {
            group.recording = true;
            group.nativeImage = state.visible[slot];
            active.add(group);
        }
        if (batch.placement == Placement.REPLACE) {
            group.nativeImage = false;
        }
        batch.layer = state.layerIndex[slot];
        batch.z = state.z[slot];
        batch.pass = BlendMode.fromId(state.blend[slot]).passId();
        return true;
    }

    void recorded(DrawingBatch.World batch, int end) {
        batch.end = end;
        ranges.add(batch);
    }

    /** Admission walks immutable ranges in insertion order. Each range is advanced at most once. */
    public boolean admit(int slot, games.pixscape.runtime.render.RenderCompositionList composition) {
        if (slot < first) {
            return false;
        }
        while (slot >= ranges.get(cursor).end) {
            cursor++;
        }
        DrawingBatch.World batch = ranges.get(cursor);
        Group group = batch.group;
        if (group.actor != null && group.slots.size == 0) {
            if (byVfx.put(slot, group) != null) {
                throw new IllegalStateException("Duplicate live VFX anchor " + slot);
            }
            composition.captureActor(slot, group.actor.layer, batch.z);
        }
        group.slots.add(slot);
        if (batch.placement == Placement.BEFORE) {
            group.before++;
        }
        return true;
    }

    public boolean drawsNative(int entity, boolean nativeVisible) {
        Group group = byEntity.get(entity);
        return group != null && group.recording ? group.nativeImage : nativeVisible;
    }

    public boolean visible(int entity, boolean nativeVisible) {
        Group group = byEntity.get(entity);
        return group != null && group.recording ? group.size() != 0 : nativeVisible;
    }

    /** Each retained logical anchor expands to at least one entry. Backward writing is safe. */
    public void expand(DrawList list, DynamicEntityRenderState state) {
        int size = list.size;
        for (int i = 0; i < list.size; i++) {
            Group group = resolve(list.sourceDomain[i], list.sourceSlot[i], state);
            if (group != null && group.recording) {
                size += group.size() - 1;
            }
        }
        list.ensureCapacity(size);
        int write = size;
        for (int i = list.size - 1; i >= 0; i--) {
            int slot = list.sourceSlot[i];
            byte domain = list.sourceDomain[i];
            Group group = resolve(domain, slot, state);
            if (group == null || !group.recording) {
                list.sourceDomain[--write] = domain;
                list.sourceSlot[write] = slot;
                continue;
            }
            write -= group.size();
            int pos = write;
            for (int k = 0; k < group.slots.size; k++) {
                if (group.nativeImage && k == group.before) {
                    pos++;
                }
                list.sourceDomain[pos] = RenderSourceDomain.SOURCE_VFX;
                list.sourceSlot[pos++] = group.slots.items[k];
            }
            if (group.nativeImage) {
                list.sourceDomain[write + group.before] = domain;
                list.sourceSlot[write + group.before] = slot;
            }
        }
        list.size = size;
    }

    void finish() {
        for (int i = 0; i < active.size; i++) {
            Group group = active.get(i);
            group.recording = false;
            group.before = 0;
            if (group.actor != null && group.slots.size > 0) {
                byVfx.remove(group.slots.first());
            }
            group.slots.clear();
        }
        active.clear();
        ranges.clear();
    }
}
