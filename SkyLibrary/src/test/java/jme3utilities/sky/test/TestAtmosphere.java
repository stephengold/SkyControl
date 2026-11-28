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
}
