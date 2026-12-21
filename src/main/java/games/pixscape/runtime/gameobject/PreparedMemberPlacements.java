package games.pixscape.runtime.gameobject;

import com.badlogic.gdx.math.Affine2;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntIntMap;
import com.badlogic.gdx.utils.IntSet;
import games.pixscape.runtime.api.MemberPlacement;
import games.pixscape.runtime.component.TransformComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.gameobject.GameObjectAsset.GameObjectEntityData;
import games.pixscape.runtime.gameobject.GameObjectAsset.TransformData;
import games.pixscape.runtime.hierarchy.GameObjectCompositionState;
import games.pixscape.runtime.hierarchy.GameObjectTransformMath;

/** Same parent-first order as PreparedMemberNames, with the root at slot zero. */
final class PreparedMemberPlacements {
    private final Node[] nodes;
    private final TransformComponent root = new TransformComponent();

    PreparedMemberPlacements(Array<GameObjectEntityData> ordered) {
        nodes = new Node[ordered.size];
        IntIntMap slots = new IntIntMap(ordered.size);
        TransformComponent local = new TransformComponent();
        for (int i = 0; i < nodes.length; i++) {
            GameObjectEntityData data = ordered.get(i);
            int parent = slots.get(data.parentSourceEntityId, -1);
            slots.put(data.sourceEntityId, i);
            TransformData t = data.transform;
            TransformComponent pose = i == 0 ? root : local;
            GameObjectRuntimeFragmentSpawner.copyTransform(t, pose);
            nodes[i] = new Node(data, pose, i, parent < 0 ? null : nodes[parent]);
        }
    }

    private static final class Node {
        final GameObjectEntityData data;
        final Affine2 relative = new Affine2();
        final float rotation, sx, sy;
        final int owner;
        final IntSet animations;

        Node(GameObjectEntityData data, TransformComponent pose, int slot, Node parent) {
            this.data = data;
            owner = GameObjectCompositionState.resolveSpatialOwner(slot,
                    data.spatialFootprint != null, parent == null ? -1 : parent.owner);
            if (data.animation != null) {
                animations = new IntSet(data.animation.animationAssetIds.size);
                animations.addAll(data.animation.animationAssetIds);
            } else {
                animations = null;
            }
            // Keep the root separate. Only its initial scale varies between queries.
            if (parent == null) {
                rotation = pose.rotationRad;
                sx = sy = 1f;
            } else {
                GameObjectTransformMath.toMemberFrame(pose, data.gameObject != null, relative);
                GameObjectTransformMath.multiply(parent.relative, relative, relative);
                rotation = parent.rotation + pose.rotationRad;
                sx = parent.sx * pose.scaleX;
                sy = parent.sx * pose.scaleY;
            }
        }

        float positionX(Affine2 f) {
            TransformData t = data.transform;
            return data.gameObject == null ? f.m02 : f.m02 - t.originX + f.m00 * t.originX + f.m01 * t.originY;
        }

        float positionY(Affine2 f) {
            TransformData t = data.transform;
            return data.gameObject == null ? f.m12 : f.m12 - t.originY + f.m10 * t.originX + f.m11 * t.originY;
        }
    }

    boolean hasAnimation(int index, int id) {
        IntSet ids = nodes[index + 1].animations;
        return id > 0 && ids != null && ids.contains(id);
    }

    /** Check the whole hierarchy before allocating any identities. Flat leaves are legal. */
    void validateScale(float size, float footprintScale, float rootX, float rootY, Affine2 frame) {
        float sx = root.scaleX * size;
        float sy = root.scaleY * size;
        for (Node node : nodes) {
            float x = sx * node.sx, y = sy * node.sy;
            resolve(node, size, frame);
            if (!Float.isFinite(x) || !Float.isFinite(y)
                    || !Float.isFinite(rootX + node.positionX(frame)) || !Float.isFinite(rootY + node.positionY(frame))
                    || (node.data.gameObject != null && (x <= 0f || y != x))) {
                throw new IllegalArgumentException("Invalid scaled Game Object transform.");
            }
            SpatialFootprintComponent fp = node.data.spatialFootprint;
            if (fp != null && footprintScale != 1f
                    && (!Float.isFinite(fp.localOffsetXPx * footprintScale)
                    || !Float.isFinite(fp.localOffsetYPx * footprintScale)
                    || !Float.isFinite(fp.radiusPx * footprintScale) || fp.radiusPx * footprintScale <= 0f)) {
                throw new IllegalArgumentException("Invalid scaled Spatial footprint.");
            }
        }
    }

    void copy(int index, float size, MemberPlacement out) {
        if (out == null) {
            throw new IllegalArgumentException("Expected a placement output.");
        }
        Node node = nodes[index + 1];
        Node owner = node.owner < 0 ? null : nodes[node.owner];
        Affine2 frame = out.frame;
        // Use the caller's matrix as scratch, but preserve even its old contents on failure.
        float m00 = frame.m00, m01 = frame.m01, m02 = frame.m02;
        float m10 = frame.m10, m11 = frame.m11, m12 = frame.m12;
        float ownerX = 0f, ownerY = 0f;
        if (owner != null) {
            resolve(owner, size, frame);
            ownerX = owner.positionX(frame);
            ownerY = owner.positionY(frame);
        }
        if (owner != node) {
            resolve(node, size, frame);
        }
        float x = node.positionX(frame), y = node.positionY(frame);
        float sx = root.scaleX * size * node.sx, sy = root.scaleY * size * node.sy;
        float width = node.data.dimensions == null ? 0f : node.data.dimensions.width;
        float height = node.data.dimensions == null ? 0f : node.data.dimensions.height;
        float ownerRotation = owner == null ? 0f : owner.rotation;
        // Match TransformFacade.worldToLocal's determinant cutoff.
        float det = frame.m00 * frame.m11 - frame.m01 * frame.m10;
        if (!Float.isFinite(det) || Math.abs(det) <= 0.000001f
                || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(node.rotation)
                || !Float.isFinite(sx) || !Float.isFinite(sy)
                || !Float.isFinite(width) || !Float.isFinite(height)
                || !Float.isFinite(ownerX) || !Float.isFinite(ownerY) || !Float.isFinite(ownerRotation)) {
            frame.m00 = m00;
            frame.m01 = m01;
            frame.m02 = m02;
            frame.m10 = m10;
            frame.m11 = m11;
            frame.m12 = m12;
            throw new IllegalArgumentException("Invalid or singular placement for member " + node.data.sourceEntityId);
        }

        out.x = x;
        out.y = y;
        out.rotationRad = node.rotation;
        out.scaleX = sx;
        out.scaleY = sy;
        out.originX = node.data.transform.originX;
        out.originY = node.data.transform.originY;
        out.width = width;
        out.height = height;
        out.ownerX = ownerX;
        out.ownerY = ownerY;
        out.ownerRotationRad = ownerRotation;
        if (owner == null) {
            out.footprint = MemberPlacement.Footprint.NONE;
            out.footprintOffsetX = out.footprintOffsetY = out.footprintRadius = 0f;
        } else {
            out.footprint = owner == node ? MemberPlacement.Footprint.OWN : MemberPlacement.Footprint.INHERITED;
            SpatialFootprintComponent fp = owner.data.spatialFootprint;
            out.footprintOffsetX = fp.localOffsetXPx;
            out.footprintOffsetY = fp.localOffsetYPx;
            out.footprintRadius = fp.radiusPx;
        }
    }

    private void resolve(Node node, float size, Affine2 frame) {
        GameObjectTransformMath.toFrame(root, size, frame);
        GameObjectTransformMath.multiply(frame, node.relative, frame);
    }
}
