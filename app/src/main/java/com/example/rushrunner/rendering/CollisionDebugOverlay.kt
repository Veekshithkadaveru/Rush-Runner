package com.example.rushrunner.rendering

import com.example.rushrunner.gameplay.Aabb
import com.example.rushrunner.gameplay.ObstacleInstance
import com.example.rushrunner.gameplay.ObstacleType
import com.google.android.filament.Box
import com.google.android.filament.Colors
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Renders 3D wireframe bounding boxes made of constant-thickness triangle struts
 * (12 edges per AABB) so collision bounds stay crisp on high-DPI displays and all GPU backends.
 */
internal class CollisionDebugOverlay(
    private val engine: Engine,
    private val scene: Scene,
    materials: UbershaderProvider,
    private val maxObstacles: Int,
) : AutoCloseable {
    private val entities = EntityManager.get()
    private val renderables = engine.renderableManager
    private val boxCount = 1 + maxObstacles
    private val boxEntities = IntArray(boxCount)
    private val boxVertexBuffers = arrayOfNulls<VertexBuffer>(boxCount)
    private val boxPositionBytes = arrayOfNulls<ByteBuffer>(boxCount)
    private val boxPositionFloats = arrayOfNulls<FloatBuffer>(boxCount)
    private val boxActive = BooleanArray(boxCount)
    private val boxRoles = IntArray(boxCount) { -1 }
    private val roleMaterials = arrayOfNulls<MaterialInstance>(ROLE_COUNT)
    private val tempBounds = Aabb()
    private var sharedIndexBuffer: IndexBuffer? = null
    private var whiteTexture: Texture? = null
    private var visible = false
    private var closed = false

    init {
        require(maxObstacles >= 0) { "maxObstacles must be non-negative: $maxObstacles" }
        try {
            val key = MaterialProvider.MaterialKey().apply {
                unlit = true
                alphaMode = ALPHA_MODE_OPAQUE
                doubleSided = true
            }
            val uvmap = IntArray(8)
            key.constrainMaterial(uvmap)
            // Material is owned and destroyed by UbershaderProvider.destroyMaterials().
            val baseMaterial = checkNotNull(materials.getMaterial(key, uvmap, "collision_debug")) {
                "Could not obtain unlit material for collision debug overlay"
            }
            val required = baseMaterial.requiredAttributes
            val needsColor = VertexBuffer.VertexAttribute.COLOR in required
            val needsUv0 = VertexBuffer.VertexAttribute.UV0 in required
            val needsUv1 = VertexBuffer.VertexAttribute.UV1 in required
            val needsTangents = VertexBuffer.VertexAttribute.TANGENTS in required

            whiteTexture = createWhiteTexture()
            roleMaterials[ROLE_RUNNER] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_runner", 0.15f, 1.00f, 0.35f)
            roleMaterials[ROLE_HIT] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_hit", 1.00f, 0.10f, 0.14f)
            roleMaterials[ROLE_BLOCKER] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_blocker", 1.00f, 0.38f, 0.12f)
            roleMaterials[ROLE_HURDLE] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_hurdle", 1.00f, 0.90f, 0.10f)
            roleMaterials[ROLE_OVERHEAD] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_overhead", 0.05f, 0.95f, 1.00f)
            roleMaterials[ROLE_CAR] = createRoleMaterial(materials, baseMaterial, key, uvmap, "debug_car", 0.85f, 0.25f, 1.00f)

            val ib = buildStrutIndexBuffer()
            sharedIndexBuffer = ib

            val defaultMaterial = checkNotNull(roleMaterials[ROLE_RUNNER])
            for (slot in boxEntities.indices) {
                val positionBytes = ByteBuffer
                    .allocateDirect(STRUT_VERTEX_COUNT * 3 * 4)
                    .order(ByteOrder.nativeOrder())
                val positionFloats = positionBytes.asFloatBuffer()
                boxPositionBytes[slot] = positionBytes
                boxPositionFloats[slot] = positionFloats

                val vb = buildBoxVertexBuffer(
                    needsColor = needsColor,
                    needsUv0 = needsUv0,
                    needsUv1 = needsUv1,
                    needsTangents = needsTangents,
                )
                boxVertexBuffers[slot] = vb

                val entity = entities.create()
                boxEntities[slot] = entity
                RenderableManager.Builder(1)
                    .boundingBox(DEFAULT_BOUNDING_BOX)
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, vb, ib, 0, STRUT_INDEX_COUNT)
                    .material(0, defaultMaterial)
                    .castShadows(false)
                    .receiveShadows(false)
                    .culling(false)
                    .fog(false)
                    .build(engine, entity)
                boxRoles[slot] = ROLE_RUNNER
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun show() {
        if (closed || visible) return
        for (slot in boxEntities.indices) {
            if (boxActive[slot]) scene.addEntity(boxEntities[slot])
        }
        visible = true
    }

    fun hide() {
        if (!visible) return
        for (slot in boxEntities.indices) {
            if (boxActive[slot]) scene.removeEntity(boxEntities[slot])
        }
        visible = false
    }

    val isVisible: Boolean
        get() = visible

    fun update(runnerBounds: Aabb, runnerHitActive: Boolean, obstacles: List<ObstacleInstance>) {
        if (closed) return
        applyBox(0, runnerBounds, if (runnerHitActive) ROLE_HIT else ROLE_RUNNER)
        for (index in 0 until maxObstacles) {
            val slot = index + 1
            if (index < obstacles.size && obstacles[index].active) {
                val obstacle = obstacles[index]
                obstacle.writeBounds(tempBounds, swept = false)
                val role = if (obstacle.hitEmitted) ROLE_HIT else roleFor(obstacle.type)
                applyBox(slot, tempBounds, role)
            } else {
                setSlotActive(slot, false)
            }
        }
    }

    private fun applyBox(slot: Int, bounds: Aabb, role: Int) {
        val floats = checkNotNull(boxPositionFloats[slot])
        val bytes = checkNotNull(boxPositionBytes[slot])
        val vb = checkNotNull(boxVertexBuffers[slot])
        writeWireframeStruts(
            out = floats,
            minX = bounds.minX - BOX_OUTWARD_BIAS_METERS,
            minY = bounds.minY - BOX_OUTWARD_BIAS_METERS,
            minZ = bounds.minZ - BOX_OUTWARD_BIAS_METERS,
            maxX = bounds.maxX + BOX_OUTWARD_BIAS_METERS,
            maxY = bounds.maxY + BOX_OUTWARD_BIAS_METERS,
            maxZ = bounds.maxZ + BOX_OUTWARD_BIAS_METERS,
        )
        bytes.position(0)
        bytes.limit(bytes.capacity())
        vb.setBufferAt(engine, 0, bytes)

        if (boxRoles[slot] != role) {
            val entity = boxEntities[slot]
            val materialInstance = checkNotNull(roleMaterials[role])
            renderables.setMaterialInstanceAt(renderables.getInstance(entity), 0, materialInstance)
            boxRoles[slot] = role
        }
        setSlotActive(slot, true)
    }

    private fun writeWireframeStruts(
        out: FloatBuffer,
        minX: Float,
        minY: Float,
        minZ: Float,
        maxX: Float,
        maxY: Float,
        maxZ: Float,
    ) {
        out.clear()
        val r = EDGE_HALF_THICKNESS_METERS
        // 4 edges along X
        writeCuboid(out, minX - r, minY - r, minZ - r, maxX + r, minY + r, minZ + r)
        writeCuboid(out, minX - r, maxY - r, minZ - r, maxX + r, maxY + r, minZ + r)
        writeCuboid(out, minX - r, minY - r, maxZ - r, maxX + r, minY + r, maxZ + r)
        writeCuboid(out, minX - r, maxY - r, maxZ - r, maxX + r, maxY + r, maxZ + r)
        // 4 edges along Y
        writeCuboid(out, minX - r, minY + r, minZ - r, minX + r, maxY - r, minZ + r)
        writeCuboid(out, maxX - r, minY + r, minZ - r, maxX + r, maxY - r, minZ + r)
        writeCuboid(out, minX - r, minY + r, maxZ - r, minX + r, maxY - r, maxZ + r)
        writeCuboid(out, maxX - r, minY + r, maxZ - r, maxX + r, maxY - r, maxZ + r)
        // 4 edges along Z
        writeCuboid(out, minX - r, minY - r, minZ + r, minX + r, minY + r, maxZ - r)
        writeCuboid(out, maxX - r, minY - r, minZ + r, maxX + r, minY + r, maxZ - r)
        writeCuboid(out, minX - r, maxY - r, minZ + r, minX + r, maxY + r, maxZ - r)
        writeCuboid(out, maxX - r, maxY - r, minZ + r, maxX + r, maxY + r, maxZ - r)
    }

    private fun writeCuboid(
        out: FloatBuffer,
        x0: Float,
        y0: Float,
        z0: Float,
        x1: Float,
        y1: Float,
        z1: Float,
    ) {
        out.put(x0).put(y0).put(z0)
        out.put(x1).put(y0).put(z0)
        out.put(x1).put(y1).put(z0)
        out.put(x0).put(y1).put(z0)
        out.put(x0).put(y0).put(z1)
        out.put(x1).put(y0).put(z1)
        out.put(x1).put(y1).put(z1)
        out.put(x0).put(y1).put(z1)
    }

    private fun setSlotActive(slot: Int, active: Boolean) {
        if (boxActive[slot] == active) return
        boxActive[slot] = active
        if (!visible) return
        val entity = boxEntities[slot]
        if (active) scene.addEntity(entity) else scene.removeEntity(entity)
    }

    private fun createWhiteTexture(): Texture {
        val texture = Texture.Builder()
            .width(1)
            .height(1)
            .levels(1)
            .format(Texture.InternalFormat.RGBA8)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .build(engine)
        val pixel = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        pixel.put(0xFF.toByte()).put(0xFF.toByte()).put(0xFF.toByte()).put(0xFF.toByte()).flip()
        texture.setImage(engine, 0, Texture.PixelBufferDescriptor(pixel, Texture.Format.RGBA, Texture.Type.UBYTE))
        return texture
    }

    private fun createRoleMaterial(
        materials: UbershaderProvider,
        baseMaterial: Material,
        key: MaterialProvider.MaterialKey,
        uvmap: IntArray,
        label: String,
        r: Float,
        g: Float,
        b: Float,
    ): MaterialInstance {
        val instance = checkNotNull(materials.createMaterialInstance(key, uvmap, label, null)) {
            "Could not create collision debug material instance $label"
        }
        if (baseMaterial.hasParameter("baseColorFactor")) {
            instance.setParameter("baseColorFactor", Colors.RgbaType.SRGB, r, g, b, 1f)
        }
        if (baseMaterial.hasParameter("baseColorIndex")) {
            instance.setParameter("baseColorIndex", -1)
        }
        if (baseMaterial.hasParameter("baseColorMap")) {
            whiteTexture?.let { texture ->
                instance.setParameter("baseColorMap", texture, TextureSampler())
            }
        }
        return instance
    }

    private fun buildBoxVertexBuffer(
        needsColor: Boolean,
        needsUv0: Boolean,
        needsUv1: Boolean,
        needsTangents: Boolean,
    ): VertexBuffer {
        var bufferSlot = 0
        val positionSlot = bufferSlot++
        val colorSlot = if (needsColor) bufferSlot++ else -1
        val uv0Slot = if (needsUv0) bufferSlot++ else -1
        val uv1Slot = if (needsUv1) bufferSlot++ else -1
        val tangentsSlot = if (needsTangents) bufferSlot++ else -1

        val builder = VertexBuffer.Builder()
            .vertexCount(STRUT_VERTEX_COUNT)
            .bufferCount(bufferSlot)
            .attribute(VertexBuffer.VertexAttribute.POSITION, positionSlot, VertexBuffer.AttributeType.FLOAT3, 0, 12)
        if (needsColor) {
            builder.attribute(VertexBuffer.VertexAttribute.COLOR, colorSlot, VertexBuffer.AttributeType.UBYTE4, 0, 4)
            builder.normalized(VertexBuffer.VertexAttribute.COLOR, true)
        }
        if (needsUv0) {
            builder.attribute(VertexBuffer.VertexAttribute.UV0, uv0Slot, VertexBuffer.AttributeType.FLOAT2, 0, 8)
        }
        if (needsUv1) {
            builder.attribute(VertexBuffer.VertexAttribute.UV1, uv1Slot, VertexBuffer.AttributeType.FLOAT2, 0, 8)
        }
        if (needsTangents) {
            builder.attribute(VertexBuffer.VertexAttribute.TANGENTS, tangentsSlot, VertexBuffer.AttributeType.SHORT4, 0, 8)
            builder.normalized(VertexBuffer.VertexAttribute.TANGENTS, true)
        }

        val vb = builder.build(engine)
        if (needsColor) {
            val colors = ByteBuffer.allocateDirect(STRUT_VERTEX_COUNT * 4).order(ByteOrder.nativeOrder())
            repeat(STRUT_VERTEX_COUNT * 4) { colors.put(0xFF.toByte()) }
            colors.flip()
            vb.setBufferAt(engine, colorSlot, colors)
        }
        if (needsUv0) {
            val uv0 = ByteBuffer.allocateDirect(STRUT_VERTEX_COUNT * 8).order(ByteOrder.nativeOrder())
            vb.setBufferAt(engine, uv0Slot, uv0)
        }
        if (needsUv1) {
            val uv1 = ByteBuffer.allocateDirect(STRUT_VERTEX_COUNT * 8).order(ByteOrder.nativeOrder())
            vb.setBufferAt(engine, uv1Slot, uv1)
        }
        if (needsTangents) {
            val tangents = ByteBuffer.allocateDirect(STRUT_VERTEX_COUNT * 8).order(ByteOrder.nativeOrder())
            val shortBuffer = tangents.asShortBuffer()
            repeat(STRUT_VERTEX_COUNT) {
                shortBuffer.put(0)
                shortBuffer.put(0)
                shortBuffer.put(0)
                shortBuffer.put(Short.MAX_VALUE)
            }
            vb.setBufferAt(engine, tangentsSlot, tangents)
        }
        return vb
    }

    private fun buildStrutIndexBuffer(): IndexBuffer {
        val ib = IndexBuffer.Builder()
            .indexCount(STRUT_INDEX_COUNT)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT)
            .build(engine)
        val indices = ByteBuffer.allocateDirect(STRUT_INDEX_COUNT * 2).order(ByteOrder.nativeOrder())
        val shorts = indices.asShortBuffer()
        for (edge in 0 until EDGE_COUNT) {
            val base = edge * VERTICES_PER_CUBOID
            for (index in CUBOID_INDICES) {
                shorts.put((base + index).toShort())
            }
        }
        ib.setBuffer(engine, indices)
        return ib
    }

    private fun roleFor(type: ObstacleType): Int = when (type) {
        ObstacleType.BLOCKER -> ROLE_BLOCKER
        ObstacleType.HURDLE -> ROLE_HURDLE
        ObstacleType.OVERHEAD_BAR -> ROLE_OVERHEAD
        ObstacleType.CAR_SEDAN, ObstacleType.CAR_SUV -> ROLE_CAR
    }

    override fun close() {
        if (closed) return
        hide()
        closed = true
        for (slot in boxEntities.indices) {
            val entity = boxEntities[slot]
            if (entity != 0) {
                boxEntities[slot] = 0
                if (renderables.hasComponent(entity)) renderables.destroy(entity)
                engine.destroyEntity(entity)
                entities.destroy(entity)
            }
            boxVertexBuffers[slot]?.let(engine::destroyVertexBuffer)
            boxVertexBuffers[slot] = null
            boxPositionBytes[slot] = null
            boxPositionFloats[slot] = null
        }
        for (role in roleMaterials.indices) {
            roleMaterials[role]?.let(engine::destroyMaterialInstance)
            roleMaterials[role] = null
        }
        sharedIndexBuffer?.let(engine::destroyIndexBuffer)
        sharedIndexBuffer = null
        whiteTexture?.let(engine::destroyTexture)
        whiteTexture = null
    }

    private companion object {
        const val ALPHA_MODE_OPAQUE = 0
        const val ROLE_RUNNER = 0
        const val ROLE_HIT = 1
        const val ROLE_BLOCKER = 2
        const val ROLE_HURDLE = 3
        const val ROLE_OVERHEAD = 4
        const val ROLE_CAR = 5
        const val ROLE_COUNT = 6

        const val EDGE_COUNT = 12
        const val VERTICES_PER_CUBOID = 8
        const val INDICES_PER_CUBOID = 36
        const val STRUT_VERTEX_COUNT = EDGE_COUNT * VERTICES_PER_CUBOID
        const val STRUT_INDEX_COUNT = EDGE_COUNT * INDICES_PER_CUBOID

        // Slight outward offset prevents z-fighting on flush obstacle faces; 3 cm struts read clearly on phones.
        const val BOX_OUTWARD_BIAS_METERS = 0.008f
        const val EDGE_HALF_THICKNESS_METERS = 0.015f

        val DEFAULT_BOUNDING_BOX = Box(0f, 1f, 0f, 2f, 2f, 2f)
        val CUBOID_INDICES = shortArrayOf(
            // -Z face
            0, 2, 1, 0, 3, 2,
            // +Z face
            4, 5, 6, 4, 6, 7,
            // -X face
            0, 7, 3, 0, 4, 7,
            // +X face
            1, 2, 6, 1, 6, 5,
            // -Y face
            0, 1, 5, 0, 5, 4,
            // +Y face
            3, 6, 2, 3, 7, 6,
        )
    }
}
