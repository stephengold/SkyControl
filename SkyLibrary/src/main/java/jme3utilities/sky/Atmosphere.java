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
import jme3utilities.Validate;

/**
 * Clear-sky model of Earth's atmosphere, used to compute how much direct light
 * from a celestial object (such as the sun) reaches an observer.
 * <p>
 * The model integrates the optical depth of three constituents along a ray
 * through a spherical atmospheric shell: Rayleigh scattering by air molecules,
 * Mie scattering by aerosols, and absorption by ozone. Transmittance then
 * follows from Beer's law. Lengths are in kilometers and coefficients are per
 * kilometer, with sea-level values commonly used in real-time rendering.
 */
final public class Atmosphere {
    // *************************************************************************
    // constants

    /**
     * Mie extinction coefficient (scattering coefficient 0.003 divided by a
     * single-scattering albedo of 0.9)
     */
    final private static double mieBetaExt = 0.0033;
    /**
     * scale height for aerosols (km)
     */
    final private static double mieScaleHeight = 1.2;
    /**
     * radius of the ground (km)
     */
    final private static double groundRadius = 6360.0;
    /**
     * altitude of the center of the ozone layer (km)
     */
    final private static double ozoneCenter = 25.0;
    /**
     * half-width of the tent-shaped ozone layer (km)
     */
    final private static double ozoneHalfWidth = 15.0;
    /**
     * scale height for air molecules (km)
     */
    final private static double rayleighScaleHeight = 8.0;
    /**
     * radius of the top of the atmosphere (km)
     */
    final private static double topRadius = 6460.0;
    /**
     * ozone absorption coefficients for the red, green, and blue channels
     */
    final private static double[] ozoneBeta = {0.00065, 0.00188, 0.00008};
    /**
     * Rayleigh scattering coefficients for the red, green, and blue channels
     */
    final private static double[] rayleighBeta = {0.0058, 0.0135, 0.0331};
    /**
     * number of integration steps along each ray
     */
    final private static int numSteps = 64;
    // *************************************************************************
    // constructors

    /**
     * A private constructor to inhibit instantiation of this class.
     */
    private Atmosphere() {
    }
    // *************************************************************************
    // new methods exposed

    /**
     * Calculate the fraction of light from a distant object that reaches an
     * observer through the atmosphere.
     *
     * @param sineAltitude the sine of the object's altitude angle above the
     * horizon (&ge;-1, &le;1)
     * @param observerAltitude the observer's height above sea level (in km,
     * &ge;0, &lt;100)
     * @param storeResult storage for the result (modified if not null)
     * @return per-channel transmittance, each component between 0 and 1, with
     * alpha=1 (either storeResult or a new instance)
     */
    public static ColorRGBA transmittance(float sineAltitude,
            float observerAltitude, ColorRGBA storeResult) {
        Validate.inRange(sineAltitude, "sine of altitude", -1f, 1f);
        Validate.inRange(observerAltitude, "observer altitude", 0f, 99.9f);
        ColorRGBA result
                = (storeResult == null) ? new ColorRGBA() : storeResult;

        double mu = sineAltitude;
        double r0 = groundRadius + observerAltitude;
        double b = r0 * mu;
        double c = b * b - r0 * r0;

        // A ray that hits the ground means the object is hidden.
        if (mu < 0.0 && c + groundRadius * groundRadius >= 0.0) {
            return result.set(0f, 0f, 0f, 1f);
        }

        // Distance to the top of the atmosphere (ray-sphere intersection).
        double pathLength = -b + Math.sqrt(c + topRadius * topRadius);
        double ds = pathLength / numSteps;

        // Accumulate optical depths using midpoint sampling.
        double odRayleigh = 0.0;
        double odMie = 0.0;
        double odOzone = 0.0;
        for (int i = 0; i < numSteps; ++i) {
            double t = (i + 0.5) * ds;
            double r = Math.sqrt(r0 * r0 + t * t + 2.0 * b * t);
            double h = Math.max(r - groundRadius, 0.0);
            odRayleigh += Math.exp(-h / rayleighScaleHeight) * ds;
            odMie += Math.exp(-h / mieScaleHeight) * ds;
            double ozoneDensity
                    = 1.0 - Math.abs(h - ozoneCenter) / ozoneHalfWidth;
            odOzone += Math.max(ozoneDensity, 0.0) * ds;
        }

        // Beer's law: the surviving fraction is exp(-tau) in each channel.
        float[] rgb = new float[3];
        for (int channel = 0; channel < 3; ++channel) {
            double tau = rayleighBeta[channel] * odRayleigh
                    + mieBetaExt * odMie + ozoneBeta[channel] * odOzone;
            rgb[channel] = (float) Math.exp(-tau);
        }
        result.set(rgb[0], rgb[1], rgb[2], Constants.alphaMax);

        return result;
    }
}
