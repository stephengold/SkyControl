/*
 Copyright (c) 2013-2024, Stephen Gold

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
import com.jme3.asset.AssetNotFoundException;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector2f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.texture.Texture;
import com.jme3.util.clone.Cloner;
import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;
import jme3utilities.Validate;
import jme3utilities.math.MyColor;
import jme3utilities.math.MyMath;
import jme3utilities.mesh.DomeMesh;

/**
 * Simple control to simulate a dynamic sky using assets and techniques derived
 * from
 * http://code.google.com/p/jmonkeyplatform-contributions/source/browse/trunk/SkyDome
 * <p>
 * While not astronomically accurate, the simulation approximates the motion of
 * the sun and moon as seen from Earth. The coordinate system is: +X=north
 * horizon, +Y=zenith (up), and +Z=east horizon. The sun crosses the meridian at
 * noon (12:00 hours).
 * <p>
 * The control is disabled at creation. When enabled, it attaches a "sky" node
 * to the controlled spatial, which must be a scene-graph node. For best
 * results, place the scene's main light, ambient light, and shadow
 * filters/renderers under simulation control by adding them to the Updater.
 * <p>
 * The "top" dome is oriented so that its rim is parallel to the horizon. The
 * top dome implements the sun, moon, clear sky color, and horizon haze. Object
 * 0 is the sun, and object 1 is the moon.
 * <p>
 * This control simulates up to six layers of clouds. The cloud density may be
 * adjusted by invoking setCloudiness(). The rate of cloud motion may be
 * adjusted by invoking setCloudsSpeed(). Flatten the clouds for best results;
 * this puts them on a translucent "clouds only" dome.
 * <p>
 * To simulate star motion, additional geometries are added: either 2 domes or a
 * cube.
 * <p>
 * For scenes with low horizons, an optional "bottom" dome can also be added.
 *
 * @author Stephen Gold sgold@sonic.net
 */
public class SkyControl extends SkyControlCore {
    // *************************************************************************
    // constants and loggers

    /**
     * light color and intensity for full moonlight: bluish gray
     */
    final private static ColorRGBA moonLight
            = new ColorRGBA(0.4f, 0.4f, 0.6f, Constants.alphaMax);
    /**
     * light color and intensity for moonless night: nearly black
     */
    final private static ColorRGBA starLight
            = new ColorRGBA(0.03f, 0.03f, 0.03f, Constants.alphaMax);
    /**
     * light color and intensity for full sunlight: yellowish white
     */
    final private static ColorRGBA sunLight
            = new ColorRGBA(0.8f, 0.8f, 0.75f, Constants.alphaMax);
    /**
     * color blended in around sunrise and sunset: ruddy orange
     */
    final private static ColorRGBA twilight
            = new ColorRGBA(0.6f, 0.3f, 0.15f, Constants.alphaMax);
    /**
     * extent of the twilight periods before sunrise and after sunset, expressed
     * as the sine of the sun's angle below the horizon (&le;1, &ge;0)
     */
    final private static float limitOfTwilight = 0.1f;
    /**
     * highest observer altitude supported by the Atmosphere model (in km)
     */
    final private static float maxObserverAltitude = 99.9f;
    /**
     * object index for the moon
     */
    final public static int moonIndex = 1;
    /**
     * object index for the sun
     */
    final public static int sunIndex = 0;
    /**
     * message logger for this class
     */
    final private static Logger logger
            = Logger.getLogger(SkyControl.class.getName());
    /**
     * light direction for starlight: don't make this perfectly vertical because
     * that might cause shadow map aliasing
     */
    final private static Vector3f starlightDirection
            = new Vector3f(1f, 9f, 1f).normalizeLocal();
    // *************************************************************************
    // fields

    /**
     * true if clouds modulate the main light, false for steady light (the
     * default)
     */
    private boolean cloudModulationFlag = false;
    /**
     * true to compute sunlight colors using the Atmosphere model, false to use
     * fixed colors and heuristics (the default)
     */
    private boolean physicalLightFlag = false;
    /**
     * true to render the clear sky using the Atmosphere model, false to use
     * the daytime clear-sky color (the default)
     */
    private boolean physicalSkyFlag = false;
    /**
     * true if the physical sky is being rendered in the current update:
     * enabled, with the Atmosphere lookup tables ready
     */
    private transient boolean physicalSkyActive = false;
    /**
     * base color of the daytime sky: pale blue
     */
    private ColorRGBA colorDay
            = new ColorRGBA(0.4f, 0.6f, 1f, Constants.alphaMax);
    /**
     * texture scale for moon images; larger value gives a larger moon
     * <p>
     * The default value (0.02) exaggerates the moon's size by a factor of 8.
     */
    private float moonScale = 0.02f;
    /**
     * texture scale for sun images; larger value would give a larger sun
     * <p>
     * The default value (0.08) exaggerates the sun's size by a factor of 8.
     */
    private float sunScale = 0.08f;
    /**
     * intensity of sunlight above the atmosphere, used only when physical
     * sunlight is enabled
     */
    private float sunIntensity = 0.85f;
    /**
     * observer's height above sea level, used for physical sunlight, the
     * physical sky, and aerial perspective (in km, &ge;0, &le;99.9)
     */
    private float observerAltitude = 0f;
    /**
     * off-screen renderer for the moon
     */
    private GlobeRenderer moonRenderer = null;
    /**
     * phase-of-the-moon preset (default is FULL)
     */
    private LunarPhase phase = LunarPhase.FULL;
    /**
     * orientations of the sun and stars relative to the observer
     */
    private SunAndStars sunAndStars = null;
    /**
     * lights, shadows, and viewports to update
     */
    private Updater updater = null;
    // *************************************************************************
    // constructors

    /**
     * No-argument constructor needed by SavableClassUtil.
     */
    protected SkyControl() {
        super();
    }

    /**
     * Instantiate a disabled control for no clouds, full moon, no cloud
     * modulation, no lights, no shadows, and no viewports. For a visible sky,
     * the control must be (1) added to a node of the scene graph and (2)
     * enabled.
     *
     * @param assetManager for loading textures and material definitions (not
     * null)
     * @param camera the application's camera (not null)
     * @param cloudFlattening the oblateness (ellipticity) of the dome with the
     * clouds: 0 &rarr; no flattening (hemisphere), 1 &rarr; maximum flattening
     * @param starsOption how stars are rendered (not null)
     * @param bottomDome true to create a material and geometry for the
     * hemisphere below the horizon, false to leave this region to background
     * color (if starsOption==TopDome) or stars (if starsOption!=TopDome)
     */
    public SkyControl(
            AssetManager assetManager, Camera camera, float cloudFlattening,
            StarsOption starsOption, boolean bottomDome) {
        super(assetManager, camera, cloudFlattening, starsOption, bottomDome);

        this.sunAndStars = new SunAndStars();
        this.updater = new Updater();
        setPhase(phase);
        setSunStyle("Textures/skies/suns/hazy-disc.png");

        assert !isEnabled();
    }
    // *************************************************************************
    // new methods exposed

    /**
     * Copy the daytime clear-sky color.
     *
     * @param storeResult storage for the result (modified if not null)
     * @return a new object
     */
    public ColorRGBA colorDay(ColorRGBA storeResult) {
        ColorRGBA result
                = (storeResult == null) ? new ColorRGBA() : storeResult;
        result.set(colorDay);

        return result;
    }

    /**
     * Test the cloud modulation flag.
     *
     * @return true if clouds modulate the main light, false otherwise
     */
    public boolean getCloudModulation() {
        return cloudModulationFlag;
    }

    /**
     * Test whether the clear sky is rendered using the Atmosphere model.
     *
     * @return true if physical, false if using the daytime clear-sky color
     */
    public boolean isPhysicalSky() {
        return physicalSkyFlag;
    }

    /**
     * Return the exposure used to tone map the physical sky.
     *
     * @return the exposure (&gt;0)
     */
    public float getSkyExposure() {
        float result = getTopMaterial().getSkyExposure();
        return result;
    }

    /**
     * Test whether sunlight colors are computed using the Atmosphere model.
     *
     * @return true if physical, false if using fixed colors and heuristics
     */
    public boolean isPhysicalSunlight() {
        return physicalLightFlag;
    }

    /**
     * Return the intensity of sunlight above the atmosphere.
     * Only used when physical sunlight is enabled.
     *
     * @return the intensity (&ge;0)
     */
    public float getSunIntensity() {
        assert sunIntensity >= 0f : sunIntensity;
        return sunIntensity;
    }

    /**
     * Return the observer's height above sea level.
     *
     * @return the altitude (in km, &ge;0, &le;99.9)
     */
    public float getObserverAltitude() {
        assert observerAltitude >= 0f : observerAltitude;
        return observerAltitude;
    }

    /**
     * Return the phase-of-the-moon preset.
     *
     * @return preset value (may be null)
     */
    public LunarPhase getPhase() {
        return phase;
    }

    /**
     * Access the orientations of the sun and stars.
     *
     * @return the pre-existing instance (not null)
     */
    public SunAndStars getSunAndStars() {
        assert sunAndStars != null;
        return sunAndStars;
    }

    /**
     * Access the updater.
     *
     * @return the pre-existing instance
     */
    public Updater getUpdater() {
        assert updater != null;
        return updater;
    }

    /**
     * Calculate the angular diameter of the moon.
     *
     * @return diameter (in radians, &lt;Pi, &gt;0)
     */
    public float lunarDiameter() {
        float result = moonScale * FastMath.HALF_PI / Constants.uvScale;

        assert result > 0f : result;
        assert result < FastMath.PI : result;
        return result;
    }

    /**
     * Calculate the direction to the center of the moon.
     *
     * @param storeResult storage for the result (modified if not null)
     * @return a unit vector in world (horizontal) coordinates (either
     * storeResult or a new vector)
     */
    public Vector3f moonDirection(Vector3f storeResult) {
        float solarLongitude = sunAndStars.getSolarLongitude();
        float celestialLongitude = solarLongitude + longitudeDifference;
        celestialLongitude = MyMath.modulo(celestialLongitude, FastMath.TWO_PI);
        Vector3f result = sunAndStars.convertToWorld(
                lunarLatitude, celestialLongitude, storeResult);

        return result;
    }

    /**
     * Alter the cloud modulation flag.
     *
     * @param newValue true for clouds to modulate the main light, false for a
     * steady main light
     */
    public void setCloudModulation(boolean newValue) {
        this.cloudModulationFlag = newValue;
    }

    /**
     * Enable or disable the physical sky. When enabled, the clear sky is
     * rendered by simulating single scattering of sunlight in Earth's
     * atmosphere, and the colors of the horizon haze, the bottom dome, the
     * viewport backgrounds, and (at twilight) the clouds are derived from the
     * sky near the horizon. The horizon haze is confined closer to the horizon.
     * <p>
     * Enabling it starts computing the Atmosphere lookup tables on a
     * background thread, if necessary. Until they're ready (a fraction of a
     * second), the daytime clear-sky color continues to be used.
     *
     * @param newValue true for a physical sky, false for the daytime clear-sky
     * color (default=false)
     */
    public void setPhysicalSky(boolean newValue) {
        this.physicalSkyFlag = newValue;
        if (newValue) {
            Atmosphere.precompute();
        }
    }

    /**
     * Enable or disable physical sunlight. When enabled, the colors of the
     * main light, the sun's disc, and the clouds (by day) are computed from
     * the atmospheric transmittance along the path to the sun. The clear-sky
     * color and the horizon haze are unaffected.
     *
     * @param newValue true for physical sunlight, false for fixed colors and
     * heuristics (default=false)
     */
    public void setPhysicalSunlight(boolean newValue) {
        this.physicalLightFlag = newValue;
    }

    /**
     * Alter the exposure used to tone map the physical sky. Larger values
     * brighten the sky.
     *
     * @param newExposure the desired exposure (&gt;0, default=2)
     */
    public void setSkyExposure(float newExposure) {
        getTopMaterial().setSkyExposure(newExposure);
    }

    /**
     * Alter the intensity of sunlight above the atmosphere, which is used only
     * when physical sunlight is enabled.
     *
     * @param newIntensity the desired intensity (&ge;0, default=0.85)
     */
    public void setSunIntensity(float newIntensity) {
        Validate.nonNegative(newIntensity, "intensity");
        this.sunIntensity = newIntensity;
    }

    /**
     * Alter the observer's height above sea level, which is used for physical
     * sunlight, the physical sky, and the AerialPerspectiveFilter.
     *
     * @param newAltitude the desired altitude (in km, &ge;0, &le;99.9,
     * default=0)
     */
    public void setObserverAltitude(float newAltitude) {
        Validate.inRange(
                newAltitude, "observer altitude", 0f, maxObserverAltitude);
        this.observerAltitude = newAltitude;
    }

    /**
     * Alter the daytime clear-sky color.
     *
     * @param newColor the desired color (not null, unaffected,
     * default=(0.4,0.6,1))
     */
    public void setColorDay(ColorRGBA newColor) {
        colorDay.set(newColor);
    }

    /**
     * Alter the angular diameter of the moon.
     *
     * @param newDiameter (in radians, &lt;Pi, &gt;0)
     */
    public void setLunarDiameter(float newDiameter) {
        if (!(newDiameter > 0f && newDiameter < FastMath.PI)) {
            logger.log(Level.SEVERE, "diameter={0}", newDiameter);
            throw new IllegalArgumentException(
                    "diameter should be between 0 and Pi");
        }

        moonScale = newDiameter * Constants.uvScale / FastMath.HALF_PI;
    }

    /**
     * Specify a globe renderer for the moon.
     *
     * @param newRenderer (not null)
     */
    public void setMoonRenderer(GlobeRenderer newRenderer) {
        Validate.nonNull(newRenderer, "renderer");

        if (moonRenderer != null) {
            boolean enabledFlag = moonRenderer.isEnabled();
            newRenderer.setEnabled(enabledFlag);
        }
        this.moonRenderer = newRenderer;

        if (moonRenderer.isEnabled()) {
            Texture dynamicTexture = moonRenderer.getTexture();
            SkyMaterial topMaterial = getTopMaterial();
            topMaterial.addObject(moonIndex, dynamicTexture);
        }
    }

    /**
     * Alter the phase of the moon to a pre-set value.
     *
     * @param newPreset (or null to hide the moon)
     */
    final public void setPhase(LunarPhase newPreset) {
        if (newPreset == LunarPhase.CUSTOM) {
            setPhase(longitudeDifference, lunarLatitude);
            return;
        }

        if (moonRenderer != null) {
            moonRenderer.setEnabled(false);
        }
        this.phase = newPreset;
        if (newPreset != null) {
            this.longitudeDifference = newPreset.longitudeDifference();
            SkyMaterial topMaterial = getTopMaterial();

            String assetPath = newPreset.imagePath("");
            try {
                topMaterial.addObject(moonIndex, assetPath);
            } catch (AssetNotFoundException exception) {
                assetPath = newPreset.imagePath("-nonviral");
                topMaterial.addObject(moonIndex, assetPath);
            }
        }
    }

    /**
     * Customize the phase of the moon for off-screen rendering.
     *
     * @param longitudeDifference radians east of the sun (&le;2*Pi, &ge;0)
     * @param lunarLatitude radians north of the ecliptic (&le;Pi/2, &ge;-Pi/2)
     */
    public void setPhase(float longitudeDifference, float lunarLatitude) {
        Validate.inRange(longitudeDifference, "longitude difference",
                0f, FastMath.TWO_PI);
        Validate.inRange(lunarLatitude, "lunar latitude",
                -FastMath.HALF_PI, FastMath.HALF_PI);
        if (moonRenderer == null) {
            throw new IllegalStateException("moon renderer not yet added");
        }

        moonRenderer.setEnabled(true);
        this.phase = LunarPhase.CUSTOM;
        this.longitudeDifference = longitudeDifference;
        this.lunarLatitude = lunarLatitude;

        Texture dynamicTexture = moonRenderer.getTexture();
        SkyMaterial topMaterial = getTopMaterial();
        topMaterial.addObject(moonIndex, dynamicTexture);
    }

    /**
     * Alter the angular diameter of the sun.
     *
     * @param newDiameter (in radians, &lt;Pi, &gt;0)
     */
    public void setSolarDiameter(float newDiameter) {
        if (!(newDiameter > 0f && newDiameter < FastMath.PI)) {
            logger.log(Level.SEVERE, "diameter={0}", newDiameter);
            throw new IllegalArgumentException(
                    "diameter should be between 0 and Pi");
        }

        this.sunScale = newDiameter * Constants.uvScale
                / (Constants.discDiameter * FastMath.HALF_PI);
    }

    /**
     * Alter the sun's color map.
     *
     * @param assetPath to new color map (not null)
     */
    final public void setSunStyle(String assetPath) {
        Validate.nonNull(assetPath, "path");

        SkyMaterial topMaterial = getTopMaterial();
        topMaterial.addObject(sunIndex, assetPath);
    }

    /**
     * Calculate the angular diameter of the sun.
     *
     * @return diameter (in radians, &lt;Pi, &gt;0)
     */
    public float solarDiameter() {
        float result = moonScale * Constants.discDiameter * FastMath.HALF_PI
                / Constants.uvScale;

        assert result > 0f : result;
        assert result < FastMath.PI : result;
        return result;
    }
    // *************************************************************************
    // SkyControlCore methods

    /**
     * Create a shallow copy of this control.
     *
     * @return a new control, equivalent to this one
     * @throws CloneNotSupportedException if superclass isn't cloneable
     */
    @Override
    public SkyControl clone() throws CloneNotSupportedException {
        SkyControl clone = (SkyControl) super.clone();
        return clone;
    }

    /**
     * Convert this shallow-cloned control into a deep-cloned one, using the
     * specified cloner and original to resolve copied fields.
     *
     * @param cloner the cloner currently cloning this control
     * @param original the control from which this control was shallow-cloned
     */
    @Override
    public void cloneFields(Cloner cloner, Object original) {
        super.cloneFields(cloner, original);

        this.colorDay = cloner.clone(colorDay);
        this.moonRenderer = cloner.clone(moonRenderer);
        this.sunAndStars = cloner.clone(sunAndStars);
        this.updater = cloner.clone(updater);
    }

    /**
     * Callback to update this control prior to rendering.
     *
     * @param tpf time interval between frames (in seconds, &ge;0)
     */
    @Override
    public void controlUpdate(float tpf) {
        super.controlUpdate(tpf);
        updateAll();
    }

    /**
     * De-serialize this instance, for example when loading from a J3O file.
     *
     * @param importer (not null)
     * @throws IOException from importer
     */
    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        InputCapsule ic = importer.getCapsule(this);

        this.cloudModulationFlag = ic.readBoolean("cloudModulationFlag", false);
        this.physicalLightFlag = ic.readBoolean("physicalSunlightFlag", false);
        this.physicalSkyFlag = ic.readBoolean("physicalSkyFlag", false);
        this.colorDay = (ColorRGBA) ic.readSavable(
                "colorDay", new ColorRGBA(0.4f, 0.6f, 1f, Constants.alphaMax));
        this.moonScale = ic.readFloat("moonScale", 0.02f);
        this.sunScale = ic.readFloat("sunScale", 0.08f);
        this.sunIntensity = ic.readFloat("sunIntensity", 0.85f);
        this.observerAltitude = ic.readFloat("observerAltitude", 0f);
        // moon renderer not serialized
        this.phase = ic.readEnum("phase", LunarPhase.class, LunarPhase.FULL);
        this.sunAndStars = (SunAndStars) ic.readSavable("sunAndStars", null);
        this.updater = (Updater) ic.readSavable("updater", null);
    }

    /**
     * Serialize this instance, for example when saving to a J3O file.
     *
     * @param exporter (not null)
     * @throws IOException from exporter
     */
    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        OutputCapsule oc = exporter.getCapsule(this);

        oc.write(cloudModulationFlag, "cloudModulationFlag", false);
        oc.write(physicalLightFlag, "physicalSunlightFlag", false);
        oc.write(physicalSkyFlag, "physicalSkyFlag", false);
        oc.write(colorDay, "colorDay",
                new ColorRGBA(0.4f, 0.6f, 1f, Constants.alphaMax));
        oc.write(moonScale, "moonScale", 0.02f);
        oc.write(sunScale, "sunScale", 0.08f);
        oc.write(sunIntensity, "sunIntensity", 0.85f);
        oc.write(observerAltitude, "observerAltitude", 0f);
        // moon renderer not serialized
        oc.write(phase, "phase", LunarPhase.FULL);
        oc.write(sunAndStars, "sunAndStars", null);
        oc.write(updater, "updater", null);
    }
    // *************************************************************************
    // private methods

    /**
     * Compute the clockwise (left-handed) rotation of the moon's texture
     * relative to the sky's texture.
     *
     * @param longitude the moon's celestial longitude (in radians east of the
     * March equinox)
     * @param uvCenter texture coordinates of the moon's center (not null)
     * @return new unit vector with its x-component equal to the cosine of the
     * rotation angle and its y-component equal to the sine of the rotation
     * angle
     */
    private Vector2f lunarRotation(float longitude, Vector2f uvCenter) {
        assert uvCenter != null;
        /*
         * Compute UV coordinates for 0.01 radians north of the center
         * of the moon.
         */
        DomeMesh topMesh = getTopMesh();
        float latitude = lunarLatitude + 0.01f;
        if (latitude <= FastMath.HALF_PI) {
            Vector3f north
                    = sunAndStars.convertToWorld(latitude, longitude, null);
            Vector2f uvNorth = topMesh.directionUV(north);
            if (uvNorth != null) {
                Vector2f offset = uvNorth.subtract(uvCenter);
                assert offset.length() > 0f : offset;
                Vector2f result = offset.normalize();
                return result;
            }
        }
        /*
         * Compute UV coordinates for 0.01 radians south of the center
         * of the moon.
         */
        latitude = lunarLatitude - 0.01f;
        assert latitude >= -FastMath.HALF_PI : lunarLatitude;
        Vector3f south = sunAndStars.convertToWorld(latitude, longitude, null);
        Vector2f uvSouth = topMesh.directionUV(south);
        if (uvSouth != null) {
            Vector2f offset = uvCenter.subtract(uvSouth);
            assert offset.length() > 0f : offset;
            Vector2f result = offset.normalize();
            return result;
        }
        assert false : south;
        return null;
    }

    /**
     * Update astronomical objects, sky color, lighting, and stars.
     */
    private void updateAll() {
        /*
         * Daytime sky color is phased in during the twilight periods
         * before sunrise and after sunset. Update the sky material's
         * clear color accordingly.
         */
        Vector3f sunDirection = updateSun();
        ColorRGBA clearColor = colorDay.clone();
        clearColor.a = FastMath.saturate(1f + sunDirection.y / limitOfTwilight);
        SkyMaterial topMaterial = getTopMaterial();
        topMaterial.setClearColor(clearColor);
        /*
         * Render the physical sky only once its lookup tables are ready,
         * so the render thread never waits for them. A de-serialized control
         * may not have started computing them yet.
         */
        this.physicalSkyActive = false;
        if (physicalSkyFlag) {
            Atmosphere.precompute();
            this.physicalSkyActive = Atmosphere.isPrecomputed();
        }
        if (physicalSkyActive) {
            topMaterial.setSunDirection(sunDirection);
            topMaterial.setObserverAltitude(observerAltitude);
        } else if (topMaterial.isPhysicalSky()) {
            topMaterial.removeSunDirection();
        }

        Vector3f moonDirection = updateMoon();
        updateLighting(sunDirection, moonDirection);

        Node starsNode = getStarsNode();
        if (starsNode != null) {
            sunAndStars.orientEquatorialSky(starsNode, false);
        }
    }

    /**
     * Update background colors, cloud colors, haze color, sun color, lights,
     * and shadows.
     *
     * @param sunDirection world direction to the sun (length=1)
     * @param moonDirection world direction to the moon (length=1 or null)
     */
    private void updateLighting(Vector3f sunDirection, Vector3f moonDirection) {
        assert sunDirection != null;
        assert sunDirection.isUnitVector() : sunDirection;
        if (moonDirection != null) {
            assert moonDirection.isUnitVector() : moonDirection;
        }

        float sineSolarAltitude = sunDirection.y;
        float sineLunarAltitude
                = (moonDirection == null) ? -1f : moonDirection.y;
        ColorRGBA sunTransmit = null;
        if (physicalLightFlag) {
            sunTransmit = Atmosphere.transmittance(
                    sineSolarAltitude, observerAltitude, null);
        }
        updateObjectColors(sineSolarAltitude, sineLunarAltitude, sunTransmit);

        boolean moonUp = sineLunarAltitude >= 0f;
        boolean sunUp = sineSolarAltitude >= 0f;
        float moonWeight = getMoonIllumination();
        boolean moonLit = moonUp && moonWeight > 0f;
        ColorRGBA nightBlend = moonLit
                ? MyColor.interpolateLinear(moonWeight, starLight, moonLight)
                : starLight;

        // Determine the world direction to the main light source.
        Vector3f mainDirection;
        ColorRGBA sunlight = null; // physical sunlight below the atmosphere
        ColorRGBA direct = null; // physical main light, before clouds
        if (physicalLightFlag) {
            /*
             * The main light comes from whichever of the sun and the moon
             * is brighter after passing through the atmosphere,
             * so it varies continuously at sunrise and sunset.
             */
            sunlight = sunTransmit.mult(sunIntensity);
            ColorRGBA moonlight = moonLit ? PhysicalLight.attenuate(
                    nightBlend, sineLunarAltitude, observerAltitude)
                    : starLight;
            moonlight = PhysicalLight.max(moonlight, starLight);
            if (PhysicalLight.brightness(sunlight)
                    >= PhysicalLight.brightness(moonlight)) {
                mainDirection = sunDirection;
                direct = sunlight;
            } else {
                mainDirection = moonLit ? moonDirection : starlightDirection;
                direct = moonlight;
            }
        } else if (sunUp) {
            mainDirection = sunDirection;
        } else if (moonUp && moonWeight > 0f) {
            assert moonDirection != null;
            mainDirection = moonDirection;
        } else {
            mainDirection = starlightDirection;
        }
        assert mainDirection.isUnitVector() : mainDirection;
        assert mainDirection.y >= 0f : mainDirection;
        /*
         * Determine the base color (applied to horizon haze, bottom dome, and
         * viewport backgrounds) using the sun's altitude:
         *  + sunlight when ssa >= 0.25,
         *  + twilight when ssa = 0,
         *  + blend of moonlight and starlight when ssa <= -0.04,
         * with linearly interpolated transitions.
         */
        float nightWeight = sunUp
                ? 0f : FastMath.saturate(-sineSolarAltitude / 0.04f);
        ColorRGBA baseColor;
        if (sunUp) {
            float dayWeight = FastMath.saturate(sineSolarAltitude / 0.25f);
            baseColor = MyColor.interpolateLinear(
                    dayWeight, twilight, sunLight);
        } else {
            baseColor = MyColor.interpolateLinear(
                    nightWeight, twilight, nightBlend);
        }
        ColorRGBA skyBase = updateSkyBase(
                sunDirection, baseColor, nightBlend.mult(nightWeight));

        ColorRGBA cloudsColor;
        if (physicalLightFlag) {
            /*
             * Clouds are lit by the sky and by direct sunlight, which vary
             * continuously, so use their brightness as is.
             */
            cloudsColor = PhysicalLight.cloudsBase(skyBase, sunlight);
            applyCloudsColor(cloudsColor);
        } else {
            cloudsColor = updateCloudsColor(skyBase, sunUp, moonUp);
        }

        // Determine what fraction of the main light passes through the clouds.
        float transmit = 1f;
        if (cloudModulationFlag && mainDirection != starlightDirection) {
            transmit = cloudTransmission(mainDirection);
        }

        // Determine the color and intensity of the main light.
        ColorRGBA main;
        if (physicalLightFlag) {
            // The physical main light is modulated by clouds.
            main = direct.mult(transmit);
            main.a = Constants.alphaMax;
            main.clamp(); // so that slack (below) remains non-negative
        } else if (sunUp) {
            /*
             * By day, the main light has the base color, modulated by
             * clouds and the cube root of the sine of the sun's altitude.
             */
            float sunFactor = transmit * MyMath.cubeRoot(sineSolarAltitude);
            main = baseColor.mult(sunFactor);

        } else if (moonUp) {
            /*
             * By night, the main light is a blend of moonlight and starlight,
             * with the moon's portion modulated by clouds and the moon's phase.
             */
            float moonFactor = transmit * moonWeight;
            main = MyColor.interpolateLinear(moonFactor, starLight, moonLight);

        } else {
            main = starLight.clone();
        }
        /*
         * The ambient light color is based on the clouds color;
         * its intensity is modulated by the "slack" left by
         * strongest component of the main light.
         */
        float slack = 1f - MyMath.max(main.r, main.g, main.b);
        assert slack >= 0f : slack;
        ColorRGBA ambient = cloudsColor.mult(slack);
        /*
         * Compute the recommended shadow intensity as the fraction of
         * the total directional light.
         */
        float mainAmount = main.r + main.g + main.b;
        float ambientAmount = ambient.r + ambient.g + ambient.b;
        float totalAmount = mainAmount + ambientAmount;
        assert totalAmount > 0f : totalAmount;
        float shadowIntensity = FastMath.saturate(mainAmount / totalAmount);

        // Determine the recommended bloom intensity using the sun's altitude.
        float bloomIntensity = 6f * sineSolarAltitude;
        bloomIntensity = FastMath.clamp(bloomIntensity, 0f, 1.7f);

        updater.update(ambient, skyBase, main, bloomIntensity,
                shadowIntensity, mainDirection);
    }

    /**
     * Update the moon's position and size.
     *
     * @return world direction to the moon (new unit vector) or null if the moon
     * is hidden
     */
    private Vector3f updateMoon() {
        if (phase == null) {
            SkyMaterial topMaterial = getTopMaterial();
            topMaterial.hideObject(moonIndex);
            return null;
        }
        if (phase == LunarPhase.CUSTOM) {
            assert moonRenderer != null;
            float intensity;
            intensity = 2f + FastMath.abs(longitudeDifference - FastMath.PI);
            moonRenderer.setLightIntensity(intensity);
            moonRenderer.setPhase(longitudeDifference, lunarLatitude);
        }

        // Compute the UV coordinates of the center of the moon.
        float solarLongitude = sunAndStars.getSolarLongitude();
        float celestialLongitude = solarLongitude + longitudeDifference;
        celestialLongitude = MyMath.modulo(celestialLongitude, FastMath.TWO_PI);
        Vector3f worldDirection = sunAndStars.convertToWorld(
                lunarLatitude, celestialLongitude, null);
        DomeMesh topMesh = getTopMesh();
        Vector2f uvCenter = topMesh.directionUV(worldDirection);

        SkyMaterial topMaterial = getTopMaterial();
        if (uvCenter != null) {
            Vector2f rotation = lunarRotation(celestialLongitude, uvCenter);
            // Reveal the object and update its texture transform.
            topMaterial.setObjectTransform(
                    moonIndex, uvCenter, moonScale, rotation);
        } else {
            topMaterial.hideObject(moonIndex);
        }

        return worldDirection;
    }

    /**
     * Update the colors of the sun and moon based on their altitudes.
     *
     * @param sineSolarAltitude (&le;1, &ge:-1)
     * @param sineLunarAltitude (&le;1, &ge:-1)
     * @param sunTransmit atmospheric transmittance toward the sun (unaffected)
     * or null to use heuristics for the sun's color
     */
    private void updateObjectColors(float sineSolarAltitude,
            float sineLunarAltitude, ColorRGBA sunTransmit) {
        assert sineSolarAltitude <= 1f : sineSolarAltitude;
        assert sineSolarAltitude >= -1f : sineSolarAltitude;
        assert sineLunarAltitude <= 1f : sineLunarAltitude;
        assert sineLunarAltitude >= -1f : sineLunarAltitude;

        // Update the sun's color.
        ColorRGBA sunColor;
        float green;
        float blue;
        if (sunTransmit != null) {
            sunColor = PhysicalLight.normalizeBrightest(sunTransmit);
        } else {
            green = FastMath.saturate(3f * sineSolarAltitude);
            blue = FastMath.saturate(sineSolarAltitude - 0.1f);
            sunColor = new ColorRGBA(1f, green, blue, Constants.alphaMax);
        }
        SkyMaterial topMaterial = getTopMaterial();
        topMaterial.setObjectColor(sunIndex, sunColor);
        topMaterial.setObjectGlow(sunIndex, sunColor);

        // Update the moon's color.
        green = FastMath.saturate(2f * sineLunarAltitude + 0.6f);
        blue = FastMath.saturate(5f * sineLunarAltitude + 0.1f);
        ColorRGBA moonColor
                = new ColorRGBA(1f, green, blue, Constants.alphaMax);
        topMaterial.setObjectColor(moonIndex, moonColor);
    }

    /**
     * Determine the color applied to the horizon haze, bottom dome, and
     * viewport backgrounds, and apply it to the haze and bottom dome.
     * <p>
     * With a physical sky, this color matches the sky near the horizon,
     * brightened at night by the moon and stars.
     *
     * @param sunDirection world direction to the sun (length=1)
     * @param baseColor the color to use without a physical sky (not null,
     * unaffected)
     * @param nightFloor the minimum color for a physical sky (not null,
     * unaffected)
     * @return the color (either baseColor or a new instance)
     */
    private ColorRGBA updateSkyBase(Vector3f sunDirection, ColorRGBA baseColor,
            ColorRGBA nightFloor) {
        SkyMaterial topMaterial = getTopMaterial();
        ColorRGBA result = baseColor;
        if (physicalSkyActive) {
            float exposure = topMaterial.getSkyExposure();
            result = Atmosphere.horizonColor(
                    sunDirection, observerAltitude, exposure, null);
            result.r = Math.max(result.r, nightFloor.r);
            result.g = Math.max(result.g, nightFloor.g);
            result.b = Math.max(result.b, nightFloor.b);
        }

        topMaterial.setHazeColor(result);
        Material bottomMaterial = getBottomMaterial();
        if (bottomMaterial != null) {
            bottomMaterial.setColor("Color", result.clone());
        }

        return result;
    }

    /**
     * Update the sun's position and size.
     *
     * @return world direction to the sun (new unit vector)
     */
    private Vector3f updateSun() {
        // Calculate the UV coordinates of the center of the sun.
        Vector3f worldDirection = sunAndStars.sunDirection(null);
        DomeMesh topMesh = getTopMesh();
        Vector2f uv = topMesh.directionUV(worldDirection);
        SkyMaterial topMaterial = getTopMaterial();
        if (uv == null) { // The sun is below the horizon, so hide it.
            topMaterial.hideObject(sunIndex);
        } else {
            topMaterial.setObjectTransform(sunIndex, uv, sunScale, null);
        }

        return worldDirection;
    }
}
