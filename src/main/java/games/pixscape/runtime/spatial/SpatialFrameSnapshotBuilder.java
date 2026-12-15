package games.pixscape.runtime.spatial;

import games.pixscape.runtime.render.DrawList;
import games.pixscape.runtime.render.RenderSourceDomain;

import java.util.Arrays;

public final class SpatialFrameSnapshotBuilder {
    public int drawSize;
    public int actorCount;
    public int nonActorCount;
    public int bucketCount;
    public int[] actorOriginalBucket = new int[0];
    public int[] nonActorSlots = new int[0];
    public byte[] nonActorDomains = new byte[0];
    public int[] drawIndexToBucketBefore = new int[0];
    public int[] drawIndexToBucketAfter = new int[0];
    public boolean[] actorSlotMask = new boolean[0];
    private int[] actorIndexBySlot = new int[0];
    private int[] previousActorSlots = new int[0];
    private int previousActorCount;
    private com.badlogic.gdx.utils.IntIntMap actorByVfx;
    private int lastClearedActorSlotCount;

    public void build(DrawList drawList,
                      int slotCapacity,
                      SpatialActorCollector actors) {
        if (drawList == null) {
            throw new IllegalArgumentException("Source draw list is required.");
        }
        build(drawList.domainData(), drawList.data(), drawList.size, slotCapacity, actors);
    }

    public void build(byte[] sourceDomains,
                      int[] sourceSlots,
                      int sourceSize,
                      int slotCapacity,
                      SpatialActorCollector actors) {
        if (sourceDomains == null) {
            throw new IllegalArgumentException("Source draw domains are required.");
        }
        if (sourceSlots == null) {
            throw new IllegalArgumentException("Source draw slots are required.");
        }
        if (sourceSize < 0 || sourceSize > sourceSlots.length || sourceSize > sourceDomains.length) {
            throw new IllegalArgumentException("Invalid source draw-list size: " + sourceSize);
        }
        if (actors == null) {
            throw new IllegalArgumentException("Spatial actor snapshot is required.");
        }

        drawSize = sourceSize;
        actorCount = actors.actorCount;
        ensureCapacity(Math.max(slotCapacity, 0), sourceSize, actorCount);
        lastClearedActorSlotCount = previousActorCount;
        for (int actor = 0; actor < previousActorCount; actor++) {
            int slot = previousActorSlots[actor];
            actorSlotMask[slot] = false;
            actorIndexBySlot[slot] = -1;
        }
        previousActorCount = 0;
        if (actorByVfx != null && actorByVfx.size != 0) {
            actorByVfx.clear();
        }
        for (int actor = 0; actor < actors.actorCount; actor++) {
            int slot = actors.actorSlot[actor];
            if (actors.isJava(actor)) {
                if (actorByVfx == null) {
                    actorByVfx = new com.badlogic.gdx.utils.IntIntMap();
                }
                actorByVfx.put(slot, actor);
                continue;
            }
            if (slot >= 0 && slot < actorSlotMask.length) {
                actorSlotMask[slot] = true;
                actorIndexBySlot[slot] = actor;
                previousActorSlots[previousActorCount++] = slot;
            }
        }

        nonActorCount = 0;
        for (int drawIndex = 0; drawIndex < sourceSize; drawIndex++) {
            int slot = sourceSlots[drawIndex];
            byte domain = sourceDomains[drawIndex];
            drawIndexToBucketBefore[drawIndex] = nonActorCount;
            if (isActorEntry(domain, slot)) {
                int actor = domain == RenderSourceDomain.SOURCE_VFX ? actorByVfx.get(slot, -1) : actorIndexForSlot(slot);
                if (actor >= 0) actorOriginalBucket[actor] = nonActorCount;
            } else {
                nonActorDomains[nonActorCount] = domain;
                nonActorSlots[nonActorCount++] = slot;
            }
            drawIndexToBucketAfter[drawIndex] = nonActorCount;
        }
        bucketCount = nonActorCount + 1;
    }

    public boolean isActorSlot(int slot) {
        return slot >= 0 && slot < actorSlotMask.length && actorSlotMask[slot];
    }

    public boolean isActorEntry(byte domain, int slot) {
        return domain == RenderSourceDomain.SOURCE_ECS && isActorSlot(slot)
                || domain == RenderSourceDomain.SOURCE_VFX && actorByVfx != null && actorByVfx.containsKey(slot);
    }

    private int actorIndexForSlot(int slot) {
        return slot >= 0 && slot < actorIndexBySlot.length
                ? actorIndexBySlot[slot] : -1;
    }

    int lastClearedActorSlotCount() {
        return lastClearedActorSlotCount;
    }

    private void ensureCapacity(int slotCapacity, int drawCapacity, int actorCapacity) {
        if (slotCapacity > actorSlotMask.length) {
            int oldCapacity = actorSlotMask.length;
            int next = Math.max(8, actorSlotMask.length);
            while (slotCapacity > next) next <<= 1;
            boolean[] expanded = new boolean[next];
            System.arraycopy(actorSlotMask, 0, expanded, 0, actorSlotMask.length);
            actorSlotMask = expanded;
            actorIndexBySlot = grow(actorIndexBySlot, next);
            Arrays.fill(actorIndexBySlot, oldCapacity, next, -1);
        }
        if (drawCapacity > drawIndexToBucketBefore.length) {
            int next = Math.max(8, drawIndexToBucketBefore.length);
            while (drawCapacity > next) next <<= 1;
            drawIndexToBucketBefore = grow(drawIndexToBucketBefore, next);
            drawIndexToBucketAfter = grow(drawIndexToBucketAfter, next);
            nonActorSlots = grow(nonActorSlots, next);
            nonActorDomains = grow(nonActorDomains, next);
        }
        if (actorCapacity > actorOriginalBucket.length) {
            int next = Math.max(8, actorOriginalBucket.length);
            while (actorCapacity > next) next <<= 1;
            actorOriginalBucket = grow(actorOriginalBucket, next);
            previousActorSlots = grow(previousActorSlots, next);
        }
    }

    private static int[] grow(int[] source, int next) {
        int[] expanded = new int[next];
        System.arraycopy(source, 0, expanded, 0, source.length);
        return expanded;
    }

    private static byte[] grow(byte[] source, int next) {
        byte[] expanded = new byte[next];
        System.arraycopy(source, 0, expanded, 0, source.length);
        return expanded;
    }
}
