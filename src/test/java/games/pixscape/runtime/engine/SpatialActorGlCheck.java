package games.pixscape.runtime.engine;

import games.pixscape.runtime.system.LightingGeometrySystem;
import games.pixscape.runtime.render.lighting.LightingFrame;
import games.pixscape.runtime.component.SurfaceLightingComponent;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.service.ShaderRegistry;
import games.pixscape.runtime.render.VfxAdmission;
import games.pixscape.runtime.component.LayerParallaxComponent;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.PixscapeApiImpl;
import games.pixscape.runtime.api.Quad;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.SpatialActorDef;
import games.pixscape.runtime.component.EntityIndexComponent;
import games.pixscape.runtime.component.LayerComponent;
import games.pixscape.runtime.component.spatial.SpatialBlocksComponent;
import games.pixscape.runtime.component.spatial.SpatialFootprintComponent;
import games.pixscape.runtime.component.spatial.SpatialRepresentationComponent;
import games.pixscape.runtime.component.TiledLayerComponent;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.SortKey64;
import games.pixscape.runtime.render.batch.TextureArrayMeshBatch;
import games.pixscape.runtime.spatial.SpatialBlockData;
import games.pixscape.runtime.spatial.SpatialRectangleTestData;
import games.pixscape.runtime.tiled.TiledLayerData;
import games.pixscape.runtime.tiled.TiledProjection;
import games.pixscape.runtime.tiled.profile.RuntimeTilesetProfile;

import static org.junit.Assert.*;

/** Runs in the drawing suite's GL context, with its generated atlas. */
final class SpatialActorGlCheck {
    private final PixscapeEngine engine = new PixscapeEngine();
    private RenderAPI render;
    private AssetRegionRef image;
    private FrameRenderQueue queue;
    private int layer;
    private int budget;
    private boolean mask;

    void verify() throws Exception {
        var root = DrawingFixture.create(2);
        try {
            var atlas = root.child(PixscapeEngine.RUNTIME_DIR_NAME).child("atlases/test.atlas");
            atlas.writeString(atlas.readString().replace("page2__a2\nbounds:0,0,128,128",
                    "page2__a2\nbounds:0,0,16,16"), false);
            engine.setPreRenderSystemCustomizer(builder -> builder.with(new com.artemis.BaseSystem() {
                @Override
                protected void processSystem() {
                    if (mask) {
                        engine.getLayerState().enabled[0] = false;
                    }
                    if (budget != -1) {
                        prefix();
                    }
                }
            }));
            budget = -1;
            engine.loadProject(root);
            engine.resize(128, 96);
            var profile = new RuntimeTilesetProfile();
            profile.tilesetId = 1;
            profile.tileWidth = profile.tileHeight = 16;
            profile.logicalPath = "wall";
            profile.tileAssetIds = new int[] {2};
            engine.getTilesetProfiles().add(profile);
            reset();
            lifetime();
            reset();
            visibility();
            reset();
            slots();
            reset();
            crossing();
            reset();
            batching();
            reset();
            admission();
            reset();
            wall(false);
            reset();
            wall(true);
            reset();
            hierarchy();
            reset();
            publication();
            for (int mode = 0; mode < 3; mode++) {
                lighting(mode);
            }
        } finally {
            engine.dispose();
            root.deleteDirectory();
        }
    }

    private void reset() {
        engine.loadScene("test");
        engine.setLightingEnabled(false);
        engine.getCamera().setToOrtho(false, 128, 96);
        render = engine.api().render();
        image = engine.api().assets().region(1);
        queue = engine.getFrameQueue();
        layer = ((PixscapeApiImpl) engine.api()).requireGameObjectSpawnLayer(0, false);
        assertThrows(IllegalArgumentException.class, () -> render.actor(def(), (s, b) -> {}));
        engine.getWorld().getMapper(LayerComponent.class).get(layer).spatialEnabled = true;
    }

    private static SpatialActorDef def() {
        return new SpatialActorDef().layer(0).footprint(1, 0, 0).representation(0, 0, 24, 24);
    }

    private void frame() {
        Gdx.gl.glClearColor(0, 0, 0, 1);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        engine.render();
    }

    private static int pixel(int x, int y) {
        Pixmap buffer = Pixmap.createFromFrameBuffer(x, y, 1, 1);
        try {
            return buffer.getPixel(0, 0);
        } finally {
            buffer.dispose();
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException missing) {
                // Inherited batch fields are private to the registration.
            }
        }
        throw new AssertionError(name);
    }

    private void closed(RenderAPI.Actor actor) throws Exception {
        actor.dispose();
        assertThrows(IllegalStateException.class, () -> actor.move(0, 0, 0));
        assertThrows(IllegalStateException.class, () -> actor.localToWorld(0, 0, new Vector2()));
        for (String name : new String[] {"data", "callback", "group", "scene"}) {
            assertNull(name, field(actor, name));
        }
    }

    private void lifetime() throws Exception {
        var list = (com.badlogic.gdx.utils.Array<?>) field(render, "registrations");
        RenderAPI.ActorProducer idle = (s, b) -> {};
        var shape = def();
        assertThrows(IllegalArgumentException.class, () -> render.actor(null, idle));
        assertThrows(IllegalArgumentException.class, () -> render.actor(shape, null));
        assertThrows(IllegalArgumentException.class, () -> render.actor(new SpatialActorDef()
                .footprint(1, 0, 0).representation(1, 1, 3, 3), idle));
        assertThrows(IllegalArgumentException.class, () -> render.actor(new SpatialActorDef()
                .layer(0).footprint(1, 0, 0), idle));
        assertThrows(IllegalArgumentException.class, () -> render.actor(new SpatialActorDef()
                .layer(0).representation(0, 0, 2, 2), idle));
        assertThrows(IllegalArgumentException.class, () -> render.actor(def().altitude(Float.MAX_VALUE)
                .representation(0, Float.MAX_VALUE / 2, 2, Float.MAX_VALUE / 3), idle));
        assertEquals(0, list.size);
        assertNull(field(render, "groups"));
        for (int i = 0; i < 128; i++) {
            render.actor(shape, idle).dispose();
        }
        assertEquals(0, list.size);
        StringBuilder calls = new StringBuilder();
        var hero = engine.api().sprites().spawn(1, 10, 10).entity();
        Disposable[] pending = new Disposable[3];
        Disposable world = render.world(0, b -> {
            calls.append('W');
            pending[0].dispose();
            pending[1].dispose();
        });
        Disposable before = render.beforeHud(b -> {
            calls.append('B');
            pending[2].dispose();
        });
        Disposable after = render.afterHud(b -> calls.append('H'));
        Disposable leaf = render.represent(hero, RenderAPI.Placement.AFTER, b -> calls.append('L'));
        var first = render.actor(shape, (s, b) -> {
            calls.append('A');
            assertThrows(IllegalStateException.class, () -> s.move(1, 1, 0));
            s.dispose();
            assertEquals(8, s.localToWorld(0, 0, new Vector2()).x, 0);
            b.draw(image, 1, 1, 2, 2);
            render.actor(shape, (a, batch) -> calls.append('N'));
        });
        first.move(8, 3, 0);
        for (int i = 0; i < 256; i++) {
            render.actor(shape, idle).dispose();
        }
        Object[] items = list.items;
        assertTrue(items.length <= 32);
        pending[0] = render.actor(shape, (s, b) -> fail());
        pending[1] = render.beforeHud(b -> fail());
        pending[2] = render.afterHud(b -> fail());
        Throwable[] errors = new Throwable[1];
        Thread other = new Thread(() -> {
            try {
                first.dispose();
            } catch (Throwable problem) {
                errors[0] = problem;
            }
        });
        other.start();
        other.join();
        assertTrue(errors[0] instanceof IllegalStateException);
        frame();
        assertEquals("WLABH", calls.toString());
        closed(first);
        world.dispose();
        before.dispose();
        after.dispose();
        leaf.dispose();
        frame();
        assertEquals("WLABHN", calls.toString());
        var old = render.actor(shape, idle);
        reset();
        closed(old);
    }

    private void visibility() {
        var shape = def();
        int[] calls = {0};
        var a = render.actor(shape, (s, b) -> {
            calls[0]++;
            b.draw(image, 500, 500, 2, 2);
            if (calls[0] == 1) {
                b.draw(image, 10, 10, 4, 4);
            }
        });
        a.move(400, 400, 0);
        mask = true;
        frame();
        assertEquals(0, calls[0]);
        mask = false;
        frame();
        assertEquals(1, queue.size);
        assertEquals(1, SortKey64.localRank(queue.sortKey[0]));
        a.move(10, 10, 0);
        frame();
        assertEquals(0, queue.size);
        assertEquals(0, engine.getDrawList().composition().size);
        a.dispose();
        for (BlendMode mode : BlendMode.values()) {
            var h = render.actor(shape, (s, b) -> {
                b.setBlendMode(mode);
                b.draw(image, 6, 6);
            });
            if (mode.passId() == BlendMode.PASS_ORDERED) {
                frame();
                assertEquals(1, queue.size);
            } else {
                assertThrows(IllegalArgumentException.class, this::frame);
            }
            h.dispose();
        }
    }

    private void footprint(int id) {
        var world = engine.getWorld();
        world.getMapper(SpatialFootprintComponent.class).create(id).radiusPx = 1;
        SpatialRectangleTestData.setImageZone(world.getMapper(SpatialRepresentationComponent.class).create(id),
                24, 32, 32, 12, 0);
    }

    private void slots() {
        var parallax = engine.getWorld().getMapper(LayerParallaxComponent.class).create(layer);
        parallax.factorX = .5f;
        parallax.factorY = 1;
        var nativeSprite = engine.api().sprites().spawn(1, 15, 30).scale(.25f);
        footprint(nativeSprite.entity().entityId());
        var shape = def();
        RenderAPI.ActorProducer paint = (s, b) -> b.draw(image, 16, 30, 8, 8);
        var actor = render.actor(shape, paint);
        shape.z(12).footprint(2, 0, 100);
        for (int y : new int[] {20, 40}) {
            actor.move(16, y, 0);
            frame();
            int index = y == 40 ? 0 : 1;
            assertEquals(2, queue.size);
            assertEquals(3, queue.sourceDomain[index]);
            assertEquals(1, queue.sourceDomain[1 - index]);
            assertEquals(queue.sourceSlot[0], queue.sourceSlot[1]);
            assertEquals(48, queue.drawX(index, 0), .001);
            assertEquals(47, queue.drawX(1 - index, 0), .001);
            assertEquals(0, SortKey64.unpackZOrdered(queue.sortKey[index]));
        }
        actor.dispose();
        var replacement = render.actor(shape, paint);
        replacement.move(16, 20, 0);
        frame();
        assertEquals(3, queue.sourceDomain[0]);
        assertEquals(12, SortKey64.unpackZOrdered(queue.sortKey[0]));
        replacement.dispose();
        frame();
        assertEquals(1, queue.size);
        assertEquals(1, queue.sourceDomain[0]);
    }

    private void crossing() {
        var hero = engine.api().sprites().spawn(1, 8, 30).scale(.25f);
        var peer = engine.api().sprites().spawn(1, 10, 32).scale(.25f);
        footprint(hero.entity().entityId());
        footprint(peer.entity().entityId());
        render.world(0, b -> b.draw(image, 2, 2, 1, 1));
        render.represent(peer.entity(), RenderAPI.Placement.AFTER, b -> b.draw(image, 3, 3, 1, 1));
        var shape = def();
        var dummy = render.actor(shape, (s, b) -> {});
        var page = engine.api().assets().region(2);
        RenderAPI.ActorProducer red = (s, b) -> {
            b.setColor(1, 0, 0, .5f);
            b.draw(image, 66, 22, 10, 10);
            b.draw(page, 82, 22, 3, 3);
        };
        var first = render.actor(shape, red);
        var second = render.actor(shape, (s, b) -> {
            b.setColor(0, 0, 1, .5f);
            b.draw(image, 66, 22, 10, 10);
            b.draw(image, 88, 22, 3, 3);
        });
        int step = 0;
        for (int y : new int[] {28, 36, 28, 32, 32, 32}) {
            if (step == 4) {
                dummy.dispose();
                for (int i = 0; i < 32; i++) {
                    render.actor(shape, (s, b) -> {}).dispose();
                }
            } else if (step == 5) {
                first.dispose();
                first = render.actor(shape, red);
            }
            first.move(12, y, 0);
            second.move(15, 64 - y, 0);
            frame();
            StringBuilder order = new StringBuilder();
            for (int i = 0; i < queue.size; i++) {
                if (queue.sourceDomain[i] == 3) {
                    if (queue.sourceSlot[i] != 0) {
                        order.append(queue.sourceSlot[i]);
                    }
                } else {
                    order.append(queue.sourceEntity[i] == peer.entity().entityId() ? 'P' : 'N');
                }
            }
            assertEquals(8, queue.size);
            assertEquals(y == 28 ? "45P1N23" : y == 36 ? "23P1N45" : "2345P1N", order.toString());
            int rgba = pixel(70, 25);
            assertEquals(y == 28 || step == 5, (rgba >>> 24) > (rgba >>> 8 & 255));
            var g = engine.getDrawList().composition();
            assertEquals(5, g.size);
            assertEquals(3, g.sourceDomain[0]);
            assertEquals(2, g.sourceIndex[0]);
            assertEquals(4, g.sourceIndex[1]);
            assertEquals(g.sortKey[0], g.sortKey[1]);
            assertTrue(g.sortKey[1] < g.sortKey[2]);
            step++;
        }
    }

    private void batching() throws Exception {
        var shape = def();
        var second = engine.api().assets().region(2);
        boolean[] rupture = {false};
        for (int i = 0; i < 200; i++) {
            float x = i % 20 * 6;
            float y = 85 - i * .35f;
            footprint(engine.api().sprites().spawn(1, x, y).scale(.02f).entity().entityId());
            render.actor(shape, (s, b) -> {
                if (rupture[0]) {
                    b.setBlendMode(BlendMode.PREMULT_ALPHA);
                }
                b.draw(second, x, y, 2, 2);
            }).move(x, y - .15f, 0);
        }
        var capacity = TextureArrayMeshBatch.class.getDeclaredField("maxQuads");
        capacity.setAccessible(true);
        var batch = engine.getMetricsBatch();
        int old = capacity.getInt(batch);
        try {
            for (int draws : new int[] {1, 4, 400}) {
                capacity.setInt(batch, draws == 1 ? old : 128);
                rupture[0] = draws == 400;
                frame();
                assertEquals(400, queue.size);
                for (int i = 0; i < 400; i++) {
                    assertEquals(i % 2 == 0 ? 1 : 3, queue.sourceDomain[i]);
                }
                assertEquals(draws, engine.getRenderStats().drawCalls);
            }
        } finally {
            capacity.setInt(batch, old);
        }
    }

    private void prefix() {
        int shader = ShaderRegistry.indexOf(engine.getDefaultShaderName());
        int handle = engine.getAtlasRuntimeService().resolveBinding(image.assetId(), engine.getCurrentSceneAtlasTag())
                .frameAt(image.frameIndex()).textureHandle();
        var v = engine.getVfxState();
        float[] p = new float[20];
        new Quad().reset().setBounds(5, 5, 4, 4).copyVertices(p, 0);
        long key = SortKey64.packLocalForBlend(shader, 1, handle, 0, 0, 0);
        for (int i = 0; i < 2; i++) {
            boolean particle = i == 1;
            if (particle && !v.admission.acceptParticle(handle, 0, shader, 5, 5, 5, 9, 9, 9, 9, 5)) {
                continue;
            }
            v.addParticleQuad(handle, shader, 1, 0, 0, 0, 0, key, 5, 5, 5, 9, 9, 9, 9, 5,
                    0, 0, 1, 1, p[2], (byte) 0, particle ? 67 : -1, p, null, -1, 1,
                    particle ? VfxAdmission.Priority.PARTICLE : VfxAdmission.Priority.EXPLICIT);
        }
    }

    private void admission() throws Exception {
        var target = engine.api().sprites().spawn(1, 20, 20).entity();
        render.world(0, b -> b.draw(image, 2, 2));
        render.represent(target, RenderAPI.Placement.AFTER, b -> b.draw(image, 3, 3));
        render.represent(target, RenderAPI.Placement.BEFORE, b -> {
            b.draw(image, 500, 2);
            b.draw(image, 4, 4);
        });
        render.actor(def(), (s, b) -> {
            b.draw(image, 5, 5);
            b.draw(image, 6, 6);
            b.draw(image, 7, 7);
        });
        var admission = engine.getVfxState().admission;
        var limit = admission.getClass().getDeclaredField("limit");
        limit.setAccessible(true);
        int old = limit.getInt(admission);
        try {
            for (int n : new int[] {50, 6, 4, 3, 0}) {
                budget = n;
                limit.setInt(admission, n);
                frame();
                var stats = engine.getRenderStats();
                assertEquals(9, stats.vfxProposed);
                assertEquals(1, stats.vfxRejectedCamera);
                int kept = Math.min(8, n);
                assertEquals(kept, stats.vfxAdmitted);
                assertEquals(8 - kept, stats.vfxOverflow);
                boolean[] seen = new boolean[kept];
                int anchor = -1;
                for (int i = 0; i < queue.size; i++) {
                    if (queue.sourceDomain[i] == 1) {
                        anchor = i;
                        continue;
                    }
                    int slot = queue.sourceSlot[i];
                    assertFalse(seen[slot]);
                    seen[slot] = true;
                    assertEquals(slot < 3 ? slot : slot + 1, SortKey64.localRank(queue.sortKey[i]));
                }
                assertTrue(anchor >= 0);
                assertEquals(kept + 1, queue.size);
                if (n >= 4) {
                    assertEquals(3, queue.sourceSlot[anchor - 1]);
                }
                if (n >= 5) {
                    assertEquals(4, queue.sourceSlot[anchor + 1]);
                }
                for (int i = 5; i < kept; i++) {
                    assertEquals(i, queue.sourceSlot[i - 5]);
                }
            }
        } finally {
            budget = -1;
            limit.setInt(admission, old);
        }
    }

    private void map(boolean angle) {
        engine.getCamera().position.set(174, 43, 0);
        engine.getCamera().update();
        var w = engine.getWorld();
        w.getMapper(LayerComponent.class).create(w.create()).layerIndex = 1;
        var map = new TiledLayerData(16, 16, 16, 16, 16, TiledProjection.ORTHO);
        map.spatialEnabled = true;
        int owner = w.create();
        w.getMapper(EntityIndexComponent.class).create(owner).layerIndex = 1;
        var tiled = w.getMapper(TiledLayerComponent.class).create(owner);
        tiled.spatialEnabled = true;
        tiled.data = map;
        tiled.atlasTag = "test";
        var blocks = w.getMapper(SpatialBlocksComponent.class).create(owner);
        for (int i = 0; i <= (angle ? 1 : 0); i++) {
            map.setTile(10 + i, 2 + i, 2);
            var block = new SpatialBlockData();
            block.id = block.structureId = 1 + i;
            block.x = 10 + i;
            block.y = 2;
            block.width = i == 0 ? 2 : .25f;
            block.depth = i == 0 ? .25f : 2;
            block.height = 16;
            block.beginAuthoredLinkedTileRefs();
            block.addLinkedTileRef(10 + i, 2 + i, 2);
            blocks.blocks.add(block);
        }
    }

    private static byte[] pixels() {
        Pixmap buffer = Pixmap.createFromFrameBuffer(0, 0, 128, 96);
        try {
            byte[] result = new byte[128 * 96 * 4];
            buffer.getPixels().get(result);
            return result;
        } finally {
            buffer.dispose();
        }
    }

    private void wall(boolean angle) {
        map(angle);
        var other = engine.api().assets().region(2);
        var sprite = engine.api().sprites().spawn(1, 168, 28).scale(.25f);
        int id = sprite.entity().entityId();
        footprint(id);
        var foot = engine.getWorld().getMapper(SpatialFootprintComponent.class).get(id);
        foot.localOffsetXPx = 3;
        foot.localOffsetYPx = -2;
        int[][] poses = {{168, 28}, {168, 40}, {168, 28}, {192, 34}};
        Vector2 pos = new Vector2();
        int[] mode = {0};
        RenderAPI.WorldProducer body = b -> {
            if (mode[0] != 1) {
                b.draw(mode[0] == 2 ? other : image, pos.x - 14, pos.y - 2, 34, 34);
            }
            b.setColor(Color.RED);
            b.draw(mode[0] == 2 ? image : other, pos.x - 2, pos.y + 4, 22, 22);
            b.setColor(Color.BLUE);
            b.draw(image, pos.x - 4, pos.y + 6, 32, 24);
        };
        var replace = render.represent(sprite.entity(), RenderAPI.Placement.REPLACE, body);
        byte[][] expected = new byte[poses.length][];
        for (int i = 0; i < poses.length; i++) {
            pos.set(poses[i][0], poses[i][1]);
            sprite.position(pos.x, pos.y);
            frame();
            expected[i] = pixels();
        }
        replace.dispose();
        sprite.remove();
        var actor = render.actor(def().footprint(1, 3, -2), (self, b) -> body.draw(b));
        for (int m = 0; m < 3; m++) {
            mode[0] = m;
            for (int i = 0; i < poses.length; i++) {
                pos.set(poses[i][0], poses[i][1]);
                actor.move(pos.x, pos.y, 0);
                frame();
                if (m == 0) {
                    assertArrayEquals(expected[i], pixels());
                }
                int start = i == 1 ? 0 : i == 3 ? (angle ? 1 : 0) : (angle ? 2 : 1);
                int members = m == 1 ? 2 : 3;
                assertEquals(members + (angle ? 2 : 1), queue.size);
                for (int k = 0; k < members; k++) {
                    assertEquals(3, queue.sourceDomain[start + k]);
                    assertEquals(k, queue.sourceSlot[start + k]);
                }
                if (angle && i == 3) {
                    assertEquals(59, queue.sourceSlot[0]);
                    assertEquals(42, queue.sourceSlot[queue.size - 1]);
                }
            }
        }
        actor.dispose();
        frame();
        assertEquals(angle ? 2 : 1, queue.size);
    }

    private void hierarchy() {
        var api = engine.api();
        var parent = api.sprites().spawn(1, 10, 10);
        var leaf = api.sprites().spawn(1, 10, 10);
        var sibling = api.sprites().spawn(1, 10, 10);
        var root = parent.entity();
        var a = leaf.entity();
        var b = sibling.entity();
        api.entities().ensureStableId(root.entityId());
        api.entities().ensureStableId(a.entityId());
        api.entities().ensureStableId(b.entityId());
        frame();
        api.gameObjects().reparent(a, root);
        api.gameObjects().reparent(b, root);
        render.represent(a, RenderAPI.Placement.AFTER, batch -> {
            batch.setColor(Color.RED);
            batch.draw(image, 20, 20, 16, 16);
        });
        frame();
        int[] reference = java.util.Arrays.copyOf(queue.sourceEntity, queue.size);
        int expected = pixel(25, 25);
        var actor = render.actor(def(), (s, batch) -> {
            batch.setColor(Color.BLUE);
            batch.draw(image, 20, 20, 16, 16);
        });
        frame();
        assertEquals(5, queue.size);
        assertEquals(3, queue.sourceDomain[0]);
        assertEquals(1, queue.sourceSlot[0]);
        for (int i = 0; i < reference.length; i++) {
            assertEquals(reference[i], queue.sourceEntity[i + 1]);
        }
        assertEquals(expected, pixel(25, 25));
        parent.position(400, 0);
        leaf.position(-380, 20);
        frame();
        assertEquals(3, queue.size);
        assertEquals(a.entityId(), queue.sourceEntity[1]);
        assertEquals(0, queue.sourceSlot[2]);
        actor.dispose();
        frame();
        assertEquals(2, queue.size);
        assertEquals(a.entityId(), queue.sourceEntity[0]);
    }
    private void publication() throws Exception {
        Quad quad = new Quad().setBounds(1, 2, 8, 8);
        float[] vertices = new float[20];
        Color tint = new Color(Color.GREEN);
        var rotated = engine.api().assets().region(501, 1);
        int[] calls = {0};
        var failure = new IllegalStateException("Recording interrupted");
        var actor = render.actor(def(), (s, b) -> {
            calls[0]++;
            quad.reset().setBounds(1, 2, 8, 8).setPackedColor(0, -0f).setPackedColor(1, 0f);
            quad.copyVertices(vertices, 0);
            b.drawQuads(image, vertices, 0, 20);
            java.util.Arrays.fill(vertices, 0);
            b.draw(image, quad);
            quad.setPosition(800, 900);
            b.setColor(tint.set(Color.GREEN));
            tint.set(Color.RED);
            b.draw(image, 20, 20, 4, 4);
            b.draw(rotated, 50, 50, 6, 6);
            if (calls[0] == 2) {
                s.dispose();
                throw failure;
            }
        });
        frame();
        assertEquals(1, calls[0]);
        assertEquals(4, queue.size);
        assertEquals(0x00fe00, pixel(21, 21) >>> 8);
        float u = queue.drawU(3, 0);
        assertNotEquals(queue.drawU(3, 1), u, 0);
        assertSame(failure, assertThrows(IllegalStateException.class, this::frame));
        assertNull(engine.getDynamicEntityRenderState().drawings);
        assertNull(field(render, "groups"));
        assertEquals(0, engine.getVfxState().activeCount);
        closed(actor);
        for (int i = 0; i < 2; i++) {
            assertEquals(4, queue.size);
            assertEquals(1, queue.drawX(0, 0), 0);
            assertEquals(1, queue.drawX(1, 0), 0);
            assertEquals(Integer.MIN_VALUE, Float.floatToRawIntBits(queue.drawColor(0, 0)));
            assertEquals(0, Float.floatToRawIntBits(queue.drawColor(0, 1)));
            assertEquals(u, queue.drawU(3, 0), 0);
        }
        var atlas = engine.getAtlasRuntimeService();
        String tag = engine.getCurrentSceneAtlasTag();
        atlas.loadBorrowed(tag, atlas.getAtlas(tag));
        var fresh = engine.api().assets().region(1);
        assertFalse(image.isCurrent());
        render.actor(def(), (s, b) -> {
            assertThrows(IllegalArgumentException.class, () -> b.draw(image, 10, 10));
            b.draw(fresh, 42, 3);
        });
        frame();
        assertEquals(1, queue.size);
        assertEquals(42, queue.drawX(0, 0), 0);
    }

    private void lighting(int mode) throws Exception {
        var root = DrawingFixture.create(2, true);
        PixscapeEngine lit = new PixscapeEngine();
        RenderAPI.Actor retained;
        try {
            lit.setForwardLighting(mode == 1);
            lit.loadProject(root);
            lit.resize(128, 96);
            lit.loadScene("test");
            lit.setLightingEnabled(mode != 0);
            lit.getCamera().setToOrtho(false, 128, 96);
            var api = lit.api();
            int id = ((PixscapeApiImpl) api).requireGameObjectSpawnLayer(0, false);
            var w = lit.getWorld();
            w.getMapper(LayerComponent.class).get(id).spatialEnabled = true;
            var target = api.sprites().spawn(1, 10, 10).entity();
            w.getMapper(SurfaceLightingComponent.class).create(target.entityId()).shadowCaster = true;
            api.sprites().spawn(1, 75, 15).scale(.3f);
            var info = (LightingFrame) field(w.getSystem(LightingGeometrySystem.class), "frame");
            var page = api.assets().region(1);
            int[] calls = {0};
            var q = lit.getFrameQueue();
            lit.update(0);
            lit.render();
            if (mode != 0) {
                assertEquals(1, info.casters.size);
                assertEquals(mode == 1, lit.isForwardLighting());
            }
            retained = api.render().actor(def(), (s, batch) -> {
                calls[0]++;
                batch.setIgnoreAmbientLighting(true);
                batch.draw(page, new Quad().setBounds(34, 24, 10, 10)
                        .setVerticalGradient(Color.RED, Color.BLUE));
            });
            for (int n = 1; n <= 2; n++) {
                Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
                lit.render();
                assertEquals(n, calls[0]);
                int i = 0;
                while (i < q.size && q.sourceDomain[i] != 3) {
                    i++;
                }
                assertTrue(i < q.size && q.ignoreAmbientLighting[i]);
                assertNotEquals(q.drawColor(i, 0), q.drawColor(i, 1), 0);
                if (mode != 0) {
                    assertEquals(1, info.casters.size);
                    assertTrue(lit.getRenderStats().shadowDraws > 0);
                }
                assertEquals(mode == 2, lit.getRenderStats().receiverDraws > 0);
            }
        } finally {
            lit.dispose();
            root.deleteDirectory();
        }
        closed(retained);
    }
}
