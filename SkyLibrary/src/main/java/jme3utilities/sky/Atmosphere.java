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
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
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
 * Sky colors include an approximation of multiple scattering (Hillaire 2020,
 * "A Scalable and Production Ready Sky and Atmosphere Rendering Technique").
 * Two lookup tables (LUTs) are computed once: the transmittance from any point
 * toward the top of the atmosphere, and the multiple-scattering contribution
 * for any altitude and solar angle. The sky shaders sample the same tables, as
 * textures. {@link #precompute()} computes them on a background thread;
 * otherwise they're computed on first use. SkyControl starts the background
 * computation when its physical sky is first enabled.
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
     * reflectance of the ground, for multiple scattering
     */
    final private static double groundAlbedo = 0.3;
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
     * width and height of the multiple-scattering LUT (texels, must match
     * atmosphere.glsllib)
     */
    final private static int msLutSize = 32;
    /**
     * number of directions (a square) sampled per multiple-scattering texel
     */
    final private static int msNumDirections = 64;
    /**
     * number of integration steps per multiple-scattering direction
     */
    final private static int msNumSteps = 20;
    /**
     * width of the transmittance LUT (texels, must match atmosphere.glsllib)
     */
    final private static int tLutWidth = 256;
    /**
     * height of the transmittance LUT (texels, must match atmosphere.glsllib)
     */
    final private static int tLutHeight = 64;
    /**
     * number of azimuths sampled for the horizon color
     */
    final private static int numHorizonSamples = 8;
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
    // fields

    /**
     * multiple-scattering LUT (RGB triples, row-major by altitude), or null
     * if not yet computed (volatile so isPrecomputed() needn't lock)
     */
    private static volatile float[] msLut;
    /**
     * transmittance LUT (RGB triples, row-major by altitude), or null if not
     * yet computed
     */
    private static volatile float[] tLut;
    /**
     * multiple-scattering texture for the shaders, or null if not yet created
     */
    private static Texture2D msTexture;
    /**
     * transmittance texture for the shaders, or null if not yet created
     */
    private static Texture2D tTexture;
    /**
     * true once precompute() has started its thread
     */
    final private static AtomicBoolean precomputeStarted
            = new AtomicBoolean(false);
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
     * Test whether the lookup tables are ready, so that sky colors and the
     * LUT textures are available without waiting.
     *
     * @return true if both tables have been computed, otherwise false
     */
    public static boolean isPrecomputed() {
        // The multiple-scattering LUT is computed after the transmittance LUT.
        boolean result = msLut != null;
        return result;
    }

    /**
     * Start computing the lookup tables on a low-priority daemon thread, if
     * they aren't already computed or being computed. Has no effect after the
     * first invocation. A thread that needs a table before it's finished waits
     * only for the remainder of the work; use {@link #isPrecomputed()} to
     * avoid waiting.
     */
    public static void precompute() {
        // Don't synchronize on the class: the LUT computation holds that lock.
        if (!precomputeStarted.compareAndSet(false, true)) {
            return;
        }
        /*
         * If the thread fails, the tables remain null and are computed
         * on first use instead.
         */
        Runnable task = new Runnable() {
            @Override
            public void run() {
                multiScatterLut(); // also computes the transmittance LUT
            }
        };
        Thread thread = new Thread(task, "Atmosphere LUTs");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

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
        double[] multi = new double[3];
        scatter(d, sunDirection, observerAltitude, rayleigh, mie, multi);

        // Apply phase functions, as done in the fragment shader.
        double nu = d[0] * sunDirection.x + d[1] * sunDirection.y
                + d[2] * sunDirection.z;
        double phaseR = phaseRayleigh(nu);
        double phaseM = phaseMie(nu);

        float[] rgb = new float[3];
        for (int ch = 0; ch < 3; ++ch) {
            double radiance
                    = rayleigh[ch] * phaseR + mie[ch] * phaseM + multi[ch];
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
    // new methods exposed (package-private)

    /**
     * Access the multiple-scattering LUT as a texture, creating it on first
     * use.
     *
     * @return the pre-existing instance (not null)
     */
    static synchronized Texture2D multiScatterTexture() {
        if (msTexture == null) {
            msTexture = createTexture(multiScatterLut(), msLutSize, msLutSize);
            msTexture.setName("multi-scattering LUT");
        }
        return msTexture;
    }

    /**
     * Access the transmittance LUT as a texture, creating it on first use.
     *
     * @return the pre-existing instance (not null)
     */
    static synchronized Texture2D transmittanceTexture() {
        if (tTexture == null) {
            tTexture = createTexture(transmittanceLut(), tLutWidth, tLutHeight);
            tTexture.setName("transmittance LUT");
        }
        return tTexture;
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
     * Integrate scattering of sunlight along a view ray: single scattering,
     * before applying the phase functions, plus isotropic multiple scattering.
     * This is mirrored in the vertex shader.
     *
     * @param d the direction of view (from clampedDirection(), not null,
     * unaffected)
     * @param sunDirection the direction to the sun (unit vector, not null,
     * unaffected)
     * @param observerAltitude the observer's height above sea level (in km)
     * @param storeRayleigh storage for the Rayleigh sums (not null, modified)
     * @param storeMie storage for the Mie sums (not null, modified)
     * @param storeMulti storage for the multiple-scattering radiance (not
     * null, modified)
     */
    private static void scatter(double[] d, Vector3f sunDirection,
            float observerAltitude, double[] storeRayleigh, double[] storeMie,
            double[] storeMulti) {
        double r0 = groundRadius + observerAltitude;
        double ds = distanceToTop(r0, d[1]) / numViewSteps;
        double[] odView = new double[3];
        double[] density = new double[3];
        double[] sunT = new double[3];
        double[] psi = new double[3];
        Arrays.fill(storeRayleigh, 0.0);
        Arrays.fill(storeMie, 0.0);
        Arrays.fill(storeMulti, 0.0);

        for (int i = 0; i < numViewSteps; ++i) {
            double t = (i + 0.5) * ds;
            // sample point, relative to the planet's center
            double px = d[0] * t;
            double py = r0 + d[1] * t;
            double pz = d[2] * t;
            double r = Math.sqrt(px * px + py * py + pz * pz);

            Arrays.fill(density, 0.0);
            accumulateDensities(r - groundRadius, 1.0, density);
            for (int c = 0; c < 3; ++c) {
                odView[c] += 0.5 * density[c] * ds;
            }

            double muSun = (px * sunDirection.x + py * sunDirection.y
                    + pz * sunDirection.z) / r;
            sunTransmittance(r, muSun, sunT);
            sampleMultiScatter(r, muSun, psi);
            for (int ch = 0; ch < 3; ++ch) {
                double viewT = Math.exp(-extinction(odView, ch));
                double weight = viewT * sunT[ch] * ds;
                storeRayleigh[ch] += density[0] * weight;
                storeMie[ch] += density[1] * weight;
                double scattering = rayleighBeta[ch] * density[0]
                        + mieBetaScatter * density[1];
                storeMulti[ch] += scattering * psi[ch] * viewT * ds;
            }

            for (int c = 0; c < 3; ++c) {
                odView[c] += 0.5 * density[c] * ds;
            }
        }

        for (int ch = 0; ch < 3; ++ch) {
            storeRayleigh[ch] *= skySunIntensity * rayleighBeta[ch];
            storeMie[ch] *= skySunIntensity * mieBetaScatter;
            storeMulti[ch] *= skySunIntensity;
        }
    }

    /**
     * Create a linear, half-float RGB texture from the specified data.
     *
     * @param data RGB triples, row-major (not null, unaffected)
     * @param width the width (in texels)
     * @param height the height (in texels)
     * @return a new texture
     */
    private static Texture2D createTexture(
            float[] data, int width, int height) {
        ByteBuffer buffer = BufferUtils.createByteBuffer(data.length * 2);
        for (float value : data) {
            buffer.putShort(FastMath.convertFloatToHalf(value));
        }
        buffer.flip();
        Image image = new Image(Image.Format.RGB16F, width, height, buffer,
                ColorSpace.Linear);
        Texture2D result = new Texture2D(image);
        result.setMagFilter(Texture.MagFilter.Bilinear);
        result.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        result.setWrap(Texture.WrapMode.EdgeClamp);

        return result;
    }

    /**
     * Access the multiple-scattering LUT, computing it on first use. Each
     * texel holds the multiple-scattering transfer (Psi_ms in Hillaire's
     * paper) for unit sun illuminance: u = solar cosine, v = altitude.
     *
     * @return the pre-existing array (not null)
     */
    private static synchronized float[] multiScatterLut() {
        if (msLut != null) {
            return msLut;
        }
        transmittanceLut();

        float[] result = new float[3 * msLutSize * msLutSize];
        int side = (int) Math.round(Math.sqrt(msNumDirections));
        double[] l2 = new double[3];
        double[] fms = new double[3];
        for (int j = 0; j < msLutSize; ++j) {
            double altitude = (topRadius - groundRadius) * j / (msLutSize - 1);
            double r = groundRadius + Math.max(altitude, 1e-3);
            for (int i = 0; i < msLutSize; ++i) {
                double muS = 2.0 * i / (msLutSize - 1) - 1.0;
                Arrays.fill(l2, 0.0);
                Arrays.fill(fms, 0.0);
                for (int a = 0; a < side; ++a) {
                    double cosTheta = 1.0 - 2.0 * (a + 0.5) / side;
                    double sinTheta = Math.sqrt(1.0 - cosTheta * cosTheta);
                    for (int b = 0; b < side; ++b) {
                        double phi = 2.0 * Math.PI * (b + 0.5) / side;
                        double[] dir = {sinTheta * Math.cos(phi), cosTheta,
                            sinTheta * Math.sin(phi)};
                        msIntegrate(r, muS, dir, l2, fms);
                    }
                }
                int index = 3 * (j * msLutSize + i);
                for (int ch = 0; ch < 3; ++ch) {
                    double l2Avg = l2[ch] / (side * side);
                    double fmsAvg = fms[ch] / (side * side);
                    result[index + ch] = (float) (l2Avg / (1.0 - fmsAvg));
                }
            }
        }
        msLut = result;

        return result;
    }

    /**
     * Integrate second-order scattering and the transfer factor along one
     * direction from a point, for the multiple-scattering LUT.
     *
     * @param r the point's distance from the planet's center (in km)
     * @param muS the cosine of the sun's angle from the local vertical
     * @param dir the direction of integration (unit vector, Y = local
     * vertical, not null, unaffected)
     * @param l2 the second-order luminance sums to augment (not null)
     * @param fms the transfer sums to augment (not null)
     */
    private static void msIntegrate(
            double r, double muS, double[] dir, double[] l2, double[] fms) {
        double sinS = Math.sqrt(Math.max(1.0 - muS * muS, 0.0));
        double mu = dir[1];
        boolean ground = hitsGround(r, mu);
        double length;
        if (ground) {
            double b = r * mu;
            length = -b - Math.sqrt(Math.max(b * b - r * r
                    + groundRadius * groundRadius, 0.0));
        } else {
            length = distanceToTop(r, mu);
        }
        double dt = length / msNumSteps;
        final double isotropic = 1.0 / (4.0 * Math.PI);

        double[] od = new double[3];
        double[] density = new double[3];
        double[] sunT = new double[3];
        for (int k = 0; k < msNumSteps; ++k) {
            double t = (k + 0.5) * dt;
            double px = dir[0] * t;
            double py = r + dir[1] * t;
            double pz = dir[2] * t;
            double rp = Math.sqrt(px * px + py * py + pz * pz);
            Arrays.fill(density, 0.0);
            accumulateDensities(rp - groundRadius, 1.0, density);
            for (int c = 0; c < 3; ++c) {
                od[c] += 0.5 * density[c] * dt;
            }
            // The sun lies in the X-Y plane.
            double muSp = (px * sinS + py * muS) / rp;
            sunTransmittance(rp, muSp, sunT);
            for (int ch = 0; ch < 3; ++ch) {
                double viewT = Math.exp(-extinction(od, ch));
                double scattering = rayleighBeta[ch] * density[0]
                        + mieBetaScatter * density[1];
                l2[ch] += viewT * scattering * sunT[ch] * isotropic * dt;
                fms[ch] += viewT * scattering * dt;
            }
            for (int c = 0; c < 3; ++c) {
                od[c] += 0.5 * density[c] * dt;
            }
        }

        if (ground) { // light reflected by a Lambertian ground
            double px = dir[0] * length;
            double py = r + dir[1] * length;
            double pz = dir[2] * length;
            double rg = Math.sqrt(px * px + py * py + pz * pz);
            double muSg = (px * sinS + py * muS) / rg;
            sunTransmittance(rg, muSg, sunT);
            for (int ch = 0; ch < 3; ++ch) {
                double viewT = Math.exp(-extinction(od, ch));
                l2[ch] += viewT * sunT[ch] * Math.max(muSg, 0.0)
                        * groundAlbedo / Math.PI;
            }
        }
    }

    /**
     * Sample the multiple-scattering LUT with bilinear filtering.
     *
     * @param r the distance from the planet's center (in km)
     * @param muS the cosine of the sun's angle from the local vertical
     * @param storeResult storage for the result (not null, modified)
     */
    private static void sampleMultiScatter(
            double r, double muS, double[] storeResult) {
        double u = 0.5 + 0.5 * muS;
        double v = (r - groundRadius) / (topRadius - groundRadius);
        sampleBilinear(multiScatterLut(), msLutSize, msLutSize,
                0.5 / msLutSize + u * (1.0 - 1.0 / msLutSize),
                0.5 / msLutSize + v * (1.0 - 1.0 / msLutSize), storeResult);
    }

    /**
     * Sample an RGB table like an edge-clamped, bilinear texture.
     *
     * @param data RGB triples, row-major (not null, unaffected)
     * @param width the width (in texels)
     * @param height the height (in texels)
     * @param u the horizontal texture coordinate
     * @param v the vertical texture coordinate
     * @param storeResult storage for the result (not null, modified)
     */
    private static void sampleBilinear(float[] data, int width, int height,
            double u, double v, double[] storeResult) {
        double x = FastMath.clamp((float) (u * width - 0.5), 0f, width - 1);
        double y = FastMath.clamp((float) (v * height - 0.5), 0f, height - 1);
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int x1 = Math.min(x0 + 1, width - 1);
        int y1 = Math.min(y0 + 1, height - 1);
        double fx = x - x0;
        double fy = y - y0;
        for (int ch = 0; ch < 3; ++ch) {
            double c00 = data[3 * (y0 * width + x0) + ch];
            double c10 = data[3 * (y0 * width + x1) + ch];
            double c01 = data[3 * (y1 * width + x0) + ch];
            double c11 = data[3 * (y1 * width + x1) + ch];
            storeResult[ch] = (c00 * (1.0 - fx) + c10 * fx) * (1.0 - fy)
                    + (c01 * (1.0 - fx) + c11 * fx) * fy;
        }
    }

    /**
     * Look up the transmittance of sunlight to a point, which is zero if the
     * ground blocks the sun.
     *
     * @param r the point's distance from the planet's center (in km)
     * @param mu the cosine of the sun's angle from the local vertical
     * @param storeResult storage for the result (not null, modified)
     */
    private static void sunTransmittance(
            double r, double mu, double[] storeResult) {
        if (hitsGround(r, mu)) {
            Arrays.fill(storeResult, 0.0);
            return;
        }
        double h = Math.sqrt(topRadius * topRadius
                - groundRadius * groundRadius);
        double rho = Math.sqrt(Math.max(r * r
                - groundRadius * groundRadius, 0.0));
        double d = distanceToTop(r, mu);
        double dMin = topRadius - r;
        double dMax = rho + h;
        double xMu = (dMax > dMin) ? (d - dMin) / (dMax - dMin) : 0.0;
        double xR = rho / h;
        sampleBilinear(transmittanceLut(), tLutWidth, tLutHeight,
                0.5 / tLutWidth + xMu * (1.0 - 1.0 / tLutWidth),
                0.5 / tLutHeight + xR * (1.0 - 1.0 / tLutHeight),
                storeResult);
    }

    /**
     * Access the transmittance LUT, computing it on first use. It uses
     * Bruneton's parameterization: u depends on the distance to the top of
     * the atmosphere, v on the altitude. Only rays that miss the ground are
     * represented.
     *
     * @return the pre-existing array (not null)
     */
    private static synchronized float[] transmittanceLut() {
        if (tLut != null) {
            return tLut;
        }

        float[] result = new float[3 * tLutWidth * tLutHeight];
        double h = Math.sqrt(topRadius * topRadius
                - groundRadius * groundRadius);
        double[] od = new double[3];
        for (int j = 0; j < tLutHeight; ++j) {
            double rho = h * j / (tLutHeight - 1);
            double r = Math.sqrt(rho * rho + groundRadius * groundRadius);
            double dMin = topRadius - r;
            double dMax = rho + h;
            for (int i = 0; i < tLutWidth; ++i) {
                double d = dMin + (dMax - dMin) * i / (tLutWidth - 1);
                double mu = (d == 0.0) ? 1.0
                        : (h * h - rho * rho - d * d) / (2.0 * r * d);
                mu = Math.max(-1.0, Math.min(1.0, mu));
                opticalDepthToTop(r, mu, numTransmittanceSteps, od);
                int index = 3 * (j * tLutWidth + i);
                for (int ch = 0; ch < 3; ++ch) {
                    result[index + ch] = (float) Math.exp(-extinction(od, ch));
                }
            }
        }
        tLut = result;

        return result;
    }
}
