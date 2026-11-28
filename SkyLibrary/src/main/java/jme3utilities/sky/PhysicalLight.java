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
package jme3utilities.sky;

import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import jme3utilities.math.MyMath;

/**
 * Color utilities for SkyControl's physical lighting.
 */
final class PhysicalLight {
    // *************************************************************************
    // constants

    /**
     * weight of the horizon sky color in the cloud color
     */
    final private static float cloudsSkyWeight = 0.5f;
    /**
     * weight of the direct sunlight in the cloud color
     */
    final private static float cloudsSunWeight = 0.7f;
    // *************************************************************************
    // constructors

    /**
     * A private constructor to inhibit instantiation of this class.
     */
    private PhysicalLight() {
    }
    // *************************************************************************
    // new methods exposed

    /**
     * Attenuate light from a celestial object by the atmosphere.
     *
     * @param color the light's color above the atmosphere (not null,
     * unaffected)
     * @param sineAltitude the sine of the object's altitude angle (&ge;-1,
     * &le;1)
     * @param observerAltitude the observer's height above sea level (in km)
     * @return a new color with alpha=1
     */
    static ColorRGBA attenuate(
            ColorRGBA color, float sineAltitude, float observerAltitude) {
        ColorRGBA result = Atmosphere.transmittance(
                sineAltitude, observerAltitude, null);
        result.r *= color.r;
        result.g *= color.g;
        result.b *= color.b;

        return result;
    }

    /**
     * Sum the RGB components of the specified color.
     *
     * @param color the color to measure (not null, unaffected)
     * @return the sum
     */
    static float brightness(ColorRGBA color) {
        float result = color.r + color.g + color.b;
        return result;
    }

    /**
     * Determine the base color for clouds, which are lit both by the sky and
     * by direct sunlight. Unlike the classic clouds color, this varies
     * continuously at sunrise and sunset.
     *
     * @param skyColor the color of the sky near the horizon (not null,
     * unaffected)
     * @param sunlight the direct sunlight after the atmosphere (not null,
     * unaffected)
     * @return a new color with alpha=1
     */
    static ColorRGBA cloudsBase(ColorRGBA skyColor, ColorRGBA sunlight) {
        float r = cloudsSkyWeight * skyColor.r + cloudsSunWeight * sunlight.r;
        float g = cloudsSkyWeight * skyColor.g + cloudsSunWeight * sunlight.g;
        float b = cloudsSkyWeight * skyColor.b + cloudsSunWeight * sunlight.b;
        ColorRGBA result = new ColorRGBA(FastMath.saturate(r),
                FastMath.saturate(g), FastMath.saturate(b), Constants.alphaMax);

        return result;
    }

    /**
     * Compute the component-wise maximum of 2 colors.
     *
     * @param color1 the first color (not null, unaffected)
     * @param color2 the 2nd color (not null, unaffected)
     * @return a new color with alpha=1
     */
    static ColorRGBA max(ColorRGBA color1, ColorRGBA color2) {
        ColorRGBA result = new ColorRGBA(Math.max(color1.r, color2.r),
                Math.max(color1.g, color2.g), Math.max(color1.b, color2.b),
                Constants.alphaMax);
        return result;
    }

    /**
     * Scale the specified color so that its brightest RGB component is 1.
     *
     * @param color the input color (not null, unaffected)
     * @return a new color with alpha=1 (pure red if the input is black)
     */
    static ColorRGBA normalizeBrightest(ColorRGBA color) {
        float max = MyMath.max(color.r, color.g, color.b);
        ColorRGBA result;
        if (max > 0f) {
            result = new ColorRGBA(color.r / max, color.g / max,
                    color.b / max, Constants.alphaMax);
        } else {
            result = new ColorRGBA(1f, 0f, 0f, Constants.alphaMax);
        }

        return result;
    }
}
