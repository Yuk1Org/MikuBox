package com.miku.ray.particlesdrawable.engine;

import static org.junit.Assert.assertTrue;

import com.miku.ray.particlesdrawable.model.Scene;
import com.mikubox.mihomo.TestAngApplication;
import java.util.Random;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = TestAngApplication.class)
public class ParticleGeneratorSeedTest {
    @Test
    public void narrowRadiusAndDegenerateOffscreenAngleBoundsProduceFiniteValues() {
        ParticleGenerator generator = new ParticleGenerator(new Random(0));
        Scene scene = new Scene();
        scene.setDensity(10);
        scene.setWidth(360);
        scene.setHeight(36);
        scene.setLineLength(20f);
        scene.setParticleRadiusRange(2.7527502f, 2.7554998f);

        for (int i = 0; i < 100; i++) {
            generator.applyFreshParticleOnScreen(scene, 0);
            assertTrue(Float.isFinite(scene.getParticleX(0)));
            assertTrue(Float.isFinite(scene.getParticleY(0)));
            assertTrue(Float.isFinite(scene.getRadiuses().get(0)));
        }
        for (int i = 0; i < 500; i++) {
            generator.applyFreshParticleOffScreen(scene, 0);
            assertTrue(Float.isFinite(scene.getParticleX(0)));
            assertTrue(Float.isFinite(scene.getParticleY(0)));
            assertTrue(Float.isFinite(scene.getRadiuses().get(0)));
        }
    }
}
