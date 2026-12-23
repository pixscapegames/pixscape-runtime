package games.pixscape.runtime.spatial;

import com.badlogic.gdx.utils.IntMap;
import com.badlogic.gdx.utils.ObjectMap;

/**
 * Per-occurrence authored shadow rectangles, independent of physics shapes and actor alpha sheets.
 */
public final class ActorSpatialRectangles {
    public ActorSpatialRectangleData staticRectangle;
    public IntMap<ObjectMap<String, ActorSpatialRectangleData>> clips = new IntMap<>();

    /** Zero identifies legacy data. A removed or unidentified reference stays disabled (-1). */
    public int referenceAssetId;
    public String referenceClip;

    /** Bind only at creation or load, before any playback changes. Never infer from table order. */
    public boolean bindInitial(int asset, String clip) {
        if (clip == null || referenceAssetId != 0 || referenceClip != null) {
            return false;
        }
        if (get(asset, clip) != null) {
            referenceAssetId = asset;
            referenceClip = clip;
        } else {
            referenceAssetId = -1;
        }
        return true;
    }

    /** Borrowed effective data, at most two indexed lookups. Static images never use a clip. */
    public ActorSpatialRectangleData resolve(int asset, String clip) {
        ActorSpatialRectangleData exact = get(asset, clip);
        if (exact != null || clip == null || referenceAssetId <= 0) {
            return exact;
        }
        return get(referenceAssetId, referenceClip);
    }

    /** Exact authored data only, for inspection and editing. */
    public ActorSpatialRectangleData get(int asset, String clip) {
        if (clip == null) return staticRectangle;
        ObjectMap<String, ActorSpatialRectangleData> map = clips.get(asset);
        return map == null ? null : map.get(clip);
    }

    /** Same current-visual requirement for ECS validation and asset admission. */
    public static void requireCurrent(ActorSpatialRectangles rectangles, int asset, String clip) {
        ActorSpatialRectangleData rectangle = rectangles == null ? null : rectangles.resolve(asset, clip);
        if (rectangle == null) {
            throw new IllegalArgumentException("Spatial visual requires its own authored representation (occlusion rectangle and shadow pivot) for asset " + asset + ", clip " + clip);
        }
        rectangle.validate();
    }

    public void put(int asset, String clip, ActorSpatialRectangleData rectangle) {
        rectangle.validate();
        if (clip == null) {
            staticRectangle = rectangle;
            return;
        }
        if (asset <= 0 || clip.length() == 0)
            throw new IllegalArgumentException("Actor spatial rectangle needs an animation asset and clip");
        ObjectMap<String, ActorSpatialRectangleData> map = clips.get(asset);
        if (map == null) {
            map = new ObjectMap<>();
            clips.put(asset, map);
        }
        map.put(clip, rectangle);
    }

    public void validate() {
        if (referenceAssetId < -1 || (referenceAssetId > 0) != (referenceClip != null)
                || (referenceAssetId > 0 && get(referenceAssetId, referenceClip) == null)) {
            throw new IllegalArgumentException("Invalid Spatial reference for asset " + referenceAssetId
                    + ", clip " + referenceClip);
        }
        if (staticRectangle != null) {
            staticRectangle.validate();
        }
        for (IntMap.Entry<ObjectMap<String, ActorSpatialRectangleData>> asset : clips) {
            if (asset.key <= 0 || asset.value == null || asset.value.size == 0)
                throw new IllegalArgumentException("Invalid actor spatial rectangle asset");
            for (ObjectMap.Entry<String, ActorSpatialRectangleData> clip : asset.value) {
                if (clip.key == null || clip.key.length() == 0 || clip.value == null)
                    throw new IllegalArgumentException("Invalid actor spatial rectangle clip");
                clip.value.validate();
            }
        }
    }

    public ActorSpatialRectangles copy() {
        ActorSpatialRectangles result = new ActorSpatialRectangles();
        result.referenceAssetId = referenceAssetId;
        result.referenceClip = referenceClip;
        result.staticRectangle = staticRectangle == null ? null : staticRectangle.copy();
        for (IntMap.Entry<ObjectMap<String, ActorSpatialRectangleData>> asset : clips)
            for (ObjectMap.Entry<String, ActorSpatialRectangleData> clip : asset.value)
                result.put(asset.key, clip.key, clip.value.copy());
        return result;
    }
}
