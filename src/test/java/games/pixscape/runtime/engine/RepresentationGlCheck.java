package games.pixscape.runtime.engine;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.utils.Disposable;
import games.pixscape.runtime.api.AssetRegionRef;
import games.pixscape.runtime.api.EntityRef;
import games.pixscape.runtime.api.RenderAPI;
import games.pixscape.runtime.api.SpriteRef;
import games.pixscape.runtime.api.WorldBatch;
import games.pixscape.runtime.render.BlendMode;
import games.pixscape.runtime.render.FrameRenderQueue;
import games.pixscape.runtime.render.SortKey64;
import org.junit.Assert;

import static games.pixscape.runtime.api.RenderAPI.Placement.*;

/** Runs in DrawingGlCheck's real GL context. No test-only rendering implementation. */
final class RepresentationGlCheck {
    private final PixscapeEngine engine = new PixscapeEngine();
    private RenderAPI render;
    private AssetRegionRef image;
    private SpriteRef sprite;
    private EntityRef target;
    private FrameRenderQueue queue;
    private int calls;

    void verify() throws Exception {
        FileHandle root = DrawingFixture.create(2);
        try {
            engine.loadProject(root);
            engine.resize(128, 96);
            engine.loadScene("test");
            engine.setLightingEnabled(false);
            engine.getCamera().setToOrtho(false, 128, 96);
            render = engine.api().render();
            image = engine.api().assets().region(1);
            sprite = engine.api().sprites().spawn(1, 10, 10);
            target = sprite.entity();
            queue = engine.getFrameQueue();
            engine.update(0);
            order();
            visibility();
            lifetime();
            budget();
            recycling();
            Assert.assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            engine.dispose();
            // The following tests share this JVM but create a new GL context.
            games.pixscape.runtime.render.InternalTextures.dispose();
            games.pixscape.runtime.service.TextureRegistry.clear();
            root.deleteDirectory();
        }
    }

    private void order() {
        AssetRegionRef other = engine.api().assets().region(2);
        Disposable after = render.represent(target, AFTER, b -> b.draw(other, 14, 14));
        Disposable before = render.represent(target, BEFORE, b -> b.draw(other, 11, 11));
        Disposable last = render.represent(target, AFTER, b -> {
            b.setColor(Color.BLUE);
            b.draw(image, 15, 15);
        });
        Disposable second = render.represent(target, BEFORE, b -> b.draw(image, 12, 12));
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
        engine.render();
        Assert.assertEquals(1, engine.getDrawList().composition().size);
        Assert.assertEquals(5, queue.size);
        Assert.assertEquals(1, engine.getRenderStats().drawCalls);
        Assert.assertEquals(target.entityId(), queue.sourceEntity[2]);
        int[] slots = {0, 1, -1, 2, 3};
        for (int i = 0; i < slots.length; i++) {
            Assert.assertEquals(i == 2 ? 1 : 3, queue.sourceDomain[i]);
            if (i != 2) {
                Assert.assertEquals(slots[i], queue.sourceSlot[i]);
            }
        }
        Pixmap pixel = Pixmap.createFromFrameBuffer(30, 30, 1, 1);
        try {
            Assert.assertTrue((pixel.getPixel(0, 0) >>> 8 & 255) > 245);
        } finally {
            pixel.dispose();
        }
        Disposable middle = render.represent(target, REPLACE, b -> b.draw(image, 13, 13));
        Assert.assertThrows(IllegalStateException.class, () -> render.represent(target, REPLACE, b -> {}));
        engine.render();
        Assert.assertEquals(5, queue.size);
        for (int i = 0; i < 5; i++) {
            Assert.assertEquals(3, queue.sourceDomain[i]);
            Assert.assertEquals(i, queue.sourceSlot[i]);
        }
        middle.dispose();
        before.dispose();
        second.dispose();
        after.dispose();
        last.dispose();
    }

    private void visibility() {
        sprite.position(400, 0);
        Disposable edge = render.represent(target, AFTER, b -> {
            calls++;
            b.draw(image, -15, 30, 16, 16);
        });
        engine.render();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(3, queue.sourceDomain[0]);
        sprite.sprite().setVisible(false);
        engine.render();
        Assert.assertEquals(0, queue.size);
        Assert.assertEquals(1, calls);
        sprite.sprite().setVisible(true);
        engine.render();
        Assert.assertEquals(2, calls);
        edge.dispose();
        sprite.position(10, 10);
        Disposable hidden = render.represent(target, AFTER, b -> b.draw(image, 400, 0));
        engine.render();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1, queue.sourceDomain[0]);
        Disposable replacement = render.represent(target, REPLACE, b -> b.draw(image, 500, 0));
        engine.render();
        Assert.assertEquals(0, queue.size);
        hidden.dispose();
        replacement.dispose();
    }


    private void lifetime() {
        Disposable[] hooks = new Disposable[3];
        hooks[0] = render.represent(target, REPLACE, b -> Assert.fail());
        hooks[1] = render.represent(target, BEFORE, b -> {
            hooks[0].dispose();
            hooks[1].dispose();
            hooks[2] = render.represent(target, REPLACE, ignored -> hooks[2].dispose());
        });
        engine.render();
        Assert.assertEquals(1, queue.size);
        engine.render();
        Assert.assertEquals(0, queue.size);
        engine.render();
        Assert.assertEquals(1, queue.size);
        WorldBatch[] borrowed = new WorldBatch[1];
        Disposable bad = render.represent(target, REPLACE, b -> {
            borrowed[0] = b;
            b.draw(image, 0, 0);
            b.draw(image, 1, 1);
            b.setBlendMode(BlendMode.ADDITIVE);
            b.draw(image, 2, 2);
        });
        Assert.assertThrows(IllegalArgumentException.class, engine::render);
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(target.entityId(), queue.sourceEntity[0]);
        Assert.assertNull(engine.getDynamicEntityRenderState().drawings);
        Assert.assertThrows(IllegalStateException.class, () -> borrowed[0].draw(image, 0, 0));
        bad.dispose();
        bad.dispose();
        engine.render();
        Assert.assertEquals(1, queue.size);
    }

    private void budget() throws Exception {
        Object admission = engine.getVfxState().admission;
        java.lang.reflect.Field limit = admission.getClass().getDeclaredField("limit");
        limit.setAccessible(true);
        int original = limit.getInt(admission);
        limit.setInt(admission, 1);
        Disposable after = render.represent(target, AFTER, b -> b.draw(image, 4, 4));
        Disposable middle = render.represent(target, REPLACE, b -> b.draw(image, 3, 3));
        Disposable before = render.represent(target, BEFORE, b -> {
            b.draw(image, 400, 0);
            b.draw(image, 2, 2);
        });
        engine.render();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(3, queue.sourceDomain[0]);
        Assert.assertEquals(1, SortKey64.rankOfLocal(queue.sortKey[0]));
        Assert.assertEquals(4, engine.getRenderStats().vfxProposed);
        Assert.assertEquals(2, engine.getRenderStats().vfxOverflow);
        Assert.assertEquals(1, engine.getRenderStats().vfxRejectedCamera);
        limit.setInt(admission, original);
        before.dispose();
        middle.dispose();
        after.dispose();
    }

    private void recycling() {
        Disposable stale = render.represent(target, REPLACE, b -> Assert.fail());
        sprite.remove();
        // Flush deletion without dispatching a drawing frame. Retire the new binding first.
        engine.getWorld().process();
        EntityRef next = engine.api().sprites().spawn(1, 10, 10).entity();
        Assert.assertEquals(target.entityId(), next.entityId());
        Assert.assertFalse(target.exists());
        Assert.assertThrows(IllegalArgumentException.class, () -> render.represent(target, AFTER, b -> {}));
        render.represent(next, REPLACE, b -> {}).dispose();
        engine.render();
        stale.dispose();
        Assert.assertEquals(1, queue.size);
        Assert.assertEquals(1, queue.sourceDomain[0]);
        Assert.assertEquals(next.entityId(), queue.sourceEntity[0]);
    }
}
