package games.pixscape.runtime.render.lighting;

import org.junit.Assert;
import org.junit.Test;

public class CasterIndexTest {
    @Test
    public void candidatesBelongToOneQueryEvenWhenTheResultWasEmpty() {
        LightingFrame frame = new LightingFrame();
        LightingFrame.Light left = new LightingFrame.Light(), right = new LightingFrame.Light();
        left.radius = right.radius = 5;
        right.x = 100;
        LightingFrame.Caster a = new LightingFrame.Caster(), b = new LightingFrame.Caster();
        b.minX = b.maxX = 100;
        frame.casters.add(a);
        frame.casters.add(b);
        CasterIndex index = frame.casterIndex;
        index.rebuild(frame, 0);
        index.query(frame, left, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
        index.query(frame, right, 0, 0);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());
        b.minX = b.maxX = 20;
        index.query(frame, right, 0, 0);
        Assert.assertEquals(0, index.candidates.size);
        right.x = 20;
        index.query(frame, right, 0, 0);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());
    }

    @Test
    public void emptyGridStillQueriesMovingCastersAcrossRebuilds() {
        LightingFrame frame = new LightingFrame();
        LightingFrame.Light light = new LightingFrame.Light();
        light.radius = 300;
        LightingFrame.Caster moving = new LightingFrame.Caster();
        frame.casters.add(moving);
        CasterIndex index = frame.casterIndex;
        index.rebuild(frame, 0);
        index.query(frame, light, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
        moving.minX = moving.maxX = 400;
        index.query(frame, light, 0, 0);
        Assert.assertEquals(0, index.candidates.size);

        LightingFrame.Caster large = new LightingFrame.Caster();
        large.minX = large.minY = -100000;
        large.maxX = large.maxY = 100000;
        LightingFrame.Caster small = new LightingFrame.Caster();
        small.minX = -200;
        small.maxX = 200;
        frame.casters.clear();
        frame.casters.add(small);
        frame.casters.add(large);
        frame.casters.add(moving);
        index.rebuild(frame, 2);
        index.query(frame, light, 100, 2);
        Assert.assertArrayEquals(new int[]{0, 1, 2}, index.candidates.toArray());
        light.x = 1000;
        index.query(frame, light, 0, 2);
        Assert.assertArrayEquals(new int[]{1}, index.candidates.toArray());

        frame.casters.clear();
        frame.casters.add(moving);
        index.rebuild(frame, 0);
        index.query(frame, light, 0, 0);
        Assert.assertEquals(0, index.candidates.size);
        moving.minX = moving.maxX = light.x;
        index.query(frame, light, 0, 0);
        Assert.assertArrayEquals(new int[]{0}, index.candidates.toArray());
    }
}
