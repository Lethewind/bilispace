package dev.lethewind.bilispace.cinema

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.*
import dev.lethewind.bilispace.model.CinemaEnvironment
import kotlin.math.*
import kotlin.random.Random

/** Batched stars on a sphere. A tilted band of higher density runs across the sky. */
private fun starlight(seed: Int, count: Int, size: Float): MeshModel {
    val random = Random(seed)
    val vertices = ArrayList<Vector3>(count * 4)
    val indices = ArrayList<Int>(count * 6)
    repeat(count) { i ->
        val az = random.nextDouble() * PI * 2
        val altitude = if (i % 3 == 0) 0.65 * sin(az + 0.6) + (random.nextDouble() - 0.5) * 0.5
            else asin(random.nextDouble() * 2 - 1)
        val r = size * (0.5 + random.nextDouble())
        val x = sin(az)
        val z = -cos(az)
        val y = sin(altitude)
        val h = cos(altitude)
        for (v in listOf(-r, r)) for (u in listOf(-r, r)) {
            val d = 18 * h - v * y
            vertices.add(Vector3((x * d - z * u).toFloat(), (18 * y + v * h).toFloat(), (z * d + x * u).toFloat()))
        }
        val k = i * 4
        indices.addAll(listOf(k, k + 1, k + 2, k + 2, k + 1, k + 3))
    }
    return MeshModel(vertices, indices)
}

private fun reflection(): TextureResource {
    val bitmap = createBitmap(256, 256)
    try {
        val paint = Paint().apply {
            shader = RadialGradient(128f, 128f, 127f,
                intArrayOf(0xff192a44.toInt(), 0xff0d1528.toInt(), 0xff1a2a42.toInt(), 0xff000000.toInt()),
                floatArrayOf(0f, 0.51f, 0.6f, 1f), Shader.TileMode.CLAMP)
        }
        Canvas(bitmap).drawPaint(paint)
        return TextureResource.create(bitmap)
    } finally {
        bitmap.recycle()
    }
}

internal class CinemaBackdrop(private val own: (Resource) -> Unit) {
    private val dome = Entity()
    private val stars = Entity()
    private val floor = Entity()

    private fun Entity.draw(mesh: MeshResource, color: Color4, glow: Boolean = false): UnlitMaterial {
        own(mesh)
        val material = UnlitMaterial.create(if (glow) BlendingMode.ADD else BlendingMode.OPAQUE).also(own)
        material.setCullingMode(MaterialCullingMode.NONE)
        material.setApplyToneMapping(false)
        material.setBaseColor(color)
        material.setDepthWrite(!glow)
        addChild(ModelEntity(mesh, material))
        return material
    }

    fun build(parent: Entity) {
        parent.addChild(dome)
        dome.addChild(stars)
        dome.addChild(floor)
        dome.draw(MeshResource.createSphere(24f), Color4(0.0012f, 0.0024f, 0.006f, 1f))
        val ground = MeshModel(
            listOf(Vector3(-5f, -2.1f, -6f), Vector3(5f, -2.1f, -6f),
                Vector3(-5f, -2.1f, 0f), Vector3(5f, -2.1f, 0f)),
            listOf(0, 2, 1, 1, 2, 3),
            uv0 = listOf(Vector2(0f, 0f), Vector2(1f, 0f), Vector2(0f, 1f), Vector2(1f, 1f)),
        )
        val glow = reflection().also(own)
        floor.draw(MeshResource.createWithMeshModel(model = ground, name = "floor"),
            Color4(1f, 1f, 1f, 1f), glow = true).setBaseColorTexture(glow)
    }

    fun show(environment: CinemaEnvironment) {
        dome.enabled = !environment.mixed
        floor.enabled = environment == CinemaEnvironment.THEATER
        stars.enabled = environment == CinemaEnvironment.STARFIELD
        if (stars.selfEnabled && !populated) {
            stars.draw(MeshResource.createWithMeshModel(model = starlight(9, 1800, 0.017f), name = "distant"),
                Color4(0.14f, 0.21f, 0.39f, 1f))
            stars.draw(MeshResource.createWithMeshModel(model = starlight(4, 370, 0.028f), name = "near"),
                Color4(0.89f, 0.84f, 0.78f, 1f))
            populated = true
        }
    }

    private var populated = false
}
