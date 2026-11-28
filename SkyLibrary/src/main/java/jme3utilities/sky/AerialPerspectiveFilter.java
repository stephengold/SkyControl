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

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.post.Filter;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.shader.VarType;
import jme3utilities.Validate;

/**
 * A post-processing filter for aerial perspective: distant objects fade toward
 * the color of the sky at the horizon, according to the transmittance of the
 * air between them and the camera (see {@link Atmosphere}).
 * <p>
 * Along a path near the ground, the light scattered in by the air is roughly
 * the horizon sky's color times (1 - transmittance), so each pixel is blended
 * as mix(horizon, scene, transmittance), per channel. Very distant objects
 * thus fade exactly into the sky, and the result doesn't depend on whether
 * gamma correction is enabled.
 * <p>
 * The horizon colors come from the physical sky model, raised where needed to
 * SkyControl's background color (for instance by moonlight and starlight at
 * night). They are read from a SkyControl, along with the sun direction and
 * exposure, on every frame. Pixels at the far plane (the sky itself) are
 * unaffected. The effect is meant to accompany the physical sky; see
 * {@link SkyControl#setPhysicalSky}.
 * <p>
 * The atmosphere is clear, so the filter ignores cloud cover. World Y=0 is
 * treated as sea level. The filter isn't serialized with its SkyControl.
 */
public class AerialPerspectiveFilter extends Filter {
    // *************************************************************************
    // constants

    /**
     * default number of kilometers per world unit (1 unit = 1 meter)
     */
    final public static float defaultWorldScale = 0.001f;
    /**
     * highest observer altitude supported by the model (in km)
     */
    final private static float maxAltitude = 99.9f;
    /**
     * number of tabulated horizon colors (must match aerial.frag)
     */
    final private static int numHorizonSamples = 24;
    /**
     * asset path to the material definition
     */
    final private static String matDefsPath
            = "MatDefs/skies/aerial/aerial.j3md";
    // *************************************************************************
    // fields

    /**
     * camera of the filtered view port, or null before initialization
     */
    private Camera camera;
    /**
     * reusable color for sky samples
     */
    final private ColorRGBA sample = new ColorRGBA();
    /**
     * background color used for the current table, or null if none
     */
    private ColorRGBA tableBackground;
    /**
     * exposure used for the current table
     */
    private float tableExposure = Float.NaN;
    /**
     * number of kilometers per world unit
     */
    private float worldScale = defaultWorldScale;
    /**
     * reusable matrix for the inverse view-projection
     */
    final private Matrix4f inverseVp = new Matrix4f();
    /**
     * sky control that provides the sun direction, exposure, and background
     * (not null)
     */
    final private SkyControl skyControl;
    /**
     * tabulated horizon colors, by angle from the sun's azimuth
     */
    final private Vector3f[] horizonColors = new Vector3f[numHorizonSamples];
    /**
     * reusable vector for the sun direction
     */
    final private Vector3f sunDirection = new Vector3f();
    /**
     * horizontal unit vector toward the sun's azimuth
     */
    final private Vector3f sunHorizontal = new Vector3f(1f, 0f, 0f);
    /**
     * sun direction used for the current table
     */
    final private Vector3f tableSun = new Vector3f();
    // *************************************************************************
    // constructors

    /**
     * Instantiate a filter that tracks the specified SkyControl.
     *
     * @param skyControl the source of the sun direction, exposure, and
     * background color (not null, alias created)
     */
    public AerialPerspectiveFilter(SkyControl skyControl) {
        super("AerialPerspectiveFilter");
        Validate.nonNull(skyControl, "sky control");
        this.skyControl = skyControl;
        for (int i = 0; i < numHorizonSamples; ++i) {
            horizonColors[i] = new Vector3f();
        }
    }
    // *************************************************************************
    // new methods exposed

    /**
     * Read the scale of the world.
     *
     * @return the number of kilometers per world unit (&gt;0)
     */
    public float getWorldScale() {
        assert worldScale > 0f : worldScale;
        return worldScale;
    }

    /**
     * Alter the scale of the world. Larger values make the haze denser; scenes
     * that are small in world units can use them to exaggerate the effect.
     *
     * @param kmPerUnit the desired number of kilometers per world unit (&gt;0,
     * default=0.001)
     */
    public void setWorldScale(float kmPerUnit) {
        Validate.positive(kmPerUnit, "km per unit");
        this.worldScale = kmPerUnit;
    }
    // *************************************************************************
    // Filter methods

    /**
     * Access the filter's material.
     *
     * @return the pre-existing instance, or null before initialization
     */
    @Override
    protected Material getMaterial() {
        return material;
    }

    /**
     * Initialize the filter.
     *
     * @param assetManager for loading assets (not null)
     * @param renderManager the render manager (not null)
     * @param viewPort the view port to be filtered (not null)
     * @param width the width of the filtered image (in pixels)
     * @param height the height of the filtered image (in pixels)
     */
    @Override
    protected void initFilter(AssetManager assetManager,
            RenderManager renderManager, ViewPort viewPort, int width,
            int height) {
        this.material = new Material(assetManager, matDefsPath);
        this.camera = viewPort.getCamera();
    }

    /**
     * Test whether the filter needs a depth texture.
     *
     * @return true
     */
    @Override
    protected boolean isRequiresDepthTexture() {
        return true;
    }

    /**
     * Update the material's parameters before each frame.
     *
     * @param tpf the time interval between frames (in seconds, &ge;0)
     */
    @Override
    protected void preFrame(float tpf) {
        if (material == null || camera == null) {
            return;
        }

        Vector3f location = camera.getLocation();
        float altitude = location.y * worldScale;
        if (!(altitude >= 0f)) { // also catches NaN
            altitude = 0f;
        } else if (altitude > maxAltitude) {
            altitude = maxAltitude;
        }
        camera.getViewProjectionMatrix().invert(inverseVp);
        material.setVector3("CameraPosition", location);
        material.setMatrix4("InverseViewProjection", inverseVp);
        material.setFloat("ObserverAltitude", altitude);
        /*
         * Until the Atmosphere lookup tables are ready, pass the scene
         * through unchanged (zero path length means full transmittance)
         * rather than wait for them on the render thread.
         */
        Atmosphere.precompute();
        if (!Atmosphere.isPrecomputed()) {
            material.setFloat("WorldScale", 0f);
            return;
        }

        skyControl.getSunAndStars().sunDirection(sunDirection);
        float exposure = skyControl.getSkyExposure();
        ColorRGBA background = skyControl.getUpdater().getBackgroundColor();
        if (background == null) {
            background = new ColorRGBA(0f, 0f, 0f, 1f);
        }
        boolean stale = exposure != tableExposure
                || !background.equals(tableBackground)
                || sunDirection.distanceSquared(tableSun) > 1e-8f;
        if (stale) {
            updateHorizonColors(exposure, background);
        }

        material.setParam(
                "HorizonColors", VarType.Vector3Array, horizonColors);
        material.setVector3("SunHorizontal", sunHorizontal);
        material.setFloat("WorldScale", worldScale);
    }
    // *************************************************************************
    // private methods

    /**
     * Recalculate the horizon colors from the physical sky model, raised to
     * SkyControl's night floor where the background exceeds the average
     * physical horizon.
     *
     * @param exposure the sky's exposure for tone mapping (&gt;0)
     * @param background SkyControl's background color (not null, unaffected)
     */
    private void updateHorizonColors(float exposure, ColorRGBA background) {
        tableSun.set(sunDirection);
        this.tableExposure = exposure;
        this.tableBackground = background.clone();

        float sx = sunDirection.x;
        float sz = sunDirection.z;
        float length = FastMath.sqrt(sx * sx + sz * sz);
        if (length > 1e-4f) {
            sunHorizontal.set(sx / length, 0f, sz / length);
        } else { // sun at the zenith or nadir: any azimuth will do
            sunHorizontal.set(1f, 0f, 0f);
        }

        // SkyControl computes its horizon color for an observer at sea level.
        float altitude = 0f;
        ColorRGBA average = Atmosphere.horizonColor(
                sunDirection, altitude, exposure, null);
        float floorR = (background.r > average.r) ? background.r : 0f;
        float floorG = (background.g > average.g) ? background.g : 0f;
        float floorB = (background.b > average.b) ? background.b : 0f;

        float cosElevation = FastMath.cos(Atmosphere.horizonElevation);
        float sinElevation = FastMath.sin(Atmosphere.horizonElevation);
        Vector3f direction = new Vector3f();
        for (int i = 0; i < numHorizonSamples; ++i) {
            // angle from the sun's azimuth, rotating from +X toward +Z
            float angle = FastMath.PI * i / (numHorizonSamples - 1);
            float cos = FastMath.cos(angle);
            float sin = FastMath.sin(angle);
            float hx = cos * sunHorizontal.x - sin * sunHorizontal.z;
            float hz = sin * sunHorizontal.x + cos * sunHorizontal.z;
            direction.set(cosElevation * hx, sinElevation, cosElevation * hz);
            Atmosphere.skyColor(
                    direction, sunDirection, altitude, exposure, sample);
            horizonColors[i].set(Math.max(sample.r, floorR),
                    Math.max(sample.g, floorG), Math.max(sample.b, floorB));
        }
    }
}
