package games.pixscape.runtime.render.lighting;

import games.pixscape.runtime.render.batch.BatchFactory;
import com.artemis.Aspect;
import com.artemis.ComponentMapper;
import com.artemis.EntitySubscription;
import com.artemis.World;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.*;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.GLFrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import games.pixscape.runtime.component.light.ConeLightComponent;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.LayerStateSOA;
import games.pixscape.runtime.render.ShaderOrigin;
import games.pixscape.runtime.render.WorldLightComposition;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.service.AtlasRuntimeService.TextureArrayBundle;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.function.Supplier;

/**
 * Common Runtime/Studio lighting consumer. GPU preparation is confined to the frame boundary.
 */
public final class LightingRenderer {
    private ShaderProgram receiver, mappedReceiver, firstShadow, secondShadow, accumulate;
    private ShaderProgram classicFirst, classicSecond, classicReceiver, classicMappedReceiver;
    private final Supplier<TextureArrayBundle> publication;
    private final boolean allowStandalone;
    private Object preparedToken;
    private Object validatedContext;
    private LightingBatch batch;

    /** Explicit classic batches (low-level integrations and tests) have no array source. */
    public LightingRenderer() {
        this(null, true);
    }

    /** The native batch requires its current publication. Studio may also submit standalone images. */
    public LightingRenderer(Supplier<TextureArrayBundle> publication, boolean allowStandalone) {
        this.publication = publication;
        this.allowStandalone = allowStandalone;
    }

    private int shadowColorSlots = 4;
    private FrameBuffer scratch, atlas, secondAtlas;
    private Mesh screen;
    private int width, height, resolution;
    private World preparedWorld;
    private EntitySubscription lightSubscription;
    private ComponentMapper<PointLightComponent> pointMapper;
    private ComponentMapper<ConeLightComponent> coneMapper;
    private final float[] quad = new float[8];
    private final FloatBuffer zero = BufferUtils.newFloatBuffer(4);
    private final IntBuffer saved = BufferUtils.newIntBuffer(4);
    private final int[] savedViewport = new int[4];
    private final int[] savedScissorBounds = new int[4];
    private final LightingInfluenceBounds influenceBounds = new LightingInfluenceBounds();
    private final Matrix4 projection = new Matrix4(), view = new Matrix4();
    private final Matrix4[] shadowMatrices = {
            new Matrix4(), new Matrix4(), new Matrix4(), new Matrix4(), new Matrix4(), new Matrix4()
    };
    private float shadowRadius;
    private final Vector3 eye = new Vector3(), target = new Vector3(), up = new Vector3();
    private static final float[] DIRECTIONS = {1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1};
    private static final float[] UPS = {0, -1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1, 0, -1, 0, 0, -1, 0};
    public long shadowCpuNs, receiverCpuNs, accumulationCpuNs;
    public int selectedCasters, shadowDraws, receiverDraws;
    public int arrayShadowLights, classicShadowLights;
    public long shadowUploadedBytes, shadowPreparationCpuNs;
    public int shadowUploads;
    /**
     * Cost specific to the shared d2 replay; d1 remains included in {@link #shadowCpuNs}.
     */
    public long twoDepthShadowCpuNs, twoDepthShadowUploadedBytes;
    public int twoDepthShadowDraws, twoDepthShadowUploads;
    /**
     * Deferred GPU elapsed time for the d2 replay; -1 means unsupported or not available yet.
     */
    public long twoDepthShadowGpuNs = -1;
    private int[] twoDepthGpuQueries;
    private boolean[] twoDepthGpuPending;
    private int twoDepthGpuQueryIndex;
    private final IntBuffer queryResult = BufferUtils.newIntBuffer(1);
    private final games.pixscape.runtime.system.LightingGeometrySystem.ShadowPreparation shadowPreparation = this::prepareFrame;
    private int preparedCasterCount, preparedCasterRevision;
    private float surfaceTime;
    private final LightingFrame.Light diagnosticLight = new LightingFrame.Light();

    {
        diagnosticLight.radius = 1;
        diagnosticLight.falloff = 1;
        diagnosticLight.resolution = 512;
    }

    private final LightingSurface missing = new LightingSurface(new float[]{
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0});

    public void prepare(World world, WorldLightComposition composition) {
        prepare(world, composition, false);
    }

    private boolean useNormalMaps = true, preparedNormalMaps = true;

    /**
     * The legacy unmapped receiver already preserves geometric and curved normals.
     */
    public void setUseNormalMaps(boolean enabled) {
        useNormalMaps = enabled;
    }

    /**
     * Prepares only the existing shadow producer; no historical receiver targets/programs.
     */
    public void prepareShadows(World world) {
        prepare(world, null, true);
    }

    private void prepare(World world, WorldLightComposition composition, boolean shadowsOnly) {
        // Admit pending component additions without running gameplay or rendering systems.
        if (world.getInvocationStrategy() instanceof games.pixscape.runtime.loading.SceneLoadingInvocationStrategy)
            ((games.pixscape.runtime.loading.SceneLoadingInvocationStrategy) world.getInvocationStrategy()).synchronizeEntitySubscriptions();
        saved.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_FRAMEBUFFER_BINDING, saved);
        int framebuffer = saved.get(0);
        saved.clear();
        Gdx.gl.glGetIntegerv(GL20.GL_VIEWPORT, saved);
        for (int i = 0; i < 4; i++) savedViewport[i] = saved.get(i);
        try {
            prepareResources(world, composition, shadowsOnly);
        } finally {
            Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, framebuffer);
            Gdx.gl.glViewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3]);
        }
    }

    private void prepareResources(World world, WorldLightComposition composition, boolean shadowsOnly) {
        if (!shadowsOnly) {
            // Cold preparation also covers integrations without a geometry system.
            TextureArrayBundle bundle = publication == null ? null : publication.get();
            preparedToken = bundle == null ? null : bundle.publicationToken();
        }
        if (preparedWorld != world) {
            preparedWorld = world;
            games.pixscape.runtime.system.LightingGeometrySystem geometry = world.getSystem(games.pixscape.runtime.system.LightingGeometrySystem.class);
            if (geometry != null) geometry.setShadowPreparation(shadowPreparation);
            lightSubscription = world.getAspectSubscriptionManager().get(Aspect.one(PointLightComponent.class, ConeLightComponent.class));
            pointMapper = world.getMapper(PointLightComponent.class);
            coneMapper = world.getMapper(ConeLightComponent.class);
        }
        if (Gdx.gl30 == null)
            throw new IllegalStateException("2.5D lighting requires GL3/GLES3/WebGL2 float render targets");
        prepareBatch();
        batch.prepareNormalMaps(useNormalMaps && !shadowsOnly);
        if (receiver != null && preparedNormalMaps != useNormalMaps) {
            disposeReceivers();
            accumulate.dispose();
            accumulate = null;
            screen.dispose();
            screen = null;
        }
        if (receiver == null && !shadowsOnly) {
            preparedNormalMaps = useNormalMaps;
            String version = ShaderRegistry.surfaceVersion();
            int slots = publication == null ? 4 : 1;
            String visible = ShaderRegistry.surfaceLightingSources(false);
            receiver = compile(receiverVertex(version, false), receiverFragment(version, false, visible, slots));
            if (useNormalMaps) {
                mappedReceiver = compile(receiverVertex(version, true), receiverFragment(version, true, visible, slots));
            }
            if (allowStandalone && publication != null) {
                classicReceiver = compile(receiverVertex(version, false), receiverFragment(version, false, visible, 4));
                if (useNormalMaps) {
                    classicMappedReceiver = compile(receiverVertex(version, true), receiverFragment(version, true, visible, 4));
                }
            }
            accumulate = compile(version + "in vec3 a_position;in vec2 a_texCoord0;out vec2 uv;void main(){uv=a_texCoord0;gl_Position=vec4(a_position,1.);}",
                    version + "in vec2 uv;uniform sampler2D u_original,u_contribution;out vec4 result;void main(){vec3 base=texture(u_original,uv).rgb,c=texture(u_contribution,uv).rgb;result=vec4(c/max(base,vec3(1./65536.)),0.);}");
            screen = new Mesh(BatchFactory.vertexDataType(), true, 4, 6, VertexAttribute.Position(), VertexAttribute.TexCoords(0));
            screen.setVertices(new float[]{-1, -1, 0, 0, 0, -1, 1, 0, 0, 1, 1, 1, 0, 1, 1, 1, -1, 0, 1, 0});
            screen.setIndices(new short[]{0, 1, 2, 2, 3, 0});
        }
        if (!shadowsOnly) {
            int w = composition.targetWidth(), h = composition.targetHeight();
            if (scratch == null || width != w || height != h) {
                FrameBuffer next = floatTarget(w, h, false);
                if (scratch != null) scratch.dispose();
                scratch = next;
                width = w;
                height = h;
            }
        }
        // Scene preparation includes authored disabled lights so later activation needs no target rebuild.
        int required = 0;
        IntBag entities = lightSubscription.getEntities();
        for (int i = 0; i < entities.size(); i++) {
            int e = entities.get(i);
            PointLightComponent p = pointMapper.getSafe(e, null);
            ConeLightComponent c = coneMapper.getSafe(e, null);
            if (p != null && p.shadowQuality != 0) required = Math.max(required, p.shadowResolution);
            if (c != null && c.shadowQuality != 0) required = Math.max(required, c.shadowResolution);
        }
        if (required != 0 && required != 256 && required != 512 && required != 1024)
            throw new IllegalArgumentException("Unsupported shadow resolution");
        if (required > 0) {
            prepareShadowProgram();
            prepareTwoDepthGpuTimer();
            requireTwoDepthAttachments();
        }
        if (required != resolution) {
            FrameBuffer next = required == 0 ? null : twoDepthFirstTarget(required * 3, required * 2);
            FrameBuffer nextSecond = null;
            try {
                if (required != 0) nextSecond = floatTarget(required * 3, required * 2, true);
            } catch (RuntimeException | Error failure) {
                if (next != null) next.dispose();
                if (nextSecond != null) nextSecond.dispose();
                throw failure;
            }
            if (atlas != null) atlas.dispose();
            if (secondAtlas != null) secondAtlas.dispose();
            atlas = next;
            secondAtlas = nextSecond;
            resolution = required;
        }
    }

    private static String receiverVertex(String version, boolean mapped) {
        return version + "in highp vec2 a_surfaceMaterial;flat out highp vec2 surfaceMaterial;in highp vec4 a_surfaceRegion;flat out highp vec4 surfaceRegion;"
                + "in vec3 a_position;in vec2 a_uv;in vec3 a_normal;in vec4 a_color,a_flags;in vec2 a_screen;in float a_exclusionId;"
                + "out vec3 p,n;out vec2 uv;out vec4 color;flat out vec4 flags;flat out float exclusionId;"
                + "in vec3 a_curveNormal;out vec3 curveNormal;uniform mat4 u_matrix;"
                + (mapped ? "in vec3 a_normalUV;in vec4 a_normalBasis;out vec2 normalUV;flat out float normalSlot;flat out vec4 normalBasis;" : "")
                + "void main(){surfaceMaterial=a_surfaceMaterial;surfaceRegion=a_surfaceRegion;curveNormal=a_curveNormal;p=a_position;uv=a_uv;n=a_normal;color=a_color;flags=a_flags;exclusionId=a_exclusionId;"
                + (mapped ? "normalUV=a_normalUV.xy;normalSlot=a_normalUV.z;normalBasis=a_normalBasis;" : "")
                + "gl_Position=u_matrix*vec4(a_screen,0.,1.);}";
    }

    private static String receiverFragment(String version, boolean mapped, String surface, int slots) {
        String sample = shadowImageSource(slots);
        String inputs = "in vec3 p;in vec2 uv;in vec3 n;in vec4 color;flat in vec4 flags;flat in float exclusionId;";
        return mapped ? LightingShaderSources.legacyMappedReceiver(version, inputs, sample, surface) : LightingShaderSources.legacyReceiver(version, inputs, sample, surface);
    }

    /**
     * Editor compilation validation only. No targets, meshes, geometry or scene state are created.
     */
    public static void validateSurfaceVariants(games.pixscape.runtime.render.SurfaceShader surface) {
        String version = ShaderRegistry.surfaceVersion();
        String visible = surface == null ? ShaderRegistry.surfaceLightingSources(false) : surface.lightingFunctions(false);
        String mask = surface == null ? ShaderRegistry.surfaceLightingSources(true) : surface.lightingFunctions(true);
        for (boolean mapped : new boolean[]{false, true}) {
            compile(receiverVertex(version, mapped), receiverFragment(version, mapped, visible, 1)).dispose();
            compile(receiverVertex(version, mapped), receiverFragment(version, mapped, visible, 4)).dispose();
            compile(LightingShaderSources.forwardVertex(version, mapped), LightingShaderSources.forwardReceiver(version, mapped, "uniform sampler2DArray u_array;vec2 surfaceImageSize(){return vec2(textureSize(u_array,0).xy);}", "texture(u_array,vec3(uv,flags.x))", visible)).dispose();
        }
        for (boolean second : new boolean[]{false, true}) {
            compile(shadowVertex(version), shadowFragment(version, 1, second, mask)).dispose();
            compile(shadowVertex(version), shadowFragment(version, 8, second, mask)).dispose();
        }
    }

    private static String shadowVertex(String version) {
        return version + "in highp vec2 a_surfaceMaterial;flat out highp vec2 surfaceMaterial;in highp vec4 a_surfaceRegion;flat out highp vec4 surfaceRegion;"
                + "in vec3 a_position;in vec2 a_uv;in vec4 a_color,a_flags;in float a_exclusionId;"
                + "out vec3 p;out vec2 uv;out vec4 color;flat out vec4 flags;flat out float exclusionId;"
                + "uniform mat4 u_matrix;void main(){surfaceMaterial=a_surfaceMaterial;surfaceRegion=a_surfaceRegion;p=a_position;uv=a_uv;color=a_color;flags=a_flags;exclusionId=a_exclusionId;gl_Position=u_matrix*vec4(p,1.);}";
    }

    private static String shadowFragment(String version, int slots, boolean second, String surface) {
        return version + "in vec3 p;in vec2 uv;in vec4 color;flat in vec4 flags;flat in float exclusionId;"
                + shadowImageSource(slots) + surface + actorShadowMaskSource() + "uniform vec3 u_light;uniform float u_range;"
                + (second ? "uniform sampler2D u_firstIdentity;out float distanceValue;void main(){shadowMask();float id1=texelFetch(u_firstIdentity,ivec2(gl_FragCoord.xy),0).r;if(id1>.5&&id1==exclusionId)discard;distanceValue=length(p-u_light)/u_range;}" :
                "layout(location=0)out float distanceValue;layout(location=1)out float casterIdentity;void main(){shadowMask();distanceValue=length(p-u_light)/u_range;casterIdentity=exclusionId;}");
    }

    private void prepareBatch() {
        if (batch == null) {
            saved.clear();
            Gdx.gl.glGetIntegerv(GL20.GL_MAX_TEXTURE_IMAGE_UNITS, saved);
            shadowColorSlots = shadowColorSlotsFor(saved.get(0));
            batch = new LightingBatch(shadowColorSlots, false);
        }
    }

    private void prepareShadowProgram() {
        if (firstShadow != null && secondShadow != null
                && (!allowStandalone || publication == null || classicFirst != null && classicSecond != null)) {
            return;
        }
        prepareBatch();
        String version = ShaderRegistry.surfaceVersion();
        String mask = ShaderRegistry.surfaceLightingSources(true);
        int slots = publication == null ? shadowColorSlots : 1;
        if (firstShadow == null) {
            firstShadow = shadowProgram(version, slots, false, mask);
        }
        if (secondShadow == null) {
            secondShadow = shadowProgram(version, slots, true, mask);
        }
        if (allowStandalone && publication != null) {
            if (classicFirst == null) {
                classicFirst = shadowProgram(version, shadowColorSlots, false, mask);
            }
            if (classicSecond == null) {
                classicSecond = shadowProgram(version, shadowColorSlots, true, mask);
            }
        }
    }

    private static ShaderProgram shadowProgram(String version, int slots, boolean second, String mask) {
        ShaderProgram program = compile(shadowVertex(version), shadowFragment(version, slots, second, mask));
        program.bind();
        if (slots == 1) {
            program.setUniformi("u_colorArray", 0);
        } else {
            samplers(program, slots);
        }
        if (second) {
            program.setUniformi("u_firstIdentity", slots);
        }
        return program;
    }

    // Reserve one fragment texture unit for id1 in the second depth pass.
    static int shadowColorSlotsFor(int fragmentUnits) {
        return fragmentUnits >= 9 ? 8 : 4;
    }

    static String shadowImageSource(int slots) {
        if (slots == 1) {
            return "uniform sampler2DArray u_colorArray;"
                    + "vec4 imageAt(vec2 uv){return texture(u_colorArray,vec3(uv,flags.x));}"
                    + "vec4 image(){return imageAt(uv);}vec4 surfaceImageAt(vec2 uv){return imageAt(uv);}"
                    + "vec2 surfaceImageSize(){return vec2(textureSize(u_colorArray,0).xy);}";
        }
        StringBuilder source = new StringBuilder("uniform sampler2D ");
        for (int i = 0; i < slots; i++) {
            if (i > 0) source.append(',');
            source.append("u_tex").append(i);
        }
        source.append(";vec4 imageAt(vec2 uv){");
        for (int i = 0; i < slots - 1; i++)
            source.append("if(flags.x<").append(i).append(".5)return texture(u_tex").append(i).append(",uv);");
        source.append("return texture(u_tex").append(slots - 1).append(",uv);}vec4 image(){return imageAt(uv);}");
        source.append("vec4 surfaceImageAt(vec2 uv){return imageAt(uv);}vec2 surfaceImageSize(){");
        for (int i = 0; i < slots - 1; i++)
            source.append("if(flags.x<").append(i).append(".5)return vec2(textureSize(u_tex").append(i).append(",0));");
        return source.append("return vec2(textureSize(u_tex").append(slots - 1).append(",0));}").toString();
    }

    private static String actorShadowMaskSource() {
        return "void shadowMask(){if(flags.y<9.){if(surfaceMask(uv)<.5||image().a*color.a<flags.w)discard;return;}"
                + "if(any(lessThan(uv,vec2(0)))||any(greaterThan(uv,vec2(1))))discard;"
                + "vec2 localUV=uv;"
                + "vec2 atlasUV=vec2(mix(color.r,color.b,localUV.x),mix(color.g,flags.z,localUV.y));if(surfaceMask(atlasUV)<.5)discard;float a=imageAt(atlasUV).a*color.a;"
                + "if(a<flags.w)discard;}";
    }

    /**
     * Borrows the current atlas; its lifetime belongs exclusively to this producer.
     */
    public Texture shadowTexture() {
        return atlas == null ? null : atlas.getColorBufferTexture();
    }

    /**
     * Forward uses the same completed textures and never constructs a receiver-specific atlas.
     */
    public Texture shadowIdentityTexture() {
        return atlas == null ? null : atlas.getTextureAttachments().get(1);
    }

    public Texture secondShadowTexture() {
        return secondAtlas == null ? null : secondAtlas.getColorBufferTexture();
    }

    /**
     * Indexed capacity check only; never prepares or resizes GPU resources.
     */
    public boolean hasPreparedShadowResolution(int requested) {
        return atlas != null && secondAtlas != null && requested > 0 && requested <= resolution;
    }

    public float atlasScale(LightingFrame.Light light) {
        return resolution == 0 ? 1f : (float) light.resolution / resolution;
    }

    /**
     * After geometry publication, before queue submission. No GPU changes when capacity is stable.
     */
    public void prepareFrame(LightingFrame frame) {
        long start = System.nanoTime();
        int required = 0;
        TextureArrayBundle bundle = publication == null ? null : publication.get();
        preparedToken = null;
        Object token = bundle == null ? null : bundle.publicationToken();
        for (int i = 0; i < frame.lights.size; i++) {
            LightingFrame.Light light = frame.lights.get(i);
            if (light.quality == 0) continue;
            frame.casterIndex.query(frame, light, 256, frame.staticCasterCount);
            light.arrayShadows = selectArray(frame, bundle, allowStandalone);
            required = Math.max(required, batch.requiredReplayBatches(frame, frame.casterIndex.candidates,
                    light.arrayShadows ? bundle : null));
        }
        boolean sceneChanged = preparedCasterRevision != frame.staticCasterRevision || frame.casters.size < preparedCasterCount;
        if (required > batch.replayCapacity() || sceneChanged && required < batch.replayCapacity())
            batch.prepareReplayCapacity(required);
        preparedToken = token;
        preparedCasterCount = frame.casters.size;
        preparedCasterRevision = frame.staticCasterRevision;
        shadowPreparationCpuNs = System.nanoTime() - start;
    }

    /** Only nonempty candidates participate. A missing entry is eligible for Studio's classic preflight. */
    static boolean selectArray(LightingFrame frame, TextureArrayBundle bundle, boolean allowStandalone) {
        boolean covered = bundle != null;
        for (int i = 0; i < frame.casterIndex.candidates.size; i++) {
            LightingFrame.Caster caster = frame.casters.get(frame.casterIndex.candidates.get(i));
            if (LightingBatch.shadowVertices(caster) == 0) {
                continue;
            }
            int handle = caster.texture;
            int layer = colorLayer(bundle, handle, allowStandalone);
            if (layer < 0) {
                covered = false;
            }
            caster.preparedTexture = handle;
            caster.shadowLayer = layer;
        }
        if (!covered && !allowStandalone) {
            throw new LightingAdmissionException("Missing native shadow color publication");
        }
        return covered;
    }

    /** Only an absent entry may select the standalone path. An invalid mapping is never white. */
    public static int colorLayer(TextureArrayBundle bundle, int handle, boolean allowStandalone) {
        if (handle <= TextureRegistry.INVALID_HANDLE) {
            throw new LightingAdmissionException("Invalid lighting texture handle " + handle);
        }
        int layer = bundle == null ? -1 : bundle.handle2layer.get(handle, -1);
        if (layer < 0 && allowStandalone && (bundle == null || !bundle.handle2layer.containsKey(handle))) {
            return -1;
        }
        if (bundle == null || layer < 0 || layer >= bundle.textureArray.getDepth()
                || (layer == 0) != (handle == TextureRegistry.WHITE_HANDLE)) {
            throw new LightingAdmissionException("Invalid lighting layer " + layer + " for handle " + handle);
        }
        return layer;
    }

    public boolean usesColorArray() {
        return publication != null;
    }

    public boolean allowsStandalone() {
        return allowStandalone;
    }

    /** All lighting passes borrow the same prepared generation, including material replays. */
    public TextureArrayBundle currentPublication() {
        TextureArrayBundle active = publication == null ? null : publication.get();
        if ((active == null ? null : active.publicationToken()) != preparedToken) {
            throw new LightingAdmissionException("Lighting color publication changed after frame preparation");
        }
        return active;
    }

    void checkForwardPublication(TextureArrayBundle receiver) {
        if (publication != null && publication.get() != receiver) {
            throw new LightingAdmissionException("Forward receivers and shadows require the same color publication");
        }
    }

    public long shadowReplayBytes() {
        return batch == null ? 0 : batch.replayBytes();
    }

    public void renderShadows(LightingFrame frame, RenderStats stats) {
        shadowUploads = 0;
        shadowUploadedBytes = 0;
        if (batch != null) {
            batch.uploads = 0;
            batch.uploadedBytes = 0;
        }
        shadowCpuNs = receiverCpuNs = accumulationCpuNs = twoDepthShadowCpuNs = twoDepthShadowUploadedBytes = 0;
        arrayShadowLights = classicShadowLights = 0;
        selectedCasters = shadowDraws = receiverDraws = twoDepthShadowDraws = twoDepthShadowUploads = 0;
        if (frame.lights.size == 0 || frame.lights.first().quality == 0) return;
        long start = System.nanoTime();
        int draws = stats.drawCalls;
        if (frame.timer != null) frame.timer.begin(LightingPassTimer.SHADOW);
        shadows(frame, frame.lights.first(), stats);
        if (frame.timer != null) frame.timer.end(LightingPassTimer.SHADOW);
        shadowCpuNs = System.nanoTime() - start;
        shadowDraws = stats.drawCalls - draws;
        stats.shadowDraws += shadowDraws;
        shadowUploads = batch.uploads;
        shadowUploadedBytes = batch.uploadedBytes;
    }

    private static ShaderProgram compile(String v, String f) {
        ShaderProgram s = new ShaderProgram(v, f);
        if (!s.isCompiled()) {
            String log = s.getLog();
            s.dispose();
            throw new IllegalStateException("2.5D lighting shader: " + log);
        }
        return s;
    }

    private static void samplers(ShaderProgram s, int slots) {
        for (int i = 0; i < slots; i++) s.setUniformi("u_tex" + i, i);
    }

    private static FrameBuffer floatTarget(int w, int h, boolean depth) {
        GLFrameBuffer.FrameBufferBuilder b = new GLFrameBuffer.FrameBufferBuilder(w, h);
        b.addFloatAttachment(depth ? GL30.GL_R32F : GL30.GL_RGBA16F, depth ? GL30.GL_RED : GL20.GL_RGBA, GL20.GL_FLOAT, true);
        if (depth) b.addDepthRenderBuffer(GL30.GL_DEPTH_COMPONENT24);
        FrameBuffer f = new games.pixscape.runtime.render.WorldFrameBuffer(b);
        f.getColorBufferTexture().setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
        return f;
    }

    private static FrameBuffer twoDepthFirstTarget(int w, int h) {
        GLFrameBuffer.FrameBufferBuilder b = new GLFrameBuffer.FrameBufferBuilder(w, h);
        b.addFloatAttachment(GL30.GL_R32F, GL30.GL_RED, GL20.GL_FLOAT, true);
        b.addFloatAttachment(GL30.GL_R32F, GL30.GL_RED, GL20.GL_FLOAT, true);
        b.addDepthRenderBuffer(GL30.GL_DEPTH_COMPONENT24);
        FrameBuffer f = new games.pixscape.runtime.render.WorldFrameBuffer(b);
        for (Texture t : f.getTextureAttachments())
            t.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
        return f;
    }

    private void requireTwoDepthAttachments() {
        Object context = games.pixscape.runtime.render.InternalTextures.contextToken();
        if (validatedContext == context) {
            return;
        }
        saved.clear();
        Gdx.gl.glGetIntegerv(GL30.GL_MAX_DRAW_BUFFERS, saved);
        if (saved.get(0) < 2) {
            throw new LightingAdmissionException("Two-depth self-shadow exclusion requires two float draw buffers");
        }
        validatedContext = context;
    }

    /**
     * Four delayed queries avoid a CPU/GPU synchronization point in Preview.
     */
    private void prepareTwoDepthGpuTimer() {
        if (twoDepthGpuQueries != null || !Gdx.graphics.supportsExtension("GL_ARB_timer_query")) return;
        twoDepthGpuQueries = new int[4];
        twoDepthGpuPending = new boolean[4];
        Gdx.gl30.glGenQueries(twoDepthGpuQueries.length, twoDepthGpuQueries, 0);
    }

    private boolean beginTwoDepthGpuTimer() {
        if (twoDepthGpuQueries == null) return false;
        int query = twoDepthGpuQueryIndex;
        if (twoDepthGpuPending[query]) {
            queryResult.clear();
            Gdx.gl30.glGetQueryObjectuiv(twoDepthGpuQueries[query], GL30.GL_QUERY_RESULT_AVAILABLE, queryResult);
            if (queryResult.get(0) == 0) return false;
            queryResult.clear();
            Gdx.gl30.glGetQueryObjectuiv(twoDepthGpuQueries[query], GL30.GL_QUERY_RESULT, queryResult);
            twoDepthShadowGpuNs = ((long) queryResult.get(0)) & 0xffffffffL;
            twoDepthGpuPending[query] = false;
        }
        Gdx.gl30.glBeginQuery(0x88BF, twoDepthGpuQueries[query]);
        return true; // GL_TIME_ELAPSED
    }

    private void endTwoDepthGpuTimer() {
        Gdx.gl30.glEndQuery(0x88BF);
        twoDepthGpuPending[twoDepthGpuQueryIndex] = true;
        twoDepthGpuQueryIndex = (twoDepthGpuQueryIndex + 1) % twoDepthGpuQueries.length;
    }

    private static boolean drawsReceiver(FrameRenderQueue queue, LayerStateSOA layers, int i) {
        int layer = queue.layerIndex[i];
        return queue.light[i] == 0 && queue.textureHandle[i] != 0 && queue.blend[i] != 3 && queue.blend[i] != 4
                && (layers.maxLayerIndex() < 0 || layer >= 0 && layer <= layers.maxLayerIndex() && layers.enabled[layer]);
    }

    // All retained lights traverse the same queue. Scissoring changes pixels, not admitted entries.
    private TextureArrayBundle receiverColors(FrameRenderQueue queue, LayerStateSOA layers) {
        TextureArrayBundle bundle = currentPublication();
        if (bundle != null) {
            for (int i = 0; i < queue.size; i++) {
                if (!drawsReceiver(queue, layers, i)) continue;
                if (colorLayer(bundle, queue.textureHandle[i], allowStandalone) < 0) return null;
                if (!useNormalMaps) continue;
                LightingSurface surface = queue.sourceDomain[i] == FrameRenderQueue.SOURCE_TILED
                        ? queue.lighting.tiles.get(queue.sourceSlot[i]) : queue.lighting.entities.get(queue.sourceEntity[i]);
                if (surface == null || surface.normalMap == null) continue;
                int handle = surface.normalMap.textureHandle;
                if (allowStandalone && !bundle.handle2layer.containsKey(handle)) return null;
                bundle.normalLayer(handle);
            }
        }
        if (bundle == null && !allowStandalone) {
            throw new LightingAdmissionException("Missing native receiver color publication");
        }
        return bundle;
    }

    public void render(FrameRenderQueue queue, LayerStateSOA layers, OrthographicCamera camera, WorldLightComposition composition, RenderStats stats) {
        LightingFrame frame = queue.lighting;
        shadowCpuNs = receiverCpuNs = accumulationCpuNs = twoDepthShadowCpuNs = twoDepthShadowUploadedBytes = 0;
        arrayShadowLights = classicShadowLights = 0;
        selectedCasters = shadowDraws = receiverDraws = twoDepthShadowDraws = twoDepthShadowUploads = 0;
        composition.beginField();
        // Clear every frame, including empty frames, before skipping work without consumers.
        if (queue.size == 0 && frame.diagnostic == 0) return;
        boolean mapped = false;
        for (int i = 0; useNormalMaps && i < queue.size && !mapped; i++) {
            LightingSurface surface = queue.sourceDomain[i] == FrameRenderQueue.SOURCE_TILED ? frame.tiles.get(queue.sourceSlot[i]) : frame.entities.get(queue.sourceEntity[i]);
            mapped = surface != null && surface.normalMap != null;
        }
        int lightCount = frame.diagnostic == 0 ? frame.lights.size : 1;
        TextureArrayBundle colors = lightCount == 0 ? null : receiverColors(queue, layers);
        boolean clipped = frame.diagnostic == 0 && lightCount != 0;
        if (clipped) {
            LightingGlState.readScissor(saved, savedScissorBounds);
            influenceBounds.prepare(queue, camera);
        }
        try {
            for (int li = 0; li < lightCount; li++) {
                LightingFrame.Light l = frame.diagnostic == 0 ? frame.lights.get(li) : diagnosticLight;
                long start = System.nanoTime();
                int draws = stats.drawCalls;
                // Reject influence, not the source icon. Off-camera casters are still queried for retained lights.
                if (clipped && !influenceBounds.compute(l, width, height)) continue;
                if (frame.timer != null) frame.timer.begin(LightingPassTimer.SHADOW);
                if (l.quality != 0) shadows(frame, l, stats);
                if (frame.timer != null) frame.timer.end(LightingPassTimer.SHADOW);
                shadowDraws += stats.drawCalls - draws;
                stats.shadowDraws += stats.drawCalls - draws;
                shadowCpuNs += System.nanoTime() - start;
                Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, scratch.getFramebufferHandle());
                Gdx.gl.glViewport(0, 0, width, height);
                Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
                Gdx.gl.glDisable(GL20.GL_CULL_FACE);
                Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
                if (clipped) scissorInfluence();
                zero.clear();
                Gdx.gl30.glClearBufferfv(GL30.GL_COLOR, 0, zero);
                start = System.nanoTime();
                draws = stats.drawCalls;
                if (frame.timer != null) frame.timer.begin(LightingPassTimer.RECEIVERS);
                currentPublication();
                ShaderProgram lightReceiver = mapped ? mappedReceiver : receiver;
                if (colors == null && publication != null) {
                    lightReceiver = mapped ? classicMappedReceiver : classicReceiver;
                }
                boolean receiverPrepared = false;
                for (int i = 0; i < queue.size; i++) {
                    if (!drawsReceiver(queue, layers, i)) {
                        continue;
                    }
                    int blend = queue.blend[i];
                    LightingSurface s = queue.sourceDomain[i] == FrameRenderQueue.SOURCE_TILED ? frame.tiles.get(queue.sourceSlot[i]) : frame.entities.get(queue.sourceEntity[i]);
                    if (queue.tilePiece[i] != null) {
                        s = queue.tilePiece[i].receiver;
                    } else if (s == null || frame.diagnostic == 0 && !s.receiveLight) {
                        // Unlit ordinary images still mask light with their actual four-corner coverage.
                        missing.imageQuad = s == null ? queue.sourceDomain[i] == FrameRenderQueue.SOURCE_ECS : s.imageQuad;
                        s = missing;
                    }
                    if (!receiverPrepared) {
                        receiverUniforms(lightReceiver, l, frame, camera, colors != null, mapped);
                        bindReceiverShadowTextures(l, composition);
                        batch.beginReceivers(lightReceiver, stats, colors, mapped);
                        receiverPrepared = true;
                    }
                    quad[0] = queue.x1[i];
                    quad[1] = queue.sourceY(i, 0);
                    quad[2] = queue.x2[i];
                    quad[3] = queue.sourceY(i, 1);
                    quad[4] = queue.x3[i];
                    quad[5] = queue.sourceY(i, 2);
                    quad[6] = queue.x4[i];
                    quad[7] = queue.sourceY(i, 3);
                    boolean supported = (ShaderRegistry.getOrigin(queue.shader[i]) == ShaderOrigin.CORE || ShaderRegistry.getSurface(queue.shader[i]) != null) && queue.repeatFlags[i] == 0;
                    if (!supported && frame.diagnostic == 0) throw new IllegalArgumentException(
                            "2.5D lighting requires standard coverage and color; unsupported shader/repeat at source entity " + queue.sourceEntity[i]);
                    batch.material(queue.shader[i], queue.shaderParameters[i]);
                    batch.draw(s, queue.textureHandle[i], queue.u1[i], queue.atlasTopV(i), queue.u2[i], queue.atlasBottomV(i), queue.colorPacked[i], blend, quad, 0, 0, false, supported,
                            queue.hasVfxUvs(i) ? queue : null, i);
                }
                batch.flush();
                receiverDraws += stats.drawCalls - draws;
                stats.receiverDraws += stats.drawCalls - draws;
                receiverCpuNs += System.nanoTime() - start;
                if (frame.timer != null) frame.timer.end(LightingPassTimer.RECEIVERS);
                if (frame.timer != null) frame.timer.begin(LightingPassTimer.ACCUMULATION);
                start = System.nanoTime();
                composition.resumeField();
                Gdx.gl.glEnable(GL20.GL_BLEND);
                Gdx.gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE);
                if (clipped) scissorInfluence();
                composition.originalTexture().bind(0);
                scratch.getColorBufferTexture().bind(1);
                accumulate.bind();
                accumulate.setUniformi("u_original", 0);
                accumulate.setUniformi("u_contribution", 1);
                screen.render(accumulate, GL20.GL_TRIANGLES);
                stats.drawCalls++;
                stats.accumulationDraws++;
                stats.drawnIndices += 6;
                stats.textureBinds += 2;
                accumulationCpuNs += System.nanoTime() - start;
                if (frame.timer != null) frame.timer.end(LightingPassTimer.ACCUMULATION);
            }
        } finally {
            if (clipped) {
                Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
                Gdx.gl.glScissor(savedScissorBounds[0], savedScissorBounds[1], savedScissorBounds[2], savedScissorBounds[3]);
            }
        }
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
    }

    private void scissorInfluence() {
        Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glScissor(influenceBounds.x, influenceBounds.y, influenceBounds.width, influenceBounds.height);
    }

    private void receiverUniforms(ShaderProgram shader, LightingFrame.Light l, LightingFrame frame, OrthographicCamera camera,
                                  boolean array, boolean mapped) {
        shader.bind();
        // Reinstall sampler units after managed shader recompilation.
        if (array) {
            shader.setUniformi("u_colorArray", 0);
        } else {
            shader.setUniformi("u_tex0", 0);
            shader.setUniformi("u_tex1", 1);
            shader.setUniformi("u_tex2", 2);
            shader.setUniformi("u_tex3", 3);
        }
        if (mapped && !array) {
            shader.setUniformi("u_normal0", 5);
            shader.setUniformi("u_normal1", 6);
            shader.setUniformi("u_normal2", 7);
            shader.setUniformi("u_normal3", 8);
        }
        shader.setUniformi("u_entityParams", 11);
        shader.setUniformf("u_time", frame.time);
        shader.setUniformMatrix("u_matrix", camera.combined);
        shader.setUniformf("u_light", l.x, l.y, l.z);
        shader.setUniformf("u_color", l.r * l.intensity, l.g * l.intensity, l.b * l.intensity);
        shader.setUniformf("u_range", l.radius);
        shader.setUniformf("u_falloff", l.falloff);
        shader.setUniformi("u_diagnostic", frame.diagnostic);
        shader.setUniformf("u_cone", l.cone ? 1 : 0, l.cosOuter, l.cosInner);
        shader.setUniformf("u_direction", l.dx, l.dy, l.dz);
        shader.setUniformi("u_quality", l.quality);
        shader.setUniformf("u_resolution", l.resolution);
        shader.setUniformf("u_atlasScale", resolution == 0 ? 1f : (float) l.resolution / resolution);
        shader.setUniformi("u_shadow", 4);
        shader.setUniformi("u_shadowIdentity", 9);
        shader.setUniformi("u_shadowSecond", 10);
    }

    /**
     * Binds only completed immutable targets; second pass never reads its own framebuffer.
     */
    private void bindReceiverShadowTextures(LightingFrame.Light l, WorldLightComposition composition) {
        if (l.quality == 0) {
            composition.originalTexture().bind(4);
            composition.originalTexture().bind(9);
            composition.originalTexture().bind(10);
            return;
        }
        FrameBuffer primary = atlas;
        primary.getColorBufferTexture().bind(4);
        atlas.getTextureAttachments().get(1).bind(9);
        secondAtlas.getColorBufferTexture().bind(10);
    }

    private void shadows(LightingFrame frame, LightingFrame.Light l, RenderStats stats) {
        surfaceTime = frame.time;
        if (atlas == null || l.resolution > resolution)
            throw new IllegalStateException("Shadow quality/resolution changed after frame preparation; prepare targets before submission");
        frame.casterIndex.query(frame, l, 256, frame.staticCasterCount);
        selectedCasters += frame.casterIndex.candidates.size;
        TextureArrayBundle active = currentPublication();
        boolean fallback = !l.arrayShadows && publication != null;
        if (fallback && !allowStandalone) {
            throw new LightingAdmissionException("Unprepared native shadow light");
        }
        if (l.arrayShadows && publication != null) {
            arrayShadowLights++;
        } else {
            classicShadowLights++;
        }
        try {
            drawShadowDepths(frame, l, stats, fallback ? classicFirst : firstShadow,
                    fallback ? classicSecond : secondShadow, l.arrayShadows ? active : null);
        } finally {
            batch.finishShadows();
        }
    }

    private void drawShadowDepths(LightingFrame frame, LightingFrame.Light l, RenderStats stats,
                                  ShaderProgram first, ShaderProgram second, TextureArrayBundle array) {
        shadowMap(frame, l, stats, atlas, frame.casterIndex.candidates, first, true, array);
        long start = System.nanoTime(), bytes = batch.uploadedBytes;
        int draws = stats.drawCalls, uploads = batch.uploads;
        boolean gpuTimer = beginTwoDepthGpuTimer();
        secondShadowMap(l, stats, second, array == null ? shadowColorSlots : 1);
        if (gpuTimer) endTwoDepthGpuTimer();
        twoDepthShadowCpuNs += System.nanoTime() - start;
        twoDepthShadowDraws += stats.drawCalls - draws;
        twoDepthShadowUploads += batch.uploads - uploads;
        twoDepthShadowUploadedBytes += batch.uploadedBytes - bytes;
    }

    private void shadowMap(LightingFrame frame, LightingFrame.Light l, RenderStats stats, FrameBuffer output,
                           com.badlogic.gdx.utils.IntArray candidates, ShaderProgram program, boolean identityTarget,
                           TextureArrayBundle array) {
        prepareShadowTarget(output, identityTarget);
        program.bind();
        program.setUniformi("u_entityParams", 11);
        program.setUniformf("u_time", surfaceTime);
        program.setUniformf("u_light", l.x, l.y, l.z);
        program.setUniformf("u_range", l.radius);
        setShadowCamera(l);
        for (int face = 0; face < 6; face++) {
            currentPublication();
            shadowView(l, program, face, true);
            if (face > 0) {
                batch.replayBound(program, stats);
                continue;
            }
            batch.beginShadows(program, stats, array);
            for (int i = 0; i < candidates.size; i++) {
                LightingFrame.Caster c = frame.casters.get(candidates.get(i));
                if (LightingBatch.shadowVertices(c) == 0) {
                    continue;
                }
                if (publication != null && (c.texture != c.preparedTexture
                        || array != null && array.handle2layer.get(c.texture, -1) != c.shadowLayer)) {
                    throw new LightingAdmissionException("Shadow caster changed after preparation for handle " + c.texture);
                }
                if (c.surface.actorShadowRectangle != null && c.surface.shadowVertices == c.surface.actorShadowRectangle.vertices)
                    c.surface.actorShadowRectangle.faceLight(l.x, l.y);
                batch.material(c.surface.materialShader, c.surface.materialParameters);
                batch.draw(c.surface, c.texture, c.u1, c.v1, c.u2, c.v2, c.surface.materialColor, 0, null, 0, 0, true, true, null, -1);
            }
            batch.flush();
        }
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
    }

    private void prepareShadowTarget(FrameBuffer output, boolean identityTarget) {
        Gdx.gl.glBindFramebuffer(GL20.GL_FRAMEBUFFER, output.getFramebufferHandle());
        Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthMask(true);
        Gdx.gl.glDepthFunc(GL20.GL_LESS);
        zero.clear();
        zero.put(0, 1);
        Gdx.gl30.glClearBufferfv(GL30.GL_COLOR, 0, zero);
        if (identityTarget) {
            zero.clear();
            zero.put(0, 0);
            Gdx.gl30.glClearBufferfv(GL30.GL_COLOR, 1, zero);
        }
        zero.clear();
        zero.put(0, 1);
        Gdx.gl30.glClearBufferfv(GL30.GL_DEPTH, 0, zero);
        zero.put(0, 0);
    }

    private void setShadowCamera(LightingFrame.Light l) {
        shadowRadius = l.radius;
        projection.setToProjection(.05f, l.radius + 256, 90, 1);
        eye.set(l.x, l.y, l.z);
    }

    private void shadowView(LightingFrame.Light l, ShaderProgram program, int face, boolean rebuild) {
        Gdx.gl.glViewport((face % 3) * l.resolution, (face / 3) * l.resolution, l.resolution, l.resolution);
        Matrix4 matrix = shadowMatrices[face];
        if (rebuild) {
            target.set(eye).add(DIRECTIONS[face * 3], DIRECTIONS[face * 3 + 1], DIRECTIONS[face * 3 + 2]);
            up.set(UPS[face * 3], UPS[face * 3 + 1], UPS[face * 3 + 2]);
            view.setToLookAt(eye, target, up);
            matrix.set(projection).mul(view);
        }
        program.bind();
        program.setUniformMatrix("u_matrix", matrix);
    }

    private void secondShadowMap(LightingFrame.Light l, RenderStats stats, ShaderProgram secondShadow, int identityUnit) {
        if (secondAtlas == null) throw new IllegalStateException("Two-depth target was not prepared");
        atlas.getTextureAttachments().get(1).bind(identityUnit);
        prepareShadowTarget(secondAtlas, false);
        secondShadow.bind();
        // Managed shader relinking resets sampler values, even if GL reused the name.
        secondShadow.setUniformi("u_firstIdentity", identityUnit);
        secondShadow.setUniformi("u_entityParams", 11);
        secondShadow.setUniformf("u_time", surfaceTime);
        secondShadow.setUniformf("u_light", l.x, l.y, l.z);
        secondShadow.setUniformf("u_range", l.radius);
        // A publication callback may have changed the light between depths.
        boolean rebuild = Float.compare(eye.x, l.x) != 0 || Float.compare(eye.y, l.y) != 0
                || Float.compare(eye.z, l.z) != 0 || shadowRadius != l.radius;
        if (rebuild) {
            setShadowCamera(l);
        }
        for (int face = 0; face < 6; face++) {
            currentPublication();
            shadowView(l, secondShadow, face, rebuild);
            batch.replayBound(secondShadow, stats);
        }
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
    }

    public void abort() {
        if (batch != null) batch.abort();
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
    }

    public long textureBytes() {
        long pixels = (long) resolution * resolution * 6;
        // A has complete+decor (2 × [R32F + depth]); B has [d1,id1,depth] + d2 + depth + decor.
        return (long) width * height * 8 + pixels * 20;
    }

    public void dispose() {
        validatedContext = null;
        if (batch != null) batch.dispose();
        disposeReceivers();
        if (twoDepthGpuQueries != null) Gdx.gl30.glDeleteQueries(twoDepthGpuQueries.length, twoDepthGpuQueries, 0);
        twoDepthGpuQueries = null;
        twoDepthGpuPending = null;
        twoDepthGpuQueryIndex = 0;
        twoDepthShadowGpuNs = -1;
        if (firstShadow != null) firstShadow.dispose();
        if (secondShadow != null) secondShadow.dispose();
        if (classicFirst != null) {
            classicFirst.dispose();
        }
        if (classicSecond != null) {
            classicSecond.dispose();
        }
        classicFirst = classicSecond = null;
        preparedToken = null;
        if (accumulate != null) accumulate.dispose();
        if (screen != null) screen.dispose();
        if (scratch != null) scratch.dispose();
        if (atlas != null) atlas.dispose();
        if (secondAtlas != null) secondAtlas.dispose();
        batch = null;
        firstShadow = secondShadow = accumulate = null;
        screen = null;
        scratch = atlas = secondAtlas = null;
        width = height = resolution = 0;
    }


    private void disposeReceivers() {
        if (receiver != null) {
            receiver.dispose();
        }
        if (mappedReceiver != null) {
            mappedReceiver.dispose();
        }
        if (classicReceiver != null) {
            classicReceiver.dispose();
        }
        if (classicMappedReceiver != null) {
            classicMappedReceiver.dispose();
        }
        receiver = mappedReceiver = classicReceiver = classicMappedReceiver = null;
    }
}
