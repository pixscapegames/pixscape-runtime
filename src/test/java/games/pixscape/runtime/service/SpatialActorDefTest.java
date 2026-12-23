package games.pixscape.runtime.service;

import com.badlogic.gdx.math.Vector2;
import games.pixscape.runtime.api.SpatialActorDef;
import games.pixscape.runtime.render.BlendMode;
import org.junit.Test;

import static org.junit.Assert.*;

public class SpatialActorDefTest {
    private static final float EPS = .0001f;

    private SpatialActorDef shape() {
        return new SpatialActorDef().layer(0).footprint(1, 3, -2).representation(0, 0, 24, 24);
    }

    @Test
    public void settersValidateBeforeMutation() {
        SpatialActorDef d = new SpatialActorDef();
        assertEquals(-1, d.layer());
        assertEquals(0, d.z());
        assertEquals(0, d.altitude(), 0);
        assertSame(d, d.layer(511).z(-32768).footprint(2, 1, 4).altitude(-2).representation(-8, -9, 8, 9));
        assertThrows(IllegalArgumentException.class, () -> d.layer(512));
        assertThrows(IllegalArgumentException.class, () -> d.layer(-1));
        assertThrows(IllegalArgumentException.class, () -> d.z(32768));
        assertThrows(IllegalArgumentException.class, () -> d.z(-32769));
        assertThrows(IllegalArgumentException.class, () -> d.footprint(0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> d.footprint(2, 0, Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> d.altitude(Float.NEGATIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> d.representation(1, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> d.representation(Float.MAX_VALUE, 0, 1, 1));
        assertEquals(511, d.layer());
        assertEquals(-32768, d.z());
        assertEquals(-2, d.altitude(), 0);
        assertEquals(2, d.radius(), 0);
        assertEquals(-8, d.left(), 0);
        assertEquals(32767, d.z(32767).z());
    }

    @Test
    public void absolutePoseUsesAllCornersAndKeepsLastValidValues() {
        SpatialActorDef def = shape();
        ActorData a = new ActorData(def, 1);
        def.footprint(2, 0, 1).representation(7, 8, 1, 2).layer(511);
        assertEquals(0, a.layer());
        assertEquals(3, a.footX(), EPS);
        a.move(168, 28, 0);
        bounds(a, 171, 26, 168, 192, 28, 52);
        a.move(168, 28, (float) Math.PI / 2);
        bounds(a, 170, 31, 144, 168, 28, 52);
        assertThrows(IllegalArgumentException.class, () -> a.move(Float.MAX_VALUE, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> a.move(0, 1, Float.NaN));
        bounds(a, 170, 31, 144, 168, 28, 52);
        Vector2 p = new Vector2();
        assertSame(p, a.transform(3, -2, p));
        assertEquals(170, p.x, EPS);
        assertEquals(31, p.y, EPS);
        a.move(168, 28, (float) Math.PI / 6);
        float c = (float) Math.sqrt(3) / 2;
        bounds(a, 169 + 3 * c, 29.5f - 2 * c, 156, 168 + 24 * c, 28, 40 + 24 * c);
        assertThrows(IllegalArgumentException.class, () -> a.transform(Float.MAX_VALUE, Float.MAX_VALUE, p));
        assertThrows(IllegalArgumentException.class, () -> a.transform(Float.NaN, 0, p));
        assertThrows(IllegalArgumentException.class, () -> a.transform(1, 2, null));
        assertEquals(170, p.x, EPS);
        assertEquals(31, p.y, EPS);
    }

    @Test
    public void blendFamiliesAgreeWithComposition() {
        for (BlendMode mode : BlendMode.values()) {
            boolean ordered = mode == BlendMode.ALPHA || mode == BlendMode.PREMULT_ALPHA
                    || mode == BlendMode.MULTIPLY_ALPHA;
            assertEquals(mode.name(), ordered, mode.passId() == BlendMode.PASS_ORDERED);
        }
    }

    private void bounds(ActorData a, float x, float y, float l, float r, float b, float t) {
        assertEquals(x, a.footX(), EPS);
        assertEquals(y, a.footY(), EPS);
        assertEquals(l, a.minX(), EPS);
        assertEquals(r, a.maxX(), EPS);
        assertEquals(b, a.minY(), EPS);
        assertEquals(t, a.maxY(), EPS);
    }
}
