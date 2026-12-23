package games.pixscape.runtime.render.lighting;

import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.*;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Array;
import games.pixscape.runtime.component.*;
import games.pixscape.runtime.component.light.PointLightComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.render.*;
import games.pixscape.runtime.render.batch.*;
import games.pixscape.runtime.render.batch.performance.RenderStats;
import games.pixscape.runtime.render.batch.performance.RenderStatsSink;
import games.pixscape.runtime.service.*;
import games.pixscape.runtime.spatial.ActorSpatialRectangleData;
import games.pixscape.runtime.spatial.ActorSpatialRectangles;
import games.pixscape.runtime.system.CullingSystem;
import games.pixscape.runtime.system.DirtyFlushSystem;
import games.pixscape.runtime.system.DirtyTrackerSystem;
import games.pixscape.runtime.system.LightingGeometrySystem;
import games.pixscape.runtime.system.RenderSpriteSyncSystem;
import games.pixscape.runtime.system.UpdateWorldGeometrySystem;
import games.pixscape.runtime.system.RenderSubmitSystem;

import static org.junit.Assert.*;

/** Real ECS publication and receivers. Only the ground is submitted to isolate the cast shadow. */
final class GroundGlScene implements AutoCloseable {
    static final int NEUTRAL = 1, RELIEF = 10, TILT = 30;
    final String name;
    final boolean forward;
    final OrthographicCamera camera = new OrthographicCamera(4096, 3072);
    final FrameRenderQueue queue = new FrameRenderQueue(16);
    final DynamicEntityRenderState d = new DynamicEntityRenderState(16);
    final LayerStateSOA layers = new LayerStateSOA(2);
    final LightingGeometrySystem geometry = new LightingGeometrySystem(d, new TiledRenderState(4), queue, layers);
    final CullingSystem culling = new CullingSystem(camera, d);
    final RenderStats stats = new RenderStats();
    final RenderSubmitSystem submit;
    final World world;
    final int[] floors = new int[12];
    final int actor, lamp, shader;
    final AnimationComponent animation;
    final PointLightComponent point;
    final Texture white, other, mask;
    final MetricsBatch batch;
    final AtlasRuntimeService.TextureArrayBundle bundle;
    FrameBuffer output;

    GroundGlScene(boolean forward) {
        this(forward, false);
    }

    GroundGlScene(boolean forward, boolean syncSprites) {
        this.forward = forward;
        name = forward ? "Forward" : "Legacy";
        layers.touchLayerIndex(1);
        layers.enabled[0] = layers.enabled[1] = true;
        shader = ShaderRegistry.indexOf((forward ? ShaderMode.TEXTURE_ARRAY : ShaderMode.MULTI_TEXTURE).defaultShaderName());
        Pixmap color = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        color.setColor(Color.WHITE);
        color.fill();
        white = new Texture(color);
        other = new Texture(color);
        Pixmap alpha = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        alpha.setBlending(Pixmap.Blending.None);
        alpha.setColor(0xffffff99);
        alpha.fill();
        alpha.setColor(0xffffff55);
        alpha.fillRectangle(24, 30, 28, 48);
        mask = new Texture(alpha);
        Array<Texture> normalPages = new Array<>();
        NormalMapAtlas maps = normals(normalPages);
        if (forward) {
            Array<Texture> pages = Array.with(white, other, mask);
            pages.addAll(normalPages);
            bundle = AtlasRuntimeService.buildTextureArrayFromTextures(pages, 128, 96, GLCaps.detect());
            TextureArrayMeshBatch array = new TextureArrayMeshBatch(64);
            array.setTextureArrayBundle(bundle);
            batch = array;
        } else {
            bundle = null;
            batch = new MultiTextureMeshBatch(64);
        }
        for (Texture page : normalPages) page.getTextureData().consumePixmap().dispose();
        alpha.dispose();
        color.dispose();
        submit = new RenderSubmitSystem(layers, queue, camera, 0, 0, 0, batch, stats, new RenderStatsSink(100), forward);
        var builder = new WorldConfigurationBuilder();
        if (syncSprites) {
            builder.with(new DirtyTrackerSystem(32), new UpdateWorldGeometrySystem(), new RenderSpriteSyncSystem(d));
        }
        builder.with(culling, geometry, submit);
        if (syncSprites) {
            builder.with(new DirtyFlushSystem());
        }
        world = new World(builder.build());
        submit.setEnabled(false);
        culling.setEnabled(false);
        geometry.setEnabled(false);
        for (int i = 0; i < floors.length; i++) {
            floors[i] = createSlot(white);
        }
        actor = createSlot(mask);
        d.blend[actor] = 1;
        int e = entity(actor);
        world.getMapper(TransformComponent.class).create(e);
        SpatialFootprintComponent foot = world.getMapper(SpatialFootprintComponent.class).create(e);
        foot.radiusPx = 55;
        foot.localOffsetXPx = 30;
        foot.localOffsetYPx = -15;
        SpatialRepresentationComponent rep = world.getMapper(SpatialRepresentationComponent.class).create(e);
        rep.rectangles = new ActorSpatialRectangles();
        ActorSpatialRectangleData rect = new ActorSpatialRectangleData();
        rect.x = .18f;
        rect.width = .8f;
        rect.height = .95f;
        rep.rectangles.put(80, "walk", rect);
        rect = rect.copy();
        rect.height = .5f;
        rep.rectangles.put(80, "idle", rect);
        asset(actor).assetId = 80;
        animation = world.getMapper(AnimationComponent.class).create(e);
        animation.currentClip = "walk";
        moveActor(0, 250);
        lamp = createSlot(white);
        d.light[lamp] = 1;
        point = world.getMapper(PointLightComponent.class).create(entity(lamp));
        point.shadowResolution = 512;
        point.r = point.g = point.b = point.falloff = 1;
        illuminate(0, -500, 1300, 4000);
        point.shadowQuality = 1;
        world.process();
        geometry.publishAuthoringNormals(maps);
        geometry.prepareRuntimeAvailability();
        resize(1024, 768, true);
        submit.setEnabled(true);
    }

    private Texture solid(int rgba) {
        Pixmap p = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        p.setColor(rgba);
        p.fill();
        Texture t = new Texture(p);
        return t;
    }

    private NormalMapAtlas normals(Array<Texture> pages) {
        TextureAtlas atlas = new TextureAtlas();
        int[] values = {0x8080ffff, 0xff8080ff, 0x008080ff, 0x80ff80ff, 0x800080ff, 0xc0c0daff};
        for (int i = 0; i < values.length; i++) {
            atlas.addRegion("axis__a" + (i + 1), solid(values[i]), 0, 0, 32, 32);
        }
        atlas.addRegion("tilt__a30", solid(0xfd8098ff), 0, 0, 32, 32);
        Pixmap neutral = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        neutral.setColor(0x8080ffff);
        neutral.fill();
        atlas.addRegion("full__a33", new Texture(neutral), 0, 0, 128, 96);
        // All 12 windows share the full atlas texels, including the linear filter footprint.
        Pixmap p = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        for (int y = 0; y < 96; y++) {
            for (int x = 0; x < 128; x++) {
                double a = .45 * x + .9 * Math.sin(.3 * y);
                double b = .58 * y + .5 * Math.sin(.41 * x);
                int r = (int) (128 + 79 * Math.cos(a) * Math.sin(b));
                int g = (int) (128 - 94 * Math.sin(a) * Math.cos(b));
                p.drawPixel(x, y, (r << 24) | (g << 16) | 0xbaff);
            }
        }
        Texture relief = new Texture(p);
        atlas.addRegion("relief__a10", relief, 0, 0, 128, 96);
        for (int i = 0; i < 12; i++) {
            atlas.addRegion("tile__a" + (11 + i), relief, i % 4 * 32, (2 - i / 4) * 32, 32, 32);
        }
        // The same asymmetric quadrants in native and rotated storage.
        Pixmap rotated = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        Pixmap nativeMap = new Pixmap(128, 96, Pixmap.Format.RGBA8888);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                int color = values[1 + x / 16 + 2 * (y / 16)];
                nativeMap.drawPixel(x, y, color);
                rotated.drawPixel(31 - y, x, color);
            }
        }
        // Match clamp-to-edge of the original 32x32 pages within the larger array.
        for (Pixmap page : new Pixmap[]{nativeMap, rotated}) {
            for (int i = 0; i <= 32; i++) {
                page.drawPixel(32, i, page.getPixel(31, Math.min(i, 31)));
                page.drawPixel(i, 32, page.getPixel(Math.min(i, 31), 31));
            }
        }
        atlas.addRegion("asym__a31", new Texture(nativeMap), 0, 0, 32, 32);
        atlas.addRegion("rot__a32", new Texture(rotated), 0, 0, 32, 32).rotate = true;
        pages.addAll(AtlasRuntimeService.getPageTextures(atlas));
        return new NormalMapAtlas("ground", atlas, null);
    }

    private int createSlot(Texture texture) {
        int e = world.create();
        int s = d.acquireSlotForEntity(e);
        d.enabled[s] = true;
        d.layerIndex[s] = 0;
        d.shader[s] = shader;
        d.textureHandle[s] = TextureRegistry.handleOf(texture);
        d.colorPacked[s] = Color.WHITE.toFloatBits();
        d.u2[s] = d.v2[s] = 1;
        world.getMapper(AABBComponent.class).create(e);
        world.getMapper(VisibilityComponent.class).create(e).visible = true;
        world.getMapper(SurfaceLightingComponent.class).create(e);
        world.getMapper(AssetRefComponent.class).create(e);
        return s;
    }

    int entity(int s) {
        return d.renderSlotToEntityId[s];
    }

    AssetRefComponent asset(int s) {
        return world.getMapper(AssetRefComponent.class).get(entity(s));
    }

    SurfaceLightingComponent material(int s) {
        return world.getMapper(SurfaceLightingComponent.class).get(entity(s));
    }

    void moveActor(float x, float y) {
        TransformComponent t = world.getMapper(TransformComponent.class).get(entity(actor));
        t.x = x;
        t.y = y;
        rect(actor, x - 300, y, 600, 650);
    }

    void illuminate(float x, float y, float z, float radius) {
        rect(lamp, x - 1, y - 1, 2, 2);
        point.height = z;
        point.radius = radius;
        point.intensity = 1;
    }

    void rect(int s, float x, float y, float w, float h) {
        AABBComponent a = world.getMapper(AABBComponent.class).get(entity(s));
        a.minX = d.x1[s] = d.x2[s] = x;
        a.maxX = d.x3[s] = d.x4[s] = x + w;
        a.minY = d.y1[s] = d.y4[s] = y;
        a.maxY = d.y2[s] = d.y3[s] = y + h;
    }

    void layout(boolean grid, int map, float altitude) {
        for (int i = 0; i < 12; i++) {
            int s = floors[i];
            d.enabled[s] = grid || i == 0;
            d.textureHandle[s] = TextureRegistry.handleOf(white);
            material(s).surface = SurfaceLightingComponent.Surface.GROUND;
            material(s).altitude = altitude;
            asset(s).assetId = grid && map == RELIEF ? 11 + i : !grid && map == NEUTRAL ? 33 : map;
            rect(s, -2048 + i % 4 * 1024, -1536 + i / 4 * 1024, grid ? 1024 : 4096, grid ? 1024 : 3072);
        }
    }

    void resize(int w, int h, boolean maps) {
        if (output != null) {
            output.dispose();
        }
        output = new FrameBuffer(Pixmap.Format.RGBA8888, w, h, false);
        output.begin();
        submit.setUseNormalMaps(maps);
        submit.prepareComposition();
        output.end();
    }

    void publish() {
        camera.update();
        culling.setEnabled(true);
        culling.process();
        culling.setEnabled(false);
        geometry.setEnabled(true);
        geometry.process();
        geometry.setEnabled(false);
        queue.clear();
        for (int s : floors) {
            if (d.visible[s]) {
                enqueue(s);
            }
        }
    }

    void enqueue(int s) {
        queue.addQuad(d.textureHandle[s], shader, 0, d.layerIndex[s], 0, 0, 0,
                d.x1[s], d.y1[s], d.x2[s], d.y2[s], d.x3[s], d.y3[s], d.x4[s], d.y4[s],
                d.u1[s], d.v1[s], d.u2[s], d.v2[s], d.colorPacked[s], (byte) 0,
                FrameRenderQueue.SOURCE_ECS, s, entity(s));
    }

    void draw() {
        stats.reset();
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        world.process();
    }

    Pixmap read() {
        output.begin();
        draw();
        Pixmap image = Pixmap.createFromFrameBuffer(0, 0, output.getWidth(), output.getHeight());
        output.end();
        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        return image;
    }

    @Override
    public void close() {
        output.dispose();
        world.dispose();
        batch.close();
        if (bundle != null) {
            bundle.textureArray.dispose();
        }
        mask.dispose();
        white.dispose();
        other.dispose();
    }
}
