package dev.anilbeesetti.nextplayer.feature.player.screenshot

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
import androidx.media3.effect.PassthroughShaderProgram

/**
 * GPU [GlEffect] for Media3 `FrameExtractor` (`setExtractHdrFrames(true)`) that preserves the full
 * 0-10,000 nit HDR10/PQ dynamic range without Media3's built-in 1,000-nit HLG hard clipping.
 *
 * Inside Media3's HDR effects pipeline (`GL_RGBA16F`), linear optical BT.2020 values run from
 * `0.0` to `10.0` (`1.0 = 1,000 nits`, `4.0 = 4,000 nits`, `10.0 = 10,000 nits`). Media3's final
 * `FrameReadingGlShaderProgram` always applies `hlgOetf` into a normalized `[0, 1]` `GL_RGB10_A2`
 * target, which clips every highlight above 1,000 nits to flat white.
 *
 * This shader encodes the unclipped `0..10,000` nit optical signal into exact SMPTE ST.2084 PQ
 * `[0..1]`, then pre-applies `hlgEotf` so `hlgOetf(hlgEotf(pq)) == pq` passes through Media3's
 * `FrameReader` bit-intact as 10-bit PQ across the full 0-10,000 nit range.
 */
@OptIn(UnstableApi::class)
internal object PqEncodingGlEffect : GlEffect {

    override fun toGlShaderProgram(
        context: Context,
        useHdr: Boolean,
    ): GlShaderProgram = if (useHdr) {
        PqEncodingGlShaderProgram()
    } else {
        PassthroughShaderProgram()
    }
}

@OptIn(UnstableApi::class)
private class PqEncodingGlShaderProgram :
    BaseGlShaderProgram(
        /* useHighPrecisionColorComponents = */ true,
        /* texturePoolCapacity = */ 1,
    ) {

    private val glProgram: GlProgram = try {
        GlProgram(
            VERTEX_SHADER_ES3,
            FRAGMENT_SHADER_ES3,
        )
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }

    init {
        glProgram.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(
        inputWidth,
        inputHeight,
    )

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform(
                "uTexSampler",
                inputTexId,
                0,
            )
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(
                GLES20.GL_TRIANGLE_STRIP,
                0,
                4,
            )
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(
                e,
                presentationTimeUs,
            )
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private companion object {
        private const val VERTEX_SHADER_ES3 = """#version 300 es
in vec4 aFramePosition;
out vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(
      aFramePosition.x * 0.5 + 0.5,
      aFramePosition.y * 0.5 + 0.5
  );
}
"""

        private const val FRAGMENT_SHADER_ES3 = """#version 300 es
precision highp float;
uniform sampler2D uTexSampler;
in vec2 vTexSamplingCoord;
out vec4 outColor;

highp float pqOetfSingle(highp float linearVal) {
  const highp float m1 = 2610.0 / 16384.0;
  const highp float m2 = (2523.0 / 4096.0) * 128.0;
  const highp float c1 = 3424.0 / 4096.0;
  const highp float c2 = (2413.0 / 4096.0) * 32.0;
  const highp float c3 = (2392.0 / 4096.0) * 32.0;
  highp float y = clamp(linearVal, 0.0, 1.0);
  if (y <= 0.0) {
    return 0.0;
  }
  highp float ym1 = pow(y, m1);
  return pow((c1 + c2 * ym1) / (1.0 + c3 * ym1), m2);
}

highp float hlgEotfSingle(highp float v) {
  const highp float a = 0.17883277;
  const highp float b = 0.28466892;
  const highp float c = 0.55991073;
  highp float x = clamp(v, 0.0, 1.0);
  return x <= 0.5 ? (x * x) / 3.0 : (exp((x - c) / a) + b) / 12.0;
}

void main() {
  highp vec4 inputColor = texture(uTexSampler, vTexSamplingCoord);
  highp vec3 pq = vec3(
      pqOetfSingle(inputColor.r * 0.1),
      pqOetfSingle(inputColor.g * 0.1),
      pqOetfSingle(inputColor.b * 0.1)
  );
  highp vec3 preHlg = vec3(
      hlgEotfSingle(pq.r),
      hlgEotfSingle(pq.g),
      hlgEotfSingle(pq.b)
  );
  outColor = vec4(preHlg, inputColor.a);
}
"""
    }
}
