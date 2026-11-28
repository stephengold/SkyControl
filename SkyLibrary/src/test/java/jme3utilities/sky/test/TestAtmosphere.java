/*
 Copyright (c) 2026 andreas

 Redistribution and use in source and binary forms, with or without
 modification, are permitted provided that the following conditions are met:
 * Redistributions of source code must retain the above copyright
 notice, this list of conditions and the following disclaimer.
 * Redistributions in binary form must reproduce the above copyright
 notice, this list of conditions and the following disclaimer in the
 documentation and/or other materials provided with the distribution.
 * Neither the name of the copyright holder nor the names of its contributors
 may be used to endorse or promote products derived from this software without
 specific prior written permission.

 THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
 FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
 CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
 OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
 OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3utilities.sky.test;

import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import jme3utilities.sky.Atmosphere;
import org.junit.Assert;
import org.junit.Test;

/**
 * Test the Atmosphere class.
 */
public class TestAtmosphere {
    // *************************************************************************
    // new methods exposed

    /**
     * Test the transmittance of the atmosphere at various solar altitudes.
     */
    @Test
    public void testTransmittance() {
        // Sun at the zenith: slightly warm white.
        ColorRGBA zenith = Atmosphere.transmittance(1f, 0f, null);
        Assert.assertEquals(0.942f, zenith.r, 0.005f);
        Assert.assertEquals(0.869f, zenith.g, 0.005f);
        Assert.assertEquals(0.763f, zenith.b, 0.005f);
        Assert.assertEquals(1f, zenith.a, 0f);

        // Sun on the horizon: dim and red.
        ColorRGBA horizon = Atmosphere.transmittance(0f, 0f, null);
        Assert.assertTrue(horizon.r > 0f);
        Assert.assertTrue(horizon.r < 0.3f);
        Assert.assertTrue(horizon.r > 5f * horizon.g);
        Assert.assertTrue(horizon.g > horizon.b);

        // Sun below the horizon: no direct light.
        ColorRGBA below = Atmosphere.transmittance(-0.1f, 0f, null);
        Assert.assertEquals(0f, below.r, 0f);
        Assert.assertEquals(0f, below.g, 0f);
        Assert.assertEquals(0f, below.b, 0f);

        // Elevated observer sees a slightly depressed sun.
        ColorRGBA mountain = Atmosphere.transmittance(-0.01f, 5f, null);
        Assert.assertTrue(mountain.r > 0f);

        // Transmittance increases monotonically with altitude.
        float previous = 0f;
        for (int i = 0; i <= 20; ++i) {
            float sine = i / 20f;
            ColorRGBA t = Atmosphere.transmittance(sine, 0f, null);
            Assert.assertTrue(t.g >= previous);
            previous = t.g;
        }
    }

    /**
     * Test the transmittance along horizontal paths near the ground.
     */
    @Test
    public void testSegment() {
        Vector3f view = direction(0f, 90f);

        // No distance, no effect.
        ColorRGBA t0 = Atmosphere.segmentTransmittance(view, 0f, 0f, null);
        Assert.assertEquals(1f, t0.r, 1e-6f);
        Assert.assertEquals(1f, t0.b, 1e-6f);

        // At 20 km, blue light is lost most.
        ColorRGBA t20 = Atmosphere.segmentTransmittance(view, 20f, 0f, null);
        Assert.assertTrue(t20.b > 0f);
        Assert.assertTrue(t20.b < t20.g);
        Assert.assertTrue(t20.g < t20.r);
        Assert.assertTrue(t20.r < 1f);
        Assert.assertEquals(1f, t20.a, 0f);

        // Farther is hazier, and thinner air is clearer.
        ColorRGBA t60 = Atmosphere.segmentTransmittance(view, 60f, 0f, null);
        Assert.assertTrue(t60.b < t20.b);
        ColorRGBA high = Atmosphere.segmentTransmittance(view, 20f, 3f, null);
        Assert.assertTrue(high.b > t20.b);

        // A path to the top of the atmosphere matches transmittance().
        float toTop = 1132.3f; // horizontal distance from the ground (km)
        ColorRGBA all = Atmosphere.segmentTransmittance(view, toTop, 0f, null);
        ColorRGBA ref = Atmosphere.transmittance(0f, 0f, null);
        Assert.assertEquals(ref.r, all.r, 0.02f);
    }

    /**
     * Test the effects of multiple scattering in twilight.
     */
    @Test
    public void testTwilight() {
        final float exposure = 2f;
        Vector3f sun = direction(-2f, 0f);

        // Light scattered more than once still reaches the anti-solar sky.
        Vector3f away = direction(3f, 180f);
        ColorRGBA dusk = Atmosphere.skyColor(away, sun, 0f, exposure, null);
        Assert.assertTrue(dusk.b > 0.1f);
        Assert.assertTrue(dusk.r > 0.1f);

        // The sky toward the set sun is still brighter and warmer.
        Vector3f toward = direction(3f, 0f);
        ColorRGBA glow = Atmosphere.skyColor(toward, sun, 0f, exposure, null);
        Assert.assertTrue(glow.r > dusk.r);
        Assert.assertTrue(glow.r > glow.b);

        // It fades as the sun sinks.
        sun = direction(-6f, 0f);
        ColorRGBA later = Atmosphere.skyColor(away, sun, 0f, exposure, null);
        Assert.assertTrue(later.b < dusk.b);
    }

    /**
     * Test the sky colors at various solar altitudes.
     */
    @Test
    public void testSkyColor() {
        final float exposure = 2f;
        Vector3f zenith = new Vector3f(0f, 1f, 0f);
        final Vector3f horizonEast = direction(2f, 0f);
        Vector3f horizonWest = direction(2f, 180f);

        // Midday: a blue zenith and a paler horizon.
        Vector3f sun = direction(45f, 0f);
        ColorRGBA day = Atmosphere.skyColor(zenith, sun, 0f, exposure, null);
        Assert.assertTrue(day.b > day.g);
        Assert.assertTrue(day.g > day.r);
        ColorRGBA hazy
                = Atmosphere.skyColor(horizonWest, sun, 0f, exposure, null);
        Assert.assertTrue(hazy.r > day.r);
        Assert.assertTrue(hazy.b - hazy.r < day.b - day.r);

        // Sunset: the horizon toward the sun is orange.
        sun = direction(0f, 0f);
        ColorRGBA glow
                = Atmosphere.skyColor(horizonEast, sun, 0f, exposure, null);
        Assert.assertTrue(glow.r > glow.g);
        Assert.assertTrue(glow.g > glow.b);
        ColorRGBA opposite
                = Atmosphere.skyColor(horizonWest, sun, 0f, exposure, null);
        Assert.assertTrue(glow.r > opposite.r);

        // Deep night: black.
        sun = direction(-30f, 0f);
        ColorRGBA night = Atmosphere.skyColor(zenith, sun, 0f, exposure, null);
        Assert.assertEquals(0f, night.r, 1e-3f);
        Assert.assertEquals(0f, night.g, 1e-3f);
        Assert.assertEquals(0f, night.b, 1e-3f);

        // Exposure brightens the sky.
        sun = direction(45f, 0f);
        ColorRGBA bright
                = Atmosphere.skyColor(zenith, sun, 0f, 2f * exposure, null);
        Assert.assertTrue(bright.b > day.b);

        // The horizon color lies between the darkest and brightest samples.
        sun = direction(0f, 0f);
        ColorRGBA average = Atmosphere.horizonColor(sun, 0f, exposure, null);
        Assert.assertTrue(average.r < glow.r);
        Assert.assertTrue(average.r > opposite.r);
        Assert.assertEquals(1f, average.a, 0f);
    }
    // *************************************************************************
    // private methods

    /**
     * Generate a unit vector with the specified elevation and azimuth.
     *
     * @param elevationDegrees the angle above the horizon (in degrees)
     * @param azimuthDegrees the angle from +X toward +Z (in degrees)
     * @return a new unit vector
     */
    private static Vector3f direction(
            float elevationDegrees, float azimuthDegrees) {
        float elevation = elevationDegrees * FastMath.DEG_TO_RAD;
        float azimuth = azimuthDegrees * FastMath.DEG_TO_RAD;
        float cos = FastMath.cos(elevation);
        Vector3f result = new Vector3f(cos * FastMath.cos(azimuth),
                FastMath.sin(elevation), cos * FastMath.sin(azimuth));

        return result;
    }

    /**
     * Test that sky colors are available while, and after, the lookup tables
     * are computed on a background thread.
     */
    @Test
    public void testPrecompute() {
        Atmosphere.precompute();
        Atmosphere.precompute(); // a second invocation should have no effect

        Vector3f up = new Vector3f(0f, 1f, 0f);
        Vector3f sun = new Vector3f(0f, 0.8f, 0.6f);
        float exposure = 2f;
        ColorRGBA zenith = Atmosphere.skyColor(up, sun, 0f, exposure, null);
        Assert.assertTrue(zenith.b > zenith.r);
        Assert.assertTrue(zenith.b > 0f && zenith.b <= 1f);
        Assert.assertTrue(Atmosphere.isPrecomputed());
    }
}
