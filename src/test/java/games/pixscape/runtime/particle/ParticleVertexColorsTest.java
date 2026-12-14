package games.pixscape.runtime.particle;

import com.badlogic.gdx.graphics.Color;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ParticleVertexColorsTest {
    @Test
    public void geometryKeepsColorsUntilExplicitUniformAssignment() {
        ParticleQuad quad = new ParticleQuad() {};
        quad.setColor(Color.WHITE);
        float[] v = quad.getVertices();
        v[7] = Color.GREEN.toFloatBits();
        v[12] = Color.BLUE.toFloatBits();
        v[17] = Color.RED.toFloatBits();
        quad.setRotation(23f);
        quad.setScale(2f);
        quad.getVertices();
        assertEquals(Color.GREEN.toFloatBits(), v[7], 0);
        assertEquals(Color.BLUE.toFloatBits(), v[12], 0);
        assertEquals(Color.RED.toFloatBits(), v[17], 0);
        quad.setAlpha(.51f);
        for (int i = 2; i < 20; i += 5) {
            assertEquals(quad.getColor().toFloatBits(), v[i], 0);
        }
    }
}
