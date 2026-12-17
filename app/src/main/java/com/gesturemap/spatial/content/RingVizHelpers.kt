package com.gesturemap.spatial.content

import android.util.Log
import com.gesturemap.spatial.mesh.RingMeshData
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3

/** 掌上控件可视化共用的材质/网格/贴图辅助（移植自 GestureItv VideoSpikePage）。 */

internal fun createRingMaterial(color: Color4, texture: TextureResource? = null): UnlitMaterial =
    UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
        setBaseColor(color)
        if (texture != null) setBaseColorTexture(texture)
        setCullingMode(MaterialCullingMode.NONE)
    }

internal fun loadRingTexture(assetPath: String): TextureResource? =
    try {
        TextureResource.load(assetPath, LoadType.FROM_ASSETS)
    } catch (e: Exception) {
        Log.e("PalmRing", "load ring texture failed: $assetPath", e)
        null
    }

internal fun buildRingMeshResource(data: RingMeshData, halfExtent: Float): MeshResource {
    val vertices = ArrayList<Vector3>(data.positions.size / 3)
    var i = 0
    while (i < data.positions.size) {
        vertices.add(Vector3(data.positions[i], data.positions[i + 1], data.positions[i + 2]))
        i += 3
    }
    val uvs = if (data.uv0.isNotEmpty()) {
        ArrayList<Vector2>(data.uv0.size / 2).also { list ->
            var j = 0
            while (j < data.uv0.size) {
                list.add(Vector2(data.uv0[j], data.uv0[j + 1]))
                j += 2
            }
        }
    } else null
    val meshModel = MeshModel(
        positions = vertices,
        triangleIndices = data.indices.toList(),
        uv0 = uvs
    )
    return MeshResource.createWithMeshModel(
        meshModel,
        BoundingBox(Vector3(0f, 0f, 0f), Vector3(halfExtent, halfExtent, 0.001f)),
        "palm-ring-mesh"
    )
}
