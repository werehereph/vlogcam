package com.vlogcam.app

import android.content.Context
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram

/**
 * "Beauty" filter for the saved video: smooths skin-coloured areas (edge-preserving blur)
 * and adds a light glow. strength is 0..1.
 */
@OptIn(UnstableApi::class)
class BeautyEffect(private val strength: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        BeautyShaderProgram(strength, useHdr)
}

@OptIn(UnstableApi::class)
private class BeautyShaderProgram(private val strength: Float, useHdr: Boolean) :
    BaseGlShaderProgram(useHdr, 1) {

    private val glProgram: GlProgram

    init {
        try {
            glProgram = GlProgram(VERTEX, FRAGMENT)
            glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
            )
            glProgram.setFloatsUniform("uTransformationMatrix", GlUtil.create4x4IdentityMatrix())
            glProgram.setFloatsUniform("uTexTransformationMatrix", GlUtil.create4x4IdentityMatrix())
            glProgram.setFloatUniform("uStrength", strength)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        try {
            glProgram.setFloatsUniform("uTexelSize", floatArrayOf(1f / inputWidth, 1f / inputHeight))
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e)
        }
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        } catch (e: Exception) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { glProgram.delete() } catch (e: Exception) { throw VideoFrameProcessingException(e) }
    }

    private companion object {
        const val VERTEX = """
attribute vec4 aFramePosition;
uniform mat4 uTransformationMatrix;
uniform mat4 uTexTransformationMatrix;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = uTransformationMatrix * aFramePosition;
  vec4 texturePosition = vec4(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5, 0.0, 1.0);
  vTexSamplingCoord = (uTexTransformationMatrix * texturePosition).xy;
}
"""

        const val FRAGMENT = """
precision highp float;
uniform sampler2D uTexSampler;
uniform vec2 uTexelSize;
uniform float uStrength;
varying vec2 vTexSamplingCoord;

float skinMask(vec3 c) {
  float cb = 0.5 + (-0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b);
  float cr = 0.5 + (0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b);
  float mb = smoothstep(0.28, 0.33, cb) * (1.0 - smoothstep(0.49, 0.54, cb));
  float mr = smoothstep(0.50, 0.54, cr) * (1.0 - smoothstep(0.68, 0.73, cr));
  return mb * mr;
}

void main() {
  vec4 center = texture2D(uTexSampler, vTexSamplingCoord);
  float mask = skinMask(center.rgb);
  vec3 outColor = center.rgb;
  if (mask > 0.01) {
    vec3 sum = center.rgb;
    float wsum = 1.0;
    for (int i = 0; i < 8; i++) {
      float a = float(i) * 0.785398;
      vec2 dir = vec2(cos(a), sin(a));
      for (int r = 1; r <= 2; r++) {
        vec2 off = dir * uTexelSize * (2.0 * float(r));
        vec3 s = texture2D(uTexSampler, vTexSamplingCoord + off).rgb;
        float d = s.g - center.g;
        float w = exp(-(d * d) / 0.012);
        sum += s * w;
        wsum += w;
      }
    }
    vec3 smoothed = sum / wsum;
    outColor = mix(center.rgb, smoothed, mask * uStrength);
    outColor = outColor * (1.0 + 0.07 * uStrength * mask) + vec3(0.015 * uStrength * mask);
  }
  gl_FragColor = vec4(clamp(outColor, 0.0, 1.0), center.a);
}
"""
    }
}
