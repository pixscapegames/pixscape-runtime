package games.pixscape.runtime.system;

import com.artemis.Aspect;
import com.artemis.ComponentMapper;
import com.artemis.systems.IteratingSystem;
import games.pixscape.runtime.animation.AnimationClipDef;
import games.pixscape.runtime.animation.AnimationDef;
import games.pixscape.runtime.component.AnimationComponent;
import games.pixscape.runtime.component.AssetRefComponent;
import games.pixscape.runtime.component.RenderMaterialComponent;
import games.pixscape.runtime.component.TextureRegionComponent;
import games.pixscape.runtime.profiling.ProfiledSystem;
import games.pixscape.runtime.profiling.SystemProfilePhases;
import games.pixscape.runtime.profiling.SystemProfiler;
import games.pixscape.runtime.profiling.SystemProfilers;
import games.pixscape.runtime.animation.AnimationGeometry;
import games.pixscape.runtime.render.GeometryDirty;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.AtlasRegionMetadata;

/**
 * Resolves animated sprite geometry and UVs using pre-indexed atlas frame groups.
 */
public final class AnimationSystem extends IteratingSystem implements ProfiledSystem {

    private ComponentMapper<AnimationComponent> mAnim;
    private ComponentMapper<TextureRegionComponent> mTR;
    private ComponentMapper<RenderMaterialComponent> mMat;
    private ComponentMapper<AssetRefComponent> mSrc;

    private DirtyTrackerSystem dirty;

    private final AtlasRuntimeService atlasRuntimeService;
    private final AnimationRegistry animationRegistry;

    private SystemProfiler profiler = SystemProfilers.DISABLED;
    private String lastTag;
    private int lastStamp;
    private int lastRevision;
    private boolean profiling;
    private long profileStartNs;

    public AnimationSystem(
            AnimationRegistry animationRegistry,
            AtlasRuntimeService atlasRuntimeService) {
        super(Aspect.all(AnimationComponent.class,
                TextureRegionComponent.class,
                RenderMaterialComponent.class,
                AssetRefComponent.class));

        this.atlasRuntimeService = atlasRuntimeService;
        if (animationRegistry == null) {
            throw new IllegalArgumentException("animationRegistry must not be null");
        }
        this.animationRegistry = animationRegistry;
    }

    @Override
    protected void begin() {
        lastTag = null;
        profiling = profiler.enabled();
        if (profiling) {
            profileStartNs = profiler.begin(SystemProfilePhases.ANIMATION);
        }
    }

    /** Read-only O(1) definition lookup for explicit authoring operations. */
    public AnimationDef definition(int assetId) {
        return animationRegistry.getByAssetId(assetId);
    }

    // Identity is only a fast hit. Equal but distinct tags use the normal lookup.
    private int revisionFor(String tag) {
        int stamp = atlasRuntimeService.publicationReadStamp();
        if (stamp != 0 && tag != null && tag == lastTag && stamp == lastStamp) {
            return lastRevision;
        }
        int revision = atlasRuntimeService.publicationRevision(tag);
        lastTag = tag;
        lastStamp = stamp;
        lastRevision = revision;
        return revision;
    }

    /** Studio claims unpacked or stale sources here, before geometry and culling. */
    public interface Fallback {
        boolean applyStandalone(int entity);
    }

    private Fallback fallback;

    public void setFallback(Fallback fallback) {
        this.fallback = fallback;
    }

    @Override
    protected void removed(int e) {
        if (dirty != null && world.getEntityManager().isActive(e)) {
            dirty.geometry(e, GeometryDirty.SIZE);
            dirty.material(e);
        }
    }

    @Override
    protected void process(int e) {
        if (fallback != null && fallback.applyStandalone(e)) {
            return;
        }
        resolveFrame(e, world.getDelta());
    }

    /** Scene hydration must not advance playback or wait for a frame-index change. */
    public void resolveFrame(int e, float delta) {
        AnimationComponent a = mAnim.getSafe(e, null);
        if (a == null || a.fps < 0f || !Float.isFinite(a.fps)) {
            return;
        }
        AssetRefComponent src = mSrc.get(e);
        AnimationDef def = animationRegistry.getByAssetId(src.assetId);
        AnimationClipDef clip = def != null ? def.clip(a.currentClip) : null;
        if (clip == null) {
            return;
        }
        int revision = revisionFor(src.atlasTag);
        AtlasAssetBinding binding = resolveBinding(e);
        if (binding == null || binding.regionCount() == 0) {
            return;
        }
        if (a.reference == null) {
            AtlasRegionMetadata first = binding.frameAt(Math.min(clip.start(), binding.regionCount() - 1));
            a.reference = AnimationGeometry.reference(first, 0, 0, clip.anchorX(), clip.anchorY(), clip.flipX());
        }
        int index = Math.min(binding.regionCount() - 1, AnimationGeometry.advance(a, clip.start(), clip.end(), delta));
        AtlasRegionMetadata region = binding.frameAt(index);
        TextureRegionComponent tr = mTR.get(e);
        boolean rebound = tr.animationRevision != revision || a.frame != index;
        publish(e, a, tr, mMat.get(e), dirty, region, region.pixelWidth(), region.pixelHeight(),
                region.u1(), region.v1(), region.u2(), region.v2(), region.textureHandle(),
                clip.anchorX(), clip.anchorY(), clip.flipX(), rebound);
        a.frame = index;
        tr.animationRevision = revision;
    }

    private AtlasAssetBinding resolveBinding(int e) {

        AssetRefComponent src = mSrc.get(e);

        if (src.assetId <= 0) {
            throw new IllegalStateException(
                    "AssetRefComponent.assetId must be > 0 for entity " + e
                            + ", got " + src.assetId + ".");
        }

        String atlasTag = (src.atlasTag != null) ? src.atlasTag : "";
        if (atlasTag.isEmpty()) {
            return null;
        }

        return atlasRuntimeService.resolveBinding(src.assetId, atlasTag);
    }

    /** Shared CPU publication. Comparing the complete payload also handles a same-index rebind. */
    public static boolean publish(int e, AnimationComponent a, TextureRegionComponent tr,
                                  RenderMaterialComponent mat, DirtyTrackerSystem dirty,
                                  AtlasRegionMetadata region, int w, int h,
                                  float u1, float v1, float u2, float v2, int handle,
                                  Float x, Float y, boolean flip, boolean rebound) {
        if (a.reference == null) {
            a.reference = AnimationGeometry.reference(region, w, h, x, y, flip);
        }
        boolean wasRotated = a.visual.rotated;
        boolean resized = a.visual.resolve(a.reference, region, w, h, x, y, flip);
        if (flip) {
            if (a.visual.rotated) {
                float tmp = v1;
                v1 = v2;
                v2 = tmp;
            } else {
                float tmp = u1;
                u1 = u2;
                u2 = tmp;
            }
        }
        if (resized && dirty != null) {
            dirty.geometry(e, GeometryDirty.SIZE);
        }
        if (!rebound && tr.valid && wasRotated == a.visual.rotated && mat.textureHandle == handle
                && tr.u1 == u1 && tr.u2 == u2 && tr.v1 == v1 && tr.v2 == v2 && tr.pixW == w && tr.pixH == h) {
            return false;
        }
        tr.u1 = u1;
        tr.v1 = v1;
        tr.u2 = u2;
        tr.v2 = v2;
        tr.pixW = w;
        tr.pixH = h;
        tr.valid = true;
        mat.textureHandle = handle;
        if (dirty != null) {
            dirty.material(e);
        }
        return true;
    }

    @Override
    protected void end() {
        lastTag = null;
        if (profiling) {
            profiler.end(SystemProfilePhases.ANIMATION, profileStartNs);
            profiling = false;
        }
    }

    public void setSystemProfiler(SystemProfiler profiler) {
        this.profiler = SystemProfilers.orDisabled(profiler);
    }
}
