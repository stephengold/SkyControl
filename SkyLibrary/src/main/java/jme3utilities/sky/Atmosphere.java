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
import com.jme3.math.Vector3f;
import jme3utilities.Validate;

/**
 * Clear-sky model of Earth's atmosphere.
 * <p>
 * The model considers three constituents in a spherical atmospheric shell:
 * Rayleigh scattering by air molecules, Mie scattering by aerosols, and
 * absorption by ozone. It computes (1) the transmittance of direct light from a
 * celestial object, using Beer's law, and (2) the color of the sky, using
 * single scattering. Lengths are in kilometers and coefficients are per
 * kilometer, with sea-level values commonly used in real-time rendering.
 * <p>
 * It also computes (3) the transmittance along a finite path through the air,
 * for aerial perspective.
 * <p>
 * The sky and aerial-perspective computations are mirrored in
 * "Shaders/skies/atmosphere.glsllib". Keep the two consistent.
 */
final public class Atmosphere {
    // *************************************************************************
    // constants

    /**
     * reciprocal of the display gamma
     */
    final private static double inverseGamma = 1.0 / 2.2;
    /**
     * Mie extinction coefficient (scattering coefficient divided by a
     * single-scattering albedo of 0.9)
     */
    final private static double mieBetaExt = 0.0033;
    /**
     * Mie scattering coefficient
     */
    final private static double mieBetaScatter = 0.003;
    /**
     * Mie anisotropy (0 &rarr; isotropic, 1 &rarr; fully forward)
     */
    final private static double mieG = 0.8;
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
     * intensity of sunlight above the atmosphere, for sky colors
     */
    final private static double skySunIntensity = 20.0;
    /**
     * radius of the top of the atmosphere (km)
     */
    final private static double topRadius = 6460.0;
    /**
     * elevation angle for sampling horizon colors (radians)
     */
    final public static float horizonElevation = 0.035f;
    /**
     * ozone absorption coefficients for the red, green, and blue channels
     */
    final private static double[] ozoneBeta = {0.00065, 0.00188, 0.00008};
    /**
     * Rayleigh scattering coefficients for the red, green, and blue channels
     */
    final private static double[] rayleighBeta = {0.0058, 0.0135, 0.0331};
    /**
     * number of azimuths sampled for the horizon color
     */
    final private static int numHorizonSamples = 8;
    /**
     * number of light-march steps for sky colors
     */
    final private static int numLightSteps = 8;
    /**
     * number of integration steps along a segment, for aerial perspective
     */
    final private static int numSegmentSteps = 12;
    /**
     * number of integration steps for transmittance
     */
    final private static int numTransmittanceSteps = 64;
    /**
     * number of view-ray steps for sky colors
     */
    final private static int numViewSteps = 32;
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
     * Calculate the fraction of light from a visible object that reaches an
     * observer through the air in between, for aerial perspective. This is
     * mirrored in atmSegmentTransmittance() in the shader library.
     *
     * @param viewDirection the direction from the observer to the object
     * (unit vector, +Y up, not null, unaffected)
     * @param distance the distance to the object (in km, &ge;0)
     * @param observerAltitude the observer's height above sea level (in km,
     * &ge;0, &lt;100)
     * @param storeResult storage for the result (modified if not null)
     * @return per-channel transmittance, each component between 0 and 1, with
     * alpha=1 (either storeResult or a new instance)
     */
    public static ColorRGBA segmentTransmittance(Vector3f viewDirection,
            float distance, float observerAltitude, ColorRGBA storeResult) {
        Validate.nonNull(viewDirection, "view direction");
        Validate.nonNegative(distance, "distance");
        Validate.inRange(observerAltitude, "observer altitude", 0f, 99.9f);
        ColorRGBA result
                = (storeResult == null) ? new ColorRGBA() : storeResult;

        double r0 = groundRadius + observerAltitude;
        double ds = distance / numSegmentSteps;
        double[] od = new double[3];
        for (int i = 0; i < numSegmentSteps; ++i) {
            double t = (i + 0.5) * ds;
            double px = viewDirection.x * t;
            double py = r0 + viewDirection.y * t;
            double pz = viewDirection.z * t;
            double r = Math.sqrt(px * px + py * py + pz * pz);
            accumulateDensities(r - groundRadius, ds, od);
        }

        float[] rgb = new float[3];
        for (int ch = 0; ch < 3; ++ch) {
            rgb[ch] = (float) Math.exp(-extinction(od, ch));
        }
        result.set(rgb[0], rgb[1], rgb[2], Constants.alphaMax);

        return result;
    }

    /**
     * Calculate the average color of the sky just above the horizon, as seen
     * by an observer on the ground.
     *
     * @param sunDirection the direction to the sun (unit vector, +Y up, not
     * null, unaffected)
     * @param observerAltitude the observer's height above sea level (in km,
     * &ge;0, &lt;100)
     * @param exposure the exposure for tone mapping (&gt;0)
     * @param storeResult storage for the result (modified if not null)
     * @return a display color with alpha=1 (either storeResult or a new
     * instance)
     */
    public static ColorRGBA horizonColor(Vector3f sunDirection,
            float observerAltitude, float exposure, ColorRGBA storeResult) {
        ColorRGBA result
                = (storeResult == null) ? new ColorRGBA() : storeResult;

        float cosElevation = FastMath.cos(horizonElevation);
        float sinElevation = FastMath.sin(horizonElevation);
        Vector3f direction = new Vector3f();
        ColorRGBA sample = new ColorRGBA();
        float r = 0f;
        float g = 0f;
        float b = 0f;
        for (int i = 0; i < numHorizonSamples; ++i) {
            float azimuth = FastMath.TWO_PI * i / numHorizonSamples;
            direction.set(cosElevation * FastMath.cos(azimuth), sinElevation,
                    cosElevation * FastMath.sin(azimuth));
            skyColor(direction, sunDirection, observerAltitude, exposure,
                    sample);
            r += sample.r;
            g += sample.g;
            b += sample.b;
        }
        result.set(r / numHorizonSamples, g / numHorizonSamples,
                b / numHorizonSamples, Constants.alphaMax);

        return result;
    }

    /**
     * Calculate the color of the clear sky in the specified direction, as seen
     * by an observer, using single scattering followed by exposure tone
     * mapping and gamma encoding.
     *
     * @param viewDirection the direction of view (unit vector, +Y up, not
     * null, unaffected)
     * @param sunDirection the direction to the sun (unit vector, +Y up, not
     * null, unaffected)
     * @param observerAltitude the observer's height above sea level (in km,
     * &ge;0, &lt;100)
     * @param exposure the exposure for tone mapping (&gt;0)
     * @param storeResult storage for the result (modified if not null)
     * @return a display color with alpha=1 (either storeResult or a new
     * instance)
     */
    public static ColorRGBA skyColor(Vector3f viewDirection,
            Vector3f sunDirection, float observerAltitude, float exposure,
            ColorRGBA storeResult) {
        Validate.nonNull(viewDirection, "view direction");
        Validate.nonNull(sunDirection, "sun direction");
        Validate.inRange(observerAltitude, "observer altitude", 0f, 99.9f);
        Validate.positive(exposure, "exposure");
        ColorRGBA result
                = (storeResult == null) ? new ColorRGBA() : storeResult;

        double[] d = clampedDirection(viewDirection);
        double[] rayleigh = new double[3];
        double[] mie = new double[3];
        scatter(d, sunDirection, observerAltitude, rayleigh, mie);

        // Apply phase functions, as done in the fragment shader.
        double nu = d[0] * sunDirection.x + d[1] * sunDirection.y
                + d[2] * sunDirection.z;
        double phaseR = phaseRayleigh(nu);
        double phaseM = phaseMie(nu);

        float[] rgb = new float[3];
        for (int ch = 0; ch < 3; ++ch) {
            double radiance = rayleigh[ch] * phaseR + mie[ch] * phaseM;
            double mapped = 1.0 - Math.exp(-exposure * radiance);
            rgb[ch] = (float) Math.pow(mapped, inverseGamma);
        }
        result.set(rgb[0], rgb[1], rgb[2], Constants.alphaMax);

        return result;
    }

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

        double r0 = groundRadius + observerAltitude;
        double mu = sineAltitude;

        // A ray that hits the ground means the object is hidden.
        if (hitsGround(r0, mu)) {
            return result.set(0f, 0f, 0f, 1f);
        }

        double[] od = new double[3];
        opticalDepthToTop(r0, mu, numTransmittanceSteps, od);

        // Beer's law: the surviving fraction is exp(-tau) in each channel.
        float[] rgb = new float[3];
        for (int ch = 0; ch < 3; ++ch) {
            rgb[ch] = (float) Math.exp(-extinction(od, ch));
        }
        result.set(rgb[0], rgb[1], rgb[2], Constants.alphaMax);

        return result;
    }
    // *************************************************************************
    // private methods

    /**
     * Accumulate the densities of the constituents at the specified altitude.
     *
     * @param altitude the height above the ground (in km)
     * @param weight the multiplier to apply (typically a step length)
     * @param storeResult the optical depths to augment (Rayleigh, Mie, ozone;
     * not null, modified)
     */
    private static void accumulateDensities(
            double altitude, double weight, double[] storeResult) {
        double h = Math.max(altitude, 0.0);
        storeResult[0] += Math.exp(-h / rayleighScaleHeight) * weight;
        storeResult[1] += Math.exp(-h / mieScaleHeight) * weight;
        double ozone = 1.0 - Math.abs(h - ozoneCenter) / ozoneHalfWidth;
        storeResult[2] += Math.max(ozone, 0.0) * weight;
    }

    /**
     * Normalize a view direction, treating directions below the horizon as
     * horizontal. This is mirrored in the vertex shader.
     *
     * @param direction the input direction (not null, unaffected)
     * @return a new unit vector (x, y, z) with y&ge;0
     */
    private static double[] clampedDirection(Vector3f direction) {
        double dx = direction.x;
        double dy = Math.max(direction.y, 0f);
        double dz = direction.z;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double[] result;
        if (length < 1e-6) {
            result = new double[]{1.0, 0.0, 0.0};
        } else {
            result = new double[]{dx / length, dy / length, dz / length};
        }

        return result;
    }

    /**
     * Calculate the distance from a point inside the atmosphere to its top.
     *
     * @param r the point's distance from the planet's center (in km)
     * @param mu the cosine of the ray's angle from the local vertical
     * @return the distance (in km, &ge;0)
     */
    private static double distanceToTop(double r, double mu) {
        double b = r * mu;
        double discriminant = b * b - r * r + topRadius * topRadius;
        double result = -b + Math.sqrt(Math.max(discriminant, 0.0));

        return result;
    }

    /**
     * Calculate the optical thickness for the specified channel.
     *
     * @param od the optical depths (Rayleigh, Mie, ozone; not null,
     * unaffected)
     * @param channel 0 for red, 1 for green, 2 for blue
     * @return the optical thickness (&ge;0)
     */
    private static double extinction(double[] od, int channel) {
        double result = rayleighBeta[channel] * od[0] + mieBetaExt * od[1]
                + ozoneBeta[channel] * od[2];
        return result;
    }

    /**
     * Test whether a ray hits the ground.
     *
     * @param r the ray's starting distance from the planet's center (in km)
     * @param mu the cosine of the ray's angle from the local vertical
     * @return true if it hits, otherwise false
     */
    private static boolean hitsGround(double r, double mu) {
        double b = r * mu;
        boolean result = mu < 0.0
                && b * b - r * r + groundRadius * groundRadius >= 0.0;

        return result;
    }

    /**
     * Integrate the optical depths along a ray to the top of the atmosphere.
     *
     * @param r the ray's starting distance from the planet's center (in km)
     * @param mu the cosine of the ray's angle from the local vertical
     * @param numSteps the number of integration steps (&gt;0)
     * @param storeResult storage for the result (Rayleigh, Mie, ozone; not
     * null, modified)
     */
    private static void opticalDepthToTop(
            double r, double mu, int numSteps, double[] storeResult) {
        storeResult[0] = 0.0;
        storeResult[1] = 0.0;
        storeResult[2] = 0.0;

        double ds = distanceToTop(r, mu) / numSteps;
        for (int i = 0; i < numSteps; ++i) {
            double t = (i + 0.5) * ds;
            double ri = Math.sqrt(r * r + t * t + 2.0 * r * mu * t);
            accumulateDensities(ri - groundRadius, ds, storeResult);
        }
    }

    /**
     * Evaluate the Cornette-Shanks phase function for Mie scattering.
     *
     * @param nu the cosine of the scattering angle
     * @return the phase-function value (&gt;0)
     */
    private static double phaseMie(double nu) {
        double gg = mieG * mieG;
        double base = Math.max(1.0 + gg - 2.0 * mieG * nu, 1e-4);
        double result = 3.0 * (1.0 - gg) * (1.0 + nu * nu)
                / (8.0 * Math.PI * (2.0 + gg) * Math.pow(base, 1.5));

        return result;
    }

    /**
     * Evaluate the phase function for Rayleigh scattering.
     *
     * @param nu the cosine of the scattering angle
     * @return the phase-function value (&gt;0)
     */
    private static double phaseRayleigh(double nu) {
        double result = 3.0 / (16.0 * Math.PI) * (1.0 + nu * nu);
        return result;
    }

    /**
     * Integrate single scattering of sunlight along a view ray, before
     * applying the phase functions. This is mirrored in the vertex shader.
     *
     * @param d the direction of view (from clampedDirection(), not null,
     * unaffected)
     * @param sunDirection the direction to the sun (unit vector, not null,
     * unaffected)
     * @param observerAltitude the observer's height above sea level (in km)
     * @param storeRayleigh storage for the Rayleigh sums (not null, modified)
     * @param storeMie storage for the Mie sums (not null, modified)
     */
    private static void scatter(double[] d, Vector3f sunDirection,
            float observerAltitude, double[] storeRayleigh,
            double[] storeMie) {
        double dx = d[0];
        double dy = d[1];
        double dz = d[2];

        double r0 = groundRadius + observerAltitude;
        double ds = distanceToTop(r0, dy) / numViewSteps;
        double[] odView = new double[3];
        double[] odSun = new double[3];
        double[] density = new double[3];
        double[] sumR = new double[3];
        double[] sumM = new double[3];

        for (int i = 0; i < numViewSteps; ++i) {
            double t = (i + 0.5) * ds;
            // sample point, relative to the planet's center
            double px = dx * t;
            double py = r0 + dy * t;
            double pz = dz * t;
            double r = Math.sqrt(px * px + py * py + pz * pz);

            density[0] = 0.0;
            density[1] = 0.0;
            density[2] = 0.0;
            accumulateDensities(r - groundRadius, 1.0, density);
            for (int c = 0; c < 3; ++c) {
                odView[c] += 0.5 * density[c] * ds;
            }

            double muSun = (px * sunDirection.x + py * sunDirection.y
                    + pz * sunDirection.z) / r;
            if (!hitsGround(r, muSun)) {
                opticalDepthToTop(r, muSun, numLightSteps, odSun);
                for (int ch = 0; ch < 3; ++ch) {
                    double tau = rayleighBeta[ch] * (odView[0] + odSun[0])
                            + mieBetaExt * (odView[1] + odSun[1])
                            + ozoneBeta[ch] * (odView[2] + odSun[2]);
                    double transmit = Math.exp(-tau);
                    sumR[ch] += density[0] * transmit * ds;
                    sumM[ch] += density[1] * transmit * ds;
                }
            }

            for (int c = 0; c < 3; ++c) {
                odView[c] += 0.5 * density[c] * ds;
            }
        }

        for (int ch = 0; ch < 3; ++ch) {
            storeRayleigh[ch] = skySunIntensity * rayleighBeta[ch] * sumR[ch];
            storeMie[ch] = skySunIntensity * mieBetaScatter * sumM[ch];
        }
    }
}
