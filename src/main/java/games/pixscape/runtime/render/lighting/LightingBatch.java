package games.pixscape.runtime.render.lighting;

import games.pixscape.runtime.render.batch.BatchFactory;
import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.*;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.NumberUtils;
import games.pixscape.runtime.component.ShaderParamsComponent;
import games.pixscape.runtime.render.batch.ShaderParameterRows;
import games.pixscape.runtime.render.batch.ShaderParameterTexture;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.service.AtlasRuntimeService.TextureArrayBundle;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.service.TextureRegistry;

/**
 * Ordered triangles: four receiver pages, array layers or classic slots for shadows.
 */
final class LightingBatch {
    // Shadow vertices are deliberately independent of receiver vertices: only these fields reach d1/d2.
    private static final int SHADOW_POSITION = 0, SHADOW_UV = 3, SHADOW_COLOR = 5, SHADOW_FLAGS = 9, SHADOW_EXCLUSION = 13;
    private static final int SHADOW_STRIDE = 20, BASE_STRIDE = 28, MAPPED_STRIDE = 35, CAPACITY = 12288;
    private int stride = BASE_STRIDE;
    private final int shadowSlots;
    private int colorSlots = 4;
    private final float[] data = new float[CAPACITY * MAPPED_STRIDE];
    private final int[] handles = new int[8];
    private TextureArrayBundle colorArray;
    private boolean planning;

    private static final class ReplayBatch {
        final Mesh mesh;
        final ShaderParameterTexture parameters = ShaderRegistry.hasSurfaceShaders() ? new ShaderParameterTexture(ShaderParameterRows.DEFAULT_CAPACITY) : null;
        final int[] handles = new int[8];
        int vertices, textures;

        ReplayBatch() {
            mesh = shadowMesh();
        }
    }

    private final com.badlogic.gdx.utils.Array<ReplayBatch> replayBatches = new com.badlogic.gdx.utils.Array<ReplayBatch>();
    private int replayCount;
    long uploadedBytes;
    int uploads;
    private final int[] normalHandles = new int[4], boundNormals = new int[4];
    private int normalTextures;
    private final NormalMapBasis basis = new NormalMapBasis();
    private boolean mapped;
    private final Mesh mesh;
    private Mesh mappedMesh;
    // GWT emulates tiny array copies with temporary JS arrays; keep native copies unchanged.
    private final boolean htmlVertexCopies = Gdx.app.getType() == Application.ApplicationType.WebGL;
    private int vertices, textures, blend = -1;
    private boolean retainReplay;
    private ShaderProgram shader;
    private static final int PARAMETER_UNIT = 11;
    private final ShaderParameterRows parameterRows = new ShaderParameterRows(ShaderParameterRows.DEFAULT_CAPACITY);
    private final ShaderParameterTexture parameterTexture = ShaderRegistry.hasSurfaceShaders() ? new ShaderParameterTexture(ShaderParameterRows.DEFAULT_CAPACITY) : null;
    private int material = -1;

    void material(int shaderIndex, ShaderParamsComponent parameters) {
        int selected = ShaderRegistry.getSurface(shaderIndex) == null ? -1 : shaderIndex;
        if (material != selected) {
            flush();
            material = selected;
            parameterRows.setLayout(ShaderRegistry.getParameterLayout(selected));
        }
        if (parameterRows.setEntityParameters(selected < 0 || parameters == null ? null : parameters.floats) < 0) {
            flush();
            parameterRows.setEntityParameters(parameters.floats);
        }
    }

    private RenderStats stats;

    LightingBatch() {
        this(4);
    }

    LightingBatch(int shadowSlots) {
        this(shadowSlots, true);
    }

    LightingBatch(int shadowSlots, boolean normalMaps) {
        if (shadowSlots != 4 && shadowSlots != 8)
            throw new IllegalArgumentException("Shadow slots must be four or eight");
        this.shadowSlots = shadowSlots;
        mesh = receiverMesh();
        prepareNormalMaps(normalMaps);
    }

    /**
     * Cold variant preparation; submission only uses the selected, already prepared mesh.
     */
    void prepareNormalMaps(boolean enabled) {
        if (!enabled) {
            if (mappedMesh != null) mappedMesh.dispose();
            mappedMesh = null;
            return;
        }
        if (mappedMesh == null)
            mappedMesh = new Mesh(BatchFactory.vertexDataType(), false, CAPACITY, 0, new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
                    new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_uv"),
                    new VertexAttribute(VertexAttributes.Usage.Normal, 3, "a_normal"),
                    new VertexAttribute(VertexAttributes.Usage.ColorUnpacked, 4, "a_color"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_flags"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_screen"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 3, "a_normalUV"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_normalBasis"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_exclusionId"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 3, "a_curveNormal"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_surfaceMaterial"),
                    new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_surfaceRegion"));
    }

    private static Mesh shadowMesh() {
        return new Mesh(BatchFactory.vertexDataType(), false, CAPACITY, 0,
                new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
                new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_uv"),
                new VertexAttribute(VertexAttributes.Usage.ColorUnpacked, 4, "a_color"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_flags"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_exclusionId"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_surfaceMaterial"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_surfaceRegion"));
    }

    private static Mesh receiverMesh() {
        VertexAttribute[] attributes = {
                new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
                new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_uv"),
                new VertexAttribute(VertexAttributes.Usage.Normal, 3, "a_normal"),
                new VertexAttribute(VertexAttributes.Usage.ColorUnpacked, 4, "a_color"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_flags"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_screen"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_exclusionId"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 3, "a_curveNormal"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_surfaceMaterial"),
                new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_surfaceRegion")};
        return new Mesh(BatchFactory.vertexDataType(), false, CAPACITY, 0, attributes);
    }

    /**
     * Explicit frame preparation, before submission. Release excess scene capacity here only.
     */
    void prepareReplayCapacity(int count) {
        abort();
        while (replayBatches.size < count) replayBatches.add(new ReplayBatch());
        while (replayBatches.size > count) {
            ReplayBatch b = replayBatches.pop();
            b.mesh.dispose();
            if (b.parameters != null) b.parameters.close();
        }
        replayBatches.shrink();
    }

    int replayCapacity() {
        return replayBatches.size;
    }

    long replayBytes() {
        return (long) replayBatches.size * CAPACITY * SHADOW_STRIDE * 4;
    }

    void begin(ShaderProgram shader, RenderStats stats) {
        begin(shader, stats, false);
    }

    void begin(ShaderProgram shader, RenderStats stats, boolean retainReplay) {
        this.shader = shader;
        this.stats = stats;
        this.retainReplay = retainReplay;
        colorArray = null;
        vertices = textures = 0;
        blend = -1;
        replayCount = 0;
        mapped = false;
        stride = retainReplay ? SHADOW_STRIDE : BASE_STRIDE;
        normalTextures = 0;
        colorSlots = retainReplay ? shadowSlots : 4;
        material = -1;
        parameterRows.setLayout(null);
    }

    void beginMapped(ShaderProgram shader, RenderStats stats) {
        begin(shader, stats, false);
        mapped = true;
        stride = MAPPED_STRIDE;
        for (int i = 0; i < 4; i++) boundNormals[i] = 0;
    }

    void beginReceivers(ShaderProgram program, RenderStats stats, TextureArrayBundle array, boolean mapped) {
        if (mapped) {
            beginMapped(program, stats);
        } else {
            begin(program, stats);
        }
        colorArray = array;
        colorSlots = array == null ? 4 : 1;
    }

    void beginShadows(ShaderProgram program, RenderStats stats, TextureArrayBundle array) {
        begin(program, stats, true);
        colorArray = array;
        colorSlots = array == null ? shadowSlots : 1;
    }

    static int shadowVertices(LightingFrame.Caster caster) {
        if (caster == null || caster.surface == null || caster.surface.vertices == null
                || caster.surface.vertices.length % 8 != 0) {
            throw new LightingAdmissionException("Shadow caster has no valid prepared geometry");
        }
        LightingSurface surface = caster.surface;
        return surface.shadowVertices == null ? surface.vertices.length / 8 : surface.shadowVertexCount;
    }

    int requiredReplayBatches(LightingFrame frame, com.badlogic.gdx.utils.IntArray candidates) {
        return requiredReplayBatches(frame, candidates, null);
    }

    /** Dry run over the selected casters. Shares material rows, slot admission and flush boundaries with draw. */
    int requiredReplayBatches(LightingFrame frame, com.badlogic.gdx.utils.IntArray candidates, TextureArrayBundle array) {
        beginShadows(null, null, array);
        planning = true;
        try {
            for (int i = 0; i < candidates.size; i++) {
                LightingFrame.Caster caster = frame.casters.get(candidates.get(i));
                int count = shadowVertices(caster);
                if (count == 0) {
                    continue;
                }
                if (array == null) {
                    Texture page = TextureRegistry.getByHandle(caster.texture);
                    if (page == null || page.getTextureObjectHandle() == 0) {
                        throw new LightingAdmissionException("Missing classic shadow texture " + caster.texture);
                    }
                }
                material(caster.surface.materialShader, caster.surface.materialParameters);
                colorSlot(caster.texture);
                while (count > 0) {
                    if (vertices == CAPACITY) {
                        flush();
                        colorSlot(caster.texture);
                    }
                    int n = Math.min(count, CAPACITY - vertices);
                    vertices += n;
                    count -= n;
                }
            }
            flush();
            return replayCount;
        } finally {
            planning = false;
            abort();
        }
    }

    private int colorSlot(int texture) {
        if (colorArray != null) {
            return LightingRenderer.colorLayer(colorArray, texture, false);
        }
        for (int i = 0; i < textures; i++) {
            if (handles[i] == texture) {
                return i;
            }
        }
        if (textures == colorSlots) {
            flush();
        }
        handles[textures] = texture;
        return textures++;
    }

    /** End the synchronous twelve-face sequence without retaining the borrowed GPU snapshot. */
    void finishShadows() {
        colorArray = null;
        retainReplay = false;
    }

    void replay() {
        if (!retainReplay) {
            return;
        }
        shader.bind();
        replayBound(shader, stats);
    }

    /** Only for immediate replay after binding the face program and its uniforms. */
    void replayBound(ShaderProgram shader, RenderStats stats) {
        if (!retainReplay) {
            return;
        }
        this.shader = shader;
        this.stats = stats;
        for (int i = 0; i < replayCount; i++) {
            ReplayBatch b = replayBatches.get(i);
            bindTextures(b.handles, b.textures);
            if (b.parameters != null) b.parameters.bind(PARAMETER_UNIT);
            b.mesh.render(shader, GL20.GL_TRIANGLES, 0, b.vertices);
            if (stats != null) {
                stats.drawCalls++;
                stats.replayDraws++;
                stats.drawnVertices += b.vertices;
                stats.textureBinds += colorSlots;
            }
        }
    }

    /**
     * Reuses the retained shadow meshes with another shadow program without uploading vertices.
     */
    void replay(ShaderProgram shader, RenderStats stats) {
        this.shader = shader;
        this.stats = stats;
        replay();
    }

    void draw(LightingSurface surface, int texture, float u1, float v1, float u2, float v2, float color,
              int blendMode, float[] quad, float offsetX, float offsetY, boolean shadow, boolean supported,
              FrameRenderQueue vfx, int entry) {
        if (blend != blendMode) {
            flush();
            blend = blendMode;
            if (shadow) Gdx.gl.glDisable(GL20.GL_BLEND);
            else {
                Gdx.gl.glEnable(GL20.GL_BLEND);
                boolean alpha = blend == 1 || blend == 2;
                Gdx.gl.glBlendFuncSeparate(alpha ? GL20.GL_ONE : GL20.GL_ONE,
                        alpha ? GL20.GL_ONE_MINUS_SRC_ALPHA : GL20.GL_ZERO, GL20.GL_ONE, alpha ? GL20.GL_ONE_MINUS_SRC_ALPHA : GL20.GL_ZERO);
            }
        }
        int slot = colorSlot(texture);
        games.pixscape.runtime.service.NormalMapBinding normal = shadow ? null : surface.normalMap;
        int normalSlot = -1;
        if (!shadow && mapped && normal != null && colorArray != null) {
            normalSlot = colorArray.normalLayer(normal.textureHandle);
        } else if (!shadow && mapped && normal != null) {
            for (int i = 0; i < normalTextures; i++)
                if (normalHandles[i] == normal.textureHandle) {
                    normalSlot = i;
                    break;
                }
            if (normalSlot < 0) {
                if (normalTextures == 4) {
                    flush();
                    normalTextures = 0;
                    slot = colorSlot(texture);
                }
                normalSlot = normalTextures;
                normalHandles[normalTextures++] = normal.textureHandle;
            }
        }
        boolean mirrorNormalX = surface.actor && (surface.rotated ? v1 > v2 : u1 > u2);
        boolean mirrorNormalY = surface.actor && (surface.rotated ? u1 > u2 : v1 > v2);
        boolean groundMap = normalSlot >= 0 && quad != null && surface.groundReceiver;
        if (normalSlot >= 0 && quad != null) {
            basis.set(normal, quad, groundMap, false, mirrorNormalX, mirrorNormalY);
        }
        int encodedSlot = groundMap ? NormalMapBasis.GROUND_OFFSET + normalSlot : normalSlot;
        if (colorArray != null) {
            encodedSlot = normalSlot < 0 ? 0 : groundMap ? -normalSlot : normalSlot;
        }
        int packed = NumberUtils.floatToIntColor(color);
        float r = (packed & 255) / 255f, g = ((packed >>> 8) & 255) / 255f, b = ((packed >>> 16) & 255) / 255f, a = ((packed >>> 24) & 255) / 255f;
        float[] source = shadow && surface.shadowVertices != null ? surface.shadowVertices : !shadow && surface.receiverVertices != null ? surface.receiverVertices : surface.vertices;
        if (shadow && surface.actorShadowRectangle != null && source == surface.actorShadowRectangle.vertices)
            source = surface.actorShadowRectangle.lightVertices;
        int sourceLength = shadow && surface.shadowVertices != null ? surface.shadowVertexCount * 8 : source.length;
        for (int i = 0; i < sourceLength; i += 8) {
            if (vertices == CAPACITY) {
                flush();
                slot = colorSlot(texture);
            }
            int o = vertices++ * stride;
            if (shadow) {
                if (htmlVertexCopies) {
                    data[o + SHADOW_POSITION] = source[i];
                    data[o + SHADOW_POSITION + 1] = source[i + 1];
                    data[o + SHADOW_POSITION + 2] = source[i + 2];
                } else System.arraycopy(source, i, data, o + SHADOW_POSITION, 3);
                float u = source[i + 3], v = source[i + 4];
                data[o + SHADOW_UV] = u1 + (surface.rotated ? 1f - v : u) * (u2 - u1);
                data[o + SHADOW_UV + 1] = v2 + (surface.rotated ? u : v) * (v1 - v2);
                data[o + SHADOW_COLOR] = r;
                data[o + SHADOW_COLOR + 1] = g;
                data[o + SHADOW_COLOR + 2] = b;
                data[o + SHADOW_COLOR + 3] = a;
                data[o + SHADOW_FLAGS] = slot;
                data[o + SHADOW_FLAGS + 1] = surface.twoSided ? 1 : 0;
                data[o + SHADOW_FLAGS + 2] = surface.twoSided ? 1 : 0;
                data[o + SHADOW_FLAGS + 3] = surface.alphaThreshold;
                data[o + SHADOW_EXCLUSION] = surface.casterShadowGroup();
                data[o + SHADOW_STRIDE - 6] = material;
                data[o + SHADOW_STRIDE - 5] = parameterRows.currentId();
                region(o + SHADOW_STRIDE - 4, u1, v1, u2, v2);
                if (surface.actorShadowRectangle != null && source == surface.actorShadowRectangle.lightVertices) {
                    data[o + SHADOW_UV] = surface.rotated ? 1f - v : u;
                    data[o + SHADOW_UV + 1] = surface.rotated ? u : v;
                    // Carry actor atlas bounds in color RGB and flags.z; alpha remains the image alpha multiplier.
                    data[o + SHADOW_COLOR] = u1;
                    data[o + SHADOW_COLOR + 1] = v2;
                    data[o + SHADOW_COLOR + 2] = u2;
                    data[o + SHADOW_FLAGS + 1] = 10;
                    data[o + SHADOW_FLAGS + 2] = v1;
                }
                continue;
            }
            if (htmlVertexCopies) {
                data[o] = source[i];
                data[o + 1] = source[i + 1];
                data[o + 2] = source[i + 2];
            } else System.arraycopy(source, i, data, o, 3);
            float u = source[i + 3], v = source[i + 4];
            if (vfx != null) {
                // Unlit VFX mask light with the six vertices of the native coverage quad.
                int corner = ForwardTopology.CORNERS[i / 8];
                if (vfx.hasVertexColors(entry)) {
                    packed = NumberUtils.floatToIntColor(vfx.drawColor(entry, corner));
                    r = (packed & 255) / 255f;
                    g = ((packed >>> 8) & 255) / 255f;
                    b = ((packed >>> 16) & 255) / 255f;
                    a = (packed >>> 24) / 255f;
                }
                data[o + 3] = vfx.drawU(entry, corner);
                data[o + 4] = vfx.drawV(entry, corner);
            } else {
                data[o + 3] = u1 + (surface.rotated ? 1f - v : u) * (u2 - u1);
                data[o + 4] = v2 + (surface.rotated ? u : v) * (v1 - v2);
            }
            if (mapped) {
                if (groundMap && i == 24) {
                    basis.set(normal, quad, true, true, mirrorNormalX, mirrorNormalY);
                }
                float nu = mirrorNormalX ? 1f - u : u;
                float nv = mirrorNormalY ? 1f - v : v;
                data[o + 18] = normalSlot < 0 ? 0 : normal.u0 + normal.ux * nu + normal.uy * nv;
                data[o + 19] = normalSlot < 0 ? 0 : normal.v0 + normal.vx * nu + normal.vy * nv;
                data[o + 20] = encodedSlot;
                data[o + 21] = basis.ux;
                data[o + 22] = basis.uy;
                data[o + 23] = basis.vx;
                data[o + 24] = basis.vy;
            }
            if (htmlVertexCopies) {
                data[o + 5] = source[i + 5];
                data[o + 6] = source[i + 6];
                data[o + 7] = source[i + 7];
            } else System.arraycopy(source, i + 5, data, o + 5, 3);
            int macro = o + (mapped ? 26 : 19), normalIndex = i / 8 * 3;
            float[] curve = surface.curveNormals;
            data[macro] = curve == null ? source[i + 5] : curve[normalIndex];
            data[macro + 1] = curve == null ? source[i + 6] : curve[normalIndex + 1];
            data[macro + 2] = curve == null ? source[i + 7] : curve[normalIndex + 2];
            data[o + 8] = r;
            data[o + 9] = g;
            data[o + 10] = b;
            data[o + 11] = a;
            boolean completed = !shadow && surface.receiverVertices != null && surface.vertices[i + 5] == 0 && surface.vertices[i + 6] == 0 && surface.vertices[i + 7] == 0;
            data[o + 12] = slot;
            data[o + 13] = (completed ? 3 : surface.approximate ? 2 : 1) * (supported && surface.receiveLight && !ShaderRegistry.isUnlit(material) ? 1 : -1);
            // Receiver side/provenance: 0 = facade decor, 1 = two-sided, -1 = actor, -2 = sprite-oriented tile.
            // Keep shadow flags unchanged; ordinary local actor meshes may also be one-sided.
            data[o + 14] = surface.receiverLightingMode(i);
            data[o + 15] = blendMode == 7 ? .5f : blendMode == 0 ? -2 : blendMode == 2 ? -3 : -1;
            // Simple sheets share the color triangles BL-TL-TR / BL-TR-BR, including a freely moved TR.
            // Local descriptions and tile receivers keep their existing UV topology and placement.
            if (quad != null && surface.imageQuad) {
                int c = SpriteSurfaceSupport.corner(i / 8) * 2;
                data[o + 16] = quad[c];
                data[o + 17] = quad[c + 1];
            } else if (quad != null) {
                data[o + 16] = quad[0] + u * (quad[6] - quad[0]) + v * (quad[2] - quad[0]);
                data[o + 17] = quad[1] + u * (quad[7] - quad[1]) + v * (quad[3] - quad[1]);
            } else {
                data[o + 16] = LightingCoordinates.screenX(source[i], source[i + 1]) + offsetX;
                data[o + 17] = LightingCoordinates.screenY(source[i], source[i + 1], source[i + 2]) + offsetY;
            }
            data[o + (mapped ? 25 : 18)] = surface.receiverShadowGroup(i);
            data[o + stride - 6] = material;
            data[o + stride - 5] = parameterRows.currentId();
            region(o + stride - 4, u1, v1, u2, v2);
        }
    }

    private void region(int o, float u1, float v1, float u2, float v2) {
        data[o] = Math.min(u1, u2);
        data[o + 1] = Math.min(v1, v2);
        data[o + 2] = Math.max(u1, u2);
        data[o + 3] = Math.max(v1, v2);
    }

    void flush() {
        if (vertices == 0) return;
        if (planning) {
            replayCount++;
            vertices = textures = 0;
            parameterRows.afterFlush();
            return;
        }
        shader.bind();
        bindTextures(handles, textures);
        if (mapped && colorArray == null) { bindNormalTextures(); }
        Mesh active = mapped ? mappedMesh : mesh;
        if (retainReplay) {
            if (mapped || replayCount >= replayBatches.size)
                throw new IllegalStateException("Shadow replay capacity must be prepared before submission");
            ReplayBatch b = replayBatches.get(replayCount++);
            active = b.mesh;
            b.vertices = vertices;
            b.textures = textures;
            if (colorArray == null) {
                System.arraycopy(handles, 0, b.handles, 0, textures);
            }
            if (b.parameters != null)
                b.parameters.upload(parameterRows.data(), parameterRows.rowCount(), PARAMETER_UNIT);
        }
        if (!retainReplay && parameterTexture != null)
            parameterTexture.upload(parameterRows.data(), parameterRows.rowCount(), PARAMETER_UNIT);
        active.setVertices(data, 0, vertices * stride);
        active.render(shader, GL20.GL_TRIANGLES, 0, vertices);
        uploads++;
        uploadedBytes += (long) vertices * stride * 4;
        if (stats != null) {
            stats.drawCalls++;
            stats.flushes++;
            stats.textureBinds += colorSlots;
            stats.bufferUploads++;
            stats.bufferUploadBytes += (long) vertices * stride * 4;
            stats.uploadedVertices += vertices;
            stats.drawnVertices += vertices;
        }
        vertices = 0;
        textures = 0;
        parameterRows.afterFlush();
    }

    private void bindTextures(int[] source, int count) {
        if (colorArray != null) {
            colorArray.publicationToken();
            colorArray.textureArray.bind(0);
            return;
        }
        for (int i = 0; i < count; i++) {
            Texture t = TextureRegistry.getByHandle(source[i]);
            if (t == null) throw new IllegalStateException("Lighting texture handle is not registered: " + source[i]);
            t.bind(i);
        }
        // All active sampler uniforms need complete, non-attachment textures on WebGL.
        // A preceding accumulation leaves the scratch attachment bound on unit 1.
        Texture first = TextureRegistry.getByHandle(source[0]);
        if (first == null) throw new IllegalStateException("Lighting texture handle is not registered: " + source[0]);
        for (int i = count; i < colorSlots; i++) first.bind(i);
    }

    private void bindNormalTextures() {
        for (int i = 0; i < 4; i++) {
            int handle = normalTextures == 0 ? TextureRegistry.WHITE_HANDLE : normalHandles[i < normalTextures ? i : 0];
            if (boundNormals[i] == handle) continue;
            Texture texture = TextureRegistry.getByHandle(handle);
            if (texture == null || texture.getTextureObjectHandle() == 0)
                throw new IllegalStateException("Normal page texture is not live: " + handle);
            texture.bind(i + 5);
            boundNormals[i] = handle;
            if (stats != null) stats.textureBinds++;
        }
    }

    void abort() {
        vertices = textures = replayCount = 0;
        blend = -1;
        retainReplay = false;
        colorArray = null;
    }

    void dispose() {
        abort();
        for (ReplayBatch b : replayBatches) {
            b.mesh.dispose();
            if (b.parameters != null) b.parameters.close();
        }
        if (parameterTexture != null) parameterTexture.close();
        replayBatches.clear();
        mesh.dispose();
        if (mappedMesh != null) mappedMesh.dispose();
    }
}
