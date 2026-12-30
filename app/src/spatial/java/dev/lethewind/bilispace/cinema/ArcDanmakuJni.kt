package dev.lethewind.bilispace.cinema

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JNI bridge to `libarcdanmaku_jni.so` (`contracts/arcdanmaku_abi.h`).
 *
 * Supports Android `arm64-v8a` APK packaging and host Linux JVM
 * verification via `-Djava.library.path` (`-PpicoJniDir`).
 */
internal object ArcDanmakuJni {

    const val ANALYZE_W: Int = 160
    const val ANALYZE_H: Int = 90
    const val ANALYZE_PIXELS: Int = ANALYZE_W * ANALYZE_H

    const val STEREO_MONO: Int = 0
    const val STEREO_SBS: Int = 1
    const val STEREO_TAB: Int = 2

    const val DM_SCROLL: Int = 0
    const val DM_TOP: Int = 1
    const val DM_BOTTOM: Int = 2

    const val ROUTE_A_VERTS: Int = 130
    const val ROUTE_A_INDICES: Int = 384

    const val ROUTE_B_MAX_DANMAKU: Int = 160
    const val ROUTE_B_VERTS_PER_ITEM: Int = 18
    const val ROUTE_B_INDICES_PER_ITEM: Int = 48
    const val ROUTE_B_MAX_VERTS: Int = ROUTE_B_MAX_DANMAKU * ROUTE_B_VERTS_PER_ITEM
    const val ROUTE_B_MAX_INDICES: Int = ROUTE_B_MAX_DANMAKU * ROUTE_B_INDICES_PER_ITEM
    const val VERTEX_STRIDE_BYTES: Int = 32
    const val ROUTE_B_VERTEX_BYTES: Int = ROUTE_B_MAX_VERTS * VERTEX_STRIDE_BYTES
    const val ROUTE_B_INDEX_BYTES: Int = ROUTE_B_MAX_INDICES * 4

    const val SCREEN_Z_M: Float = -4.8f
    const val SCREEN_BASE_WIDTH_M: Float = 4.6f
    const val SCREEN_HALF_ANGLE_DEG: Float = 14.0f
    const val DEFAULT_ASPECT: Float = 16f / 9f
    const val IPD_M: Float = 0.064f
    const val BASE_CLEARANCE_M: Float = 0.08f
    const val MIN_SAFE_DIST_M: Float = 0.85f

    init {
        System.loadLibrary("arcdanmaku_jni")
    }

    @JvmStatic external fun nativeVsyncCreate(): Long
    @JvmStatic external fun nativeVsyncDestroy(handle: Long)
    @JvmStatic external fun nativeVsyncShouldRender(handle: Long, nowNs: Long, refreshHz: Float): Boolean

    @JvmStatic external fun nativeDisparityCreate(
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    ): Long

    @JvmStatic external fun nativeDisparityDestroy(handle: Long)
    @JvmStatic external fun nativeDisparityReset(handle: Long)
    @JvmStatic external fun nativeDisparitySetConfig(
        handle: Long,
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    )

    @JvmStatic external fun nativeDisparityStep(
        handle: Long,
        lumaLeft: ByteArray,
        lumaRight: ByteArray?,
        layout: Int,
        dtSec: Float,
        outEnvelopeFloats: FloatArray,
        outEnvelopeInts: IntArray,
    ): Boolean

    @JvmStatic external fun nativeDisparityGetMap(handle: Long, outDisp160x90: FloatArray): Boolean

    @JvmStatic external fun nativeRouteACreate(
        texW: Int,
        texH: Int,
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    ): Long

    @JvmStatic external fun nativeRouteADestroy(handle: Long)
    @JvmStatic external fun nativeRouteASetConfig(
        handle: Long,
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    )

    @JvmStatic external fun nativeRouteASetTransparentFallback(handle: Long, useUnlitFallback: Boolean)

    @JvmStatic external fun nativeRouteAStep(
        handle: Long,
        envFloats: FloatArray,
        envInts: IntArray,
        itemCount: Int,
        ids: LongArray,
        tracks: IntArray,
        colors: IntArray,
        floats: FloatArray,
        modesSelf: ByteArray,
        textBytes: ByteArray,
        textOffsets: IntArray,
        textLengths: IntArray,
        outMetrics: DoubleArray?,
    ): Int

    @JvmStatic external fun nativeRouteACopyMesh(
        handle: Long,
        outVertexBuffer: ByteBuffer,
        outIndexBuffer: ByteBuffer?,
    ): Boolean

    @JvmStatic external fun nativeRouteACopyRgba(handle: Long, outRgbaBuffer: ByteBuffer): IntArray

    @JvmStatic external fun nativeRouteBCreate(
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    ): Long

    @JvmStatic external fun nativeRouteBDestroy(handle: Long)
    @JvmStatic external fun nativeRouteBSetConfig(
        handle: Long,
        screenZ: Float,
        baseWidth: Float,
        halfAngleDeg: Float,
        aspect: Float,
        scale: Float,
        ipd: Float,
        baseClearance: Float,
        minSafeDist: Float,
    )

    @JvmStatic external fun nativeRouteBResetDepth(handle: Long)

    @JvmStatic external fun nativeRouteBSetDt(handle: Long, dtSec: Float)

    @JvmStatic external fun nativeRouteBStep(
        handle: Long,
        envFloats: FloatArray,
        envInts: IntArray,
        itemCount: Int,
        ids: LongArray,
        tracks: IntArray,
        colors: IntArray,
        floats: FloatArray,
        modesSelf: ByteArray,
        textBytes: ByteArray,
        textOffsets: IntArray,
        textLengths: IntArray,
        outMetrics: DoubleArray?,
    ): Int

    @JvmStatic external fun nativeRouteBCopyBuffers(
        handle: Long,
        outVertexBuffer: ByteBuffer,
        outIndexBuffer: ByteBuffer?,
    ): Boolean

    @JvmStatic external fun nativeRouteBCopyAtlasRgba(handle: Long, outRgbaBuffer: ByteBuffer): IntArray

    @JvmStatic external fun nativeRouteBGetSamples(
        handle: Long,
        outIds: LongArray,
        outModeQuad: IntArray,
        outGeom: FloatArray,
    ): Int

    fun allocateNativeByteBuffer(capacityBytes: Int): ByteBuffer =
        ByteBuffer.allocateDirect(capacityBytes).order(ByteOrder.nativeOrder())
}
