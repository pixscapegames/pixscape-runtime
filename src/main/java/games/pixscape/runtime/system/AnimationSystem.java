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
import games.pixscape.runtime.render.DirtyBits;
import games.pixscape.runtime.service.AnimationRegistry;
import games.pixscape.runtime.service.AtlasAssetBinding;
import games.pixscape.runtime.service.AtlasRuntimeService;
import games.pixscape.runtime.service.AtlasRegionMetadata;

/**
 * Updates animated sprite UVs using pre-indexed atlas frame groups.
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

    @Override
    protected void process(int e) {
        AnimationComponent a = mAnim.get(e);
        if (a.fps <= 0f) {
            return;
        }

        AssetRefComponent src = mSrc.get(e);
        int revision = revisionFor(src.atlasTag);
        boolean rebound = mTR.get(e).animationRevision != revision;
        if (!a.playing && a.frame >= 0 && !rebound) {
            return;
        }
        AnimationDef def = animationRegistry.getByAssetId(src.assetId);
        AnimationClipDef clip = def != null ? def.clip(a.currentClip) : null;
        if (clip == null) return;


        AtlasAssetBinding binding = resolveBinding(e);
        if (binding == null) return;
        int regionCount = binding.regionCount();
        if (regionCount == 0) return;

        int start = Math.max(0, clip.start());
        int end = Math.max(0, clip.end());
        int dir = (end >= start) ? 1 : -1;
        int count = frameCount(clip);
        if (count <= 0) return;

        if (a.playing) a.stateTime += world.getDelta();

        float frameDur = 1f / a.fps;
        int local = (int) (a.stateTime / frameDur);
        local = a.loop ? (local % count) : Math.min(local, count - 1);

        int frameIndex = !a.playing && a.frame >= 0 ? a.frame : start + local * dir;
        if (frameIndex < 0) frameIndex = 0;
        if (frameIndex >= regionCount) frameIndex = regionCount - 1;

        if (frameIndex != a.frame || rebound) {
            a.frame = frameIndex;
            applyFrame(e, clip, binding.frameAt(frameIndex));
            mTR.get(e).animationRevision = revision;
        }
    }

    private AtlasAssetBinding resolveBinding(int e) {

        AssetRefComponent src = mSrc.get(e);

        if (src.assetId <= 0)
            throw new IllegalStateException(
                    "AssetRefComponent.assetId must be > 0 for entity " + e
                            + ", got " + src.assetId + ".");

        String atlasTag = (src.atlasTag != null) ? src.atlasTag : "";
        if (atlasTag.isEmpty())
            return null;

        return atlasRuntimeService.resolveBinding(src.assetId, atlasTag);
    }

    private static int frameCount(AnimationClipDef clip) {
        if (clip == null) return 0;
        return Math.abs(Math.max(0, clip.end()) - Math.max(0, clip.start())) + 1;
    }

    private void applyFrame(int e, AnimationClipDef clip, AtlasRegionMetadata region) {
        TextureRegionComponent tr = mTR.get(e);
        RenderMaterialComponent mat = mMat.get(e);
        if (region == null) return;

        float u1 = region.u1();
        float v1 = region.v1();
        float u2 = region.u2();
        float v2 = region.v2();

        if (clip != null && clip.flipX()) {
            float tmp = u1;
            u1 = u2;
            u2 = tmp;
        }

        tr.u1 = u1;
        tr.v1 = v1;
        tr.u2 = u2;
        tr.v2 = v2;
        tr.pixW = region.pixelWidth();
        tr.pixH = region.pixelHeight();
        tr.valid = true;

        mat.textureHandle = region.textureHandle();

        if (dirty != null) dirty.mark(e, DirtyBits.MATERIAL);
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
