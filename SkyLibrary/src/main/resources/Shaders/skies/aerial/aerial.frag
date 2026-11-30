/*
 Copyright (c) 2026 Stephen Gold

 Redistribution and use in source and binary forms, with or without
 modification, are permitted provided that the following conditions are met:
    * Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
    * Redistributions in binary form must reproduce the above copyright
      notice, this list of conditions and the following disclaimer in the
      documentation and/or other materials provided with the distribution.
    * Neither the name of the copyright holder nor the names of its contributors
      may be used to endorse or promote products derived from this software
      without specific prior written permission.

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

/*
 * Fragment shader for AerialPerspectiveFilter.
 *
 * Pixels at the far plane (the sky) pass through unchanged. For other pixels,
 * the world position is reconstructed from the depth buffer, and the scene
 * color is blended toward the color of the sky at the horizon in the same
 * direction, weighted by the transmittance of the air in between:
 *   result = mix(horizon, scene, transmit)   (per channel)
 * Along a path near the ground, the light scattered in is approximately
 * (1 - transmit) times the horizon sky, so very distant objects fade exactly
 * into the sky. Blending in the frame buffer's own color space makes the
 * result independent of gamma correction.
 *
 * The horizon colors are tabulated by the angle between the view azimuth and
 * the sun azimuth, from 0 (toward the sun) to pi (away from it).
 */

#import "Common/ShaderLib/GLSLCompat.glsllib"
#import "Common/ShaderLib/MultiSample.glsllib"
#import "Shaders/skies/atmosphere.glsllib"

// must match AerialPerspectiveFilter.numHorizonSamples
#define NUM_HORIZON_SAMPLES 24

uniform COLORTEXTURE m_Texture;
uniform DEPTHTEXTURE m_DepthTexture;
varying vec2 texCoord;

uniform vec3 m_CameraPosition;
uniform vec3 m_HorizonColors[NUM_HORIZON_SAMPLES];
uniform mat4 m_InverseViewProjection;
uniform float m_ObserverAltitude;
uniform vec3 m_SunHorizontal;
uniform float m_WorldScale;

void main() {
        vec4 scene = getColor(m_Texture, texCoord);
        float depth = getDepth(m_DepthTexture, texCoord).r;
        if (depth >= 1.0) {
                gl_FragColor = scene;
                return;
        }

        vec4 ndc = vec4(2.0 * texCoord - 1.0, 2.0 * depth - 1.0, 1.0);
        vec4 world = m_InverseViewProjection * ndc;
        vec3 offset = world.xyz / world.w - m_CameraPosition;
        float len = length(offset);
        if (len <= 0.0) {
                gl_FragColor = scene;
                return;
        }
        vec3 d = offset / len;
        vec3 transmit = atmSegmentTransmittance(
                d, len * m_WorldScale, m_ObserverAltitude);

        // Look up the horizon color, interpolating linearly in angle.
        float hLen = length(d.xz);
        float cosAngle = (hLen > 1e-4)
                ? dot(d.xz / hLen, m_SunHorizontal.xz) : 0.0;
        float angle = acos(clamp(cosAngle, -1.0, 1.0));
        float x = angle / ATM_PI * float(NUM_HORIZON_SAMPLES - 1);
        vec3 horizon = vec3(0.0);
        for (int i = 0; i < NUM_HORIZON_SAMPLES; ++i) {
                float weight = max(0.0, 1.0 - abs(x - float(i)));
                horizon += weight * m_HorizonColors[i];
        }

        gl_FragColor = vec4(mix(horizon, scene.rgb, transmit), scene.a);
}
